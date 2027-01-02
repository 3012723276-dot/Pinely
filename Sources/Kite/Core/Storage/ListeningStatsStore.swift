import Combine
import CryptoKit
import Foundation

/// Local listening statistics behind the 听歌报告 page: one event per
/// finished/skipped play, persisted as JSON under Application Support,
/// isolated per account scope (same `netease:<uid>` scope as offline
/// downloads; signed-out listening lands in a `guest` bucket). Events are
/// capped so the file cannot grow without bound.
@MainActor
final class ListeningStatsStore: ObservableObject {
    static let shared = ListeningStatsStore()

    struct Event: Codable, Equatable, Identifiable {
        let id: UUID
        let date: Date
        let trackID: Int
        let trackName: String
        let artistNames: String
        let albumName: String
        let artworkURL: String?
        /// Seconds actually listened (progress at skip, duration at end).
        let seconds: Int
        /// Beta9: which platform served the play — `netease`, `qqmusic`,
        /// `qishui`, `plugin` or `local`. Optional so pre-Beta9 JSON
        /// still decodes; `platformKey` infers those from the track id.
        let platform: String?
        /// Platform track reference, kept so report rows can replay
        /// QQ/汽水/plugin tracks. Nil for NetEase and local files.
        let platformRef: PlatformTrackRef?
        let localFileName: String?
        let durationMS: Int?
        /// Owning account for platform plays (QQ uin /
        /// 汽水 uid / 网易云 uid). Nil = legacy unknown.
        let accountID: String?

        init(id: UUID = UUID(), date: Date = Date(), trackID: Int,
             trackName: String, artistNames: String, albumName: String,
             artworkURL: String?, seconds: Int,
             platform: String? = nil, platformRef: PlatformTrackRef? = nil,
             localFileName: String? = nil, durationMS: Int? = nil,
             accountID: String? = nil) {
            self.id = id
            self.date = date
            self.trackID = trackID
            self.trackName = trackName
            self.artistNames = artistNames
            self.albumName = albumName
            self.artworkURL = artworkURL
            self.seconds = seconds
            self.platform = platform
            self.platformRef = platformRef
            self.localFileName = localFileName
            self.durationMS = durationMS
            self.accountID = accountID
        }

        /// Canonical platform bucket. Legacy events (no platform field)
        /// infer from the id space: positive = NetEase, the local-file
        /// range = local, below `-2^62` = some platform whose identity
        /// was not recorded, bucketed as `plugin` (other).
        var platformKey: String {
            if let platform { return platform }
            if trackID > 0 { return "netease" }
            if trackID >= -(1 << 62) { return "local" }
            return "plugin"
        }

        /// The track rebuilt for tap-to-play in the report, when the
        /// stored metadata is enough to replay it.
        var restoredTrack: Track? {
            if let platformRef { return Track(platformRef: platformRef) }
            if let localFileName {
                return Track(localFileName: localFileName, name: trackName,
                             artist: artistNames, album: albumName,
                             durationMS: durationMS ?? 0)
            }
            guard trackID > 0 else { return nil }
            return Track(restoredID: trackID, name: trackName,
                         artistNames: artistNames, albumName: albumName,
                         artworkURL: artworkURL,
                         durationMS: durationMS ?? 0)
        }
    }

    enum Period: String, CaseIterable, Identifiable {
        case week, month, year, all

        var id: String { rawValue }

        var displayName: String {
            switch self {
            case .week: return String(localized: "本周")
            case .month: return String(localized: "本月")
            case .year: return String(localized: "今年")
            case .all: return String(localized: "全部")
            }
        }

        /// Inclusive lower bound for the period, or nil for all time.
        func startDate(now: Date = Date(), calendar: Calendar = .current) -> Date? {
            switch self {
            case .week:
                return calendar.dateInterval(of: .weekOfYear, for: now)?.start
            case .month:
                return calendar.dateInterval(of: .month, for: now)?.start
            case .year:
                return calendar.dateInterval(of: .year, for: now)?.start
            case .all:
                return nil
            }
        }
    }

    struct RankedTrack: Identifiable, Equatable {
        let trackID: Int
        let name: String
        let artistNames: String
        let artworkURL: String?
        let plays: Int
        let seconds: Int
        /// Platform bucket (`netease` / `qqmusic` / `qishui` / …).
        var platform: String = "netease"
        /// Rebuilt track for tap-to-play, when replayable.
        var track: Track? = nil
        var id: Int { trackID }
    }

    /// One platform's slice of the report (Beta9 three-platform
    /// aggregation): the same `Report` shape, filtered to one bucket.
    struct PlatformReport: Identifiable, Equatable {
        let platform: String
        let report: Report
        var id: String { platform }
    }

    /// Display order for platform buckets: the three music platforms
    /// first, then plugin/other and local files.
    nonisolated static let platformOrder = [
        "netease", "qqmusic", "qishui", "plugin", "local",
    ]

    struct RankedArtist: Identifiable, Equatable {
        let name: String
        let plays: Int
        let seconds: Int
        var id: String { name }
    }

    struct Report: Equatable {
        let totalSeconds: Int
        let playCount: Int
        let distinctTracks: Int
        let topTracks: [RankedTrack]
        let topArtists: [RankedArtist]

        static let empty = Report(totalSeconds: 0, playCount: 0,
                                  distinctTracks: 0, topTracks: [], topArtists: [])
    }

    nonisolated static let defaultCapacity = 20_000
    nonisolated static let guestScope = "guest"

    @Published private(set) var events: [Event] = []
    @Published private(set) var scope: String

    private let directory: URL
    private let capacity: Int
    /// Scopes whose corrupt file could not be quarantined; their
    /// on-disk copy must not be overwritten by recovered/empty data.
    private var blockedScopes: Set<String> = []

    /// - Parameters:
    ///   - directory: storage directory; defaults to
    ///     `KitePaths.applicationSupport/ListeningStats`. Tests inject a
    ///     temporary directory.
    ///   - scope: initial account scope; the shared store follows
    ///     `AccountStore.offlineScope` via `activate(scope:)`.
    init(directory: URL? = nil, scope: String = ListeningStatsStore.guestScope,
         capacity: Int = ListeningStatsStore.defaultCapacity) {
        self.directory = directory
            ?? KitePaths.applicationSupport.appendingPathComponent("ListeningStats", isDirectory: true)
        self.scope = scope
        self.capacity = max(1, capacity)
        Self.migrateLegacyFile(scope: scope, directory: self.directory)
        let loaded = Self.load(from: fileURL(for: scope))
        if !loaded.safeToPersist { blockedScopes.insert(scope) }
        self.events = Self.trimmed(loaded.elements, capacity: self.capacity)
    }

    /// Switches the active account bucket, reloading its events from disk.
    func activate(scope: String?) {
        let next = scope ?? Self.guestScope
        guard next != self.scope else { return }
        // Land pending background writes before reading the
        // next scope (and before a later switch back reads
        // this scope from disk).
        flushPendingPersistence()
        self.scope = next
        Self.migrateLegacyFile(scope: next, directory: directory)
        let loaded = Self.load(from: fileURL(for: next))
        if loaded.safeToPersist { blockedScopes.remove(next) }
        else { blockedScopes.insert(next) }
        events = Self.trimmed(loaded.elements, capacity: capacity)
    }

    func record(track: Track, seconds: Int, date: Date = Date()) {
        guard seconds > 0 else { return }
        let seconds = min(seconds, Self.maxEventSeconds)
        events.append(Event(
            date: date,
            trackID: track.id,
            trackName: track.name,
            artistNames: track.artistNames,
            albumName: track.album.name,
            artworkURL: track.album.picUrl,
            seconds: seconds,
            platform: Self.platformKey(for: track),
            platformRef: track.platformRef,
            localFileName: track.localFileName,
            durationMS: track.durationMS,
            accountID: Self.currentAccountID(
                for: Self.platformKey(for: track))
        ))
        events = Self.trimmed(events, capacity: capacity)
        persist()
    }

    /// Beta17: export this scope's on-device events as a backup file
    /// so listening statistics can move to another device.
    func exportBackup() throws -> Data {
        try ListeningStatsBackup.encode(events: events, scope: scope)
    }

    /// Imports a backup, merging into the current scope. Events are
    /// deduplicated by id, so importing the same file twice (or on
    /// the device it came from) does not double-count. Returns how
    /// many events were newly added.
    @discardableResult
    func importBackup(_ data: Data) throws -> Int {
        let incoming = try ListeningStatsBackup.decode(
            data, expectedScope: scope)
        let merged = Self.merged(existing: events, incoming: incoming,
                                 capacity: capacity)
        let added = merged.count - events.count
        events = merged
        persist()
        return max(0, added)
    }

    /// Pure merge (unit-tested): union by event id, oldest first,
    /// capped to capacity keeping the newest.
    nonisolated static func merged(existing: [Event], incoming: [Event],
                                   capacity: Int) -> [Event] {
        var byID: [UUID: Event] = [:]
        for event in existing + incoming where byID[event.id] == nil {
            byID[event.id] = event
        }
        let sorted = byID.values.sorted { $0.date < $1.date }
        return trimmed(sorted, capacity: capacity)
    }

    @MainActor
    static func currentAccountID(for platform: String) -> String? {
        switch platform {
        case "qqmusic":
            return PlatformAccountStore.activeQQAccountID
        case "qishui":
            return PlatformAccountStore.activeQishuiAccountID
        case "netease":
            return AccountStore.shared.profile.map {
                String($0.userId)
            }
        default:
            return nil
        }
    }

    /// Events belonging to the CURRENT account of each
    /// platform. QQ/汽水 legacy events with no account
    /// stamp are excluded (unknown owner =串号 risk);
    /// netease bucket is already scope-isolated.
    var visibleEvents: [Event] {
        events.filter { event in
            switch event.platformKey {
            case "qqmusic", "qishui":
                guard let owner = event.accountID else {
                    return false
                }
                return owner == Self.currentAccountID(
                    for: event.platformKey)
            case "netease":
                if let owner = event.accountID,
                   let current = Self.currentAccountID(
                       for: "netease") {
                    return owner == current
                }
                return true
            default:
                return true
            }
        }
    }

    func report(period: Period, now: Date = Date(),
                calendar: Calendar = .current, limit: Int = 10) -> Report {
        Self.aggregate(events: visibleEvents, period: period,
                       now: now, calendar: calendar, limit: limit)
    }

    func platformReports(period: Period, now: Date = Date(),
                         calendar: Calendar = .current,
                         limit: Int = 50) -> [PlatformReport] {
        Self.aggregateByPlatform(events: visibleEvents,
                                 period: period, now: now,
                                 calendar: calendar, limit: limit)
    }

    /// Platform bucket for a track about to be recorded.
    nonisolated static func platformKey(for track: Track) -> String {
        if track.isLocal { return "local" }
        guard let ref = track.platformRef else { return "netease" }
        switch ref.platformID {
        case "qqmusic": return "qqmusic"
        case "qishui": return "qishui"
        default: return "plugin"
        }
    }

    // MARK: - Pure aggregation (unit-tested)

    nonisolated static func aggregate(events: [Event], period: Period,
                                      now: Date = Date(),
                                      calendar: Calendar = .current,
                                      limit: Int = 10) -> Report {
        let start = period.startDate(now: now, calendar: calendar)
        let filtered = events.filter { event in
            guard let start else { return true }
            return event.date >= start && event.date <= now
        }
        guard !filtered.isEmpty else { return .empty }

        var trackPlays: [Int: Int] = [:]
        var trackSeconds: [Int: Int] = [:]
        var trackLatest: [Int: Event] = [:]
        var artistPlays: [String: Int] = [:]
        var artistSeconds: [String: Int] = [:]
        for event in filtered {
            trackPlays[event.trackID, default: 0] += 1
            trackSeconds[event.trackID, default: 0] += event.seconds
            if let existing = trackLatest[event.trackID] {
                if event.date > existing.date { trackLatest[event.trackID] = event }
            } else {
                trackLatest[event.trackID] = event
            }
            // Split "A / B" credits so collaborations count for each artist.
            for artist in event.artistNames.components(separatedBy: " / ") where !artist.isEmpty {
                artistPlays[artist, default: 0] += 1
                artistSeconds[artist, default: 0] += event.seconds
            }
        }

        let topTracks = trackLatest.values
            .map { event in
                RankedTrack(trackID: event.trackID, name: event.trackName,
                            artistNames: event.artistNames,
                            artworkURL: event.artworkURL,
                            plays: trackPlays[event.trackID] ?? 0,
                            seconds: trackSeconds[event.trackID] ?? 0,
                            platform: event.platformKey,
                            track: event.restoredTrack)
            }
            .sorted { ($0.plays, $0.seconds) > ($1.plays, $1.seconds) }
            .prefix(max(0, limit))
        let topArtists = artistPlays
            .map { name, plays in
                RankedArtist(name: name, plays: plays,
                             seconds: artistSeconds[name] ?? 0)
            }
            .sorted { ($0.plays, $0.seconds) > ($1.plays, $1.seconds) }
            .prefix(max(0, limit))

        return Report(
            totalSeconds: filtered.reduce(0) { min($0 + min(max($1.seconds, 0), maxEventSeconds), Int.max / 4) },
            playCount: filtered.count,
            distinctTracks: trackPlays.count,
            topTracks: Array(topTracks),
            topArtists: Array(topArtists)
        )
    }

    /// Per-platform reports in canonical order. Buckets with no plays
    /// in the period are omitted; the caller decides how to present
    /// signed-out / empty platforms.
    nonisolated static func aggregateByPlatform(
        events: [Event], period: Period, now: Date = Date(),
        calendar: Calendar = .current, limit: Int = 50
    ) -> [PlatformReport] {
        let grouped = Dictionary(grouping: events, by: \.platformKey)
        return platformOrder.compactMap { platform in
            guard let bucket = grouped[platform], !bucket.isEmpty else {
                return nil
            }
            let report = aggregate(events: bucket, period: period,
                                   now: now, calendar: calendar,
                                   limit: limit)
            guard report.playCount > 0 else { return nil }
            return PlatformReport(platform: platform, report: report)
        }
    }

    nonisolated static func trimmed(_ events: [Event], capacity: Int) -> [Event] {
        guard capacity > 0 else { return [] }
        guard events.count > capacity else { return events }
        return Array(events.suffix(capacity))
    }

    /// Strong-hash filename: the old sanitized name collided
    /// (`netease:1` vs `netease_1` both became
    /// `netease_1`), merging two scopes into one file.
    /// SHA-256 of the exact scope string cannot collide
    /// that way; legacy files migrate on first access.
    nonisolated static func fileName(forScope scope: String) -> String {
        let digest = SHA256.hash(data: Data(scope.utf8))
            .map { String(format: "%02x", $0) }.joined()
        return "listening-stats-\(digest).json"
    }

    nonisolated static func legacyFileName(
        forScope scope: String
    ) -> String {
        let safe = scope.map { character -> Character in
            character.isLetter || character.isNumber || character == "-" || character == "_"
                ? character : "_"
        }
        return "listening-stats-\(String(safe)).json"
    }

    /// Copies (never moves: a collided legacy file may be
    /// shared by another scope that still needs its copy)
    /// the legacy file to the hash name when that does not
    /// exist yet.
    nonisolated static func migrateLegacyFile(
        scope: String, directory: URL
    ) {
        let target = directory.appendingPathComponent(
            fileName(forScope: scope))
        let legacy = directory.appendingPathComponent(
            legacyFileName(forScope: scope))
        guard target != legacy,
              !FileManager.default.fileExists(
                atPath: target.path),
              FileManager.default.fileExists(
                atPath: legacy.path)
        else { return }
        try? FileManager.default.createDirectory(
            at: directory, withIntermediateDirectories: true)
        try? FileManager.default.copyItem(at: legacy, to: target)
    }

    private func fileURL(for scope: String) -> URL {
        directory.appendingPathComponent(Self.fileName(forScope: scope))
    }

    /// One play cannot legitimately exceed a day; imported or
    /// corrupt values are clamped so report sums cannot overflow.
    nonisolated static let maxEventSeconds = 86_400

    nonisolated static func sanitized(_ event: Event) -> Event {
        Event(id: event.id, date: event.date, trackID: event.trackID,
              trackName: event.trackName, artistNames: event.artistNames,
              albumName: event.albumName, artworkURL: event.artworkURL,
              seconds: min(max(event.seconds, 0), maxEventSeconds),
              platform: event.platform, platformRef: event.platformRef,
              localFileName: event.localFileName,
              durationMS: event.durationMS.map {
                  min(max($0, 0), maxEventSeconds * 1000)
              },
              accountID: event.accountID)
    }

    private static func load(
        from fileURL: URL
    ) -> ResilientJSON.LoadResult<Event> {
        var loaded = ResilientJSON.loadArray(Event.self, from: fileURL)
        loaded.elements = loaded.elements.map(sanitized)
        return loaded
    }

    /// Background encode/write queue: record() used to
    /// JSON-encode up to 20,000 events on the MainActor on
    /// every finished track. Writes coalesce — only the
    /// newest snapshot per scope is encoded.
    private let persistQueue = DispatchQueue(
        label: "im.missuo.Kite.listening-stats-persist",
        qos: .utility)
    private var pendingPersist: DispatchWorkItem?

    private func persist() {
        guard !blockedScopes.contains(scope) else { return }
        let snapshot = events
        let url = fileURL(for: scope)
        let directory = directory
        pendingPersist?.cancel()
        let work = DispatchWorkItem {
            do {
                try FileManager.default.createDirectory(
                    at: directory,
                    withIntermediateDirectories: true)
                let data = try JSONEncoder().encode(snapshot)
                try data.write(to: url, options: .atomic)
            } catch {
                // Statistics must never break playback; a
                // failed write keeps this session's events
                // in memory only.
            }
        }
        pendingPersist = work
        persistQueue.async(execute: work)
    }

    /// Waits for queued background writes (scope switches,
    /// tests, termination paths).
    func flushPendingPersistence() {
        persistQueue.sync {}
    }
}

/// Beta17: `.kitestats` backup of on-device listening events, same
/// envelope shape as the local-playlist backup. Carries only the
/// statistics themselves (track names, times, seconds) — no account
/// credentials or cookies.
struct ListeningStatsBackup: Codable {
    static let formatIdentifier = "kite.listening-stats"
    static let currentVersion = 1
    static let fileExtension = "kitestats"
    static let maxEvents = 50_000

    var format: String
    var version: Int
    var exportedAt: Date
    var scope: String
    var events: [ListeningStatsStore.Event]

    enum BackupError: LocalizedError {
        case notABackup
        case unsupportedVersion(Int)
        case empty

        var errorDescription: String? {
            switch self {
            case .notABackup:
                return String(localized: "这不是 Pinely 本机听歌统计备份文件")
            case .unsupportedVersion(let version):
                return String(localized: "备份文件版本 \(version) 不受支持，请更新 Pinely 后再导入")
            case .empty:
                return String(localized: "备份文件里没有听歌记录")
            }
        }
    }

    static func encode(events: [ListeningStatsStore.Event],
                       scope: String) throws -> Data {
        let backup = ListeningStatsBackup(
            format: formatIdentifier, version: currentVersion,
            exportedAt: Date(), scope: scope, events: events)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(backup)
    }

    static let maxBackupBytes = 32 * 1024 * 1024

    static func decode(
        _ data: Data, expectedScope: String? = nil
    ) throws -> [ListeningStatsStore.Event] {
        guard data.count <= maxBackupBytes else {
            throw BackupError.notABackup
        }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let backup = try? decoder.decode(ListeningStatsBackup.self,
                                               from: data) else {
            throw BackupError.notABackup
        }
        guard backup.format == formatIdentifier else {
            throw BackupError.notABackup
        }
        guard backup.version <= currentVersion else {
            throw BackupError.unsupportedVersion(backup.version)
        }
        // Scope must match: another account's backup
        // must not merge into this account's bucket.
        if let expectedScope, backup.scope != expectedScope {
            throw BackupError.notABackup
        }
        guard !backup.events.isEmpty else { throw BackupError.empty }
        return Array(backup.events.prefix(maxEvents))
            .map(ListeningStatsStore.sanitized)
            .filter { $0.seconds > 0 }
    }
}
