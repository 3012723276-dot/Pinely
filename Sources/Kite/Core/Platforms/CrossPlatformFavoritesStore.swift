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

    /// Returns the new favorite state.
    @discardableResult
    func toggle(_ ref: PlatformTrackRef) -> Bool {
        if contains(ref) {
            favorites.removeAll { $0.id == ref.id }
            persist()
            return false
        }
        favorites.insert(ref, at: 0)
        persist()
        return true
    }

    func remove(_ ref: PlatformTrackRef) {
        favorites.removeAll { $0.id == ref.id }
        persist()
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
