import Combine
import Foundation

/// Stage 5: cross-platform favorites — one local list holding tracks
/// from QQ Music and plugin platforms (NetEase tracks keep using 我喜欢
/// 的音乐). Stored as platform refs under Application Support, deduped
/// by `platformID:trackID`, newest first. Directory injectable for tests,
/// mirroring `LocalMusicStore` / `PluginManager`.
@MainActor
final class CrossPlatformFavoritesStore: ObservableObject {
    static let shared = CrossPlatformFavoritesStore()

    @Published private(set) var favorites: [PlatformTrackRef] = []

    private let directory: URL
    private var indexURL: URL { directory.appendingPathComponent("favorites.json") }
    /// False when a corrupt index could not be quarantined: never
    /// overwrite the only copy with the recovered/empty list.
    private var safeToPersist = true

    init(directory: URL? = nil) {
        self.directory = directory
            ?? KitePaths.applicationSupport
                .appendingPathComponent("Platforms", isDirectory: true)
        let loaded = ResilientJSON.loadArray(
            PlatformTrackRef.self,
            from: self.directory.appendingPathComponent("favorites.json"))
        favorites = Self.deduplicated(loaded.elements)
        safeToPersist = loaded.safeToPersist
    }

    /// Account that owns a favorite record: stamped at
    /// toggle time. Legacy records (no stamp) belong to
    /// whoever is active now — first toggle re-stamps.
    static func ownerAccountID(of ref: PlatformTrackRef) -> String? {
        ref.extra?["pinelyAccountID"]
    }

    private func currentAccountID(for platformID: String) -> String? {
        switch platformID {
        case QQMusicClient.platformID:
            return PlatformAccountStore.activeQQAccountID
        case SodaMusicClient.platformID:
            return PlatformAccountStore.activeQishuiAccountID
        default:
            return nil
        }
    }

    private func stamped(_ ref: PlatformTrackRef) -> PlatformTrackRef {
        var ref = ref
        if let account = currentAccountID(for: ref.platformID) {
            var extra = ref.extra ?? [:]
            extra["pinelyAccountID"] = account
            ref.extra = extra
        }
        return ref
    }

    private func isOwnedByCurrent(_ stored: PlatformTrackRef) -> Bool {
        guard let owner = Self.ownerAccountID(of: stored)
        else { return true } // legacy, unscoped
        return owner == currentAccountID(for: stored.platformID)
    }

    func contains(_ ref: PlatformTrackRef) -> Bool {
        favorites.contains {
            $0.id == ref.id && isOwnedByCurrent($0)
        }
    }

    /// Favorites visible to the current accounts only.
    var visibleFavorites: [PlatformTrackRef] {
        favorites.filter(isOwnedByCurrent)
    }

    /// Returns the new favorite state. The local heart flips
    /// immediately and the same change syncs to the track's own
    /// platform「我喜欢」(QQ音乐/汽水音乐; NetEase hearts go
    /// through AccountStore.toggleLike, plugin platforms have
    /// no account to sync to). A failed sync keeps the local
    /// state and says so — never fake success.
    @discardableResult
    func toggle(_ ref: PlatformTrackRef) -> Bool {
        let ref = stamped(ref)
        let favorite: Bool
        if contains(ref) {
            favorites.removeAll {
                $0.id == ref.id && isOwnedByCurrent($0)
            }
            favorite = false
        } else {
            favorites.insert(ref, at: 0)
            favorite = true
        }
        persist()
        syncToPlatform(ref, favorite: favorite)
        return favorite
    }

    /// Explicit target state (platform 我喜欢 page: row
    /// is liked on the platform even when not in the
    /// local list — tapping must UNLIKE, not add).
    func setFavorite(_ ref: PlatformTrackRef, _ favorite: Bool) {
        let ref = stamped(ref)
        if favorite {
            if !contains(ref) { favorites.insert(ref, at: 0) }
        } else {
            favorites.removeAll {
                $0.id == ref.id && isOwnedByCurrent($0)
            }
        }
        persist()
        syncToPlatform(ref, favorite: favorite)
    }

    func remove(_ ref: PlatformTrackRef) {
        let ref = stamped(ref)
        favorites.removeAll {
            $0.id == ref.id && isOwnedByCurrent($0)
        }
        persist()
        syncToPlatform(ref, favorite: false)
    }

    // Per-track serial sync: rapid taps coalesce to the
    // LAST desired state; a running sync finishes its
    // write+readback before the next target executes, so
    // out-of-order completions cannot flip the platform
    // state back.
    private var syncDesired: [String: (ref: PlatformTrackRef,
                                       favorite: Bool)] = [:]
    private var syncRunning: Set<String> = []

    /// Write + read-back verify, mirroring Android Beta13:
    /// QQ can answer code 0 while dropping a write and a bare
    /// Soda 200 proves nothing, so the platform liked list is
    /// re-read (one delayed retry for eventual consistency)
    /// before the sync counts. Signed-out is reported, not
    /// silently skipped, for the two account platforms.
    private func syncToPlatform(_ ref: PlatformTrackRef,
                                favorite: Bool) {
        let key = ref.id + "|" + (Self.ownerAccountID(of: ref) ?? "")
        syncDesired[key] = (ref, favorite)
        guard !syncRunning.contains(key) else { return }
        syncRunning.insert(key)
        Task { @MainActor [weak self] in
            while let self, let job = self.syncDesired[key] {
                self.syncDesired[key] = nil
                await self.performSync(job.ref,
                                       favorite: job.favorite)
            }
            self?.syncRunning.remove(key)
        }
    }

    private func performSync(_ ref: PlatformTrackRef,
                             favorite: Bool) async {
        // Only the shared store speaks for the signed-in
        // account; injected-directory stores (tests) stay local.
        guard self === Self.shared else { return }
        let platformName: String
        switch ref.platformID {
        case QQMusicClient.platformID:
            platformName = QQMusicClient.displayName
        case SodaMusicClient.platformID:
            platformName = SodaMusicClient.displayName
        default:
            return
        }
        let accountID = Self.ownerAccountID(of: ref)
        do {
                if ref.platformID == QQMusicClient.platformID {
                    guard let accountID,
                          PlatformAccountStore.qqCookie(
                              accountID: accountID) != nil
                    else {
                        throw SyncError.signedOut(platformName)
                    }
                    try await QQMusicClient.setLiked(
                        ref: ref, favorite: favorite,
                        expectedAccountID: accountID)
                    try await Self.verify(platformName) {
                        try await QQMusicClient.likedContains(
                            trackID: ref.trackID,
                            expectedAccountID: accountID) == favorite
                    }
                } else {
                    guard let accountID,
                          PlatformAccountStore.qishuiCookie(
                              accountID: accountID) != nil
                    else {
                        throw SyncError.signedOut(platformName)
                    }
                    try await SodaMusicClient.setLiked(
                        ref: ref, favorite: favorite,
                        expectedAccountID: accountID)
                    try await Self.verify(platformName) {
                        try await SodaMusicClient.likedContains(
                            ref: ref,
                            expectedAccountID: accountID) == favorite
                    }
                }
                RunLogStore.shared.log(
                    "\(platformName)收藏已同步到我喜欢："
                    + "《\(ref.title)》favorite=\(favorite)",
                    level: .info, category: "platforms")
            } catch {
                RunLogStore.shared.log(
                    "\(platformName)收藏同步失败："
                    + "\(error.localizedDescription)",
                    level: .warning, category: "platforms")
                ToastCenter.shared.show(
                    error.localizedDescription)
            }
    }

    private enum SyncError: LocalizedError {
        case signedOut(String)
        case notEffective(String)

        var errorDescription: String? {
            switch self {
            case .signedOut(let name):
                return String(format: String(localized:
                    "未登录%@，本机状态已改但未同步到%@我喜欢"),
                    name, name)
            case .notEffective(let name):
                return String(format: String(localized:
                    "%@收藏同步未生效，本机状态已改但平台我喜欢未确认"),
                    name)
            }
        }
    }

    private static func verify(
        _ platformName: String,
        _ readBack: () async throws -> Bool
    ) async throws {
        var lastError: Error?
        for attempt in 1...2 {
            if attempt > 1 {
                try await Task.sleep(nanoseconds: 1_200_000_000)
            }
            do {
                if try await readBack() { return }
                lastError = SyncError.notEffective(platformName)
            } catch {
                lastError = error
            }
        }
        throw lastError ?? SyncError.notEffective(platformName)
    }

    /// Pure dedupe used on load and covered by tests: first occurrence
    /// (newest) wins, order preserved.
    static func deduplicated(_ refs: [PlatformTrackRef]) -> [PlatformTrackRef] {
        var seen = Set<String>()
        return refs.filter {
            seen.insert($0.id + "|"
                + (ownerAccountID(of: $0) ?? "")).inserted
        }
    }

    private func persist() {
        guard safeToPersist else { return }
        do {
            try FileManager.default.createDirectory(
                at: directory, withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(favorites)
            try data.write(to: indexURL, options: .atomic)
        } catch {
            RunLogStore.shared.log(
                "跨平台收藏保存失败：\(error.localizedDescription)",
                level: .warning, category: "platforms")
        }
    }
}
