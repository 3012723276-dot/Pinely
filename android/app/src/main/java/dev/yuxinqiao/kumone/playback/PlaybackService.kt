// ForwardingPlayer + Player.Commands.Builder (buildUpon/add/remove)
// are media3 @UnstableApi (@RequiresOptIn ERROR): without this the
// queue wrapper below does not compile.
@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.yuxinqiao.kumone.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.yuxinqiao.kumone.MainActivity

/**
 * Background playback service. The media notification (with transport
 * controls) is provided by MediaSessionService by default; do not build a
 * custom notification here.
 *
 * 锁屏歌词 rides on the session metadata: [PlayerEngine] rewrites the
 * current media item's metadata (same URI, so playback is uninterrupted)
 * as the lyric line changes — title 「歌名 — 歌手」, artist/subtitle the
 * current line — and restores the plain title/artist pair when the
 * 设置 → 锁屏歌词 switch is off. The system renders that metadata in the
 * media notification and on the lock screen, so no service-side lyric
 * handling is needed here.
 */
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var queuePlayer: QueueForwardingPlayer? = null

    // Repeat/shuffle toggles and queue edits in the app produce no
    // ExoPlayer event, so nothing would tell the session that the
    // previous/next commands changed (e.g. repeat-all switched on
    // while paused on the last track). Poll the cheap nav snapshot
    // on the main thread and push onAvailableCommandsChanged only
    // when it actually flips.
    private val navPollHandler = Handler(Looper.getMainLooper())
    private val navPoll = object : Runnable {
        override fun run() {
            queuePlayer?.notifyNavCommandsIfChanged()
            navPollHandler.postDelayed(this, NAV_POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Browser-like UA + cross-protocol redirects: several music
        // CDNs 403 the default ExoPlayer UA or bounce http->https,
        // which surfaced as 网易云的歌播不了 while resolve succeeded.
        // (Cleartext itself stays blocked by network_security_config;
        // resolvers https-upgrade stream URLs before handing them over.)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36",
            )
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(8_000)
        // DefaultDataSource dispatches by scheme: http(s) goes to
        // httpFactory, file/content/asset go to their own sources.
        // Passing httpFactory alone sent Soda's decrypted local
        // file:// streams (and local/downloaded tracks) into the
        // HTTP source, which cast FileURLConnection to
        // HttpURLConnection and killed every such track on play
        // (2026-12-27 log: 15x ClassCastException, resolve had
        // already succeeded).
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // Bigger buffer than the 50s default max: music
                    // streams stuttered on weak networks. Start fast
                    // (1s), resume after rebuffer at 2s.
                    .setBufferDurationsMs(30_000, 120_000, 1_000, 2_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // Keep CPU/network awake while streaming in the background.
            // Requires android.permission.WAKE_LOCK (declared in the manifest).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // 拔耳机暂停，别外放（iOS 后台没声音修复的安卓对应）
            .setHandleAudioBecomingNoisy(true)
            .build()

        // Tapping the media notification returns to the app.
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // The session sees the queue-aware wrapper, not the raw
        // ExoPlayer: the player only ever holds the current track
        // (the queue lives in PlayerEngine), so without the wrapper
        // the notification / lock screen / Bluetooth surfaces get no
        // seek-to-next/previous commands and the buttons are greyed
        // out or missing entirely.
        val forwardingPlayer = QueueForwardingPlayer(player)
        queuePlayer = forwardingPlayer
        mediaSession = MediaSession.Builder(this, forwardingPlayer)
            .setSessionActivity(sessionActivity)
            .build()
        navPollHandler.postDelayed(navPoll, NAV_POLL_MS)
    }

    private companion object {
        const val NAV_POLL_MS = 1_000L
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaSession? = mediaSession

    override fun onDestroy() {
        navPollHandler.removeCallbacks(navPoll)
        queuePlayer = null
        mediaSession?.let { session ->
            session.player.release()
            session.release()
        }
        mediaSession = null
        super.onDestroy()
    }
}

/**
 * Exposes [PlayerEngine]'s queue to the media session as standard
 * previous/next commands.
 *
 * ExoPlayer only ever holds the one resolved track, so its own
 * available commands never include seek-to-next/previous and every
 * external surface (notification card, lock screen, Bluetooth /
 * headset buttons) shows those buttons greyed out or not at all.
 * This wrapper advertises the navigation commands the current
 * queue position actually supports and routes them back into the
 * engine, so notification previous/next behave like the in-app
 * buttons — including shuffle history and one-tap previous (never
 * restart-then-require-a-second-tap). Advertising both directions
 * for any non-empty queue left next lit on the last track and both
 * lit for a single-track queue, where tapping them did nothing
 * (or, with repeat-all on a single track, restarted the song).
 *
 * The listener wrapping is load-bearing, not decoration: every
 * setMediaItem makes ExoPlayer fire onAvailableCommandsChanged with
 * ITS command set (no navigation), and the session takes that set
 * as truth, wiping the commands getAvailableCommands() added
 * (androidx/media#1708). Rewriting that one callback's argument
 * keeps the navigation commands alive across track changes.
 */
private class QueueForwardingPlayer(player: Player) : ForwardingPlayer(player) {

    // Original listener -> rewriting wrapper actually registered.
    private val listenerWrappers = mutableMapOf<Player.Listener, Player.Listener>()

    /** (hasPrevious, hasNext) last pushed to listeners; see
     *  [notifyNavCommandsIfChanged]. */
    private var lastNavState: Pair<Boolean, Boolean>? = null

    /**
     * Whether manual next/previous would actually move, mirroring
     * PlayerEngine.nextIndex()/previous() by queue position:
     * - single-track (or empty) queue: neither direction, whatever
     *   repeat/shuffle say — there is no other track to move to;
     * - shuffle with 2+ tracks: both (next draws another track,
     *   previous pops history or draws another);
     * - repeat-all with 2+ tracks: both (wraps at either end);
     * - ordinary queues: next always wraps at the tail and replays
     *   the list, whatever the repeat mode (manual next ignores
     *   repeat-one), so next stays lit; previous only past the head;
     * - roaming batches: next only before the tail — at the tail the
     *   roaming page refills, and the engine has nowhere to advance.
     */
    private fun navState(): Pair<Boolean, Boolean> {
        val engine = PlayerEngine.activeInstance
            ?: return false to false
        val size = engine.queue.size
        if (size <= 1) return false to false
        if (engine.shuffle || engine.repeatMode == RepeatMode.ALL) {
            return true to true
        }
        val index = engine.currentIndex
        val hasNext = !engine.isRoamingMode || index in 0 until size - 1
        return (index > 0) to hasNext
    }

    private val hasPrevious: Boolean get() = navState().first
    private val hasNext: Boolean get() = navState().second

    override fun getAvailableCommands(): Player.Commands {
        val (previous, next) = navState()
        // Add *and* remove: the wrapped player may itself advertise
        // seek-to-previous (restart) for its single item, which
        // would keep the button lit at the head / on a single track
        // if only additions were applied.
        val builder = super.getAvailableCommands().buildUpon()
        if (previous) {
            builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
            builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        } else {
            builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        }
        if (next) {
            builder.add(Player.COMMAND_SEEK_TO_NEXT)
            builder.add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        } else {
            builder.remove(Player.COMMAND_SEEK_TO_NEXT)
            builder.remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        when (command) {
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> hasPrevious
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> hasNext
            else -> super.isCommandAvailable(command)
        }

    override fun hasNextMediaItem(): Boolean = hasNext

    override fun hasPreviousMediaItem(): Boolean = hasPrevious

    /**
     * Pushes onAvailableCommandsChanged to registered listeners
     * when the nav snapshot flipped since the last push. Track
     * changes already arrive via the wrapped player's own callback
     * (rewritten below); this covers engine-only changes — repeat /
     * shuffle toggles, queue edits — which produce no player event.
     * Called on the main thread by the service poll.
     */
    fun notifyNavCommandsIfChanged() {
        val state = navState()
        if (state == lastNavState) return
        lastNavState = state
        if (listenerWrappers.isEmpty()) return
        val commands = getAvailableCommands()
        listenerWrappers.keys.toList().forEach { listener ->
            listener.onAvailableCommandsChanged(commands)
        }
    }

    // Direction unavailable at this queue position: swallow instead
    // of delegating — the wrapped player's own seek-to-next on a
    // single item would jump to the end and fake a track finish,
    // and the engine would restart the only track under repeat-all.
    override fun seekToNext() {
        if (hasNext) PlayerEngine.activeInstance?.next()
    }

    override fun seekToNextMediaItem() {
        if (hasNext) PlayerEngine.activeInstance?.next()
    }

    override fun seekToPrevious() {
        if (hasPrevious) PlayerEngine.activeInstance?.previous()
    }

    override fun seekToPreviousMediaItem() {
        if (hasPrevious) PlayerEngine.activeInstance?.previous()
    }

    override fun addListener(listener: Player.Listener) {
        val wrapper = RewritingListener(listener)
        listenerWrappers[listener] = wrapper
        // The session reads getAvailableCommands() on connect; seed
        // the snapshot so the poll only fires on a real flip.
        lastNavState = navState()
        super.addListener(wrapper)
    }

    /**
     * Forwards every callback to [delegate], rewriting only
     * onAvailableCommandsChanged to report this wrapper's command
     * set. Explicit forwarding is required: Kotlin `by` delegation
     * does not forward Java default methods, and Player.Listener is
     * all default methods — a `by` wrapper would silently swallow
     * every session callback. The unstable/deprecated callbacks
     * (audio session id, cue list, timed metadata) are not
     * forwarded; they also arrive via onEvents, which is.
     */
    private inner class RewritingListener(
        private val delegate: Player.Listener,
    ) : Player.Listener {
        override fun onAvailableCommandsChanged(
            availableCommands: Player.Commands,
        ) {
            // Ignore the wrapped player's set; report ours, which
            // includes the queue navigation commands for the
            // current position.
            lastNavState = navState()
            delegate.onAvailableCommandsChanged(getAvailableCommands())
        }

        override fun onEvents(player: Player, events: Player.Events) =
            delegate.onEvents(player, events)

        override fun onTimelineChanged(timeline: Timeline, reason: Int) =
            delegate.onTimelineChanged(timeline, reason)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            delegate.onMediaItemTransition(mediaItem, reason)

        override fun onTracksChanged(tracks: Tracks) =
            delegate.onTracksChanged(tracks)

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onMediaMetadataChanged(mediaMetadata)

        override fun onIsLoadingChanged(isLoading: Boolean) =
            delegate.onIsLoadingChanged(isLoading)

        override fun onIsPlayingChanged(isPlaying: Boolean) =
            delegate.onIsPlayingChanged(isPlaying)

        override fun onPlaybackStateChanged(playbackState: Int) =
            delegate.onPlaybackStateChanged(playbackState)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)

        override fun onPlaybackSuppressionReasonChanged(reason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(reason)

        override fun onPlayerError(error: PlaybackException) =
            delegate.onPlayerError(error)

        override fun onPlayerErrorChanged(error: PlaybackException?) =
            delegate.onPlayerErrorChanged(error)

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)

        override fun onPlaybackParametersChanged(
            playbackParameters: PlaybackParameters,
        ) = delegate.onPlaybackParametersChanged(playbackParameters)

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)

        override fun onMaxSeekToPreviousPositionChanged(
            maxSeekToPreviousPositionMs: Long,
        ) = delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

        override fun onRepeatModeChanged(repeatMode: Int) =
            delegate.onRepeatModeChanged(repeatMode)

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
            delegate.onShuffleModeEnabledChanged(shuffleModeEnabled)

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
            delegate.onAudioAttributesChanged(audioAttributes)

        override fun onVolumeChanged(volume: Float) =
            delegate.onVolumeChanged(volume)

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) =
            delegate.onDeviceInfoChanged(deviceInfo)

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
            delegate.onDeviceVolumeChanged(volume, muted)

        override fun onCues(cueGroup: CueGroup) =
            delegate.onCues(cueGroup)

        override fun onTrackSelectionParametersChanged(
            parameters: TrackSelectionParameters,
        ) = delegate.onTrackSelectionParametersChanged(parameters)

        override fun onVideoSizeChanged(videoSize: VideoSize) =
            delegate.onVideoSizeChanged(videoSize)

        override fun onSurfaceSizeChanged(width: Int, height: Int) =
            delegate.onSurfaceSizeChanged(width, height)

        override fun onRenderedFirstFrame() =
            delegate.onRenderedFirstFrame()
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapper = listenerWrappers.remove(listener) ?: listener
        super.removeListener(wrapper)
    }
}
