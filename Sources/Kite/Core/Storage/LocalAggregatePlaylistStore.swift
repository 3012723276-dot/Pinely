import Combine
import Foundation

/// Beta7: local aggregate playlists — user-built playlists that live
/// only on this device (never uploaded) and can mix NetEase, QQ Music,
/// 汽水音乐 and plugin-platform tracks in one queue. Each entry stores
/// the unified `Track` value, which already round-trips through Codable
/// for both NetEase tracks (positive id) and platform tracks
/// (`platformRef`), so playback reuses the existing queue paths.
///
/// A playlist can be exported to a `.kiteplaylist` backup file (JSON:
/// name, intro, cover as base64, entries in order) and imported back
/// after reinstalling the app. Local-file tracks are not accepted:
/// their files would not survive a reinstall.
struct LocalPlaylistEntry: Codable, Hashable, Identifiable {
    var id: UUID
    var track: Track
    var addedAt: Date

    init(id: UUID = UUID(), track: Track, addedAt: Date = Date()) {
        self.id = id
        self.track = track
        self.addedAt = addedAt
    }

    private enum CodingKeys: String, CodingKey { case id, track, addedAt }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? c.decode(UUID.self, forKey: .id)) ?? UUID()
        track = try c.decode(Track.self, forKey: .track)
        addedAt = (try? c.decode(Date.self, forKey: .addedAt)) ?? Date()
    }

    /// Stable identity of the underlying song across platforms, used to
    /// refuse duplicates inside one playlist.
    var identityKey: String { Self.identityKey(for: track) }

    static func identityKey(for track: Track) -> String {
        if let ref = track.platformRef { return "platform:\(ref.id)" }
        return "netease:\(track.id)"
    }

    /// Whether this entry can be rebuilt and played after a restore:
    /// a NetEase track with a positive id, or a platform track with a
    /// non-empty platform/track id. Local files never qualify.
    var isRestorable: Bool {
        if track.isLocal { return false }
        if let ref = track.platformRef {
            return !ref.platformID.isEmpty && !ref.trackID.isEmpty
        }
        return track.id > 0
    }
}

private struct LossySkip: Decodable {
    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if (try? container.decodeNil()) == true { return }
        if (try? container.decode(Bool.self)) != nil { return }
        if (try? container.decode(Double.self)) != nil { return }
        if (try? container.decode(String.self)) != nil { return }
        if var array = try? decoder.unkeyedContainer() {
            while !array.isAtEnd {
                _ = try? array.decode(LossySkip.self)
            }
            return
        }
        if let object = try? decoder.container(
            keyedBy: DynamicKey.self) {
            for key in object.allKeys {
                _ = try? object.decode(
                    LossySkip.self, forKey: key)
            }
        }
    }
    private struct DynamicKey: CodingKey {
        var stringValue: String
        var intValue: Int? { nil }
        init?(stringValue: String) {
            self.stringValue = stringValue
        }
        init?(intValue: Int) { return nil }
    }
}

struct LocalAggregatePlaylist: Codable, Hashable, Identifiable {
    var id: UUID
    var name: String
    var intro: String
    /// JPEG cover picked from the photo library, stored inline so the
    /// backup file is self-contained.
    var coverData: Data?
    var entries: [LocalPlaylistEntry]
    var createdAt: Date
    var updatedAt: Date

    init(id: UUID = UUID(), name: String, intro: String = "",
         coverData: Data? = nil, entries: [LocalPlaylistEntry] = [],
         createdAt: Date = Date(), updatedAt: Date = Date()) {
        self.id = id
        self.name = name
        self.intro = intro
        self.coverData = coverData
        self.entries = entries
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }

    private enum CodingKeys: String, CodingKey {
        case id, name, intro, coverData, entries, createdAt, updatedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? c.decode(UUID.self, forKey: .id)) ?? UUID()
        name = (try? c.decode(String.self, forKey: .name)) ?? ""
        intro = (try? c.decode(String.self, forKey: .intro)) ?? ""
        coverData = try? c.decode(Data.self, forKey: .coverData)
        // Per-entry recovery: one corrupt entry must not
        // silently empty the whole playlist.
        if var container = try? c.nestedUnkeyedContainer(
            forKey: .entries) {
            var recovered: [LocalPlaylistEntry] = []
            while !container.isAtEnd {
                if let entry = try? container.decode(
                    LocalPlaylistEntry.self) {
                    recovered.append(entry)
                } else {
                    // Skip the corrupt element.
                    _ = try? container.decode(
                        LossySkip.self)
                }
            }
            entries = recovered
        } else {
            entries = []
        }
        createdAt = (try? c.decode(Date.self, forKey: .createdAt)) ?? Date()
        updatedAt = (try? c.decode(Date.self, forKey: .updatedAt)) ?? createdAt
    }

    var tracks: [Track] { entries.map(\.track) }
}

/// On-disk backup envelope (`.kiteplaylist`, JSON).
struct LocalPlaylistBackup: Codable {
    static let formatIdentifier = "kite.local-playlist"
    static let currentVersion = 1
    static let fileExtension = "kiteplaylist"
    /// Sanity caps so a hostile/corrupt file cannot bloat the library.
    static let maxEntries = 5000
    static let maxCoverBytes = 8 * 1024 * 1024
    static let maxBackupBytes = 32 * 1024 * 1024

    var format: String
    var version: Int
    var exportedAt: Date
    var playlist: LocalAggregatePlaylist

    enum BackupError: LocalizedError {
        case notABackup
        case unsupportedVersion(Int)
        case emptyName
        case noRestorableTracks
        /// Import decoded fine but could not be saved to
        /// disk — not a backup-format problem.
        case persistenceFailed

        var errorDescription: String? {
            switch self {
            case .notABackup:
                return String(localized: "这不是 Pinely 本地歌单备份文件")
            case .unsupportedVersion(let version):
                return String(localized: "备份文件版本 \(version) 不受支持，请更新 Pinely 后再导入")
            case .emptyName:
                return String(localized: "备份文件里的歌单没有名称")
            case .noRestorableTracks:
                return String(localized: "备份文件里没有可恢复的歌曲")
            case .persistenceFailed:
                return String(localized: "导入的歌单保存失败，请检查存储空间后重试")
            }
        }
    }

    static func encode(_ playlist: LocalAggregatePlaylist) throws -> Data {
        let backup = LocalPlaylistBackup(
            format: formatIdentifier, version: currentVersion,
            exportedAt: Date(), playlist: playlist)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return try encoder.encode(backup)
    }

    /// Parses and validates a backup file, returning a cleaned playlist:
    /// trimmed name, unrestorable/duplicate entries dropped (order kept),
    /// oversized cover dropped. The returned playlist gets a fresh id so
    /// importing never overwrites an existing playlist.
    static func decode(_ data: Data) throws -> LocalAggregatePlaylist {
        guard data.count <= maxBackupBytes else {
            throw BackupError.notABackup
        }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let backup: LocalPlaylistBackup
        do {
            backup = try decoder.decode(LocalPlaylistBackup.self, from: data)
        } catch {
            throw BackupError.notABackup
        }
        guard backup.format == formatIdentifier else {
            throw BackupError.notABackup
        }
        guard backup.version <= currentVersion else {
            throw BackupError.unsupportedVersion(backup.version)
        }
        var playlist = backup.playlist
        playlist.name = playlist.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !playlist.name.isEmpty else { throw BackupError.emptyName }
        if let cover = playlist.coverData, cover.count > maxCoverBytes {
            playlist.coverData = nil
        }
        var seen = Set<String>()
        var seenIDs = Set<UUID>()
        playlist.entries = Array(playlist.entries
            .filter { $0.isRestorable && seen.insert($0.identityKey).inserted }
            .prefix(maxEntries))
            .map { entry in
                var entry = entry
                if !seenIDs.insert(entry.id).inserted {
                    entry.id = UUID()
                    seenIDs.insert(entry.id)
                }
                return entry
            }
        guard !playlist.entries.isEmpty else {
            throw BackupError.noRestorableTracks
        }
        playlist.id = UUID()
        playlist.updatedAt = Date()
        return playlist
    }
}

/// Device-global store (deliberately not account-scoped: these playlists
/// belong to the phone, not to any music account) under Application
/// Support. Directory injectable for tests, mirroring
/// `CrossPlatformFavoritesStore`.
@MainActor
final class LocalAggregatePlaylistStore: ObservableObject {
    static let shared = LocalAggregatePlaylistStore()

    @Published private(set) var playlists: [LocalAggregatePlaylist] = []

    private let directory: URL
    private var indexURL: URL { directory.appendingPathComponent("playlists.json") }
    private var safeToPersist = true

    init(directory: URL? = nil) {
        self.directory = directory
            ?? KitePaths.applicationSupport
                .appendingPathComponent("LocalPlaylists", isDirectory: true)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let loaded = ResilientJSON.loadArray(
            LocalAggregatePlaylist.self,
            from: self.directory.appendingPathComponent("playlists.json"),
            decoder: decoder)
        playlists = loaded.elements
        safeToPersist = loaded.safeToPersist
        // Entries dropped by lossy decode: keep a corrupt
        // backup copy before any save overwrites them.
        if let data = try? Data(contentsOf: indexURL),
           let raw = try? JSONSerialization.jsonObject(with: data)
               as? [[String: Any]] {
            let rawCount = raw.reduce(0) {
                $0 + (($1["entries"] as? [Any])?.count ?? 0)
            }
            let kept = playlists.reduce(0) { $0 + $1.entries.count }
            if rawCount > kept {
                let stamp = Int(Date().timeIntervalSince1970)
                let backup = indexURL.appendingPathExtension(
                    "corrupt-entries-\(stamp)")
                try? data.write(to: backup, options: .atomic)
                RunLogStore.shared.log(
                    "本地歌单有\(rawCount - kept)条损坏记录已隔离备份，其余已恢复",
                    level: .warning, category: "local-playlists")
            }
        }
    }

    func playlist(id: UUID) -> LocalAggregatePlaylist? {
        playlists.first { $0.id == id }
    }

    @discardableResult
    func create(name: String, intro: String = "", coverData: Data? = nil)
        -> LocalAggregatePlaylist {
        let playlist = LocalAggregatePlaylist(
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            intro: intro, coverData: coverData)
        playlists.insert(playlist, at: 0)
        persist()
        return playlist
    }

    func update(id: UUID, name: String, intro: String, coverData: Data?) {
        mutate(id) {
            $0.name = name.trimmingCharacters(in: .whitespacesAndNewlines)
            $0.intro = intro
            $0.coverData = coverData
        }
    }

    func delete(id: UUID) {
        playlists.removeAll { $0.id == id }
        persist()
    }

    /// Batch delete from the multi-select mode; persists once.
    func delete(ids: Set<UUID>) {
        guard !ids.isEmpty else { return }
        playlists.removeAll { ids.contains($0.id) }
        persist()
    }

    /// Appends a track unless the same song is already in the playlist.
    /// Returns whether it was added.
    @discardableResult
    func add(_ track: Track, to playlistID: UUID) -> Bool {
        guard !track.isLocal,
              let index = playlists.firstIndex(where: { $0.id == playlistID })
        else { return false }
        let key = LocalPlaylistEntry.identityKey(for: track)
        guard !playlists[index].entries.contains(where: { $0.identityKey == key })
        else { return false }
        playlists[index].entries.append(LocalPlaylistEntry(track: track))
        playlists[index].updatedAt = Date()
        persist()
        return true
    }

    /// Batch append （批量添加到歌单）: one mutate + one persist for
    /// the whole selection. In-batch duplicates, tracks already in
    /// the playlist and non-restorable tracks are skipped; order is
    /// preserved. Returns the real added/skipped counts.
    @discardableResult
    func addAll(_ tracks: [Track], to playlistID: UUID)
        -> (added: Int, skipped: Int) {
        guard let index = playlists.firstIndex(where: { $0.id == playlistID })
        else { return (0, tracks.count) }
        var seen = Set(playlists[index].entries.map(\.identityKey))
        var added = 0
        for track in tracks {
            let entry = LocalPlaylistEntry(track: track)
            guard entry.isRestorable,
                  seen.insert(entry.identityKey).inserted else { continue }
            playlists[index].entries.append(entry)
            added += 1
        }
        if added > 0 {
            playlists[index].updatedAt = Date()
            persist()
        }
        return (added, tracks.count - added)
    }

    /// Copies a synced platform playlist into a new local aggregate
    /// playlist (for backup/export). Duplicates and non-restorable
    /// tracks are dropped, order is preserved, and a name clash is
    /// renamed with the「导入」suffix instead of overwriting. The
    /// platform playlist itself is never touched.
    @discardableResult
    func importAsLocalPlaylist(name: String, intro: String = "",
                               tracks: [Track])
        -> (playlist: LocalAggregatePlaylist, addedCount: Int) {
        var seen = Set<String>()
        let entries = tracks.compactMap { track -> LocalPlaylistEntry? in
            let entry = LocalPlaylistEntry(track: track)
            guard entry.isRestorable,
                  seen.insert(entry.identityKey).inserted else { return nil }
            return entry
        }
        let playlist = LocalAggregatePlaylist(
            name: Self.uniqueName(
                name.trimmingCharacters(in: .whitespacesAndNewlines),
                existing: playlists.map(\.name)),
            intro: intro, entries: entries)
        playlists.insert(playlist, at: 0)
        guard persistAndWait() else {
            playlists.removeAll { $0.id == playlist.id }
            return (playlist, 0)
        }
        return (playlist, entries.count)
    }

    func removeEntry(_ entryID: UUID, from playlistID: UUID) {
        mutate(playlistID) { $0.entries.removeAll { $0.id == entryID } }
    }

    /// Drag-to-reorder (List `onMove` offsets). The new order is what
    /// gets persisted and exported.
    func moveEntries(in playlistID: UUID, fromOffsets: IndexSet, toOffset: Int) {
        mutate(playlistID) {
            $0.entries = Self.moved($0.entries, fromOffsets: fromOffsets,
                                    toOffset: toOffset)
        }
    }

    /// Pure reorder matching SwiftUI's `move(fromOffsets:toOffset:)`
    /// semantics, kept here so it is unit-testable without SwiftUI.
    static func moved<T>(_ array: [T], fromOffsets: IndexSet, toOffset: Int) -> [T] {
        let moving = fromOffsets.sorted().compactMap {
            array.indices.contains($0) ? array[$0] : nil
        }
        var rest = array.enumerated()
            .filter { !fromOffsets.contains($0.offset) }
            .map(\.element)
        let removedBefore = fromOffsets.filter { $0 < toOffset }.count
        let destination = min(max(toOffset - removedBefore, 0), rest.count)
        rest.insert(contentsOf: moving, at: destination)
        return rest
    }

    func exportData(for playlistID: UUID) throws -> Data? {
        guard let playlist = playlist(id: playlistID) else { return nil }
        return try LocalPlaylistBackup.encode(playlist)
    }

    /// Imports a backup file. A name clash never overwrites: the copy is
    /// renamed with an「导入」suffix (numbered if needed).
    @discardableResult
    func importBackup(_ data: Data) throws -> LocalAggregatePlaylist {
        var playlist = try LocalPlaylistBackup.decode(data)
        playlist.name = Self.uniqueName(
            playlist.name, existing: playlists.map(\.name))
        playlists.insert(playlist, at: 0)
        guard persistAndWait() else {
            playlists.removeAll { $0.id == playlist.id }
            throw LocalPlaylistBackup.BackupError.persistenceFailed
        }
        return playlist
    }

    static func uniqueName(_ name: String, existing: [String]) -> String {
        guard existing.contains(name) else { return name }
        let imported = String(localized: "\(name)（导入）")
        guard existing.contains(imported) else { return imported }
        var number = 2
        while existing.contains(String(localized: "\(name)（导入 \(number)）")) {
            number += 1
        }
        return String(localized: "\(name)（导入 \(number)）")
    }

    private func mutate(_ id: UUID, _ change: (inout LocalAggregatePlaylist) -> Void) {
        guard let index = playlists.firstIndex(where: { $0.id == id }) else { return }
        change(&playlists[index])
        playlists[index].updatedAt = Date()
        persist()
    }

    /// Background encode/write: persist() used to encode
    /// every playlist on the MainActor on each mutation.
    /// Normal mutations coalesce to the newest snapshot;
    /// imports use persistAndWait so a save failure is
    /// reported (and rolled back) instead of claimed.
    private let persistQueue = DispatchQueue(
        label: "im.missuo.Kite.local-playlists-persist",
        qos: .utility)
    private var pendingPersist: DispatchWorkItem?

    private nonisolated static func writePlaylists(
        _ playlists: [LocalAggregatePlaylist],
        directory: URL, indexURL: URL
    ) throws {
        try FileManager.default.createDirectory(
            at: directory, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        let data = try encoder.encode(playlists)
        try data.write(to: indexURL, options: .atomic)
    }

    @discardableResult
    private func persist() -> Bool {
        guard safeToPersist else { return false }
        let snapshot = playlists
        let directory = directory
        let indexURL = indexURL
        pendingPersist?.cancel()
        let work = DispatchWorkItem {
            do {
                try Self.writePlaylists(
                    snapshot, directory: directory,
                    indexURL: indexURL)
            } catch {
                Task { @MainActor in
                    RunLogStore.shared.log(
                        "本地聚合歌单保存失败：\(error.localizedDescription)",
                        level: .warning,
                        category: "local-playlists")
                }
            }
        }
        pendingPersist = work
        persistQueue.async(execute: work)
        return true
    }

    /// Encode/write off the MainActor but wait for the
    /// result (import paths must know whether it landed).
    @discardableResult
    private func persistAndWait() -> Bool {
        guard safeToPersist else { return false }
        pendingPersist?.cancel()
        pendingPersist = nil
        let snapshot = playlists
        let directory = directory
        let indexURL = indexURL
        var failure: Error?
        persistQueue.sync {
            do {
                try Self.writePlaylists(
                    snapshot, directory: directory,
                    indexURL: indexURL)
            } catch {
                failure = error
            }
        }
        if let failure {
            RunLogStore.shared.log(
                "本地聚合歌单保存失败：\(failure.localizedDescription)",
                level: .warning, category: "local-playlists")
            return false
        }
        return true
    }

    /// Waits for queued background writes (tests/termination).
    func flushPendingPersistence() {
        persistQueue.sync {}
    }
}
