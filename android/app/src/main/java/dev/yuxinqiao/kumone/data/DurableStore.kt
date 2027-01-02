package dev.yuxinqiao.kumone.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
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
     * Copy [file] to `<name>.corrupt-<hash16>` beside it (once per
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
        if (safeString(prefs, backupKey) == raw) return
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
    fun writeTextAtomically(file: File, text: String): Boolean =
        synchronized(this) { writeTextAtomicallyLocked(file, text) }

    private fun writeTextAtomicallyLocked(file: File, text: String): Boolean {
        val directory = file.parentFile ?: return false
        return runCatching {
            directory.mkdirs()
            // Unique temp name: a fixed `<name>.tmp` let concurrent
            // writers truncate each other's temp file mid-write.
            val tmp = File(
                directory,
                file.name + ".tmp-" + UUID.randomUUID().toString(),
            )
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

    // ---- Type-safe preference reads ----
    // A value stored under the wrong type (hand-edited prefs, an old
    // build's shape) makes getString/getBoolean throw ClassCastException
    // and crash the reader. These return the default instead and drop
    // the poisoned key so it cannot crash every later launch.

    fun safeString(prefs: SharedPreferences, key: String): String? =
        try {
            prefs.getString(key, null)
        } catch (_: ClassCastException) {
            prefs.edit().remove(key).apply()
            RunLog.warn("store", "本地数据字段类型损坏，已清除该字段（$key）")
            null
        }

    fun safeBoolean(
        prefs: SharedPreferences,
        key: String,
        default: Boolean,
    ): Boolean = try {
        prefs.getBoolean(key, default)
    } catch (_: ClassCastException) {
        prefs.edit().remove(key).apply()
        default
    }

    fun safeInt(prefs: SharedPreferences, key: String, default: Int): Int =
        try {
            prefs.getInt(key, default)
        } catch (_: ClassCastException) {
            prefs.edit().remove(key).apply()
            default
        }

    fun safeLong(prefs: SharedPreferences, key: String, default: Long): Long =
        try {
            prefs.getLong(key, default)
        } catch (_: ClassCastException) {
            prefs.edit().remove(key).apply()
            default
        }

    /**
     * Read at most [maxBytes] from [input]; throws IllegalStateException
     * past the cap instead of buffering an unbounded response body
     * into memory (a hostile/broken endpoint must not OOM the app).
     */
    fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("响应过大，已拒绝（上限 $maxBytes 字节）")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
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
        // Full 64-bit hash: the old 8-hex (32-bit) suffix collided
        // often enough that one corrupt archive could shadow another.
        return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
    }
}


/**
 * Credential encryption at rest: AndroidKeyStore AES-256-GCM, no new
 * dependency. Stored shape `enc:v1:<base64 iv>:<base64 ciphertext>`.
 * Plain values (pre-migration) decrypt as themselves so callers can
 * migrate on read; [encryptOrPlain] falls back to the plain value
 * when the Keystore is unavailable (logged) rather than losing the
 * login — the next successful save retries encryption.
 */
internal object CredentialCipher {
    private const val PREFIX = "enc:v1:"
    private const val ALIAS = "pinely-credential-v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun isEncrypted(value: String?): Boolean =
        value != null && value.startsWith(PREFIX)

    /** Encrypt, or return [plain] unchanged on Keystore failure. */
    fun encryptOrPlain(plain: String): String = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        PREFIX +
            Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    } catch (error: Exception) {
        RunLog.warn(
            "store",
            "凭据加密不可用，本次仍以明文保存登录态（下次保存重试）",
            error,
        )
        plain
    }

    /**
     * Decrypt an `enc:v1:` value; plain values pass through (legacy
     * migration). Null when an encrypted value cannot be decrypted
     * (key lost/rotated) — callers must treat that as unreadable and
     * must NOT overwrite the stored value with an empty archive.
     */
    fun decryptOrPlain(value: String?): String? {
        if (value == null || !value.startsWith(PREFIX)) return value
        return try {
            val parts = value.removePrefix(PREFIX).split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, iv),
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (error: Exception) {
            RunLog.warn("store", "凭据解密失败，已保留原密文未覆写", error)
            null
        }
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
        }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Delete a local avatar file (file:// or plain path under app
     *  storage); content:// picker URIs are not ours to delete. */
    fun deleteLocalAvatarFile(
        uri: String?,
        vararg roots: File,
    ) {
        if (uri.isNullOrBlank()) return
        val path = when {
            uri.startsWith("file://") ->
                runCatching { URI(uri).path }.getOrNull()
            uri.startsWith("/") -> uri
            else -> null
        } ?: return
        val file = File(path)
        val canonical = runCatching { file.canonicalPath }.getOrNull()
            ?: return
        val underRoot = roots.any { root ->
            val rootPath = runCatching { root.canonicalPath }.getOrNull()
            rootPath != null &&
                (canonical == rootPath ||
                    canonical.startsWith(rootPath + File.separator))
        }
        if (underRoot) runCatching { file.delete() }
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
