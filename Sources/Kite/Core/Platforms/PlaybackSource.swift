import Foundation

/// Beta8: 播放源 — which platform actually serves the audio.
///
/// Four sources exist: NetEase (native tracks), QQ Music, Soda Music
/// and plugin platforms (any enabled search-capable plugin, presented
/// as one「插件」source). Beta33 deleted the separate
/// Settings → 播放源顺序 page: the cross-platform fallback order now
/// derives from the one list the user still sorts, 设置 → 查看音源
/// (see `fromAudioSourceOrder`). 设置 → 常用音乐软件 is display-only
/// (我喜欢 default tab / 我的歌单 section order) and never touches
/// playback order.
/// Manually switching source in the player menu pins that source
/// (persisted) ahead of the order until the next manual switch.
/// Queues whose tracks carry an explicit platform link (local
/// aggregate playlists, platform playlists, aggregate search) keep
/// their own source and are never rerouted.
enum PlaybackSourceID: String, CaseIterable, Identifiable, Codable {
    case netease
    case qqmusic
    case qishui
    case plugin

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .netease: return AppLanguageBundle.localizedString("网易云音乐")
        case .qqmusic: return AppLanguageBundle.localizedString("QQ音乐")
        case .qishui: return AppLanguageBundle.localizedString("汽水音乐")
        case .plugin: return AppLanguageBundle.localizedString("插件")
        }
    }

    /// Label in 设置 → 常用音乐软件 only: the user asked for
    /// 网易云 there, not 网易云音乐. Everywhere else keeps the
    /// full platform name via `displayName`.
    var commonMusicDisplayName: String {
        self == .netease
            ? AppLanguageBundle.localizedString("网易云")
            : displayName
    }

    /// The source a track belongs to as stored. Local files belong to
    /// no source (nil) and are never rerouted or matched.
    static func of(_ track: Track) -> PlaybackSourceID? {
        if track.isLocal { return nil }
        guard let ref = track.platformRef else { return .netease }
        switch ref.platformID {
        case QQMusicClient.platformID: return .qqmusic
        case SodaMusicClient.platformID: return .qishui
        default: return .plugin
        }
    }

    // MARK: - Ordering (pure, tested)

    /// Repairs a persisted order: unknown ids dropped, duplicates
    /// removed, missing sources appended in canonical order.
    static func normalizedOrder(_ raw: [String]) -> [PlaybackSourceID] {
        var seen = Set<PlaybackSourceID>()
        var order = raw.compactMap(PlaybackSourceID.init(rawValue:))
            .filter { seen.insert($0).inserted }
        for source in allCases where !seen.contains(source) {
            order.append(source)
        }
        return order
    }

    /// First of the three music platforms in the user's order,
    /// skipping 插件 — the default tab for pages that only offer
    /// 网易云音乐 / QQ音乐 / 汽水音乐 (e.g. 我喜欢的音乐).
    static func firstMusicPlatform(
        in order: [PlaybackSourceID]) -> PlaybackSourceID {
        order.first { $0 != .plugin } ?? .netease
    }

    /// Beta33: playback order derived from the 查看音源 tokens
    /// ("builtin:qqmusic", "builtin:qishui", "builtin:pyncmd",
    /// "plugin:<id>", "builtin:kugouKuwo"). pyncmd stands in for
    /// NetEase (it is the NetEase-member supplement), any plugin
    /// token collapses to the single 插件 source, 酷狗/酷我 are
    /// gray-source resolvers, not playback platforms, and are
    /// skipped. Missing sources append in canonical order.
    static func fromAudioSourceOrder(
        _ tokens: [String]) -> [PlaybackSourceID] {
        var seen = Set<PlaybackSourceID>()
        var order: [PlaybackSourceID] = []
        for token in tokens {
            let source: PlaybackSourceID?
            switch token {
            case "builtin:qqmusic": source = .qqmusic
            case "builtin:qishui": source = .qishui
            case "builtin:pyncmd": source = .netease
            default:
                source = token.hasPrefix("plugin:") ? .plugin : nil
            }
            if let source, seen.insert(source).inserted {
                order.append(source)
            }
        }
        for source in allCases where !seen.contains(source) {
            order.append(source)
        }
        return order
    }

    /// Resolution chain for a track: a manual switch pins its source
    /// first, then the user's order fills in the rest.
    static func fallbackChain(manual: PlaybackSourceID?,
                              order: [PlaybackSourceID]) -> [PlaybackSourceID] {
        guard let manual else { return order }
        return [manual] + order.filter { $0 != manual }
    }

    /// Cross-platform fallback chain modelled on the actual
    /// 查看音源 rows and their switches, not just token
    /// positions: a source the user switched off does not
    /// appear at all (turning pyncmd off removes the 网易云
    /// fallback leg, it does not merely demote it), and the
    /// 插件 leg's position comes from the first enabled
    /// user-imported plugin — the bundled Dialen/星海 audio
    /// sources are not search platforms and must not claim
    /// (or hold) the plugin slot. `enabledPluginIDs` is the
    /// set of enabled, search-capable, non-bundled plugins;
    /// the plugin leg also requires the global plugin switch.
    static func fallbackChain(
        manual: PlaybackSourceID?,
        tokens: [String],
        enabledBuiltins: Set<AudioSourceID>,
        pluginSourcesEnabled: Bool,
        enabledPluginIDs: Set<String>
    ) -> [PlaybackSourceID] {
        var seen = Set<PlaybackSourceID>()
        var chain: [PlaybackSourceID] = []
        func append(_ source: PlaybackSourceID) {
            if seen.insert(source).inserted { chain.append(source) }
        }
        for token in tokens {
            switch token {
            case "builtin:qqmusic":
                if enabledBuiltins.contains(.qqmusic) { append(.qqmusic) }
            case "builtin:qishui":
                if enabledBuiltins.contains(.qishui) { append(.qishui) }
            case "builtin:pyncmd":
                if enabledBuiltins.contains(.pyncmd) { append(.netease) }
            default:
                if token.hasPrefix("plugin:"), pluginSourcesEnabled,
                   enabledPluginIDs.contains(
                       String(token.dropFirst("plugin:".count))) {
                    append(.plugin)
                }
            }
        }
        // A manual pin only reorders legs that are enabled;
        // it never resurrects a switched-off source.
        guard let manual, chain.contains(manual) else { return chain }
        return [manual] + chain.filter { $0 != manual }
    }

    /// Player-menu order: the source in use first (checked), then the
    /// remaining sources in the user's order.
    static func menuOrder(current: PlaybackSourceID?,
                          order: [PlaybackSourceID]) -> [PlaybackSourceID] {
        guard let current else { return order }
        return [current] + order.filter { $0 != current }
    }

    // MARK: - Quality tiers per source (pure, tested)

    /// Tiers each source actually offers, mapped onto the shared
    /// `AudioQuality` ladder the clients already take. QQ音乐
    /// offers its own six tiers （标准 / NAC / HQ / SQ无损 /
    /// 臻品音质 / 臻品全景声）; 汽水音乐 has no separate「较高」
    /// step, so it is not offered there. NetEase/plugin keep the
    /// classic five (never the QQ-only tiers).
    var qualityTiers: [AudioQuality] {
        switch self {
        case .netease, .plugin:
            return [.standard, .higher, .exhigh, .lossless, .hires]
        case .qqmusic:
            return [.standard, .nac, .exhigh, .lossless,
                    .zhenpin, .atmos]
        case .qishui:
            return [.standard, .exhigh, .lossless, .hires]
        }
    }

    /// Each platform's own quality names: QQ音乐 calls 320k
    /// 「HQ」, FLAC「SQ无损」, and its top tiers 臻品音质 /
    /// 臻品全景声； NetEase keeps 标准/较高/极高/无损/Hi-Res.
    func qualityName(_ quality: AudioQuality) -> String {
        switch (self, quality) {
        case (.qqmusic, .standard), (.qishui, .standard):
            return AppLanguageBundle.localizedString("标准")
        case (.qqmusic, .nac):
            return "NAC"
        case (.qqmusic, .higher), (.qqmusic, .exhigh):
            return "HQ"
        case (.qishui, .higher), (.qishui, .exhigh):
            return AppLanguageBundle.localizedString("高品质")
        case (.qqmusic, .lossless):
            return AppLanguageBundle.localizedString("SQ无损")
        case (.qishui, .lossless):
            return AppLanguageBundle.localizedString("无损")
        case (.qqmusic, .zhenpin):
            return AppLanguageBundle.localizedString("臻品音质")
        case (.qqmusic, .atmos):
            return AppLanguageBundle.localizedString("臻品全景声")
        case (.qqmusic, .hires), (.qishui, .hires):
            return "Hi-Res"
        case (.netease, _), (.plugin, _), (.qishui, _):
            return quality.displayName
        }
    }

    /// The tier to show as selected for a stored quality: itself when
    /// offered, otherwise the nearest offered tier at or below it
    /// (QQ has no「较高」, so a stored 较高 shows as 标准 there until
    /// the user picks 高品质）.
    func selectedTier(for quality: AudioQuality) -> AudioQuality {
        let tiers = qualityTiers
        if tiers.contains(quality) { return quality }
        // A stored Hi-Res on QQ音乐 is served by the 臻品音质
        // rung (RS01 sits inside its downgrade ladder).
        if self == .qqmusic, quality == .hires { return .zhenpin }
        let ladder = AudioQuality.allCases
        let wanted = ladder.firstIndex(of: quality) ?? 0
        return tiers.last {
            (ladder.firstIndex(of: $0) ?? 0) <= wanted
        } ?? tiers[0]
    }
}

/// Cross-platform song matching for source switching: same title and
/// artist (normalized), duration within tolerance when both sides
/// report one. Deliberately strict — a wrong match playing a
/// different song is worse than a greyed-out source.
enum PlaybackSourceMatcher {
    struct Candidate {
        var title: String
        var artist: String
        var durationMS: Int
    }

    static func normalized(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive,
                                .widthInsensitive], locale: .current)
            .filter { $0.isLetter || $0.isNumber }
            .lowercased()
    }

    /// Title with bracketed suffixes removed ("Song (Live)"
    /// -> "song"). Only used together with the version-marker
    /// check below: stripping brackets alone let a Live /
    /// 伴奏 / 翻唱 / Remix version match the studio track.
    private static func baseTitle(_ text: String) -> String {
        var result = ""
        var depth = 0
        for character in text {
            if "（(【[".contains(character) { depth += 1; continue }
            if "）)】]".contains(character) {
                depth = max(0, depth - 1); continue
            }
            if depth == 0 { result.append(character) }
        }
        return normalized(result)
    }

    /// Latin version markers match on token boundaries only
    /// ("live" in "Alive" / "olive" is not a marker); CJK
    /// markers have no word boundaries to respect.
    private static let latinVersionMarkers: Set<String> = [
        "live", "remix", "cover", "instrumental", "karaoke",
        "acoustic", "unplugged", "demo", "dj", "inst",
        "offvocal", "remaster", "remastered",
    ]
    private static let cjkVersionMarkers = [
        "伴奏", "翻唱", "现场", "纯音乐", "演奏版", "钢琴版",
    ]

    static func versionMarkers(in title: String) -> Set<String> {
        let folded = title.folding(
            options: [.caseInsensitive, .diacriticInsensitive,
                      .widthInsensitive], locale: .current)
            .lowercased()
        let tokens = folded.split {
            !$0.isLetter && !$0.isNumber
        }.map(String.init)
        var markers = Set(tokens.filter(latinVersionMarkers.contains))
        // "off vocal" as two tokens.
        if zip(tokens, tokens.dropFirst()).contains(
            where: { $0 == "off" && $1 == "vocal" }) {
            markers.insert("offvocal")
        }
        for marker in cjkVersionMarkers where folded.contains(marker) {
            markers.insert(marker)
        }
        return markers
    }

    private static func artistParts(_ artist: String) -> [String] {
        artist
            .replacingOccurrences(
                of: #"(?i)\b(feat\.?|ft\.?|featuring|with)\b"#,
                with: "/", options: .regularExpression)
            .split(whereSeparator: { "/、,&;；".contains($0) })
            .map { normalized(String($0)) }
            .filter { !$0.isEmpty }
    }

    /// Score for a candidate against the wanted song, nil = no
    /// match. Strict by design (user rule): the full title
    /// must be equal, or the bracket-stripped title equal with
    /// identical version markers (Live/伴奏/翻唱/Remix…);
    /// partial-title containment never matches; an empty
    /// artist or an unknown duration on either side never
    /// matches. Exact-title candidates outrank bracket
    /// variants.
    static func score(wanted: Candidate, candidate: Candidate,
                      durationToleranceMS: Int = 15_000) -> Int? {
        guard versionMarkers(in: wanted.title)
                == versionMarkers(in: candidate.title)
        else { return nil }
        let wantedTitle = normalized(wanted.title)
        let title = normalized(candidate.title)
        guard !wantedTitle.isEmpty, !title.isEmpty else { return nil }
        var score: Int
        if title == wantedTitle {
            score = 100
        } else if baseTitle(candidate.title) == baseTitle(wanted.title),
                  !baseTitle(wanted.title).isEmpty {
            score = 90
        } else {
            return nil
        }
        let wantedParts = artistParts(wanted.artist)
        let parts = artistParts(candidate.artist)
        guard !wantedParts.isEmpty, !parts.isEmpty else { return nil }
        if normalized(candidate.artist) == normalized(wanted.artist) {
            score += 40
        } else if !Set(wantedParts).isDisjoint(with: parts) {
            // Exact part equality, not substring containment
            // ("A" must not match "ABC").
            score += 25
        } else {
            return nil
        }
        guard wanted.durationMS > 0, candidate.durationMS > 0
        else { return nil }
        let diff = abs(wanted.durationMS - candidate.durationMS)
        if diff > durationToleranceMS { return nil }
        score += diff <= 3_000 ? 20 : 5
        return score
    }

    /// All matching candidate indices, best first (exact
    /// title before bracket variants), so callers can walk
    /// past a candidate whose stream fails instead of only
    /// ever trying the single best.
    static func rankedIndices(wanted: Candidate,
                              candidates: [Candidate]) -> [Int] {
        candidates.enumerated()
            .compactMap { index, candidate in
                score(wanted: wanted, candidate: candidate)
                    .map { (index: index, score: $0) }
            }
            .sorted { $0.score > $1.score }
            .map(\.index)
    }

    static func bestIndex(wanted: Candidate,
                          candidates: [Candidate]) -> Int? {
        rankedIndices(wanted: wanted, candidates: candidates).first
    }

    // MARK: - Live matching

    /// Whether the plugin source can serve anything right now.
    @MainActor
    static var pluginSourceAvailable: Bool {
        !AggregatePlatformService.enabledPlugins(capability: .search).isEmpty
    }

    // MARK: - Match cache

    /// Beta9 切歌加速：matching is a network search per source, and
    /// the same song gets matched again on every replay, menu open
    /// and comment load. Positive results keep for 30 minutes,
    /// misses for 5 (a platform may add the song, or the search may
    /// have failed transiently).
    @MainActor
    private static var matchCache: [String: (tracks: [Track], at: Date)] = [:]

    /// Cache identity includes who is logged in and which
    /// sources/plugins are switched on: a match (especially a
    /// miss) found under one account or switch state must not
    /// be served under another.
    @MainActor
    private static func cacheKey(_ track: Track,
                                 _ source: PlaybackSourceID) -> String {
        let settings = SettingsManager.shared
        let pluginIDs = AggregatePlatformService
            .enabledPlugins(capability: .search).map(\.id).sorted()
        let scope = [
            NeteaseClient.shared.authenticationFingerprint ?? "anon",
            PlatformAccountStore.activeQQAccountID ?? "anon",
            PlatformAccountStore.activeQishuiAccountID ?? "anon",
            settings.enabledAudioSourceIDs.map(\.rawValue)
                .sorted().joined(separator: ","),
            settings.enablePluginAudioSources ? "plugin-on" : "plugin-off",
            pluginIDs.joined(separator: ","),
        ].joined(separator: "|")
        return "\(source.rawValue)|\(scope)|\(normalized(track.name))|"
            + "\(normalized(track.artistNames))|\(track.durationMS / 1000)"
            + "|\(versionMarkers(in: track.name).sorted().joined(separator: ","))"
    }

    /// All strict matches on `source`, best first, so a
    /// caller whose first candidate will not stream can try
    /// the next instead of giving up on the platform.
    @MainActor
    static func matches(_ track: Track,
                        on source: PlaybackSourceID) async -> [Track] {
        if PlaybackSourceID.of(track) == source { return [track] }
        let key = cacheKey(track, source)
        if let cached = matchCache[key] {
            let ttl: TimeInterval = cached.tracks.isEmpty ? 60 : 1800
            if Date().timeIntervalSince(cached.at) < ttl {
                return cached.tracks
            }
            matchCache[key] = nil
        }
        // A failed search is not a miss: it is not cached at
        // all, so the next attempt retries instead of serving
        // a poisoned negative for minutes.
        guard let result = await matchesUncached(track, on: source)
        else { return [] }
        if !Task.isCancelled {
            if matchCache.count > 300 { matchCache.removeAll() }
            matchCache[key] = (result, Date())
        }
        return result
    }

    /// The same song on `source`, or nil when that platform has no
    /// match (or the lookup failed — the menu greys the row either
    /// way, and the fallback chain moves on).
    @MainActor
    static func match(_ track: Track,
                      on source: PlaybackSourceID) async -> Track? {
        await matches(track, on: source).first
    }

    /// First match walking `sources` in priority order, with all
    /// searches running concurrently and a total time budget: a
    /// slow or hung platform (汽水 search especially) can no longer
    /// stall a track change for its full request timeout while the
    /// next source sits unasked. Priority is preserved among the
    /// sources that answer inside the budget; one that overruns is
    /// treated as a miss for this switch, exactly like a failed
    /// search, and playback falls through to the next source or the
    /// track's own.
    @MainActor
    static func matchFirst(_ track: Track,
                           sources: [PlaybackSourceID],
                           budget: TimeInterval = 3)
        async -> (source: PlaybackSourceID, track: Track)? {
        guard !sources.isEmpty else { return nil }
        let tasks = sources.map { source in
            (source, Task { await match(track, on: source) })
        }
        defer { tasks.forEach { $0.1.cancel() } }
        let deadline = Date().addingTimeInterval(budget)
        for (source, task) in tasks {
            let remaining = deadline.timeIntervalSinceNow
            guard remaining > 0 else { return nil }
            let matched = await race(task, timeout: remaining)
            if let matched { return (source, matched) }
            if Task.isCancelled { return nil }
        }
        return nil
    }

    /// `task`'s value, or nil when it overruns `timeout` (or itself
    /// resolves to nil — both mean "no usable match right now").
    /// A task group cannot express this: awaiting `task.value`
    /// ignores cancellation of the waiter, so the group would still
    /// block on a hung search. The continuation resumes on whichever
    /// finisher reaches the main actor first and abandons the other.
    @MainActor
    private static func race(_ task: Task<Track?, Never>,
                             timeout: TimeInterval) async -> Track? {
        await withCheckedContinuation { continuation in
            let box = RaceBox(continuation: continuation)
            Task { @MainActor in box.finish(await task.value) }
            Task { @MainActor in
                try? await Task.sleep(
                    nanoseconds: UInt64(timeout * 1_000_000_000))
                task.cancel()
                box.finish(nil)
            }
        }
    }

    @MainActor
    private final class RaceBox {
        private var continuation: CheckedContinuation<Track?, Never>?
        init(continuation: CheckedContinuation<Track?, Never>) {
            self.continuation = continuation
        }
        func finish(_ value: Track?) {
            continuation?.resume(returning: value)
            continuation = nil
        }
    }

    /// Nil means the search itself failed (not cacheable);
    /// an empty array is a genuine no-match.
    @MainActor
    private static func matchesUncached(_ track: Track,
                                        on source: PlaybackSourceID)
        async -> [Track]? {
        let wanted = Candidate(title: track.name,
                               artist: track.artistNames,
                               durationMS: track.durationMS)
        let keyword = track.artistNames.isEmpty
            ? track.name : "\(track.name) \(track.artistNames)"
        switch source {
        case .netease:
            guard let result = try? await NeteaseAPI.search(
                keyword, type: .songs, limit: 30),
                let songs = result.songs else { return nil }
            let candidates = songs.map {
                Candidate(title: $0.name, artist: $0.artistNames,
                          durationMS: $0.durationMS)
            }
            return rankedIndices(wanted: wanted,
                                 candidates: candidates)
                .map { songs[$0] }
        case .qqmusic:
            guard let result = try? await QQMusicClient.searchSongs(
                keyword: keyword, pageSize: 30)
            else { return nil }
            return rankedRefs(wanted: wanted, refs: result.tracks)
        case .qishui:
            guard let result = try? await SodaMusicClient.searchSongs(
                keyword: keyword)
            else { return nil }
            return rankedRefs(wanted: wanted, refs: result.tracks)
        case .plugin:
            let groups = await AggregatePlatformService.search(
                keyword: keyword, includeQQ: false, includePlugins: true)
            let refs = groups.flatMap(\.tracks)
            return rankedRefs(wanted: wanted, refs: refs)
        }
    }

    private static func rankedRefs(wanted: Candidate,
                                   refs: [PlatformTrackRef]) -> [Track] {
        let candidates = refs.map {
            Candidate(title: $0.title, artist: $0.artist,
                      durationMS: $0.durationMS ?? 0)
        }
        return rankedIndices(wanted: wanted, candidates: candidates)
            .map { Track(platformRef: refs[$0]) }
    }
}
