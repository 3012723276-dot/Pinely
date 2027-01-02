package dev.yuxinqiao.kumone.data

import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared durability + salvage primitives for the local stores
 * (audit P0/P1: 坏数据逐行抢救 / 坏文件备份不整批覆写 /
 * persist rename+fsync 查错）.
 *
 * Rules every store follows through here:
 * - A JSON array archive is parsed row by row. One corrupt row drops
 *   only itself; when the array envelope itself is broken (truncated
 *   write, hand-edited file), complete top-level objects are still
 *   salvaged by brace scanning instead of returning an empty list.
 * - Whenever anything had to be dropped, the original raw bytes are
 *   backed up first (sibling `.corrupt-<hash>` file, or a
 *   `<key>.corrupt-backup` preference), so the next incidental save
 *   of the salvaged list can never be the moment the bad rows are
 *   lost for good.
 * - An empty list never overwrites a non-empty archive that could
 *   not be salvaged at all: that shape means "load failed", not
 *   "user deleted everything" (deleting the last parseable row
 *   still empties the archive normally).
 * - File writes are write-temp → fsync → rename (checked) → fsync
 *   directory. A failed rename leaves the previous file untouched
 *   and the temp file in place for salvage; it never falls back to
 *   truncating the target in place.
 */
internal object DurableStore {

    /** Outcome of parsing one JSON-array archive. */
    data class SalvagedArray(
        /** Rows that are JSON objects, in archive order. */
        val objects: List<JSONObject>,
        /** Rows/elements that could not be kept as objects. */
        val dropped: Int,
        /** True when the array envelope itself did not parse. */
        val envelopeBroken: Boolean,
    ) {
        val corrupt: Boolean get() = envelopeBroken || dropped > 0
    }

    /**
     * Parse [raw] as a JSON array, salvaging per row. Null/blank is a
     * clean empty archive. A broken envelope falls back to scanning
     * for complete top-level `{...}` objects (string/escape aware),
     * so a truncated tail loses only the truncated row.
     */
    fun salvageJsonArray(raw: String?): SalvagedArray {
        if (raw.isNullOrBlank()) return SalvagedArray(emptyList(), 0, false)
        val array = runCatching { JSONArray(raw) }.getOrNull()
        if (array != null) {
            val objects = buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let(::add)
                }
            }
            return SalvagedArray(
                objects = objects,
                dropped = array.length() - objects.size,
                envelopeBroken = false,
            )
        }
        val objects = salvageJsonObjects(raw)
        return SalvagedArray(objects, dropped = 1, envelopeBroken = true)
    }

    /** Complete top-level JSON objects embedded in [raw], in order. */
    fun salvageJsonObjects(raw: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in raw.indices) {
            val c = raw[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> if (depth > 0) inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        runCatching { JSONObject(raw.substring(start, i + 1)) }
                            .getOrNull()?.let(out::add)
                        start = -1
                    }
                }
            }
        }
        return out
    }

    /**
     * True when writing an empty archive over [existingRaw] would
     * destroy data that merely failed to parse. Parseable archives
     * (including one holding a single row the user just deleted)
     * never block.
     */
    fun blocksEmptyOverwrite(existingRaw: String?): Boolean {
        if (existingRaw.isNullOrBlank()) return false
        if (existingRaw.trim() == "[]") return false
        return salvageJsonArray(existingRaw).objects.isEmpty()
    }

    /** File form of [blocksEmptyOverwrite]; also backs the file up. */
    fun blocksEmptyFileOverwrite(file: File, incomingEmpty: Boolean): Boolean {
        if (!incomingEmpty || !file.isFile) return false
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?: return false
        if (!blocksEmptyOverwrite(raw)) return false
        backupCorruptFile(file)
        return true
    }

    /**
     * Copy [file] to `<name>.corrupt-<hash8>` beside it (once per
     * distinct content), fsynced. Returns the backup, or null when
     * there was nothing to back up / the copy failed.
     */
    fun backupCorruptFile(file: File): File? {
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val backup = File(
            file.parentFile,
            "${file.name}.corrupt-${contentHash(bytes)}",
        )
        if (backup.isFile && backup.length() == bytes.size.toLong()) {
            return backup
        }
        return runCatching {
            FileOutputStream(backup).use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }
            syncDirectory(file.parentFile)
            backup
        }.getOrNull()
    }

    /**
     * Preserve a corrupt preference value under `<key>.corrupt-backup`
     * before any salvaged rewrite replaces it. Same private prefs
     * file, same protection level as the original value.
     */
    fun backupCorruptPreference(
        prefs: SharedPreferences,
        key: String,
        raw: String?,
    ) {
        if (raw.isNullOrBlank() || raw.trim() == "[]") return
        val backupKey = "$key.corrupt-backup"
        if (prefs.getString(backupKey, null) == raw) return
        // commit: the backup must be durable before the caller
        // rewrites the salvaged value over the original.
        prefs.edit().putString(backupKey, raw).commit()
    }

    /**
     * Atomically replace [file] with [text]: temp file in the same
     * directory, fsync, checked rename, directory fsync. Returns
     * false (previous file untouched, temp kept for salvage) when
     * any step fails — never truncates [file] in place.
     */
    fun writeTextAtomically(file: File, text: String): Boolean {
        val directory = file.parentFile ?: return false
        return runCatching {
            directory.mkdirs()
            val tmp = File(directory, file.name + ".tmp")
            FileOutputStream(tmp).use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                RunLog.warn(
                    "store",
                    "本地数据保存失败：rename 未成功，已保留原文件与临时文件（${file.name}）",
                )
                return false
            }
            syncDirectory(directory)
            true
        }.onFailure { error ->
            RunLog.warn("store", "本地数据保存失败（${file.name}）", error)
        }.getOrDefault(false)
    }

    /** Best-effort directory fsync so the rename itself is durable. */
    private fun syncDirectory(directory: File?) {
        if (directory == null) return
        runCatching {
            // Opening a directory read-only and syncing its fd is the
            // POSIX way to make a rename durable; some filesystems
            // refuse, which is not a write failure.
            java.io.RandomAccessFile(directory, "r").use { it.fd.sync() }
        }
    }

    private fun contentHash(bytes: ByteArray): String {
        var hash = -3750763034362895579L // FNV-1a 64 offset basis
        for (byte in bytes) {
            hash = hash xor (byte.toLong() and 0xff)
            hash *= 1099511628211L
        }
        return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
            .take(8)
    }
}

/**
 * Credential host allowlists, mirroring iOS
 * `PlatformAccountStore.isTrustedSodaURL / isTrustedQQURL` and its
 * CredentialRedirectGuard: a session cookie only ever rides to
 * https on an allowlisted host, payload-supplied URLs
 * (url_player_info / jumpUrl) included, and a redirect off the
 * allowlist is never followed with credentials attached.
 */
internal object TrustedHosts {

    /** Exact-or-subdomain match; lookalikes never match. */
    fun domainMatches(host: String, domain: String): Boolean {
        val normalized = host.trim().trimStart('.').lowercase()
        val suffix = domain.lowercase()
        return normalized == suffix || normalized.endsWith(".$suffix")
    }

    private fun httpsHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.host?.lowercase()
    }

    fun isTrustedSodaUrl(url: String): Boolean {
        val host = httpsHost(url) ?: return false
        return listOf("qishui.com", "douyin.com", "iesdouyin.com", "snssdk.com")
            .any { domainMatches(host, it) }
    }

    fun isTrustedQqUrl(url: String): Boolean {
        val host = httpsHost(url) ?: return false
        return domainMatches(host, "qq.com") ||
            domainMatches(host, "weixin.qq.com")
    }

    fun isTrustedNeteaseUrl(url: String): Boolean {
        val host = httpsHost(url) ?: return false
        return domainMatches(host, "163.com")
    }

    /** https, no userinfo, port 443, exact host (applog collector). */
    fun isExactHttpsHost(url: String, host: String): Boolean =
        httpsHost(url) == host.lowercase()

    fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    /** Header names that must never cross to a different host. */
    val credentialHeaders = setOf(
        "cookie", "authorization", "access-token", "x-ss-stub",
    )

    fun isCredentialHeader(name: String): Boolean =
        name.lowercase() in credentialHeaders
}
