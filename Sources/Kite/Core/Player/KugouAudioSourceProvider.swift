import CryptoKit
import Foundation

struct KugouAudioSourceProvider: AudioSourceProvider {
    let id: AudioSourceID = .kugou
    let displayName = AudioSourceID.kugou.displayName

    private let httpClient: AudioSourceClient

    init(httpClient: AudioSourceClient = .shared) {
        self.httpClient = httpClient
    }

    func resolve(track: Track) async throws -> ResolvedAudioSource? {
        // https, and the keyword goes through URLComponents
        // so &, =, + in a title cannot break out of the
        // query value (urlQueryAllowed left them raw).
        var components = URLComponents()
        components.scheme = "https"
        components.host = "mobilecdn.kugou.com"
        components.path = "/api/v3/search/song"
        components.queryItems = [
            URLQueryItem(name: "format", value: "json"),
            URLQueryItem(name: "keyword",
                         value: AudioSourceTrackMatcher.keyword(for: track)),
            URLQueryItem(name: "page", value: "1"),
            URLQueryItem(name: "pagesize", value: "10"),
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
              let dataObject = object["data"] as? [String: Any],
              let info = dataObject["info"] as? [[String: Any]]
        else { throw AudioSourceProviderError.invalidResponse }

        let matches = info.prefix(10).compactMap { item -> Song? in
            guard let hash = item["hash"] as? String,
                  let title = item["songname"] as? String,
                  let artist = item["singername"] as? String,
                  let duration = item["duration"] as? Int,
                  AudioSourceTrackMatcher.matches(
                    track: track,
                    title: title,
                    artist: artist,
                    durationMS: duration * 1_000
                  )
            else { return nil }
            let albumID = (item["album_id"] as? String) ?? String(item["album_id"] as? Int ?? 0)
            return Song(hash: hash, albumID: albumID)
        }
        // Every strict match gets its turn; the first
        // candidate's stream may be dead or preview-only.
        for match in matches {
            if Task.isCancelled { return nil }
            let key = Insecure.MD5.hash(data: Data("\(match.hash)kgcloudv2".utf8))
                .map { String(format: "%02x", $0) }
                .joined()
            var streamComponents = URLComponents()
            streamComponents.scheme = "https"
            streamComponents.host = "trackercdn.kugou.com"
            streamComponents.path = "/i/v2/"
            streamComponents.queryItems = [
                URLQueryItem(name: "key", value: key),
                URLQueryItem(name: "hash", value: match.hash),
                URLQueryItem(name: "appid", value: "1005"),
                URLQueryItem(name: "pid", value: "2"),
                URLQueryItem(name: "cmd", value: "25"),
                URLQueryItem(name: "behavior", value: "play"),
                URLQueryItem(name: "album_id", value: match.albumID),
            ]
            guard let streamURL = streamComponents.url?.absoluteString
            else { continue }
            guard let streamData = try? await httpClient.data(
                from: streamURL,
                source: id,
                operation: "resolve-stream"
            ),
                  let object = try? JSONSerialization.jsonObject(with: streamData) as? [String: Any],
                  let urlString = (object["url"] as? [String])?.first,
                  let url = URL.httpsUpgraded(from: urlString),
                  url.scheme?.lowercased() == "https",
                  !UnblockService.hasTrialMarker(object),
                  !UnblockService.isLikelyTrialURL(url),
                  !UnblockService.isTrialDuration(
                    trackDurationMS: track.durationMS,
                    declaredMS: UnblockService.declaredDurationMS(object))
            else { continue }
            return ResolvedAudioSource(id: id, displayName: displayName, url: url, serving: .unattributed("酷狗音乐"))
        }
        return nil
    }

    private struct Song {
        let hash: String
        let albumID: String
    }
}
