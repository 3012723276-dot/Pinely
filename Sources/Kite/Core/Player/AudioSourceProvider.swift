import Foundation

enum AudioSourceID: String, CaseIterable, Hashable {
    case qqmusic
    case qishui
    case pyncmd
    case kugou
    case kuwo

    /// Fixed fallback priority (Beta14): QQ音乐, then 汽水音乐,
    /// then pyncmd, then 酷狗/酷我. Settings lists the switches
    /// in this order and UnblockService collects results in it.
    static let priorityOrder: [AudioSourceID] = [
        .qqmusic, .qishui, .pyncmd, .kugou, .kuwo,
    ]

    /// All built-in sources are switchable in 查看音源
    /// (2026-12-28: QQ音乐/汽水音乐/pyncmd unlocked at the
    /// user's request). They still default on, and gray
    /// tracks try the enabled ones in the user's order.
    /// pyncmd supplies NetEase VIP tracks, so turning it
    /// off means non-VIP accounts may not play them.

    var displayName: String {
        switch self {
        case .pyncmd: return "pyncmd"
        case .kugou: return AppLanguageBundle.localizedString("酷狗音乐")
        case .kuwo: return AppLanguageBundle.localizedString("酷我音乐")
        case .qqmusic: return AppLanguageBundle.localizedString("QQ音乐")
        case .qishui: return AppLanguageBundle.localizedString("汽水音乐")
        }
    }
}

struct ResolvedAudioSource {
    let id: AudioSourceID
    let displayName: String
    let url: URL
    /// Real serving identity for dual-leg reporting: QQ/汽水
    /// matched ref, pyncmd's NetEase id, or unattributed for
    /// 酷狗/酷我 (no platform account to credit).
    var serving: PlaybackReporter.Serving? = nil
}

protocol AudioSourceProvider {
    var id: AudioSourceID { get }
    var displayName: String { get }

    func resolve(track: Track) async throws -> ResolvedAudioSource?
}

enum AudioSourceProviderError: LocalizedError {
    case invalidResponse
    case invalidURL
    case missingBitrate
    case missingStreamURL

    var errorDescription: String? {
        switch self {
        case .invalidResponse: return "Invalid audio-source response"
        case .invalidURL: return "Invalid audio-source URL"
        case .missingBitrate: return "Audio-source response has no bitrate"
        case .missingStreamURL: return "Audio-source response has no stream URL"
        }
    }
}

extension URL {
    /// Upgrades only the scheme prefix. Replacing every
    /// "http://" in the string also rewrites occurrences
    /// inside a signed query, breaking the signature.
    static func httpsUpgraded(from raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.lowercased().hasPrefix("http://") {
            return URL(string: "https://" + trimmed.dropFirst("http://".count))
        }
        return URL(string: trimmed)
    }

    var httpsUpgraded: URL {
        guard scheme?.lowercased() == "http" else { return self }
        return URL.httpsUpgraded(from: absoluteString) ?? self
    }
}

enum AudioSourceTrackMatcher {
    static func keyword(for track: Track) -> String {
        "\(track.name) \(track.artists.first?.name ?? "")"
            .trimmingCharacters(in: .whitespaces)
    }

    static func matches(
        track: Track,
        title: String,
        artist: String,
        durationMS: Int
    ) -> Bool {
        // One strict matcher everywhere (see
        // PlaybackSourceMatcher): exact title (version
        // markers must agree), non-empty artist on both
        // sides, known durations within tolerance.
        PlaybackSourceMatcher.score(
            wanted: .init(title: track.name,
                          artist: track.artistNames,
                          durationMS: track.durationMS),
            candidate: .init(title: title, artist: artist,
                             durationMS: durationMS),
            durationToleranceMS: 5_000) != nil
    }
}
