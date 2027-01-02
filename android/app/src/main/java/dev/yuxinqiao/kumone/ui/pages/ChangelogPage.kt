package dev.yuxinqiao.kumone.ui.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yuxinqiao.kumone.ui.PinelyColors
import dev.yuxinqiao.kumone.ui.SnowfallAlertDialog
import dev.yuxinqiao.kumone.ui.t
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 更新日志 — Android 记录，格式照 iOS：最新在上、旧的在下，
 * 标题「v旧版 → v新版」，**新增 / 修复 / 改进** 加粗，每次更新一张
 * 独立卡片。这里只写安卓自己的内容，不塞 iOS 日志。
 * 安卓第一个正式版不写更新日志（首版无上一版可对照），
 * 从第二个正式版起往后记录，之前的测试版也不补记。
 *
 * 照 iOS 联网同步：先显示内嵌快照，再拉 main 分支 CHANGELOG.md，
 * 只摘「### 安卓版 X.Y.Z」中文段替换——旧版不用更新软件就能看到
 * 新版日志；iOS 段、英文段一律不收。拉不到（离线/失败）就留快照。
 */
private data class ChangelogSection(
    val heading: String,
    val items: List<String>,
)

private data class ChangelogRelease(
    val version: String,
    val title: String,
    val sections: List<ChangelogSection>,
)

private fun added(vararg items: String) =
    ChangelogSection("新增", listOf("· 新增许多未知Bug。") + items.map { "· $it" })

private fun fixed(vararg items: String) =
    ChangelogSection("修复", items.map { "· $it" })

private fun improved(vararg items: String) =
    ChangelogSection("改进", items.map { "· $it" })

/** 内嵌快照：离线兜底，联网拉到更新的安卓段后整表替换。 */
private val androidChangelog: List<ChangelogRelease> = listOf(
    ChangelogRelease(
        version = "0.1.5",
        title = "v0.1.4 → v0.1.5",
        sections = listOf(
            added(
                "新增远程公告，重要通知可以推送到软件里，启动时弹窗显示一次，还可以带匿名投票。",
                "新增更新弹窗「查看更新日志」按钮，更新前可以先看新版改了什么。",
            ),
            fixed(
                "修复共享发布页标签与安卓版本号不一致时，应用内更新下载误报下载地址无效。",
            ),
        ),
    ),
    ChangelogRelease(
        version = "0.1.4",
        title = "v0.1.3 → v0.1.4",
        sections = listOf(
            added(),
            fixed(
                "修复横屏封面流标题与底下页面文字重叠。",
                "修复平台账号页粉色删除块盖住当前标识；现在左滑出现删除，删除前有最终确认。",
                "修复深色模式下每日推荐、最近播放、跨平台收藏和音乐云盘图标变成白色方块圆坨。",
            ),
        ),
    ),
    ChangelogRelease(
        version = "0.1.3",
        title = "v0.1.2 → v0.1.3",
        sections = listOf(
            added("新增本地歌单右上角三点菜单批量移除。"),
            fixed(
                "修复漫游播错版本，如 live 版或翻唱版；现在要求版本对应，播不了就换音源。",
                "修复自定义背景时本地歌单暗红容器和删除图标重影。",
                "修复歌单页不显示自定义背景图。",
                "修复自定义背景时透明卡片里面还有一层更深的方块。",
            ),
            improved(
                "改进封面加载，加入磁盘缓存，看过的封面和头像重启后秒开。",
                "改进本地歌单，改为长按拖动排序、左滑删除。",
                "改进本地歌单页布局，尽量照 iOS 的样子。",
            ),
        ),
    ),
    ChangelogRelease(
        version = "0.1.2",
        title = "v0.1.1 → v0.1.2",
        sections = listOf(
            added("新增更新日志联网同步，打开更新日志自动拉取最新安卓日志。"),
            fixed(
                "修复检查更新误报已是最新版本，识别不到同页发布的新安卓版。",
                "修复漫游切换平台歌曲不变、平台菜单与顶部栏重叠。",
            ),
            improved("改进自定义背景图时的卡片，改成半透明让背景透出，文字保持可读。"),
        ),
    ),
    ChangelogRelease(
        version = "0.1.1",
        title = "v0.1.0 → v0.1.1",
        sections = listOf(
            added(),
            fixed(
                "修复使用自定义背景时，歌单页与我的页、推荐页重叠穿透。",
                "修复底栏与搜索按钮之间有一坨黑影、底下文字透上来的问题。",
            ),
            improved(
                "改进歌单页，下载全部和导入到本地歌单移到右上角三个点菜单里。",
            ),
        ),
    ),
)

/** 最旧一段的上一版：首版 0.1.0 无日志段，标题仍要拼得出。 */
private val knownPreviousVersion = mapOf("0.1.1" to "0.1.0")

private suspend fun fetchAndroidChangelog(): List<ChangelogRelease>? =
    withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URL(
                "https://raw.githubusercontent.com/3012723276-dot/Pinely" +
                    "/refs/heads/main/CHANGELOG.md",
            ).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "Pinely Android")
            }
            try {
                if (connection.responseCode !in 200..299) return@runCatching null
                val body = connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        // CHANGELOG 再大也不该过 2MB，超了当拉取失败留快照。
                        if (out.size() > 2 * 1024 * 1024) return@runCatching null
                    }
                    out.toString(Charsets.UTF_8.name())
                }
                parseAndroidChangelog(body).ifEmpty { null }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }

/**
 * 只摘安卓中文段：`### 安卓版 0.1.1` 起段，到下一个平台标题
 * （`### iOS` / `### iOS版` / `### Android`）或版本标题（`## `）
 * 为止；段内只收 **新增 / 修复 / 改进** 下的 `·` 条目和结尾句。
 * 同版本重复段只留第一段（CHANGELOG 新到旧排列）。
 */
private fun parseAndroidChangelog(markdown: String): List<ChangelogRelease> {
    val androidHeading = Regex("""^###\s*安卓版\s*(\d+\.\d+\.\d+)\s*$""")
    val parsed = mutableListOf<Pair<String, List<ChangelogSection>>>()
    var version: String? = null
    var sections = mutableListOf<ChangelogSection>()
    var heading = ""
    var items = mutableListOf<String>()
    var keepSection = false

    fun flushSection() {
        if (items.isNotEmpty()) {
            sections += ChangelogSection(heading, items.toList())
        }
        items = mutableListOf()
    }

    fun flushRelease() {
        flushSection()
        val current = version
        if (current != null && sections.isNotEmpty() &&
            parsed.none { it.first == current }
        ) {
            parsed += current to sections.toList()
        }
        version = null
        sections = mutableListOf()
        heading = ""
        keepSection = false
    }

    for (rawLine in markdown.lineSequence()) {
        val line = rawLine.trim()
        val androidMatch = androidHeading.matchEntire(line)
        when {
            androidMatch != null -> {
                flushRelease()
                version = androidMatch.groupValues[1]
            }
            line.startsWith("## ") -> flushRelease()
            line.startsWith("### ") -> {
                val raw = line.removePrefix("### ").replace("*", "").trim()
                when {
                    // 平台切换标题：安卓英文段 / iOS 段都不收。
                    raw.startsWith("Android") || raw.startsWith("iOS") ||
                        raw.startsWith("安卓") -> flushRelease()
                    version != null && raw in listOf("新增", "修复", "改进") -> {
                        flushSection()
                        heading = raw
                        keepSection = true
                    }
                    else -> {
                        flushSection()
                        heading = ""
                        keepSection = false
                    }
                }
            }
            version != null && keepSection &&
                (line.startsWith("·") || line.startsWith("以上")) -> {
                // 条目照抄原文，「·」保留；只摘中文行。
                if (line.any { it in '一'..'鿿' }) items += line
            }
        }
    }
    flushRelease()

    // 0.1.0 是首版：CHANGELOG 里有它的段（拼上一版标题要用），
    // 但软件内不显示首版日志，算完标题再滤掉。
    return parsed.mapIndexed { index, (entryVersion, entrySections) ->
        val previous = parsed.getOrNull(index + 1)?.first
            ?: knownPreviousVersion[entryVersion]
        ChangelogRelease(
            version = entryVersion,
            title = if (previous != null) {
                "v$previous → v$entryVersion"
            } else {
                "v$entryVersion"
            },
            sections = entrySections,
        )
    }.filter { it.version != "0.1.0" }
}

@Composable
fun ChangelogPage(onBack: () -> Unit) {
    var releases by remember { mutableStateOf(androidChangelog) }
    LaunchedEffect(Unit) {
        fetchAndroidChangelog()?.let { releases = it }
    }
    PageScaffold(
        title = t("更新日志"),
        onBack = onBack,
        scrollKey = "scroll-changelog",
    ) {
        item {
            Spacer(Modifier.height(16.dp))
            PageCaption(t("安卓第一个正式版不写更新日志，后续版本起记录。"))
            Spacer(Modifier.height(12.dp))
        }
        releases.forEach { release ->
            item {
                PageCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                    ) {
                        Text(
                            text = release.title,
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        release.sections.forEachIndexed { index, section ->
                            Spacer(Modifier.height(if (index == 0) 14.dp else 20.dp))
                            Text(
                                text = t(section.heading),
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            section.items.forEach { item ->
                                Text(
                                    text = item,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}

/** 更新弹窗「查看更新日志」：只显示新版那一段，联网拉安卓段、离线用快照。 */
@Composable
fun UpdateChangelogDialog(version: String, onDismiss: () -> Unit) {
    var releases by remember { mutableStateOf(androidChangelog) }
    LaunchedEffect(Unit) { fetchAndroidChangelog()?.let { releases = it } }
    val release = releases.firstOrNull { it.version == version } ?: releases.firstOrNull()
    SnowfallAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(release?.title ?: t("更新日志")) },
        text = {
            Column {
                if (release == null) {
                    Text(t("更新日志加载失败，请稍后重试"))
                } else {
                    release.sections.forEachIndexed { index, section ->
                        if (index > 0) Spacer(Modifier.height(16.dp))
                        Text(t(section.heading), fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        section.items.forEach { item ->
                            Text(item, modifier = Modifier.padding(bottom = 4.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(t("完成"), color = PinelyColors.SpecifiedBlue)
            }
        },
    )
}
