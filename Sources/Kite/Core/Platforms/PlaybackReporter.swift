import Foundation

/// Routes one play session's start/finish reports on BOTH legs
/// (user rule, supersedes the old queue-only定版): the queue
/// track's own platform is credited as before, and the platform
/// that actually served the audio (cross-platform fallback /
/// builtin 音源 matched version) is credited the same seconds
/// through its own existing report mechanism. Same platform on
/// both legs reports once, never double. A plugin / 酷狗 / 酷我
/// serving leg has no platform account to credit, so only the
/// queue leg reports (logged as 无平台归属). Local files report
/// nowhere unless a platform actually served them.
///
/// The player services own the once-per-session flags
/// (`startScrobbled` / `scrobbled`); this type only decides *where* a
/// report goes and fires it detached. Every platform call is silent
/// on failure — reporting must never disturb playback.
enum PlaybackReporter {
    enum Target: Equatable {
        case netease
        case qq(PlatformTrackRef)
        case soda(PlatformTrackRef)
        case none
    }

    /// Who actually served the audio, recorded by the player
    /// when an item installs successfully (ready/timeout-kept),
    /// with the real matched ref/id — not the queue identity.
    enum Serving: Codable, Equatable {
        case netease(Int)
        case qq(PlatformTrackRef)
        case soda(PlatformTrackRef)
        /// Plugin / 酷狗 / 酷我 / unblock-cache stream: real
        /// audio, but no platform account exists to credit.
        case unattributed(String)

        static func of(_ track: Track) -> Serving? {
            if track.isLocal { return nil }
            if let ref = track.platformRef {
                switch ref.platformID {
                case QQMusicClient.platformID: return .qq(ref)
                case SodaMusicClient.platformID: return .soda(ref)
                default: return .unattributed("插件平台")
                }
            }
            return track.id > 0 ? .netease(track.id) : nil
        }

        var platformKey: String? {
            switch self {
            case .netease: return "netease"
            case .qq: return QQMusicClient.platformID
            case .soda: return SodaMusicClient.platformID
            case .unattributed: return nil
            }
        }

        var label: String {
            switch self {
            case .netease(let id): return "网易云音乐(id=\(id))"
            case .qq(let ref): return "QQ音乐(mid=\(ref.trackID))"
            case .soda(let ref): return "汽水音乐(id=\(ref.trackID))"
            case .unattributed(let name): return "\(name)(无平台归属)"
            }
        }

        var target: Target {
            switch self {
            case .netease: return .netease
            case .qq(let ref): return .qq(ref)
            case .soda(let ref): return .soda(ref)
            case .unattributed: return .none
            }
        }

        /// NetEase song id when this leg is the NetEase leg
        /// (the queue track may be a QQ/汽水 track whose matched
        /// NetEase version served, with a different id).
        var neteaseTrackID: Int? {
            if case .netease(let id) = self { return id }
            return nil
        }
    }

    /// Real playback facts for the finish report, so platform
    /// fields are never hardcoded guesses.
    struct ReportContext: Codable, Equatable {
        var downloaded = false
        var isWiFi = false
        /// PlaySource kind: playlist/album/artist/daily/cloud/none.
        var sourceKind = "none"
        var foregroundSeconds = 0
        var backgroundSeconds = 0
        var seeked = false
    }

    static func target(for track: Track) -> Target {
        if let ref = track.platformRef {
            switch ref.platformID {
            case QQMusicClient.platformID: return .qq(ref)
            case SodaMusicClient.platformID: return .soda(ref)
            default: return .none // plugin platforms: no report API
            }
        }
        // Local files carry a negative synthetic id, no NetEase song.
        if track.isLocal || track.id <= 0 { return .none }
        return .netease
    }

    /// Both report legs, queue first, deduped by platform:
    /// same platform serving its own queue track (or a
    /// same-name version) reports once for the queue track,
    /// never double. Each leg carries its own NetEase id.
    static func legs(for track: Track, serving: Serving?)
        -> [(target: Target, neteaseTrackID: Int)] {
        var result: [(Target, Int)] = []
        var seen = Set<String>()
        let queue = target(for: track)
        if queue != .none {
            result.append((queue, track.id))
            seen.insert(platformKey(of: queue))
        }
        if let serving, let key = serving.platformKey,
           !seen.contains(key) {
            result.append((serving.target,
                           serving.neteaseTrackID ?? 0))
        }
        return result
    }

    private static func platformKey(of target: Target) -> String {
        switch target {
        case .netease: return "netease"
        case .qq: return QQMusicClient.platformID
        case .soda: return SodaMusicClient.platformID
        case .none: return ""
        }
    }

    static func hasTarget(track: Track, serving: Serving?) -> Bool {
        !legs(for: track, serving: serving).isEmpty
    }

    /// Actual seconds to report: never negative, never past the
    /// track's own duration. `progress` is the player's accumulated
    /// listened time, not the playhead position, and completing a
    /// track must not inflate it to the full duration — seeking to
    /// the end after 30s listened reports 30s, not the whole song.
    static func reportSeconds(progress: TimeInterval,
                              duration: TimeInterval,
                              completed: Bool) -> Int {
        _ = completed
        let capped = duration > 0 ? min(progress, duration) : progress
        return max(0, Int(capped))
    }

    /// Account snapshot taken when a play session starts.
    /// Reports finish long after the start, and the user may
    /// have switched accounts meanwhile — crediting whoever
    /// is active at finish time put A's plays on B. The
    /// finish report therefore reuses the start snapshot;
    /// channels that cannot speak for the old account skip
    /// (or, for outboxes, queue under the old account)
    /// instead of reporting as the new one.
    private struct AccountSnapshot {
        var neteaseFingerprint: String?
        var qqAccountID: String?
        var qishuiAccountID: String?
        var serving: Serving?
        var context: ReportContext?
    }

    private nonisolated(unsafe) static var sessionSnapshots:
        [String: AccountSnapshot] = [:]
    /// Insertion order for LRU eviction: at capacity only
    /// the oldest snapshot goes, not all 64 at once (which
    /// dropped every in-flight session's account binding).
    private nonisolated(unsafe) static var snapshotOrder: [String] = []
    private static let snapshotLock = NSLock()

    private static func sessionKey(for track: Track) -> String {
        if let ref = track.platformRef {
            return "\(ref.platformID):\(ref.trackID)"
        }
        return "netease:\(track.id)"
    }

    private static func captureSnapshot() -> AccountSnapshot {
        AccountSnapshot(
            neteaseFingerprint:
                NeteaseClient.shared.authenticationFingerprint,
            qqAccountID: PlatformAccountStore.activeQQAccountID,
            qishuiAccountID:
                PlatformAccountStore.activeQishuiAccountID)
    }

    static func reportStart(track: Track, neteaseSourceID: Int,
                            serving: Serving? = nil) {
        let snapshot = captureSnapshot()
        let key = sessionKey(for: track)
        snapshotLock.lock()
        if sessionSnapshots[key] == nil {
            snapshotOrder.append(key)
        }
        sessionSnapshots[key] = snapshot
        while sessionSnapshots.count > 64,
              let oldest = snapshotOrder.first {
            snapshotOrder.removeFirst()
            sessionSnapshots[oldest] = nil
        }
        snapshotLock.unlock()
        for leg in legs(for: track, serving: serving) {
            switch leg.target {
            case .netease:
                let trackID = leg.neteaseTrackID
                Task.detached {
                    guard trackID > 0,
                          NeteaseClient.shared
                            .authenticationFingerprint
                            == snapshot.neteaseFingerprint,
                          snapshot.neteaseFingerprint != nil
                    else { return }
                    await NeteaseAPI.scrobbleStart(
                        trackID: trackID,
                        sourceID: neteaseSourceID)
                }
            case .qq(let ref):
                let expected = snapshot.qqAccountID
                Task.detached {
                    await QQMusicClient.reportPlayStart(
                        ref: ref, expectedAccountID: expected)
                }
            case .soda(let ref):
                let expected = snapshot.qishuiAccountID
                Task.detached {
                    await SodaMusicClient.reportPlayStart(
                        ref: ref, expectedAccountID: expected)
                }
            case .none:
                break
            }
        }
    }

    static func reportFinish(track: Track, neteaseSourceID: Int,
                             seconds: Int, completed: Bool = false,
                             serving: Serving? = nil,
                             context: ReportContext = ReportContext()) {
        snapshotLock.lock()
        // No start snapshot (resumed session): fall back to
        // the current account — the best identity available.
        let key = sessionKey(for: track)
        let snapshot = sessionSnapshots.removeValue(forKey: key)
            ?? captureSnapshot()
        snapshotOrder.removeAll { $0 == key }
        snapshotLock.unlock()
        clearCheckpoint(for: track)
        guard seconds > 0 else { return }
        let legs = legs(for: track, serving: serving)
        // Log the dual-leg decision so device logs show exactly
        // who was credited (and when a plugin leg could not be).
        let servingNote = serving.map {
            "，实际发声：\($0.label)"
        } ?? "，实际发声：未知（按队列平台）"
        Task { @MainActor in
            RunLogStore.shared.log(
                "听歌上报结算《\(track.name)》\(seconds)秒"
                + servingNote
                + "，上报腿数\(legs.count)"
                + (legs.count > 1 ? "（双路）" : ""),
                category: "report")
        }
        for leg in legs {
            switch leg.target {
            case .netease:
                let trackID = leg.neteaseTrackID
                Task.detached {
                    // Scrobble speaks only for the live login;
                    // after a switch it would credit the new
                    // account, so drop it instead.
                    guard trackID > 0,
                          NeteaseClient.shared
                            .authenticationFingerprint
                            == snapshot.neteaseFingerprint,
                          snapshot.neteaseFingerprint != nil
                    else { return }
                    await NeteaseAPI.scrobbleFinish(
                        trackID: trackID,
                        sourceID: neteaseSourceID,
                        seconds: seconds, completed: completed,
                        downloaded: context.downloaded,
                        isWiFi: context.isWiFi,
                        sourceKind: context.sourceKind)
                }
            case .qq(let ref):
                let expected = snapshot.qqAccountID
                Task.detached {
                    await QQMusicClient.reportPlayFinish(
                        ref: ref, seconds: seconds,
                        expectedAccountID: expected)
                }
            case .soda(let ref):
                let expected = snapshot.qishuiAccountID
                Task.detached {
                    await SodaMusicClient.reportPlayFinish(
                        ref: ref, seconds: seconds,
                        completed: completed,
                        expectedAccountID: expected,
                        foregroundSeconds:
                            context.foregroundSeconds,
                        backgroundSeconds:
                            context.backgroundSeconds,
                        seeked: context.seeked)
                }
            case .none:
                break
            }
        }
    }

    // MARK: - Pending-seconds checkpoint

    /// Listened seconds checkpointed to disk while a track
    /// plays, so pause-then-kill (or an account switch)
    /// does not lose them: the next launch / account
    /// activation flushes the checkpoint under the account
    /// it was recorded for, and only that account.
    private struct PendingReport: Codable {
        var track: Track
        var neteaseSourceID: Int
        var seconds: Int
        var completed: Bool
        var neteaseFingerprint: String?
        var qqAccountID: String?
        var qishuiAccountID: String?
        var serving: Serving?
        var context: ReportContext?
    }

    private static let pendingKey = "playbackReporter.pendingReports"

    private static func loadPending() -> [String: PendingReport] {
        guard let data = UserDefaults.standard.data(forKey: pendingKey),
              let decoded = try? JSONDecoder().decode(
                  [String: PendingReport].self, from: data)
        else { return [:] }
        return decoded
    }

    private static func savePending(_ pending: [String: PendingReport]) {
        if pending.isEmpty {
            UserDefaults.standard.removeObject(forKey: pendingKey)
        } else if let data = try? JSONEncoder().encode(pending) {
            UserDefaults.standard.set(data, forKey: pendingKey)
        }
    }

    /// Records the seconds listened so far this session.
    /// Called periodically and on pause; a normal finish
    /// clears it, so it only survives an abrupt end.
    static func checkpoint(track: Track, neteaseSourceID: Int,
                           seconds: Int, serving: Serving? = nil,
                           context: ReportContext = ReportContext()) {
        guard seconds > 1,
              hasTarget(track: track, serving: serving)
        else { return }
        snapshotLock.lock()
        let snapshot = sessionSnapshots[sessionKey(for: track)]
            ?? captureSnapshot()
        var pending = loadPending()
        pending[sessionKey(for: track)] = PendingReport(
            track: track, neteaseSourceID: neteaseSourceID,
            seconds: seconds, completed: false,
            neteaseFingerprint: snapshot.neteaseFingerprint,
            qqAccountID: snapshot.qqAccountID,
            qishuiAccountID: snapshot.qishuiAccountID,
            serving: serving, context: context)
        // Bounded: keep the most recent few sessions.
        while pending.count > 8 {
            pending.removeValue(forKey: pending.keys.sorted().first!)
        }
        savePending(pending)
        snapshotLock.unlock()
    }

    static func clearCheckpoint(for track: Track) {
        snapshotLock.lock()
        var pending = loadPending()
        if pending.removeValue(forKey: sessionKey(for: track)) != nil {
            savePending(pending)
        }
        snapshotLock.unlock()
    }

    /// Flushes checkpoints whose account is active again.
    /// Others stay stored for when that account returns;
    /// they are never credited to whoever is active now.
    static func flushCheckpoints() {
        let current = captureSnapshot()
        snapshotLock.lock()
        var pending = loadPending()
        var ready: [PendingReport] = []
        for (key, report) in pending {
            // Any leg whose account is active again may flush;
            // the other leg's own channel still checks its
            // snapshot account before crediting anyone.
            let matches = legs(for: report.track,
                               serving: report.serving)
                .contains { leg in
                    switch leg.target {
                    case .netease:
                        return report.neteaseFingerprint != nil
                            && report.neteaseFingerprint
                                == current.neteaseFingerprint
                    case .qq:
                        return report.qqAccountID != nil
                            && report.qqAccountID
                                == current.qqAccountID
                    case .soda:
                        return report.qishuiAccountID != nil
                            && report.qishuiAccountID
                                == current.qishuiAccountID
                    case .none:
                        return false
                    }
                }
            if matches {
                ready.append(report)
                pending[key] = nil
            }
        }
        if !ready.isEmpty { savePending(pending) }
        snapshotLock.unlock()
        for report in ready {
            // Seed the session snapshot so reportFinish
            // speaks for the recorded account.
            snapshotLock.lock()
            sessionSnapshots[sessionKey(for: report.track)] =
                AccountSnapshot(
                    neteaseFingerprint: report.neteaseFingerprint,
                    qqAccountID: report.qqAccountID,
                    qishuiAccountID: report.qishuiAccountID)
            snapshotLock.unlock()
            reportFinish(track: report.track,
                         neteaseSourceID: report.neteaseSourceID,
                         seconds: report.seconds,
                         completed: report.completed,
                         serving: report.serving,
                         context: report.context
                            ?? ReportContext())
        }
    }
}
