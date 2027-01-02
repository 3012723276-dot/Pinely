package dev.yuxinqiao.kumone.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** In-app APK update: download, verify identity, hand to system installer.
 * Overlay install (same applicationId + same signing certificate +
 * higher versionCode) keeps all app data; this class refuses anything
 * that would not overlay, instead of letting the user hit a signature
 * conflict and uninstall (which wipes data).
 *
 * Everything from the release payload is re-validated here, not just
 * in the update check: the download URL must be https on this repo's
 * release path, every redirect must stay https, the byte count and
 * sha256 digest must match the release asset exactly, and the parsed
 * APK must be a non-debuggable build of this package, signed with the
 * installed app's certificate, with a higher versionCode. */
object AppUpdater {
    private const val RELEASE_DOWNLOAD_PREFIX =
        "https://github.com/3012723276-dot/Pinely/releases/download/"
    private const val MAX_REDIRECTS = 6
    private const val MAX_APK_BYTES = 512L * 1024 * 1024
    private val VERSION_PATTERN =
        Regex("""\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?""")
    private val SHA256_PATTERN = Regex("""sha256:[0-9a-f]{64}""")
    private val SHARED_TAG_PATTERN = Regex("""v\d+\.\d+\.\d+""")

    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    suspend fun download(
        context: Context,
        info: ReleaseInfo,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        // Validate the whole asset identity before touching the
        // network or the filesystem. In particular the version goes
        // into a file name, so it must never carry path separators.
        require(info.version.matches(VERSION_PATTERN)) { "更新版本号无效" }
        require(info.apkSize in 1..MAX_APK_BYTES) { "更新包大小无效" }
        require(info.apkSha256.matches(SHA256_PATTERN)) { "更新包校验值无效" }
        require(isTrustedDownloadUrl(info.apkUrl, info.version)) {
            "更新包下载地址无效"
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "Pinely-Android-${info.version}.apk")
        // Unique part file: concurrent/retried downloads must not
        // truncate each other's partial APK.
        val part = File(
            dir,
            target.name + ".part-" +
                java.util.UUID.randomUUID().toString(),
        )
        var connection: HttpURLConnection? = null
        try {
            var url = URL(info.apkUrl)
            var redirects = 0
            while (true) {
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "Pinely Android")
                    setRequestProperty("Accept", "application/octet-stream")
                }
                connection = conn
                val status = conn.responseCode
                if (status in intArrayOf(301, 302, 303, 307, 308)) {
                    // GitHub serves release assets via a redirect to its
                    // CDN. Follow it manually so a downgrade to http
                    // (or to any non-https scheme) is refused instead
                    // of silently downloading over cleartext.
                    val location = conn.getHeaderField("Location")
                        ?: error("下载重定向缺少地址")
                    conn.disconnect()
                    if (++redirects > MAX_REDIRECTS) error("下载重定向过多")
                    val next = URL(url, location)
                    if (next.protocol != "https") {
                        error("下载重定向不是 https，已拒绝")
                    }
                    url = next
                    continue
                }
                if (status !in 200..299) error("下载更新失败（HTTP $status）")
                val declared = conn.contentLengthLong
                if (declared > 0 && declared != info.apkSize) {
                    error("更新包大小不一致，已丢弃")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                conn.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            done += read
                            // Stop at the advertised size: an endless
                            // or oversized body must not fill the cache.
                            if (done > info.apkSize) {
                                error("更新包大小不一致，已丢弃")
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            onProgress(
                                ((done * 100) / info.apkSize)
                                    .toInt().coerceIn(0, 100),
                            )
                        }
                    }
                }
                if (done != info.apkSize) {
                    error("下载不完整（$done/${info.apkSize} 字节）")
                }
                val actual = digest.digest()
                    .joinToString("") { "%02x".format(it) }
                if (actual != info.apkSha256.removePrefix("sha256:")) {
                    error("更新包校验失败，已丢弃")
                }
                if (!part.renameTo(target)) error("保存更新包失败")
                verifyOverlay(context, target)
                return@withContext target
            }
            @Suppress("UNREACHABLE_CODE")
            error("下载更新失败")
        } catch (e: Throwable) {
            part.delete()
            target.delete()
            throw e
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Only this repo's release-asset URLs, with the exact asset name
     * for the Android version. On a shared formal page the tag is
     * the iOS version (e.g. v0.2.2) while the APK asset carries the
     * Android version (Pinely-Android-0.1.4.apk) — the two differ by
     * design, so the tag is only shape-checked as vX.Y.Z, never
     * compared equal to the Android version. Legacy
     * android-v<version> pages keep their exact tag. The check in
     * NeteaseRepository already enforces this; repeating it here
     * means a stale or hand-built ReleaseInfo cannot point the
     * downloader elsewhere.
     */
    private fun isTrustedDownloadUrl(raw: String, version: String): Boolean {
        if (!raw.startsWith(RELEASE_DOWNLOAD_PREFIX)) return false
        val rest = raw.removePrefix(RELEASE_DOWNLOAD_PREFIX)
        val parts = rest.split("/")
        if (parts.size != 2) return false
        val (tag, name) = parts
        return (tag.matches(SHARED_TAG_PATTERN) &&
            name == "Pinely-Android-$version.apk") ||
            (tag == "android-v$version" &&
                (name == "Pinely-Android-$version.apk" ||
                    name == "app-release.apk" ||
                    name == "app-debug.apk"))
    }

    private fun verifyOverlay(context: Context, apk: File) {
        val pm = context.packageManager
        // GET_SIGNING_CERTIFICATES / signingInfo / longVersionCode are
        // API 28+. minSdk is 26, so API 26-27 must take the legacy
        // GET_SIGNATURES path or this throws NoSuchFieldError and the
        // update can never install there.
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        @Suppress("DEPRECATION")
        val flags = if (modern) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error("更新包无法解析")
        if (archive.packageName != context.packageName) {
            error("更新包包名不一致，已丢弃")
        }
        // Formal updates are never debuggable; a debuggable APK on a
        // release page is a build mistake and must not be installed
        // over a formal build.
        val appFlags = archive.applicationInfo?.flags ?: 0
        if (appFlags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            error("更新包是调试版本，已拒绝安装")
        }
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (versionCodeOf(archive) <= versionCodeOf(installed)) {
            error("更新包版本不高于当前版本，已丢弃")
        }
        val oldCerts = certDigests(installed, modern)
        val newCerts = certDigests(archive, modern)
        if (oldCerts.isEmpty() || newCerts.isEmpty() ||
            oldCerts.intersect(newCerts).isEmpty()
        ) {
            error("更新包签名与当前安装不一致，覆盖安装会丢数据，已阻止")
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }

    @Suppress("DEPRECATION")
    private fun certDigests(info: PackageInfo, modern: Boolean): Set<String> {
        val certs: List<ByteArray> = if (modern) {
            val signing = info.signingInfo ?: return emptySet()
            val signers = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            signers.map { it.toByteArray() }
        } else {
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        return certs.map { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { b -> "%02x".format(b) }
        }.toSet()
    }

    fun install(context: Context, apk: File) {
        // Re-verify identity at install time: the file may have
        // been swapped since download() checked it, and only an
        // overlay of this package may reach the installer.
        val updatesDir = File(context.cacheDir, "updates")
        val canonical = apk.canonicalFile
        require(
            canonical.parentFile?.canonicalFile ==
                updatesDir.canonicalFile,
        ) { "更新包位置无效，已拒绝安装" }
        verifyOverlay(context, canonical)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            canonical,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
