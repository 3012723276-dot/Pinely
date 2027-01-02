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
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.yuxinqiao.kumone.MainActivity
import dev.yuxinqiao.kumone.data.plugins.PrivateHostGuard
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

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
        // 自定义 HTTP DataSource 手动跟重定向: DefaultHttpDataSource
        // 内部自动跟跳, 公网 CDN 302 到私有/回环地址时请求已经
        // 发出去了才知道。手动逐跳校验 Location, 私有/回环
        // 直接拒绝不发请求 (初始 URL 同样校验)。
        val httpFactory = DataSource.Factory { GuardedHttpDataSource() }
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
     * Whether manual next/previous would actually do something,
     * mirroring the in-app player buttons exactly: with a
     * non-empty queue both directions always act — previous at
     * the head restarts the track (wraps under loop-all and in
     * shuffle order), next at the tail wraps and replays the
     * whole list, a single track restarts itself, and at a
     * roaming tail next refills the next batch. The old greying
     * (head previous, single-track next, roaming-tail next
     * disabled) contradicted the in-app UI, where the same taps
     * worked.
     */
    private fun navState(): Pair<Boolean, Boolean> {
        val engine = PlayerEngine.activeInstance
            ?: return false to false
        val hasQueue = engine.queue.isNotEmpty()
        return hasQueue to hasQueue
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

/**
 * HTTP data source with manual redirect handling: every hop
 * (initial URL and each Location) is checked against
 * [PrivateHostGuard] BEFORE the request is sent, so a public
 * stream URL cannot bounce ExoPlayer into a private/loopback
 * address. Cross-protocol http<->https redirects stay allowed
 * (music CDNs do that; cleartext itself is blocked by the
 * network security config for the initial load path).
 *
 * Residual: DNS rebinding — a public hostname resolving to a
 * private address is not caught (same limit as the resolver-side
 * guard); that needs resolve-then-pin, which HttpURLConnection
 * cannot do.
 */
private class GuardedHttpDataSource : BaseDataSource(true) {

    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var currentUri: android.net.Uri? = null
    private var remaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        var url = dataSpec.uri.toString()
        var method = when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_POST -> "POST"
            DataSpec.HTTP_METHOD_HEAD -> "HEAD"
            else -> "GET"
        }
        var hops = 0
        while (true) {
            if (PrivateHostGuard.isPrivateUrl(url)) {
                throw IOException("拒绝私有/回环播放地址")
            }
            val conn = (URL(url).openConnection() as HttpURLConnection)
                .apply {
                    instanceFollowRedirects = false
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    requestMethod = method
                    setRequestProperty("User-Agent", USER_AGENT)
                    // Length accounting below assumes identity
                    // encoding; transparent gzip would break it.
                    setRequestProperty("Accept-Encoding", "identity")
                    dataSpec.httpRequestHeaders.forEach { (name, value) ->
                        setRequestProperty(name, value)
                    }
                    if (dataSpec.position > 0 || dataSpec.length >= 0) {
                        val end = if (dataSpec.length >= 0) {
                            (dataSpec.position + dataSpec.length - 1)
                                .toString()
                        } else {
                            ""
                        }
                        setRequestProperty(
                            "Range",
                            "bytes=${dataSpec.position}-$end",
                        )
                    }
                    val body = dataSpec.httpBody
                    if (body != null && method == "POST") {
                        doOutput = true
                        outputStream.use { it.write(body) }
                    }
                }
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || ++hops > MAX_REDIRECTS) {
                    throw IOException("播放地址重定向异常（HTTP $code）")
                }
                // Resolve relative Locations against the current URL;
                // the loop head re-checks the target for private
                // hosts before any request goes out.
                url = URL(URL(url), location).toString()
                if (code == 303) method = "GET"
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IOException("播放地址请求失败（HTTP $code）")
            }
            connection = conn
            currentUri = android.net.Uri.parse(url)
            val stream = conn.inputStream
            input = stream
            remaining = when {
                dataSpec.length >= 0 -> dataSpec.length
                conn.contentLengthLong >= 0 -> conn.contentLengthLong
                else -> C.LENGTH_UNSET.toLong()
            }
            // Server ignored Range and sent the whole file: skip
            // to the requested position instead of feeding the
            // extractor bytes from the wrong offset.
            if (code == 200 && dataSpec.position > 0) {
                var toSkip = dataSpec.position
                val buffer = ByteArray(16 * 1024)
                while (toSkip > 0) {
                    val read = stream.read(
                        buffer, 0,
                        minOf(buffer.size.toLong(), toSkip).toInt(),
                    )
                    if (read < 0) break
                    toSkip -= read
                }
                if (remaining != C.LENGTH_UNSET.toLong()) {
                    remaining = (remaining - dataSpec.position)
                        .coerceAtLeast(0L)
                }
            }
            opened = true
            transferStarted(dataSpec)
            return remaining
        }
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: return C.RESULT_END_OF_INPUT
        val toRead = if (remaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), remaining).toInt()
        }
        val read = stream.read(buffer, offset, toRead)
        if (read < 0) return C.RESULT_END_OF_INPUT
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): android.net.Uri? = currentUri

    override fun close() {
        try {
            input?.close()
        } catch (_: Exception) {
            // Closing a dead stream must not mask playback errors.
        }
        input = null
        connection?.disconnect()
        connection = null
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"
        const val MAX_REDIRECTS = 10
        val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
    }
}
