package dev.yuxinqiao.kumone.ui.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yuxinqiao.kumone.ui.t

/**
 * 更新日志 (iOS v0.1.8 ChangelogView): newest first, one card per
 * version, 新增/修复/改进 bold. Text is the Chinese CHANGELOG.md
 * wording verbatim; the winter-special-edition entries are omitted
 * on Android by the user's standing exception.
 */
@Composable
fun ChangelogPage(onBack: () -> Unit) {
    PageScaffold(title = t("更新日志"), onBack = onBack) {
        CHANGELOG.forEach { (title, groups) ->
            item { PageSectionHeader(title) }
            item {
                PageCard {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        groups.forEachIndexed { gi, (name, items) ->
                            if (gi > 0) Spacer(Modifier.height(10.dp))
                            Text(
                                text = t(name),
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            items.forEach { entry ->
                                Text(
                                    text = "·" + entry,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val CHANGELOG: List<Pair<String, List<Pair<String, List<String>>>>> = listOf(
    "v0.1.8 → v0.1.9" to listOf(
        "新增" to listOf(
            "新增许多未知Bug。",
            "新增星海内置音源，支持汽水音乐。",
            "QQ音乐、汽水音乐在播放页点击专辑可以跳转到对应歌手的对应专辑页。",
            "网易云、QQ音乐、汽水音乐歌手主页全部歌曲完整显示，顺序与对应软件一致。",
        ),
        "修复" to listOf(
            "修复设置里存储空间点了没用的问题。",
            "修复QQ音乐搜索歌手没结果的问题。",
            "修复歌手主页歌曲只显示一部分的问题。",
            "修复搜索页没搜东西时显示平台选择的问题。",
            "修复我喜欢的音乐、抖音收藏封面在其他地方和横屏封面流不同步的问题。",
            "修复本地歌单搜索出来的歌不能左滑删除的问题。",
            "修复插件左滑删除按钮是白色圆圈的问题，改为红色图标。",
            "修复音源插件超时、灰度歌曲播不了的问题。",
            "修复汽水音乐听歌时长上报不准的问题（拖进度不再虚报秒数、单曲循环第二遍重新上报、切歌不再冒充播完）。",
            "修复播放页横屏跳转专辑后点返回不回播放页的问题。",
            "修复查看音源开关或排序一次后其他操作点不动的问题。",
            "修复一些已知问题。",
        ),
        "改进" to listOf(
            "QQ音乐、汽水音乐歌手主页样式改为网易云歌手主页样式。",
            "内置音源不在插件页显示，只在查看音源里显示。",
            "删除1010、七零喵内置音源，只保留Dialen和星海。",
            "显示会员标识默认开启。",
            "启用插件音源默认开启。",
            "QQ音乐、汽水音乐、pyncmd音源不再锁定，可以关闭。",
            "查看音源只保留排序提示，开关样式统一。",
        ),
    ),
    "v0.1.7 → v0.1.8" to listOf(
        "新增" to listOf(
            "新增更新日志功能（设置内查看）。",
            "新增检测到更新时查看更新日志功能。",
            "新增 3 种内置音源插件，替换原来的 6 种。",
            "网易云、QQ、汽水「我喜欢的音乐」和抖音收藏长按封面可编辑封面，只存本机。",
            "歌单和专辑里可以搜索歌曲，支持拼音首字母（比如打 gdhz 能搜出孤独患者）。",
        ),
        "修复" to listOf(
            "修复搜索页点击播放会替换当前播放列表的问题。",
            "修复本地歌单没有常驻置顶的问题。",
            "修复竖屏播放页点击封面打不开专辑的问题。",
            "修复后台听歌偶尔没声音的问题。",
            "修复查看音源拖动排序有时候会回到原本顺序的问题。",
            "修复随机播放时点上一首要点两次才能回到上一首歌的问题，现在点一次即可。",
            "解决了一些已知问题。",
        ),
        "改进" to listOf(
            "每日推荐、我的云盘、我的收藏、本地音乐、跨平台收藏、已下载、专辑、歌手主页、歌单横屏改为封面流。",
            "推荐、精选、漫游、搜索、最近播放、听歌报告、下载任务、设置横屏不做任何反应。",
            "删除音源优先级，调用音源的播放顺序根据设置里的查看音源排序。",
            "设置改为单独界面，左上角返回。",
            "重试、刷新按钮改为蓝色。",
        ),
    ),
)
