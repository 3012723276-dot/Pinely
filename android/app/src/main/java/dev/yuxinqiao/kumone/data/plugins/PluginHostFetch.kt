package dev.yuxinqiao.kumone.data.plugins

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The only network/crypto surface a plugin script can reach, mirroring the
 * iOS `PluginRuntime` sandbox rules:
 *
 * - HTTPS only (initial URL and every redirect hop; plain `http://`
 *   endpoints embedded in some lx scripts are upgraded to https
 *   before anything is sent, same as iOS).
 * - `Cookie` / `Authorization` request headers are stripped, and no cookie
 *   jar is kept: scripts can never see or send account credentials.
 * - 10 s timeouts, 2 MB response cap.
 * - No file, keychain, or account objects exist on the JS side at all.
 *
 * Everything crosses the JS boundary as JSON strings, so the QuickJS
 * binding only ever maps `String` values.
 */
/** http -> https upgrade shared by plugin results and the scheduler;
 *  an explicit :80 is stripped so TLS does not hit the plain port. */
internal fun upgradeHttpUrl(raw: String): String {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true)) return trimmed
    val url = runCatching { URL(trimmed) }.getOrNull()
        ?: return "https://" + trimmed.substring("http://".length)
    val port = if (url.port == 80) -1 else url.port
    return runCatching { URL("https", url.host, port, url.file).toString() }
        .getOrDefault("https://" + trimmed.substring("http://".length))
}

internal object PluginHostFetch {

    private const val FETCH_TIMEOUT_MS = 10_000
    private const val MAX_FETCH_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val RANGE_EARLY_BYTES = 256 * 1024
    private const val RANGE_MIN_BYTES = 32 * 1024
    private const val CONNECT_TIMEOUT_MS = 4_000

    /** Early-delivery cap for a Range probe, from the requested
     *  `bytes=start-end` length clamped to [32 KB, 256 KB]; null when
     *  the request carries no Range header. */
    private fun rangeCapBytes(headers: JSONObject?): Int? {
        if (headers == null) return null
        val keys = headers.keys()
        var range: String? = null
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals("Range", ignoreCase = true)) {
                range = headers.optString(key)
                break
            }
        }
        if (range.isNullOrEmpty()) return null
        val match = Regex("""bytes=(\d+)-(\d*)""").find(range)
            ?: return RANGE_EARLY_BYTES
        val start = match.groupValues[1].toLongOrNull() ?: 0L
        val end = match.groupValues[2].toLongOrNull()
        val length = if (end != null && end >= start) {
            end - start + 1
        } else {
            RANGE_EARLY_BYTES.toLong()
        }
        return length.coerceIn(
            RANGE_MIN_BYTES.toLong(), RANGE_EARLY_BYTES.toLong(),
        ).toInt()
    }

    /**
     * Runs one host fetch. [optionsJson] is the lx/kite options object
     * (`{method, headers, body, form}`) serialised by the JS prelude.
     *
     * Returns a JSON string: `{statusCode, headers, body}` on success
     * (body is the raw text; the prelude JSON-parses it for lx callers,
     * matching iOS), or `{error: "…"}` on failure. Never throws except on
     * coroutine cancellation, so the JS side does not depend on how the
     * binding maps Kotlin exceptions to promise rejections.
     */
    suspend fun fetch(urlString: String, optionsJson: String): String {
        return try {
            withContext(Dispatchers.IO) { fetchBlocking(urlString, optionsJson) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorJson(e.message ?: "fetch failed")
        }
    }

    private fun fetchBlocking(urlString: String, optionsJson: String): String {
        var url = parseUpgradedHttpsUrl(urlString)
            ?: return errorJson("Only http/https URLs are allowed")
        val options = runCatching { JSONObject(optionsJson) }.getOrDefault(JSONObject())
        // lx scripts pass `timeout` (ms) per request; honour it
        // within sane bounds instead of always cutting at 10 s.
        val requestedTimeout = options.optDouble("timeout", Double.NaN)
        val fetchTimeoutMs = if (requestedTimeout.isNaN()) {
            FETCH_TIMEOUT_MS
        } else {
            val ms = if (requestedTimeout > 100) requestedTimeout
            else requestedTimeout * 1000
            ms.toInt().coerceIn(1_000, 30_000)
        }
        val method = options.optString("method").uppercase().ifEmpty { "GET" }
        val headers = options.optJSONObject("headers")
        val bodyText: String? = when {
            options.has("body") && !options.isNull("body") -> options.optString("body")
            options.optJSONObject("form") != null -> formEncoded(options.optJSONObject("form")!!)
            else -> null
        }

        // Total deadline across redirect hops (iOS v0.1.9 fetch
        // speedup): each hop only gets the time still left.
        val deadlineMs = System.currentTimeMillis() + fetchTimeoutMs
        var redirectCount = 0
        var reuseConnection = false
        while (true) {
            val remainingMs = (deadlineMs - System.currentTimeMillis()).toInt()
            if (remainingMs <= 0) return errorJson("fetch timed out")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                // Cap the connect phase: a hung DNS/TCP/TLS handshake
                // used to eat the script's whole request budget
                // (9 s for Dialen) before failing over to its next
                // line. 4 s is generous for a connect; the read phase
                // keeps the remaining total deadline.
                connectTimeout = minOf(remainingMs, CONNECT_TIMEOUT_MS)
                readTimeout = remainingMs
                instanceFollowRedirects = false
                requestMethod = if (redirectCount == 0) method else "GET"
                useCaches = false
            }
            try {
                if (headers != null) {
                    val keys = headers.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val lower = key.lowercase()
                        // Never forward credential-shaped headers from a script.
                        if (lower == "cookie" || lower == "authorization") continue
                        connection.setRequestProperty(key, headers.optString(key))
                    }
                }
                if (bodyText != null && redirectCount == 0 &&
                    method != "GET" && method != "HEAD"
                ) {
                    if (options.optJSONObject("form") != null &&
                        connection.getRequestProperty("Content-Type") == null
                    ) {
                        connection.setRequestProperty(
                            "Content-Type", "application/x-www-form-urlencoded",
                        )
                    }
                    val bytes = bodyText.toByteArray(Charsets.UTF_8)
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }

                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrEmpty() || redirectCount >= MAX_REDIRECTS) {
                        return errorJson("Too many redirects")
                    }
                    // Redirect hops are upgraded back to https, like
                    // the iOS fetch delegate does, so a chain cannot
                    // bounce down to plain http mid-flight.
                    url = parseUpgradedHttpsUrl(URL(url, location).toString())
                        ?: return errorJson("Only http/https URLs are allowed")
                    redirectCount++
                    continue
                }

                // HEAD (Dialen's link verify) has no body; reading
                // inputStream anyway risks an IOException on some
                // servers and a pointless extra wait.
                val isHead = redirectCount == 0 && method == "HEAD"
                val stream = when {
                    isHead -> null
                    status >= 400 -> connection.errorStream
                    else -> connection.inputStream
                }
                // Streaming cap (iOS v0.1.9): truncate at 2 MB and
                // deliver what arrived instead of failing. A Range
                // probe only needs status/headers (Dialen asks
                // bytes=0-0): cap by the requested range length,
                // clamped, instead of always pulling 256 KB of audio
                // through a possibly slow CDN per verify.
                val rangeCapBytes = rangeCapBytes(headers)
                var fullyRead = isHead
                val bodyBytes = stream?.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(chunk)
                        if (read < 0) {
                            fullyRead = true
                            break
                        }
                        val room = MAX_FETCH_BYTES - buffer.size()
                        if (room <= 0) break
                        buffer.write(chunk, 0, minOf(read, room))
                        if (buffer.size() >= MAX_FETCH_BYTES) break
                        if (rangeCapBytes != null &&
                            buffer.size() >= rangeCapBytes
                        ) {
                            break
                        }
                        if (System.currentTimeMillis() > deadlineMs) break
                    }
                    buffer.toByteArray()
                } ?: ByteArray(0)
                // Keep-alive: disconnect() after a fully-read body
                // throws away the pooled connection, so every small
                // request in a fallback chain paid a fresh TLS
                // handshake (the exact thing iOS's shared session
                // fixed). Only cut the connection when we stopped
                // early; the finally below honours this flag.
                if (fullyRead) reuseConnection = true

                val responseHeaders = JSONObject()
                for ((key, values) in connection.headerFields) {
                    if (key == null) continue
                    responseHeaders.put(key, values.joinToString(", "))
                }
                return JSONObject()
                    .put("statusCode", status)
                    .put("headers", responseHeaders)
                    .put("body", String(bodyBytes, Charsets.UTF_8))
                    .toString()
            } finally {
                if (!reuseConnection) connection.disconnect()
                reuseConnection = false
            }
        }
    }

    /**
     * Plain-http URLs (plugin fetch targets, redirect hops) are
     * upgraded to https instead of refused: lx scripts routinely
     * embed `http://` endpoints whose hosts serve the same path
     * over TLS. Any other scheme is rejected.
     */
    private fun parseUpgradedHttpsUrl(raw: String): URL? {
        val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return null
        if (url.host.isNullOrEmpty()) return null
        return when {
            url.protocol.equals("https", ignoreCase = true) -> url
            url.protocol.equals("http", ignoreCase = true) -> runCatching {
                // An explicit :80 would point TLS at the plain-http port.
                // `file` is path+query verbatim, so percent-encoding
                // survives the scheme swap untouched.
                val port = if (url.port == 80) -1 else url.port
                URL("https", url.host, port, url.file)
            }.getOrNull()
            else -> null
        }
    }

    private fun formEncoded(fields: JSONObject): String {
        val parts = mutableListOf<String>()
        val keys = fields.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            parts += URLEncoder.encode(key, "UTF-8") + "=" +
                URLEncoder.encode(fields.optString(key), "UTF-8")
        }
        return parts.joinToString("&")
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message).toString()
}

/**
 * `lx.utils.crypto` host side. iOS implements `md5` and throws for
 * `aesEncrypt` / `rsaEncrypt`; Android implements all three because
 * bundled scripts (星澜) call `aesEncrypt` — lx-music's own convention is
 * AES-128 ECB/CBC with PKCS padding and RSA PKCS#1 v1.5 public-key
 * encryption, both available in `javax.crypto` with no new dependency.
 *
 * The JS prelude passes byte arrays as JSON number arrays and expects the
 * same back, or `{error: "…"}`.
 */
internal object PluginHostCrypto {

    fun md5(text: String): String =
        MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * @param payloadJson `{data:[bytes], mode:"ecb"|"cbc", key:[bytes], iv:[bytes]?}`
     * @return JSON `{data:[bytes]}` or `{error:"…"}`
     */
    fun aesEncrypt(payloadJson: String): String = runCatching {
        val payload = JSONObject(payloadJson)
        val data = payload.optJSONArray("data").toByteArray()
        val key = payload.optJSONArray("key").toByteArray()
        val mode = payload.optString("mode").lowercase().ifEmpty { "ecb" }
        val transformation = when (mode) {
            "cbc" -> "AES/CBC/PKCS5Padding"
            else -> "AES/ECB/PKCS5Padding"
        }
        val cipher = Cipher.getInstance(transformation)
        val keySpec = SecretKeySpec(key, "AES")
        if (mode == "cbc") {
            val iv = payload.optJSONArray("iv").toByteArray()
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(iv))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        }
        bytesJson(cipher.doFinal(data))
    }.getOrElse { errorJson(it.message ?: "aesEncrypt failed") }

    /**
     * @param payloadJson `{data:[bytes], key:"<base64 DER or PEM public key>"}`
     * @return JSON `{data:[bytes]}` or `{error:"…"}`
     */
    fun rsaEncrypt(payloadJson: String): String = runCatching {
        val payload = JSONObject(payloadJson)
        val data = payload.optJSONArray("data").toByteArray()
        val keyText = payload.optString("key")
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\s".toRegex(), "")
        val keyBytes = android.util.Base64.decode(keyText, android.util.Base64.DEFAULT)
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        bytesJson(cipher.doFinal(data))
    }.getOrElse { errorJson(it.message ?: "rsaEncrypt failed") }

    private fun org.json.JSONArray?.toByteArray(): ByteArray {
        if (this == null) return ByteArray(0)
        return ByteArray(length()) { i -> (optInt(i) and 0xff).toByte() }
    }

    private fun bytesJson(bytes: ByteArray): String {
        val array = org.json.JSONArray()
        for (byte in bytes) array.put(byte.toInt() and 0xff)
        return JSONObject().put("data", array).toString()
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message).toString()
}
