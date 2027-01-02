package dev.yuxinqiao.kumone.ui.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yuxinqiao.kumone.ui.t

/**
 * 更新日志 — Android 记录，格式照 iOS：最新在上、旧的在下，
 * 标题「v旧版 → v新版」，**新增 / 修复 / 改进** 加粗，每次更新一张
 * 独立卡片。这里只写安卓自己的内容，不塞 iOS 日志。
 * 安卓第一个正式版不写更新日志（首版无上一版可对照），
 * 从第二个正式版起往后记录，之前的测试版也不补记。
 */
private data class ChangelogSection(
    val heading: String,
    val items: List<String>,
)

private data class ChangelogRelease(
    val title: String,
    val sections: List<ChangelogSection>,
)

private fun added(vararg items: String) =
    ChangelogSection("新增", listOf("· 新增许多未知Bug。") + items.map { "· $it" })

private fun fixed(vararg items: String) =
    ChangelogSection("修复", items.map { "· $it" })

private fun improved(vararg items: String) =
    ChangelogSection("改进", items.map { "· $it" })

private val androidChangelog: List<ChangelogRelease> = listOf(
    ChangelogRelease(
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

@Composable
fun ChangelogPage(onBack: () -> Unit) {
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
        androidChangelog.forEach { release ->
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
