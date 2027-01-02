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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The only network/crypto surface a plugin script can reach, mirroring the
 * iOS `PluginRuntime` sandbox rules:
 *
 * - HTTPS only (initial URL and every redirect hop; plain `http://`
 *   endpoints embedded in some lx scripts are upgraded to https
 *   before anything is sent, same as iOS).
 * - Credential-shaped request headers are stripped (cookie /
 *   authorization family, see [isCredentialHeader]), sensitive
 *   custom headers are dropped when a redirect crosses hosts, and
 *   `Set-Cookie` & friends never reach the script: scripts can
 *   never see or send account credentials. A script's own API
 *   token header (e.g. 星海 `X-Token`) is not credential-shaped in
 *   that sense and still passes on the original host.
 * - Script-requested timeout honoured within 1-30 s as the OUTER
 *   bound too (the old fixed 10 s outer timeout contradicted a
 *   30 s script timeout and abandoned the blocking socket);
 *   cancellation disconnects the live connection so the semaphore
 *   slot and socket are actually released.
 * - 2 MB response cap, bounded request body/headers, a global
 *   concurrency cap, and no literal private/loopback hosts in any
 *   spelling (see [PrivateHostGuard]).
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

/**
 * Literal private / loopback / link-local / reserved host detection
 * for every spelling a URL parser (or the OS resolver behind
 * ExoPlayer) accepts: dotted decimal, short forms (`127.1`),
 * single-number (`2130706433`), hex (`0x7f000001`), octal
 * (`0177.0.0.1`), IPv6 (`::1`, `fe80::…`, `fc00::/7`) and
 * IPv4-mapped IPv6 (`::ffff:127.0.0.1`, `::ffff:7f00:1`).
 * Hostnames that merely resolve private (DNS rebinding) are not
 * caught: HttpURLConnection re-resolves, so a check-then-connect
 * guard would be TOCTOU theatre; literal targets (metadata IP,
 * router/LAN addresses, localhost names) are blocked.
 */
internal object PrivateHostGuard {

    fun isPrivateUrl(raw: String): Boolean {
        val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return true
        val host = url.host
        if (host.isNullOrEmpty()) return true
        return isPrivateHost(host)
    }

    fun isPrivateHost(host: String): Boolean {
        var lower = host.lowercase().trim().trim('[', ']')
        if (lower.endsWith(".")) lower = lower.dropLast(1)
        // Zone id (fe80::1%25en0 / fe80::1%en0).
        lower = lower.substringBefore("%25").substringBefore('%')
        if (lower.isEmpty()) return true
        if (lower == "localhost" || lower.endsWith(".localhost") ||
            lower.endsWith(".local") || lower.endsWith(".internal") ||
            lower.endsWith(".home.arpa") || lower == "broadcasthost"
        ) {
            return true
        }
        if (':' in lower) return isPrivateIpv6(lower)
        val ipv4 = parseIpv4Literal(lower)
        if (ipv4 != null) return isPrivateIpv4(ipv4)
        // A numeric-looking host that failed to parse (overflow,
        // bad octal) is not a hostname we trust either.
        if (lower.all { it.isDigit() || it == '.' } ||
            lower.startsWith("0x")
        ) {
            return true
        }
        return false
    }

    /** inet_aton semantics: 1-4 parts, each decimal / octal
     *  (leading 0) / hex (0x); the last part fills the remaining
     *  bytes. Null when [host] is not an IPv4 literal at all. */
    private fun parseIpv4Literal(host: String): Long? {
        val parts = host.split('.')
        if (parts.size > 4 || parts.any { it.isEmpty() }) return null
        val values = LongArray(parts.size)
        for ((index, part) in parts.withIndex()) {
            values[index] = when {
                part.startsWith("0x") -> part.drop(2).toLongOrNull(16)
                part.length > 1 && part.startsWith("0") ->
                    part.toLongOrNull(8)
                part.all { it.isDigit() } -> part.toLongOrNull()
                else -> null
            } ?: return null
            if (values[index] < 0) return null
        }
        val lastBits = 32 - 8 * (parts.size - 1)
        for (i in 0 until parts.size - 1) {
            if (values[i] > 255) return null
        }
        if (values.last() >= (1L shl lastBits)) return null
        var address = values.last()
        for (i in 0 until parts.size - 1) {
            address = address or (values[i] shl (24 - 8 * i))
        }
        return address
    }

    private fun isPrivateIpv4(address: Long): Boolean {
        val a = (address shr 24) and 0xff
        val b = (address shr 16) and 0xff
        return when (a) {
            0L, 10L, 127L -> true
            100L -> b in 64..127
            169L -> b == 254L
            172L -> b in 16..31
            192L -> b == 168L || b == 0L || b == 2L || b == 88L
            198L -> b in 18..19 || b == 51L
            203L -> b == 0L
            else -> a >= 224L
        }
    }

    private fun isPrivateIpv6(host: String): Boolean {
        // IPv4-mapped / compatible tail: ::ffff:127.0.0.1
        val tail = host.substringAfterLast(':')
        if ('.' in tail) {
            val ipv4 = parseIpv4Literal(tail) ?: return true
            val prefix = host.dropLast(tail.length + 1)
            if (prefix == "::ffff" || prefix == "::" ||
                prefix == "0:0:0:0:0:ffff" || prefix == "0:0:0:0:0:0"
            ) {
                return isPrivateIpv4(ipv4)
            }
            return true
        }
        val groups = expandIpv6(host) ?: return true
        if (groups.all { it == 0 }) return true
        if (groups.dropLast(1).all { it == 0 } && groups.last() == 1) {
            return true
        }
        // ::ffff:7f00:1 mapped form.
        if (groups[0] == 0 && groups[1] == 0 && groups[2] == 0 &&
            groups[3] == 0 && groups[4] == 0 && groups[5] == 0xffff
        ) {
            val ipv4 = (groups[6].toLong() shl 16) or groups[7].toLong()
            return isPrivateIpv4(ipv4)
        }
        val first = groups[0]
        return first in 0xfe80..0xfebf || // link-local fe80::/10
            first in 0xfc00..0xfdff || // unique-local fc00::/7
            first in 0xff00..0xffff || // multicast
            first == 0x2001 && groups[1] == 0x0db8 // documentation
    }

    private fun expandIpv6(host: String): IntArray? {
        val halves = host.split("::")
        if (halves.size > 2) return null
        fun parseSide(side: String): List<Int>? {
            if (side.isEmpty()) return emptyList()
            return side.split(':').map { part ->
                if (part.isEmpty() || part.length > 4) return null
                part.toIntOrNull(16) ?: return null
            }
        }
        val left = parseSide(halves[0]) ?: return null
        if (halves.size == 1) {
            return if (left.size == 8) left.toIntArray() else null
        }
        val right = parseSide(halves[1]) ?: return null
        if (left.size + right.size > 7) return null
        val zeros = List(8 - left.size - right.size) { 0 }
        return (left + zeros + right).toIntArray()
    }
}

internal object PluginHostFetch {

    private const val FETCH_TIMEOUT_MS = 10_000
    private const val MAX_FETCH_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val RANGE_EARLY_BYTES = 256 * 1024
    private const val RANGE_MIN_BYTES = 32 * 1024
    private const val CONNECT_TIMEOUT_MS = 4_000
    /** Global in-flight host fetches across all plugins. */
    private const val MAX_CONCURRENT_FETCHES = 12
    private const val MAX_REQUEST_BODY_BYTES = 256 * 1024
    private const val MAX_HEADERS = 64
    private const val MAX_HEADER_VALUE_CHARS = 8 * 1024
    private const val MAX_URL_CHARS = 8 * 1024
    private val fetchSemaphore = Semaphore(MAX_CONCURRENT_FETCHES)
    private val allowedMethods =
        setOf("GET", "POST", "HEAD", "PUT", "PATCH", "DELETE", "OPTIONS")

    /** Headers that carry account credentials and must never leave
     *  through a script fetch, in any spelling. Deliberately NOT
     *  bare `token`/`x-token`: bundled sources authenticate to
     *  their own backend with one, and the script already knows
     *  that value; what must not leak is the user's platform
     *  session (cookie/authorization family). */
    private fun isCredentialHeader(lowerName: String): Boolean =
        lowerName in setOf(
            "cookie", "cookie2", "set-cookie", "set-cookie2",
            "authorization", "proxy-authorization",
            "www-authenticate", "proxy-authenticate",
            "x-cookie", "x-authorization", "x-auth-token",
            "x-session-token", "x-session-id", "x-csrf-token",
            "x-xsrf-token", "csrf-token", "xsrf-token",
        ) || lowerName.endsWith("-cookie") ||
            lowerName.endsWith("-authorization")

    /** Custom headers dropped when a redirect crosses hosts: the
     *  script aimed them at the first host, a redirect must not
     *  spray its tokens/referer at a third party. */
    private fun isSensitiveHeader(lowerName: String): Boolean =
        isCredentialHeader(lowerName) ||
            lowerName.contains("token") ||
            lowerName.contains("api-key") ||
            lowerName.contains("apikey") ||
            lowerName.contains("secret") ||
            lowerName.contains("password") ||
            lowerName.contains("credential") ||
            lowerName.contains("signature") ||
            lowerName in setOf("referer", "origin", "x-requested-with")

    /** Response headers never handed to a script. */
    private fun isSensitiveResponseHeader(lowerName: String): Boolean =
        lowerName in setOf(
            "set-cookie", "set-cookie2",
            "www-authenticate", "proxy-authenticate",
        )

    /** Normalises headers from the shapes scripts actually pass:
     *  a JSON object, an array of [name, value] pairs, or an array
     *  of {name/key, value} objects (fetch Headers serialisations).
     *  The array forms used to be silently dropped whole. */
    private fun headerPairs(options: JSONObject): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        options.optJSONObject("headers")?.let { headers ->
            val keys = headers.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = headers.opt(key)
                if (value is JSONArray) {
                    for (i in 0 until value.length()) {
                        pairs += key to value.optString(i)
                    }
                } else {
                    pairs += key to headers.optString(key)
                }
            }
        }
        options.optJSONArray("headers")?.let { array ->
            for (i in 0 until array.length()) {
                when (val item = array.opt(i)) {
                    is JSONArray -> if (item.length() >= 2) {
                        pairs += item.optString(0) to item.optString(1)
                    }
                    is JSONObject -> {
                        val name = item.optString("name")
                            .ifEmpty { item.optString("key") }
                        if (name.isNotEmpty()) {
                            pairs += name to item.optString("value")
                        }
                    }
                }
            }
        }
        return pairs
    }

    private fun rangeCapBytes(pairs: List<Pair<String, String>>): Int? {
        val range = pairs.firstOrNull {
            it.first.equals("Range", ignoreCase = true)
        }?.second ?: return null
        if (range.isEmpty()) return null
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

    /** Requested timeout (lx `timeout`, ms or seconds), clamped. */
    private fun requestedTimeoutMs(options: JSONObject): Int {
        val requested = options.optDouble("timeout", Double.NaN)
        if (requested.isNaN()) return FETCH_TIMEOUT_MS
        val ms = if (requested > 100) requested else requested * 1000
        return ms.toInt().coerceIn(1_000, 30_000)
    }

    /**
     * Runs one host fetch. Returns a JSON string
     * `{statusCode, headers, body, bodyBase64}` or `{error: "…"}`.
     * `bodyBase64` carries binary responses the UTF-8 `body` would
     * mangle. Never throws except on coroutine cancellation;
     * cancelling disconnects the live socket.
     */
    suspend fun fetch(urlString: String, optionsJson: String): String {
        if (urlString.length > MAX_URL_CHARS ||
            optionsJson.length > MAX_REQUEST_BODY_BYTES * 2
        ) {
            return errorJson("fetch request too large")
        }
        val options = runCatching { JSONObject(optionsJson) }
            .getOrDefault(JSONObject())
        val timeoutMs = requestedTimeoutMs(options)
        val activeConnection =
            java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        return try {
            // Outer bound = script timeout + semaphore queue time.
            // The old fixed 10 s outer timeout fired while a 30 s
            // script fetch was legitimately still running, and the
            // abandoned blocking read kept its socket/semaphore.
            val result = withTimeoutOrNull(timeoutMs + 5_000L) {
                fetchSemaphore.withPermit {
                    coroutineScope {
                        val work = async(Dispatchers.IO) {
                            fetchBlocking(
                                urlString, options, timeoutMs,
                                activeConnection,
                            )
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
            }
            if (result == null) {
                runCatching { activeConnection.get()?.disconnect() }
                errorJson("fetch timed out")
            } else {
                result
            }
        } catch (e: CancellationException) {
            runCatching { activeConnection.get()?.disconnect() }
            throw e
        } catch (e: Exception) {
            errorJson(e.message ?: "fetch failed")
        }
    }

    private fun fetchBlocking(
        urlString: String,
        options: JSONObject,
        fetchTimeoutMs: Int,
        activeConnection: java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>,
    ): String {
        var url = parseUpgradedHttpsUrl(urlString)
            ?: return errorJson("Only http/https URLs are allowed")
        val method = options.optString("method").uppercase().ifEmpty { "GET" }
        if (method !in allowedMethods) return errorJson("method not allowed")
        val pairs = headerPairs(options)
        if (pairs.size > MAX_HEADERS) return errorJson("too many headers")
        for ((key, value) in pairs) {
            if (value.length > MAX_HEADER_VALUE_CHARS ||
                value.any { it == '\r' || it == '\n' } ||
                key.any { it == '\r' || it == '\n' || it == ':' }
            ) {
                return errorJson("invalid header")
            }
        }
        // Body: string, form object, or a byte array (binary POSTs
        // used to be stringified into "[1,2,3]" garbage).
        val bodyBytes: ByteArray? = when {
            options.has("body") && !options.isNull("body") -> {
                when (val body = options.opt("body")) {
                    is JSONArray -> ByteArray(body.length()) { i ->
                        (body.optInt(i) and 0xff).toByte()
                    }
                    is JSONObject -> body.toString()
                        .toByteArray(Charsets.UTF_8)
                    else -> options.optString("body")
                        .toByteArray(Charsets.UTF_8)
                }
            }
            options.optJSONObject("form") != null ->
                formEncoded(options.optJSONObject("form")!!)
                    .toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (bodyBytes != null && bodyBytes.size > MAX_REQUEST_BODY_BYTES) {
            return errorJson("fetch request body too large")
        }

        val deadlineMs = System.currentTimeMillis() + fetchTimeoutMs
        var redirectCount = 0
        var reuseConnection = false
        var crossHost = false
        while (true) {
            val remainingMs = (deadlineMs - System.currentTimeMillis()).toInt()
            if (remainingMs <= 0) return errorJson("fetch timed out")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = minOf(remainingMs, CONNECT_TIMEOUT_MS)
                readTimeout = remainingMs
                instanceFollowRedirects = false
                requestMethod = if (redirectCount == 0) method else "GET"
                useCaches = false
            }
            activeConnection.set(connection)
            try {
                for ((key, value) in pairs) {
                    val lower = key.lowercase()
                    if (isCredentialHeader(lower)) continue
                    if (crossHost && isSensitiveHeader(lower)) continue
                    connection.setRequestProperty(key, value)
                }
                if (bodyBytes != null && redirectCount == 0 &&
                    method != "GET" && method != "HEAD"
                ) {
                    if (options.optJSONObject("form") != null &&
                        connection.getRequestProperty("Content-Type") == null
                    ) {
                        connection.setRequestProperty(
                            "Content-Type", "application/x-www-form-urlencoded",
                        )
                    }
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(bodyBytes.size)
                    connection.outputStream.use { it.write(bodyBytes) }
                }

                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrEmpty() ||
                        redirectCount >= MAX_REDIRECTS
                    ) {
                        return errorJson("Too many redirects")
                    }
                    val next = parseUpgradedHttpsUrl(
                        URL(url, location).toString(),
                    ) ?: return errorJson("Only http/https URLs are allowed")
                    if (!next.host.equals(url.host, ignoreCase = true)) {
                        crossHost = true
                    }
                    url = next
                    redirectCount++
                    continue
                }

                val isHead = redirectCount == 0 && method == "HEAD"
                val stream = when {
                    isHead -> null
                    status >= 400 -> connection.errorStream
                    else -> connection.inputStream
                }
                val rangeCapBytes = rangeCapBytes(pairs)
                var fullyRead = isHead
                val responseBytes = stream?.use { input ->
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
                if (fullyRead) reuseConnection = true

                val responseHeaders = JSONObject()
                var headerCount = 0
                for ((key, values) in connection.headerFields) {
                    if (key == null || headerCount >= MAX_HEADERS) continue
                    if (isSensitiveResponseHeader(key.lowercase())) continue
                    headerCount++
                    responseHeaders.put(
                        key,
                        values.joinToString(", ")
                            .take(MAX_HEADER_VALUE_CHARS),
                    )
                }
                return JSONObject()
                    .put("statusCode", status)
                    .put("headers", responseHeaders)
                    .put("body", String(responseBytes, Charsets.UTF_8))
                    .put(
                        "bodyBase64",
                        android.util.Base64.encodeToString(
                            responseBytes, android.util.Base64.NO_WRAP,
                        ),
                    )
                    .toString()
            } finally {
                activeConnection.compareAndSet(connection, null)
                if (!reuseConnection) connection.disconnect()
                reuseConnection = false
            }
        }
    }

    /**
     * Plain-http URLs are upgraded to https instead of refused.
     * Any other scheme, a missing host, or a literal private host
     * (any spelling, see [PrivateHostGuard]) is rejected — for the
     * initial URL and every redirect hop alike.
     */
    private fun parseUpgradedHttpsUrl(raw: String): URL? {
        val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return null
        if (url.host.isNullOrEmpty()) return null
        if (PrivateHostGuard.isPrivateHost(url.host)) return null
        return when {
            url.protocol.equals("https", ignoreCase = true) -> url
            url.protocol.equals("http", ignoreCase = true) -> runCatching {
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
