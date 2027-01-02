import AVFoundation
import Combine
import CryptoKit
import Foundation

/// Imported local audio files (stage 2). Deliberately separate from
/// `OfflineStore`/`DownloadManager`: those manage NetEase downloads keyed
/// by account + track + quality, while local files are the user's own,
/// account-independent device library. Files are copied into
/// `Application Support/Kite/LocalMusic/Files` and indexed in
/// `index.json` beside them; deleting an item removes both.
@MainActor
final class LocalMusicStore: ObservableObject {
    static let shared = LocalMusicStore()

    struct Item: Codable, Identifiable, Equatable {
        let id: UUID
        /// Stored file name inside the Files directory (unique per import).
        let fileName: String
        var title: String
        var artist: String
        var album: String
        var durationMS: Int
        let byteCount: Int64
        let importedAt: Date
        /// SHA-256 of file contents for de-duplication; nil in
        /// indexes written before it existed.
        var contentHash: String? = nil

        var track: Track {
            Track(localFileName: fileName, name: title, artist: artist,
                  album: album, durationMS: durationMS)
        }
    }

    enum ImportError: LocalizedError {
        case unreadable(String)
        case unsupported(String)
        case tooLarge(String)

        var errorDescription: String? {
            switch self {
            case .unreadable(let name):
                return String(localized: "无法读取文件：\(name)")
            case .unsupported(let name):
                return String(localized: "不支持的音频格式：\(name)")
            case .tooLarge(let name):
                return String(localized: "文件过大，无法导入：\(name)")
            }
        }
    }

    private static let supportedExtensions: Set<String> = [
        "mp3", "m4a", "aac", "wav", "flac", "aiff", "aif", "caf", "mp4", "ogg", "opus",
    ]
    private static let maxImportBytes: Int64 = 500 * 1024 * 1024

    /// Index file names must be plain basenames inside Files/.
    /// Anything with a path separator or dot segment is rejected,
    /// so a tampered index can never point deletion (or playback)
    /// at arbitrary sandbox files.
    nonisolated static func isSafeFileName(_ name: String) -> Bool {
        !name.isEmpty && name.count <= 255
            && name == URL(fileURLWithPath: name).lastPathComponent
            && !name.contains("/") && !name.contains("\\")
            && name != "." && name != ".."
    }

    @Published private(set) var items: [Item] = []
    private var safeToPersist = true

    private let directory: URL

    var filesDirectory: URL {
        directory.appendingPathComponent("Files", isDirectory: true)
    }

    private var indexURL: URL {
        directory.appendingPathComponent("index.json")
    }

    /// - Parameter directory: storage directory; defaults to
    ///   `KitePaths.applicationSupport/LocalMusic`. Tests inject a
    ///   temporary directory.
    init(directory: URL? = nil) {
        self.directory = directory
            ?? KitePaths.applicationSupport.appendingPathComponent("LocalMusic", isDirectory: true)
        let loaded = ResilientJSON.loadArray(Item.self, from: indexURL)
        self.items = loaded.elements
            .filter { Self.isSafeFileName($0.fileName) }
            .map { item in
                var item = item
                item.durationMS = min(max(item.durationMS, 0), 86_400_000)
                return item
            }
            .sorted { $0.importedAt < $1.importedAt }
        self.safeToPersist = loaded.safeToPersist
    }

    func fileURL(for item: Item) -> URL {
        // Unsafe names resolve to a non-existent file inside
        // Files/ rather than escaping the directory.
        let name = Self.isSafeFileName(item.fileName) ? item.fileName : ".invalid"
        return filesDirectory.appendingPathComponent(name)
    }

    /// Resolves a local track back to its file, or nil when the file is
    /// gone (deleted outside the app, index restored without files…).
    func fileURL(forTrack track: Track) -> URL? {
        guard let fileName = track.localFileName,
              Self.isSafeFileName(fileName) else { return nil }
        let url = filesDirectory.appendingPathComponent(fileName)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    var tracks: [Track] { items.map(\.track) }

    /// Copies the picked files into the library and indexes them. Returns
    /// the items that were added; unreadable files throw after any earlier
    /// files in the batch have been kept.
    @discardableResult
    func importFiles(_ urls: [URL]) async throws -> [Item] {
        var added: [Item] = []
        for url in urls {
            added.append(try await importFile(url))
        }
        return added
    }

    func delete(_ item: Item) {
        items.removeAll { $0.id == item.id }
        if Self.isSafeFileName(item.fileName) {
            try? FileManager.default.removeItem(at: fileURL(for: item))
        }
        do { try persistIndex() } catch {
            RunLogStore.shared.log(
                "本地音乐索引写入失败：\(error.localizedDescription)",
                level: .warning, category: "local-music")
        }
    }

    func delete(atOffsets offsets: IndexSet) {
        for item in offsets.map({ items[$0] }) {
            delete(item)
        }
    }

    // MARK: - Import

    private func importFile(_ source: URL) async throws -> Item {
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        let ext = source.pathExtension.lowercased()
        guard Self.supportedExtensions.contains(ext) else {
            throw ImportError.unsupported(source.lastPathComponent)
        }
        let sourceSize = (try? source.resourceValues(forKeys: [.fileSizeKey]).fileSize)
            .map(Int64.init) ?? 0
        guard sourceSize > 0 else {
            throw ImportError.unreadable(source.lastPathComponent)
        }
        guard sourceSize <= Self.maxImportBytes else {
            throw ImportError.tooLarge(source.lastPathComponent)
        }

        let fileManager = FileManager.default
        do {
            try fileManager.createDirectory(at: filesDirectory,
                                            withIntermediateDirectories: true)
        } catch {
            throw ImportError.unreadable(source.lastPathComponent)
        }

        let storedName = Self.uniqueFileName(
            for: source.lastPathComponent,
            existing: Set(items.map(\.fileName))
        )
        let destination = filesDirectory.appendingPathComponent(storedName)
        // Copy + hash off the main actor; a large file must not
        // freeze the UI. Security scope stays open across the await.
        let contentHash: String
        do {
            contentHash = try await Task.detached(priority: .utility) {
                if FileManager.default.fileExists(atPath: destination.path) {
                    try FileManager.default.removeItem(at: destination)
                }
                try FileManager.default.copyItem(at: source, to: destination)
                let handle = try FileHandle(forReadingFrom: destination)
                defer { try? handle.close() }
                var hasher = SHA256()
                while let chunk = try handle.read(upToCount: 1024 * 1024),
                      !chunk.isEmpty {
                    hasher.update(data: chunk)
                }
                return hasher.finalize()
                    .map { String(format: "%02x", $0) }.joined()
            }.value
        } catch {
            try? fileManager.removeItem(at: destination)
            throw ImportError.unreadable(source.lastPathComponent)
        }

        // De-duplicate by content: importing the same file twice
        // returns the existing item instead of a second copy.
        if let existing = items.first(where: { $0.contentHash == contentHash }) {
            try? fileManager.removeItem(at: destination)
            return existing
        }

        let attributes = try? fileManager.attributesOfItem(atPath: destination.path)
        let byteCount = (attributes?[.size] as? NSNumber)?.int64Value ?? sourceSize
        let metadata = await Self.readMetadata(from: destination)

        let fallbackTitle = source.deletingPathExtension().lastPathComponent
        let item = Item(
            id: UUID(),
            fileName: storedName,
            title: String((metadata.title ?? fallbackTitle).prefix(500)),
            artist: String((metadata.artist ?? "").prefix(500)),
            album: String((metadata.album ?? "").prefix(500)),
            durationMS: metadata.durationMS,
            byteCount: byteCount,
            importedAt: Date(),
            contentHash: contentHash
        )
        items.append(item)
        items.sort { $0.importedAt < $1.importedAt }
        do {
            try persistIndex()
        } catch {
            // Roll back: an item that cannot be persisted must not
            // appear imported and then vanish (or orphan its file).
            items.removeAll { $0.id == item.id }
            try? fileManager.removeItem(at: destination)
            throw ImportError.unreadable(source.lastPathComponent)
        }
        return item
    }

    /// Best-effort tag/duration read; any failure leaves filename-derived
    /// fields and a zero duration (the player learns the real duration
    /// from the asset when it loads).
    private static func readMetadata(from url: URL) async
        -> (title: String?, artist: String?, album: String?, durationMS: Int) {
        let asset = AVURLAsset(url: url)
        var durationMS = 0
        if let duration = try? await asset.load(.duration), duration.isNumeric {
            durationMS = Int(min(max(duration.seconds, 0), 86_400) * 1000)
        }
        var title: String?
        var artist: String?
        var album: String?
        if let metadata = try? await asset.load(.commonMetadata) {
            for item in metadata {
                guard let value = try? await item.load(.stringValue),
                      !value.isEmpty else { continue }
                switch item.commonKey {
                case .commonKeyTitle: title = value
                case .commonKeyArtist: artist = value
                case .commonKeyAlbumName: album = value
                default: break
                }
            }
        }
        return (title, artist, album, durationMS)
    }

    /// `song.mp3`, `song-2.mp3`, … — never overwrites an earlier import.
    nonisolated static func uniqueFileName(for proposed: String,
                                           existing: Set<String>) -> String {
        let sanitized = proposed
            .components(separatedBy: CharacterSet(charactersIn: "/:"))
            .joined(separator: "-")
        let name = sanitized.isEmpty ? "audio" : sanitized
        guard existing.contains(name) else { return name }
        let base = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        var counter = 2
        while true {
            let candidate = ext.isEmpty ? "\(base)-\(counter)" : "\(base)-\(counter).\(ext)"
            if !existing.contains(candidate) { return candidate }
            counter += 1
        }
    }

    // MARK: - Index persistence

    private func persistIndex() throws {
        guard safeToPersist else {
            throw ImportError.unreadable("index.json")
        }
        try FileManager.default.createDirectory(at: directory,
                                                withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(items)
        try data.write(to: indexURL, options: .atomic)
    }
}
