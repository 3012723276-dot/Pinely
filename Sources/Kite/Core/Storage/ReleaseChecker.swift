import Foundation

/// Looks up the newest iOS release on GitHub. iOS has no Sparkle, so
/// Settings offers a manual check that links to the release page for
/// re-sideloading.
///
/// Formal releases are shared pages: the iOS IPA/TIPA and the Android
/// APK live on the same page, and the page tag is NOT reliably the iOS
/// version — an Android-only update ships on a page tagged with the
/// Android version (e.g. v0.1.3 carrying Kite-iOS-0.2.1.ipa). Reading
/// only `/releases/latest` and comparing its tag therefore reports
/// "已是最新版本" whenever the newest page is an Android page whose
/// tag sorts below the installed iOS version. Instead, scan the
/// releases list and take the iOS version from the IPA asset name
/// (`Kite-iOS-<version>.ipa` / `Pinely-iOS-<version>.ipa`), keeping
/// the semantically highest one — the same approach the Android
/// updater uses with its APK asset name.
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

    private static let repo = "3012723276-dot/Pinely"
    private static let releasesPerPage = 100

    static var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    }

    static func latest() async throws -> Release {
        var best: Release?
        // Paginate: a single per_page=100 page would eventually push
        // the newest iOS-bearing release off the first page as
        // Android-only pages accumulate. Ten pages is a hard stop,
        // not an expectation.
        for page in 1...10 {
            let releases = try await fetchReleasesPage(page)
            for obj in releases {
                guard let candidate = parseRelease(obj) else { continue }
                if let current = best {
                    // Highest iOS version wins; on a tie keep the
                    // first seen (the list is newest-first, so that
                    // is the most recently published page carrying
                    // that version).
                    if isNewer(candidate.version, than: current.version) {
                        best = candidate
                    }
                } else {
                    best = candidate
                }
            }
            if releases.count < releasesPerPage { break }
        }
        // No trustworthy iOS IPA anywhere: report failure rather
        // than falsely claiming the installed build is current.
        guard let best else { throw NeteaseAPIError.decoding("release") }
        return best
    }

    private static func fetchReleasesPage(_ page: Int) async throws -> [[String: Any]] {
        var request = URLRequest(url: URL(
            string: "https://api.github.com/repos/\(repo)/releases"
                + "?per_page=\(releasesPerPage)&page=\(page)")!)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 15
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let list = try JSONSerialization.jsonObject(with: data) as? [[String: Any]]
        else { throw NeteaseAPIError.decoding("release") }
        return list
    }

    /// Extracts the iOS candidate from one release object, or nil
    /// when the release carries no trustworthy iOS IPA (Android-only
    /// page, draft/prerelease, ambiguous or malformed assets).
    private static func parseRelease(_ obj: [String: Any]) -> Release? {
        if (obj["draft"] as? Bool) == true { return nil }
        if (obj["prerelease"] as? Bool) == true { return nil }
        guard let tag = obj["tag_name"] as? String,
              !tag.isEmpty,
              tag.allSatisfy({ $0.isLetter || $0.isNumber || "._-".contains($0) })
        else { return nil }
        let assets = obj["assets"] as? [[String: Any]] ?? []

        var chosen: (asset: [String: Any], name: String, version: String)?
        for asset in assets {
            guard let name = asset["name"] as? String,
                  let version = ipaVersion(fromAssetName: name),
                  isValidIPAAsset(asset, tag: tag, name: name)
            else { continue }
            if let existing = chosen {
                // Two different iOS versions on one page is
                // ambiguous — never guess which to install. The
                // same version under both prefixes is fine; prefer
                // the current Pinely- name over the legacy Kite-.
                guard existing.version == version else { return nil }
                if existing.name.hasPrefix("Kite-"), name.hasPrefix("Pinely-") {
                    chosen = (asset, name, version)
                }
            } else {
                chosen = (asset, name, version)
            }
        }
        guard let chosen else { return nil }

        let ipaURL = (chosen.asset["browser_download_url"] as? String).flatMap(URL.init)
        let digest = (chosen.asset["digest"] as? String)?
            .lowercased().replacingOccurrences(of: "sha256:", with: "")
        // Canonical page URL built from the validated tag, never
        // trusted from the payload.
        guard let pageURL = URL(string: "https://github.com/\(repo)/releases/tag/\(tag)")
        else { return nil }
        return Release(version: chosen.version, url: pageURL, ipaURL: ipaURL,
                       ipaSHA256: (digest?.count == 64) ? digest : nil)
    }

    /// `Kite-iOS-0.2.1.ipa` / `Pinely-iOS-0.2.1.ipa` → `0.2.1`.
    /// Anything else (`.tipa`, APKs, other IPAs) returns nil.
    private static func ipaVersion(fromAssetName name: String) -> String? {
        guard name.hasSuffix(".ipa") else { return nil }
        let parts = name.dropLast(4).split(separator: "-")
        guard parts.count == 3,
              parts[0] == "Kite" || parts[0] == "Pinely",
              parts[1] == "iOS"
        else { return nil }
        let version = String(parts[2])
        let segments = version.split(separator: ".")
        guard segments.count == 3,
              segments.allSatisfy({ !$0.isEmpty && $0.allSatisfy(\.isNumber) })
        else { return nil }
        return version
    }

    private static func isValidIPAAsset(_ asset: [String: Any], tag: String, name: String) -> Bool {
        guard (asset["state"] as? String) == "uploaded",
              ((asset["size"] as? NSNumber)?.int64Value ?? 0) > 0,
              let raw = asset["browser_download_url"] as? String,
              let url = URL(string: raw)
        else { return false }
        // The URL is handed to TrollStore / downloaded as-is, so pin
        // it to this repo's release-download path for this tag+asset.
        return url.scheme == "https"
            && url.host == "github.com"
            && url.path == "/\(repo)/releases/download/\(tag)/\(name)"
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
