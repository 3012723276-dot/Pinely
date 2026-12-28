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

    static func reportStart(track: Track, neteaseSourceID: Int) {
        switch target(for: track) {
        case .netease:
            let trackID = track.id
            Task.detached {
                await NeteaseAPI.scrobbleStart(trackID: trackID,
                                               sourceID: neteaseSourceID)
            }
        case .qq(let ref):
            Task.detached { await QQMusicClient.reportPlayStart(ref: ref) }
        case .soda(let ref):
            Task.detached { await SodaMusicClient.reportPlayStart(ref: ref) }
        case .none:
            break
        }
    }

    static func reportFinish(track: Track, neteaseSourceID: Int,
                             seconds: Int, completed: Bool = false) {
        guard seconds > 0 else { return }
        switch target(for: track) {
        case .netease:
            let trackID = track.id
            Task.detached {
                await NeteaseAPI.scrobbleFinish(
                    trackID: trackID, sourceID: neteaseSourceID,
                    seconds: seconds)
            }
        case .qq(let ref):
            Task.detached {
                await QQMusicClient.reportPlayFinish(ref: ref,
                                                     seconds: seconds)
            }
        case .soda(let ref):
            Task.detached {
                await SodaMusicClient.reportPlayFinish(
                    ref: ref, seconds: seconds, completed: completed)
            }
        case .none:
            break
        }
    }
}
