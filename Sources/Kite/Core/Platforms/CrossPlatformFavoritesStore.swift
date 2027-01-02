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

    func contains(_ ref: PlatformTrackRef) -> Bool {
        favorites.contains { $0.id == ref.id }
    }

    /// Returns the new favorite state. The local heart flips
    /// immediately and the same change syncs to the track's own
    /// platform「我喜欢」(QQ音乐/汽水音乐; NetEase hearts go
    /// through AccountStore.toggleLike, plugin platforms have
    /// no account to sync to). A failed sync keeps the local
    /// state and says so — never fake success.
    @discardableResult
    func toggle(_ ref: PlatformTrackRef) -> Bool {
        let favorite: Bool
        if contains(ref) {
            favorites.removeAll { $0.id == ref.id }
            favorite = false
        } else {
            favorites.insert(ref, at: 0)
            favorite = true
        }
        persist()
        syncToPlatform(ref, favorite: favorite)
        return favorite
    }

    func remove(_ ref: PlatformTrackRef) {
        favorites.removeAll { $0.id == ref.id }
        persist()
        syncToPlatform(ref, favorite: false)
    }

    /// Write + read-back verify, mirroring Android Beta13:
    /// QQ can answer code 0 while dropping a write and a bare
    /// Soda 200 proves nothing, so the platform liked list is
    /// re-read (one delayed retry for eventual consistency)
    /// before the sync counts. Signed-out is reported, not
    /// silently skipped, for the two account platforms.
    private func syncToPlatform(_ ref: PlatformTrackRef,
                                favorite: Bool) {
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
        Task { @MainActor in
            do {
                if ref.platformID == QQMusicClient.platformID {
                    guard PlatformAccountStore.storedQQUin != nil
                    else {
                        throw SyncError.signedOut(platformName)
                    }
                    try await QQMusicClient.setLiked(
                        ref: ref, favorite: favorite)
                    try await Self.verify(platformName) {
                        try await QQMusicClient.likedContains(
                            trackID: ref.trackID) == favorite
                    }
                } else {
                    guard PlatformAccountStore
                            .activeQishuiAccountID != nil
                    else {
                        throw SyncError.signedOut(platformName)
                    }
                    try await SodaMusicClient.setLiked(
                        ref: ref, favorite: favorite)
                    try await Self.verify(platformName) {
                        try await SodaMusicClient.likedContains(
                            ref: ref) == favorite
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
        return refs.filter { seen.insert($0.id).inserted }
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
