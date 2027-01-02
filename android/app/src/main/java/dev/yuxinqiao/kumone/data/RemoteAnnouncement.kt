package dev.yuxinqiao.kumone.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 远程公告：启动拉仓库 main 的 announcement.json，编辑那个文件推 main
 * 就能给用户弹窗。enabled=false 不弹；同一 id 只弹一次（已看 id 存
 * 本机）；platforms 决定哪端弹（缺失/空数组=不限）；min/maxVersion
 * 按本平台版本号比，留空不限。拉不到/解析失败就当没公告，绝不挡启动。
 *
 * 严格口径与后端一致：字段类型不对、超长、poll 选项含空项/非字符串/
 * 超 20 个，整份公告无效——绝不滤掉空项让选项下标错位（后端按原始
 * 下标校验，错位会投错项）。
 */
data class RemoteAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val pollOptions: List<String> = emptyList(),
)

/**
 * 投票结果：[optionIndex] 是服务端认定的已投选项（重复投票时是
 * 先前投的那项，不一定等于本次点的），UI 必须用它标已投，不能
 * 忽略了拿本次点击冒充。
 */
data class VoteResult(
    val counts: List<Int>,
    val optionIndex: Int,
    val alreadyVoted: Boolean,
)

object RemoteAnnouncementFetcher {
    private const val URL =
        "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/announcement.json"

    suspend fun fetch(currentVersion: String): RemoteAnnouncement? =
        try {
            withContext(Dispatchers.IO) {
                val conn = (URL(URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    // 公告改了要立刻生效: 不许命中 HTTP 缓存
                    // (Cache-Control 头管不住本地缓存读取)。
                    useCaches = false
                    setRequestProperty("Cache-Control", "no-cache")
                }
                if (conn.responseCode != 200) return@withContext null
                val text = conn.inputStream.bufferedReader().use {
                    val buf = CharArray(8192)
                    val sb = StringBuilder()
                    while (true) {
                        val n = it.read(buf)
                        if (n < 0) break
                        sb.append(buf, 0, n)
                        if (sb.length > 256 * 1024) return@withContext null
                    }
                    sb.toString()
                }
                val json = JSONObject(text)
                // 类型严格：enabled 必须是布尔 true，字符串 "true" 不算。
                if (json.opt("enabled") != true) return@withContext null
                val id = (json.opt("id") as? String)?.trim()
                val title = (json.opt("title") as? String)?.trim()
                val body = (json.opt("body") as? String)?.trim()
                if (id.isNullOrEmpty() || id.length > 100 ||
                    title.isNullOrEmpty() || title.length > 200 ||
                    body.isNullOrEmpty() || body.length > 10_000
                ) {
                    return@withContext null
                }
                if (json.has("platforms")) {
                    val platforms = json.optJSONArray("platforms")
                        ?: return@withContext null
                    if (platforms.length() > 10) return@withContext null
                    val entries = (0 until platforms.length()).map { index ->
                        (platforms.opt(index) as? String)?.trim()
                            ?.takeIf { it.isNotEmpty() && it.length <= 20 }
                            ?: return@withContext null
                    }
                    // 空数组 = 不限平台，保持旧口径。
                    if (entries.isNotEmpty() &&
                        entries.none { it.equals("android", true) }
                    ) {
                        return@withContext null
                    }
                }
                // min/maxVersion 出现了就必须是字符串，类型不对当公告
                // 无效，不能默默当不限版本（后端同口径）。
                for (key in listOf("minVersion", "maxVersion")) {
                    if (json.has(key)) {
                        val value = json.opt(key) as? String
                            ?: return@withContext null
                        if (value.trim().length > 64) return@withContext null
                    }
                }
                val min = json.optString("minVersion").trim()
                val max = json.optString("maxVersion").trim()
                if (min.isNotEmpty() && compareAppVersions(currentVersion, min) < 0) {
                    return@withContext null
                }
                if (max.isNotEmpty() && compareAppVersions(currentVersion, max) > 0) {
                    return@withContext null
                }
                val options: List<String> =
                    if (!json.has("poll") || json.isNull("poll")) {
                        emptyList()
                    } else {
                        val poll = json.optJSONObject("poll")
                            ?: return@withContext null
                        val arr = poll.optJSONArray("options")
                            ?: return@withContext null
                        // 空数组 = 普通公告无投票（占位公告即此写法）。
                        if (arr.length() > 20) {
                            return@withContext null
                        }
                        (0 until arr.length()).map { index ->
                            (arr.opt(index) as? String)?.trim()
                                ?.takeIf { it.isNotEmpty() && it.length <= 200 }
                                ?: return@withContext null
                        }
                    }
                RemoteAnnouncement(id, title, body, options)
            }
        } catch (e: CancellationException) {
            // 取消不能被吞成「没公告」，协程取消要往上抛。
            throw e
        } catch (e: Exception) {
            null
        }

    /**
     * 匿名投票：随机 token 只存本机，服务端只存哈希防重复。
     * 返回各选项票数 + 服务端认定的已投选项。带 platform/version
     * 给后端复核定向（platforms/min/max），防直接调 API 绕定向。
     */
    suspend fun vote(
        announcementId: String,
        optionIndex: Int,
        voterToken: String,
        version: String? = null,
    ): VoteResult? = try {
        withContext(Dispatchers.IO) {
            val conn = (URL("https://pinely-feedback.pages.dev/vote")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = JSONObject()
                .put("announcementId", announcementId)
                .put("optionIndex", optionIndex)
                .put("voterToken", voterToken)
                .put("platform", "android")
                .apply {
                    if (!version.isNullOrBlank()) put("version", version.trim())
                }
                .toString()
            conn.outputStream.use { it.write(payload.toByteArray()) }
            if (conn.responseCode != 200) return@withContext null
            val text = conn.inputStream.bufferedReader().use {
                val buf = CharArray(8192)
                val sb = StringBuilder()
                while (true) {
                    val n = it.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (sb.length > 64 * 1024) return@withContext null
                }
                sb.toString()
            }
            val json = JSONObject(text)
            if (json.opt("ok") != true) return@withContext null
            val countsArray = json.optJSONArray("counts")
                ?: return@withContext null
            if (countsArray.length() > 20) return@withContext null
            val counts = (0 until countsArray.length()).map { index ->
                val value = countsArray.opt(index) as? Number
                    ?: return@withContext null
                val asInt = value.toInt()
                if (value.toDouble() != asInt.toDouble() ||
                    asInt !in 0..10_000_000
                ) {
                    return@withContext null
                }
                asInt
            }
            val serverOption = (json.opt("optionIndex") as? Number)?.toInt()
                ?: return@withContext null
            if (serverOption !in 0..19) return@withContext null
            val alreadyVoted = when (val raw = json.opt("alreadyVoted")) {
                null, JSONObject.NULL -> false
                is Boolean -> raw
                else -> return@withContext null
            }
            VoteResult(counts, serverOption, alreadyVoted)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
