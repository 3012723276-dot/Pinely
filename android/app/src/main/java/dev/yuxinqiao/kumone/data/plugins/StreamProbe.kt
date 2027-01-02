package dev.yuxinqiao.kumone.data.plugins

import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Stream sanity probe for the grey-track chain: one ranged GET
 * proving the candidate URL is a live https audio stream (not a
 * 403/404, not an HTML/JSON error page served with 200, not an
 * empty/truncated body, not a private/loopback address in any
 * spelling — initial URL and every redirect hop alike).
 *
 * Deliberately NOT a preview-duration detector (user decision:
 * 试听漏检不管, no duration thresholds): the old probe also ran
 * MediaMetadataRetriever concurrently, i.e. a SECOND request
 * against the same signed URL, which burned one-time URLs and
 * spawned an unbounded daemon thread per candidate. Now exactly
 * one request is made, concurrency is capped, results are cached
 * briefly so a re-probe of the same signed URL never re-requests
 * it, and cancellation/timeout disconnects the socket.
 */
internal object StreamProbe {

    enum class Verdict { VALIDATED, UNVALIDATED, REJECTED }

    data class Result(
        val verdict: Verdict,
        val durationMs: Long? = null,
        val reason: String = "",
    )

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Pinely/0.1.1"
    private const val PROBE_BUDGET_MS = 2_500
    private const val CONNECT_TIMEOUT_MS = 1_000
    private const val MAX_PROBE_BYTES = 64 * 1024
    /** A full song is never this small; below it the body is empty/truncated. */
    private const val MIN_STREAM_BYTES = 32L * 1024
    private const val MAX_CONCURRENT_PROBES = 4
    private const val CACHE_MAX_ENTRIES = 64
    private const val CACHE_TTL_MS = 5 * 60_000L

    private val probeSemaphore = Semaphore(MAX_CONCURRENT_PROBES)

    // Bounded LRU of settled verdicts keyed by URL hash: probing
    // the same signed/one-time URL twice must not request it twice.
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, Pair<Long, Result>>(
        16, 0.75f, true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Pair<Long, Result>>,
        ): Boolean = size > CACHE_MAX_ENTRIES
    }

    suspend fun probe(url: String, trackDurationMs: Long): Result {
        val cacheKey = url.hashCode().toString() + "|" + url.length
        synchronized(cacheLock) {
            cache[cacheKey]?.let { (at, result) ->
                if (System.currentTimeMillis() - at < CACHE_TTL_MS) {
                    return result
                }
                cache.remove(cacheKey)
            }
        }
        val activeConnection =
            java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        val result = try {
            withTimeoutOrNull(PROBE_BUDGET_MS.toLong()) {
                probeSemaphore.withPermit {
                    coroutineScope {
                        val work = async(Dispatchers.IO) {
                            probeBlocking(url, trackDurationMs, activeConnection)
                        }
                        work.invokeOnCompletion { cause ->
                            if (cause is CancellationException) {
                                runCatching {
                                    activeConnection.get()?.disconnect()
                                }
                            }
                        }
                        work.await()
                    }
                }
            } ?: run {
                runCatching { activeConnection.get()?.disconnect() }
                Result(Verdict.UNVALIDATED, reason = "流探测超时")
            }
        } catch (e: CancellationException) {
            runCatching { activeConnection.get()?.disconnect() }
            throw e
        }
        // Only settled verdicts are cached; a transient network
        // failure (UNVALIDATED) may heal and must be re-probed.
        if (result.verdict != Verdict.UNVALIDATED) {
            synchronized(cacheLock) {
                cache[cacheKey] = System.currentTimeMillis() to result
            }
        }
        return result
    }

    private fun probeBlocking(
        url: String,
        trackDurationMs: Long,
        activeConnection: java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>,
    ): Result {
        val deadlineMs = System.currentTimeMillis() + PROBE_BUDGET_MS
        var connection: HttpURLConnection? = null
        try {
            var currentUrl = upgradeHttpUrl(url)
            var status = -1
            for (hop in 0..3) {
                if (PrivateHostGuard.isPrivateUrl(currentUrl)) {
                    return rejected("流地址为私有/回环地址")
                }
                connection?.disconnect()
                connection = open(currentUrl, deadlineMs)
                activeConnection.set(connection)
                status = connection.responseCode
                if (status !in 300..399) break
                val location = connection.getHeaderField("Location").orEmpty()
                if (location.isEmpty() || hop == 3) {
                    return rejected("流重定向无法跟随（HTTP $status）")
                }
                currentUrl = upgradeHttpUrl(
                    URL(URL(currentUrl), location).toString(),
                )
            }
            val conn = connection ?: return rejected("流地址无效")
            if (status == 416) {
                return Result(Verdict.UNVALIDATED, reason = "流探测 Range 不被接受")
            }
            if (status >= 400) {
                return if (status == 404 || status == 410) {
                    rejected("流探测 HTTP $status")
                } else {
                    Result(Verdict.UNVALIDATED, reason = "流探测 HTTP $status")
                }
            }
            if (!conn.url.protocol.equals("https", ignoreCase = true)) {
                return rejected("流最终地址非 https")
            }
            if (PrivateHostGuard.isPrivateHost(conn.url.host.orEmpty())) {
                return rejected("流最终地址为私有/回环地址")
            }
            val body = readCapped(conn)
            if (body.isEmpty()) return rejected("空流")
            val contentType = conn.contentType?.lowercase().orEmpty()
            val path = conn.url.path?.lowercase().orEmpty()
            val head = body.toString(Charsets.UTF_8)
            val isPlaylist = "mpegurl" in contentType ||
                path.endsWith(".m3u8") ||
                head.trimStart().startsWith("#EXTM3U")
            if (isPlaylist) {
                // Segments must also be public https; the playlist
                // itself answering is enough otherwise.
                val segment = head.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                if (segment != null) {
                    val segmentUrl = runCatching {
                        URL(conn.url, segment).toString()
                    }.getOrNull()
                    if (segmentUrl == null ||
                        PrivateHostGuard.isPrivateUrl(segmentUrl)
                    ) {
                        return rejected("流分片地址为私有/回环地址")
                    }
                }
                return Result(Verdict.VALIDATED, reason = "HLS 播放列表可达")
            }
            if (isErrorPage(contentType, body)) {
                return rejected("流返回错误页（$contentType）")
            }
            val totalBytes = totalBytes(conn)
            if (totalBytes != null && totalBytes < MIN_STREAM_BYTES &&
                trackDurationMs > 60_000
            ) {
                return rejected("流体积异常小（$totalBytes 字节）")
            }
            return Result(Verdict.VALIDATED, reason = "流可达")
        } catch (e: MalformedURLException) {
            return rejected("流地址无效")
        } catch (e: Exception) {
            return Result(
                Verdict.UNVALIDATED,
                reason = "流探测异常（${e.javaClass.simpleName}）",
            )
        } finally {
            activeConnection.compareAndSet(connection, null)
            runCatching { connection?.disconnect() }
        }
    }

    private fun rejected(reason: String): Result =
        Result(Verdict.REJECTED, reason = reason)

    private fun open(url: String, deadlineMs: Long): HttpURLConnection {
        val remaining = (deadlineMs - System.currentTimeMillis())
            .toInt().coerceAtLeast(1)
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = minOf(remaining, CONNECT_TIMEOUT_MS)
            readTimeout = remaining
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Range", "bytes=0-${MAX_PROBE_BYTES - 1}")
        }
    }

    private fun readCapped(connection: HttpURLConnection): ByteArray {
        val stream = connection.inputStream ?: return ByteArray(0)
        return stream.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (buffer.size() < MAX_PROBE_BYTES) {
                val read = input.read(
                    chunk, 0,
                    minOf(chunk.size, MAX_PROBE_BYTES - buffer.size()),
                )
                if (read < 0) break
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        }
    }

    private fun isErrorPage(contentType: String, body: ByteArray): Boolean {
        if ("text/html" in contentType || "application/json" in contentType ||
            "application/xml" in contentType || "text/xml" in contentType ||
            contentType.startsWith("image/")
        ) {
            return true
        }
        val first = body.firstOrNull { it > ' '.code.toByte() } ?: return true
        return first == '<'.code.toByte() || first == '{'.code.toByte()
    }

    private fun totalBytes(connection: HttpURLConnection): Long? {
        val range = connection.getHeaderField("Content-Range")
        if (!range.isNullOrEmpty()) {
            range.substringAfterLast('/', "")
                .toLongOrNull()?.takeIf { it > 0 }?.let { return it }
        }
        if (connection.responseCode == 206) return null
        return connection.contentLengthLong.takeIf { it > 0 }
    }
}
