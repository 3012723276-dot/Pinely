package dev.yuxinqiao.kumone.data.plugins

import dev.yuxinqiao.kumone.data.AudioSourceItem
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Grey-track audio-source scheduler: when a track has no VIP/full
 * stream on its own platform, try the 设置 → 查看音源 sources
 * **strictly one at a time, in list order** (user rule: 按查看音源
 * 顺序依次试) until one yields a playable stream. Every leg is
 * serial — including side-effect-free ones: the old design asked
 * every source concurrently and only *selected* in order, which
 * still sent the song to every plugin/platform, burned one-time
 * URLs and hammered accounts even when the head source would
 * have won alone.
 *
 * A candidate is validated before it can win: https (http
 * upgraded), no literal private/loopback host in any spelling,
 * no preview URL markers, and a single-request stream probe
 * ([StreamProbe]). A `file://` result is only ever accepted from
 * the built-in 汽水 leg and only inside the Soda decrypted-cache
 * directory (canonical-path checked): a plugin returning an
 * arbitrary local file must never bypass validation.
 *
 * Budgets: [perSourceTimeoutMs] per source, [probeTimeoutMs] per
 * probe, [totalBudgetMs] for the whole serial walk. A source
 * that times out or fails is skipped for the next in order; the
 * track is skipped only when every source failed or the total
 * budget ran out.
 *
 * `onSourceSwitch` fires as each source's turn starts, so the UI
 * can show 「已切换到 X 音源」 (user rule: source switches must be
 * announced).
 */

/** A stream one source resolved and the scheduler validated. */
data class ResolvedStream(
    val url: String,
    /** 查看音源 token of the winning source (`builtin:…` / `plugin:<id>`). */
    val sourceToken: String,
    val displayName: String,
    /**
     * The actual track on the serving platform when a builtin
     * cross-platform leg （QQ/汽水同名匹配） produced the stream:
     * dual duration reporting credits BOTH the queue track's
     * platform and this serving track's platform. Null for
     * plugin / pyncmd / 酷狗酷我 legs — no platform attribution,
     * only the queue platform is reported.
     */
    val servingTrack: Track? = null,
)

/** One leg's raw result before scheduler validation. */
data class GreyResolution(
    val url: String,
    val servingTrack: Track? = null,
)

/**
 * One leg of the grey-track chain. Implementations: [PluginGreySource]
 * for plugins; the coordinator wraps QQ / 汽水 / pyncmd / 酷狗酷我
 * same-name matching in [LambdaGreySource]. Returning null (or
 * throwing) means "cannot serve this track".
 */
interface GreySourceProvider {
    val token: String
    val displayName: String
    suspend fun resolve(
        track: Track,
        quality: PluginQuality,
    ): GreyResolution?
}

/** Adapter for builtin sources the coordinator already has as lambdas. */
class LambdaGreySource(
    override val token: String,
    override val displayName: String,
    private val block: suspend (Track, PluginQuality) -> GreyResolution?,
) : GreySourceProvider {
    override suspend fun resolve(
        track: Track,
        quality: PluginQuality,
    ): GreyResolution? = block(track, quality)
}

/** Plugin leg: enabled state is checked by the scheduler (row switch)
 *  and here (plugin switch) — both must be on, iOS parity. */
class PluginGreySource(
    private val plugin: InstalledPlugin,
    private val runtime: PluginRuntime,
) : GreySourceProvider {
    override val token: String = PluginAudioSources.token(plugin.id)
    override val displayName: String = plugin.manifest.name

    override suspend fun resolve(
        track: Track,
        quality: PluginQuality,
    ): GreyResolution? {
        if (!plugin.isEnabled) return null
        if (PluginCapability.AUDIO_SOURCE !in plugin.manifest.capabilities) return null
        // 第三方插件无平台归属: servingTrack 留空, 双路报时长
        // 只记队列平台。
        return runtime.resolveAudioSource(plugin, track, quality)
            ?.url?.let { GreyResolution(it) }
    }
}

class AudioSourceScheduler(
    /** Budget for one source's resolve step. Dialen's own single
     *  request timeout is 9 s plus a 5 s link verify, walked over
     *  fallback lines; 20 s lets one slow line + verify + a
     *  fallback finish (iOS gives each plugin a 30 s watchdog). */
    private val perSourceTimeoutMs: Long = 20_000,
    /** Budget for the whole serial walk. Serial order means the
     *  worst case is the sum of the legs actually tried, so this
     *  must cover several slow-but-healthy sources; it still caps
     *  a walk where every source hangs. */
    private val totalBudgetMs: Long = 75_000,
    /** Budget for one stream probe. */
    private val probeTimeoutMs: Long = 2_500,
    /**
     * Optional duration probe replacing the built-in [StreamProbe]
     * verdict: a returned duration is checked for preview/mismatch,
     * null / throwing / timing out rejects the candidate.
     */
    private val durationProbe: (suspend (String) -> Long?)? = null,
    /** Run-log sink with level. */
    private val logger: (RunLog.Level, String) -> Unit = { _, _ -> },
) {
    /**
     * Tries each enabled row of [order] serially (see class doc).
     * [providers] maps 查看音源 tokens to legs; rows without a
     * provider are skipped. [cacheScope] must capture everything
     * outside [order] that changes the answer — master switches
     * and the active account per platform — or a cached winner
     * resurrects after the user toggles a switch / switches
     * account. Returns the winning stream, or null when every
     * source failed.
     */
    suspend fun resolve(
        track: Track,
        quality: PluginQuality,
        order: List<AudioSourceItem>,
        providers: Map<String, GreySourceProvider>,
        onSourceSwitch: (AudioSourceItem) -> Unit = {},
        excludedUrls: Set<String> = emptySet(),
        cacheScope: String = "",
    ): ResolvedStream? {
        val rows = order.filter { it.enabled && providers[it.id] != null }
        if (rows.isEmpty()) {
            logger(
                RunLog.Level.WARN,
                "没有可用的音源（查看音源全关或无对应插件），跳过歌曲（${track.title}）",
            )
            return null
        }

        // Key: track + quality + full row list with switch states
        // (not just the enabled subset) + caller scope (master
        // switches / accounts). Reordering or toggling anything
        // must not resurrect the old winner.
        val cacheKey = "${track.key}|$quality|$cacheScope|" +
            order.joinToString(",") { "${it.id}:${if (it.enabled) 1 else 0}" }
        synchronized(matchCache) {
            matchCache[cacheKey]?.let { (at, cached) ->
                val row = rows.firstOrNull { it.id == cached.sourceToken }
                if (cached.url in excludedUrls || row == null ||
                    System.currentTimeMillis() - at >= CACHE_TTL_MS
                ) {
                    matchCache.remove(cacheKey)
                } else {
                    logger(
                        RunLog.Level.INFO,
                        "音源匹配缓存命中（${row.name}，" +
                            "${(System.currentTimeMillis() - at) / 1000}s 前验证）：${track.title}",
                    )
                    onSourceSwitch(row)
                    return cached
                }
            }
        }

        logger(
            RunLog.Level.INFO,
            "音源匹配开始：《${track.title}》共 ${rows.size} 个音源" +
                "（${rows.joinToString("→") { it.name }}，依次试）",
        )
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + totalBudgetMs
        for (row in rows) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0) {
                logger(
                    RunLog.Level.WARN,
                    "音源匹配总预算耗尽，未试 ${row.name} 起的音源：《${track.title}》",
                )
                break
            }
            onSourceSwitch(row)
            val attemptResult = attempt(
                row, track, quality, providers, excludedUrls,
                budgetMs = minOf(perSourceTimeoutMs, remainingMs),
            ) ?: continue
            val resolved = ResolvedStream(
                attemptResult.url, row.id, row.name,
                servingTrack = attemptResult.servingTrack,
            )
            logger(
                RunLog.Level.INFO,
                "音源匹配成功（${row.name}，整链 " +
                    "${System.currentTimeMillis() - startMs}ms）：${track.title}",
            )
            synchronized(matchCache) {
                // Drop expired entries opportunistically; the LRU
                // cap bounds the rest.
                val now = System.currentTimeMillis()
                matchCache.entries.removeAll { now - it.value.first >= CACHE_TTL_MS }
                matchCache[cacheKey] = now to resolved
            }
            return resolved
        }
        logger(
            RunLog.Level.ERROR,
            "灰歌音源链全部失败，跳过歌曲（${track.title}，整链耗时 " +
                "${System.currentTimeMillis() - startMs}ms）",
        )
        return null
    }

    /** One source's pipeline: resolve → static checks → probe.
     *  Null means definite failure; the walk moves to the next
     *  source in order. Cancellation always propagates. */
    private suspend fun attempt(
        row: AudioSourceItem,
        track: Track,
        quality: PluginQuality,
        providers: Map<String, GreySourceProvider>,
        excludedUrls: Set<String>,
        budgetMs: Long,
    ): GreyResolution? {
        val attemptStartMs = System.currentTimeMillis()
        fun elapsedMs(): Long = System.currentTimeMillis() - attemptStartMs
        val raw = try {
            withTimeoutOrNull(budgetMs) {
                providers.getValue(row.id).resolve(track, quality)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger(
                RunLog.Level.WARN,
                "音源失败（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
            )
            return null
        }
        if (raw == null) {
            logger(
                RunLog.Level.WARN,
                "音源无可用结果或超时，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        val trimmed = raw.url.trim()
        if (trimmed.isEmpty()) {
            logger(RunLog.Level.WARN, "音源返回空链接，跳过（${row.name}）")
            return null
        }
        if (trimmed in excludedUrls) {
            logger(
                RunLog.Level.WARN,
                "音源返回已证伪的坏流，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        // Local files: ONLY the built-in 汽水 leg may hand back a
        // decrypted file, and only from inside the Soda decrypted
        // cache directory (canonical check, no symlink escape).
        // A plugin (or any other leg) returning file:// used to
        // bypass every validation and play arbitrary local files.
        if (trimmed.startsWith("file:", ignoreCase = true)) {
            if (row.id != SODA_BUILTIN_TOKEN ||
                !isSodaDecryptedFile(trimmed)
            ) {
                logger(
                    RunLog.Level.WARN,
                    "音源返回非汽水解密目录的本地文件，拒绝（${row.name}）",
                )
                return null
            }
            logger(
                RunLog.Level.INFO,
                "音源可用（${row.name}，本地解密整曲，耗时 ${elapsedMs()}ms）",
            )
            return GreyResolution(trimmed, raw.servingTrack)
        }
        val url = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) ->
                upgradeHttpUrl(trimmed)
            else -> {
                logger(
                    RunLog.Level.WARN,
                    "音源返回非 http(s) 链接，跳过（${row.name}）",
                )
                return null
            }
        }
        if (PrivateHostGuard.isPrivateUrl(url)) {
            logger(
                RunLog.Level.WARN,
                "音源返回私有/回环地址，拒绝（${row.name}）",
            )
            return null
        }
        if (PreviewDetector.isPreviewUrl(url)) {
            logger(
                RunLog.Level.WARN,
                "音源返回试听链接，跳过（${row.name}，耗时 ${elapsedMs()}ms）",
            )
            return null
        }
        if (url in excludedUrls) {
            logger(RunLog.Level.WARN, "音源返回已证伪的坏流链接，跳过（${row.name}）")
            return null
        }
        val reason = probeCandidate(row, track, url, ::elapsedMs) ?: return null
        logger(
            RunLog.Level.INFO,
            "音源可用（${row.name}，验证通过，耗时 ${elapsedMs()}ms）：$reason",
        )
        return GreyResolution(url, raw.servingTrack)
    }

    /** Canonical-path check: the file must be a direct child of a
     *  `PinelySodaDecrypted` directory (the Soda decryptor's cache
     *  dir under cacheDir), a real non-empty .m4a, with no symlink
     *  hop out of that directory. */
    private fun isSodaDecryptedFile(fileUrl: String): Boolean {
        val path = runCatching {
            android.net.Uri.parse(fileUrl).path
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        val file = java.io.File(path)
        val canonical = runCatching { file.canonicalFile }.getOrNull()
            ?: return false
        val parent = canonical.parentFile ?: return false
        return parent.name == "PinelySodaDecrypted" &&
            canonical.name.endsWith(".m4a", ignoreCase = true) &&
            canonical.isFile && canonical.length() > 0L
    }

    /** Null = definite rejection; otherwise a short reason. */
    private suspend fun probeCandidate(
        row: AudioSourceItem,
        track: Track,
        url: String,
        elapsedMs: () -> Long,
    ): String? {
        val customProbe = durationProbe
        if (customProbe != null) {
            val durationMs = try {
                withTimeoutOrNull(probeTimeoutMs) { customProbe(url) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger(
                    RunLog.Level.WARN,
                    "流探测异常，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
                )
                return null
            }
            if (durationMs == null) {
                logger(RunLog.Level.WARN, "流探测无时长结果，跳过（${row.name}）")
                return null
            }
            if (PreviewDetector.isPreviewDuration(track.durationMs, durationMs) ||
                PreviewDetector.isDurationMismatch(track.durationMs, durationMs)
            ) {
                logger(
                    RunLog.Level.WARN,
                    "音源时长与原曲不符，跳过（${row.name}，流时长 " +
                        "${durationMs / 1000}s / 原曲 ${track.durationMs / 1000}s）",
                )
                return null
            }
            return "流时长 ${durationMs / 1000}s 与原曲相符"
        }
        val result = try {
            withTimeoutOrNull(probeTimeoutMs) {
                StreamProbe.probe(url, track.durationMs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger(
                RunLog.Level.WARN,
                "流探测异常，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${e.message}",
            )
            return null
        }
        if (result == null) {
            logger(
                RunLog.Level.WARN,
                "流探测超时，跳过（${row.name}，超过 ${probeTimeoutMs}ms）",
            )
            return null
        }
        return when (result.verdict) {
            StreamProbe.Verdict.VALIDATED -> result.reason
            else -> {
                logger(
                    RunLog.Level.WARN,
                    "音源流不可用，跳过（${row.name}，耗时 ${elapsedMs()}ms）：${result.reason}",
                )
                null
            }
        }
    }

    companion object {
        private const val SODA_BUILTIN_TOKEN = "builtin:qishui"
        private const val CACHE_TTL_MS = 10 * 60_000L
        private const val CACHE_MAX_ENTRIES = 128

        /** Validated matches, process-wide, LRU-bounded (the old
         *  ConcurrentHashMap grew without limit). Keyed by
         *  track+quality+switches/accounts+row order; streams
         *  expire, so entries live 10 minutes. */
        private val matchCache =
            object : LinkedHashMap<String, Pair<Long, ResolvedStream>>(
                16, 0.75f, true,
            ) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, Pair<Long, ResolvedStream>>,
                ): Boolean = size > CACHE_MAX_ENTRIES
            }

        /** Drops every cached match for [trackKey]. Call when the
         *  player proves a resolved stream bad. */
        fun invalidate(trackKey: String) {
            val prefix = "$trackKey|"
            synchronized(matchCache) {
                matchCache.keys.removeAll { it.startsWith(prefix) }
            }
        }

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
