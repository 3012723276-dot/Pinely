import Foundation

/// Looks up the latest GitHub release. iOS has no Sparkle, so Settings
/// offers a manual check that links to the release page for re-sideloading.
enum ReleaseChecker {
    struct Release {
        let version: String
        /// The release page (fallback download link).
        let url: URL
        /// Direct download URL of the iOS IPA asset, when present.
        let ipaURL: URL?
        /// GitHub asset digest (`sha256:<hex>`) when the API provides
        /// one; the downloaded IPA is verified against it.
        var ipaSHA256: String? = nil
    }

    static let releasesPage = URL(string: "https://github.com/3012723276-dot/Pinely/releases/latest")!

    static var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    }

    static func latest() async throws -> Release {
        var request = URLRequest(url: URL(string: "https://api.github.com/repos/3012723276-dot/Pinely/releases/latest")!)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 15
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw NeteaseAPIError.decoding("release")
        }
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = obj["tag_name"] as? String,
              let html = obj["html_url"] as? String, let url = URL(string: html)
        else { throw NeteaseAPIError.decoding("release") }
        let version = tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
        let assets = obj["assets"] as? [[String: Any]] ?? []
        // Pick the iOS IPA by exact asset name for this version —
        // never "the first .ipa" (a combined-platform release could
        // carry other IPAs, and .tipa must not be picked either).
        let preferredNames = ["Pinely-iOS-\(version).ipa",
                              "Kite-iOS-\(version).ipa"]
        let ipa = preferredNames.lazy.compactMap { name in
            assets.first { ($0["name"] as? String) == name }
        }.first ?? assets.first {
            let name = ($0["name"] as? String)?.lowercased() ?? ""
            return name.hasSuffix(".ipa") && name.contains("ios")
        }
        let ipaURL = (ipa?["browser_download_url"] as? String).flatMap(URL.init)
        let digest = (ipa?["digest"] as? String)?
            .lowercased().replacingOccurrences(of: "sha256:", with: "")
        return Release(version: version, url: url, ipaURL: ipaURL,
                       ipaSHA256: (digest?.count == 64) ? digest : nil)
    }

    /// True when `remote` is newer than `local` (numeric dotted compare).
    static func isNewer(_ remote: String, than local: String) -> Bool {
        let a = remote.split(separator: ".").map { Int($0) ?? 0 }
        let b = local.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        return false
    }
}
