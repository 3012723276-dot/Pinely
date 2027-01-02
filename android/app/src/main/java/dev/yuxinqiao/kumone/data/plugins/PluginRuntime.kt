package dev.yuxinqiao.kumone.data.plugins

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Sandboxed JavaScript runtime for plugins and lx-music style
 * custom-source scripts, ported from iOS `PluginRuntime.swift`.
 *
 * Engine choice: QuickJS via `io.github.dokar3:quickjs-kt` (see the
 * coordinator report). Rhino was rejected: even Rhino 1.9 has no
 * async/await syntax, and lx source scripts use it. QuickJS runs
 * full ES2023, ships as a Maven Central AAR with prebuilt `.so` per ABI
 * (no NDK/CMake needed in CI), and its coroutine integration gives us
 * async host functions plus interrupt-on-cancel for the watchdog.
 *
 * Security boundary (plugins are untrusted input), same as iOS:
 * - Each plugin gets its own QuickJS runtime/context on a dedicated
 *   single thread, serialised by a [Mutex] so calls never re-enter.
 * - No file-system, keychain, cookie or account objects are exposed; the
 *   only host surface is the `lx.*` / `kite.*` prelude (see
 *   [PluginPrelude]) over [PluginHostFetch] / [PluginHostCrypto].
 * - Network access is a single host fetch: HTTPS only, 10 s timeout,
 *   2 MB response cap, `Cookie`/`Authorization` headers stripped.
 * - Every call has a watchdog timeout. A script that never answers (or
 *   loops forever) is abandoned — its context is closed and dropped, the
 *   next call starts a fresh one — so a bad plugin cannot hang playback.
 * - Memory is capped per runtime so a script cannot OOM the app.
 */
class PluginRuntime(
    /** Reads the stored script text for a plugin (PluginManager). */
    private val scriptProvider: (InstalledPlugin) -> String?,
    /** Run-log sink with level; defaults to silent. Never receives
     *  credentials. Script failures/timeouts are WARN; a script's own
     *  log call keeps the level it asked for. */
    private val logger: (RunLog.Level, String) -> Unit = { _, _ -> },
) {
    class RuntimeException(message: String) : Exception(message)

    private class Session(val plugin: InstalledPlugin) {
        val mutex = Mutex()
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pinely-plugin-${plugin.id}").apply { isDaemon = true }
        }
        val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
        var quickJs: QuickJs? = null
        var loaded = false
        var loadError: String? = null
        var lxSources: Map<String, LXSourceDeclaration> = emptyMap()
        var hasLxHandler = false
        var nativeHandlers: Set<String> = emptySet()

        /** Token of the call currently inside [mutex], so a watchdog
         *  timeout on a queued call does not kill a healthy running one. */
        @Volatile var activeCall: Any? = null

        /** Set when a call was cancelled / watchdog-abandoned while
         *  active but the session was kept (see callWithWatchdog).
         *  If the next call then dies with a raw engine exception
         *  (not a script-level [RuntimeException]), the context really
         *  is damaged and gets dropped then — instead of pre-emptively
         *  cold-starting the script after every abandoned call. */
        @Volatile var interrupted: Boolean = false

        /** When the active call started; a call far past the
         *  watchdog means the session is wedged even if a queued
         *  call is the one that timed out. */
        @Volatile var activeCallStartedAtMs: Long = 0L

        /** Calls waiting on [mutex]; bounded so a wedged session
         *  cannot accumulate an unbounded queue of doomed calls. */
        val waitingCalls = java.util.concurrent.atomic.AtomicInteger(0)

        /** Set by invalidate() while a call is active: the context
         *  is closed when that call finishes instead of being
         *  closed under it (or queued behind a wedged evaluate
         *  forever). */
        @Volatile var retired: Boolean = false

        /** Load-failure cache expiry: a failed load is retried
         *  after a cooldown instead of being cached forever. */
        @Volatile var loadErrorAtMs: Long = 0L

        /** Concurrent host timers (setTimeout/setInterval delays). */
        val activeTimers = java.util.concurrent.atomic.AtomicInteger(0)

        fun close() {
            // Close on the session thread, behind any in-flight evaluate:
            // closing a QuickJS context from another thread while JS is
            // running is not documented as safe.
            val toClose = quickJs
            quickJs = null
            runCatching {
                executor.execute {
                    runCatching { toClose?.close() }
                    executor.shutdown()
                }
            }.onFailure {
                runCatching { toClose?.close() }
                executor.shutdown()
            }
        }

        /** Wedged session: the session thread will never run the
         *  queued close, so interrupt it and close from here. The
         *  context is abandoned either way; leaving it registered
         *  made the plugin permanently unusable. */
        fun forceClose() {
            retired = true
            val toClose = quickJs
            quickJs = null
            executor.shutdownNow()
            runCatching { toClose?.close() }
        }
    }

    private val sessionsLock = Any()
    private val sessions = mutableMapOf<String, Session>()

    /** Drops a plugin's context (install/update/disable/delete/timeout).
     *  A session with a call in flight is retired and closed when
     *  that call finishes — closing under it (or queueing the
     *  close behind a wedged evaluate) either corrupted the call
     *  or never ran. The next call gets a fresh session at once. */
    fun invalidate(pluginID: String) {
        val session = synchronized(sessionsLock) { sessions.remove(pluginID) }
            ?: return
        if (session.activeCall != null) {
            session.retired = true
        } else {
            session.close()
        }
    }

    private fun invalidateWedged(pluginID: String, session: Session) {
        synchronized(sessionsLock) {
            if (sessions[pluginID] === session) sessions.remove(pluginID)
        }
        session.forceClose()
    }

    fun shutdown() {
        val all = synchronized(sessionsLock) {
            sessions.values.toList().also { sessions.clear() }
        }
        all.forEach { it.close() }
    }

    // MARK: - Public entry points

    /**
     * Resolves a playable full-track URL for [track] through one plugin,
     * or null when the plugin cannot serve it. Never throws (except
     * cancellation): failures are logged and the caller falls through to
     * the next audio source. Preview/trial URLs are rejected here, never
     * handed to the player (user rule: grey tracks must not play previews
     * from any source).
     */
    suspend fun resolveAudioSource(
        plugin: InstalledPlugin,
        track: Track,
        quality: PluginQuality = PluginQuality.EXHIGH,
    ): PluginResolvedSource? {
        return try {
            val raw = callWithWatchdog(plugin) { session ->
                if (plugin.origin == PluginOrigin.LX_CUSTOM_SOURCE) {
                    lxMusicURL(session, track, quality)
                } else {
                    val payload = trackPayload(track).put("quality", quality.key)
                    val resultJson = callNative(session, "resolveAudioSource", payload)
                    val obj = JSONObject(resultJson)
                    RawPluginResult(
                        url = obj.optString("url").ifBlank {
                            obj.optJSONObject("data")?.optString("url").orEmpty()
                        },
                        meta = obj,
                    )
                }
            }
            // Plugins routinely return plain-http CDN links (NetEase
            // m801.music.126.net etc.); upgrade to https instead of
            // rejecting, matching iOS and AudioSourceScheduler.
            val urlString = upgradeHttpUrl(raw.url)
            if (urlString.isEmpty()) {
                throw RuntimeException("插件未返回链接")
            }
            if (!urlString.startsWith("https://", ignoreCase = true)) {
                throw RuntimeException("插件返回了非 HTTPS 链接")
            }
            if (PrivateHostGuard.isPrivateUrl(urlString)) {
                throw RuntimeException("插件返回了私有/回环地址")
            }
            if (PreviewDetector.isPreviewUrl(urlString)) {
                throw RuntimeException("插件返回了试听链接")
            }
            // Trial fields the script passed through (freeTrialInfo,
            // isPreview, …) or a declared stream duration far below the
            // track's: a preview even when its URL looks clean. The
            // scheduler's stream probe is the second line of defence
            // for scripts that strip these fields entirely.
            raw.meta?.let { meta ->
                if (PreviewDetector.hasPreviewMarker(meta)) {
                    throw RuntimeException("插件返回了试听标记")
                }
                val declaredMs = PreviewDetector.declaredDurationMs(meta)
                if (PreviewDetector.isPreviewDuration(track.durationMs, declaredMs)) {
                    throw RuntimeException("插件返回了试听时长")
                }
                if (PreviewDetector.isDurationMismatch(track.durationMs, declaredMs)) {
                    throw RuntimeException("插件返回的时长与原曲不符")
                }
            }
            PluginResolvedSource(
                pluginID = plugin.id,
                displayName = plugin.manifest.name,
                url = urlString,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger(RunLog.Level.WARN, "插件音源失败（${plugin.manifest.name}）：${e.message}")
            null
        }
    }

    /**
     * Calls a native plugin's platform handler (`search` / `playlist` /
     * `comments` / `lyrics`) and returns its JSON result. Throws
     * [RuntimeException] on timeout, script error, or missing handler.
     */
    suspend fun platformRequest(
        plugin: InstalledPlugin,
        capability: PluginCapability,
        payload: JSONObject,
    ): String = callWithWatchdog(plugin) { session ->
        callNative(session, capability.key, payload)
    }

    suspend fun search(
        plugin: InstalledPlugin,
        request: PlatformSearchRequest,
    ): PlatformSearchResult = PlatformSearchResult.fromJson(
        JSONObject(platformRequest(plugin, PluginCapability.SEARCH, request.toJson())),
    )

    suspend fun playlist(
        plugin: InstalledPlugin,
        request: PlatformPlaylistRequest,
    ): PlatformPlaylistResult = PlatformPlaylistResult.fromJson(
        JSONObject(platformRequest(plugin, PluginCapability.PLAYLIST, request.toJson())),
    )

    suspend fun comments(
        plugin: InstalledPlugin,
        request: PlatformCommentsRequest,
    ): PlatformCommentsResult = PlatformCommentsResult.fromJson(
        JSONObject(platformRequest(plugin, PluginCapability.COMMENTS, request.toJson())),
    )

    suspend fun lyrics(
        plugin: InstalledPlugin,
        request: PlatformLyricsRequest,
    ): PlatformLyricsResult {
        if (plugin.origin == PluginOrigin.LX_CUSTOM_SOURCE) {
            return lxLyrics(plugin, request)
        }
        return PlatformLyricsResult.fromJson(
            JSONObject(platformRequest(plugin, PluginCapability.LYRICS, request.toJson())),
        )
    }

    /** Declared lx sources for a custom-source script, after loading it.
     *  Used by the plugins UI to show what a script claims to support. */
    suspend fun lxDeclarations(
        plugin: InstalledPlugin,
    ): Map<String, LXSourceDeclaration> = try {
        callWithWatchdog(plugin) { session -> session.lxSources }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger(RunLog.Level.WARN, "插件加载失败（${plugin.manifest.name}）：${e.message}")
        emptyMap()
    }

    /** Loads the script (if needed) and reports whether it registered a
     *  handler, for the plugins UI health indicator. */
    suspend fun probe(plugin: InstalledPlugin): String? = try {
        callWithWatchdog(plugin) { "ok" }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: "插件加载失败"
    }

    // MARK: - Session lifecycle

    /**
     * Serialises [block] on the plugin's session, loading the script on
     * first use, under the watchdog.
     *
     * Session survival mirrors iOS `scheduleTimeout`: abandoning a
     * call (scheduler budget, a faster source won, user skipped) or a
     * watchdog timeout does NOT drop the context unless the script is
     * actually wedged. The old behaviour invalidated on every
     * cancellation, so the slower plugin lost its session on nearly
     * every grey track — script reload, 星海 token refetch, Dialen
     * line-health/URL cache wiped — and the next track started cold
     * and slow again. A merely slow async chain keeps its context:
     * its promise settles, its caches stay warm. Only a session whose
     * thread no longer runs work (JS loop wedged) is dropped, plus
     * the [Session.interrupted] safety net below.
     */
    private suspend fun <T> callWithWatchdog(
        plugin: InstalledPlugin,
        block: suspend (Session) -> T,
    ): T {
        val session = synchronized(sessionsLock) {
            sessions.getOrPut(plugin.id) { Session(plugin) }
        }
        // Bounded queue: a wedged session used to accumulate every
        // later call behind its mutex, each burning the full 30 s
        // watchdog and none ever recovering the plugin.
        if (session.waitingCalls.incrementAndGet() > MAX_QUEUED_CALLS) {
            session.waitingCalls.decrementAndGet()
            // A queue that full behind an over-age active call is
            // a wedge, not load: force-destroy so the next call
            // starts a fresh session.
            if (session.activeCall != null &&
                System.currentTimeMillis() - session.activeCallStartedAtMs >
                CALL_TIMEOUT_MS + WEDGE_GRACE_MS
            ) {
                invalidateWedged(plugin.id, session)
            }
            throw RuntimeException("插件忙碌（${plugin.manifest.name}）")
        }
        val token = Any()
        try {
            val result = try {
                withTimeoutOrNull(CALL_TIMEOUT_MS) {
                    session.mutex.withLock {
                        session.activeCall = token
                        session.activeCallStartedAtMs =
                            System.currentTimeMillis()
                        try {
                            ensureLoaded(session)
                            val value = block(session)
                            session.interrupted = false
                            value
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (session.interrupted && e !is RuntimeException) {
                                session.interrupted = false
                                invalidate(plugin.id)
                            }
                            throw e
                        } finally {
                            if (session.activeCall === token) {
                                session.activeCall = null
                                session.activeCallStartedAtMs = 0L
                            }
                            // invalidate() retired this session while
                            // we were running: close now that the
                            // call is done, not under it.
                            if (session.retired) session.close()
                        }
                    }
                }
            } catch (e: CancellationException) {
                if (session.activeCall === token) {
                    session.interrupted = true
                    // Cancelled while wedged in a JS loop: the
                    // interrupt may not land, and keeping the
                    // session made every later call queue behind
                    // the corpse. Probe and force-destroy.
                    if (session.isWedged()) {
                        invalidateWedged(plugin.id, session)
                    }
                }
                throw e
            }
            if (result == null) {
                // Watchdog. Whoever timed out — the active call or
                // one queued behind it — a session whose thread no
                // longer runs work, or whose active call is far
                // past the watchdog, is wedged and is force-
                // destroyed. The old code only checked when the
                // timed-out token was the active one, so a wedged
                // active call poisoned the plugin permanently:
                // every later call queued, timed out, and left
                // the corpse in place.
                val activeAgeMs = if (session.activeCall != null) {
                    System.currentTimeMillis() -
                        session.activeCallStartedAtMs
                } else {
                    0L
                }
                when {
                    session.isWedged() ||
                        activeAgeMs > CALL_TIMEOUT_MS + WEDGE_GRACE_MS ->
                        invalidateWedged(plugin.id, session)
                    session.activeCall === token ||
                        session.activeCall == null ->
                        session.interrupted = true
                }
                logger(RunLog.Level.WARN, "插件响应超时（${plugin.manifest.name}）")
                throw RuntimeException("插件响应超时")
            }
            return result
        } finally {
            session.waitingCalls.decrementAndGet()
        }
    }

    /** True when the session thread no longer runs queued work
     *  (script stuck in a JS loop), probed like iOS: enqueue a ping
     *  and give it 500 ms. A slow async chain awaiting host fetches
     *  leaves the thread free, so the ping runs at once. */
    private fun Session.isWedged(): Boolean {
        val ping = java.util.concurrent.CountDownLatch(1)
        val queued = runCatching {
            executor.execute { ping.countDown() }
        }.isSuccess
        if (!queued) return true
        return !ping.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private suspend fun ensureLoaded(session: Session) {
        if (session.loaded) {
            val loadError = session.loadError
            if (loadError != null) {
                // Retry after a cooldown instead of caching the
                // failure forever (a transient asset/read error or
                // a script fixed by an update must recover).
                if (System.currentTimeMillis() - session.loadErrorAtMs <
                    LOAD_ERROR_COOLDOWN_MS
                ) {
                    throw RuntimeException(loadError)
                }
                session.loaded = false
                session.loadError = null
            } else {
                return
            }
        }
        // loaded is only set after the script actually loads. It used
        // to be set up front: a load cancelled mid-evaluate (user
        // skipped, scheduler abandoned the source) left loaded=true
        // with no handlers and a half-built context, and every later
        // call failed "插件不支持此操作" until the session was
        // invalidated by hand.
        val script = scriptProvider(session.plugin)
            ?: throw RuntimeException("插件脚本不可用").also {
                session.loaded = true
                session.loadError = it.message
                session.loadErrorAtMs = System.currentTimeMillis()
            }
        try {
            withContext(session.dispatcher) {
                val quickJs = QuickJs.create(session.dispatcher)
                session.quickJs = quickJs
                quickJs.memoryLimit = MEMORY_LIMIT_BYTES
                quickJs.maxStackSize = MAX_STACK_BYTES
                installHostPrimitives(session, quickJs)
                quickJs.evaluate<Any?>(
                    PluginPrelude.script,
                    filename = "pinely-plugin-prelude.js",
                )
                val scriptInfo = JSONObject()
                    .put("name", session.plugin.manifest.name)
                    .put("version", session.plugin.manifest.version)
                    .put("author", session.plugin.manifest.author)
                    .put("description", session.plugin.manifest.description ?: "")
                    .put("homepage", session.plugin.manifest.homepage ?: "")
                    // lx scripts parse their own header (e.g. 星澜 reads
                    // @tx_cookie); the host fetch still strips Cookie
                    // headers, so those cookies never leave the device.
                    .put("rawScript", script)
                quickJs.evaluate<Any?>(
                    "__pinely.setScriptInfo(" + JSONObject.quote(scriptInfo.toString()) + ")",
                    filename = "pinely-plugin-info.js",
                )
                quickJs.evaluate<Any?>(
                    script,
                    filename = "pinely-plugins/${session.plugin.id}.js",
                )
                val info = JSONObject(
                    quickJs.evaluate<String>(
                        "__pinely.handlerInfoJson()",
                        filename = "pinely-plugin-info.js",
                    ),
                )
                session.hasLxHandler = info.optBoolean("lx")
                val native = info.optJSONArray("native")
                session.nativeHandlers = buildSet {
                    if (native != null) {
                        for (i in 0 until native.length()) add(native.optString(i))
                    }
                }
                session.lxSources = parseDeclarations(
                    quickJs.evaluate<String>(
                        "__pinely.declarationsJson()",
                        filename = "pinely-plugin-info.js",
                    ),
                )
            }
            if (!session.hasLxHandler && session.nativeHandlers.isEmpty()) {
                throw RuntimeException("脚本未注册任何处理器（kite.register 或 lx.on）")
            }
            session.loaded = true
            session.loadError = null
        } catch (e: CancellationException) {
            // Cancelled load: clear every trace so the next call
            // loads from scratch instead of reusing a half-registered
            // context. The partial QuickJs is closed on the session
            // thread (FIFO ahead of the next load's evaluate).
            session.loaded = false
            session.loadError = null
            session.hasLxHandler = false
            session.nativeHandlers = emptySet()
            session.lxSources = emptyMap()
            val partial = session.quickJs
            session.quickJs = null
            if (partial != null) {
                runCatching { session.executor.execute { runCatching { partial.close() } } }
                    .onFailure { runCatching { partial.close() } }
            }
            throw e
        } catch (e: Exception) {
            val message = e.message ?: "插件加载失败"
            session.loaded = true
            session.loadError = message
            session.loadErrorAtMs = System.currentTimeMillis()
            logger(RunLog.Level.WARN, "插件脚本异常（${session.plugin.manifest.name}）：$message")
            throw RuntimeException(message)
        }
    }

    private fun installHostPrimitives(session: Session, quickJs: QuickJs) {
        val pluginName = session.plugin.manifest.name
        quickJs.function<Any?>("__pinelyHostLog") { args ->
            val level = args.getOrNull(0) as? String ?: "info"
            val message = args.getOrNull(1) as? String ?: ""
            logger(
                when (level.lowercase()) {
                    "error" -> RunLog.Level.ERROR
                    "warn", "warning" -> RunLog.Level.WARN
                    else -> RunLog.Level.INFO
                },
                "插件（$pluginName）[$level]：$message",
            )
            null
        }
        quickJs.asyncFunction<String>("__pinelyHostFetch") { args ->
            val url = args.getOrNull(0) as? String ?: ""
            val options = args.getOrNull(1) as? String ?: "{}"
            PluginHostFetch.fetch(url, options)
        }
        quickJs.asyncFunction<Any?>("__pinelyHostDelay") { args ->
            val ms = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
            // Bounded timers: a script arming setTimeout in a loop
            // must not accumulate unbounded delayed coroutines.
            if (session.activeTimers.incrementAndGet() > MAX_TIMERS) {
                session.activeTimers.decrementAndGet()
                return@asyncFunction null
            }
            try {
                delay(ms.coerceIn(0, MAX_TIMER_MS))
            } finally {
                session.activeTimers.decrementAndGet()
            }
            null
        }
        quickJs.function<String>("__pinelyHostMd5") { args ->
            PluginHostCrypto.md5(args.getOrNull(0) as? String ?: "")
        }
        quickJs.function<String>("__pinelyHostAes") { args ->
            PluginHostCrypto.aesEncrypt(args.getOrNull(0) as? String ?: "{}")
        }
        quickJs.function<String>("__pinelyHostRsa") { args ->
            PluginHostCrypto.rsaEncrypt(args.getOrNull(0) as? String ?: "{}")
        }
    }

    // MARK: - Handler invocation (runs on the session thread)

    private suspend fun callNative(
        session: Session,
        name: String,
        payload: JSONObject,
    ): String {
        if (name !in session.nativeHandlers) {
            throw RuntimeException("插件不支持此操作")
        }
        val quickJs = session.quickJs ?: throw RuntimeException("插件未加载")
        return withContext(session.dispatcher) {
            quickJs.evaluate<String>(
                "await __pinely.callNative(" +
                    JSONObject.quote(name) + ", " +
                    JSONObject.quote(payload.toString()) + ")",
                filename = "pinely-plugin-call.js",
            )
        }
    }

    private suspend fun callLx(session: Session, request: JSONObject): Any? {
        if (!session.hasLxHandler) {
            throw RuntimeException("插件不支持此操作")
        }
        val quickJs = session.quickJs ?: throw RuntimeException("插件未加载")
        val envelope = withContext(session.dispatcher) {
            quickJs.evaluate<String>(
                "await __pinely.callLx(" + JSONObject.quote(request.toString()) + ")",
                filename = "pinely-plugin-call.js",
            )
        }
        val value = JSONObject(envelope).opt("value")
        return if (value == JSONObject.NULL) null else value
    }

    /** Some scripts send `inited` from an async tail after load; pick
     *  the declarations up lazily if they were not there at load time. */
    private suspend fun refreshDeclarations(session: Session) {
        if (session.lxSources.isNotEmpty()) return
        val quickJs = session.quickJs ?: return
        val json = withContext(session.dispatcher) {
            quickJs.evaluate<String>(
                "__pinely.declarationsJson()",
                filename = "pinely-plugin-info.js",
            )
        }
        session.lxSources = parseDeclarations(json)
    }

    /** A plugin result before validation: the URL plus whatever
     *  metadata object the script returned alongside it (trial flags,
     *  declared duration), so [resolveAudioSource] can reject previews
     *  whose URL carries no marker. */
    private data class RawPluginResult(val url: String, val meta: JSONObject?)

    private suspend fun lxMusicURL(
        session: Session,
        track: Track,
        quality: PluginQuality,
    ): RawPluginResult {
        refreshDeclarations(session)
        val declared = session.lxSources
        // Prefer the track's own platform key (wy 网易云 / tx QQ /
        // qs 汽水 — Dialen/七零喵 declare qs); fall back through
        // the other declared sources offering musicUrl.
        val preferred = when (track.platform) {
            MusicPlatform.NETEASE -> "wy"
            MusicPlatform.QQ -> "tx"
            MusicPlatform.SODA -> "qs"
        }
        val fallbackOrder = listOf(preferred, "wy", "tx", "qs", "kw", "kg", "mg")
        val sourceKey = fallbackOrder.firstOrNull {
            declared[it]?.actions?.contains("musicUrl") == true
        } ?: fallbackOrder.firstOrNull { declared.containsKey(it) }
            ?: declared.entries
                .firstOrNull { "musicUrl" in it.value.actions }?.key
            ?: preferred
        val lxQuality = LXQuality.bestMatch(
            quality,
            declared[sourceKey]?.qualitys ?: emptyList(),
        )
        val request = JSONObject()
            .put("action", "musicUrl")
            .put("source", sourceKey)
            .put(
                "info",
                JSONObject()
                    .put("type", lxQuality)
                    .put(
                        "musicInfo",
                        lxMusicInfo(
                            track, sourceKey,
                            declared[sourceKey]?.qualitys ?: emptyList(),
                        ),
                    ),
            )
        return when (val value = callLx(session, request)) {
            is String -> RawPluginResult(value, null)
            is JSONObject -> RawPluginResult(
                url = value.optString("url").ifBlank {
                    value.optJSONObject("data")?.optString("url").orEmpty()
                },
                meta = value,
            )
            else -> throw RuntimeException("插件返回了无效结果")
        }
    }

    private suspend fun lxLyrics(
        plugin: InstalledPlugin,
        request: PlatformLyricsRequest,
    ): PlatformLyricsResult {
        val value = callWithWatchdog(plugin) { session ->
            refreshDeclarations(session)
            val declared = session.lxSources
            val sourceKey = when {
                declared.containsKey("wy") -> "wy"
                else -> declared.entries
                    .firstOrNull { "lyric" in it.value.actions }?.key
                    ?: throw RuntimeException("插件不支持歌词")
            }
            callLx(
                session,
                JSONObject()
                    .put("action", "lyric")
                    .put("source", sourceKey)
                    .put(
                        "info",
                        JSONObject().put(
                            "musicInfo",
                            JSONObject()
                                .put("songmid", request.trackID)
                                .put("name", request.title)
                                .put("singer", request.artist)
                                .put("source", sourceKey),
                        ),
                    ),
            )
        }
        return when (value) {
            is String -> PlatformLyricsResult(lyric = value)
            is JSONObject -> PlatformLyricsResult(
                lyric = value.optString("lyric"),
                translation = value.optStringOrNull("tlyric"),
                verbatim = value.optStringOrNull("lxlyric"),
            )
            else -> throw RuntimeException("插件返回了无效结果")
        }
    }

    private fun parseDeclarations(json: String): Map<String, LXSourceDeclaration> {
        val obj = runCatching { JSONObject(json) }.getOrDefault(JSONObject())
        val result = mutableMapOf<String, LXSourceDeclaration>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val declaration = obj.optJSONObject(key) ?: continue
            result[key] = LXSourceDeclaration(
                actions = declaration.optStringList("actions"),
                qualitys = declaration.optStringList("qualitys"),
            )
        }
        return result
    }

    private fun JSONObject.optStringList(key: String): List<String> {
        val array = optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) add(array.optString(i))
        }
    }

    private fun trackPayload(track: Track): JSONObject {
        // Aligned with iOS trackPayload: native plugins key on
        // albumId / platform / source too, and Android used to send
        // none of them.
        val payload = JSONObject()
            .put("id", track.id)
            .put("name", track.title)
            .put("artist", track.artists)
            .put("artists", track.artists.split(" / ", "、", ",").map { it.trim() })
            .put("album", track.album)
            .put("albumId", albumIdOf(track))
            .put("durationMS", track.durationMs)
            .put("duration", track.durationMs / 1000)
            .put(
                "platform",
                when (track.platform) {
                    MusicPlatform.NETEASE -> "netease"
                    MusicPlatform.QQ -> "qqmusic"
                    MusicPlatform.SODA -> "qishui"
                },
            )
            .put(
                "source",
                when (track.platform) {
                    MusicPlatform.NETEASE -> "wy"
                    MusicPlatform.QQ -> "tx"
                    MusicPlatform.SODA -> "qs"
                },
            )
        track.coverUrl?.let {
            payload.put("img", it)
            payload.put("pic", it)
        }
        return payload
    }

    /** Real album id/mid for the track: carried on [Track] by the
     *  platform parsers; 汽水 tracks restored without it fall back to
     *  the parse-time registry. Empty string only when truly unknown
     *  (the old code sent "" unconditionally, and Dialen/星海 forward
     *  albumId to their backends). */
    private fun albumIdOf(track: Track): String =
        track.albumId?.takeIf { it.isNotBlank() }
            ?: if (track.platform == MusicPlatform.SODA) {
                dev.yuxinqiao.kumone.data.soda.SodaTrackMeta.of(track.id)
                    .albumId.orEmpty()
            } else {
                ""
            }

    private fun lxMusicInfo(
        track: Track,
        source: String,
        qualitys: List<String> = emptyList(),
    ): JSONObject {
        val seconds = track.durationMs / 1000
        // Real platform ids, matching iOS lxMusicInfo. Android used
        // to hard-code albumId/album_id/albumMid to "" and omit
        // mediaMid entirely even though the QQ/汽水/网易云 parsers had
        // them: Dialen forwards albumId to its lines and 星海 sends
        // albumId + _types[quality].hash to its backend, so empty
        // fields meant weaker/no matches on exactly the bundled
        // sources. Track.id is already the real mid/id on Android
        // (QQ mid, 汽水 id, 网易云 numeric id).
        val albumId = albumIdOf(track)
        val info = JSONObject()
            .put("songmid", track.id)
            .put("id", track.id)
            // 酷狗 scripts key on `hash`; lx-music fallback value.
            .put("hash", track.id)
            .put("name", track.title)
            .put("singer", track.artists)
            .put("albumName", track.album)
            .put("albumId", albumId)
            .put("album_id", albumId)
            .put("albumMid", if (track.platform == MusicPlatform.QQ) albumId else "")
            // lx convention: interval is "m:ss".
            .put("interval", "%d:%02d".format(seconds / 60, seconds % 60))
            .put("duration", seconds)
            .put("durationMS", track.durationMs)
            .put("source", source)
        track.coverUrl?.let {
            info.put("img", it)
            info.put("pic", it)
        }
        track.mediaMid?.takeIf { it.isNotBlank() }?.let {
            info.put("mediaMid", it)
            info.put("strMediaMid", it)
        }
        if (qualitys.isNotEmpty()) {
            info.put(
                "types",
                org.json.JSONArray(
                    qualitys.map {
                        JSONObject().put("type", it).put("hash", track.id)
                    },
                ),
            )
            // Per-quality entries carry the hash: 星海 kg reads
            // `_types[quality].hash`; the old empty dicts dropped it.
            info.put(
                "_types",
                JSONObject().apply {
                    qualitys.forEach {
                        put(it, JSONObject().put("hash", track.id))
                    }
                },
            )
        }
        return info
    }

    private companion object {
        /** Watchdog per call, same 30 s as iOS: lx scripts walk
         *  several fallback lines and verify each link before
         *  answering; 15 s killed healthy slow chains. */
        const val CALL_TIMEOUT_MS = 30_000L
        const val MEMORY_LIMIT_BYTES = 64L * 1024 * 1024
        const val MAX_STACK_BYTES = 1024L * 1024
        const val MAX_TIMER_MS = 5_000L
        const val MAX_QUEUED_CALLS = 8
        const val MAX_TIMERS = 64
        const val WEDGE_GRACE_MS = 5_000L
        const val LOAD_ERROR_COOLDOWN_MS = 30_000L
    }
}

/**
 * Recognises previews so grey-track resolution skips a source instead of
 * playing a trial fragment (user rule: a preview is never played, from
 * any source). Layers, cheapest first:
 *
 * 1. URL markers in the path / query keys platforms and aggregator APIs
 *    put on trial links. Signed-token query *values* are not scanned,
 *    so a random token containing "trial" cannot false-positive.
 * 2. Trial fields in the plugin result object ([hasPreviewMarker]) and
 *    a declared stream duration ([declaredDurationMs]).
 * 3. The scheduler's stream probe ([StreamProbe]): a probed duration
 *    far shorter than the track is a preview whatever its URL and
 *    metadata look like. See [AudioSourceScheduler].
 */
object PreviewDetector {

    private val pathMarkers = listOf(
        "preview", "trial", "audition", "tryout", "shiting",
        "try-listen", "trylisten", "free-trial", "freetrial", "free_trial",
        "/sample", "sample_", "_sample", "-sample",
        "_30s", "-30s", "/30s/", "30s.",
        "_60s", "-60s", "/60s/", "60s.",
    )

    private val queryMarkerKeys = setOf(
        "ispreview", "preview", "istrial", "trial", "freetrial",
        "isfreetrial", "trylisten", "audition", "isaudition",
    )

    private val truthyValues = setOf("1", "true", "yes", "y")

    fun isPreviewUrl(url: String): Boolean {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull()
        val path = uri?.path?.lowercase()
        if (path.isNullOrEmpty()) {
            // Unparseable / opaque URL: fall back to the old whole-string
            // scan rather than letting a marked preview through.
            val lower = url.lowercase()
            return pathMarkers.any { it in lower }
        }
        if (pathMarkers.any { it in path }) return true
        val query = uri.rawQuery?.lowercase() ?: return false
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=')
                .filter { it.isLetterOrDigit() }
            val value = pair.substringAfter('=', "")
            if (key in queryMarkerKeys && value in truthyValues) return true
            if ((key == "type" || key == "playtype" || key == "listentype") &&
                value in setOf("preview", "trial", "audition", "try")
            ) {
                return true
            }
        }
        return false
    }

    private val markerFieldKeys = setOf(
        "ispreview", "previewonly", "preview",
        "istrial", "trialonly", "trial",
        "isfreetrial", "freetrial", "freetrialinfo",
        "isaudition", "auditiononly", "audition",
        "istrylisten", "trylisten",
    )

    /**
     * True when a plugin result object (or a nested `data`/`result`
     * object, two levels deep) carries a truthy trial flag, e.g.
     * NetEase `freeTrialInfo: {start, end}` passed through by a script.
     * A string value only counts when it is an explicit boolean word,
     * so `{url: <full>, preview: <preview url>}` is not rejected.
     */
    fun hasPreviewMarker(obj: JSONObject, depth: Int = 0): Boolean {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val normalized = key.lowercase().filter { it.isLetterOrDigit() }
            val value = obj.opt(key)
            if (normalized in markerFieldKeys && isTruthyMarker(value)) return true
            if ((normalized == "type" || normalized == "playtype" ||
                    normalized == "listentype") &&
                value is String &&
                value.lowercase() in setOf("preview", "trial", "audition", "try")
            ) {
                return true
            }
            if (depth < 2) {
                when (value) {
                    is JSONObject -> if (hasPreviewMarker(value, depth + 1)) return true
                    is org.json.JSONArray -> {
                        for (i in 0 until value.length()) {
                            val item = value.optJSONObject(i) ?: continue
                            if (hasPreviewMarker(item, depth + 1)) return true
                        }
                    }
                }
            }
        }
        return false
    }

    private fun isTruthyMarker(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL -> false
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> value.lowercase() in truthyValues
        is JSONObject -> value.length() > 0
        is org.json.JSONArray -> value.length() > 0
        else -> false
    }

    /**
     * Declared stream duration from a plugin result, normalised to ms:
     * `durationMs`-style keys are milliseconds; bare `duration` /
     * `interval` values under 10 000 are seconds (lx convention),
     * larger values milliseconds. Null when nothing usable is declared.
     * File-size-shaped keys (`length`, `size`) are deliberately ignored.
     */
    fun declaredDurationMs(obj: JSONObject, depth: Int = 0): Long? {
        val keys = obj.keys()
        var nested: JSONObject? = null
        while (keys.hasNext()) {
            val key = keys.next()
            val normalized = key.lowercase().filter { it.isLetterOrDigit() }
            val value = obj.opt(key)
            val number = when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull()
                else -> null
            }
            if (number != null && number > 0) {
                when (normalized) {
                    "durationms", "streamdurationms", "playdurationms" ->
                        return number.toLong()
                    "duration", "streamduration", "playduration", "interval" ->
                        return if (number >= 10_000) {
                            number.toLong()
                        } else {
                            (number * 1_000).toLong()
                        }
                }
            }
            if (value is JSONObject && nested == null &&
                normalized in setOf("data", "result", "info")
            ) {
                nested = value
            }
        }
        return if (depth < 2) nested?.let { declaredDurationMs(it, depth + 1) } else null
    }

    /**
     * True when a stream duration is implausibly short for the track:
     * more than 12 s missing *and* under 85% of the track. The old
     * 60%-only rule let a 60 s preview of a 90-100 s track through
     * (60 is not under 60% of 100); this catches it while tolerating
     * version/intro differences of a same-name match. Unknown
     * durations never reject here — the probe layer demotes those to
     * last-resort instead.
     */
    fun isPreviewDuration(trackDurationMs: Long, streamDurationMs: Long?): Boolean {
        if (streamDurationMs == null || streamDurationMs <= 0) return false
        if (trackDurationMs <= 0) return false
        if (trackDurationMs - streamDurationMs <= 12_000) return false
        return streamDurationMs < trackDurationMs * 85 / 100
    }

    /** True when the stream duration disagrees with the track by
     *  more than max(15 s, 8%): a same-name live/cover/other-version
     *  match, not the original. The old rule only caught streams
     *  60%+ longer, so a live cut 30 s off sailed through. */
    fun isDurationMismatch(trackDurationMs: Long, streamDurationMs: Long?): Boolean {
        if (streamDurationMs == null || streamDurationMs <= 0) return false
        if (trackDurationMs <= 0) return false
        val diffMs = kotlin.math.abs(streamDurationMs - trackDurationMs)
        return diffMs > maxOf(15_000L, trackDurationMs * 8 / 100)
    }
}
