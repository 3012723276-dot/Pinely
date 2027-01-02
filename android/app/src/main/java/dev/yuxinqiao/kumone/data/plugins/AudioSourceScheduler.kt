package dev.yuxinqiao.kumone.data.plugins

import dev.yuxinqiao.kumone.data.AudioSourceItem
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Grey-track audio-source scheduler: when a track has no VIP/full stream
 * on its own platform, try the 设置 → 查看音源 sources **in list order**
 * until one yields a playable full track (user rules: a preview is
 * never played, not even from a fallback source; a source that returns
 * a preview or an unplayable stream is skipped immediately for the next
 * one; the track itself is skipped only when every source fails).
 *
 * Shape: every enabled source is asked concurrently and each candidate
 * is validated inside its own attempt (https → preview URL markers →
 * stream probe, see [StreamProbe]), but *selection* is strictly in
 * list order — concurrency is only prefetching so a later source is
 * already resolved when its turn comes, never a race it can win:
 *
 * - A validated candidate wins only once every earlier source has
 *   settled without validating (definite failure or unvalidated).
 *   There is no grace window: a later source that answers first
 *   waits for the earlier ones, however long they take inside their
 *   budgets. (The old 700 ms head-grace let a fast later source
 *   steal the track from a slow-but-working earlier one, breaking
 *   the 查看音源 order the user set.)
 * - An *unvalidated* candidate (probe inconclusive: duration unreadable,
 *   probe network error) is NEVER played: without a probed full-track
 *   duration it may be a preview with a clean URL, and the user rule
 *   is a preview is never played from any source. Unvalidated is a
 *   definite failure for selection; the track is skipped when no
 *   source validates. (The old last-resort unvalidated fallback
 *   played exactly the streams the probe could not clear.)
 * - Budgets: [perSourceTimeoutMs] per resolve, [probeTimeoutMs] per
 *   probe, [totalBudgetMs] for the whole walk. The total budget is
 *   the one exception to strict order: when it expires with earlier
 *   sources still pending, the earliest already-validated candidate
 *   is taken rather than skipping a track that a ready source could
 *   play; with nothing validated the track is skipped. Timeouts are
 *   enforced by
 *   abandoning the attempt without joining it, because plugin host
 *   fetches and media probing block threads that ignore cancellation —
 *   joining them would reintroduce exactly the stall being fixed.
 *
 * Speed trade-off, honestly: strict order means a slow earlier
 * source that eventually validates now delays playback by its full
 * resolve+probe time instead of being bypassed after 700 ms — that
 * delay is the order working as set. What concurrency still buys:
 * when earlier sources fail, the winner is usually already resolved
 * and validated, so the walk costs roughly the slowest *earlier*
 * failure, not the sum of every source tried in sequence; and the
 * 23 s total budget caps the worst case. The cost kept from before
 * is asking every source at once (network/plugin load, song info
 * sent to each) even when the head source would have won alone.
 *
 * `onSourceSwitch` fires for the first source at walk start and again
 * for the winner when it differs, so the UI can show 「已切换到 X 音源」
 * (user rule: source switches must be announced).
 */

/** A full-track stream one source resolved. Preview URLs never reach
 *  this type: the scheduler rejects them before returning. */
data class ResolvedStream(
    val url: String,
    /** 查看音源 token of the winning source (`builtin:…` / `plugin:<id>`). */
    val sourceToken: String,
    val displayName: String,
)

/**
 * One leg of the grey-track chain. Implementations: [PluginGreySource]
 * for plugins; the coordinator wraps QQ / 汽水 / pyncmd / 酷狗酷我
 * same-name matching in [LambdaGreySource]. Returning null (or throwing)
 * means "cannot serve this track" and the walk continues.
 */
interface GreySourceProvider {
    val token: String
    val displayName: String
    suspend fun resolve(track: Track, quality: PluginQuality): String?
}

/** Adapter for builtin sources the coordinator already has as lambdas. */
class LambdaGreySource(
    override val token: String,
    override val displayName: String,
    private val block: suspend (Track, PluginQuality) -> String?,
) : GreySourceProvider {
    override suspend fun resolve(track: Track, quality: PluginQuality): String? =
        block(track, quality)
}

/** Plugin leg: enabled state is checked by the scheduler (row switch)
 *  and here (plugin switch) — both must be on, iOS parity. */
class PluginGreySource(
    private val plugin: InstalledPlugin,
    private val runtime: PluginRuntime,
) : GreySourceProvider {
    override val token: String = PluginAudioSources.token(plugin.id)
    override val displayName: String = plugin.manifest.name

    override suspend fun resolve(track: Track, quality: PluginQuality): String? {
        if (!plugin.isEnabled) return null
        if (PluginCapability.AUDIO_SOURCE !in plugin.manifest.capabilities) return null
        return runtime.resolveAudioSource(plugin, track, quality)?.url
    }
}

class AudioSourceScheduler(
    /** Budget for one source's resolve step. The old 6 s killed
     *  healthy plugin chains outright: Dialen's own single-request
     *  timeout is 9 s and its link verify another 5 s, walked
     *  serially over fallback lines (星海: token fetch + 8 s
     *  requests), so a slow-but-working source was abandoned before
     *  its first line could even answer — iOS gives each plugin the
     *  full 30 s watchdog. 20 s stays below that watchdog while
     *  letting one slow line + verify + a fallback line finish.
     *  Speed is protected by concurrent prefetching + the total
     *  budget, not by starving every source or by letting a later
     *  source steal the track: selection is strictly in list order
     *  (see class doc). */
    private val perSourceTimeoutMs: Long = 20_000,
    /** Budget for the whole walk; past it the best ready candidate (if
     *  any) wins and the rest are abandoned. Must exceed
     *  [perSourceTimeoutMs] + [probeTimeoutMs] or a candidate that
     *  resolves inside its budget gets discarded while probing. */
    private val totalBudgetMs: Long = 23_000,
    /** Budget for one stream probe. 1.8 s was shorter than a cold
     *  CDN connect + metadata read on mobile networks, demoting
     *  perfectly good streams to unvalidated fallbacks. */
    private val probeTimeoutMs: Long = 2_500,
    /**
     * Optional duration probe (milliseconds) replacing the built-in
     * [StreamProbe]. A returned duration is checked like the built-in
     * one; null / throwing / timing out rejects the candidate —
     * an unverified stream is never played.
     */
    private val durationProbe: (suspend (String) -> Long?)? = null,
    /** Run-log sink with level: source failures / preview skips /
     *  timeouts are WARN, the whole chain failing is ERROR. */
    private val logger: (RunLog.Level, String) -> Unit = { _, _ -> },
) {
    /** Validated matches live in the companion object (process-wide):
     *  this scheduler is remember{}ed by the UI, and an instance cache
     *  was dropped on every Activity recreation, forcing a full
     *  re-walk. See companion [matchCache]. */

    private enum class Verdict { VALIDATED, UNVALIDATED }

    /** Completion state of one attempt, polled by [select]. Written by
     *  the attempt coroutine, read by the selection loop. */
    private class AttemptState {
        @Volatile var done: Boolean = false
        @Volatile var candidate: Candidate? = null
    }

    private data class Candidate(
        val index: Int,
        val row: AudioSourceItem,
        val url: String,
        val verdict: Verdict,
        val readyAtMs: Long,
    )

    /**
     * Tries each enabled row of [order] (see class doc for the exact
     * selection rules). [providers] maps 查看音源 tokens to legs; rows
     * without a provider (e.g. a plugin deleted after the list was
     * saved) are skipped. Returns the winning full-track stream, or
     * null when every source failed — the caller then skips the track.
     */
    suspend fun resolve(
        track: Track,
        quality: PluginQuality,
        order: List<AudioSourceItem>,
        providers: Map<String, GreySourceProvider>,
        onSourceSwitch: (AudioSourceItem) -> Unit = {},
        /** Streams already proven bad for this track (player error on
         *  a previous attempt): never hand the same URL back, from
         *  cache or from a source that re-resolves to it. */
        excludedUrls: Set<String> = emptySet(),
    ): ResolvedStream? {
        // Order is exactly the 设置 → 查看音源 list order; there is no
        // separate plugin/builtin priority setting.
        val rows = order
            .filter { it.enabled && providers[it.id] != null }
        if (rows.isEmpty()) {
            logger(
                RunLog.Level.WARN,
                "没有可用的音源（查看音源全关或无对应插件），跳过歌曲（${track.title}）",
            )
            return null
        }

        // Source order is part of the key: reordering 查看音源 must
        // not resurrect the old order's winner from cache.
        val cacheKey = "${track.key}|$quality|" +
            rows.joinToString(",") { it.id }
        matchCache[cacheKey]?.let { (at, cached) ->
            val row = rows.firstOrNull { it.id == cached.sourceToken }
            if (cached.url in excludedUrls) {
                // This exact stream already failed in the player:
                // the cached verdict is void, walk again for another.
                matchCache.remove(cacheKey)
            } else if (row != null && System.currentTimeMillis() - at < 10 * 60_000L) {
                logger(
                    RunLog.Level.INFO,
                    "音源匹配缓存命中（${row.name}，" +
                        "${(System.currentTimeMillis() - at) / 1000}s 前验证）：${track.title}",
                )
                onSourceSwitch(row)
                return cached
            }
            // Stale, or the winning source was disabled/deleted since:
            // never resurrect it from cache.
            matchCache.remove(cacheKey)
        }

        onSourceSwitch(rows.first())
        logger(
            RunLog.Level.INFO,
            "音源匹配开始：《${track.title}》共 ${rows.size} 个音源" +
                "（${rows.joinToString("→") { it.name }}）",
        )
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + totalBudgetMs
        // Detached supervisor scope: attempts are abandoned without
        // joining, so a thread blocked in a plugin fetch or a media
        // probe cannot stall selection. Caller cancellation is handled
        // explicitly below (the supervisor job severs parent linkage).
        val detached = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        val probeSemaphore = Semaphore(MAX_CONCURRENT_PROBES)
        val states = rows.map { AttemptState() }
        val jobs = rows.mapIndexed { index, row ->
            detached.launch {
                try {
                    states[index].candidate = attempt(
                        detached, probeSemaphore, index, row, track, quality, providers,
                        excludedUrls,
                    )
                } catch (e: CancellationException) {
                    // Abandoned after selection; nothing to record.
                } catch (e: Exception) {
                    logger(RunLog.Level.WARN, "音源失败（${row.name}）：${e.message}")
                } finally {
                    states[index].done = true
                }
            }
        }
        val winner = try {
            select(states, deadlineMs)
        } catch (e: CancellationException) {
            jobs.forEach { it.cancel() }
            throw e
        }
        jobs.forEach { it.cancel() }
        // Sources still pending when selection settled were abandoned,
        // not failed — say so, or the log shows a source that was
        // tried and then never heard from again.
        states.forEachIndexed { index, state ->
            if (!state.done) {
                logger(
                    RunLog.Level.INFO,
                    "音源未在预算内返回，已放弃（${rows[index].name}，" +
                        "已等 ${System.currentTimeMillis() - startMs}ms）",
                )
            }
        }
        val walkMs = System.currentTimeMillis() - startMs
        if (winner == null) {
            logger(
                RunLog.Level.ERROR,
                "灰歌音源链全部失败，跳过歌曲（${track.title}，整链耗时 ${walkMs}ms）",
            )
            return null
        }
        val resolved = ResolvedStream(winner.url, winner.row.id, winner.row.name)
        logger(
            RunLog.Level.INFO,
            "音源匹配成功（${winner.row.name}，该源耗时 " +
                "${winner.readyAtMs - startMs}ms，整链 ${walkMs}ms）：" +
                "${track.title} - ${track.artists}",
        )
        matchCache[cacheKey] = System.currentTimeMillis() to resolved
        if (winner.row.id != rows.first().id) {
            onSourceSwitch(winner.row)
        }
        return resolved
    }

    /** One source's full pipeline: resolve → static preview checks →
     *  stream probe. Null means definite failure; the walk moves on
     *  without waiting for anything else from this source. */
    private suspend fun attempt(
        detached: CoroutineScope,
        probeSemaphore: Semaphore,
        index: Int,
        row: AudioSourceItem,
        track: Track,
        quality: PluginQuality,
        providers: Map<String, GreySourceProvider>,
        excludedUrls: Set<String>,
    ): Candidate? {
        val attemptStartMs = System.currentTimeMillis()
        fun elapsedMs(): Long = System.currentTimeMillis() - attemptStartMs
        val resolveDeferred = detached.async {
            providers.getValue(row.id).resolve(track, quality)
        }
        val rawUrl = try {
            withTimeoutOrNull(perSourceTimeoutMs) { resolveDeferred.await() }
        } catch (e: CancellationException) {
            resolveDeferred.cancel()
            throw e
        } catch (e: Exception) {
            logger(
                RunLog.Level.WARN,
                "音源失败（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
            )
            return null
        }
        if (rawUrl == null) {
            if (!resolveDeferred.isCompleted) {
                resolveDeferred.cancel()
                logger(
                    RunLog.Level.WARN,
                    "音源超时跳过（${row.name}，超过 ${perSourceTimeoutMs}ms 未返回）",
                )
            } else {
                logger(
                    RunLog.Level.WARN,
                    "音源无可用结果，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
                )
            }
            return null
        }
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            logger(
                RunLog.Level.WARN,
                "音源返回空链接，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        // Upgrade http -> https instead of discarding (iOS does the
        // same for NetEase CDN links; cleartext is blocked app-wide,
        // so an http stream could never play as-is). A source that
        // only spoke http was rejected outright before, so this can
        // only rescue; the probe still validates the https result.
        // 汽水 CENC 整曲解密后是本地 file://（SodaAudioDecryptor
        // materialize），不是 http(s)：以前在这里被当非 http 链接
        // 丢弃，汽水同名腿解密成功也永远赢不了。本地文件存在且
        // 非空即整曲（试听在解密前已被汽水侧分类拒绝），直接验证
        // 通过，不走网络探测。
        if (trimmed.startsWith("file:", ignoreCase = true)) {
            if (trimmed in excludedUrls) {
                logger(
                    RunLog.Level.WARN,
                    "音源返回已证伪的坏流文件，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
                )
                return null
            }
            val local = java.io.File(
                android.net.Uri.parse(trimmed).path.orEmpty(),
            )
            if (!local.isFile || local.length() <= 0L) {
                logger(
                    RunLog.Level.WARN,
                    "音源返回的本地解密文件不存在/为空，跳过（${row.name}）",
                )
                return null
            }
            logger(
                RunLog.Level.INFO,
                "音源可用（${row.name}，本地解密整曲，耗时 ${elapsedMs()}ms）",
            )
            return Candidate(
                index, row, trimmed, Verdict.VALIDATED,
                System.currentTimeMillis(),
            )
        }
        val url = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) ->
                upgradeHttpUrl(trimmed)
            else -> {
                logger(
                    RunLog.Level.WARN,
                    "音源返回非 http(s) 链接，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
                )
                return null
            }
        }
        if (PreviewDetector.isPreviewUrl(url)) {
            logger(
                RunLog.Level.WARN,
                "音源返回试听链接，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        if (url in excludedUrls || trimmed in excludedUrls) {
            logger(
                RunLog.Level.WARN,
                "音源返回已证伪的坏流链接，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        val (verdict, reason) = probeSemaphore.withPermit {
            probeCandidate(detached, row, track, url, attemptStartMs)
        } ?: return null
        logger(
            RunLog.Level.INFO,
            "音源可用（${row.name}，" +
                "验证通过" +
                "，耗时 ${elapsedMs()}ms）：$reason",
        )
        return Candidate(index, row, url, verdict, System.currentTimeMillis())
    }

    /** Null = definite rejection (preview / dead stream); otherwise
     *  the candidate's verdict. Bounded by [probeTimeoutMs] enforced
     *  by abandonment, since probing blocks threads. */
    private suspend fun probeCandidate(
        detached: CoroutineScope,
        row: AudioSourceItem,
        track: Track,
        url: String,
        attemptStartMs: Long,
    ): Pair<Verdict, String>? {
        fun elapsedMs(): Long = System.currentTimeMillis() - attemptStartMs
        val customProbe = durationProbe
        if (customProbe != null) {
            val probeDeferred = detached.async { customProbe(url) }
            val durationMs = try {
                withTimeoutOrNull(probeTimeoutMs) { probeDeferred.await() }
            } catch (e: CancellationException) {
                probeDeferred.cancel()
                throw e
            } catch (e: Exception) {
                logger(
                    RunLog.Level.WARN,
                    "流探测异常，未验证不播，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
                )
                return null
            }
            if (durationMs == null) {
                probeDeferred.cancel()
                logger(
                    RunLog.Level.WARN,
                    "流探测无时长结果，未验证不播，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
                )
                return null
            }
            if (PreviewDetector.isPreviewDuration(track.durationMs, durationMs)) {
                logger(
                    RunLog.Level.WARN,
                    "音源返回试听时长，跳过（${row.name}，流时长 ${durationMs / 1000}s / " +
                        "原曲 ${track.durationMs / 1000}s，耗时 ${elapsedMs()}ms）",
                )
                return null
            }
            if (PreviewDetector.isDurationMismatch(track.durationMs, durationMs)) {
                logger(
                    RunLog.Level.WARN,
                    "音源时长与原曲不符，跳过（${row.name}，流时长 ${durationMs / 1000}s / " +
                        "原曲 ${track.durationMs / 1000}s，耗时 ${elapsedMs()}ms）",
                )
                return null
            }
            if (track.durationMs <= 0 && durationMs <= 65_000) {
                logger(
                    RunLog.Level.WARN,
                    "原曲时长未知且流较短，无法确认整曲，未验证不播，跳过（${row.name}）",
                )
                return null
            }
            return Verdict.VALIDATED to "流时长 ${durationMs / 1000}s 与原曲相符"
        }
        val probeDeferred = detached.async { StreamProbe.probe(url, track.durationMs) }
        val result = try {
            withTimeoutOrNull(probeTimeoutMs) { probeDeferred.await() }
        } catch (e: CancellationException) {
            probeDeferred.cancel()
            throw e
        } catch (e: Exception) {
            logger(
                RunLog.Level.WARN,
                "流探测异常，未验证不播，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
            )
            return null
        }
        if (result == null) {
            probeDeferred.cancel()
            logger(
                RunLog.Level.WARN,
                "流探测超时，未验证不播，跳过（${row.name}，超过 ${probeTimeoutMs}ms）",
            )
            return null
        }
        return when (result.verdict) {
            StreamProbe.Verdict.REJECTED -> {
                logger(
                    RunLog.Level.WARN,
                    "音源流不可用，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${result.reason}",
                )
                null
            }
            StreamProbe.Verdict.VALIDATED -> Verdict.VALIDATED to result.reason
            StreamProbe.Verdict.UNVALIDATED -> {
                logger(
                    RunLog.Level.WARN,
                    "音源流未验证不播，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${result.reason}",
                )
                null
            }
        }
    }

    /**
     * Selection loop implementing the class-doc rules. Polls attempt
     * completion; attempts themselves run fully concurrently as
     * prefetch, but a candidate may only win in strict list order:
     *
     * - earliest validated candidate whose every earlier source has
     *   settled wins immediately (unvalidated attempts settle as
     *   failures — an unverified stream is never played);
     * - with nothing validated once every source has settled, null;
     * - at the total-budget deadline, earliest validated (else null)
     *   is taken even if earlier sources are still pending — the
     *   single, bounded exception, so a hung head source cannot skip
     *   a playable track.
     */
    private suspend fun select(
        states: List<AttemptState>,
        deadlineMs: Long,
    ): Candidate? {
        while (true) {
            val now = System.currentTimeMillis()
            val candidates = states.mapNotNull { if (it.done) it.candidate else null }
            val pendingIndices = states.indices.filter { !states[it].done }
            val validated = candidates
                .filter { it.verdict == Verdict.VALIDATED }
                .minByOrNull { it.index }
            if (validated != null &&
                pendingIndices.none { it < validated.index }
            ) {
                return validated
            }
            if (pendingIndices.isEmpty()) {
                // Every source settled and none validated (validated
                // is handled above): skip the track, never fall back
                // to an unverified stream.
                return null
            }
            if (now >= deadlineMs) {
                return validated
            }
            delay(SELECT_POLL_MS)
        }
    }

    companion object {
        /** Validated matches, keyed by track+quality+source order;
         *  streams expire, so entries live 10 minutes. Only validated
         *  streams are ever cached or played. Process-wide (see
         *  class note). A stream that later fails in the player must
         *  be evicted via [invalidate] / excludedUrls, or the next
         *  play resurrects the same dead URL for 10 minutes. */
        private val matchCache =
            java.util.concurrent.ConcurrentHashMap<String, Pair<Long, ResolvedStream>>()

        /** Drops every cached match for [trackKey] (any quality /
         *  source order). Call when the player proves a resolved
         *  stream bad, so a retry re-walks instead of replaying it. */
        fun invalidate(trackKey: String) {
            val prefix = "$trackKey|"
            matchCache.keys.removeAll { it.startsWith(prefix) }
        }

        private const val MAX_CONCURRENT_PROBES = 6
        private const val SELECT_POLL_MS = 50L

        /**
         * Builds the provider map for the plugin leg from the manager's
         * current list. The coordinator merges in builtin legs:
         * `providers = AudioSourceScheduler.pluginProviders(manager, runtime) + builtinProviders`
         */
        fun pluginProviders(
            manager: PluginManager,
            runtime: PluginRuntime,
        ): Map<String, GreySourceProvider> =
            manager.plugins.value
                .filter { PluginCapability.AUDIO_SOURCE in it.manifest.capabilities }
                .associate { plugin ->
                    PluginAudioSources.token(plugin.id) to
                        PluginGreySource(plugin, runtime)
                }
    }
}
