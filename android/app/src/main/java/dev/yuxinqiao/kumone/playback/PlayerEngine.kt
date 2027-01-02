package dev.yuxinqiao.kumone.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.yuxinqiao.kumone.data.AppSettings
import dev.yuxinqiao.kumone.data.LyricLine
import dev.yuxinqiao.kumone.data.NeteaseRepository
import dev.yuxinqiao.kumone.data.PlatformClients
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import dev.yuxinqiao.kumone.data.plugins.AudioSourceScheduler
import dev.yuxinqiao.kumone.data.plugins.PreviewDetector
import dev.yuxinqiao.kumone.data.plugins.StreamProbe
import dev.yuxinqiao.kumone.data.soda.SodaAudioDecryptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class RepeatMode { OFF, ALL, ONE }

/**
 * Pinely Android playback engine (Beta1).
 *
 * The queue lives here, not in ExoPlayer: tracks are resolved to a playable
 * URL one at a time through [resolver] right before playback, so grey /
 * no-VIP tracks can walk the audio-source order inside the resolver and
 * throw when nothing can play the full track. A resolver failure skips to
 * the next track (capped, see [MAX_CONSECUTIVE_FAILURES]).
 *
 * All exposed properties are backed by Compose snapshot state; reading them
 * in a composable subscribes to changes.
 *
 * Note on Dispatchers.Main: only kotlinx-coroutines-core is declared
 * explicitly, but the Android main dispatcher implementation
 * (kotlinx-coroutines-android) arrives transitively via activity-compose /
 * lifecycle, the same way rememberCoroutineScope already works in this app.
 * No new dependency is added for it.
 */
class PlayerEngine(context: Context) {

    private val appContext: Context = context.applicationContext

    // Own scope for next/previous/auto-advance resolving; never GlobalScope.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var queueState by mutableStateOf<List<Track>>(emptyList())
    private var currentIndexState by mutableStateOf(-1)
    private var isPlayingState by mutableStateOf(false)
    private var positionMsState by mutableStateOf(0L)
    private var durationMsState by mutableStateOf(0L)
    private var repeatModeState by mutableStateOf(RepeatMode.OFF)
    private var shuffleState by mutableStateOf(false)

    // 漫游队列标记 (iOS isFMMode): true only while the current queue came
    // from 开始漫游. The roaming page must key off this, never off "some
    // track is playing" — a normal song used to make it claim 正在漫游.
    private var isRoamingModeState by mutableStateOf(false)

    // 音源匹配中： true while a track is being resolved (original platform
    // first, then the grey-track source walk / a manual plugin switch).
    // The player page shows its matching capsule off this state.
    private var resolvingState by mutableStateOf(false)
    private var resolvingSourceNameState by mutableStateOf<String?>(null)
    private var currentSourceNameState by mutableStateOf<String?>(null)

    val queue: List<Track> get() = queueState
    val currentIndex: Int get() = currentIndexState
    val currentTrack: Track? get() = queueState.getOrNull(currentIndexState)
    val isPlaying: Boolean get() = isPlayingState
    val positionMs: Long get() = positionMsState
    val durationMs: Long get() = durationMsState
    val repeatMode: RepeatMode get() = repeatModeState
    val shuffle: Boolean get() = shuffleState

    /** True only while the current queue is a roaming （漫游） queue. */
    val isRoamingMode: Boolean get() = isRoamingModeState

    /** True while the current track's stream is being matched/resolved. */
    val isResolving: Boolean get() = resolvingState

    /** Source currently being tried, when the resolver reported one. */
    val resolvingSourceName: String? get() = resolvingSourceNameState

    /** Source serving the current track, when known (manual switch). */
    val currentSourceName: String? get() = currentSourceNameState

    /**
     * Resolves a track to a full-track playable URL. Throw to skip the track.
     * Invoked on Dispatchers.IO; implementations may still switch dispatchers.
     * The second argument is the foreground play generation when the user is
     * waiting on this resolve, or null for a background next-track prefetch.
     * Matching UI （音源匹配中 capsule / 已切换到X banner / current-source
     * reporting) must only fire for a non-null generation: a prefetch walking
     * the grey sources for the NEXT song used to light the capsule up over
     * the song already playing and nothing ever cleared it.
     *
     * The third argument is the set of stream URLs already proven bad
     * for this track in the player (bad-stream same-track retry): the
     * resolver must not hand any of them back — it re-resolves the
     * original platform for a fresh URL and, if that is the same dead
     * one, walks the 查看音源 order excluding it. Empty on first play
     * and on prefetch.
     */
    var resolver: (suspend (Track, Int?, Set<String>) -> String)? = null

    /** Called on the main thread each time a track actually starts. */
    var onTrackStarted: ((Track) -> Unit)? = null

    /**
     * Called on the main thread when a play session ends (track
     * finished, user skipped, queue replaced): the track and the
     * ACTUAL seconds listened. This is what QQ/Soda duration+count
     * reporting settles on — without it reportPlayFinish never ran
     * and QQ counts/duration never moved.
     */
    var onTrackFinished: ((Track, Int, Boolean) -> Unit)? = null

    /**
     * Called on the main thread when a roaming queue reaches its end
     * with nowhere to advance (last track ended or failed), so roaming
     * can fetch and play the next batch. Ordinary queues wrap to the
     * first track and replay instead of exhausting. Check
     * [isRoamingMode] before refilling.
     */
    var onQueueExhausted: (() -> Unit)? = null

    // Listened-time accounting for the current session: accumulate
    // wall-clock only while actually playing (poll ticks), so pauses
    // and buffering do not inflate reported duration.
    private var sessionTrack: Track? = null
    private var sessionListenedMs = 0L
    private var sessionLastTickMs = 0L

    private fun beginSession(track: Track) {
        sessionTrack = track
        sessionListenedMs = 0L
        sessionLastTickMs = System.currentTimeMillis()
    }

    /** [finished] is true only when the track played to its end;
     *  a user skip settles with false so reporters never claim a
     *  finish that did not happen (iOS v0.1.9 Soda reporting). */
    private fun settleSession(finished: Boolean = false) {
        val track = sessionTrack ?: return
        sessionTrack = null
        val seconds = (sessionListenedMs / 1000L).toInt()
        sessionListenedMs = 0L
        if (seconds > 0) onTrackFinished?.invoke(track, seconds, finished)
    }

    // Shuffle history (iOS v0.1.8): indices actually played, oldest
    // first. Previous in shuffle pops this instead of drawing a
    // random track, so one tap returns to the song just heard.
    private val playHistory = ArrayDeque<Int>()
    private var lastPlayedIndex = -1

    /** Called on the main thread with a user-facing error message. */
    var onError: ((String) -> Unit)? = null

    private var controller: MediaController? = null

    // ---- 锁屏歌词 (lock-screen lyrics) ----
    // The switch is read straight from the settings prefs on every poll,
    // so toggling it in 设置 takes effect immediately even while the
    // player page is closed. Lyrics arrive via [updateLyrics] from the
    // player page; if nobody supplied them shortly after a track starts,
    // the engine fetches original-platform lyrics itself (same clients
    // the UI uses) so the lock screen works without opening the page.
    private val settingsPrefs = appContext.getSharedPreferences(
        AppSettings.PREFS_NAME,
        Context.MODE_PRIVATE,
    )
    private var lyricsLines: List<LyricLine> = emptyList()
    private var lyricsTrackKey: String? = null

    // Signature of the metadata last pushed to the session, so the poll
    // only rewrites the media item when the visible line actually changes.
    private var pushedMetadataSignature: String? = null

    private val lyricsClients by lazy {
        PlatformClients.create(appContext, NeteaseRepository(appContext))
    }

    // Bumped on every new play request so a slow resolver result for a track
    // the user already skipped past is discarded instead of hijacking playback.
    private var playGeneration = 0

    // The one foreground playAt job. A new play request cancels the
    // previous job instead of only discarding its result via the
    // generation counter: generation alone left every superseded
    // resolve chain running to completion in the background
    // (2026-12-27 log: 《你在 不在》 resolved 9 times concurrently,
    // each walking all five grey sources and hammering Soda/QQ).
    private var playJob: Job? = null

    // True only while playAt is awaiting a foreground resolve. STATE_READY
    // clears any stuck matching state, but not while a manual source switch
    // is still resolving over the currently-playing stream.
    @Volatile
    private var foregroundResolveInFlight = false

    /** Next-track stream prefetched while the current song plays, so
     *  切歌 does not wait on resolve/matching. Keyed by track key,
     *  valid 10 minutes (stream URLs expire). */
    private val prefetchedUrls =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
    // Prefetch failure cooldown + in-flight set. Without these, a
    // next track whose resolve chain is dead (e.g. Soda track_v2
    // signing gate) was re-resolved in full on every track start,
    // and overlapping prefetchNext calls launched duplicate chains
    // for the same track. Foreground play still retries at once;
    // only the background prefetch backs off.
    private val prefetchFailedAtMs =
        java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val prefetchInFlightKeys =
        java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<String, Boolean>(),
        )
    // In-flight prefetch resolves by track key, so a foreground play
    // of the same track JOINS the prefetch instead of starting a
    // second full source walk that queues behind the first on each
    // plugin's session mutex (both then timed out against the
    // scheduler budget and the track was skipped as unmatchable).
    private val prefetchJobs =
        java.util.concurrent.ConcurrentHashMap<String, Deferred<String>>()
    @Volatile
    var isPrefetching: Boolean = false
        private set

    private var consecutiveFailures = 0

    // Bad-stream same-track retry state: the URL currently loaded in
    // the player, how many stream retries this track start has used,
    // and the URLs proven bad for it. A player error used to skip
    // straight to the next track even when another source could play
    // this one, and the scheduler/prefetch caches then resurrected
    // the same dead URL on the next play.
    private var currentStreamUrl: String? = null
    private var streamRetryCount = 0
    private var badStreamUrls: Set<String> = emptySet()
    // Decrypted Soda cache file currently loaded, protected from
    // pruneCache eviction while it is the playing stream.
    private var protectedCachePath: String? = null

    // Buffering-stall detection: when the player entered STATE_BUFFERING
    // and whether this episode already produced its one warn.
    private var bufferingSinceMs = 0L
    private var bufferingStallLogged = false
    private var bufferingRecovered = false
    private var suppressHistoryPush = false

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncPlayingState()
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            // Audio-focus suppression used to look like silent
            // "playing" in the UI; log it and resync state.
            if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                RunLog.warn("player", "播放被系统压制（音频焦点），reason=$reason")
            }
            syncPlayingState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncPlayingState()
            when (playbackState) {
                Player.STATE_READY -> {
                    // Playback actually started: matching UI must be gone.
                    if (!foregroundResolveInFlight) clearMatching()
                    consecutiveFailures = 0
                    bufferingSinceMs = 0L
                    bufferingStallLogged = false
                    bufferingRecovered = false
                    syncPositionAndDuration()
                }
                Player.STATE_BUFFERING -> {
                    if (bufferingSinceMs == 0L) {
                        bufferingSinceMs = System.currentTimeMillis()
                        bufferingStallLogged = false
                    }
                }
                Player.STATE_ENDED -> {
                    bufferingSinceMs = 0L
                    onTrackEnded()
                }
                Player.STATE_IDLE -> bufferingSinceMs = 0L
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val index = currentIndexState
            if (index < 0) return
            val trackKey = currentTrack?.key
            val generation = playGeneration
            val positionAtError = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
            // The stream itself died (403/expired URL, network, decoder):
            // record code + cause before handleFailure logs the skip.
            // Never the URL — it carries signed query parameters.
            RunLog.error(
                "player",
                "播放器错误（code=${error.errorCode}）：《${currentTrack?.title}》",
                error.cause ?: error,
            )
            scope.launch {
                // Ignore a stale error if the user already moved to another track.
                if (index != currentIndexState || trackKey != currentTrack?.key ||
                    generation != playGeneration
                ) {
                    return@launch
                }
                // Bad stream: invalidate every cache that could hand
                // this URL back, then retry THIS track once through
                // another source before giving up and skipping. A
                // mid-song network death resumes near the position.
                invalidateStreamCaches(trackKey)
                if (streamRetryCount < MAX_STREAM_RETRIES) {
                    streamRetryCount++
                    currentStreamUrl?.let { badStreamUrls = badStreamUrls + it }
                    RunLog.warn(
                        "player",
                        "坏流同曲换源重试（第 $streamRetryCount 次）：《${currentTrack?.title}》",
                    )
                    playAt(
                        index,
                        isStreamRetry = true,
                        resumePositionMs = positionAtError,
                    )
                } else {
                    handleFailure(index, "播放失败：${error.message ?: "未知错误"}")
                }
            }
        }
    }

    // Type is inferred (ListenableFuture<MediaController>) to avoid naming a
    // Guava type that is only a transitive dependency of media3-session.
    private val controllerFuture = MediaController.Builder(
        appContext,
        SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java)),
    ).buildAsync()

    init {
        activeInstance = this
        controllerFuture.addListener(
            {
                runCatching { controllerFuture.get() }
                    .onSuccess { connected ->
                        controller = connected
                        connected.addListener(playerListener)
                        syncPlayingState()
                        syncPositionAndDuration()
                    }
                    .onFailure { error ->
                        RunLog.error("player", "播放服务连接失败", error)
                        onError?.invoke("播放服务连接失败：${error.message ?: "未知错误"}")
                    }
            },
            ContextCompat.getMainExecutor(appContext),
        )
        startPositionPolling()
    }

    /**
     * Replaces the queue and starts playing at [index]. Suspends until the
     * track has been resolved and handed to the player (or skipped on
     * failure). If the MediaController has not connected yet, waits for the
     * connection instead of crashing; gives up with [onError] on timeout.
     */
    suspend fun playQueue(
        tracks: List<Track>,
        index: Int,
        isRoamingMode: Boolean = false,
    ) {
        if (tracks.isEmpty()) {
            RunLog.warn("player", "播放队列为空，无法播放")
            onError?.invoke("播放队列为空")
            return
        }
        withContext(Dispatchers.Main) {
            // Any ordinary queue ends roaming (iOS play() clears
            // isFMMode); only 开始漫游 passes isRoamingMode = true.
            isRoamingModeState = isRoamingMode
            if (isRoamingMode) {
                // iOS startFM: roaming never shuffles or repeats.
                shuffleState = false
                repeatModeState = RepeatMode.OFF
            }
            queueState = tracks
            playHistory.clear()
            lastPlayedIndex = -1
            consecutiveFailures = 0
            playAt(index.coerceIn(tracks.indices))
        }
    }

    /**
     * Search tap: insert into the current queue (right after the
     * current track) and play now, instead of replacing the queue
     * with the search result list. Already-queued tracks jump.
     */
    suspend fun playInsertedIntoCurrentQueue(track: Track) {
        withContext(Dispatchers.Main) {
            // A search pick is not a roaming track, even when it lands
            // inside a roaming queue (iOS clears isFMMode here too).
            isRoamingModeState = false
            consecutiveFailures = 0
            if (queueState.isEmpty() || currentIndexState !in queueState.indices) {
                playHistory.clear()
                lastPlayedIndex = -1
                queueState = listOf(track)
                playAt(0)
                return@withContext
            }
            val existing = queueState.indexOfFirst { it.key == track.key }
            if (existing >= 0) {
                playAt(existing)
                return@withContext
            }
            val insertAt = (currentIndexState + 1).coerceAtMost(queueState.size)
            for (i in playHistory.indices) {
                if (playHistory[i] >= insertAt) playHistory[i] = playHistory[i] + 1
            }
            if (lastPlayedIndex >= insertAt) lastPlayedIndex += 1
            queueState = queueState.toMutableList().apply { add(insertAt, track) }
            playAt(insertAt)
        }
    }

    fun toggle() {
        val player = controller
        if (player == null) {
            RunLog.logThrottled(
                RunLog.Level.WARN, "player", "toggle-no-controller",
                "播放服务未连接，播放/暂停被忽略",
            )
            onError?.invoke("播放服务连接中，请稍后再试")
            return
        }
        if (queueState.isEmpty()) return
        if (currentIndexState !in queueState.indices) {
            scope.launch { playAt(0) }
            return
        }
        if (player.playbackState == Player.STATE_IDLE) {
            // Nothing loaded (e.g. earlier resolve failed): retry current track.
            consecutiveFailures = 0
            scope.launch { playAt(currentIndexState) }
            return
        }
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
            player.pause()
            isPlayingState = false
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0L)
                positionMsState = 0L
                currentTrack?.let { beginSession(it); onTrackStarted?.invoke(it) }
            }
            player.play()
            isPlayingState = true
        }
    }

    fun next() {
        if (queueState.isEmpty()) return
        val target = nextIndex() ?: return
        consecutiveFailures = 0
        scope.launch { playAt(target) }
    }

    fun previous() {
        if (queueState.isEmpty()) return
        // One tap always goes to the previous track, however far into
        // the current one playback is — never restart-then-require-a-
        // second-tap (matches iOS).
        val target = when {
            shuffleState && playHistory.isNotEmpty() ->
                playHistory.removeLast().coerceIn(queueState.indices)
            shuffleState && queueState.size > 1 -> randomIndexExcept(currentIndexState)
            currentIndexState > 0 -> currentIndexState - 1
            repeatModeState == RepeatMode.ALL && queueState.isNotEmpty() ->
                queueState.lastIndex
            else -> 0
        }
        consecutiveFailures = 0
        // Going back must not push the track we leave, or repeated
        // Previous ping-pongs instead of walking the history.
        suppressHistoryPush = true
        scope.launch { playAt(target) }
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceAtLeast(0L)
        controller?.seekTo(target)
        positionMsState = target
        refreshLockScreenLyrics()
    }

    fun cycleRepeatMode() {
        repeatModeState = when (repeatModeState) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    }

    fun toggleShuffle() {
        shuffleState = !shuffleState
    }

    /**
     * Hands the engine the current track's lyrics for 锁屏歌词. The player
     * page calls this whenever its lyrics change; lines for a track that
     * is no longer current are ignored. Passing an empty list for the
     * current track withdraws the lock-screen line (artist name returns).
     */
    fun updateLyrics(trackKey: String, lines: List<LyricLine>) {
        if (currentTrack?.key != trackKey) return
        // 横竖屏/重建后 UI 歌词状态先是空的，别拿空列表把引擎里
        // 已加载好的歌词冲掉（冲掉后竖屏回来也只剩暂无歌词）。
        if (lines.isEmpty() && lyricsTrackKey == trackKey && lyricsLines.isNotEmpty()) return
        lyricsTrackKey = trackKey
        lyricsLines = lines
        refreshLockScreenLyrics()
    }

    /** Process-level lyrics cache: survives Activity recreation. */
    fun cachedLyrics(trackKey: String): List<LyricLine> =
        if (lyricsTrackKey == trackKey) lyricsLines else emptyList()

    /**
     * Resolver-side progress report for the 音源匹配中 UI: call with the
     * source name each time the grey-track walk tries a source (the
     * scheduler's `onSourceSwitch`), and with null when it settles.
     * [isResolving] itself is owned by the engine around the resolver.
     */
    fun notifySourceMatching(sourceName: String?, generation: Int) {
        // Stale resolves (user already skipped) and prefetches (which never
        // call this) must not touch the current track's matching UI.
        if (generation != playGeneration) return
        if (sourceName == null) {
            clearMatching()
        } else {
            resolvingSourceNameState = sourceName
            resolvingState = true
        }
    }

    private fun clearMatching() {
        resolvingState = false
        resolvingSourceNameState = null
    }

    /** Records which source ended up serving the current track. */
    fun reportCurrentSource(sourceName: String?) {
        currentSourceNameState = sourceName
    }

    /**
     * Manual source switch （播放页更多菜单 → 插件音源）: re-resolves the
     * current track through [forcedResolver] only and restarts it from
     * that stream. The queue and current index are untouched. If the
     * forced source cannot serve the track, the song that was playing
     * keeps playing and [onError] reports it — a manual switch never
     * skips to the next track.
     */
    fun replayCurrentWith(
        sourceName: String,
        forcedResolver: suspend (Track) -> String,
    ) {
        val index = currentIndexState
        if (index !in queueState.indices) {
            RunLog.warn("player", "手动切换音源失败：当前没有正在播放的歌曲")
            onError?.invoke("当前没有正在播放的歌曲")
            return
        }
        scope.launch {
            playAt(index, forcedSourceName = sourceName, forcedResolver = forcedResolver)
        }
    }

    /** Evicts [trackKey] from the prefetch + scheduler match caches
     *  after the player proves its stream bad, so neither cache can
     *  resurrect the dead URL on retry / next play. */
    private fun invalidateStreamCaches(trackKey: String?) {
        if (trackKey == null) return
        prefetchedUrls.remove(trackKey)
        AudioSourceScheduler.invalidate(trackKey)
    }

    /** Protects a decrypted Soda cache file from prune eviction
     *  while it is loaded; releases the previous one. */
    private fun protectStreamFile(url: String) {
        // File.toURI() is file:/path, Uri.fromFile is file:///path:
        // parse the scheme properly instead of prefix-matching.
        val path = url.takeIf { it.startsWith("file:", ignoreCase = true) }
            ?.let { runCatching { Uri.parse(it).path }.getOrNull() }
            ?.takeIf { it.contains("PinelySodaDecrypted") }
        if (path == protectedCachePath) return
        protectedCachePath?.let { SodaAudioDecryptor.releasePath(it) }
        protectedCachePath = path
        path?.let { SodaAudioDecryptor.protectPath(it) }
    }

    /** Releases the controller connection and cancels internal work.
     *  Not part of the UI contract; call from DisposableEffect if convenient. */
    fun release() {
        if (activeInstance === this) activeInstance = null
        protectedCachePath?.let { SodaAudioDecryptor.releasePath(it) }
        protectedCachePath = null
        playGeneration++
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
        controllerFuture.cancel(true)
        scope.cancel()
    }

    // ---- internals (all called on the main thread) ----

    /**
     * Single-flight entry: cancels the previous foreground resolve
     * chain before starting this one. Callers still suspend until
     * this request settles (or is superseded, in which case join
     * returns and the newer request owns playback). The failure
     * skip inside [playAtInternal] recurses through here on the
     * same job and must not cancel itself.
     */
    private suspend fun playAt(
        index: Int,
        forcedSourceName: String? = null,
        forcedResolver: (suspend (Track) -> String)? = null,
        isStreamRetry: Boolean = false,
        resumePositionMs: Long = 0L,
    ) {
        if (currentCoroutineContext()[Job] === playJob) {
            playAtInternal(
                index, forcedSourceName, forcedResolver,
                isStreamRetry, resumePositionMs,
            )
            return
        }
        playJob?.cancel()
        val job = scope.launch {
            playAtInternal(
                index, forcedSourceName, forcedResolver,
                isStreamRetry, resumePositionMs,
            )
        }
        playJob = job
        job.join()
    }

    private suspend fun playAtInternal(
        index: Int,
        forcedSourceName: String? = null,
        forcedResolver: (suspend (Track) -> String)? = null,
        isStreamRetry: Boolean = false,
        resumePositionMs: Long = 0L,
    ) {
        val track = queueState.getOrNull(index) ?: return
        val generation = ++playGeneration
        val forced = forcedResolver != null
        currentIndexState = index
        if (!forced && !isStreamRetry) {
            streamRetryCount = 0
            badStreamUrls = emptySet()
            currentStreamUrl = null
        }
        if (!forced) {
            // Switching away ends the previous session: settle its
            // listened seconds for platform reporting first. A
            // bad-stream retry is the same session continuing on a
            // new source — settling + re-reporting start would
            // double-count the play.
            if (!isStreamRetry) settleSession()
            // A manual source switch keeps the old stream (and its
            // position) until the new one is ready, so a failed switch
            // does not interrupt the song.
            positionMsState = 0L
            durationMsState = track.durationMs
            currentSourceNameState = null
            if (lyricsTrackKey != track.key) {
                lyricsTrackKey = null
                lyricsLines = emptyList()
            }
            pushedMetadataSignature = null
            // 切歌立即停旧声：新歌解析/匹配期间上一首不能继续唱。
            controller?.let { player ->
                player.pause()
                player.stop()
                player.clearMediaItems()
            }
            isPlayingState = false
        }

        if (forced) {
            RunLog.info(
                "player",
                "手动切换音源解析（${forcedSourceName ?: "未知音源"}）：《${track.title}》",
            )
        } else {
            RunLog.info(
                "player",
                "开始解析播放地址：《${track.title}》- ${track.artists}" +
                    "（${track.platform.displayName}，队列 ${index + 1}/${queueState.size}）",
            )
        }
        val resolve = resolver
        if (resolve == null && forcedResolver == null) {
            clearMatching()
            RunLog.error("player", "音源未就绪，无法播放《${track.title}》")
            isPlayingState = false
            onError?.invoke("音源未就绪，无法播放《${track.title}》")
            return
        }

        resolvingState = true
        resolvingSourceNameState = forcedSourceName
        foregroundResolveInFlight = true
        val resolveStartMs = System.currentTimeMillis()
        var fromPrefetch = false
        val url = try {
            val cached = if (forced || isStreamRetry) {
                // A stream retry must never replay the prefetched URL
                // that just died in the player.
                if (isStreamRetry) prefetchedUrls.remove(track.key)
                null
            } else {
                prefetchedUrls.remove(track.key)
                    ?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000L }
                    ?.second
                    ?.takeIf { it !in badStreamUrls }
            }
            if (cached != null) fromPrefetch = true
            // A foreground resolve outranks background prefetches of
            // OTHER tracks: cancel them so they stop holding plugin
            // session mutexes this resolve is about to queue on.
            if (!forced) {
                prefetchJobs.entries
                    .filter { it.key != track.key }
                    .forEach { it.value.cancel() }
            }
            // Join an in-flight prefetch of this very track (single
            // flight) instead of duplicating the whole source walk;
            // only if it fails does the foreground walk its own.
            val joined = if (cached == null && !forced) {
                prefetchJobs[track.key]?.let { job ->
                    try {
                        job.await().also { fromPrefetch = true }
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        null
                    } catch (e: Exception) {
                        null
                    }
                }
            } else {
                null
            }
            cached ?: joined ?: withContext(Dispatchers.IO) {
                if (forcedResolver != null) forcedResolver(track)
                else resolve!!(track, generation, badStreamUrls)
            }
        } catch (e: CancellationException) {
            if (generation == playGeneration) {
                foregroundResolveInFlight = false
                clearMatching()
            }
            throw e
        } catch (e: Exception) {
            if (generation == playGeneration) {
                foregroundResolveInFlight = false
                clearMatching()
                if (forced) {
                    RunLog.warn(
                        "player",
                        "手动切换音源失败（${forcedSourceName ?: "未知音源"}）：" +
                            "《${track.title}》，继续用原来的音源" +
                            "（耗时 ${System.currentTimeMillis() - resolveStartMs}ms）",
                        e,
                    )
                    onError?.invoke(
                        "${forcedSourceName ?: "这个音源"}没能播这首歌，还在用原来的音源",
                    )
                } else {
                    handleFailure(
                        index,
                        "《${track.title}》播放失败：${e.message ?: "无可用音源"}",
                    )
                }
            }
            return
        }
        if (generation != playGeneration) return
        // Preview guard, last line: an http(s) URL carrying trial
        // markers never reaches the player, whatever leg produced it
        // (original platform, manual plugin switch, prefetch). A
        // forced switch keeps the old stream; a normal play retries
        // this track excluding the preview, then skips.
        val isHttpUrl = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        if (isHttpUrl && (PreviewDetector.isPreviewUrl(url) || url in badStreamUrls)) {
            foregroundResolveInFlight = false
            clearMatching()
            RunLog.warn("player", "解析结果为试听/坏流链接，拒绝播放：《${track.title}》")
            when {
                forced -> onError?.invoke(
                    "${forcedSourceName ?: "这个音源"}返回了试听链接，还在用原来的音源",
                )
                streamRetryCount < MAX_STREAM_RETRIES -> {
                    streamRetryCount++
                    badStreamUrls = badStreamUrls + url
                    invalidateStreamCaches(track.key)
                    playAt(index, isStreamRetry = true, resumePositionMs = resumePositionMs)
                }
                else -> handleFailure(index, "《${track.title}》只有试听片段，已跳过")
            }
            return
        }
        // Manual plugin switch used to hand its URL straight to the
        // player with no probe at all: a clean-looking preview from
        // the picked plugin played. Probe it like the scheduler does;
        // anything but VALIDATED keeps the current stream playing.
        if (forced && isHttpUrl) {
            val probe = withTimeoutOrNull(FORCED_PROBE_TIMEOUT_MS) {
                StreamProbe.probe(url, track.durationMs)
            }
            if (generation != playGeneration) return
            if (probe?.verdict != StreamProbe.Verdict.VALIDATED) {
                foregroundResolveInFlight = false
                clearMatching()
                RunLog.warn(
                    "player",
                    "手动切换音源未通过整曲验证（${probe?.reason ?: "探测超时"}），" +
                        "继续用原来的音源：《${track.title}》",
                )
                onError?.invoke(
                    "${forcedSourceName ?: "这个音源"}没能验证整曲，还在用原来的音源",
                )
                return
            }
        }
        foregroundResolveInFlight = false
        clearMatching()
        RunLog.info(
            "player",
            "播放地址解析成功：《${track.title}》" +
                (if (fromPrefetch) "（预取命中）" else "") +
                "，耗时 ${System.currentTimeMillis() - resolveStartMs}ms",
        )

        val player = awaitController()
        if (generation != playGeneration) return
        if (player == null) {
            RunLog.error("player", "播放服务连接超时：《${track.title}》未开始播放")
            isPlayingState = false
            onError?.invoke("播放服务连接超时，请重试")
            return
        }

        val item = MediaItem.Builder()
            .setMediaId(track.key)
            .setUri(url)
            .setMediaMetadata(buildMetadata(track, lyricLine = null))
            .build()

        clearMatching()
        currentStreamUrl = url
        protectStreamFile(url)
        player.setMediaItem(item)
        player.prepare()
        // Bad-stream retry after a mid-song death resumes where the
        // old stream died instead of restarting the song.
        if (resumePositionMs > 5_000L &&
            (track.durationMs <= 0L || resumePositionMs < track.durationMs - 3_000L)
        ) {
            player.seekTo(resumePositionMs)
        }
        player.play()
        isPlayingState = true
        positionMsState = if (resumePositionMs > 5_000L) resumePositionMs else 0L
        durationMsState = track.durationMs
        pushedMetadataSignature = metadataSignature(track, lyricLine = null)
        if (forced) {
            currentSourceNameState = forcedSourceName
            // The new stream gets its own bad-stream retry budget.
            streamRetryCount = 0
            badStreamUrls = emptySet()
        }
        if (!forced && !isStreamRetry) {
            if (!suppressHistoryPush &&
                lastPlayedIndex in queueState.indices && lastPlayedIndex != index
            ) {
                playHistory.addLast(lastPlayedIndex)
                while (playHistory.size > 200) playHistory.removeFirst()
            }
            suppressHistoryPush = false
            lastPlayedIndex = index
            beginSession(track)
        }
        if (!forced && !isStreamRetry) onTrackStarted?.invoke(track)
        prefetchNext(index)
        scheduleLockScreenLyricsFetch(track)
        refreshLockScreenLyrics()
    }

    private fun prefetchNext(currentIndex: Int) {
        val resolve = resolver ?: return
        val next = nextIndex() ?: return
        if (next == currentIndex) return
        val track = queueState.getOrNull(next) ?: return
        if (prefetchedUrls.containsKey(track.key)) return
        val failedAt = prefetchFailedAtMs[track.key] ?: 0L
        if (System.currentTimeMillis() - failedAt < PREFETCH_FAILURE_COOLDOWN_MS) {
            return
        }
        if (!prefetchInFlightKeys.add(track.key)) return
        isPrefetching = true
        val job = scope.async {
            try {
                // null generation = background prefetch: no matching UI.
                val url = withContext(Dispatchers.IO) { resolve(track, null, emptySet()) }
                prefetchedUrls[track.key] = System.currentTimeMillis() to url
                prefetchFailedAtMs.remove(track.key)
                url
            } catch (e: CancellationException) {
                // Superseded by a foreground resolve of another track:
                // not a failure, no cooldown — the next track start
                // may prefetch this again.
                throw e
            } catch (e: Exception) {
                prefetchFailedAtMs[track.key] = System.currentTimeMillis()
                // Prefetch failure stays off-screen (the real play
                // retries and logs then), but it belongs in the log:
                // it is often the first sign a source chain is dead.
                RunLog.logThrottled(
                    RunLog.Level.WARN, "player", "prefetch",
                    "下一首预取解析失败：《${track.title}》，切歌时重试", e,
                )
                throw e
            } finally {
                // Jobs map first: a successor prefetch can only start
                // after the in-flight key is released, and it must not
                // have its registration removed by this finally.
                prefetchJobs.remove(track.key)
                prefetchInFlightKeys.remove(track.key)
                isPrefetching = prefetchInFlightKeys.isNotEmpty()
            }
        }
        prefetchJobs[track.key] = job
    }

    // ---- 锁屏歌词 metadata ----

    private fun lockScreenLyricsEnabled(): Boolean = settingsPrefs.getBoolean(
        AppSettings.KEY_LOCK_SCREEN_LYRICS,
        true,
    )

    private fun metadataSignature(track: Track, lyricLine: String?): String =
        "${track.key}|${lyricLine.orEmpty()}"

    /**
     * Session metadata for [track]. With 锁屏歌词 on and a current line,
     * the title carries 「歌名 — 歌手」 and the artist/subtitle slots carry
     * the lyric line (the Android media notification's second line is the
     * artist, same trick iOS uses on the lock-screen card); otherwise the
     * plain title / artist pair. Album and artwork always ride along.
     */
    private fun buildMetadata(track: Track, lyricLine: String?): MediaMetadata =
        MediaMetadata.Builder()
            .setTitle(
                if (lyricLine != null && track.artists.isNotBlank()) {
                    "${track.title} — ${track.artists}"
                } else {
                    track.title
                },
            )
            .setArtist(lyricLine ?: track.artists)
            .apply {
                if (lyricLine != null) {
                    setSubtitle(lyricLine)
                    setDescription(lyricLine)
                }
                if (track.album.isNotBlank()) setAlbumTitle(track.album)
                track.coverUrl?.takeIf { it.isNotBlank() }?.let {
                    setArtworkUri(Uri.parse(it))
                }
            }
            .build()

    /**
     * Pushes the current lyric line (or, when the switch is off / no line
     * is active, the artist name) into the MediaSession metadata.
     * Signature-gated: called from the 250 ms poll, it only rewrites the
     * media item when the visible line actually changes. Replacing the
     * item with the same URI keeps playback position (media3 reuses the
     * source); the position is also re-asserted if it visibly drifted.
     */
    private fun refreshLockScreenLyrics() {
        val player = controller ?: return
        val track = currentTrack ?: return
        if (player.currentMediaItem?.mediaId != track.key) return
        val lyricLine = if (lockScreenLyricsEnabled() && lyricsTrackKey == track.key) {
            val position = player.currentPosition.coerceAtLeast(0L) + LYRIC_LEAD_MS
            lyricsLines.lastOrNull { it.timeMs <= position }
                ?.text?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val signature = metadataSignature(track, lyricLine)
        if (signature == pushedMetadataSignature) return
        val currentItem = player.currentMediaItem ?: return
        val positionBefore = player.currentPosition.coerceAtLeast(0L)
        val updated = currentItem.buildUpon()
            .setMediaMetadata(buildMetadata(track, lyricLine))
            .build()
        runCatching {
            player.replaceMediaItem(player.currentMediaItemIndex, updated)
        }.onSuccess {
            pushedMetadataSignature = signature
            // Belt and braces: if the replace ever restarted the item,
            // put the playhead back where it was.
            val positionAfter = player.currentPosition.coerceAtLeast(0L)
            if (positionBefore > 1_000L && positionAfter < positionBefore - 1_000L) {
                player.seekTo(positionBefore)
            }
        }
    }

    /**
     * If the player page has not supplied lyrics shortly after a track
     * starts, fetch original-platform lyrics here so 锁屏歌词 works from
     * the mini player / background too. The grace delay lets the UI's
     * own fetch win and avoids a duplicate request in the common case.
     */
    private fun scheduleLockScreenLyricsFetch(track: Track) {
        if (!lockScreenLyricsEnabled()) return
        if (lyricsTrackKey == track.key && lyricsLines.isNotEmpty()) return
        scope.launch {
            delay(LOCK_LYRICS_FETCH_GRACE_MS)
            if (currentTrack?.key != track.key) return@launch
            if (lyricsTrackKey == track.key && lyricsLines.isNotEmpty()) return@launch
            if (!lockScreenLyricsEnabled()) return@launch
            val client = lyricsClients[track.platform] ?: return@launch
            val lines = runCatching { client.lyrics(track) }
                .getOrDefault(emptyList())
            if (lines.isNotEmpty() && currentTrack?.key == track.key) {
                lyricsTrackKey = track.key
                lyricsLines = lines
                refreshLockScreenLyrics()
            }
        }
    }

    /** Waits (without blocking) for the async MediaController connection. */
    private suspend fun awaitController(): MediaController? {
        var waitedMs = 0L
        while (controller == null && waitedMs < CONNECT_TIMEOUT_MS) {
            delay(CONNECT_POLL_MS)
            waitedMs += CONNECT_POLL_MS
        }
        return controller
    }

    private fun onTrackEnded() {
        val index = currentIndexState
        if (index !in queueState.indices) {
            isPlayingState = false
            return
        }
        if (repeatModeState == RepeatMode.ONE) {
            val player = controller ?: return
            player.seekTo(0L)
            player.play()
            positionMsState = 0L
            isPlayingState = true
            settleSession(finished = true)
            currentTrack?.let { beginSession(it); onTrackStarted?.invoke(it) }
            return
        }
        val target = nextIndex()
        if (target == null) {
            // Only a roaming batch can exhaust: refill it through
            // onQueueExhausted. Ordinary queues wrap in nextIndex()
            // and replay from the first track instead of pausing.
            RunLog.info("player", "队列播放完毕")
            settleSession(finished = true)
            isPlayingState = false
            positionMsState = durationMsState
            onQueueExhausted?.invoke()
            return
        }
        settleSession(finished = true)
        scope.launch { playAt(target) }
    }

    /** Next index honouring shuffle, or null only for a roaming batch
     *  at its tail (which refills instead). Manual next ignores
     *  repeat-one (it still moves on). An ordinary queue always wraps
     *  at the tail — sequential playback replays the whole list from
     *  the first track rather than pausing, whatever the repeat mode;
     *  shuffle keeps drawing another track. A single-track ordinary
     *  queue wraps to itself. */
    private fun nextIndex(): Int? {
        val size = queueState.size
        if (size == 0) return null
        if (shuffleState && size > 1) return randomIndexExcept(currentIndexState)
        val next = currentIndexState + 1
        return when {
            next < size -> next
            isRoamingModeState -> null
            else -> 0
        }
    }

    private fun randomIndexExcept(except: Int): Int {
        val size = queueState.size
        if (size <= 1) return 0
        var candidate = except
        while (candidate == except) {
            candidate = (0 until size).random()
        }
        return candidate
    }

    /** Resolver/player failure: report, then skip ahead (never repeat-one the
     *  failing track). Stops after [MAX_CONSECUTIVE_FAILURES] in a row so a
     *  dead queue cannot spin forever. */
    private suspend fun handleFailure(failedIndex: Int, message: String) {
        onError?.invoke(message)
        consecutiveFailures++
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            RunLog.error(
                "player",
                "连续 $consecutiveFailures 首歌曲播放失败，已停止播放。最后一首：$message",
            )
            isPlayingState = false
            controller?.pause()
            onError?.invoke("连续多首歌曲播放失败，已停止")
            return
        }
        val size = queueState.size
        if (size == 0) {
            isPlayingState = false
            return
        }
        val target = when {
            shuffleState && size > 1 -> randomIndexExcept(failedIndex)
            failedIndex + 1 < size -> failedIndex + 1
            // Ordinary queues wrap like nextIndex(); only a roaming
            // batch exhausts so it can refill. The consecutive-failure
            // cap above keeps a dead queue from wrapping forever.
            isRoamingModeState -> null
            else -> 0
        }
        if (target == null) {
            RunLog.error(
                "player",
                "播放失败且队列已无下一首，停止播放：$message" +
                    "（连续失败 $consecutiveFailures/$MAX_CONSECUTIVE_FAILURES）",
            )
            isPlayingState = false
            onQueueExhausted?.invoke()
            return
        }
        RunLog.error(
            "player",
            "播放失败，跳到下一首《${queueState.getOrNull(target)?.title}》：$message" +
                "（连续失败 $consecutiveFailures/$MAX_CONSECUTIVE_FAILURES）",
        )
        playAt(target)
    }

    /** isPlaying reflects user intent (playWhenReady), so the UI does not
     *  flicker to "paused" while a track is buffering. */
    private fun syncPlayingState() {
        val player = controller ?: return
        isPlayingState = player.playWhenReady &&
            player.playbackState != Player.STATE_ENDED &&
            player.playbackState != Player.STATE_IDLE
    }

    private fun syncPositionAndDuration() {
        val player = controller ?: return
        positionMsState = player.currentPosition.coerceAtLeast(0L)
        val playerDuration = player.duration
        durationMsState = if (playerDuration != C.TIME_UNSET && playerDuration > 0L) {
            playerDuration
        } else {
            currentTrack?.durationMs ?: 0L
        }
    }

    private fun startPositionPolling() {
        scope.launch {
            while (isActive) {
                if (controller != null) {
                    syncPositionAndDuration()
                    syncPlayingState()
                    // One warn per buffering episode past the stall
                    // threshold: a stream that keeps rebuffering is
                    // usually a dying CDN link or a throttled source.
                    val bufferingForMs = if (bufferingSinceMs > 0L) {
                        System.currentTimeMillis() - bufferingSinceMs
                    } else {
                        0L
                    }
                    if (bufferingForMs >= BUFFERING_STALL_MS &&
                        !bufferingStallLogged
                    ) {
                        bufferingStallLogged = true
                        RunLog.warn(
                            "player",
                            "缓冲卡顿：《${currentTrack?.title}》已缓冲 " +
                                "${bufferingForMs / 1000}s 仍未就绪",
                        )
                    }
                    // Watchdog (iOS 后台没声音修复): a long buffering
                    // stall first re-prepares at the current position,
                    // then re-resolves the track if still stuck.
                    if (bufferingForMs >= 15_000L && !bufferingRecovered &&
                        controller?.playWhenReady == true
                    ) {
                        bufferingRecovered = true
                        RunLog.warn("player", "缓冲卡死看门狗：重新准备播放")
                        controller?.let { player ->
                            val pos = player.currentPosition
                            player.prepare()
                            if (pos > 0L) player.seekTo(pos)
                            player.play()
                        }
                    } else if (bufferingForMs >= 35_000L &&
                        controller?.playWhenReady == true &&
                        currentIndexState in queueState.indices &&
                        streamRetryCount < MAX_STREAM_RETRIES
                    ) {
                        bufferingSinceMs = System.currentTimeMillis()
                        bufferingRecovered = false
                        bufferingStallLogged = false
                        // Re-resolve excluding the stalled stream (the
                        // caches would otherwise hand it straight
                        // back) and resume at the stall position.
                        streamRetryCount++
                        currentStreamUrl?.let { badStreamUrls = badStreamUrls + it }
                        invalidateStreamCaches(currentTrack?.key)
                        val stallPosition = controller?.currentPosition ?: 0L
                        RunLog.warn("player", "缓冲卡死看门狗：同曲换源重新解析")
                        scope.launch {
                            playAt(
                                currentIndexState,
                                isStreamRetry = true,
                                resumePositionMs = stallPosition,
                            )
                        }
                    }
                    // Listened-time tick: only while really playing.
                    val nowMs = System.currentTimeMillis()
                    if (sessionTrack != null) {
                        if (controller?.isPlaying == true &&
                            sessionLastTickMs > 0L
                        ) {
                            sessionListenedMs +=
                                (nowMs - sessionLastTickMs).coerceIn(0L, 1000L)
                        }
                        sessionLastTickMs = nowMs
                    }
                    // 锁屏歌词 line follows the playhead (signature-gated,
                    // and reads the settings switch live each poll).
                    refreshLockScreenLyrics()
                }
                delay(POSITION_POLL_MS)
            }
        }
    }

    companion object {
        /**
         * The live engine, for player-page components that are not handed
         * it through their signature (more-menu plugin switch, matching
         * capsule, album overlay play). Set on init, cleared on release.
         */
        var activeInstance: PlayerEngine? = null
            private set

        private const val POSITION_POLL_MS = 250L
        private const val PREFETCH_FAILURE_COOLDOWN_MS = 120_000L
        private const val CONNECT_POLL_MS = 50L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val MAX_CONSECUTIVE_FAILURES = 5
        /** Same-track source retries after a bad stream / stall
         *  before the track is skipped. */
        private const val MAX_STREAM_RETRIES = 1
        private const val FORCED_PROBE_TIMEOUT_MS = 2_500L
        private const val BUFFERING_STALL_MS = 5_000L

        // Slight lead so the lock-screen line flips just before it is
        // sung, absorbing system render latency (iOS uses 0.35 s).
        private const val LYRIC_LEAD_MS = 350L
        private const val LOCK_LYRICS_FETCH_GRACE_MS = 2_000L
    }
}
