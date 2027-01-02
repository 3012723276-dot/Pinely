import Foundation

/// Routes one play session's start/finish report to the platform the
/// track belongs to, so listening in Kite also counts on that
/// platform's account (play count + listening time): NetEase via its
/// existing weblog scrobble, QQ Music and Soda Music via their
/// clients' best-effort report calls. Local files and plugin-platform
/// tracks have nowhere to report and are skipped.
///
/// The player services own the once-per-session flags
/// (`startScrobbled` / `scrobbled`); this type only decides *where* a
/// report goes and fires it detached. Every platform call is silent
/// on failure — reporting must never disturb playback.
enum PlaybackReporter {
    enum Target: Equatable {
        case netease
        case qq(PlatformTrackRef)
        case soda(PlatformTrackRef)
        case none
    }

    static func target(for track: Track) -> Target {
        if let ref = track.platformRef {
            switch ref.platformID {
            case QQMusicClient.platformID: return .qq(ref)
            case SodaMusicClient.platformID: return .soda(ref)
            default: return .none // plugin platforms: no report API
            }
        }
        // Local files carry a negative synthetic id, no NetEase song.
        if track.isLocal || track.id <= 0 { return .none }
        return .netease
    }

    /// Actual seconds to report: never negative, never past the
    /// track's own duration. `progress` is the player's accumulated
    /// listened time, not the playhead position, and completing a
    /// track must not inflate it to the full duration — seeking to
    /// the end after 30s listened reports 30s, not the whole song.
    static func reportSeconds(progress: TimeInterval,
                              duration: TimeInterval,
                              completed: Bool) -> Int {
        _ = completed
        let capped = duration > 0 ? min(progress, duration) : progress
        return max(0, Int(capped))
    }

    /// Account snapshot taken when a play session starts.
    /// Reports finish long after the start, and the user may
    /// have switched accounts meanwhile — crediting whoever
    /// is active at finish time put A's plays on B. The
    /// finish report therefore reuses the start snapshot;
    /// channels that cannot speak for the old account skip
    /// (or, for outboxes, queue under the old account)
    /// instead of reporting as the new one.
    private struct AccountSnapshot {
        var neteaseFingerprint: String?
        var qqAccountID: String?
        var qishuiAccountID: String?
    }

    private nonisolated(unsafe) static var sessionSnapshots:
        [String: AccountSnapshot] = [:]
    private static let snapshotLock = NSLock()

    private static func sessionKey(for track: Track) -> String {
        if let ref = track.platformRef {
            return "\(ref.platformID):\(ref.trackID)"
        }
        return "netease:\(track.id)"
    }

    private static func captureSnapshot() -> AccountSnapshot {
        AccountSnapshot(
            neteaseFingerprint:
                NeteaseClient.shared.authenticationFingerprint,
            qqAccountID: PlatformAccountStore.activeQQAccountID,
            qishuiAccountID:
                PlatformAccountStore.activeQishuiAccountID)
    }

    static func reportStart(track: Track, neteaseSourceID: Int) {
        let snapshot = captureSnapshot()
        snapshotLock.lock()
        if sessionSnapshots.count >= 64 {
            sessionSnapshots.removeAll()
        }
        sessionSnapshots[sessionKey(for: track)] = snapshot
        snapshotLock.unlock()
        switch target(for: track) {
        case .netease:
            let trackID = track.id
            Task.detached {
                guard NeteaseClient.shared
                        .authenticationFingerprint
                        == snapshot.neteaseFingerprint,
                      snapshot.neteaseFingerprint != nil
                else { return }
                await NeteaseAPI.scrobbleStart(trackID: trackID,
                                               sourceID: neteaseSourceID)
            }
        case .qq(let ref):
            let expected = snapshot.qqAccountID
            Task.detached {
                await QQMusicClient.reportPlayStart(
                    ref: ref, expectedAccountID: expected)
            }
        case .soda(let ref):
            let expected = snapshot.qishuiAccountID
            Task.detached {
                await SodaMusicClient.reportPlayStart(
                    ref: ref, expectedAccountID: expected)
            }
        case .none:
            break
        }
    }

    static func reportFinish(track: Track, neteaseSourceID: Int,
                             seconds: Int, completed: Bool = false) {
        snapshotLock.lock()
        // No start snapshot (resumed session): fall back to
        // the current account — the best identity available.
        let snapshot = sessionSnapshots.removeValue(
            forKey: sessionKey(for: track)) ?? captureSnapshot()
        snapshotLock.unlock()
        guard seconds > 0 else { return }
        switch target(for: track) {
        case .netease:
            let trackID = track.id
            Task.detached {
                // Scrobble speaks only for the live login;
                // after a switch it would credit the new
                // account, so drop it instead.
                guard NeteaseClient.shared
                        .authenticationFingerprint
                        == snapshot.neteaseFingerprint,
                      snapshot.neteaseFingerprint != nil
                else { return }
                await NeteaseAPI.scrobbleFinish(
                    trackID: trackID, sourceID: neteaseSourceID,
                    seconds: seconds)
            }
        case .qq(let ref):
            let expected = snapshot.qqAccountID
            Task.detached {
                await QQMusicClient.reportPlayFinish(
                    ref: ref, seconds: seconds,
                    expectedAccountID: expected)
            }
        case .soda(let ref):
            let expected = snapshot.qishuiAccountID
            Task.detached {
                await SodaMusicClient.reportPlayFinish(
                    ref: ref, seconds: seconds,
                    completed: completed,
                    expectedAccountID: expected)
            }
        case .none:
            break
        }
    }
}
