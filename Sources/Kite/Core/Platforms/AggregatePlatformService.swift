import Foundation

/// Stage 5: aggregate search / playlist / comments / lyrics across the
/// built-in QQ platform and enabled plugin platforms, on top of the
/// stage-4 `Platform*` models and `PluginRuntime.platformRequest`.
/// NetEase stays on its native path; this service only fans out to the
/// other platforms and groups results by source for the UI.

/// One source's slice of an aggregate result, with its own error state
/// so one platform failing never blanks the others.
struct PlatformResultGroup: Identifiable {
    var platformID: String
    var displayName: String
    var tracks: [PlatformTrackRef] = []
    var playlists: [PlatformPlaylistRef] = []
    var artists: [PlatformArtistRef] = []
    var albums: [PlatformPlaylistRef] = []
    /// NetEase native results (aggregate search): kept as real
    /// `Track`s so playback/scrobbling stay on the native path
    /// instead of masquerading as a platform ref.
    var nativeTracks: [Track] = []
    var nativePlaylists: [PlaylistSummary] = []
    var errorMessage: String?

    var id: String { platformID }
    var isEmpty: Bool {
        tracks.isEmpty && playlists.isEmpty && artists.isEmpty
            && albums.isEmpty
            && nativeTracks.isEmpty && nativePlaylists.isEmpty
    }
}

enum AggregatePlatformService {
    /// Display name for a platform id: built-ins by key, plugins by
    /// manifest name, anything else verbatim.
    @MainActor
    static func displayName(for platformID: String) -> String {
        if platformID == "netease" { return String(localized: "网易云") }
        if platformID == QQMusicClient.platformID { return QQMusicClient.displayName }
        if platformID == SodaMusicClient.platformID { return SodaMusicClient.displayName }
        if let plugin = PluginManager.shared.plugin(id: platformID) {
            return plugin.manifest.name
        }
        return platformID
    }

    @MainActor
    static func enabledPlugins(capability: PluginCapability) -> [InstalledPlugin] {
        PluginManager.shared.enabledPlugins
            .filter { $0.manifest.capabilities.contains(capability) }
    }

    /// Pure grouping/merging covered by tests: stamp refs that arrive
    /// without a platform id, dedupe by ref id, keep source order.
    static func normalizedGroup(platformID: String, displayName: String,
                                result: PlatformSearchResult) -> PlatformResultGroup {
        var seen = Set<String>()
        let tracks = result.tracks.map { ref -> PlatformTrackRef in
            var ref = ref
            ref.platformID = platformID // force-stamp: plugin must not impersonate built-in
            return ref
        }.filter { seen.insert($0.id).inserted }
        var seenPlaylists = Set<String>()
        let playlists = result.playlists.map { ref -> PlatformPlaylistRef in
            var ref = ref
            ref.platformID = platformID // force-stamp: plugin must not impersonate built-in
            return ref
        }.filter { seenPlaylists.insert($0.id).inserted }
        var seenArtists = Set<String>()
        let artists = result.artists.map { ref -> PlatformArtistRef in
            var ref = ref
            ref.platformID = platformID // force-stamp: plugin must not impersonate built-in
            return ref
        }.filter { seenArtists.insert($0.id).inserted }
        var seenAlbums = Set<String>()
        let albums = result.albums.map { ref -> PlatformPlaylistRef in
            var ref = ref
            ref.platformID = platformID // force-stamp: plugin must not impersonate built-in
            return ref
        }.filter { seenAlbums.insert($0.id).inserted }
        return PlatformResultGroup(
            platformID: platformID, displayName: displayName,
            tracks: tracks, playlists: playlists,
            artists: artists, albums: albums)
    }

    /// Searches QQ Music plus every enabled search-capable plugin.
    /// `includeQQ` / `includePlugins` back the source picker.
    /// Sources run concurrently with a per-source timeout, so one
    /// hung platform (Beta11: QQ's dead endpoint) cannot stall
    /// switching to the others. Cancellation is silent — a
    /// superseded search never surfaces as an error group.
    /// Group order for aggregate search: the user's playback-source
    /// order (插件 last among its slot), NetEase included — Beta12's
    /// aggregate omitted NetEase entirely.
    static func orderedGroups(
        _ groups: [PlatformResultGroup],
        order: [PlaybackSourceID]) -> [PlatformResultGroup] {
        func rank(_ group: PlatformResultGroup) -> Int {
            let source: PlaybackSourceID
            switch group.platformID {
            case "netease": source = .netease
            case QQMusicClient.platformID: source = .qqmusic
            case SodaMusicClient.platformID: source = .qishui
            default: source = .plugin
            }
            return order.firstIndex(of: source) ?? order.count
        }
        return groups.enumerated()
            .sorted { (rank($0.element), $0.offset)
                < (rank($1.element), $1.offset) }
            .map(\.element)
    }

    @MainActor
    static func search(keyword: String, includeQQ: Bool,
                       includeSoda: Bool = false,
                       includePlugins: Bool,
                       includeNetease: Bool = false,
                       order: [PlaybackSourceID] = PlaybackSourceID.allCases)
        async -> [PlatformResultGroup] {
        async let netease: PlatformResultGroup? = includeNetease
            ? await neteaseGroup(keyword: keyword) : nil
        async let qq: PlatformResultGroup? = includeQQ
            ? await sourceGroup(
                platformID: QQMusicClient.platformID,
                displayName: QQMusicClient.displayName,
                { try await QQMusicClient.searchSongs(keyword: keyword) })
            : nil
        async let soda: PlatformResultGroup? = includeSoda
            ? await sourceGroup(
                platformID: SodaMusicClient.platformID,
                displayName: SodaMusicClient.displayName,
                { try await SodaMusicClient.searchSongs(keyword: keyword) })
            : nil
        async let plugins: [PlatformResultGroup] = includePlugins
            ? await pluginGroups(keyword: keyword) : []
        var groups: [PlatformResultGroup] = []
        if let group = await netease { groups.append(group) }
        if let group = await qq { groups.append(group) }
        if let group = await soda { groups.append(group) }
        groups += await plugins
        return includeNetease ? orderedGroups(groups, order: order) : groups
    }

    @MainActor
    private static func neteaseGroup(keyword: String) async
        -> PlatformResultGroup {
        var group = PlatformResultGroup(
            platformID: "netease",
            displayName: String(localized: "网易云音乐"))
        do {
            let songs = try await withTimeout(seconds: 8) {
                try await NeteaseAPI.search(keyword, type: .songs, limit: 30)
            }
            group.nativeTracks = songs.songs ?? []
            if let playlists = try? await withTimeout(seconds: 8, {
                try await NeteaseAPI.search(
                    keyword, type: .playlists, limit: 12)
            }) {
                group.nativePlaylists = playlists.playlists ?? []
            }
        } catch is CancellationError {
            // silent, like other sources
        } catch {
            if (error as? URLError)?.code != .cancelled {
                group.errorMessage = error.localizedDescription
            }
        }
        return group
    }

    @MainActor
    private static func pluginGroups(keyword: String) async
        -> [PlatformResultGroup] {
        var groups: [PlatformResultGroup] = []
        for plugin in enabledPlugins(capability: .search) {
            if Task.isCancelled { break }
            groups.append(await sourceGroup(
                platformID: plugin.id,
                displayName: plugin.manifest.name) {
                try await pluginSearch(plugin: plugin, keyword: keyword)
            })
        }
        return groups
    }

    @MainActor
    private static func sourceGroup(
        platformID: String, displayName: String,
        _ work: @escaping () async throws -> PlatformSearchResult
    ) async -> PlatformResultGroup {
        do {
            let result = try await withTimeout(seconds: 8, work)
            return normalizedGroup(platformID: platformID,
                                   displayName: displayName,
                                   result: result)
        } catch is CancellationError {
            return PlatformResultGroup(platformID: platformID,
                                       displayName: displayName)
        } catch {
            if (error as? URLError)?.code == .cancelled {
                return PlatformResultGroup(platformID: platformID,
                                           displayName: displayName)
            }
            RunLogStore.shared.log(
                "平台搜索失败（\(displayName)）：\(error.localizedDescription)",
                level: .warning, category: "platforms")
            return PlatformResultGroup(
                platformID: platformID, displayName: displayName,
                errorMessage: error.localizedDescription)
        }
    }

    private static func withTimeout<T: Sendable>(
        seconds: Double,
        _ work: @escaping @Sendable () async throws -> T
    ) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask { try await work() }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw URLError(.timedOut)
            }
            defer { group.cancelAll() }
            guard let first = try await group.next() else {
                throw URLError(.timedOut)
            }
            return first
        }
    }

    /// Beta17 categorized single-platform search (QQ/汽水 tabs
    /// like NetEase). Nil platform = unsupported.
    @MainActor
    static func searchCategory(platformID: String, keyword: String,
                               category: PlatformSearchCategory)
        async -> PlatformResultGroup {
        let name = displayName(for: platformID)
        if platformID == QQMusicClient.platformID {
            return await sourceGroup(platformID: platformID,
                                     displayName: name) {
                try await QQMusicClient.searchCategory(
                    keyword: keyword, category: category)
            }
        }
        return await sourceGroup(platformID: platformID,
                                 displayName: name) {
            try await SodaMusicClient.searchCategory(
                keyword: keyword, category: category)
        }
    }

    /// Artist page tracks, all of them: no unsigned
    /// singer-song-list endpoint answered for either platform
    /// (probed 2026-12-25), so QQ pages the name search to
    /// exhaustion (50/page, search relevance = hot order,
    /// exact singer-mid match when rows carry it) and 汽水
    /// expands the artist's albums (see
    /// `SodaMusicClient.artistTracks`). Only rows actually by
    /// that artist — never unrelated search hits. Order is
    /// the server's, preserved; dedupe keeps first occurrence.
    @MainActor
    static func artistTracks(_ artist: PlatformArtistRef) async throws
        -> [PlatformTrackRef] {
        if artist.platformID == QQMusicClient.platformID {
            return try await qqArtistTracks(artist)
        }
        if artist.platformID == SodaMusicClient.platformID {
            // No unfiltered search fallback: empty means
            // no trusted hit, not "show anything".
            return try await SodaMusicClient.artistTracks(
                name: artist.name, artistID: artist.artistID,
                trackCount: artist.trackCount)
        }
        let result: PlatformSearchResult
        do {
            // Beta26: plugin artist page searches that plugin,
            // never falls through to 汽水音乐.
            let groups = await search(
                keyword: artist.name, includeQQ: false,
                includePlugins: true)
            result = PlatformSearchResult(
                tracks: groups.first {
                    $0.platformID == artist.platformID
                }?.tracks ?? [])
        }
        return result.tracks.filter { ref in
            ref.artist.split(separator: "/").contains {
                $0.trimmingCharacters(in: .whitespaces)
                    .caseInsensitiveCompare(artist.name) == .orderedSame
            }
        }
    }

    /// QQ artist songs paged to exhaustion. Stops when a page
    /// comes back short/empty, two pages in a row add no new
    /// song by this artist (search relevance has drifted past
    /// them), the known track count is reached, or a bounded
    /// page cap derived from that count. A later page failing
    /// (e.g. risk-filtered) keeps the songs already fetched.
    @MainActor
    private static func qqArtistTracks(_ artist: PlatformArtistRef)
        async throws -> [PlatformTrackRef] {
        let pageSize = 50
        let target = artist.trackCount ?? 0
        let maxPages = min(60, max(10, target / pageSize + 6))
        var tracks: [PlatformTrackRef] = []
        var seen = Set<String>()
        var useIDMatch: Bool?
        var stalePages = 0
        for page in 1...maxPages {
            let result: PlatformSearchResult
            do {
                result = try await QQMusicClient.searchSongs(
                    keyword: artist.name, page: page,
                    pageSize: pageSize)
            } catch {
                if page == 1 { throw error }
                RunLogStore.shared.log(
                    "QQ歌手歌曲第\(page)页失败，已保留前\(tracks.count)首：\(error.localizedDescription)",
                    level: .warning, category: "qqmusic")
                break
            }
            if result.tracks.isEmpty { break }
            if useIDMatch == nil {
                useIDMatch = result.tracks.contains {
                    ($0.extra?["artistIDs"] ?? "")
                        .split(separator: ",")
                        .contains { $0 == artist.artistID }
                }
            }
            var added = 0
            for ref in result.tracks {
                let ids = (ref.extra?["artistIDs"] ?? "")
                    .split(separator: ",").map(String.init)
                let exactName = ref.artist.split(separator: "/")
                    .contains {
                        $0.trimmingCharacters(in: .whitespaces)
                            .caseInsensitiveCompare(artist.name)
                            == .orderedSame
                    }
                // Singer mid wins; rows carrying other mids
                // are not this artist even if name matches.
                let mine = useIDMatch == true
                    ? (ids.isEmpty ? exactName
                       : ids.contains(artist.artistID))
                    : exactName
                guard mine, seen.insert(ref.id).inserted
                else { continue }
                tracks.append(ref)
                added += 1
            }
            if target > 0, tracks.count >= target { break }
            if result.tracks.count < pageSize { break }
            stalePages = added == 0 ? stalePages + 1 : 0
            if stalePages >= 2 { break }
        }
        return tracks
    }

    @MainActor
    private static func validatedDetail(
        _ result: PlatformPlaylistResult,
        ref: PlatformPlaylistRef
    ) throws -> PlatformPlaylistResult {
        guard let playlist = result.playlist else {
            return result
        }
        func bare(_ id: String) -> String {
            for prefix in ["album:", "top:"] {
                if id.hasPrefix(prefix) {
                    return String(id.dropFirst(prefix.count))
                }
            }
            return id
        }
        guard bare(playlist.playlistID) == bare(ref.playlistID),
              playlist.platformID == ref.platformID else {
            throw QQMusicClient.ClientError.badResponse
        }
        return result
    }

    static func playlistDetail(ref: PlatformPlaylistRef) async throws -> PlatformPlaylistResult {
        if ref.platformID == QQMusicClient.platformID {
            if ref.playlistID.hasPrefix("album:") {
                return try await QQMusicClient.albumDetail(
                    mid: String(ref.playlistID.dropFirst(6)))
            }
            if ref.playlistID.hasPrefix("top:") {
                return try await QQMusicClient.toplistDetail(
                    id: String(ref.playlistID.dropFirst(4)))
            }
            return try validatedDetail(
                try await QQMusicClient.playlistDetail(
                    id: ref.playlistID,
                    expectedAccountID: ref.extra?["accountID"]),
                ref: ref)
        }
        if ref.platformID == SodaMusicClient.platformID {
            if ref.playlistID.hasPrefix("album:") {
                // No unsigned album-detail endpoint (404 probed
                // 2026-12-25): the album page is the album's own
                // tracks from search. Prefer the exact album id,
                // then album name + this artist, so a same-name
                // album by another artist never mixes in.
                let albumKey = String(ref.playlistID.dropFirst(6))
                let keyword = ref.title.isEmpty ? albumKey : ref.title
                let result = try await SodaMusicClient.searchSongs(
                    keyword: keyword)
                let byID = result.tracks.filter {
                    $0.extra?["albumID"] == albumKey
                }
                let wantedArtists = Set(
                    (ref.artistName ?? "")
                        .split(separator: "/")
                        .map {
                            $0.trimmingCharacters(in: .whitespaces)
                                .lowercased()
                        }
                        .filter { !$0.isEmpty })
                let byAlbumAndArtist = result.tracks.filter { track in
                    guard track.album == keyword,
                          !wantedArtists.isEmpty else { return false }
                    let trackArtists = Set(
                        track.artist.split(separator: "/").map {
                            $0.trimmingCharacters(in: .whitespaces)
                                .lowercased()
                        })
                    return !wantedArtists.isDisjoint(with: trackArtists)
                }
                // No album-name-only / unfiltered fallback:
                // same-name album by another artist must
                // not mix in; empty = no trusted hit.
                let mine = !byID.isEmpty ? byID : byAlbumAndArtist
                return PlatformPlaylistResult(
                    playlist: ref, tracks: mine)
            }
            return try validatedDetail(
                try await SodaMusicClient.playlistDetail(
                    id: ref.playlistID,
                    expectedAccountID: ref.extra?["accountID"]),
                ref: ref)
        }
        guard let plugin = PluginManager.shared.plugin(id: ref.platformID),
              plugin.isEnabled else {
            throw QQMusicClient.ClientError.badResponse
        }
        let payload = try jsonPayload(PlatformPlaylistRequest(playlistID: ref.playlistID))
        let data = try await PluginRuntime.shared.platformRequest(
            plugin: plugin, capability: .playlist, payload: payload)
        var result = try JSONDecoder().decode(PlatformPlaylistResult.self, from: data)
        if var pl = result.playlist { pl.platformID = plugin.id; result.playlist = pl }
        result.tracks = result.tracks.map { track in
            var track = track
            track.platformID = plugin.id
            return track
        }
        return try validatedDetail(result, ref: ref)
    }

    /// Comments for a platform track: QQ by numeric song id, plugins via
    /// their `comments` handler. Nil when the platform has no comment
    /// capability (UI shows an empty state).
    @MainActor
    static func comments(ref: PlatformTrackRef, page: Int,
                         pageSize: Int) async throws -> PlatformCommentsResult? {
        if ref.platformID == QQMusicClient.platformID {
            guard let songID = ref.extra?["songID"] else { return nil }
            return try await QQMusicClient.comments(
                songID: songID, page: page, pageSize: pageSize)
        }
        guard let plugin = PluginManager.shared.plugin(id: ref.platformID),
              plugin.isEnabled,
              plugin.manifest.capabilities.contains(.comments) else {
            return nil
        }
        let payload = try jsonPayload(PlatformCommentsRequest(
            trackID: ref.trackID, page: page + 1, pageSize: pageSize))
        let data = try await PluginRuntime.shared.platformRequest(
            plugin: plugin, capability: .comments, payload: payload)
        return try JSONDecoder().decode(PlatformCommentsResult.self, from: data)
    }

    // MARK: - Lyrics (own platform only, Beta36)

    /// Lyrics for a platform track from its own platform
    /// only (Beta36 user rule: 从对应的软件里提取歌词）.
    /// There is deliberately no cross-platform fallback:
    /// 汽水音乐 had no lyric path, so its songs fell
    /// through to a QQ音乐 title search and showed
    /// QQ音乐 lyrics under a Soda track.
    @MainActor
    static func platformLyrics(ref: PlatformTrackRef) async -> PlatformLyricsResult? {
        if ref.platformID == QQMusicClient.platformID {
            return try? await QQMusicClient.lyrics(songMid: ref.trackID)
        }
        if ref.platformID == SodaMusicClient.platformID {
            return await SodaMusicClient.lyrics(ref: ref)
        }
        guard let plugin = PluginManager.shared.plugin(id: ref.platformID),
              plugin.isEnabled,
              plugin.manifest.capabilities.contains(.lyrics),
              let payload = try? jsonPayload(PlatformLyricsRequest(
                trackID: ref.trackID, title: ref.title, artist: ref.artist)),
              let data = try? await PluginRuntime.shared.platformRequest(
                plugin: plugin, capability: .lyrics, payload: payload)
        else { return nil }
        return try? JSONDecoder().decode(PlatformLyricsResult.self, from: data)
    }

    static func parsedLyrics(from result: PlatformLyricsResult) -> ParsedLyrics? {
        guard !result.lyric.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                || !(result.verbatim ?? "")
                    .trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        let response = LyricResponse(
            lrc: .init(lyric: result.lyric),
            tlyric: result.translation.map { .init(lyric: $0) },
            romalrc: nil,
            yrc: result.verbatim.map { .init(lyric: $0) },
            ytlrc: nil, yromalrc: nil,
            lyricUser: nil, transUser: nil, nolyric: nil, uncollected: nil)
        let parsed = LyricsParser.parse(response)
        return parsed.isEmpty ? nil : parsed
    }

    // MARK: - Plugin payloads

    private static func pluginSearch(plugin: InstalledPlugin,
                                     keyword: String) async throws -> PlatformSearchResult {
        let payload = try jsonPayload(PlatformSearchRequest(keyword: keyword))
        let data = try await PluginRuntime.shared.platformRequest(
            plugin: plugin, capability: .search, payload: payload)
        return try JSONDecoder().decode(PlatformSearchResult.self, from: data)
    }

    private static func jsonPayload<T: Encodable>(_ value: T) throws -> [String: Any] {
        let data = try JSONEncoder().encode(value)
        let object = try JSONSerialization.jsonObject(with: data)
        return object as? [String: Any] ?? [:]
    }
}
