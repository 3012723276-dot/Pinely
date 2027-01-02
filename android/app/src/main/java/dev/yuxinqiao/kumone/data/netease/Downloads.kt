package dev.yuxinqiao.kumone.data.netease

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import dev.yuxinqiao.kumone.data.AppSettings
import dev.yuxinqiao.kumone.data.DurableStore
import dev.yuxinqiao.kumone.data.AudioCacheLimit
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import dev.yuxinqiao.kumone.data.plugins.PreviewDetector
import dev.yuxinqiao.kumone.data.plugins.upgradeHttpUrl
import dev.yuxinqiao.kumone.data.userFacingMessage
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Download / offline management + local-music scanning.
 *
 * Downloads land in `filesDir/downloads/` with a JSON index
 * (`downloads/index.json`), mirroring the iOS DownloadManager catalog idea
 * (status machine + persisted index) at Android scale: queue -> resolving ->
 * downloading (progress, pause keeps the `.part` file, resume uses HTTP
 * Range when the CDN honours it) -> complete / failed / paused.
 *
 * The playable URL comes from an injected resolver so the grey-track rule
 * stays in one place: coordinator wires `NeteaseRepository.resolvePlayback`
 * (full track via source chain, never a preview) for 网易云 and the B/C
 * clients for QQ/汽水.
 */

enum class DownloadStatus(val label: String) {
    QUEUED("排队中"),
    RESOLVING("获取下载地址"),
    DOWNLOADING("下载中"),
    PAUSED("已暂停"),
    COMPLETE("已下载"),
    FAILED("下载失败"),
    ;

    val isWorking: Boolean get() = this == RESOLVING || this == DOWNLOADING
    val canResume: Boolean get() = this == PAUSED || this == FAILED
}

data class DownloadRecord(
    val track: Track,
    val status: DownloadStatus,
    /** File name inside the downloads directory (complete file). */
    val fileName: String,
    val receivedBytes: Long = 0L,
    val expectedBytes: Long = 0L,
    val quality: String = "standard",
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    /** Owning transfer's part-file token: each job writes its own
     *  `<file>.part.<token>`, so a cancelled old job can never
     *  write into a re-download's part file. */
    val partToken: String? = null,
) {
    val progress: Float?
        get() = if (expectedBytes > 0L) {
            (receivedBytes.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }

    val isDownloaded: Boolean get() = status == DownloadStatus.COMPLETE
}

class DownloadManager(
    context: Context,
    /** Resolves a full-track downloadable URL (never a preview). */
    private val urlResolver: suspend (Track) -> String,
) {
    private val appContext = context.applicationContext
    private val directory = File(
        appContext.filesDir, "downloads",
    ).apply { mkdirs() }
    private val indexFile = File(directory, "index.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // jobs/jobTokens guarded by jobsLock: enqueue/pause/delete run on
    // UI threads while job finally-blocks run on IO. The token tells
    // a finishing job whether it is still the registered one — the
    // old unconditional jobs.remove(key) in finally could unregister
    // a successor job (pause+resume), after which pause() no longer
    // cancelled anything and the download completed over the pause.
    private val jobsLock = Any()
    private val jobs = mutableMapOf<String, Job>()
    private val jobTokens = mutableMapOf<String, Any>()
    private val activeConnections =
        mutableMapOf<String, HttpURLConnection>()
    private val persistLock = Any()
    // 下载全部 used to launch every transfer at once (a whole
    // playlist = hundreds of sockets/files). Cap real transfers;
    // the rest stay QUEUED until a slot frees.
    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)

    private val _records = MutableStateFlow(loadIndex())
    /** All download records, newest first. 已下载列表 = filter isDownloaded. */
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

    init {
        // 存储自动上限: trim the song cache to its effective limit
        // (automatic = iOS AutomaticCacheLimit formula, manual = stored
        // size) whenever the download/cache layer first comes up, so
        // over-limit caches are cleaned oldest-first without waiting
        // for a visit to 设置 → 存储空间. Downloads themselves are
        // never evicted (see AudioCacheLimit).
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                AudioCacheLimit.enforceCurrentLimit(
                    appContext,
                    AppSettings(appContext),
                )
            }
        }
    }

    fun downloaded(): List<DownloadRecord> =
        _records.value.filter {
            it.isDownloaded && fileFor(it).exists() && fileFor(it).length() > 0L
        }

    fun recordFor(track: Track): DownloadRecord? =
        _records.value.firstOrNull { it.track.key == track.key }

    fun isDownloaded(track: Track): Boolean =
        recordFor(track)?.let {
            it.isDownloaded && fileFor(it).exists() && fileFor(it).length() > 0L
        } == true

    /** Local file for offline playback, or null when not downloaded. */
    fun localFile(track: Track): File? =
        recordFor(track)?.takeIf { it.isDownloaded }
            ?.let { fileFor(it) }?.takeIf { it.exists() && it.length() > 0L }

    fun localUri(track: Track): Uri? = localFile(track)?.let { Uri.fromFile(it) }

    fun totalBytes(): Long = downloaded().sumOf { fileFor(it).length() }

    /**
     * Queue (or resume) a download. No-op when already complete or working.
     * Returns the record as queued.
     */
    fun enqueue(track: Track, quality: String = "standard"): DownloadRecord {
        val existing = recordFor(track)
        if (existing != null &&
            (existing.status.isWorking ||
                existing.status == DownloadStatus.QUEUED)
        ) {
            return existing
        }
        if (existing != null && existing.isDownloaded &&
            fileFor(existing).exists() && fileFor(existing).length() > 0L
        ) {
            return existing
        }
        // COMPLETE on paper but the file is gone/empty (假完成 from an
        // interrupted rename, cache cleaners): fall through and
        // re-download instead of no-oping forever.
        val record = (existing ?: DownloadRecord(
            track = track,
            status = DownloadStatus.QUEUED,
            fileName = fileNameFor(track),
            quality = quality,
        )).copy(
            status = DownloadStatus.QUEUED,
            quality = quality,
            errorMessage = null,
            // A quality change invalidates the .part binding; the
            // transfer checks the sidecar meta and restarts clean
            // instead of appending a different encode onto old bytes.
            receivedBytes = if (existing?.quality == quality) {
                existing.receivedBytes
            } else {
                0L
            },
        )
        upsert(record)
        // Throttled: 下载全部 enqueues a whole playlist at once.
        RunLog.logThrottled(
            RunLog.Level.INFO, "download", "download-start",
            "下载开始：《${track.title}》（${track.platform.displayName}）",
            intervalMs = 3_000L,
        )
        startJob(record)
        return record
    }

    fun enqueueAll(tracks: List<Track>, quality: String = "standard") {
        tracks.forEach { enqueue(it, quality) }
    }

    /** Pause: cancels the transfer, keeps the `.part` file for resume. */
    fun pause(track: Track) {
        // Disconnect first: cancel alone leaves a blocked read
        // holding the part file until readTimeout.
        synchronized(jobsLock) { activeConnections.remove(track.key) }
            ?.disconnect()
        synchronized(jobsLock) {
            jobTokens.remove(track.key)
            jobs.remove(track.key)
        }?.cancel()
        recordFor(track)?.let { record ->
            if (record.status.isWorking || record.status == DownloadStatus.QUEUED) {
                upsert(record.copy(status = DownloadStatus.PAUSED))
            }
        }
    }

    fun resume(track: Track) {
        val record = recordFor(track) ?: return
        if (record.status.canResume) enqueue(record.track, record.quality)
    }

    /** Remove the record and its files (complete + partial). */
    fun delete(track: Track) {
        synchronized(jobsLock) { activeConnections.remove(track.key) }
            ?.disconnect()
        synchronized(jobsLock) {
            jobTokens.remove(track.key)
            jobs.remove(track.key)
        }?.cancel()
        recordFor(track)?.let { record ->
            fileFor(record).delete()
            // Only this record's token part (+ legacy canonical):
            // a successor job's part must survive the delete.
            partFileFor(record).delete()
            metaFileFor(record).delete()
            File(directory, record.fileName + ".part").delete()
            File(directory, record.fileName + ".part.meta").delete()
        }
        _records.update { list -> list.filterNot { it.track.key == track.key } }
        persist()
    }

    fun deleteAll() {
        val running = synchronized(jobsLock) {
            jobs.values.toList().also {
                jobs.clear()
                jobTokens.clear()
            }
        }
        synchronized(jobsLock) {
            activeConnections.values.forEach { it.disconnect() }
            activeConnections.clear()
        }
        running.forEach { it.cancel() }
        _records.value.forEach { record ->
            fileFor(record).delete()
            partFileFor(record).delete()
            metaFileFor(record).delete()
            File(directory, record.fileName + ".part").delete()
            File(directory, record.fileName + ".part.meta").delete()
        }
        _records.value = emptyList()
        persist()
    }

    private fun startJob(record: DownloadRecord) {
        val token = Any()
        val adoptToken = record.partToken
        val jobRecord = record.copy(
            partToken = java.util.UUID.randomUUID().toString(),
        )
        upsert(jobRecord)
        val previous = synchronized(jobsLock) {
            jobTokens[record.track.key] = token
            jobs.remove(record.track.key)
        }
        synchronized(jobsLock) {
            activeConnections.remove(record.track.key)
        }?.disconnect()
        previous?.cancel()
        val job = scope.launch {
            try {
                // Concurrency cap: excess downloads stay QUEUED here
                // instead of all transferring at once.
                downloadSemaphore.withPermit {
                    download(jobRecord, token, adoptToken)
                }
            } catch (error: CancellationException) {
                // pause()/delete() already updated the record.
                throw error
            } catch (error: Throwable) {
                RunLog.error(
                    "download",
                    "下载失败：《${record.track.title}》" +
                        "（${record.track.platform.displayName}）",
                    error,
                )
                // Only the still-registered job may mark FAILED; a
                // superseded/deleted job must not resurrect a record.
                if (isCurrentJob(record.track.key, token)) {
                    recordFor(record.track)?.let { current ->
                        if (current.status != DownloadStatus.PAUSED) {
                            upsert(
                                current.copy(
                                    status = DownloadStatus.FAILED,
                                    errorMessage = userFacingMessage(
                                        error, "下载失败，请检查网络后重试",
                                    ),
                                ),
                            )
                        }
                    }
                }
            } finally {
                synchronized(jobsLock) {
                    if (jobTokens[record.track.key] === token) {
                        jobTokens.remove(record.track.key)
                        jobs.remove(record.track.key)
                    }
                }
            }
        }
        synchronized(jobsLock) {
            // Register only if nobody superseded us in between.
            if (jobTokens[record.track.key] === token) {
                jobs[record.track.key] = job
            } else {
                job.cancel()
            }
        }
    }

    private fun isCurrentJob(trackKey: String, token: Any): Boolean =
        synchronized(jobsLock) { jobTokens[trackKey] === token }

    /** Sidecar binding for a `.part` file: which track/quality/encode
     *  its bytes belong to. Resume re-resolves a fresh signed URL
     *  every time, so the URL itself cannot be the binding — track +
     *  quality + expected size + ETag/Last-Modified are. Appending a
     *  different encode onto old bytes produced a corrupt Frankenfile
     *  that still reported COMPLETE. */
    private data class PartMeta(
        val trackKey: String,
        val quality: String,
        val expectedBytes: Long,
        val etag: String?,
        val lastModified: String?,
    )

    private fun metaFileFor(record: DownloadRecord): File =
        File(directory, partFileFor(record).name + ".meta")

    /** Resume adoption: move the previous job's part (or the
     *  legacy canonical .part) onto this job's token part. */
    private fun adoptPartFile(record: DownloadRecord, adoptToken: String?) {
        val own = partFileFor(record)
        if (own.exists()) return
        val candidates = listOfNotNull(
            adoptToken?.let {
                File(directory, record.fileName + ".part." + it)
            },
            File(directory, record.fileName + ".part"),
        )
        for (candidate in candidates) {
            if (candidate.exists() && candidate != own) {
                if (candidate.renameTo(own)) {
                    val candidateMeta =
                        File(directory, candidate.name + ".meta")
                    if (candidateMeta.exists()) {
                        candidateMeta.renameTo(metaFileFor(record))
                    }
                    return
                }
            }
        }
    }

    private fun readPartMeta(record: DownloadRecord): PartMeta? = runCatching {
        val file = metaFileFor(record)
        if (!file.exists()) return null
        val obj = JSONObject(file.readText(Charsets.UTF_8))
        PartMeta(
            trackKey = obj.optString("trackKey"),
            quality = obj.optString("quality"),
            expectedBytes = obj.optLong("expectedBytes"),
            etag = obj.optString("etag").takeIf { it.isNotBlank() },
            lastModified = obj.optString("lastModified")
                .takeIf { it.isNotBlank() },
        )
    }.getOrNull()

    private fun writePartMeta(record: DownloadRecord, meta: PartMeta) {
        runCatching {
            // Atomic: a crash mid-write must not leave a torn meta
            // that resume logic then trusts or chokes on.
            dev.yuxinqiao.kumone.data.DurableStore.writeTextAtomically(
                metaFileFor(record),
                JSONObject()
                    .put("trackKey", meta.trackKey)
                    .put("quality", meta.quality)
                    .put("expectedBytes", meta.expectedBytes)
                    .put("etag", meta.etag ?: "")
                    .put("lastModified", meta.lastModified ?: "")
                    .toString(),
            )
        }
    }

    private suspend fun download(
        initial: DownloadRecord,
        token: Any,
        adoptToken: String? = null,
    ) {
        adoptPartFile(initial, adoptToken)
        var record = initial.copy(status = DownloadStatus.RESOLVING)
        upsert(record)
        val resolved = urlResolver(record.track).trim()
        // 汽水 CENC 整曲 resolves to a decrypted local file://, not an
        // http URL: casting its connection to HttpURLConnection threw
        // ClassCastException and every Soda download failed. Copy it.
        if (resolved.startsWith("file:", ignoreCase = true)) {
            copyLocalDownload(record, resolved, token)
            return
        }
        val url = upgradeHttpUrl(resolved)
        if (!url.startsWith("https://", ignoreCase = true)) {
            error("下载地址不可用")
        }
        if (PreviewDetector.isPreviewUrl(url)) {
            error("只有试听片段，不能下载整曲")
        }
        // At most two passes: a resume whose binding no longer matches
        // (different encode/size/ETag) discards the .part and retries
        // fresh instead of appending onto foreign bytes.
        for (pass in 0..1) {
            val partFile = partFileFor(record)
            var meta = readPartMeta(record)
            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            if (existingBytes > 0L &&
                (meta == null || meta.trackKey != record.track.key ||
                    meta.quality != record.quality ||
                    (meta.expectedBytes > 0L &&
                        existingBytes > meta.expectedBytes))
            ) {
                // Unbound or foreign .part bytes: never resume onto them.
                partFile.delete()
                metaFileFor(record).delete()
                meta = null
                existingBytes = 0L
            }
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Pinely Android")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                    // If-Range: server must send the whole file if the
                    // encode changed since the partial was written.
                    (meta?.etag ?: meta?.lastModified)?.let {
                        setRequestProperty("If-Range", it)
                    }
                }
            }
            synchronized(jobsLock) {
                activeConnections[record.track.key] = connection
            }
            try {
                val status = connection.responseCode
                if (connection.url.protocol != "https") {
                    error("下载地址不可用（重定向降级）")
                }
                if (status == 416 && existingBytes > 0L) {
                    // Range beyond EOF: complete only if the bound
                    // expected size says the part already is whole.
                    if (meta != null && meta.expectedBytes == existingBytes) {
                        finalizeDownload(record, partFile, existingBytes, token)
                        return
                    }
                    partFile.delete()
                    metaFileFor(record).delete()
                    if (pass == 0) continue
                    error("下载失败 HTTP 416")
                }
                if (status !in 200..299) error("下载失败 HTTP $status")
                val contentType = connection.contentType?.lowercase().orEmpty()
                if ("text/html" in contentType ||
                    "application/json" in contentType
                ) {
                    error("下载失败：服务器返回了错误页")
                }
                val append = existingBytes > 0L &&
                    status == HttpURLConnection.HTTP_PARTIAL
                val rangeHeader = connection.getHeaderField("Content-Range")
                val rangeStart = rangeHeader
                    ?.substringAfter("bytes ", "")?.substringBefore('-')
                    ?.toLongOrNull()
                val rangeTotal = rangeHeader
                    ?.substringAfterLast('/', "")?.toLongOrNull()
                    ?.takeIf { it > 0L }
                val responseEtag = connection.getHeaderField("ETag")
                if (append && (rangeStart != existingBytes ||
                        (meta != null && meta.expectedBytes > 0L &&
                            rangeTotal != null &&
                            rangeTotal != meta.expectedBytes) ||
                        (meta?.etag != null && responseEtag != null &&
                            meta.etag != responseEtag))
                ) {
                    // The resumed encode is not the one the .part
                    // belongs to: discard and restart fresh.
                    partFile.delete()
                    metaFileFor(record).delete()
                    if (pass == 0) continue
                    error("下载续传校验失败，请重试")
                }
                val contentLength = connection.contentLengthLong
                val expected = when {
                    rangeTotal != null -> rangeTotal
                    contentLength > 0L && append -> existingBytes + contentLength
                    contentLength > 0L -> contentLength
                    append -> meta?.expectedBytes ?: 0L
                    else -> 0L
                }
                if (expected > MAX_DOWNLOAD_BYTES) {
                    error("下载文件过大，已拒绝")
                }
                // Bind the .part before transferring so a pause /
                // process death resumes against this exact encode.
                writePartMeta(
                    record,
                    PartMeta(
                        trackKey = record.track.key,
                        quality = record.quality,
                        expectedBytes = expected,
                        etag = responseEtag ?: meta?.etag,
                        lastModified = connection
                            .getHeaderField("Last-Modified")
                            ?: meta?.lastModified,
                    ),
                )
                record = record.copy(
                    status = DownloadStatus.DOWNLOADING,
                    receivedBytes = if (append) existingBytes else 0L,
                    expectedBytes = expected,
                )
                upsert(record)
                var received = record.receivedBytes
                var lastPersisted = received
                connection.inputStream.use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            received += read
                            if (received > MAX_DOWNLOAD_BYTES) {
                                partFile.delete()
                                metaFileFor(record).delete()
                                error("下载文件过大，已拒绝")
                            }
                            if (received - lastPersisted >= 256 * 1024L) {
                                lastPersisted = received
                                record = record.copy(receivedBytes = received)
                                upsert(record, persistIndex = false)
                            }
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                // 假完成 guard: a stream that ends early (server close,
                // truncated body) is FAILED + resumable, never COMPLETE.
                if (received <= 0L) error("下载失败：没有收到数据")
                if (expected > 0L && received != expected) {
                    if (received > expected) {
                        partFile.delete()
                        metaFileFor(record).delete()
                    }
                    error("下载不完整（$received/$expected 字节），可继续下载")
                }
                finalizeDownload(record, partFile, received, token)
                return
            } finally {
                synchronized(jobsLock) {
                    if (activeConnections[record.track.key] ===
                        connection
                    ) {
                        activeConnections.remove(record.track.key)
                    }
                }
                connection.disconnect()
            }
        }
    }

    /** Soda CENC decrypted file:// download: copy the local file. */
    private suspend fun copyLocalDownload(
        initial: DownloadRecord,
        fileUrl: String,
        token: Any,
    ) {
        val source = File(Uri.parse(fileUrl).path.orEmpty())
        // Only the Soda decrypt cache may be copied: an arbitrary
        // file:// resolver result must not exfiltrate local files
        // into the downloads folder.
        val decryptDir = File(appContext.cacheDir, "PinelySodaDecrypted")
            .canonicalFile
        val canonicalSource = runCatching { source.canonicalFile }
            .getOrNull()
        if (canonicalSource == null ||
            canonicalSource.parentFile != decryptDir
        ) {
            error("下载源文件不可信")
        }
        if (!source.isFile || source.length() <= 0L) {
            error("汽水解密文件不存在，无法下载")
        }
        if (source.length() > MAX_DOWNLOAD_BYTES) {
            error("下载文件过大，已拒绝")
        }
        val partFile = partFileFor(initial)
        if (source.canonicalPath == partFile.canonicalPath ||
            source.canonicalPath == fileFor(initial).canonicalPath
        ) {
            error("下载源文件与目标文件相同")
        }
        val expected = source.length()
        writePartMeta(
            initial,
            PartMeta(initial.track.key, initial.quality, expected, null, null),
        )
        var record = initial.copy(
            status = DownloadStatus.DOWNLOADING,
            receivedBytes = 0L,
            expectedBytes = expected,
        )
        upsert(record)
        var received = 0L
        var lastPersisted = 0L
        source.inputStream().use { input ->
            FileOutputStream(partFile, false).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    received += read
                    if (received - lastPersisted >= 256 * 1024L) {
                        lastPersisted = received
                        record = record.copy(receivedBytes = received)
                        upsert(record, persistIndex = false)
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (received != expected) {
            error("下载不完整（$received/$expected 字节），可继续下载")
        }
        finalizeDownload(record, partFile, received, token)
    }

    private suspend fun finalizeDownload(
        record: DownloadRecord,
        partFile: File,
        received: Long,
        token: Any,
    ) {
        currentCoroutineContext().ensureActive()
        // Deleted/paused/superseded while transferring: do not rename
        // into place or resurrect the record as COMPLETE.
        if (!isCurrentJob(record.track.key, token) ||
            recordFor(record.track) == null
        ) {
            partFile.delete()
            metaFileFor(record).delete()
            throw CancellationException("download superseded")
        }
        val target = fileFor(record)
        if (target.exists()) target.delete()
        check(partFile.renameTo(target)) { "下载文件保存失败" }
        check(target.length() == received && received > 0L) {
            "下载文件保存失败"
        }
        metaFileFor(record).delete()
        RunLog.logThrottled(
            RunLog.Level.INFO, "download", "download-complete",
            "下载完成：《${record.track.title}》" +
                "（${target.length() / 1024} KB）",
            intervalMs = 3_000L,
        )
        upsert(
            record.copy(
                status = DownloadStatus.COMPLETE,
                receivedBytes = target.length(),
                expectedBytes = target.length(),
                errorMessage = null,
                completedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun fileFor(record: DownloadRecord): File = File(directory, record.fileName)

    private fun partFileFor(record: DownloadRecord): File =
        if (record.partToken.isNullOrBlank()) {
            File(directory, record.fileName + ".part")
        } else {
            File(
                directory,
                record.fileName + ".part." + record.partToken,
            )
        }

    private fun fileNameFor(track: Track): String {
        val safeId = track.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "${track.platform.name.lowercase()}_$safeId.audio"
    }

    private fun upsert(record: DownloadRecord, persistIndex: Boolean = true) {
        // Update + persist under one lock: concurrent transfers used
        // to write the same index.json.tmp and an older snapshot
        // could overwrite a newer one.
        synchronized(persistLock) {
            _records.update { list ->
                val index = list.indexOfFirst { it.track.key == record.track.key }
                if (index >= 0) {
                    list.toMutableList().also { it[index] = record }
                } else {
                    listOf(record) + list
                }
            }
            if (persistIndex) persist()
        }
    }

    private fun loadIndex(): List<DownloadRecord> {
        if (!indexFile.exists()) return emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }
            .getOrNull() ?: return emptyList()
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val records = buildList {
            for (obj in salvaged.objects) {
                val track = obj.optJSONObject("track")
                    ?.let { TrackJson.decode(it) }
                if (track == null) {
                    dropped++
                    continue
                }
                val status = runCatching {
                    DownloadStatus.valueOf(obj.optString("status"))
                }.getOrDefault(DownloadStatus.FAILED)
                add(
                    DownloadRecord(
                        track = track,
                        // A transfer cannot survive process death: anything
                        // mid-flight reloads as paused (resumable via .part).
                        status = if (status.isWorking ||
                            status == DownloadStatus.QUEUED
                        ) {
                            DownloadStatus.PAUSED
                        } else {
                            status
                        },
                        // Never trust a stored path: a crafted/corrupt
                        // index must not point fileFor outside the
                        // downloads directory.
                        fileName = File(obj.optString("fileName")).name
                            .takeIf { it.isNotBlank() && it != "." && it != ".." }
                            ?: fileNameFor(track),
                        receivedBytes = obj.optLong("receivedBytes"),
                        expectedBytes = obj.optLong("expectedBytes"),
                        quality = obj.optString("quality", "standard"),
                        errorMessage = obj.optString("errorMessage")
                            .takeIf { it.isNotBlank() },
                        createdAtMs = obj.optLong("createdAtMs"),
                        completedAtMs = obj.optLong("completedAtMs")
                            .takeIf { it > 0L },
                        partToken = obj.optString("partToken")
                            .takeIf {
                                it.matches(Regex("[A-Za-z0-9-]{1,64}"))
                            },
                    ),
                )
            }
        }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptFile(indexFile)
            RunLog.warn(
                "store",
                "下载索引有损坏行，已抢救${records.size}条并备份原文件",
            )
        }
        return records.distinctBy { it.track.key }
    }

    private fun persist() {
        // Serialized with upsert (reentrant): concurrent transfers
        // must not interleave index writes / overwrite newer state.
        synchronized(persistLock) {
        val array = JSONArray()
        _records.value.forEach { record ->
            array.put(
                JSONObject()
                    .put("track", TrackJson.encode(record.track))
                    .put("status", record.status.name)
                    .put("fileName", record.fileName)
                    .put("receivedBytes", record.receivedBytes)
                    .put("expectedBytes", record.expectedBytes)
                    .put("quality", record.quality)
                    .put("errorMessage", record.errorMessage ?: "")
                    .put("createdAtMs", record.createdAtMs)
                    .put("completedAtMs", record.completedAtMs ?: 0L)
                    .put("partToken", record.partToken ?: ""),
            )
        }
        if (DurableStore.blocksEmptyFileOverwrite(
                indexFile, _records.value.isEmpty(),
            )
        ) {
            RunLog.warn("store", "下载索引损坏，已保留原文件，未用空列表覆写")
            return
        }
        DurableStore.writeTextAtomically(indexFile, array.toString())
        }
    }

    private companion object {
        const val MAX_CONCURRENT_DOWNLOADS = 3
        const val MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024
    }
}

/**
 * One audio file found on the device via MediaStore. Kept separate from the
 * shared [Track] model: `MusicPlatform` has no LOCAL case and Models.kt is
 * coordinator-owned. Coordinator either adds a LOCAL platform or plays
 * [contentUri] through a local-track wrapper.
 */
data class LocalTrack(
    val mediaStoreId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val contentUri: Uri,
    val albumArtUri: Uri?,
    val dateAddedMs: Long,
    val mimeType: String?,
)

/**
 * Local music scanning via MediaStore (model + query only).
 * Requires READ_MEDIA_AUDIO (API 33+) / READ_EXTERNAL_STORAGE (older) —
 * permission request and manifest entry are coordinator/UI work; without
 * permission the query simply returns what MediaStore exposes (often empty).
 */
class LocalMusicScanner(context: Context) {
    private val appContext = context.applicationContext

    suspend fun scan(minDurationMs: Long = 0L): List<LocalTrack> =
        withContext(Dispatchers.IO) {
            val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.IS_MUSIC,
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND " +
                "${MediaStore.Audio.Media.DURATION} >= ?"
            val tracks = mutableListOf<LocalTrack>()
            appContext.contentResolver.query(
                collection,
                projection,
                selection,
                arrayOf(minDurationMs.toString()),
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol =
                    cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val albumIdCol =
                    cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val dateAddedCol =
                    cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val albumId = cursor.getLong(albumIdCol)
                    tracks.add(
                        LocalTrack(
                            mediaStoreId = id,
                            title = cursor.getString(titleCol).orEmpty(),
                            artist = cursor.getString(artistCol)
                                ?.takeIf { it.isNotBlank() && it != "<unknown>" }
                                .orEmpty(),
                            album = cursor.getString(albumCol).orEmpty(),
                            durationMs = cursor.getLong(durationCol),
                            sizeBytes = cursor.getLong(sizeCol),
                            contentUri = ContentUris.withAppendedId(collection, id),
                            albumArtUri = if (albumId > 0L) {
                                ContentUris.withAppendedId(ALBUM_ART_URI, albumId)
                            } else {
                                null
                            },
                            dateAddedMs = cursor.getLong(dateAddedCol) * 1000L,
                            mimeType = cursor.getString(mimeCol),
                        ),
                    )
                }
            }
            tracks
        }

    private companion object {
        val ALBUM_ART_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
