package dev.yuxinqiao.kumone.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 远程公告：启动拉仓库 main 的 announcement.json，编辑那个文件推 main
 * 就能给用户弹窗。enabled=false 不弹；同一 id 只弹一次（已看 id 存
 * 本机）；platforms 决定哪端弹；min/maxVersion 按本平台版本号比，
 * 留空不限。拉不到/解析失败就当没公告，绝不挡启动。
 */
data class RemoteAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val pollOptions: List<String> = emptyList(),
)

object RemoteAnnouncementFetcher {
    private const val URL =
        "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/announcement.json"

    suspend fun fetch(currentVersion: String): RemoteAnnouncement? =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Cache-Control", "no-cache")
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                if (!json.optBoolean("enabled", false)) return@runCatching null
                val id = json.optString("id").trim()
                val title = json.optString("title").trim()
                val body = json.optString("body").trim()
                if (id.isEmpty() || title.isEmpty() || body.isEmpty()) {
                    return@runCatching null
                }
                val platforms = json.optJSONArray("platforms")
                if (platforms != null && platforms.length() > 0) {
                    val mine = (0 until platforms.length())
                        .any { platforms.optString(it).equals("android", true) }
                    if (!mine) return@runCatching null
                }
                val min = json.optString("minVersion").trim()
                val max = json.optString("maxVersion").trim()
                if (min.isNotEmpty() && compareAppVersions(currentVersion, min) < 0) {
                    return@runCatching null
                }
                if (max.isNotEmpty() && compareAppVersions(currentVersion, max) > 0) {
                    return@runCatching null
                }
                val options = json.optJSONObject("poll")
                    ?.optJSONArray("options")
                    ?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it).trim() }
                            .filter { it.isNotEmpty() }
                    } ?: emptyList()
                RemoteAnnouncement(id, title, body, options)
            }.getOrNull()
        }

    /** 匿名投票：随机 token 只存本机，服务端只存哈希防重复。返回各选项票数。 */
    suspend fun vote(
        announcementId: String,
        optionIndex: Int,
        voterToken: String,
    ): List<Int>? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("https://pinely-feedback.pages.dev/vote")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = org.json.JSONObject()
                .put("announcementId", announcementId)
                .put("optionIndex", optionIndex)
                .put("voterToken", voterToken)
                .toString()
            conn.outputStream.use { it.write(payload.toByteArray()) }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val counts = JSONObject(text).optJSONArray("counts") ?: return@runCatching null
            (0 until counts.length()).map { counts.optInt(it) }
        }.getOrNull()
    }
}
