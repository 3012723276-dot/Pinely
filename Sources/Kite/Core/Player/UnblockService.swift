import Foundation
import os.log

/// Resolves gray tracks from the direct pyncmd source, then built-in search
/// providers when pyncmd cannot serve the original NetEase song ID.
enum UnblockService {
    private static let log = Logger(subsystem: "im.missuo.Kite", category: "audio-source")
    private static let httpClient = AudioSourceClient.shared
    private static let fallbackProviders: [any AudioSourceProvider] = [
        KugouAudioSourceProvider(),
        KuwoAudioSourceProvider(),
    ]

    struct Resolution {
        let source: ResolvedAudioSource?
        let attemptedSources: Set<AudioSourceID>
    }

    static func resolve(
        _ track: Track,
        enabledSources: Set<AudioSourceID>,
        excluding attemptedSources: Set<AudioSourceID>,
        orderedSources: [AudioSourceID] =
            AudioSourceID.priorityOrder,
        timeout: TimeInterval = 8
    ) async -> Resolution {
        // Beta9 切歌加速：all sources are asked concurrently and
        // collected in priority order under one budget, instead of
        // serially — a gray track used to wait out pyncmd's full
        // timeout, then 酷狗's, then 酷我's (up to ~30s of silence).
        // `attemptedSources` still only reports the sources up to
        // the winner, so if the winning stream then fails to play,
        // the lower-priority sources remain available for the
        // failure fall-through exactly as before.
        var attempts: [(AudioSourceID, Task<ResolvedAudioSource?, Never>)] = []
        // Beta31: collection order is the user's 查看音源
        // order; only enabled sources are tried.
        for id in orderedSources {
            guard enabledSources.contains(id),
                  !attemptedSources.contains(id) else { continue }
            attempts.append((id, Task {
                do {
                    switch id {
                    case .qqmusic, .qishui:
                        return try await platformFallback(
                            track, source: id)
                    case .pyncmd:
                        return try await pyncmd(track)
                    case .kugou, .kuwo:
                        guard let provider = fallbackProviders
                            .first(where: { $0.id == id })
                        else { return nil }
                        return try await provider.resolve(
                            track: track)
                    }
                } catch {
                    logFailure(source: id, operation: "resolve",
                               error: error)
                    return nil
                }
            }))
        }
        defer { attempts.forEach { $0.1.cancel() } }

        var newlyAttemptedSources = Set<AudioSourceID>()
        let deadline = Date().addingTimeInterval(max(timeout, 0.1))
        for (sourceID, task) in attempts {
            let remaining = deadline.timeIntervalSinceNow
            guard remaining > 0 else { break }
            let outcome = await race(task, timeout: remaining)
            // A source that merely timed out is NOT marked
            // attempted: it may be slow rather than unable,
            // and the failure fall-through must be able to
            // retry it instead of skipping it for this track.
            if !outcome.timedOut {
                newlyAttemptedSources.insert(sourceID)
            }
            if let resolved = outcome.value {
                // A trial fragment is never a playable version,
                // whichever builtin source produced it (酷狗/酷我
                // hand back bare URLs with no trial metadata, so
                // the URL itself is checked here for every leg).
                if isLikelyTrialURL(resolved.url) {
                    log.error("source=\(sourceID.rawValue, privacy: .public) rejected trial-marked URL")
                    continue
                }
                return Resolution(
                    source: resolved,
                    attemptedSources: newlyAttemptedSources
                )
            }
            if Task.isCancelled { break }
        }
        return Resolution(source: nil, attemptedSources: newlyAttemptedSources)
    }

    /// `task`'s value, or nil on timeout. Awaiting `task.value`
    /// ignores waiter cancellation, so this races continuations
    /// instead of a task group (same pattern as
    /// PlaybackSourceMatcher.race).
    private static func race(
        _ task: Task<ResolvedAudioSource?, Never>,
        timeout: TimeInterval
    ) async -> (value: ResolvedAudioSource?, timedOut: Bool) {
        await withCheckedContinuation { continuation in
            let box = RaceBox(continuation: continuation)
            Task { box.finish((await task.value, false)) }
            Task {
                try? await Task.sleep(
                    nanoseconds: UInt64(max(timeout, 0) * 1_000_000_000))
                task.cancel()
                box.finish((nil, true))
            }
        }
    }

    private final class RaceBox: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<
            (value: ResolvedAudioSource?, timedOut: Bool), Never>?
        init(continuation: CheckedContinuation<
                (value: ResolvedAudioSource?, timedOut: Bool), Never>) {
            self.continuation = continuation
        }
        func finish(_ value: (value: ResolvedAudioSource?,
                              timedOut: Bool)) {
            lock.lock()
            let pending = continuation
            continuation = nil
            lock.unlock()
            pending?.resume(returning: value)
        }
    }

    /// Same song on QQ音乐/汽水音乐 via strict playback-source
    /// matching, then that platform's own stream URL.
    private static func platformFallback(
        _ track: Track, source: AudioSourceID
    ) async throws -> ResolvedAudioSource? {
        // Already that platform's track: nothing to fall back to.
        if let ref = track.platformRef,
           (source == .qqmusic
               && ref.platformID == QQMusicClient.platformID)
            || (source == .qishui
               && ref.platformID == SodaMusicClient.platformID) {
            return nil
        }
        let keyword = AudioSourceTrackMatcher.keyword(for: track)
        let result = source == .qqmusic
            ? try await QQMusicClient.searchSongs(keyword: keyword)
            : try await SodaMusicClient.searchSongs(keyword: keyword)
        let wanted = PlaybackSourceMatcher.Candidate(
            title: track.name, artist: track.artistNames,
            durationMS: track.durationMS)
        let candidates = result.tracks.map {
            PlaybackSourceMatcher.Candidate(
                title: $0.title, artist: $0.artist,
                durationMS: $0.durationMS ?? 0)
        }
        // Try every strict match in rank order: the best
        // candidate's stream may be preview-only or fail
        // while the next identical version plays.
        for index in PlaybackSourceMatcher.rankedIndices(
            wanted: wanted, candidates: candidates) {
            if Task.isCancelled { return nil }
            let ref = result.tracks[index]
            let url: URL
            var servingRef = ref
            do {
                if source == .qqmusic {
                    url = try await QQMusicClient.playbackURL(
                        ref: ref,
                        quality: UserDefaults.standard.string(
                            forKey: SettingsManager.Keys.quality) ?? "standard")
                } else {
                    // Same-name fallback inside 汽水 may serve a
                    // different ref; credit that one.
                    let resolved = try await SodaMusicClient
                        .playbackURLWithRef(ref: ref)
                    url = resolved.url
                    servingRef = resolved.ref
                }
            } catch {
                continue
            }
            // QQ vkey / 汽水直出 can hand a non-VIP account a
            // preview URL with no error; never pass it on as a
            // full track.
            guard !isLikelyTrialURL(url) else { continue }
            return ResolvedAudioSource(
                id: source, displayName: source.displayName, url: url,
                serving: source == .qqmusic ? .qq(servingRef) : .soda(servingRef))
        }
        return nil
    }

    private static func pyncmd(_ track: Track) async throws -> ResolvedAudioSource {
        // pyncmd keys on the NetEase song id. A platform
        // track's id is a synthetic hash, never a NetEase
        // id — Beta32 gray platform tracks first match the
        // same song on NetEase (strict matcher) and only
        // then ask pyncmd, so it cannot serve a wrong song.
        let neteaseID: Int
        if track.platformRef == nil {
            neteaseID = track.id
        } else if let matched = await PlaybackSourceMatcher
            .match(track, on: .netease),
                  matched.platformRef == nil {
            neteaseID = matched.id
        } else {
            throw AudioSourceProviderError.missingStreamURL
        }
        let urlString = "https://music-api.gdstudio.xyz/api.php?types=url&source=netease&id=\(neteaseID)&br=320"
        let data = try await httpClient.data(
            from: urlString,
            source: .pyncmd,
            operation: "resolve"
        )
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw AudioSourceProviderError.invalidResponse
        }
        guard let bitrate = object["br"] as? Int, bitrate > 0 else {
            throw AudioSourceProviderError.missingBitrate
        }
        guard let urlValue = object["url"] as? String else {
            throw AudioSourceProviderError.missingStreamURL
        }
        guard let url = URL.httpsUpgraded(from: urlValue) else {
            throw AudioSourceProviderError.invalidURL
        }
        // pyncmd mirrors NetEase answers, trial included: a
        // freeTrialInfo payload or a declared duration far
        // below the track's is a preview, not a full track.
        guard !hasTrialMarker(object), !isLikelyTrialURL(url),
              !isTrialDuration(trackDurationMS: track.durationMS,
                               declaredMS: declaredDurationMS(object))
        else { throw AudioSourceProviderError.missingStreamURL }
        return ResolvedAudioSource(id: .pyncmd, displayName: AudioSourceID.pyncmd.displayName, url: url, serving: .netease(neteaseID))
    }

    // MARK: - Trial / preview rejection

    /// URL path/query markers of a preview stream. Only whole
    /// path segments and query keys/values are scanned, so a
    /// random signed token containing "trial" cannot reject a
    /// full track (same rule as the plugin preview detector).
    static func isLikelyTrialURL(_ url: URL) -> Bool {
        let markers: Set<String> = [
            "preview", "trial", "audition", "tryout", "shiting",
            "try-listen", "trylisten", "free-trial", "freetrial",
            "free_trial", "ispreview", "istrial",
        ]
        let segments = url.pathComponents.map { $0.lowercased() }
        if segments.contains(where: { segment in
            markers.contains(segment)
                || markers.contains(where: {
                    segment.hasPrefix($0 + "-")
                        || segment.hasPrefix($0 + "_")
                        || segment.hasPrefix($0 + ".")
                })
        }) { return true }
        if let items = URLComponents(url: url,
                                     resolvingAgainstBaseURL: false)?
            .queryItems {
            for item in items {
                let name = item.name.lowercased()
                    .replacingOccurrences(of: "_", with: "")
                    .replacingOccurrences(of: "-", with: "")
                if ["ispreview", "preview", "istrial", "trial",
                    "freetrial", "isfreetrial", "trylisten",
                    "audition", "isaudition"].contains(name),
                   let value = item.value?.lowercased(),
                   ["1", "true", "yes"].contains(value) {
                    return true
                }
            }
        }
        return false
    }

    /// Trial flags in a JSON payload (freeTrialInfo & friends),
    /// searched recursively. A present-but-null/empty value is
    /// not a marker.
    static func hasTrialMarker(_ object: Any) -> Bool {
        if let dict = object as? [String: Any] {
            for (key, value) in dict {
                let name = key.lowercased()
                    .replacingOccurrences(of: "_", with: "")
                    .replacingOccurrences(of: "-", with: "")
                if ["freetrialinfo", "istrial", "trialonly",
                    "ispreview", "previewonly", "isfreetrial"]
                    .contains(name),
                   !(value is NSNull) {
                    if let flag = value as? Bool { if flag { return true } }
                    else if let text = value as? String {
                        if !text.isEmpty, text != "0",
                           text.lowercased() != "false" { return true }
                    } else { return true }
                }
                if hasTrialMarker(value) { return true }
            }
        } else if let array = object as? [Any] {
            return array.contains(where: hasTrialMarker)
        }
        return false
    }

    /// Declared stream duration in ms from common payload keys
    /// (`time`/`duration` may be seconds or ms; values under
    /// 3600 are read as seconds).
    static func declaredDurationMS(_ object: [String: Any]) -> Int? {
        for key in ["durationMs", "durationMS", "time", "duration",
                    "length", "interval"] {
            if let value = object[key] as? Int, value > 0 {
                return value < 3600 ? value * 1000 : value
            }
            if let value = object[key] as? Double, value > 0 {
                let int = Int(value)
                return int < 3600 ? int * 1000 : int
            }
        }
        return nil
    }

    /// A declared/actual stream far shorter than the track
    /// (30/60 s preview of a full-length song). Conservative:
    /// only long tracks with a clearly fragment-length stream.
    static func isTrialDuration(trackDurationMS: Int,
                                declaredMS: Int?) -> Bool {
        guard let declaredMS, trackDurationMS >= 120_000 else {
            return false
        }
        return declaredMS <= 70_000
            && declaredMS * 5 < trackDurationMS * 3
    }

    private static func logFailure(source: AudioSourceID, operation: String, error: Error) {
        log.error(
            "source=\(source.rawValue, privacy: .public) operation=\(operation, privacy: .public) error=\(error.localizedDescription, privacy: .public)"
        )
    }
}
