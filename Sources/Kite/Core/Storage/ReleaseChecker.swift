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
        // Releases are newest-first. Page 1 (100 entries) almost
        // always carries the newest iOS IPA; pages 2-3 are fetched
        // concurrently only as a safety net for long runs of
        // Android-only pages, instead of scanning ten pages
        // sequentially. Three pages is the hard stop.
        func best(in pages: [[[String: Any]]]) -> Release? {
            var result: Release?
            for page in pages {
                for obj in page {
                    guard let candidate = parseRelease(obj) else { continue }
                    if let current = result {
                        if isNewer(candidate.version, than: current.version) {
                            result = candidate
                        }
                    } else {
                        result = candidate
                    }
                }
            }
            return result
        }
        let first = try await fetchReleasesPage(1)
        var pages = [first]
        if first.count >= releasesPerPage {
            let extra = await withTaskGroup(of: [[String: Any]]?.self) { group in
                for page in 2...3 {
                    group.addTask { try? await fetchReleasesPage(page) }
                }
                var collected: [[[String: Any]]] = []
                for await page in group {
                    if let page { collected.append(page) }
                }
                return collected
            }
            // A later page failing (rate limit etc.) must not fail
            // the whole check when page 1 already answered; only
            // propagate when nothing was found at all, which the
            // guard below reports as a decoding failure.
            pages += extra
        }
        guard let found = best(in: pages) else {
            throw NeteaseAPIError.decoding("release")
        }
        return found
    }

    private static func fetchReleasesPage(_ page: Int) async throws -> [[String: Any]] {
        var request = URLRequest(url: URL(
            string: "https://api.github.com/repos/\(repo)/releases"
                + "?per_page=\(releasesPerPage)&page=\(page)")!)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 15
        let (data, response) = try await URLSession.shared.data(for: request)
        guard data.count <= 8 * 1024 * 1024,
              (response as? HTTPURLResponse)?.statusCode == 200,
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
        var digest: String?
        if let rawDigest = chosen.asset["digest"] {
            // A present-but-malformed digest means the payload
            // cannot be trusted; a missing one is left nil and
            // the updater refuses to download unverified.
            guard let text = rawDigest as? String,
                  text.lowercased().hasPrefix("sha256:") else { return nil }
            let hex = String(text.dropFirst("sha256:".count)).lowercased()
            guard hex.count == 64, hex.allSatisfy(\.isHexDigit) else { return nil }
            digest = hex
        }
        // Canonical page URL built from the validated tag, never
        // trusted from the payload.
        guard let pageURL = URL(string: "https://github.com/\(repo)/releases/tag/\(tag)")
        else { return nil }
        return Release(version: chosen.version, url: pageURL, ipaURL: ipaURL,
                       ipaSHA256: digest)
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

    /// True when `remote` is newer than `local`.
    static func isNewer(_ remote: String, than local: String) -> Bool {
        compareVersions(remote, local) > 0
    }

    /// Semver-ish validity: numeric dotted core, optional
    /// `-prerelease` dot identifiers, optional `+build`.
    /// Malformed versions are invalid, not silently zeroed.
    static func isValidVersion(_ value: String) -> Bool {
        parseVersion(value) != nil
    }

    /// -1 / 0 / 1. Prerelease sorts before the same core release
    /// (0.2.0-beta.1 < 0.2.0); numeric prerelease identifiers
    /// compare numerically and sort before alphanumeric ones.
    /// Unparseable input compares as the lowest version.
    static func compareVersions(_ a: String, _ b: String) -> Int {
        let pa = parseVersion(a)
        let pb = parseVersion(b)
        switch (pa, pb) {
        case (nil, nil): return 0
        case (nil, _): return -1
        case (_, nil): return 1
        case let (x?, y?):
            for i in 0..<max(x.core.count, y.core.count) {
                let lhs = i < x.core.count ? x.core[i] : 0
                let rhs = i < y.core.count ? y.core[i] : 0
                if lhs != rhs { return lhs < rhs ? -1 : 1 }
            }
            switch (x.prerelease.isEmpty, y.prerelease.isEmpty) {
            case (true, true): return 0
            case (true, false): return 1
            case (false, true): return -1
            case (false, false):
                for i in 0..<max(x.prerelease.count, y.prerelease.count) {
                    if i >= x.prerelease.count { return -1 }
                    if i >= y.prerelease.count { return 1 }
                    let lhs = x.prerelease[i], rhs = y.prerelease[i]
                    if lhs == rhs { continue }
                    switch (Int(lhs), Int(rhs)) {
                    case let (l?, r?): return l < r ? -1 : 1
                    case (_?, nil): return -1
                    case (nil, _?): return 1
                    case (nil, nil): return lhs < rhs ? -1 : 1
                    }
                }
                return 0
            }
        }
    }

    private static func parseVersion(
        _ value: String
    ) -> (core: [Int], prerelease: [String])? {
        var text = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("v") || text.hasPrefix("V") { text.removeFirst() }
        guard !text.isEmpty, text.count <= 64 else { return nil }
        if let plus = text.firstIndex(of: "+") {
            let build = text[text.index(after: plus)...]
            guard !build.isEmpty,
                  build.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "." || $0 == "-" })
            else { return nil }
            text = String(text[..<plus])
        }
        var prerelease: [String] = []
        if let dash = text.firstIndex(of: "-") {
            let tail = String(text[text.index(after: dash)...])
            text = String(text[..<dash])
            prerelease = tail.split(separator: ".", omittingEmptySubsequences: false)
                .map(String.init)
            guard prerelease.allSatisfy({
                !$0.isEmpty && $0.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" }
            }) else { return nil }
        }
        let coreParts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard !coreParts.isEmpty, coreParts.count <= 6 else { return nil }
        var core: [Int] = []
        for part in coreParts {
            guard !part.isEmpty, part.allSatisfy(\.isNumber),
                  let number = Int(part) else { return nil }
            core.append(number)
        }
        return (core, prerelease)
    }
}
