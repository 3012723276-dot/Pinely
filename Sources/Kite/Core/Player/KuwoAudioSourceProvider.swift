import Foundation

struct KuwoAudioSourceProvider: AudioSourceProvider {
    let id: AudioSourceID = .kuwo
    let displayName = AudioSourceID.kuwo.displayName

    private let httpClient: AudioSourceClient

    init(httpClient: AudioSourceClient = .shared) {
        self.httpClient = httpClient
    }

    func resolve(track: Track) async throws -> ResolvedAudioSource? {
        var components = URLComponents()
        components.scheme = "https"
        components.host = "search.kuwo.cn"
        components.path = "/r.s"
        components.queryItems = [
            URLQueryItem(name: "correct", value: "1"),
            URLQueryItem(name: "vipver", value: "1"),
            URLQueryItem(name: "stype", value: "comprehensive"),
            URLQueryItem(name: "encoding", value: "utf8"),
            URLQueryItem(name: "rformat", value: "json"),
            URLQueryItem(name: "mobi", value: "1"),
            URLQueryItem(name: "show_copyright_off", value: "1"),
            URLQueryItem(name: "searchapi", value: "6"),
            URLQueryItem(name: "all",
                         value: AudioSourceTrackMatcher.keyword(for: track)),
        ]
        guard let searchURL = components.url?.absoluteString else {
            throw AudioSourceProviderError.invalidURL
        }
        let data = try await httpClient.data(
            from: searchURL,
            source: id,
            operation: "search"
        )
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let content = object["content"] as? [[String: Any]],
              content.count >= 2,
              let musicPage = content[1]["musicpage"] as? [String: Any],
              let songs = musicPage["abslist"] as? [[String: Any]]
        else { throw AudioSourceProviderError.invalidResponse }

        let matches = songs.prefix(10).compactMap { item -> Song? in
            guard let musicRID = item["MUSICRID"] as? String,
                  let rid = musicRID.components(separatedBy: "_").last,
                  let title = item["SONGNAME"] as? String,
                  let artist = item["ARTIST"] as? String
            else { return nil }
            let durationSeconds = Int((item["DURATION"] as? String) ?? "") ?? (item["DURATION"] as? Int ?? 0)
            guard AudioSourceTrackMatcher.matches(
                track: track,
                title: title,
                artist: artist,
                durationMS: durationSeconds * 1_000
            ) else { return nil }
            return Song(rid: rid)
        }
        for match in matches {
            if Task.isCancelled { return nil }
            var convertComponents = URLComponents()
            convertComponents.scheme = "https"
            convertComponents.host = "antiserver.kuwo.cn"
            convertComponents.path = "/anti.s"
            convertComponents.queryItems = [
                URLQueryItem(name: "type", value: "convert_url"),
                URLQueryItem(name: "format", value: "mp3"),
                URLQueryItem(name: "response", value: "url"),
                URLQueryItem(name: "rid", value: "MUSIC_\(match.rid)"),
            ]
            guard let convertURL = convertComponents.url?.absoluteString,
                  let body = try? await httpClient.data(
                    from: convertURL,
                    source: id,
                    operation: "resolve-stream",
                    userAgent: "okhttp/3.10.0"
                  ),
                  let text = String(data: body, encoding: .utf8),
                  let range = text.range(of: #"https?[^\s$"]+"#, options: .regularExpression),
                  // Kuwo hands back plain-http stream URLs;
                  // upgrade the scheme (prefix only, so any
                  // signed query survives) instead of playing
                  // cleartext.
                  let url = URL.httpsUpgraded(from: String(text[range])),
                  url.scheme?.lowercased() == "https",
                  !UnblockService.isLikelyTrialURL(url)
            else { continue }
            return ResolvedAudioSource(id: id, displayName: displayName, url: url, serving: .unattributed("酷我音乐"))
        }
        return nil
    }

    private struct Song {
        let rid: String
    }
}
