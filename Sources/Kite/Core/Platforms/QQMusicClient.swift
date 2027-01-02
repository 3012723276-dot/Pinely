import Foundation
import CryptoKit
import Compression

/// Stage 5: built-in QQ Music platform, reimplemented against QQ's public
/// web endpoints (the same shapes the y.qq.com web player uses). Parsing
/// is deliberately tolerant — QQ renames fields between endpoint
/// generations (`mid` vs `songmid`, `name` vs `songname`) — and every
/// parser is a pure function over `Data` so tests can pin the shapes.
///
/// No credentials are required for search/browse/lyrics. Playback URLs
/// come from the vkey service; the QR-login cookie (see
/// `PlatformAccountStore`) is attached when present so VIP tracks the
/// user is entitled to can resolve. The cookie never enters logs or the
/// plugin sandbox.
enum QQMusicClient {
    static let platformID = "qqmusic"
    static let displayName = String(localized: "QQ音乐")

    /// g_tk derived from the stored session key (p_skey/qm_keyst);
    /// 5381 when signed out. Signed requests need the real value.
    static var gTK: Int32 {
        gTK(cookie: PlatformAccountStore.storedQQCookie ?? "")
    }

    static func gTK(cookie: String) -> Int32 {
        let fields = PlatformAccountStore.cookieFields(cookie)
        for key in ["qm_keyst", "qqmusic_key", "p_skey", "skey"] {
            if let value = fields[key] { return QQQRLoginClient.gTK(value) }
        }
        return 5381
    }

    enum ClientError: LocalizedError {
        case badResponse
        case httpStatus(Int)
        case apiCode(Int)
        case noPlayableURL
        case searchBlocked(String)

        var errorDescription: String? {
            switch self {
            case .badResponse: return String(localized: "QQ音乐接口返回异常")
            case .httpStatus(let code):
                return String(format: String(localized:
                    "QQ音乐接口返回异常（HTTP %lld）"), Int64(code))
            case .apiCode(let code):
                return String(format: String(localized:
                    "QQ音乐接口返回异常（code %lld）"), Int64(code))
            case .noPlayableURL: return String(localized: "QQ音乐未能提供播放地址（可能需要登录或会员）")
            case .searchBlocked(let what):
                return String(format: String(localized:
                    "QQ%@搜索被风控拦截，暂时搜不到结果，请稍后重试；未登录的话先登录QQ音乐再试"), what)
            }
        }
    }

    /// musicu comm block with the signed-in identity when present;
    /// the desktop search module filters anonymous requests
    /// (is_filter < 0, empty lists) when these fields are missing.
    static func musicuComm() -> [String: Any] {
        musicuComm(cookie: PlatformAccountStore.storedQQCookie ?? "")
    }

    /// Comm identity from one specific account's cookie, so
    /// a queued report for account A never carries B's
    /// uin/g_tk/authst after a switch.
    static func musicuComm(cookie: String) -> [String: Any] {
        let uin = Int(PlatformAccountStore.parseUin(cookie) ?? "") ?? 0
        let token = gTK(cookie: cookie)
        return ["ct": 24, "cv": 4747474, "format": "json",
                "inCharset": "utf-8", "outCharset": "utf-8",
                "notice": 0, "platform": "yqq.json",
                "needNewCode": 1, "uin": uin,
                "g_tk_new_20200303": Int(token), "g_tk": Int(token)]
    }

    // MARK: - Search / browse

    /// One musicu search answer with its risk-filter shape kept
    /// apart from a genuine no-match: the filter answers HTTP 200
    /// with empty lists, req_1.code=2001 and meta.is_filter<0
    /// (verified live on Android 2026-12-26). Throwing on that
    /// code before any fallback runs was why QQ歌手 search came
    /// back empty while smartbox still had the singer.
    struct MusicuSearchOutcome {
        var result: PlatformSearchResult
        var code: Int?
        var isFilter: Int?

        var empty: Bool {
            result.tracks.isEmpty && result.artists.isEmpty
                && result.albums.isEmpty && result.playlists.isEmpty
        }
        var filtered: Bool {
            empty && (code == 2001 || (isFilter ?? 0) < 0)
        }
        /// Filtered, or an error code with nothing usable.
        var blocked: Bool {
            filtered || (empty && code != nil && code != 0)
        }
    }

    /// ag-1 search with one anonymous retry when the first
    /// answer is risk-filtered empty: the filter can be bound
    /// to the stored session (or simply transient), and search
    /// needs no login, so a cookie-free retry often answers
    /// normally. Raw code/is_filter go to the log; cookie
    /// values never do.
    private static func musicuSearchParsed(
        keyword: String, page: Int, pageSize: Int, searchType: Int
    ) async throws -> MusicuSearchOutcome {
        let first = try parseMusicuSearchOutcome(
            try await musicuSearch(keyword: keyword, page: page,
                                   pageSize: pageSize,
                                   searchType: searchType,
                                   useCookie: true))
        guard first.blocked else { return first }
        await logFailure(
            "QQ搜索被风控过滤（search_type=\(searchType)，code=\(first.code.map(String.init) ?? "无")，is_filter=\(first.isFilter.map(String.init) ?? "无")），改用匿名请求重试一次")
        guard let retryData = try? await musicuSearch(
                keyword: keyword, page: page, pageSize: pageSize,
                searchType: searchType, useCookie: false),
              let retry = try? parseMusicuSearchOutcome(retryData)
        else { return first }
        if retry.blocked {
            await logFailure(
                "QQ搜索匿名重试仍被过滤（search_type=\(searchType)，code=\(retry.code.map(String.init) ?? "无")，is_filter=\(retry.isFilter.map(String.init) ?? "无")）")
        } else {
            await logInfo("QQ搜索匿名重试成功（search_type=\(searchType)）")
        }
        return retry
    }

    /// Beta12: the legacy soso endpoints now answer 500 /
    /// code -3003 unsigned, so search moved to musicu's desktop
    /// search module (the one the current web player uses), with
    /// the stored cookie attached by `fetch`. When musicu still
    /// filters the result list empty, smartbox — verified live —
    /// supplies a small unpaged fallback instead of an error or
    /// fake results.
    static func searchSongs(keyword: String, page: Int = 1,
                            pageSize: Int = 30) async throws -> PlatformSearchResult {
        let outcome = try await musicuSearchParsed(
            keyword: keyword, page: page, pageSize: pageSize,
            searchType: 0)
        var result = outcome.result
        if result.tracks.isEmpty, page == 1 {
            if outcome.blocked {
                await logFailure(
                    "QQ音乐搜索结果为空（code=\(outcome.code.map(String.init) ?? "无")，is_filter=\(outcome.isFilter.map(String.init) ?? "无")），改用智能提示兜底")
            }
            if var fallback = await smartboxFallback(keyword: keyword),
               !fallback.tracks.isEmpty {
                // smartbox rows lack media_mid/album/duration/cover:
                // enrich each via song detail (verified live
                // 2026-12-24) so playback and rows are complete.
                fallback.tracks = await enrichedTracks(fallback.tracks)
                if fallback.playlists.isEmpty {
                    fallback.playlists = result.playlists
                }
                if fallback.artists.isEmpty {
                    fallback.artists = result.artists
                }
                if fallback.albums.isEmpty {
                    fallback.albums = result.albums
                }
                return fallback
            }
            if outcome.blocked {
                throw ClientError.searchBlocked("音乐")
            }
        } else if result.tracks.isEmpty, outcome.blocked {
            // A filtered later page is not "no more results".
            throw ClientError.searchBlocked("音乐")
        }
        return result
    }

    static func searchPlaylists(keyword: String, page: Int = 0,
                                pageSize: Int = 20) async throws -> [PlatformPlaylistRef] {
        let outcome = try await musicuSearchParsed(
            keyword: keyword, page: page + 1, pageSize: pageSize,
            searchType: 3)
        if outcome.result.playlists.isEmpty, outcome.blocked {
            // Smartbox carries no playlists: say the search was
            // blocked instead of returning a fake empty shelf.
            throw ClientError.searchBlocked("歌单")
        }
        return outcome.result.playlists
    }

    /// Beta17 categorized search, same tabs as NetEase
    /// （综合/单曲/歌手/专辑/歌单）. Verified live 2026-12-25:
    /// search_type 0=song 1=singer 2=album 3=songlist, each
    /// fills only its own body list. 综合 fans out to all four
    /// with small pages; a category tab pages its own type.
    static func searchCategory(keyword: String,
                               category: PlatformSearchCategory)
        async throws -> PlatformSearchResult {
        switch category {
        case .all:
            // One part blocked must not fail the whole
            // 综合 page when other parts answered.
            async let songsTask: PlatformSearchResult? = {
                try? await searchSongs(keyword: keyword,
                                       pageSize: 12)
            }()
            async let artists = searchCategoryPart(
                keyword: keyword, searchType: 1)
            async let albums = searchCategoryPart(
                keyword: keyword, searchType: 2)
            async let playlists = searchCategoryPart(
                keyword: keyword, searchType: 3)
            let songsResult = await songsTask
            let artistResult = await artists
            let albumResult = await albums
            let playlistResult = await playlists
            if songsResult == nil,
               artistResult.artists.isEmpty,
               albumResult.albums.isEmpty,
               playlistResult.playlists.isEmpty {
                throw ClientError.searchBlocked("综合")
            }
            var result = songsResult ?? PlatformSearchResult()
            if result.artists.isEmpty {
                result.artists = artistResult.artists
            }
            if result.albums.isEmpty {
                result.albums = albumResult.albums
            }
            if result.playlists.isEmpty {
                result.playlists = playlistResult.playlists
            }
            return result
        case .songs:
            return try await searchSongs(keyword: keyword, pageSize: 50)
        case .artists, .albums, .playlists:
            let type = category == .artists ? 1
                : category == .albums ? 2 : 3
            let outcome = try await musicuSearchParsed(
                keyword: keyword, page: 1, pageSize: 50,
                searchType: type)
            var result = outcome.result
            let wantedEmpty = category == .artists
                ? result.artists.isEmpty
                : category == .albums
                    ? result.albums.isEmpty
                    : result.playlists.isEmpty
            guard wantedEmpty, outcome.blocked else { return result }
            if category == .playlists {
                throw ClientError.searchBlocked("歌单")
            }
            // 歌手/专辑 have a smartbox fallback; use it before
            // giving up, and only then report the block.
            if let fallback = await smartboxFallback(keyword: keyword) {
                if category == .artists {
                    result.artists = fallback.artists
                } else {
                    result.albums = fallback.albums
                }
            }
            let stillEmpty = category == .artists
                ? result.artists.isEmpty : result.albums.isEmpty
            if stillEmpty {
                throw ClientError.searchBlocked(
                    category == .artists ? "歌手" : "专辑")
            }
            return result
        }
    }

    /// One 综合-tab part. Failures degrade to an empty part
    /// (the songs part still stands) but are logged; a filtered
    /// 歌手/专辑 part tops up from smartbox.
    private static func searchCategoryPart(
        keyword: String, searchType: Int
    ) async -> PlatformSearchResult {
        let outcome: MusicuSearchOutcome
        do {
            outcome = try await musicuSearchParsed(
                keyword: keyword, page: 1, pageSize: 10,
                searchType: searchType)
        } catch {
            await logFailure(
                "QQ综合搜索分项失败（search_type=\(searchType)）：\(error.localizedDescription)，该分项暂空")
            return PlatformSearchResult()
        }
        guard outcome.blocked else { return outcome.result }
        if searchType == 1 || searchType == 2,
           let fallback = await smartboxFallback(keyword: keyword) {
            var filled = outcome.result
            if filled.artists.isEmpty {
                filled.artists = fallback.artists
            }
            if filled.albums.isEmpty {
                filled.albums = fallback.albums
            }
            if !filled.artists.isEmpty || !filled.albums.isEmpty {
                return filled
            }
        }
        await logFailure(
            "QQ综合搜索分项被风控过滤且无兜底（search_type=\(searchType)，code=\(outcome.code.map(String.init) ?? "无")，is_filter=\(outcome.isFilter.map(String.init) ?? "无")）")
        return outcome.result
    }

    /// Encrypted ag-1 channel (musics.fcg): the plaintext
    /// musicu.fcg search is risk-filtered empty (is_filter < 0)
    /// with or without a cookie — verified live 2026-12-24 —
    /// while the web player's encrypted channel answers normally.
    /// Envelope carries only req_1 (a comm block gets it
    /// filtered); body is AES-128-GCM, reply XOR-obfuscated.
    /// Constants are the public web player's, reimplemented.
    private static func musicuSearch(keyword: String, page: Int,
                                     pageSize: Int,
                                     searchType: Int = 0,
                                     useCookie: Bool = true) async throws -> Data {
        let plain = try JSONSerialization.data(withJSONObject: [
            "req_1": [
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": [
                    "remoteplace": "txt.mqq.all",
                    "searchid": String(Int64(
                        Date().timeIntervalSince1970 * 1000)),
                    "search_type": searchType,
                    "query": keyword,
                    "page_num": page,
                    "num_per_page": pageSize,
                ],
            ],
        ])
        let millis = Int64(Date().timeIntervalSince1970 * 1000)
        var components = URLComponents(
            string: "https://u.y.qq.com/cgi-bin/musics.fcg")!
        components.queryItems = [
            .init(name: "_", value: String(millis)),
            .init(name: "encoding", value: "ag-1"),
            .init(name: "sign", value: Self.ag1Sign(plain)),
        ]
        var request = URLRequest(url: components.url!)
        request.httpMethod = "POST"
        request.setValue("text/plain", forHTTPHeaderField: "Content-Type")
        request.setValue("application/octet-stream",
                         forHTTPHeaderField: "Accept")
        request.setValue("https://y.qq.com", forHTTPHeaderField: "Origin")
        request.httpBody = try Self.ag1Encrypt(plain)
        let data = try await fetch(request, useCookie: useCookie)
        // Plain JSON replies (errors) pass through; encrypted
        // replies decrypt to the same JSON shape.
        if (try? JSONSerialization.jsonObject(with: data)) != nil {
            return data
        }
        return Self.ag1Decrypt(data)
    }

    static func ag1Sign(_ plain: Data) -> String {
        let hex = Insecure.SHA1.hash(data: plain)
            .map { String(format: "%02X", $0) }.joined()
        let chars = Array(hex)
        func pick(_ indices: [Int]) -> String {
            // Index 40 falls off the 40-char hex digest; the web
            // player's JS yields undefined there and join drops it.
            String(indices.compactMap {
                $0 < chars.count ? chars[$0] : nil
            })
        }
        let part1 = pick([23, 14, 6, 36, 16, 40, 7, 19])
        let part2 = pick([16, 1, 32, 12, 19, 27, 8, 5])
        let mask: [UInt8] = [89, 39, 179, 150, 218, 82, 58, 252, 177,
                             52, 186, 123, 120, 64, 242, 133, 143,
                             161, 121, 179]
        let digest = Array(Insecure.SHA1.hash(data: plain))
        let xored = Data(zip(digest, mask).map { $0 ^ $1 })
        let b64 = xored.base64EncodedString()
            .filter { !"/+=".contains($0) }
        return ("zzc" + part1 + b64 + part2).lowercased()
    }

    static func ag1Encrypt(_ plain: Data) throws -> Data {
        let key = SymmetricKey(data: Data([
            0xbd, 0x30, 0x5f, 0x10, 0xd0, 0xff, 0x74, 0xb6,
            0xef, 0x54, 0xda, 0xb8, 0x35, 0xb5, 0xe1, 0xcf,
        ]))
        let sealed = try AES.GCM.seal(plain, using: key)
        guard let combined = sealed.combined else {
            throw ClientError.badResponse
        }
        return Data(combined.base64EncodedString().utf8)
    }

    static func ag1Decrypt(_ data: Data) -> Data {
        let key: [UInt8] = [122, 63, 140, 29, 94, 155, 47, 10, 108,
                            77, 126, 139, 31, 58, 92, 157, 14, 43,
                            111, 74, 129]
        return Data(data.enumerated().map {
            $0.element ^ key[$0.offset % key.count]
        })
    }

    private static func smartboxSearch(keyword: String,
                                       useCookie: Bool = true) async throws
        -> PlatformSearchResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg")!
        components.queryItems = [
            .init(name: "key", value: keyword),
            .init(name: "format", value: "json"),
            .init(name: "g_tk", value: useCookie ? String(gTK) : "5381"),
        ]
        return try parseSmartboxSearch(
            try await fetch(components.url!, useCookie: useCookie))
    }

    /// Smartbox with an anonymous second attempt when the
    /// signed-in attempt fails or comes back empty (same
    /// poisoned-session escape as the ag-1 retry). Nil only
    /// when both attempts yield nothing; failures are logged.
    private static func smartboxFallback(keyword: String) async
        -> PlatformSearchResult? {
        func relevant(_ result: PlatformSearchResult)
            -> PlatformSearchResult {
            // True-empty searches must not surface
            // unrelated smartbox suggestions as results.
            let key = PlaybackSourceMatcher.normalized(keyword)
            guard !key.isEmpty else { return result }
            func hit(_ fields: [String]) -> Bool {
                fields.contains {
                    let field = PlaybackSourceMatcher
                        .normalized($0)
                    return !field.isEmpty
                        && (field.contains(key)
                            || key.contains(field))
                }
            }
            var filtered = result
            filtered.tracks = result.tracks.filter {
                hit([$0.title, $0.artist, $0.album ?? ""])
            }
            filtered.artists = result.artists.filter {
                hit([$0.name])
            }
            filtered.albums = result.albums.filter {
                hit([$0.title, $0.artistName ?? ""])
            }
            filtered.playlists = result.playlists.filter {
                hit([$0.title])
            }
            return filtered
        }
        func usable(_ result: PlatformSearchResult?) -> Bool {
            guard let result else { return false }
            let filtered = relevant(result)
            return !filtered.tracks.isEmpty
                || !filtered.artists.isEmpty
                || !filtered.albums.isEmpty
        }
        let first = try? await smartboxSearch(keyword: keyword,
                                              useCookie: true)
        if usable(first) { return first.map(relevant) }
        guard PlatformAccountStore.storedQQCookie != nil else {
            return first.map(relevant)
        }
        let retry = try? await smartboxSearch(keyword: keyword,
                                              useCookie: false)
        return usable(retry) ? retry.map(relevant)
            : first.map(relevant)
    }

    private static func logFailure(_ message: String) async {
        await MainActor.run {
            RunLogStore.shared.log(message, level: .warning,
                                   category: "qqmusic")
        }
    }

    private static func logInfo(_ message: String) async {
        await MainActor.run {
            RunLogStore.shared.log(message, level: .info,
                                   category: "qqmusic")
        }
    }

    static func playlistDetail(id: String,
                               expectedAccountID: String? = nil) async throws -> PlatformPlaylistResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg")!
        components.queryItems = [
            .init(name: "type", value: "1"),
            .init(name: "json", value: "1"),
            .init(name: "utf8", value: "1"),
            .init(name: "onlysong", value: "0"),
            .init(name: "new_format", value: "1"),
            .init(name: "disstid", value: id),
            .init(name: "format", value: "json"),
            .init(name: "g_tk", value: String(gTK)),
            .init(name: "loginUin", value: "0"),
            .init(name: "hostUin", value: "0"),
            .init(name: "inCharset", value: "utf8"),
            .init(name: "outCharset", value: "utf-8"),
            .init(name: "notice", value: "0"),
            .init(name: "platform", value: "yqq.json"),
            .init(name: "needNewCode", value: "0"),
        ]
        let data = try await fetch(components.url!,
                                   expectedAccountID: expectedAccountID)
        return try parsePlaylistDetail(data, playlistID: id)
    }

    struct Toplist: Identifiable, Hashable {
        var id: String
        var title: String
        var coverURL: String?
        var preview: [String]
    }

    static func toplists() async throws -> [Toplist] {
        var components = URLComponents(
            string: "https://c.y.qq.com/v8/fcg-bin/fcg_myqq_toplist.fcg")!
        components.queryItems = [
            .init(name: "format", value: "json"),
            .init(name: "g_tk", value: String(gTK)),
            .init(name: "uin", value: "0"),
            .init(name: "inCharset", value: "utf-8"),
            .init(name: "outCharset", value: "utf-8"),
            .init(name: "notice", value: "0"),
            .init(name: "platform", value: "h5"),
            .init(name: "needNewCode", value: "1"),
        ]
        let data = try await fetch(components.url!)
        return try parseToplists(data)
    }

    static func toplistDetail(id: String) async throws -> PlatformPlaylistResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg")!
        components.queryItems = [
            .init(name: "tpl", value: "3"),
            .init(name: "page", value: "detail"),
            .init(name: "topid", value: id),
            .init(name: "type", value: "top"),
            .init(name: "song_begin", value: "0"),
            .init(name: "song_num", value: "100"),
            .init(name: "g_tk", value: String(gTK)),
            .init(name: "loginUin", value: "0"),
            .init(name: "hostUin", value: "0"),
            .init(name: "format", value: "json"),
            .init(name: "inCharset", value: "utf8"),
            .init(name: "outCharset", value: "utf-8"),
            .init(name: "notice", value: "0"),
            .init(name: "platform", value: "yqq.json"),
            .init(name: "needNewCode", value: "0"),
        ]
        let data = try await fetch(components.url!)
        return try parseToplistDetail(data, toplistID: id)
    }

    // MARK: - Playback / lyrics / comments

    /// Quality ladder for the vkey `filename` parameter, best
    /// first. QQ音乐's own tiers, really requested by filename
    /// prefix (interface shapes from public measurements,
    /// reimplemented; anonymous vkey probes 2026-12-25 confirm
    /// the endpoint answers per-filename, result 104003 without
    /// an entitled session):
    /// 臻品全景声 Q001/Q000.flac → 臻品音质 AI00/RS01.flac →
    /// SQ无损 F000.flac → HQ M800.mp3 → NAC TL01.nac →
    /// 标准 M500.mp3/C400.m4a → 默认 (no filename).
    static func vkeyFilenames(mediaMid: String, quality: String) -> [String] {
        vkeyAttempts(mediaMid: mediaMid, quality: quality)
            .compactMap(\.filename)
    }

    /// Beta16: one rung of the downgrade ladder. `filename == nil`
    /// is the last rung — no filename, QQ's default stream.
    struct VkeyAttempt: Equatable {
        var quality: String
        var filename: String?
    }

    /// Downgrade ladder from the requested QQ tier down. A lower
    /// requested tier starts at that rung (never asks above what
    /// the user picked); legacy stored tiers map onto QQ rungs
    /// (hires → RS01 inside 臻品音质， higher → 标准）; an unknown
    /// quality falls back to 标准 → 默认. NAC is only requested
    /// when NAC itself is picked — downgrading from HQ must not
    /// land on the proprietary .nac codec AVPlayer cannot decode
    /// when 标准 is right below it.
    static func vkeyAttempts(mediaMid: String,
                             quality: String) -> [VkeyAttempt] {
        let ladder: [VkeyAttempt] = [
            .init(quality: "atmos", filename: "Q001\(mediaMid).flac"),
            .init(quality: "atmos", filename: "Q000\(mediaMid).flac"),
            .init(quality: "zhenpin", filename: "AI00\(mediaMid).flac"),
            .init(quality: "zhenpin", filename: "RS01\(mediaMid).flac"),
            .init(quality: "lossless", filename: "F000\(mediaMid).flac"),
            .init(quality: "exhigh", filename: "M800\(mediaMid).mp3"),
            .init(quality: "nac", filename: "TL01\(mediaMid).nac"),
            .init(quality: "standard", filename: "M500\(mediaMid).mp3"),
            .init(quality: "standard", filename: "C400\(mediaMid).m4a"),
        ]
        let start: Int
        switch quality {
        case "atmos": start = 0
        case "zhenpin": start = 2
        case "hires": start = 3
        case "lossless": start = 4
        case "exhigh": start = 5
        case "nac": start = 6
        default: start = 7 // standard / higher / unknown
        }
        return ladder[start...].filter {
            quality == "nac" || $0.quality != "nac"
        } + [VkeyAttempt(quality: "默认", filename: nil)]
    }

    struct VkeyResolution: Equatable {
        var url: URL
        /// Rung that succeeded ("hires" … "standard" / "默认").
        var quality: String
        var filename: String?
        /// Rungs that failed before the success, best first;
        /// empty when the requested quality worked first try.
        var failedQualities: [String]
    }

    /// Every rung failed; carries the per-rung reasons for the log.
    struct VkeyDowngradeFailure: Error {
        var reasons: [String]
    }

    /// Beta16: sequential downgrade — request one rung, and only
    /// when it fails ask for the next one down. The previous
    /// concurrent fan-out fired every rung at once; on device a
    /// Hi-Res request that QQ would not serve still ended with
    /// the whole QQ source abandoned (playback jumped to another
    /// source) instead of settling on a lower QQ rung. Stops at
    /// the first success (lower rungs are never requested) and
    /// throws only after the 默认 rung also fails, so the caller
    /// switches source only when QQ truly has nothing. A
    /// cancelled task (track switch / stale prefetch) aborts
    /// instead of walking the rest of the ladder.
    static func resolveVkeySequentially(
        attempts: [VkeyAttempt],
        fetch: (String?) async throws -> URL
    ) async throws -> VkeyResolution {
        var failedQualities: [String] = []
        var reasons: [String] = []
        for attempt in attempts {
            do {
                let url = try await fetch(attempt.filename)
                return VkeyResolution(
                    url: url, quality: attempt.quality,
                    filename: attempt.filename,
                    failedQualities: failedQualities)
            } catch {
                if error is CancellationError || Task.isCancelled {
                    throw CancellationError()
                }
                failedQualities.append(attempt.quality)
                let name = attempt.filename ?? "默认"
                reasons.append(
                    "\(attempt.quality)（\(name)）: "
                    + error.localizedDescription)
            }
        }
        throw VkeyDowngradeFailure(reasons: reasons)
    }

    static func playbackURL(ref: PlatformTrackRef, quality: String) async throws -> URL {
        // smartbox-sourced refs may still lack media_mid (older
        // queues/favorites): complete from song detail first,
        // otherwise vkey filenames are built from the wrong mid
        // and QQ refuses playback.
        var ref = ref
        if ref.extra?["mediaMid"] == nil,
           let full = await songDetail(mid: ref.trackID) {
            ref = full
        }
        let mediaMid = ref.extra?["mediaMid"] ?? ref.trackID
        // Beta16: sequential downgrade (see
        // resolveVkeySequentially) — one rung at a time from the
        // requested quality down to 默认, instead of Beta9's
        // concurrent fan-out of every rung. Only when every rung
        // fails does this throw, and only then does the caller
        // switch to another source.
        let trackID = ref.trackID
        do {
            let resolution = try await resolveVkeySequentially(
                attempts: vkeyAttempts(mediaMid: mediaMid,
                                       quality: quality)
            ) { filename in
                try await vkeyURL(songMid: trackID, filename: filename)
            }
            if !resolution.failedQualities.isEmpty {
                await logInfo(
                    "QQ取链降档成功 songmid=\(trackID) "
                    + "请求音质=\(quality) "
                    + "失败档=\(resolution.failedQualities.joined(separator: "→")) "
                    + "降到=\(resolution.quality)"
                    + "（\(resolution.filename ?? "默认")）")
            }
            return resolution.url
        } catch let failure as VkeyDowngradeFailure {
            let fields = PlatformAccountStore.cookieFields(
                PlatformAccountStore.storedQQCookie ?? "")
            await logFailure(
                "QQ取链失败 songmid=\(ref.trackID) mediaMid=\(mediaMid) "
                + "uin有=\(PlatformAccountStore.storedQQUin != nil) "
                + "authst有=\(fields["qm_keyst"] != nil || fields["qqmusic_key"] != nil) "
                + "cookie名=\(fields.keys.sorted().joined(separator: ",")) "
                + failure.reasons.joined(separator: "；"))
            throw ClientError.noPlayableURL
        }
    }

    /// Persistent random guid: QQ binds the issued vkey to it;
    /// a shared constant ("10000") is risk-flagged for VIP songs.
    static var vkeyGuid: String {
        let key = "qqmusicVkeyGuid"
        if let saved = SecureSecondaryStore.string(forKey: key) {
            return saved
        }
        let guid = String(Int.random(in: 100_000_000...999_999_999))
        SecureSecondaryStore.setString(guid, forKey: key)
        return guid
    }

    /// `vkey` query value of an issued purl
    /// (`…mp3?guid=…&vkey=…&uin=…`), nil when absent.
    static func extractVkey(from url: URL) -> String? {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?
            .first { $0.name == "vkey" }?
            .value
            .flatMap { $0.isEmpty ? nil : $0 }
    }

    private static let vkeyCacheKey = "qqVkeyCache.v1"
    private static let vkeyCacheLock = NSLock()

    /// Last issued vkey per songMid, persisted so a play that
    /// finishes after an app restart can still report duration
    /// with it. Bounded; the just-added entry is never evicted.
    /// Keyed by account + song: a vkey issued to account A
    /// must not ride account B's listening-time report.
    static func cacheVkey(_ vkey: String?, songMid: String,
                          uin: String? = nil,
                          defaults: UserDefaults = .standard) {
        guard let vkey, !vkey.isEmpty else { return }
        let key = "\(uin ?? PlatformAccountStore.storedQQUin ?? ""):\(songMid)"
        vkeyCacheLock.lock()
        defer { vkeyCacheLock.unlock() }
        var cache = loadVkeyCache(defaults: defaults)
        cache[key] = vkey
        while cache.count > 200,
              let victim = cache.keys.first(where: { $0 != key }) {
            cache.removeValue(forKey: victim)
        }
        saveVkeyCache(cache, defaults: defaults)
    }

    static func cachedVkey(songMid: String,
                           uin: String? = nil,
                           defaults: UserDefaults = .standard)
        -> String? {
        let key = "\(uin ?? PlatformAccountStore.storedQQUin ?? ""):\(songMid)"
        vkeyCacheLock.lock()
        defer { vkeyCacheLock.unlock() }
        return loadVkeyCache(defaults: defaults)[key]
            .flatMap { $0.isEmpty ? nil : $0 }
    }

    private static func loadVkeyCache(
        defaults: UserDefaults
    ) -> [String: String] {
        if defaults === UserDefaults.standard {
            if let data = SecureSecondaryStore.data(
                    forKey: vkeyCacheKey),
               let cache = try? JSONDecoder().decode(
                   [String: String].self, from: data) {
                return cache
            }
            // Legacy plaintext migration.
            if let legacy = defaults.dictionary(
                    forKey: vkeyCacheKey) as? [String: String] {
                saveVkeyCache(legacy, defaults: defaults)
                return legacy
            }
            return [:]
        }
        return defaults.dictionary(forKey: vkeyCacheKey)
            as? [String: String] ?? [:]
    }

    private static func saveVkeyCache(
        _ cache: [String: String], defaults: UserDefaults
    ) {
        if defaults === UserDefaults.standard {
            if let data = try? JSONEncoder().encode(cache) {
                SecureSecondaryStore.setData(
                    data, forKey: vkeyCacheKey)
            }
            defaults.removeObject(forKey: vkeyCacheKey)
        } else {
            defaults.set(cache, forKey: vkeyCacheKey)
        }
    }

    /// vkey comm in the shape the web player sends (cv 0, not the
    /// desktop-search cv): mismatched comm makes QQ answer VIP
    /// songs with an empty purl despite a valid musickey.
    static func vkeyComm(authst: String?) -> [String: Any] {
        var comm: [String: Any] = [
            "uin": Int(PlatformAccountStore.storedQQUin ?? "") ?? 0,
            "format": "json", "ct": 24, "cv": 0,
            "platform": "yqq", "needNewCode": 1,
            "g_tk": Int(gTK), "g_tk_new_20200303": Int(gTK),
        ]
        if let authst { comm["authst"] = authst }
        return comm
    }

    private static func vkeyURL(songMid: String, filename: String?) async throws -> URL {
        var param: [String: Any] = [
            "guid": vkeyGuid,
            "songmid": [songMid],
            "songtype": [0],
            "uin": PlatformAccountStore.storedQQUin ?? "0",
            "loginflag": 1,
            "platform": "20",
        ]
        if let filename { param["filename"] = [filename] }
        // VIP tracks need the membership credential in the param
        // itself (authst = musickey), not only the Cookie header,
        // and comm must carry the real uin/g_tk — with uin 0 QQ
        // treats the request as anonymous and returns an empty
        // purl for VIP songs even when the account has membership.
        let fields = PlatformAccountStore.cookieFields(
            PlatformAccountStore.storedQQCookie ?? "")
        if let authst = fields["qm_keyst"] ?? fields["qqmusic_key"] {
            param["authst"] = authst
        }
        let body: [String: Any] = [
            "req_1": [
                "module": "vkey.GetVkeyServer",
                "method": "CgiGetVkey",
                "param": param,
            ],
            "comm": vkeyComm(authst: param["authst"] as? String),
        ]
        var request = URLRequest(url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let data = try await fetch(request)
        let url = try parseVkey(data)
        // Cache the issued vkey for the Android listening-time
        // report, which carries it as the item's `vkey` attr.
        cacheVkey(extractVkey(from: url), songMid: songMid)
        // 真取链降档： QQ sometimes issues a purl whose CDN file
        // does not exist (publicly measured on RS01); handing
        // that dead link to the player fails the whole QQ source
        // instead of downgrading. A 1-byte Range probe rejects
        // only a definitive 404/410 — any other answer (including
        // a probe network error) keeps the URL.
        if await isDeadStreamURL(url) {
            throw ClientError.noPlayableURL
        }
        return url
    }

    private static func isDeadStreamURL(_ url: URL) async -> Bool {
        var request = URLRequest(url: url)
        request.timeoutInterval = 8
        request.setValue("bytes=0-0", forHTTPHeaderField: "Range")
        request.setValue("https://y.qq.com/",
                         forHTTPHeaderField: "Referer")
        request.setValue(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) "
                + "AppleWebKit/605.1.15",
            forHTTPHeaderField: "User-Agent")
        guard url.scheme == "https",
              let (_, response) = try? await PlatformAccountStore
                .cookieFreeSession().data(for: request),
              let http = response as? HTTPURLResponse
        else { return false }
        return http.statusCode == 404 || http.statusCode == 410
    }

    static func lyrics(songMid: String) async throws -> PlatformLyricsResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg")!
        components.queryItems = [
            .init(name: "songmid", value: songMid),
            .init(name: "format", value: "json"),
            .init(name: "nobase64", value: "1"),
            .init(name: "g_tk", value: String(gTK)),
            .init(name: "loginUin", value: "0"),
            .init(name: "hostUin", value: "0"),
            .init(name: "inCharset", value: "utf8"),
            .init(name: "outCharset", value: "utf-8"),
            .init(name: "notice", value: "0"),
            .init(name: "platform", value: "yqq.json"),
            .init(name: "needNewCode", value: "0"),
        ]
        let data = try await fetch(components.url!)
        return try parseLyrics(data)
    }

    static func comments(songID: String, page: Int = 0,
                         pageSize: Int = 20) async throws -> PlatformCommentsResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg")!
        components.queryItems = [
            .init(name: "biztype", value: "1"),
            .init(name: "topid", value: songID),
            .init(name: "cmd", value: "8"),
            .init(name: "pagenum", value: String(page)),
            .init(name: "pagesize", value: String(pageSize)),
            .init(name: "format", value: "json"),
        ]
        let data = try await fetch(components.url!)
        return try parseComments(data, pageSize: pageSize)
    }

    // MARK: - Signed-in user's playlists

    /// Playlists on the signed-in QQ account, split the way QQ splits
    /// them: created by the user vs collected from others.
    /// `classificationBasis` carries one log line per playlist saying
    /// why it landed in its bucket. Beta15 split `mydiss` by a
    /// per-item creator uin the payload does not carry, so every
    /// created playlist silently fell into `subscribed` and Library
    /// (which renders only `created` for QQ) showed just「我喜欢」;
    /// the basis lines make the next misclassification visible in
    /// the run log instead of silent.
    struct UserPlaylists: Equatable {
        var created: [PlatformPlaylistRef] = []
        var subscribed: [PlatformPlaylistRef] = []
        var classificationBasis: [String] = []
        var isEmpty: Bool { created.isEmpty && subscribed.isEmpty }
    }

    /// One row of musicu `GetPlaylistByUin`: the account's own
    /// created playlists (`dirID` 201 is「我喜欢」).
    struct CreatedByUinEntry: Equatable {
        var ref: PlatformPlaylistRef
        var dirID: Int?
    }

    /// The signed-in account's playlists from two sources, merged:
    /// the profile homepage (`mymusic` system lists + `mydiss`
    /// created lists) and musicu `GetPlaylistByUin`, the
    /// authoritative own-created list, which also carries private
    /// playlists the public homepage payload omits. Either source
    /// alone is enough; both failing throws the homepage error.
    /// Every playlist's classification basis is logged.
    static func userPlaylists(
        expectedAccountID: String? = nil
    ) async throws -> UserPlaylists {
        guard let uin = expectedAccountID
                ?? PlatformAccountStore.storedQQUin,
              PlatformAccountStore.qqCookie(accountID: uin) != nil
        else {
            throw ClientError.badResponse
        }
        func attempt<T>(
            _ work: @escaping () async throws -> T
        ) async -> Result<T, Error> {
            do { return .success(try await work()) }
            catch { return .failure(error) }
        }
        async let profile = attempt { try await profileHomePlaylists(uin: uin) }
        async let byUin = attempt { try await createdPlaylistsByUin(uin: uin) }
        async let collected = attempt {
            try await collectedPlaylists(uin: uin)
        }
        let profileResult = await profile
        let byUinResult = await byUin
        let collectedResult = await collected

        var profilePlaylists: UserPlaylists?
        var profileNote = ""
        switch profileResult {
        case .success(let playlists):
            profilePlaylists = playlists
            profileNote = "主页创建\(playlists.created.count)"
                + "/收藏\(playlists.subscribed.count)"
        case .failure(let error):
            profileNote = "主页失败（\(error.localizedDescription)）"
        }
        var byUinEntries: [CreatedByUinEntry] = []
        var byUinNote = ""
        switch byUinResult {
        case .success(let entries):
            byUinEntries = entries
            byUinNote = "GetPlaylistByUin \(entries.count)个"
        case .failure(let error):
            byUinNote = "GetPlaylistByUin失败（\(error.localizedDescription)）"
        }
        var collectedRefs: [PlatformPlaylistRef] = []
        if case .success(let refs) = collectedResult {
            collectedRefs = refs
        }
        if profilePlaylists == nil, byUinEntries.isEmpty,
           collectedRefs.isEmpty,
           case .failure(let error) = profileResult {
            await logFailure(
                "QQ歌单分类：\(profileNote)；\(byUinNote)，无可用来源")
            throw error
        }
        var merged = mergeUserPlaylists(profile: profilePlaylists,
                                        byUin: byUinEntries)
        merged = mergeCollectedPlaylists(
            base: merged, collected: collectedRefs)
        await logInfo(
            "QQ歌单分类：\(profileNote)；\(byUinNote)；"
            + "合并后创建\(merged.created.count)"
            + "/收藏\(merged.subscribed.count)")
        for line in merged.classificationBasis {
            await logInfo("QQ歌单分类依据 \(line)")
        }
        // Switched mid-flight: these are the old account's
        // playlists; handing them to the new account's UI
        // would mix libraries.
        // Pinned requests speak for `uin` even if active
        // switched; unpinned must not hand old data to new.
        guard expectedAccountID != nil
                || PlatformAccountStore.storedQQUin == uin else {
            throw ClientError.badResponse
        }
        return merged
    }

    /// Profile-homepage source of `userPlaylists()` (the same
    /// endpoint the y.qq.com profile page uses); the QR-login
    /// cookie rides along via `fetch`.
    private static func profileHomePlaylists(
        uin: String
    ) async throws -> UserPlaylists {
        var components = URLComponents(
            string: "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg")!
        components.queryItems = [
            .init(name: "g_tk", value: String(gTK(
                cookie: PlatformAccountStore.qqCookie(
                    accountID: uin) ?? ""))),
            .init(name: "inCharset", value: "utf-8"),
            .init(name: "outCharset", value: "utf-8"),
            .init(name: "notice", value: "0"),
            .init(name: "format", value: "json"),
            .init(name: "platform", value: "h5"),
            .init(name: "needNewCode", value: "1"),
            .init(name: "cid", value: "205360838"),
            .init(name: "ct", value: "20"),
            .init(name: "userid", value: uin),
            .init(name: "reqfrom", value: "1"),
            .init(name: "reqtype", value: "0"),
        ]
        let data = try await fetch(components.url!,
                                   expectedAccountID: uin)
        return try parseUserPlaylists(data, ownUin: uin)
    }

    /// musicu `music.musicasset.PlaylistBaseRead.GetPlaylistByUin`
    /// — the created-playlist list QQ's own clients read
    /// (`{uin}` → `data.v_playlist[]` with `dirId`/`dirName`/`tid`/
    /// `songNum`; public references: L-1124/QQMusicApi user module,
    /// Coda qqmusic.md). Unlike the homepage payload it is the
    /// signed-in account's own list, private playlists included.
    private static func createdPlaylistsByUin(
        uin: String
    ) async throws -> [CreatedByUinEntry] {
        // Beta17: on device Beta16's single shape evidently
        // yielded nothing usable (Library showed only 我喜欢
        // from the homepage), so try the documented shape
        // variants in turn — uin as number vs string, desktop
        // comm vs web comm (cv 0), hostUin param — and log
        // each attempt's code/count/payload keys. First
        // non-empty wins; an all-empty code-0 answer is a
        // real empty list, not an error.
        let uinInt = Int(uin) ?? 0
        let slotCookie = PlatformAccountStore.qqCookie(
            accountID: uin) ?? ""
        let slotGTK = gTK(cookie: slotCookie)
        let webComm: [String: Any] = [
            "ct": 24, "cv": 0, "format": "json",
            "inCharset": "utf-8", "outCharset": "utf-8",
            "notice": 0, "platform": "yqq.json",
            "needNewCode": 1, "uin": uinInt,
            "g_tk_new_20200303": Int(slotGTK), "g_tk": Int(slotGTK),
        ]
        let shapes: [(String, [String: Any], [String: Any])] = [
            ("uin数字+桌面comm", ["uin": uinInt],
             musicuComm(cookie: slotCookie)),
            ("uin字符串+网页comm", ["uin": uin], webComm),
            ("hostUin+网页comm",
             ["hostUin": uinInt, "uin": uinInt], webComm),
        ]
        var lastError: Error?
        for (label, param, comm) in shapes {
            var request = URLRequest(
                url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
            request.httpMethod = "POST"
            let body: [String: Any] = [
                "req_1": [
                    "module": "music.musicasset.PlaylistBaseRead",
                    "method": "GetPlaylistByUin",
                    "param": param,
                ],
                "comm": comm,
            ]
            request.httpBody = try JSONSerialization.data(
                withJSONObject: body)
            request.setValue("application/json",
                             forHTTPHeaderField: "Content-Type")
            do {
                let data = try await fetch(
                    request, expectedAccountID: uin)
                let entries = try parseCreatedByUin(data)
                await logInfo(
                    "QQ GetPlaylistByUin[\(label)]："
                    + "\(createdByUinDiagnostics(data))，"
                    + "解析出\(entries.count)个创建歌单"
                    + "（\(entries.map(\.ref.title).joined(separator: "、"))）")
                if !entries.isEmpty { return entries }
            } catch {
                lastError = error
                await logFailure(
                    "QQ GetPlaylistByUin[\(label)]失败："
                    + error.localizedDescription)
            }
        }
        if let lastError { throw lastError }
        return []
    }

    /// Collected playlists (fcg_get_profile_order_asset
    /// reqtype=3), paged sin/ein until totaldiss/short page.
    private static func collectedPlaylists(
        uin: String
    ) async throws -> [PlatformPlaylistRef] {
        var all: [PlatformPlaylistRef] = []
        var seen = Set<String>()
        var sin = 0
        for _ in 0..<20 {
            var components = URLComponents(
                string: "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg")!
            components.queryItems = [
                .init(name: "g_tk", value: String(gTK(
                    cookie: PlatformAccountStore.qqCookie(
                        accountID: uin) ?? ""))),
                .init(name: "inCharset", value: "utf-8"),
                .init(name: "outCharset", value: "utf-8"),
                .init(name: "notice", value: "0"),
                .init(name: "format", value: "json"),
                .init(name: "platform", value: "h5"),
                .init(name: "needNewCode", value: "1"),
                .init(name: "cid", value: "205360956"),
                .init(name: "ct", value: "20"),
                .init(name: "userid", value: uin),
                .init(name: "reqtype", value: "3"),
                .init(name: "sin", value: String(sin)),
                .init(name: "ein", value: String(sin + 200)),
            ]
            let data = try await fetch(components.url!,
                                       expectedAccountID: uin)
            let (refs, total) = try parseCollectedPlaylists(data)
            let fresh = refs.filter {
                seen.insert($0.playlistID).inserted
            }
            all += fresh
            sin += 200
            if refs.count < 200 || fresh.isEmpty
                || (total > 0 && all.count >= total) { break }
        }
        return all
    }

    static func parseCollectedPlaylists(
        _ data: Data
    ) throws -> (refs: [PlatformPlaylistRef], total: Int) {
        let root = try jsonObject(data)
        let code = int(root, ["code"]) ?? 0
        guard code == 0 else { throw ClientError.apiCode(code) }
        let payload = dict(root["data"])
        var rows = array(payload["cdlist"])
        if rows.isEmpty { rows = array(payload["list"]) }
        if rows.isEmpty { rows = array(root["cdlist"]) }
        var seen = Set<String>()
        let refs = rows.compactMap { item -> PlatformPlaylistRef? in
            guard let id = string(item, ["dissid", "diss_id",
                                         "tid", "id"]),
                  id != "0", seen.insert(id).inserted
            else { return nil }
            let title = string(item, ["dissname", "diss_name",
                                      "dirName", "title",
                                      "name"]) ?? ""
            guard !title.isEmpty else { return nil }
            return PlatformPlaylistRef(
                platformID: platformID, playlistID: id,
                title: title,
                coverURL: string(item, ["logo", "picurl",
                                        "imgurl", "cover",
                                        "diss_cover"]),
                trackCount: int(item, ["songnum", "song_num",
                                       "song_count",
                                       "song_cnt", "num0"]))
        }
        return (refs, int(payload, ["totaldiss", "total"]) ?? 0)
    }

    static func mergeCollectedPlaylists(
        base: UserPlaylists,
        collected: [PlatformPlaylistRef]
    ) -> UserPlaylists {
        var result = base
        for ref in collected
        where !result.created.contains(
                where: { $0.playlistID == ref.playlistID })
            && !result.subscribed.contains(
                where: { $0.playlistID == ref.playlistID }) {
            result.subscribed.append(ref)
            result.classificationBasis.append(
                "「\(ref.title)」→收藏：order_asset收藏列表")
        }
        return result
    }

    /// One-line shape summary of a GetPlaylistByUin reply for
    /// the run log: module code plus payload/list keys, so an
    /// empty parse says whether QQ sent nothing or sent a
    /// shape the parser does not know. No credential values.
    static func createdByUinDiagnostics(_ data: Data) -> String {
        guard let root = try? jsonObject(data) else {
            return "回包非JSON（\(data.count)字节）"
        }
        var req = dict(root["req_1"])
        if req.isEmpty { req = dict(root["req_0"]) }
        var payload = dict(req["data"])
        if payload.isEmpty { payload = dict(root["data"]) }
        let code = int(req, ["code"]) ?? int(root, ["code"]) ?? -1
        let payloadKeys = payload.keys.sorted().joined(separator: ",")
        var listNote = "无列表字段"
        for key in ["v_playlist", "v_list", "list", "playlist"] {
            let rows = array(payload[key])
            if !rows.isEmpty {
                let fields = rows.first?.keys.sorted()
                    .joined(separator: ",") ?? ""
                listNote = "\(key)共\(rows.count)条，首条字段:\(fields)"
                break
            }
        }
        return "code=\(code)，data字段:[\(payloadKeys)]，\(listNote)"
    }

    static func parseCreatedByUin(
        _ data: Data
    ) throws -> [CreatedByUinEntry] {
        let root = try jsonObject(data)
        var req = dict(root["req_1"])
        if req.isEmpty { req = dict(root["req_0"]) }
        var payload = dict(req["data"])
        if payload.isEmpty { payload = dict(root["data"]) }
        let code = int(req, ["code"]) ?? int(root, ["code"]) ?? 0
        guard code == 0 else { throw ClientError.apiCode(code) }
        var list = array(payload["v_playlist"])
        if list.isEmpty { list = array(payload["v_list"]) }
        if list.isEmpty { list = array(payload["list"]) }
        if list.isEmpty { list = array(payload["playlist"]) }
        if list.isEmpty {
            list = array(dict(payload["data"])["v_playlist"])
        }
        var seen = Set<String>()
        return list.compactMap { item -> CreatedByUinEntry? in
            guard let id = string(item, ["tid", "dissid", "id"]),
                  id != "0", seen.insert(id).inserted else { return nil }
            let dirID = int(item, ["dirId", "dir_id", "dirid"])
            var title = string(item, ["dirName", "dir_name",
                                      "dissname", "name",
                                      "title"]) ?? ""
            if title.isEmpty, dirID == 201 { title = "我喜欢" }
            guard !title.isEmpty else { return nil }
            return CreatedByUinEntry(
                ref: PlatformPlaylistRef(
                    platformID: platformID,
                    playlistID: id,
                    title: title,
                    coverURL: string(item, ["picurl", "imgurl", "cover",
                                            "logo", "picUrl"]),
                    trackCount: int(item, ["songNum", "songnum",
                                           "song_count", "num0"]),
                    extra: dirID.map { ["dirId": String($0)] }),
                dirID: dirID)
        }
    }

    /// Folds the `GetPlaylistByUin` rows into the homepage split.
    /// A row the homepage already has stays put (basis notes the
    /// confirmation); a row the homepage demoted to `subscribed`
    /// is promoted — `GetPlaylistByUin` only lists own playlists;
    /// a row only it has (private, or homepage failed) is added
    /// to `created`. Its「我喜欢」(dirId 201) merges into the
    /// homepage「我喜欢」even when the ids differ, so Library
    /// never shows it twice.
    static func mergeUserPlaylists(
        profile: UserPlaylists?,
        byUin: [CreatedByUinEntry]
    ) -> UserPlaylists {
        var result = profile ?? UserPlaylists()
        for entry in byUin {
            let ref = entry.ref
            let dirNote = entry.dirID.map { "dirId=\($0)" } ?? "dirId缺失"
            if let index = result.created.firstIndex(where: {
                $0.playlistID == ref.playlistID
            }) {
                if let dirID = entry.dirID {
                    var extra = result.created[index].extra ?? [:]
                    extra["dirId"] = String(dirID)
                    result.created[index].extra = extra
                }
                result.classificationBasis.append(
                    "「\(ref.title)」(id=\(ref.playlistID))→创建："
                    + "GetPlaylistByUin确认（\(dirNote)），与主页重复合并")
            } else if let index = result.subscribed.firstIndex(where: {
                $0.playlistID == ref.playlistID
            }) {
                result.subscribed.remove(at: index)
                result.created.append(ref)
                result.classificationBasis.append(
                    "「\(ref.title)」(id=\(ref.playlistID))→创建："
                    + "主页误判收藏，GetPlaylistByUin确认自建（\(dirNote)）")
            } else if entry.dirID == 201,
                      result.created.contains(where: {
                          $0.extra?["dirId"] == "201"
                      }) {
                result.classificationBasis.append(
                    "「\(ref.title)」(id=\(ref.playlistID))→创建："
                    + "GetPlaylistByUin的我喜欢（\(dirNote)），"
                    + "与主页我喜欢合并")
            } else {
                result.created.append(ref)
                result.classificationBasis.append(
                    "「\(ref.title)」(id=\(ref.playlistID))→创建："
                    + "仅GetPlaylistByUin返回（\(dirNote)，"
                    + "主页未返回，可能是私密歌单）")
            }
        }
        return result
    }

    /// The account's「我喜欢」playlist: QQ lists it in `mymusic`
    /// (created) under that title. Title match only — guessing the
    /// first created playlist could show the wrong songs.
    static func likedPlaylist(
        in playlists: UserPlaylists
    ) -> PlatformPlaylistRef? {
        // dirId 201 is the system liked list; a user
        // playlist merely titled 我喜欢 is not it.
        (playlists.created + playlists.subscribed).first {
            $0.extra?["dirId"] == "201"
        }
    }

    /// Add/remove a song in QQ「我喜欢」(dirId 201) via
    /// PlaylistDetailWrite, mirroring Android Beta13. The write
    /// needs QQ's numeric song id, not the mid; complete it
    /// through song detail when the ref does not carry it.
    /// Account-pinned: comm/authst/cookie all come from the
    /// account active at tap time. Code 0 alone is not proof —
    /// the caller reads the liked list back.
    static func setLiked(ref: PlatformTrackRef,
                         favorite: Bool,
                         expectedAccountID: String? = nil) async throws {
        guard let uin = expectedAccountID
                ?? PlatformAccountStore.storedQQUin,
              PlatformAccountStore.qqCookie(accountID: uin) != nil
        else {
            throw ClientError.badResponse
        }
        var songID = Int(ref.extra?["songID"] ?? "")
        if songID == nil || songID! <= 0 {
            let full = await songDetail(mid: ref.trackID)
            songID = Int(full?.extra?["songID"] ?? "")
        }
        guard let songID, songID > 0 else {
            throw ClientError.badResponse
        }
        let data = try await musicu(
            module: "music.musicasset.PlaylistDetailWrite",
            method: favorite ? "AddSonglist" : "DelSonglist",
            param: ["dirId": 201,
                    "v_songInfo": [["songType": 0,
                                    "songId": songID]]],
            expectedAccountID: uin)
        let root = (try? jsonObject(data)) ?? [:]
        let code = (dict(root["req_1"])["code"] as? NSNumber)?.intValue
        if code != 0 { throw ClientError.apiCode(code ?? -1) }
    }

    /// Read-back for setLiked: is the song in the active
    /// account's「我喜欢」right now? Throws when signed out or
    /// the liked playlist cannot be found, so the caller never
    /// mistakes "could not check" for "not there".
    static func likedContains(
        trackID: String,
        expectedAccountID: String? = nil
    ) async throws -> Bool {
        let playlists = try await userPlaylists(
            expectedAccountID: expectedAccountID)
        guard let liked = likedPlaylist(in: playlists) else {
            throw ClientError.badResponse
        }
        let detail = try await playlistDetail(
            id: liked.playlistID,
            expectedAccountID: expectedAccountID)
        return detail.tracks.contains { $0.trackID == trackID }
    }

    /// Signed-in account profile (nickname/avatar/绿钻·SVIP level)
    /// for the account switcher. Nickname/avatar come from the
    /// musicu login-user-info module, falling back to the
    /// profile-homepage payload, then a placeholder account (QQ
    /// avatar by uin). Membership is merged in afterwards from
    /// `VipLogin.VipLoginInter/vip_login_base` — the only payload
    /// that actually carries the 绿钻/SVIP flags. The previous
    /// shape returned as soon as a nickname was found and read
    /// guessed vip field spellings off the profile payload, so
    /// membership was always nil on device. A vip-login failure
    /// keeps the nickname profile with no badge, never a
    /// fabricated level.
    static func accountProfile(
        expectedAccountID: String? = nil
    ) async throws -> PlatformAccountInfo {
        guard let uin = expectedAccountID
                ?? PlatformAccountStore.storedQQUin,
              PlatformAccountStore.qqCookie(accountID: uin) != nil
        else {
            throw ClientError.badResponse
        }
        var info: PlatformAccountInfo?
        var request = URLRequest(
            url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "req_1": [
                "module": "music.UserInfo.userInfoServer",
                "method": "GetLoginUserInfo",
                "param": [String: Any](),
            ],
            "comm": ["uin": Int(uin) ?? 0, "format": "json",
                     "ct": 24, "cv": 0],
        ])
        request.setValue("application/json",
                         forHTTPHeaderField: "Content-Type")
        if let data = try? await fetch(
                request, expectedAccountID: uin),
           let parsed = parseAccountProfile(data, uin: uin),
           parsed.nickname != String(localized: "QQ音乐账号") {
            info = parsed
        }
        if info == nil {
            // Fall back to the profile-homepage payload (creator block).
            var components = URLComponents(
                string: "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg")!
            components.queryItems = [
                .init(name: "g_tk", value: String(gTK)),
                .init(name: "inCharset", value: "utf-8"),
                .init(name: "outCharset", value: "utf-8"),
                .init(name: "notice", value: "0"),
                .init(name: "format", value: "json"),
                .init(name: "platform", value: "h5"),
                .init(name: "needNewCode", value: "1"),
                .init(name: "cid", value: "205360838"),
                .init(name: "ct", value: "20"),
                .init(name: "userid", value: uin),
                .init(name: "reqfrom", value: "1"),
                .init(name: "reqtype", value: "0"),
            ]
            let data = try await fetch(components.url!,
                                       expectedAccountID: uin)
            // No usable profile: throw so the caller keeps
            // the cached real profile instead of overwriting
            // it with a placeholder.
            guard let parsed = parseAccountProfile(data, uin: uin),
                  parsed.nickname
                      != String(localized: "QQ音乐账号")
            else { throw ClientError.badResponse }
            info = parsed
        }
        var result = info!
        result.accountHandle = PlatformAccountProfileStore.qqHandle(uin)
        // Membership merge: vip_login_base is authoritative for
        // the badge; its absence/failure leaves membership nil.
        do {
            let data = try await musicu(
                module: "VipLogin.VipLoginInter",
                method: "vip_login_base", param: [:],
                expectedAccountID: uin)
            await logInfo(
                "QQ会员标识 vip_login_base：\(qqVipDiagnostics(data))")
            if let membership = parseQQVipMembership(data) {
                result.membership = membership
            }
        } catch {
            await logFailure(
                "QQ会员标识 vip_login_base 失败："
                + error.localizedDescription + "，本轮不显示会员标识")
        }
        result.accountID = uin
        return result
    }

    /// Membership from `vip_login_base` (`req_1.data`): top-level
    /// `svip` plus the `identity` block (`vip` / `HugeVip` /
    /// `level`) — the real field spellings (public reference:
    /// YAQMC/qm-api-rs user module, reimplemented). Priority
    /// SVIP > 豪华绿钻 > 绿钻； level is `identity.level` when
    /// positive. All flags zero/missing means no membership.
    static func parseQQVipMembership(
        _ data: Data
    ) -> MembershipBadgeInfo? {
        let flags = qqVipFlags(data)
        let level = flags.level.flatMap { $0 > 0 ? $0 : nil }
        if (flags.svip ?? 0) > 0 {
            return MembershipBadgeInfo(kind: .qqSVIP, level: level)
        }
        if (flags.hugeVip ?? 0) > 0 {
            return MembershipBadgeInfo(
                kind: .qqLuxuryGreenDiamond, level: level)
        }
        if (flags.vip ?? 0) > 0 {
            return MembershipBadgeInfo(
                kind: .qqGreenDiamond, level: level)
        }
        return nil
    }

    /// Raw vip_login_base flags; nil = field absent (logged as
    /// -1 so a missing field is distinguishable from a real 0).
    static func qqVipFlags(
        _ data: Data
    ) -> (svip: Int?, hugeVip: Int?, vip: Int?, level: Int?) {
        guard let root = try? jsonObject(data) else {
            return (nil, nil, nil, nil)
        }
        var payload = dict(dict(root["req_1"])["data"])
        if payload.isEmpty {
            payload = dict(dict(root["req_0"])["data"])
        }
        if payload.isEmpty { payload = dict(root["data"]) }
        let identity = dict(payload["identity"])
        return (int(payload, ["svip"]),
                int(identity, ["HugeVip"]),
                int(identity, ["vip"]),
                int(identity, ["level"]))
    }

    /// One-line flag summary for the run log (values are
    /// membership flags/level only, no credentials).
    static func qqVipDiagnostics(_ data: Data) -> String {
        let flags = qqVipFlags(data)
        func show(_ value: Int?) -> String {
            value.map(String.init) ?? "-1(缺失)"
        }
        return "code=\(musicuCode(data).map(String.init) ?? "无")"
            + " svip=\(show(flags.svip))"
            + " identity.HugeVip=\(show(flags.hugeVip))"
            + " identity.vip=\(show(flags.vip))"
            + " identity.level=\(show(flags.level))"
    }

    // MARK: - Listening report + play reporting
    //
    // Interface shapes from public projects with signed-in
    // verification notes (yakult-green-tea/qq-music-api, commits
    // 2026-11; LuckyLxi/kanade docs, 2026-12-07; read-back probe
    // eohh-zhou/lx-flow-music-desktop, 2026-09-12). Tencent has no
    // public musicu documentation; the old
    // music.recentplay.RecentPlay/GetRecentPlay + ReportRecentPlay
    // pairing used before Beta14 does not exist on the wire, which
    // is why counts/duration never moved.

    /// One musicu POST with the signed-in cookie (fetch adds it).
    private static func musicu(
        module: String, method: String,
        param: [String: Any],
        expectedAccountID: String? = nil
    ) async throws -> Data {
        var request = URLRequest(
            url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        // Full comm + authst, same identity shape as search /
        // vkey: the stripped comm (uin/ct/cv0 only) reads fine
        // but writes were silently not counted (Beta16/17:
        // counts/duration never moved on QQ's side). With an
        // expected account, comm/authst/cookie all come from
        // that slot even if another account is now active.
        let cookie: String
        if let expectedAccountID {
            guard let slotCookie = PlatformAccountStore
                    .qqCookie(accountID: expectedAccountID)
            else { throw ClientError.badResponse }
            cookie = slotCookie
        } else {
            cookie = PlatformAccountStore.storedQQCookie ?? ""
        }
        var comm = musicuComm(cookie: cookie)
        let fields = PlatformAccountStore.cookieFields(cookie)
        if let authst = fields["qm_keyst"] ?? fields["qqmusic_key"] {
            comm["authst"] = authst
        }
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "req_1": ["module": module, "method": method, "param": param],
            "comm": comm,
        ])
        request.setValue("application/json",
                         forHTTPHeaderField: "Content-Type")
        return try await fetch(request, cookieOverride: cookie)
    }

    /// Synced play counts for the listening report.
    /// - week/month/year: official ListenReport rank
    ///   (`music.individuation.ListenReportSvr/GetRank`, type
    ///   2/3/4) — real per-period counts.
    /// - all: recent-play window (`PlayRecentlyRead/
    ///   GetPlayRecentlyInfo`, type 2 = songs) with `listenCnt`
    ///   per song; only the recent window (<=2500 songs), not a
    ///   lifetime total, and labelled synced as-is.
    /// Throws when signed out or no counted rows come back; the
    /// report falls back to local stats, never fabricating counts.
    static func recentPlayCounts(
        period: ListeningStatsStore.Period,
        expectedAccountID: String? = nil
    ) async throws -> [(ref: PlatformTrackRef, plays: Int)] {
        guard let uin = expectedAccountID
                ?? PlatformAccountStore.storedQQUin,
              PlatformAccountStore.qqCookie(accountID: uin) != nil
        else {
            throw ClientError.badResponse
        }
        let data: Data
        switch period {
        case .week, .month, .year:
            let type = period == .week ? 2 : (period == .month ? 3 : 4)
            data = try await musicu(
                module: "music.individuation.ListenReportSvr",
                method: "GetRank",
                param: ["type": type, "uin": "", "version": "v2",
                        "token": ""],
                expectedAccountID: uin)
        case .all:
            data = try await musicu(
                module: "music.musicasset.PlayRecentlyRead",
                method: "GetPlayRecentlyInfo",
                param: ["requestCnt": 2500, "type": 2,
                        "updateTime": 0, "lastTime": 0],
                expectedAccountID: uin)
        }
        let rows = parseRecentPlayCounts(data)
        guard !rows.isEmpty else {
            throw ClientError.badResponse
        }
        return rows
    }

    /// Recent plays for the 最近播放 page: week = ListenReport
    /// rank (type 2), all = PlayRecentlyRead window; both carry
    /// real listenCnt.
    static func recentPlays(week: Bool) async throws
        -> [(ref: PlatformTrackRef, plays: Int?)] {
        try await recentPlayCounts(period: week ? .week : .all)
            .map { ($0.ref, $0.plays) }
    }

    /// Latest plays first: PlayRecentlyRead rows carry `lastTime`
    /// (epoch seconds); rows without it keep payload order after
    /// timestamped rows. Counts only when present.
    static func latestPlays() async throws
        -> [(ref: PlatformTrackRef, plays: Int?, playedAt: Date?)] {
        guard let uin = PlatformAccountStore.storedQQUin else {
            throw ClientError.badResponse
        }
        let data = try await musicu(
            module: "music.musicasset.PlayRecentlyRead",
            method: "GetPlayRecentlyInfo",
            param: ["requestCnt": 2500, "type": 2,
                    "updateTime": 0, "lastTime": 0])
        let rows = parseLatestPlays(data)
        guard !rows.isEmpty,
              PlatformAccountStore.storedQQUin == uin
        else { throw ClientError.badResponse }
        return rows
    }

    static func parseLatestPlays(
        _ data: Data
    ) -> [(ref: PlatformTrackRef, plays: Int?, playedAt: Date?)] {
        guard let root = try? jsonObject(data) else { return [] }
        var rows: [(ref: PlatformTrackRef, plays: Int?, playedAt: Date?)] = []
        var seen = Set<String>()
        func walk(_ node: Any) {
            if let dict = node as? [String: Any] {
                if let track = dict["track"] as? [String: Any],
                   let ref = trackRef(from: track),
                   seen.insert(ref.trackID).inserted {
                    let plays = int(dict, ["listenCnt", "listen_cnt"])
                    let stamp = int(dict, ["lastTime", "last_time",
                                           "updateTime", "playTime"])
                    rows.append((ref, plays.flatMap { $0 > 0 ? $0 : nil },
                                 stamp.flatMap { $0 > 0
                                    ? Date(timeIntervalSince1970:
                                        $0 > 10_000_000_000
                                            ? Double($0) / 1000
                                            : Double($0))
                                    : nil }))
                    return
                }
                for value in dict.values { walk(value) }
            } else if let array = node as? [Any] {
                for value in array { walk(value) }
            }
        }
        walk(root)
        return rows.enumerated().sorted { a, b in
            switch (a.element.playedAt, b.element.playedAt) {
            case let (x?, y?): return x == y ? a.offset < b.offset : x > y
            case (_?, nil): return true
            case (nil, _?): return false
            case (nil, nil): return a.offset < b.offset
            }
        }.map(\.element)
    }

    /// Parser for both shapes: recent-play `songList[]`
    /// ({track, listenCnt, lastTime}) and ListenReport `rank[]`
    /// ({track, listenCnt}). Only rows with an explicit positive
    /// listenCnt count; a bare recent list is not play counts.
    static func parseRecentPlayCounts(
        _ data: Data
    ) -> [(ref: PlatformTrackRef, plays: Int)] {
        guard let root = try? jsonObject(data) else { return [] }
        var rows: [(ref: PlatformTrackRef, plays: Int)] = []
        var seen = Set<String>()
        func walk(_ node: Any) {
            if let dict = node as? [String: Any] {
                if let track = dict["track"] as? [String: Any],
                   let ref = trackRef(from: track),
                   let plays = int(dict, ["listenCnt", "listen_cnt"]),
                   plays > 0, seen.insert(ref.trackID).inserted {
                    rows.append((ref, plays))
                    return
                }
                for value in dict.values { walk(value) }
            } else if let array = node as? [Any] {
                for value in array { walk(value) }
            }
        }
        walk(root)
        return rows.sorted { $0.plays > $1.plays }
    }

    /// Play reporting with a persistent outbox （本机次数/时长
    /// 同步上传真修）. The old fire-and-forget finish report lost
    /// the play whenever anything failed — offline, read-back
    /// error (which then wrote listenCnt=1 over the real count),
    /// a non-zero module code nobody checked, or the app dying
    /// before the detached task ran — so QQ counts/duration
    /// never moved even though local stats recorded every play.
    /// Now each finished play is enqueued on disk first (scoped
    /// to the signed-in uin), and flushing merges pending plays
    /// per song, writes count then duration, checks the module
    /// code / HTTP status, and only then drops the entry. A
    /// stage that already succeeded is marked, so a retry never
    /// double-counts. Flush runs on finish, on the next QQ play
    /// start, and before the listening report reads QQ counts.
    struct PlayReportEntry: Codable, Equatable {
        var id: UUID = UUID()
        var uin: String
        var songMid: String
        var songID: String?
        var seconds: Int
        var lastTime: Int
        var countDone: Bool = false
        var durationDone: Bool = false
        // Android imusic_tj item fields captured at finish time.
        // Optional so outbox JSON written by older builds (which
        // lacks them) still decodes.
        var audioDurationMS: Int? = nil
        var vkey: String? = nil
        var singerID: String? = nil
        var coSinger: String? = nil
    }

    private static let playReportOutboxKey = "qqPlayReportOutbox.v1"
    private static let playReportLock = NSLock()
    private nonisolated(unsafe) static var playReportFlushing = false

    static func loadPlayReportOutbox(
        defaults: UserDefaults = .standard
    ) -> [PlayReportEntry] {
        let data = defaults === UserDefaults.standard
            ? SecureSecondaryStore.data(forKey: playReportOutboxKey)
            : defaults.data(forKey: playReportOutboxKey)
        guard let data else { return [] }
        if let entries = try? JSONDecoder().decode(
            [PlayReportEntry].self, from: data) {
            return entries
        }
        // Corrupt: quarantine copy, recover per entry,
        // never let next save silently overwrite all.
        SecureSecondaryStore.setData(
            data, forKey: playReportOutboxKey + ".corrupt")
        var recovered: [PlayReportEntry] = []
        if let raw = try? JSONSerialization.jsonObject(with: data)
            as? [Any] {
            for item in raw {
                if let itemData = try? JSONSerialization.data(
                        withJSONObject: item),
                   let entry = try? JSONDecoder().decode(
                       PlayReportEntry.self, from: itemData) {
                    recovered.append(entry)
                }
            }
        }
        return recovered
    }

    static func savePlayReportOutbox(
        _ entries: [PlayReportEntry],
        defaults: UserDefaults = .standard
    ) {
        if defaults === UserDefaults.standard {
            if entries.isEmpty {
                SecureSecondaryStore.setData(
                    nil, forKey: playReportOutboxKey)
            } else if let data = try? JSONEncoder()
                .encode(entries) {
                SecureSecondaryStore.setData(
                    data, forKey: playReportOutboxKey)
            }
            defaults.removeObject(forKey: playReportOutboxKey)
        } else if entries.isEmpty {
            defaults.removeObject(forKey: playReportOutboxKey)
        } else if let data = try? JSONEncoder().encode(entries) {
            defaults.set(data, forKey: playReportOutboxKey)
        }
    }

    /// Pending plays merged per song: total plays, total
    /// seconds, latest time, and which stages still owe QQ.
    /// Pure for tests.
    struct MergedPlayReport: Equatable {
        var songMid: String
        var songID: String?
        var plays: Int
        var seconds: Int
        var lastTime: Int
        var entryIDs: [UUID]
        var countPending: Bool
        var durationPending: Bool
        var audioDurationMS: Int? = nil
        var vkey: String? = nil
        var singerID: String? = nil
        var coSinger: String? = nil
    }

    static func mergePlayReports(
        _ entries: [PlayReportEntry]
    ) -> [MergedPlayReport] {
        var order: [String] = []
        var bySong: [String: MergedPlayReport] = [:]
        for entry in entries {
            if bySong[entry.songMid] == nil {
                order.append(entry.songMid)
                bySong[entry.songMid] = MergedPlayReport(
                    songMid: entry.songMid, songID: entry.songID,
                    plays: 0, seconds: 0, lastTime: 0,
                    entryIDs: [], countPending: false,
                    durationPending: false)
            }
            var merged = bySong[entry.songMid]!
            if merged.songID == nil { merged.songID = entry.songID }
            merged.plays += entry.countDone ? 0 : 1
            merged.seconds += entry.durationDone ? 0 : entry.seconds
            merged.lastTime = max(merged.lastTime, entry.lastTime)
            merged.entryIDs.append(entry.id)
            merged.countPending = merged.countPending
                || !entry.countDone
            merged.durationPending = merged.durationPending
                || !entry.durationDone
            if merged.audioDurationMS == nil {
                merged.audioDurationMS = entry.audioDurationMS
            }
            if merged.vkey == nil { merged.vkey = entry.vkey }
            if merged.singerID == nil {
                merged.singerID = entry.singerID
            }
            if merged.coSinger == nil {
                merged.coSinger = entry.coSinger
            }
            bySong[entry.songMid] = merged
        }
        return order.compactMap { bySong[$0] }
    }

    static func reportPlayStart(
        ref: PlatformTrackRef,
        expectedAccountID: String? = nil
    ) async {
        _ = expectedAccountID
        // No start write (one finish write per play session),
        // but a new QQ play is a good moment to retry whatever
        // the outbox still owes from earlier sessions.
        await flushPlayReportOutbox()
    }

    static func reportPlayFinish(
        ref: PlatformTrackRef, seconds: Int,
        expectedAccountID: String? = nil
    ) async {
        // Short listens settle too (2-4s used to vanish: QQ
        // has no start write, so nothing was ever counted).
        guard seconds > 0 else { return }
        // The play belongs to the account active when it
        // started (snapshot), not whoever is active now.
        let uin = expectedAccountID
            ?? PlatformAccountStore.storedQQUin
        guard let uin,
              PlatformAccountStore.qqCookie(accountID: uin) != nil
        else {
            await logFailure("QQ播放上报跳过：未登录 songmid=\(ref.trackID)")
            return
        }
        playReportLock.lock()
        var entries = loadPlayReportOutbox()
        entries.append(PlayReportEntry(
            uin: uin, songMid: ref.trackID,
            songID: ref.extra?["songID"],
            seconds: seconds,
            lastTime: Int(Date().timeIntervalSince1970),
            audioDurationMS: ref.durationMS,
            vkey: cachedVkey(songMid: ref.trackID, uin: uin),
            singerID: ref.extra?["singerID"],
            coSinger: ref.artist.isEmpty ? nil : ref.artist))
        // Bound the queue: a permanently failing account must
        // not grow it without limit (oldest plays drop first).
        if entries.count > 500 {
            entries.removeFirst(entries.count - 500)
        }
        savePlayReportOutbox(entries)
        playReportLock.unlock()
        await flushPlayReportOutbox()
    }

    /// Uploads every pending play for the currently signed-in
    /// uin. Entries for another account stay queued untouched.
    /// Serialized: a second flush while one runs is a no-op (the
    /// running one re-reads the queue before finishing).
    static func flushPlayReportOutbox() async {
        playReportLock.lock()
        if playReportFlushing {
            playReportLock.unlock()
            return
        }
        playReportFlushing = true
        playReportLock.unlock()
        defer {
            playReportLock.lock()
            playReportFlushing = false
            playReportLock.unlock()
        }
        // Entries upload under their own account's cookie,
        // whichever account is active now; entries whose
        // account was deleted are dropped rather than
        // reported as somebody else.
        while true {
            playReportLock.lock()
            var entries = loadPlayReportOutbox()
            let orphaned = entries.filter {
                PlatformAccountStore.qqCookie(
                    accountID: $0.uin) == nil
            }
            if !orphaned.isEmpty {
                entries.removeAll {
                    PlatformAccountStore.qqCookie(
                        accountID: $0.uin) == nil
                }
                savePlayReportOutbox(entries)
            }
            playReportLock.unlock()
            guard !entries.isEmpty else { return }
            var progressed = false
            for uin in Set(entries.map(\.uin)) {
                let mine = entries.filter { $0.uin == uin }
                for merged in mergePlayReports(mine) {
                    if await uploadPlayReport(merged, uin: uin) {
                        progressed = true
                    }
                }
            }
            // Nothing moved (offline / QQ refusing): keep the
            // entries for the next trigger instead of spinning.
            if !progressed { return }
        }
    }

    /// One merged song: count stage and duration stage are
    /// independent — a count failure (read-back refused, write
    /// rejected, verify mismatch) must not block the duration
    /// stage, and vice versa. Each succeeded stage is persisted
    /// before the next is attempted; entries drop only when
    /// both stages are done. Returns whether any stage
    /// completed (or the entry was dropped).
    private static func uploadPlayReport(
        _ merged: MergedPlayReport, uin: String
    ) async -> Bool {
        var songID = merged.songID ?? ""
        var audioDurationMS = merged.audioDurationMS
        var singerID = merged.singerID
        var coSinger = merged.coSinger
        if songID.isEmpty || audioDurationMS == nil,
           let full = await songDetail(mid: merged.songMid) {
            if songID.isEmpty { songID = full.extra?["songID"] ?? "" }
            if audioDurationMS == nil {
                audioDurationMS = full.durationMS
            }
            if singerID == nil { singerID = full.extra?["singerID"] }
            if coSinger == nil, !full.artist.isEmpty {
                coSinger = full.artist
            }
        }
        guard !songID.isEmpty else {
            await logFailure(
                "QQ播放上报待重试：拿不到数字songID songmid=\(merged.songMid)")
            return false
        }
        var progressed = false
        var countOK = !merged.countPending
        if merged.countPending {
            countOK = await uploadPlayCount(
                merged, songID: songID, uin: uin)
            if countOK {
                markPlayReportStage(
                    ids: merged.entryIDs, count: true, songID: songID)
                progressed = true
            }
        }
        var durationOK = !merged.durationPending
        if merged.durationPending {
            durationOK = await reportListeningTime(
                songMid: merged.songMid, songID: songID,
                seconds: merged.seconds, expectedUin: uin,
                audioDurationMS: audioDurationMS,
                vkey: merged.vkey, singerID: singerID,
                coSinger: coSinger)
            if durationOK {
                markPlayReportStage(
                    ids: merged.entryIDs, count: false,
                    songID: songID)
                progressed = true
            }
        }
        if countOK, durationOK {
            playReportLock.lock()
            var entries = loadPlayReportOutbox()
            let done = Set(merged.entryIDs)
            entries.removeAll { done.contains($0.id) }
            savePlayReportOutbox(entries)
            playReportLock.unlock()
            return true
        }
        return progressed
    }

    /// Count stage only: read back, absolute-value write,
    /// read back again to verify. False (retry later) on any
    /// failure; never writes listenCnt over a failed read.
    private static func uploadPlayCount(
        _ merged: MergedPlayReport, songID: String, uin: String
    ) async -> Bool {
        guard let rows = try? await recentPlayRowsAll(
            expectedAccountID: uin) else {
            await logFailure(
                "QQ播放次数上报待重试：回读最近播放失败 songmid=\(merged.songMid)")
            return false
        }
        let current = rows.first {
            $0.ref.trackID == merged.songMid
        }?.plays ?? 0
        let body = playReportBody(
            songMid: merged.songMid, songID: songID,
            listenCnt: current + merged.plays,
            lastTime: merged.lastTime)
        do {
            let data = try await musicu(
                module: "music.musicasset.PlayRecentlyWrite",
                method: "ReportPlayRecentlyInfo", param: body,
                expectedAccountID: uin)
            guard musicuCode(data) == 0 else {
                await logFailure(
                    "QQ播放次数上报被拒 songmid=\(merged.songMid) "
                    + "code=\(musicuCode(data).map(String.init) ?? "无")，待重试")
                return false
            }
        } catch {
            await logFailure(
                "QQ播放次数上报失败 songmid=\(merged.songMid)："
                + error.localizedDescription + "，待重试")
            return false
        }
        // code 0 alone is not proof (QQ silently drops
        // writes it dislikes): read back and only mark
        // done when listenCnt actually reached the target.
        let verify = (try? await recentPlayRowsAll(
            expectedAccountID: uin))?
            .first { $0.ref.trackID == merged.songMid }?.plays ?? 0
        guard verify >= current + merged.plays else {
            await logFailure(
                "QQ播放次数上报未生效 songmid=\(merged.songMid) "
                + "目标\(current + merged.plays) 回读\(verify)，待重试")
            return false
        }
        await logInfo(
            "QQ播放次数上报成功 songmid=\(merged.songMid) "
            + "listenCnt=\(current + merged.plays)"
            + "（本机新增\(merged.plays)次）")
        return true
    }

    private static func markPlayReportStage(
        ids: [UUID], count: Bool, songID: String
    ) {
        playReportLock.lock()
        defer { playReportLock.unlock() }
        var entries = loadPlayReportOutbox()
        let wanted = Set(ids)
        for index in entries.indices where wanted.contains(entries[index].id) {
            if count { entries[index].countDone = true }
            else { entries[index].durationDone = true }
            if entries[index].songID == nil {
                entries[index].songID = songID
            }
        }
        savePlayReportOutbox(entries)
    }

    /// musicu module code (`req_1.code`); 0 = accepted.
    static func musicuCode(_ data: Data) -> Int? {
        guard let root = try? jsonObject(data) else { return nil }
        return int(dict(root["req_1"]), ["code"])
    }

    /// Recent-play rows for count read-back: throws when QQ
    /// refuses (module code != 0) instead of returning empty,
    /// so callers can tell "no plays yet" from "read failed".
    private static func recentPlayRowsAll(
        expectedAccountID: String? = nil
    ) async throws -> [(ref: PlatformTrackRef, plays: Int)] {
        let data = try await musicu(
            module: "music.musicasset.PlayRecentlyRead",
            method: "GetPlayRecentlyInfo",
            param: ["requestCnt": 2500, "type": 2,
                    "updateTime": 0, "lastTime": 0],
            expectedAccountID: expectedAccountID)
        guard musicuCode(data) == 0 else {
            throw ClientError.apiCode(musicuCode(data) ?? -1)
        }
        return parseRecentPlayCounts(data)
    }

    // MARK: - Android listening-time report (imusic_tj)
    //
    // The web statistics gateway shape used before
    // (stat.y.qq.com/3g, cmd=1000011) never moved QQ's
    // listening time. The Android client instead posts
    // gzip XML to stat6.y.qq.com/android/fcgi-bin/imusic_tj
    // with a cmd=1 item (time / play_duration_mi / audiotime /
    // timekey / string27), an Android comm block carrying the
    // GetSession uid/sid, and a persistent device identity;
    // the reply is 5 zero bytes + zlib JSON whose code==0 is
    // the only success signal. Interface shape from the public
    // YAQMC/qm-api-rs play-report module, reimplemented.
    // QIMEI is not implemented (QIMEI36 stays empty) — if QQ
    // rejects on that, the logged code will say so and the
    // outbox keeps retrying instead of marking done.

    /// Persistent Android device identity for the report comm.
    /// Generated once and stored, so uid/sid and the stat
    /// gateway see a stable device across launches.
    struct QQAndroidDevice: Equatable {
        var openUDID: String
        var openUDID2: String
        var androidID: String
        var model: String = "Pixel 8"
        var osVersion: String = "14"
    }

    static func qqAndroidDevice(
        defaults: UserDefaults = .standard
    ) -> QQAndroidDevice {
        func persisted(_ key: String, make: () -> String) -> String {
            if defaults === UserDefaults.standard {
                if let saved = SecureSecondaryStore
                    .string(forKey: key), !saved.isEmpty {
                    return saved
                }
                let value = make()
                SecureSecondaryStore.setString(value, forKey: key)
                return value
            }
            if let saved = defaults.string(forKey: key),
               !saved.isEmpty {
                return saved
            }
            let value = make()
            defaults.set(value, forKey: key)
            return value
        }
        func hexID(_ length: Int) -> String {
            String(UUID().uuidString
                .replacingOccurrences(of: "-", with: "")
                .lowercased().prefix(length))
        }
        return QQAndroidDevice(
            openUDID: persisted("qqAndroidOpenUDID") { hexID(32) },
            openUDID2: persisted("qqAndroidOpenUDID2") { hexID(32) },
            androidID: persisted("qqAndroidAid") { hexID(16) })
    }

    /// GetSession uid/sid pair for the Android comm.
    struct QQAndroidSession: Equatable {
        var uid: String
        var sid: String
    }

    private static let androidSessionLock = NSLock()

    /// Cached session for this uin (24h), else a fresh
    /// `music.getSession.session/GetSession` with the Android
    /// comm. Nil on failure — the caller still attempts the
    /// report with empty uid/sid and lets the gateway code
    /// decide (success is never assumed).
    static func qqAndroidSession(
        uin: String, authst: String, loginType: String?,
        cookie: String, device: QQAndroidDevice
    ) async -> QQAndroidSession? {
        let defaults = UserDefaults.standard
        androidSessionLock.lock()
        let cachedUin = SecureSecondaryStore.string(forKey: "qqAndroidSessionUin")
        let cachedUID = SecureSecondaryStore.string(forKey: "qqAndroidSessionUID")
        let cachedSID = SecureSecondaryStore.string(forKey: "qqAndroidSessionSID")
        let cachedAt = defaults.integer(forKey: "qqAndroidSessionAt")
        androidSessionLock.unlock()
        let now = Int(Date().timeIntervalSince1970)
        if cachedUin == uin, let cachedUID, !cachedUID.isEmpty,
           let cachedSID, !cachedSID.isEmpty,
           now - cachedAt < 86_400 {
            return QQAndroidSession(uid: cachedUID, sid: cachedSID)
        }
        var comm: [String: Any] = [:]
        for (key, value) in androidComm(
            uin: uin, authst: authst, loginType: loginType,
            device: device, session: nil, optime: now) {
            comm[key] = value
        }
        var request = URLRequest(
            url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        request.timeoutInterval = 10
        request.httpBody = try? JSONSerialization.data(
            withJSONObject: [
                "comm": comm,
                "req_0": [
                    "module": "music.getSession.session",
                    "method": "GetSession",
                    "param": ["uid": "", "vkey": 0, "caller": 0],
                ],
            ])
        request.setValue("application/json",
                         forHTTPHeaderField: "Content-Type")
        request.setValue(cookie, forHTTPHeaderField: "Cookie")
        request.setValue(
            "QQMusic 20090008(android \(device.osVersion))",
            forHTTPHeaderField: "User-Agent")
        do {
            let (data, response) = try await PlatformAccountStore
                .cookieFreeSession().data(for: request)
            let http = (response as? HTTPURLResponse)?
                .statusCode ?? -1
            guard (200..<300).contains(http),
                  let session = parseQQAndroidSession(data) else {
                await logFailure(
                    "QQ GetSession 失败：HTTP \(http)，"
                    + "时长上报将以空 uid/sid 尝试")
                return nil
            }
            androidSessionLock.lock()
            SecureSecondaryStore.setString(uin, forKey: "qqAndroidSessionUin")
            SecureSecondaryStore.setString(session.uid, forKey: "qqAndroidSessionUID")
            SecureSecondaryStore.setString(session.sid, forKey: "qqAndroidSessionSID")
            defaults.set(now, forKey: "qqAndroidSessionAt")
            androidSessionLock.unlock()
            await logInfo("QQ GetSession 成功，uid/sid 已缓存")
            return session
        } catch {
            await logFailure(
                "QQ GetSession 失败：\(error.localizedDescription)，"
                + "时长上报将以空 uid/sid 尝试")
            return nil
        }
    }

    /// `req_0.data.session.{uid,sid}` (req_1/root tolerated).
    static func parseQQAndroidSession(
        _ data: Data
    ) -> QQAndroidSession? {
        guard let root = try? jsonObject(data) else { return nil }
        for box in [dict(root["req_0"]), dict(root["req_1"]), root] {
            let session = dict(dict(box["data"])["session"])
            if let uid = string(session, ["uid"]),
               let sid = string(session, ["sid"]) {
                return QQAndroidSession(uid: uid, sid: sid)
            }
        }
        return nil
    }

    /// Android comm as ordered pairs (XML root element order
    /// follows it). All values are strings, as the Android
    /// client sends them. uid/sid keys appear only with a
    /// session, matching GetSession's own comm.
    static func androidComm(
        uin: String, authst: String, loginType: String?,
        device: QQAndroidDevice, session: QQAndroidSession?,
        optime: Int
    ) -> [(String, String)] {
        var comm: [(String, String)] = [
            ("ct", "11"), ("cv", "20090008"), ("v", "20090008"),
            ("chid", "10003505"), ("qq", uin), ("authst", authst),
            ("tmeAppID", "qqmusic"),
            ("tmeLoginType", loginType ?? "2"),
            ("traceid", "10002_\(uin)_\(optime)"),
            ("QIMEI36", ""),
            ("OpenUDID", device.openUDID),
            ("udid", device.openUDID),
        ]
        if let session { comm.append(("uid", session.uid)) }
        comm.append(("OpenUDID2", device.openUDID2))
        if let session { comm.append(("sid", session.sid)) }
        comm.append(("aid", device.androidID))
        comm.append(("os_ver", device.osVersion))
        comm.append(("phonetype", device.model))
        return comm
    }

    /// `timekey` checksum: uppercase MD5 of
    /// optime + playedSeconds + uin + salt (Android client
    /// salt, public in qm-api-rs).
    static func qqTimekey(optime: Int, seconds: Int,
                          uin: String) -> String {
        let raw = "\(optime)\(seconds)\(uin)gk2$Lh-&l4#!4iow"
        return Insecure.MD5.hash(data: Data(raw.utf8))
            .map { String(format: "%02X", $0) }.joined()
    }

    /// Listening-time upload (Android imusic_tj). True only
    /// when the gateway answers HTTP 2xx AND its decoded
    /// business code is 0; anything else stays in the outbox.
    @discardableResult
    static func reportListeningTime(
        songMid: String, songID: String, seconds: Int,
        expectedUin: String? = nil,
        audioDurationMS: Int? = nil, vkey: String? = nil,
        singerID: String? = nil, coSinger: String? = nil
    ) async -> Bool {
        let uin = expectedUin ?? PlatformAccountStore.storedQQUin
        guard let uin,
              let cookie = PlatformAccountStore.qqCookie(
                  accountID: uin)
        else { return false }
        guard (1...86_400).contains(seconds),
              let songIDValue = Int(songID), songIDValue > 0 else {
            await logFailure(
                "QQ听歌时长上报跳过：参数无效 songid=\(songID) 秒数=\(seconds)")
            return false
        }
        let fields = PlatformAccountStore.cookieFields(cookie)
        let authst = fields["qm_keyst"] ?? fields["qqmusic_key"] ?? ""
        let loginType = fields["tmeLoginType"] ?? fields["login_type"]
        let device = qqAndroidDevice()
        let session = await qqAndroidSession(
            uin: uin, authst: authst, loginType: loginType,
            cookie: cookie, device: device)
        let optime = Int(Date().timeIntervalSince1970)
        let resolvedVkey = vkey ?? cachedVkey(songMid: songMid, uin: uin) ?? ""
        let xml = listeningTimeXML(
            uin: uin, authst: authst, loginType: loginType,
            songID: songID, seconds: seconds,
            audioDurationMS: audioDurationMS ?? seconds * 1000,
            vkey: resolvedVkey, singerID: singerID ?? "0",
            coSinger: coSinger ?? "", optime: optime,
            session: session, device: device)
        guard let gz = gzip(Data(xml.utf8)),
              let url = URL(string:
                "https://stat6.y.qq.com/android/fcgi-bin/imusic_tj")
        else { return false }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = gz
        request.timeoutInterval = 10
        request.setValue(cookie, forHTTPHeaderField: "Cookie")
        request.setValue("gzip", forHTTPHeaderField: "Content-Encoding")
        request.setValue("application/octet-stream",
                         forHTTPHeaderField: "Content-Type")
        request.setValue("*/*", forHTTPHeaderField: "Accept")
        request.setValue(
            "QQMusic 20090008(android \(device.osVersion))",
            forHTTPHeaderField: "User-Agent")
        do {
            let (data, response) = try await PlatformAccountStore
                .cookieFreeSession().data(for: request)
            let http = (response as? HTTPURLResponse)?
                .statusCode ?? -1
            let decoded = parseImusicTjResponse(data)
            let ok = (200..<300).contains(http)
                && decoded?.code == 0
            await logInfo(
                "QQ听歌时长上报 imusic_tj：HTTP \(http)，"
                + "code=\(decoded.map { String($0.code) } ?? "解码失败")"
                + (decoded?.msg.isEmpty == false
                   ? " msg=\(decoded!.msg)" : "")
                + "，秒数 \(seconds)，songid=\(songID)，"
                + "authst有=\(!authst.isEmpty)，"
                + "uid/sid有=\(session != nil)，"
                + "vkey有=\(!resolvedVkey.isEmpty)，"
                + (ok ? "已确认" : "未确认，待重试"))
            return ok
        } catch {
            await logFailure(
                "QQ听歌时长上报失败：\(error.localizedDescription)，待重试")
            return false
        }
    }

    /// Pure XML builder (testable): Android comm elements +
    /// cid 228 + one cmd=1 item.
    static func listeningTimeXML(
        uin: String, authst: String, loginType: String?,
        songID: String, seconds: Int, audioDurationMS: Int,
        vkey: String, singerID: String, coSinger: String,
        optime: Int, session: QQAndroidSession?,
        device: QQAndroidDevice
    ) -> String {
        func escAttr(_ v: String) -> String {
            v.replacingOccurrences(of: "&", with: "&amp;")
             .replacingOccurrences(of: "<", with: "&lt;")
             .replacingOccurrences(of: ">", with: "&gt;")
             .replacingOccurrences(of: "\"", with: "&quot;")
             .replacingOccurrences(of: "'", with: "&apos;")
             .replacingOccurrences(of: "\n", with: "")
             .replacingOccurrences(of: "\r", with: "")
        }
        func escText(_ v: String) -> String {
            v.replacingOccurrences(of: "&", with: "&amp;")
             .replacingOccurrences(of: "<", with: "&lt;")
             .replacingOccurrences(of: ">", with: "&gt;")
        }
        // string27: base64 scene JSON (foreground, screen on,
        // play page ~40% of the play), Android client shape.
        let scene = "{\"screen_on\":1,\"app_in\":1,"
            + "\"app_time\":\(seconds),"
            + "\"playpage_time\":\(seconds * 2 / 5)}"
        let sceneB64 = Data(scene.utf8).base64EncodedString()
        let attrs: [(String, String)] = [
            ("cmd", "1"), ("optime", String(optime)),
            ("nettype", "1030"), ("QQ", uin),
            ("uid", session?.uid ?? ""),
            ("os", device.osVersion), ("model", device.model),
            ("version", "20.9.0.8"), ("songtype", "0"),
            ("playtype", "5"), ("from", "8,"),
            ("openstore", "0"), ("crytype", "2"),
            ("paytype", "1"), ("hijackflag", "1001"),
            ("desktoplyric", "0"), ("playdevice", "0"),
            ("playlist_mode", "0"), ("outdev", "0"),
            ("url", "16"), ("playmode", "1"),
            ("repeat_times", "-1"), ("string25", "free"),
            ("string26", "n"), ("string29", "0"),
            ("supersound", "5"), ("cdn", ""), ("cdnip", ""),
            ("hasFirstBuffer", "3"), ("filetype", "4"),
            ("err", "0"), ("time2", "161"),
            ("issoftdecode", "1"), ("component_type", "-1"),
            ("wait_time", "325"), ("player_retry", "0"),
            ("audiotime", String(audioDurationMS)),
            ("timekey", qqTimekey(optime: optime,
                                  seconds: seconds, uin: uin)),
            ("co_singer", coSinger), ("vkey", vkey),
            ("time", String(seconds)),
            ("play_duration_mi", String(seconds * 1000)),
            ("errcode", ""), ("play_speed", "1.0"),
            ("vip_level", "69632"), ("audio_effect", "0:0"),
            ("string27", sceneB64), ("songid", songID),
            ("singerid", singerID), ("fversion", "0"),
            ("buildver", "1"),
        ]
        var xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n<root>\r\n"
        // XML root always carries uid/sid elements (empty when
        // GetSession failed), unlike the GetSession comm.
        let comm = androidComm(
            uin: uin, authst: authst, loginType: loginType,
            device: device,
            session: session ?? QQAndroidSession(uid: "", sid: ""),
            optime: optime)
        for (key, value) in comm {
            xml += "    <\(key)>\(escText(value))</\(key)>\r\n"
        }
        xml += "    <cid>228</cid>\r\n    <item"
        for (key, value) in attrs {
            xml += " \(key)=\"\(escAttr(value))\""
        }
        xml += "/>\r\n</root>"
        return xml
    }

    /// Decoded imusic_tj business reply.
    struct ImusicTjResponse: Equatable {
        var code: Int
        var msg: String
    }

    /// Reply shape: 5 zero bytes + zlib JSON (plain JSON also
    /// accepted). Nil on any other encoding or bad JSON, so a
    /// garbled reply never counts as success.
    static func parseImusicTjResponse(
        _ data: Data
    ) -> ImusicTjResponse? {
        let payload: Data
        if data.first == UInt8(ascii: "{") {
            payload = data
        } else if data.count > 5,
                  data.prefix(5).allSatisfy({ $0 == 0 }) {
            guard let inflated = inflateZlib(Data(data.dropFirst(5)))
            else { return nil }
            payload = inflated
        } else {
            return nil
        }
        guard let root = try? jsonObject(payload),
              let code = int(root, ["code"]) else { return nil }
        return ImusicTjResponse(
            code: code, msg: string(root, ["msg", "errmsg"]) ?? "")
    }

    /// zlib (RFC 1950) inflate capped at 64 KiB. Apple's
    /// COMPRESSION_ZLIB is raw DEFLATE, so the 2-byte zlib
    /// header and 4-byte Adler trailer are stripped first
    /// (a payload without a valid zlib header is tried raw).
    static func inflateZlib(_ data: Data) -> Data? {
        var raw = data
        if data.count > 6 {
            let cmf = data[data.startIndex]
            let flg = data[data.index(after: data.startIndex)]
            if cmf & 0x0F == 8,
               (Int(cmf) << 8 | Int(flg)) % 31 == 0 {
                raw = Data(data.dropFirst(2).dropLast(4))
            }
        }
        guard !raw.isEmpty else { return nil }
        var dst = [UInt8](repeating: 0, count: 64 * 1024)
        let written = raw.withUnsafeBytes { src -> Int in
            guard let base = src.baseAddress else { return 0 }
            return compression_decode_buffer(
                &dst, dst.count,
                base.assumingMemoryBound(to: UInt8.self),
                raw.count, nil, COMPRESSION_ZLIB)
        }
        guard written > 0 else { return nil }
        return Data(dst.prefix(written))
    }

    /// Minimal gzip wrapper over raw DEFLATE (Compression).
    /// COMPRESSION_ZLIB emits raw DEFLATE (no zlib wrapper),
    /// so the output goes between the gzip header and the
    /// CRC/size trailer untouched — the previous version
    /// stripped 2+4 bytes off it, corrupting every body.
    static func gzip(_ data: Data) -> Data? {
        guard !data.isEmpty else { return nil }
        var dst = [UInt8](
            repeating: 0, count: data.count + data.count / 10 + 64)
        let written = data.withUnsafeBytes { src -> Int in
            guard let base = src.baseAddress else { return 0 }
            return compression_encode_buffer(
                &dst, dst.count,
                base.assumingMemoryBound(to: UInt8.self),
                data.count, nil, COMPRESSION_ZLIB)
        }
        guard written > 0 else { return nil }
        var out = Data([0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 255])
        out.append(contentsOf: dst.prefix(written))
        var crc = crc32(data)
        var size = UInt32(truncatingIfNeeded: data.count)
        withUnsafeBytes(of: &crc) { out.append(contentsOf: $0) }
        withUnsafeBytes(of: &size) { out.append(contentsOf: $0) }
        return out
    }

    static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFF_FFFF
        for byte in data {
            crc ^= UInt32(byte)
            for _ in 0..<8 {
                crc = (crc >> 1)
                    ^ (0xEDB8_8320 & (0 &- (crc & 1)))
            }
        }
        return ~crc
    }

    /// Pure param builder (testable) for ReportPlayRecentlyInfo.
    static func playReportBody(songMid: String, songID: String,
                               listenCnt: Int,
                               lastTime: Int) -> [String: Any] {
        ["data": [[
            "id": songID,
            "type": 2,
            "lastTime": lastTime,
            "listenCnt": max(1, listenCnt),
            "auxillaryID": songMid,
        ]]]
    }

    // MARK: - Transport

    private static func fetch(
        _ url: URL, useCookie: Bool = true,
        expectedAccountID: String? = nil
    ) async throws -> Data {
        try await fetch(URLRequest(url: url),
                        useCookie: useCookie,
                        expectedAccountID: expectedAccountID)
    }

    /// Cookie-free session: the shared jar could re-attach a
    /// session to anonymous retries, plant cookies from any
    /// response, and follow redirects carrying them.
    private static let transportSession =
        PlatformAccountStore.cookieFreeSession()

    private static func fetch(
        _ request: URLRequest, useCookie: Bool = true,
        cookieOverride: String? = nil,
        expectedAccountID: String? = nil
    ) async throws -> Data {
        var request = request
        guard let url = request.url,
              PlatformAccountStore.isTrustedQQURL(url)
        else { throw ClientError.badResponse }
        request.timeoutInterval = 10 // Beta9: fail faster on a hung platform request
        request.setValue("https://y.qq.com/", forHTTPHeaderField: "Referer")
        request.setValue(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15",
            forHTTPHeaderField: "User-Agent")
        request.httpShouldHandleCookies = false
        if useCookie {
            // Pinned: cookie only from that slot; gone slot
            // throws instead of falling back to active.
            let pinned: String?
            if let expectedAccountID {
                guard let slot = PlatformAccountStore
                        .qqCookie(accountID: expectedAccountID)
                else { throw ClientError.badResponse }
                if let cookieOverride,
                   PlatformAccountStore.parseUin(cookieOverride)
                       != expectedAccountID {
                    throw ClientError.badResponse
                }
                pinned = slot
            } else {
                pinned = cookieOverride
                    ?? PlatformAccountStore.storedQQCookie
            }
            if let cookie = pinned, !cookie.isEmpty {
                request.setValue(cookie, forHTTPHeaderField: "Cookie")
            } else {
                request.setValue(nil, forHTTPHeaderField: "Cookie")
            }
        } else {
            request.setValue(nil, forHTTPHeaderField: "Cookie")
        }
        do {
            let (data, response) = try await transportSession
                .data(for: request)
            // A redirect off the allowlist must not be
            // trusted as a QQ answer.
            if let finalURL = response.url,
               !PlatformAccountStore.isTrustedQQURL(finalURL) {
                throw ClientError.badResponse
            }
            if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
                throw ClientError.httpStatus(http.statusCode)
            }
            return data
        } catch {
            await MainActor.run {
                RunLogStore.shared.log(
                    "QQ音乐请求失败（\(request.url?.path ?? "?")）：\(error.localizedDescription)",
                    level: .warning, category: "qqmusic")
            }
            throw error
        }
    }

    // MARK: - Pure parsers (testable)

    private static func jsonObject(_ data: Data) throws -> [String: Any] {
        // Some QQ endpoints wrap JSON in a callback despite format=json.
        var text = String(data: data, encoding: .utf8) ?? ""
        if let open = text.firstIndex(of: "{"), let close = text.lastIndex(of: "}") {
            text = String(text[open...close])
        }
        guard let object = try? JSONSerialization.jsonObject(with: Data(text.utf8)),
              let dict = object as? [String: Any] else {
            throw ClientError.badResponse
        }
        return dict
    }

    private static func dict(_ value: Any?) -> [String: Any] {
        value as? [String: Any] ?? [:]
    }

    private static func array(_ value: Any?) -> [[String: Any]] {
        (value as? [Any])?.compactMap { $0 as? [String: Any] } ?? []
    }

    private static func string(_ dict: [String: Any], _ keys: [String]) -> String? {
        for key in keys {
            if let value = dict[key] as? String, !value.isEmpty { return value }
            if let value = dict[key] as? NSNumber { return value.stringValue }
        }
        return nil
    }

    private static func int(_ dict: [String: Any], _ keys: [String]) -> Int? {
        for key in keys {
            if let value = dict[key] as? NSNumber { return value.intValue }
            if let value = dict[key] as? String { return Int(value) }
        }
        return nil
    }

    /// One QQ song object in either endpoint generation.
    static func trackRef(from song: [String: Any]) -> PlatformTrackRef? {
        guard let mid = string(song, ["mid", "songmid"]) else { return nil }
        let singers = array(song["singer"]).compactMap { string($0, ["name"]) }
        let album = dict(song["album"])
        let albumMid = string(album, ["pmid", "mid"])
            ?? string(song, ["albummid"])
        let file = dict(song["file"])
        var extra: [String: String] = [:]
        if let songID = string(song, ["id", "songid"]) { extra["songID"] = songID }
        if let mediaMid = string(file, ["media_mid"]) ?? string(song, ["strMediaMid"]) {
            extra["mediaMid"] = mediaMid
        }
        if let singerID = array(song["singer"]).first
            .flatMap({ string($0, ["id", "singerid"]) }) {
            extra["singerID"] = singerID
        }
        // Beta26: long-press 查看专辑/查看歌手/复制链接.
        if let albumMid { extra["albumID"] = albumMid }
        let singerMids = array(song["singer"]).compactMap {
            string($0, ["mid", "singermid", "singerMID"])
        }
        if !singerMids.isEmpty {
            extra["artistIDs"] = singerMids.joined(separator: ",")
        }
        extra["shareURL"] =
            "https://y.qq.com/n/ryqq_v2/songDetail/\(mid)"
        return PlatformTrackRef(
            platformID: platformID,
            trackID: mid,
            title: string(song, ["name", "songname", "title"]) ?? "",
            artist: singers.joined(separator: " / "),
            album: string(album, ["name"]) ?? string(song, ["albumname"]),
            durationMS: int(song, ["interval"]).map { min(max($0, 0), 86_400) * 1000 },
            coverURL: albumMid.map {
                "https://y.gtimg.cn/music/photo_new/T002R300x300M000\($0).jpg"
            },
            extra: extra.isEmpty ? nil : extra)
    }

    static func parseSearchSongs(_ data: Data) throws -> PlatformSearchResult {
        let root = try jsonObject(data)
        let song = dict(dict(root["data"])["song"])
        let tracks = array(song["list"]).compactMap(trackRef(from:))
        let total = int(song, ["totalnum"]) ?? tracks.count
        return PlatformSearchResult(tracks: tracks, hasMore: tracks.count < total)
    }

    static func parseSearchPlaylists(_ data: Data) throws -> [PlatformPlaylistRef] {
        let root = try jsonObject(data)
        return array(dict(root["data"])["list"]).compactMap { item in
            guard let id = string(item, ["dissid", "tid", "id"]) else { return nil }
            return PlatformPlaylistRef(
                platformID: platformID,
                playlistID: id,
                title: string(item, ["dissname", "name", "title"]) ?? "",
                coverURL: string(item, ["imgurl", "picurl", "cover"]),
                trackCount: int(item, ["song_count", "songnum"]))
        }
    }

    /// musicu desktop search: `req_1.data.body.song.list` /
    /// `songlist.list`, song objects in the same shape trackRef
    /// already reads. A non-zero module code is an explicit error.
    static func parseMusicuSearch(_ data: Data) throws -> PlatformSearchResult {
        let outcome = try parseMusicuSearchOutcome(data)
        // A non-zero module code with nothing usable is an
        // explicit error for direct callers; the search paths
        // use the outcome form so the filtered shape can fall
        // back instead of dying.
        if outcome.blocked, let code = outcome.code, code != 0 {
            throw ClientError.apiCode(code)
        }
        return outcome.result
    }

    static func parseMusicuSearchOutcome(_ data: Data) throws
        -> MusicuSearchOutcome {
        let root = try jsonObject(data)
        let req = dict(root["req_1"])
        let code = int(req, ["code"])
        let body = dict(dict(req["data"])["body"])
        let tracks = array(dict(body["song"])["list"])
            .compactMap(trackRef(from:))
        let albums = array(dict(body["album"])["list"])
            .compactMap { item -> PlatformPlaylistRef? in
                guard let mid = string(item, ["albumMID", "albumMid", "mid"])
                else { return nil }
                return PlatformPlaylistRef(
                    platformID: platformID,
                    playlistID: "album:\(mid)",
                    title: string(item, ["albumName", "name", "title"]) ?? "",
                    coverURL: string(item, ["albumPic", "pic"]).map {
                        $0.replacingOccurrences(of: "http://", with: "https://")
                    } ?? "https://y.gtimg.cn/music/photo_new/"
                        + "T002R300x300M000\(mid).jpg",
                    trackCount: int(item, ["song_count", "songnum"]))
            }
        // Verified live 2026-12-25: search_type 1 singer rows carry
        // singerMID/singerName/singerPic/songNum/albumNum.
        let artists = array(dict(body["singer"])["list"])
            .compactMap { item -> PlatformArtistRef? in
                guard let mid = string(item, ["singerMID", "singerMid", "mid"])
                else { return nil }
                return PlatformArtistRef(
                    platformID: platformID, artistID: mid,
                    name: string(item, ["singerName", "name"]) ?? "",
                    avatarURL: string(item, ["singerPic", "pic"]).map {
                        $0.replacingOccurrences(of: "http://", with: "https://")
                    } ?? "https://y.gtimg.cn/music/photo_new/"
                        + "T001R300x300M000\(mid).jpg",
                    trackCount: int(item, ["songNum", "song_num"]),
                    albumCount: int(item, ["albumNum", "album_num"]))
            }
        let playlists = array(dict(body["songlist"])["list"])
            .compactMap { item -> PlatformPlaylistRef? in
                guard let id = string(item, ["dissid", "tid", "id"])
                else { return nil }
                return PlatformPlaylistRef(
                    platformID: platformID, playlistID: id,
                    title: string(item, ["dissname", "name", "title"]) ?? "",
                    coverURL: string(item, ["imgurl", "picurl", "cover"]),
                    trackCount: int(item, ["song_count", "songnum"]))
            }
        let meta = dict(dict(req["data"])["meta"])
        let total = int(meta, ["sum"]) ?? tracks.count
        return MusicuSearchOutcome(
            result: PlatformSearchResult(
                tracks: tracks, playlists: playlists,
                artists: artists, albums: albums,
                hasMore: tracks.count < total),
            code: code, isFilter: int(meta, ["is_filter"]))
    }

    static func musicuSearchFilter(_ data: Data) -> Int? {
        guard let root = try? jsonObject(data) else { return nil }
        return int(dict(dict(dict(root["req_1"])["data"])["meta"]),
                   ["is_filter"])
    }

    /// smartbox fallback: `data.song.itemlist` rows carry
    /// mid/name/singer only — no album or duration, left nil
    /// rather than invented.
    static func parseSmartboxSearch(_ data: Data) throws -> PlatformSearchResult {
        let root = try jsonObject(data)
        if let code = int(root, ["code"]), code != 0 {
            throw ClientError.apiCode(code)
        }
        let tracks = array(dict(dict(root["data"])["song"])["itemlist"])
            .compactMap { item -> PlatformTrackRef? in
                guard let mid = string(item, ["mid"]) else { return nil }
                var extra: [String: String] = [:]
                if let songID = string(item, ["id", "docid"]) {
                    extra["songID"] = songID
                }
                return PlatformTrackRef(
                    platformID: platformID, trackID: mid,
                    title: string(item, ["name"]) ?? "",
                    artist: string(item, ["singer"]) ?? "",
                    album: nil, durationMS: nil, coverURL: nil,
                    extra: extra.isEmpty ? nil : extra)
            }
        let albums = array(dict(dict(root["data"])["album"])["itemlist"])
            .compactMap { item -> PlatformPlaylistRef? in
                guard let mid = string(item, ["mid"]) else { return nil }
                return PlatformPlaylistRef(
                    platformID: platformID,
                    playlistID: "album:\(mid)",
                    title: string(item, ["name"]) ?? "",
                    coverURL: string(item, ["pic"]).map {
                        $0.replacingOccurrences(
                            of: "http://", with: "https://")
                    },
                    trackCount: nil)
            }
        // Singer rows ride along too (verified live on Android
        // 2026-12-26: data.singer.itemlist carries mid/name/pic),
        // so a filtered 歌手 tab still has a fallback instead of
        // a fake empty.
        let artists = array(dict(dict(root["data"])["singer"])["itemlist"])
            .compactMap { item -> PlatformArtistRef? in
                guard let mid = string(item, ["mid"]) else { return nil }
                return PlatformArtistRef(
                    platformID: platformID, artistID: mid,
                    name: string(item, ["name", "singer"]) ?? "",
                    avatarURL: string(item, ["pic"]).map {
                        $0.replacingOccurrences(
                            of: "http://", with: "https://")
                    } ?? "https://y.gtimg.cn/music/photo_new/"
                        + "T001R300x300M000\(mid).jpg",
                    trackCount: nil, albumCount: nil)
            }
        return PlatformSearchResult(tracks: tracks, artists: artists,
                                    albums: albums)
    }

    /// Full song object via musicu song detail; nil on any failure.
    static func songDetail(mid: String) async -> PlatformTrackRef? {
        var request = URLRequest(
            url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        request.setValue("application/json",
                         forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "comm": musicuComm(),
            "req_1": [
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": ["song_mid": mid],
            ],
        ])
        guard let data = try? await fetch(request) else { return nil }
        return parseSongDetail(data)
    }

    static func parseSongDetail(_ data: Data) -> PlatformTrackRef? {
        guard let root = try? jsonObject(data) else { return nil }
        let info = dict(dict(dict(root["req_1"])["data"])["track_info"])
        return info.isEmpty ? nil : trackRef(from: info)
    }

    /// Fills missing media_mid/album/duration/cover in one
    /// CgiGetTrackInfo batch (verified live 2026-12-24; types
    /// must match mids in length), preserving order; failures
    /// keep the original refs.
    static func enrichedTracks(
        _ tracks: [PlatformTrackRef]) async -> [PlatformTrackRef] {
        let needy = tracks.filter {
            $0.extra?["mediaMid"] == nil || $0.coverURL == nil
        }
        guard !needy.isEmpty else { return tracks }
        var request = URLRequest(
            url: URL(string: "https://u.y.qq.com/cgi-bin/musicu.fcg")!)
        request.httpMethod = "POST"
        request.setValue("application/json",
                         forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "comm": musicuComm(),
            "req_1": [
                "module": "music.trackInfo.UniformRuleCtrl",
                "method": "CgiGetTrackInfo",
                "param": [
                    "ids": [Int](),
                    "mids": needy.map(\.trackID),
                    "types": Array(repeating: 0, count: needy.count),
                    "scene": 0, "modify_stamp": [Int](),
                    "ctx": 0, "client": 1,
                ],
            ],
        ])
        guard let data = try? await fetch(request),
              let full = parseTrackInfoBatch(data) else { return tracks }
        let byMid = Dictionary(
            full.map { ($0.trackID, $0) },
            uniquingKeysWith: { first, _ in first })
        return tracks.map { track in
            guard var merged = byMid[track.trackID] else { return track }
            if merged.title.isEmpty { merged.title = track.title }
            if merged.artist.isEmpty { merged.artist = track.artist }
            return merged
        }
    }

    static func parseTrackInfoBatch(_ data: Data) -> [PlatformTrackRef]? {
        guard let root = try? jsonObject(data) else { return nil }
        let list = array(dict(dict(root["req_1"])["data"])["tracks"])
        let tracks = list.compactMap(trackRef(from:))
        return tracks.isEmpty ? nil : tracks
    }

    /// Album detail (search album cards, playlistID "album:<mid>").
    static func albumDetail(mid: String) async throws
        -> PlatformPlaylistResult {
        var components = URLComponents(
            string: "https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg")!
        components.queryItems = [
            .init(name: "albummid", value: mid),
            .init(name: "format", value: "json"),
            .init(name: "g_tk", value: String(gTK)),
            .init(name: "platform", value: "yqq.json"),
            .init(name: "needNewCode", value: "0"),
        ]
        return try parseAlbumDetail(try await fetch(components.url!),
                                    mid: mid)
    }

    static func parseAlbumDetail(_ data: Data, mid: String) throws
        -> PlatformPlaylistResult {
        let root = try jsonObject(data)
        let album = dict(root["data"])
        guard !album.isEmpty else { throw ClientError.badResponse }
        let tracks = array(album["list"]).compactMap(trackRef(from:))
        return PlatformPlaylistResult(
            playlist: PlatformPlaylistRef(
                platformID: platformID, playlistID: "album:\(mid)",
                title: string(album, ["name"]) ?? "",
                coverURL: "https://y.gtimg.cn/music/photo_new/"
                    + "T002R300x300M000\(mid).jpg",
                trackCount: int(album, ["total_song_num"]) ?? tracks.count),
            tracks: tracks)
    }

    static func parsePlaylistDetail(_ data: Data,
                                    playlistID: String) throws -> PlatformPlaylistResult {
        let root = try jsonObject(data)
        guard let cd = array(root["cdlist"]).first else { throw ClientError.badResponse }
        let tracks = array(cd["songlist"]).compactMap(trackRef(from:))
        let playlist = PlatformPlaylistRef(
            platformID: platformID,
            playlistID: playlistID,
            title: string(cd, ["dissname", "name"]) ?? "",
            coverURL: string(cd, ["logo", "picurl"]),
            trackCount: int(cd, ["songnum"]) ?? tracks.count)
        return PlatformPlaylistResult(playlist: playlist, tracks: tracks)
    }

    static func parseToplists(_ data: Data) throws -> [Toplist] {
        let root = try jsonObject(data)
        return array(dict(root["data"])["topList"]).compactMap { item in
            guard let id = string(item, ["id", "topId"]) else { return nil }
            let preview = array(item["songList"]).prefix(3).map { song in
                let name = string(song, ["songname", "name"]) ?? ""
                let singer = string(song, ["singername", "singer"]) ?? ""
                return singer.isEmpty ? name : "\(name) - \(singer)"
            }
            return Toplist(
                id: id,
                title: string(item, ["topTitle", "title", "name"]) ?? "",
                coverURL: string(item, ["picUrl", "picurl"]),
                preview: preview)
        }
    }

    static func parseToplistDetail(_ data: Data,
                                   toplistID: String) throws -> PlatformPlaylistResult {
        let root = try jsonObject(data)
        let tracks = array(root["songlist"]).compactMap { entry -> PlatformTrackRef? in
            trackRef(from: dict(entry["data"]).isEmpty ? entry : dict(entry["data"]))
        }
        let topinfo = dict(root["topinfo"])
        let playlist = PlatformPlaylistRef(
            platformID: platformID,
            playlistID: "top:\(toplistID)",
            title: string(topinfo, ["ListName", "name"]) ?? "",
            coverURL: string(topinfo, ["pic_v12", "picUrl"]),
            trackCount: tracks.count)
        return PlatformPlaylistResult(playlist: playlist, tracks: tracks)
    }

    static func parseVkey(_ data: Data) throws -> URL {
        let root = try jsonObject(data)
        let req = dict(root["req_1"])
        let payload = dict(req["data"])
        let sip = (payload["sip"] as? [Any])?.compactMap { $0 as? String } ?? []
        let infos = array(payload["midurlinfo"])
        guard let purl = infos.first.flatMap({ string($0, ["purl"]) }),
              let host = sip.first else {
            // Surface why purl is empty: module code + per-song
            // result (e.g. 104003 = no permission/VIP) in the log.
            let code = int(req, ["code"]) ?? int(root, ["code"]) ?? -1
            let result = infos.first.flatMap { int($0, ["result"]) } ?? -1
            throw ClientError.apiCode(code != 0 ? code : result)
        }
        let joined = host + purl
        guard let url = URL(string: joined.replacingOccurrences(
            of: "http://", with: "https://")) else {
            throw ClientError.noPlayableURL
        }
        return url
    }

    static func parseLyrics(_ data: Data) throws -> PlatformLyricsResult {
        let root = try jsonObject(data)
        func decode(_ value: String?) -> String? {
            guard let value, !value.isEmpty else { return nil }
            if value.contains("[") { return value }
            // nobase64 is sometimes ignored; fall back to base64.
            if let decoded = Data(base64Encoded: value),
               let text = String(data: decoded, encoding: .utf8) {
                return text
            }
            return value
        }
        guard let lyric = decode(root["lyric"] as? String) else {
            throw ClientError.badResponse
        }
        return PlatformLyricsResult(
            lyric: lyric, translation: decode(root["trans"] as? String))
    }

    /// Profile-homepage payload semantics (jsososo/QQMusicApi
    /// routes/user.js `/detail`; Coda qqmusic.md): `data.mymusic`
    /// holds the system lists （我喜欢 first), `data.mydiss.list`
    /// the playlists the user CREATED. Collected playlists live
    /// on a different endpoint (`fcg_get_profile_order_asset`)
    /// and never appear here.
    ///
    /// Beta17 root cause of「创建区只有我喜欢」: Beta16 still
    /// demoted a `mydiss` row when an "explicit creator uin"
    /// disagreed with the account — but the creator fields QQ
    /// sends are encrypted (`encrypt_uin` / `hostuin`), and the
    /// old `numericUin` extracted the digits out of that
    /// alphanumeric string, producing a number that never
    /// equals the account uin. Every created playlist
    /// (Kite/凛江劍起雪…) was demoted to `subscribed` again.
    /// The homepage is already queried with `userid=<own uin>`,
    /// so `mydiss` rows are created unconditionally; creator
    /// fields are only recorded (names, never values) in the
    /// classification basis for the run log.
    static func parseUserPlaylists(_ data: Data,
                                   ownUin: String? = nil) throws -> UserPlaylists {
        let root = try jsonObject(data)
        let payload = dict(root["data"])
        guard !payload.isEmpty else {
            // Signed-out / fallback-only cookies answer code 1000
            // with empty data; surface the code instead of a
            // generic failure so the log says why.
            if let code = int(root, ["code"]), code != 0 {
                throw ClientError.apiCode(code)
            }
            throw ClientError.badResponse
        }
        func row(_ item: [String: Any]) -> PlatformPlaylistRef? {
            guard let id = string(item, ["dissid", "diss_id", "tid",
                                         "id"]),
                  id != "0" else { return nil }
            return PlatformPlaylistRef(
                platformID: platformID,
                playlistID: id,
                title: string(item, ["dissname", "dirName", "title",
                                     "name"]) ?? "",
                coverURL: string(item, ["picurl", "imgurl", "cover",
                                        "logo"]),
                trackCount: int(item, ["songnum", "song_num",
                                       "song_count", "num0"]),
                extra: int(item, ["dirId", "dir_id", "dirid"])
                    .map { ["dirId": String($0)] })
        }
        /// Only a purely numeric value (optional `o` prefix) is
        /// comparable with the account uin. An encrypted uin is
        /// alphanumeric — extracting its digits (the Beta16
        /// bug) invents a number that matches nobody.
        func numericUin(_ value: String?) -> String? {
            guard var value else { return nil }
            value = value.trimmingCharacters(in: .whitespaces)
            if value.hasPrefix("o") { value.removeFirst() }
            guard !value.isEmpty, value.allSatisfy(\.isNumber)
            else { return nil }
            let trimmed = value.drop(while: { $0 == "0" })
            return trimmed.isEmpty ? "0" : String(trimmed)
        }
        let own = numericUin(ownUin)
        let creatorBlock = dict(payload["creator"])
        let profileCreatorUin = numericUin(
            string(creatorBlock, ["uin", "hostuin", "host_uin"]))
        let creatorFields = creatorBlock.keys.sorted()
            .joined(separator: ",")

        // Tolerant list locations: mymusic/mydiss have shipped
        // as bare arrays and as {list:[…]} dicts across
        // endpoint generations.
        func rows(_ value: Any?) -> [[String: Any]] {
            let direct = array(value)
            if !direct.isEmpty { return direct }
            let box = dict(value)
            for key in ["list", "v_list", "v_playlist"] {
                let nested = array(box[key])
                if !nested.isEmpty { return nested }
            }
            return []
        }
        let mymusicRows = rows(payload["mymusic"])
        let mydissRows = rows(payload["mydiss"])
        let mydissBox = dict(payload["mydiss"])
        let mydissNum = int(mydissBox, ["num", "total", "count"])

        var created: [PlatformPlaylistRef] = []
        var subscribed: [PlatformPlaylistRef] = []
        var basis: [String] = [
            "主页回包：data字段["
            + payload.keys.sorted().joined(separator: ",")
            + "]，mymusic \(mymusicRows.count)条，"
            + "mydiss \(mydissRows.count)条"
            + (mydissNum.map { "（num=\($0)）" } ?? "")
            + "，creator字段[\(creatorFields)]，"
            + "主页creator纯数字uin"
            + (profileCreatorUin == nil ? "无（加密或缺失）"
               : profileCreatorUin == own ? "=本人" : "≠本人")
            + "，本人uin纯数字=\(own != nil)",
        ]
        func add(_ ref: PlatformPlaylistRef, toCreated: Bool, _ why: String) {
            let bucket = toCreated ? "创建" : "收藏"
            if created.contains(where: { $0.playlistID == ref.playlistID })
                || subscribed.contains(where: {
                    $0.playlistID == ref.playlistID
                }) {
                basis.append("「\(ref.title)」(id=\(ref.playlistID))"
                             + "→重复合并：\(why)")
                return
            }
            if toCreated { created.append(ref) } else { subscribed.append(ref) }
            basis.append("「\(ref.title)」(id=\(ref.playlistID))"
                         + "→\(bucket)：\(why)")
        }
        for item in mymusicRows {
            guard let ref = row(item) else {
                basis.append("mymusic条目无可用id，跳过（字段:"
                             + item.keys.sorted()
                                 .joined(separator: ",") + "）")
                continue
            }
            add(ref, toCreated: true, "mymusic系统列表")
        }
        for item in mydissRows {
            guard let ref = row(item) else {
                basis.append("mydiss条目无可用id，跳过（字段:"
                             + item.keys.sorted()
                                 .joined(separator: ",") + "）")
                continue
            }
            let fields = item.keys.sorted().joined(separator: ",")
            add(ref, toCreated: true,
                "mydiss.list自建列表（主页已按本人userid查询，"
                + "creator字段不作降级依据；字段:\(fields)）")
        }
        return UserPlaylists(created: created, subscribed: subscribed,
                             classificationBasis: basis)
    }

    /// Tolerant profile parser over either payload generation
    /// (musicu `GetLoginUserInfo` or profile-homepage `creator`).
    /// Nickname/avatar come from the first profile-shaped dict.
    /// Membership is always nil here (see below).
    static func parseAccountProfile(
        _ data: Data, uin: String
    ) -> PlatformAccountInfo? {
        guard let root = try? jsonObject(data) else { return nil }

        // Only profile-shaped nodes: under a user/profile
        // key, or carrying nickname + avatar/id together.
        // Whole-payload first-match grabbed song/artist
        // names from nested lists.
        func collectDicts(_ value: Any, key: String?,
                          into: inout [[String: Any]]) {
            if let dict = value as? [String: Any] {
                let profileKeys: Set<String> = [
                    "user", "profile", "me", "userinfo",
                    "user_info", "account", "creator",
                    "data", "result",
                ]
                let hasNick = ["nickname", "nick_name", "nick",
                               "user_name"]
                    .contains { dict[$0] != nil }
                let hasIdentity = [
                    "avatar_url", "avatar", "headpic", "headurl",
                    "uid", "uin", "user_id", "id", "unique_id",
                    "is_vip", "vip_level",
                ].contains { dict[$0] != nil }
                if (key.map { profileKeys.contains($0) } ?? true)
                    && (hasNick || hasIdentity)
                    || (hasNick && hasIdentity) {
                    into.append(dict)
                }
                for (childKey, child) in dict {
                    collectDicts(child, key: childKey, into: &into)
                }
            } else if let list = value as? [Any] {
                // Lists are songs/artists, not the account.
                for child in list {
                    if let dict = child as? [String: Any],
                       dict["track"] == nil, dict["song"] == nil {
                        continue
                    }
                    collectDicts(child, key: key, into: &into)
                }
            }
        }
        var dicts: [[String: Any]] = []
        collectDicts(root, key: nil, into: &dicts)

        let nicknameKeys = ["nick", "nickname", "name", "user_name"]
        let avatarKeys = ["headpic", "headurl", "head_url", "avatar",
                          "avatarurl", "avatar_url", "picurl"]
        var nickname: String?
        var avatar: String?
        for dict in dicts {
            if nickname == nil {
                nickname = string(dict, nicknameKeys)
            }
            if avatar == nil {
                avatar = string(dict, avatarKeys)
            }
            if nickname != nil, avatar != nil { break }
        }

        // Membership is NOT read here: the profile payloads do
        // not carry the real 绿钻/SVIP flags, and the spellings
        // guessed before never matched on device (always nil).
        // accountProfile() merges it from vip_login_base.
        return PlatformAccountInfo(
            platformID: platformID,
            accountID: uin,
            nickname: nickname ?? String(localized: "QQ音乐账号"),
            avatarURL: avatar
                ?? "https://q.qlogo.cn/headimg_dl?dst_uin=\(uin)&spec=100",
            membership: nil,
            signature: nil)
    }

    static func parseComments(_ data: Data,
                              pageSize: Int) throws -> PlatformCommentsResult {
        let root = try jsonObject(data)
        let comment = dict(root["comment"])
        let comments = array(comment["commentlist"]).map { item in
            PlatformComment(
                commentID: string(item, ["rootcommentid", "commentid"])
                    ?? UUID().uuidString,
                author: string(item, ["nick", "nickname"]) ?? "",
                avatarURL: string(item, ["avatarurl", "avatar"]),
                content: string(item, ["rootcommentcontent", "content"]) ?? "",
                likedCount: int(item, ["praisenum", "likenum"]) ?? 0,
                timeMS: int(item, ["time"]).map { Int64($0) * 1000 })
        }
        let total = int(comment, ["commenttotal", "total"]) ?? comments.count
        return PlatformCommentsResult(
            comments: comments, total: total,
            hasMore: comments.count >= pageSize)
    }
}
