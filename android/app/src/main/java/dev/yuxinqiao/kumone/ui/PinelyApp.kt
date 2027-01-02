package dev.yuxinqiao.kumone.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Velocity
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yuxinqiao.kumone.core.FfiPlaylistSummary
import dev.yuxinqiao.kumone.core.FfiSearchTrack
import dev.yuxinqiao.kumone.core.FfiUserProfile
import dev.yuxinqiao.kumone.data.AccountSlot
import dev.yuxinqiao.kumone.data.AppSettings
import dev.yuxinqiao.kumone.data.AppUpdater
import dev.yuxinqiao.kumone.data.AudioQuality
import dev.yuxinqiao.kumone.data.ReleaseInfo
import dev.yuxinqiao.kumone.data.RemoteAnnouncement
import dev.yuxinqiao.kumone.data.RemoteAnnouncementFetcher
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.AudioSourceItem
import dev.yuxinqiao.kumone.data.LocalStore
import dev.yuxinqiao.kumone.data.LikedPlaylists
import dev.yuxinqiao.kumone.data.LyricLine
import dev.yuxinqiao.kumone.data.MembershipBadgeInfo
import dev.yuxinqiao.kumone.data.MembershipKind
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.MyPlaylists
import dev.yuxinqiao.kumone.data.AudioSources
import dev.yuxinqiao.kumone.data.NeteasePlatformClient
import dev.yuxinqiao.kumone.data.NeteaseRepository
import dev.yuxinqiao.kumone.data.NoFullStreamException
import dev.yuxinqiao.kumone.data.NotConnectedException
import dev.yuxinqiao.kumone.data.PlatformClient
import dev.yuxinqiao.kumone.data.PlatformClients
import dev.yuxinqiao.kumone.data.Playlist
import dev.yuxinqiao.kumone.data.QrLoginSession
import dev.yuxinqiao.kumone.data.Track
import dev.yuxinqiao.kumone.data.compareAppVersions
import dev.yuxinqiao.kumone.data.userFacingMessage
import dev.yuxinqiao.kumone.data.netease.NeteaseAccountStore
import dev.yuxinqiao.kumone.data.netease.NeteaseRoamingMode
import dev.yuxinqiao.kumone.data.netease.NeteaseToplist
import dev.yuxinqiao.kumone.data.netease.NeteaseRoamingProvider
import dev.yuxinqiao.kumone.data.netease.NeteaseTrackJson
import dev.yuxinqiao.kumone.data.netease.NeteaseWebClient
import dev.yuxinqiao.kumone.data.netease.RoamingBatchProvider
import dev.yuxinqiao.kumone.data.netease.RoamingEngine
import dev.yuxinqiao.kumone.data.netease.RoamingMode
import dev.yuxinqiao.kumone.data.netease.RoamingPlaybackState
import dev.yuxinqiao.kumone.data.plugins.AudioSourceScheduler
import dev.yuxinqiao.kumone.data.plugins.AudioSourceStore
import dev.yuxinqiao.kumone.data.plugins.GreyResolution
import dev.yuxinqiao.kumone.data.plugins.LambdaGreySource
import dev.yuxinqiao.kumone.data.plugins.PluginAudioSources
import dev.yuxinqiao.kumone.data.plugins.PluginManager
import dev.yuxinqiao.kumone.data.plugins.PlatformSearchRequest
import dev.yuxinqiao.kumone.data.plugins.PluginCapability
import dev.yuxinqiao.kumone.data.plugins.PluginQuality
import dev.yuxinqiao.kumone.data.plugins.PluginRuntime
import dev.yuxinqiao.kumone.data.plugins.PreviewDetector
import dev.yuxinqiao.kumone.data.qq.QQArtist
import dev.yuxinqiao.kumone.data.qq.QQMembership
import dev.yuxinqiao.kumone.data.qq.QQSearchCategory
import dev.yuxinqiao.kumone.data.qq.QQException
import dev.yuxinqiao.kumone.data.qq.QQPlatformClientImpl
import dev.yuxinqiao.kumone.data.soda.SodaArtist
import dev.yuxinqiao.kumone.data.soda.NoCorrespondingVersionException
import dev.yuxinqiao.kumone.data.soda.PreviewOnlyException
import dev.yuxinqiao.kumone.data.soda.SodaPlatformClientImpl
import dev.yuxinqiao.kumone.data.soda.SodaSearchCategory
import dev.yuxinqiao.kumone.playback.PlayerEngine
import dev.yuxinqiao.kumone.ui.pages.AccountAvatar
import dev.yuxinqiao.kumone.ui.pages.AccountsPage
import dev.yuxinqiao.kumone.ui.pages.AudioSourcesPage
import dev.yuxinqiao.kumone.ui.pages.CommentsPage
import dev.yuxinqiao.kumone.ui.pages.CrossPlatformPage
import dev.yuxinqiao.kumone.ui.pages.DownloadedPage
import dev.yuxinqiao.kumone.ui.pages.ImmersivePlayerScreen
import dev.yuxinqiao.kumone.ui.pages.LibraryData
import dev.yuxinqiao.kumone.ui.pages.LibCoverFlowItem
import dev.yuxinqiao.kumone.ui.pages.LibLikedCoverArtwork
import dev.yuxinqiao.kumone.ui.pages.LibLikedCoverStore
import dev.yuxinqiao.kumone.ui.pages.LibCoverFlowPage
import dev.yuxinqiao.kumone.ui.pages.LandscapeTrackCoverFlow
import dev.yuxinqiao.kumone.ui.pages.LibraryPage
import dev.yuxinqiao.kumone.ui.pages.LikedSongsPage
import dev.yuxinqiao.kumone.ui.pages.ListeningReportPage
import dev.yuxinqiao.kumone.ui.pages.LocalMusicPage
import dev.yuxinqiao.kumone.ui.pages.LocalPlaylistsPage
import dev.yuxinqiao.kumone.ui.pages.OnboardingPage
import dev.yuxinqiao.kumone.ui.pages.PlayerMoreMenu
import dev.yuxinqiao.kumone.ui.pages.PluginsPage
import dev.yuxinqiao.kumone.ui.pages.QQBrowsePage
import dev.yuxinqiao.kumone.ui.pages.RecentPlaysPage
import dev.yuxinqiao.kumone.ui.pages.SettingsPage
import dev.yuxinqiao.kumone.ui.pages.SodaScenesPage
import dev.yuxinqiao.kumone.ui.pages.SourceSwitchBanner
import dev.yuxinqiao.kumone.ui.pages.UpdateChangelogDialog
import dev.yuxinqiao.kumone.ui.pages.loadExploreCategories
import dev.yuxinqiao.kumone.ui.pages.loadExplorePlaylists
import java.io.File
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Pinely Android main UI, rebuilt against the iOS v0.1.7 screenshots:
 * four tabs （推荐/精选/漫游/我的） in a floating glass capsule, search as a
 * separate round button (not a tab), glass mini player floating above the
 * tab bar. Navigation is a local state machine (no navigation library).
 *
 * Playback/lyrics/search go through [PlatformClients] dispatch (original
 * platform first, never a preview); platforms whose data layer is still
 * landing throw [NotConnectedException] and the UI says so plainly instead
 * of faking success.
 */

/**
 * Bottom space every scrollable page leaves for the floating glass
 * bars: the measured bar height PinelyApp provides (mini player +
 * tab capsule or minimized row, navigation-bar inset and user lift
 * included). The old fixed 124dp + lift underlapped three-button
 * navigation, ignored font/UI scaling, and left a mini-player-sized
 * hole with no track playing or the bar minimized.
 */
@Composable
private fun bottomBarSpace(): Dp = LocalBottomBarSpace.current

private enum class PinelyTab(val label: String, val glyph: PinelyGlyph) {
    Recommend("推荐", PinelyGlyph.Home),
    Explore("精选", PinelyGlyph.Grid),
    Roam("漫游", PinelyGlyph.Roam),
    Mine("我的", PinelyGlyph.Person),
}

private enum class TrackListKind { Favorites, Daily, Recent, CrossPlatform }

private enum class SubPage {
    Settings, Accounts, Plugins, AudioSources, Downloaded, Library,
    LocalMusic, Report, LocalPlaylists, Recent, QQBrowse, SodaScenes,
    CrossPlatform,
}

private data class TrackListRoute(val title: String, val kind: TrackListKind)

/**
 * Savers for navigation state. Rotation no longer recreates the Activity
 * (configChanges in the manifest), but dark-mode / font-scale / locale
 * changes and process death still do — plain remember reset the user to
 * 推荐 with the player closed. Everything that decides "which page am I
 * on" is rememberSaveable with these.
 */
private val PinelyTabSaver = listSaver<PinelyTab, String>(
    save = { listOf(it.name) },
    restore = { catching { PinelyTab.valueOf(it[0]) }.getOrDefault(PinelyTab.Recommend) },
)

private val SubPageSaver = listSaver<SubPage?, String>(
    save = { listOf(it?.name ?: "") },
    restore = { name -> SubPage.entries.firstOrNull { it.name == name[0] } },
)

private val TrackListRouteSaver = listSaver<TrackListRoute?, String>(
    save = { route -> route?.let { listOf(it.title, it.kind.name) } ?: emptyList() },
    restore = { saved ->
        if (saved.size < 2) null else TrackListRoute(
            title = saved[0],
            kind = catching { TrackListKind.valueOf(saved[1]) }
                .getOrDefault(TrackListKind.Favorites),
        )
    },
)

private val PlaylistSaver = listSaver<Playlist?, Any>(
    save = { playlist ->
        playlist?.let {
            listOf(
                it.id, it.platform.name, it.name, it.coverUrl ?: "",
                it.trackCount, it.playCount, it.description ?: "",
                it.ownPlaylist,
            )
        } ?: emptyList()
    },
    restore = { saved ->
        if (saved.size < 7) null else Playlist(
            id = saved[0] as String,
            platform = catching { MusicPlatform.valueOf(saved[1] as String) }
                .getOrDefault(MusicPlatform.NETEASE),
            name = saved[2] as String,
            coverUrl = (saved[3] as String).ifEmpty { null },
            trackCount = (saved[4] as Number).toLong(),
            playCount = (saved[5] as Number).toLong(),
            description = (saved[6] as String).ifEmpty { null },
            // 旧存档没有这一位: 按公开歌单 (false) 恢复, 不误套封面。
            ownPlaylist = saved.getOrNull(7) as? Boolean ?: false,
        )
    },
)

private val TrackSaver = listSaver<Track?, Any>(
    save = { track ->
        track?.let {
            listOf(
                it.id, it.platform.name, it.title, it.artists, it.album,
                it.coverUrl ?: "", it.durationMs, it.subtitle ?: "",
                it.grey, it.vip,
            )
        } ?: emptyList()
    },
    restore = { saved ->
        if (saved.size < 10) null else Track(
            id = saved[0] as String,
            platform = catching { MusicPlatform.valueOf(saved[1] as String) }
                .getOrDefault(MusicPlatform.NETEASE),
            title = saved[2] as String,
            artists = saved[3] as String,
            album = saved[4] as String,
            coverUrl = (saved[5] as String).ifEmpty { null },
            durationMs = (saved[6] as Number).toLong(),
            subtitle = (saved[7] as String).ifEmpty { null },
            grey = saved[8] as Boolean,
            vip = saved[9] as Boolean,
        )
    },
)

/** 漫游模式 per platform, named the way each platform names them (iOS Roaming.swift). */
private fun roamModes(platform: MusicPlatform): List<String> = when (platform) {
    MusicPlatform.NETEASE -> listOf("默认模式", "熟悉模式", "探索模式")
    MusicPlatform.QQ -> listOf("默认模式") // QQ 无漫游，不会选中
    MusicPlatform.SODA -> listOf(
        "默认模式", "熟悉模式", "新鲜模式", "DJ模式", "深夜 EMO", "驾车",
        "抖音漫游", "Chill 放松", "助眠模式", "怀旧老歌", "失恋必听",
        "打游戏", "快乐时光", "洗澡", "通勤必听", "动感健身", "电音",
        "好运", "图书馆", "粤语", "躺平",
    )
}

/** Everything sub-screens need, rebuilt each recomposition with fresh values. */
private class PinelyEnv(
    val repository: NeteaseRepository,
    val clients: Map<MusicPlatform, PlatformClient>,
    val roamingEngine: RoamingEngine,
    val pluginManager: PluginManager,
    val pluginRuntime: PluginRuntime,
    val settings: AppSettings,
    val store: LocalStore,
    val engine: PlayerEngine,
    val loggedIn: Boolean,
    val profile: FfiUserProfile?,
    val accountSlots: List<AccountSlot>,
    val dailyTracks: List<Track>,
    val recommended: List<Playlist>,
    val personalized: List<Playlist>,
    val userPlaylists: List<Playlist>,
    val homeLoading: Boolean,
    val homeError: String?,
    val exploreError: String?,
    val favoriteKeys: Set<String>,
    val currentKey: String?,
    val loadingKey: String?,
    val commonPlatform: MusicPlatform,
    val roamPlatform: MusicPlatform,
    val roamMode: String,
    /** 切漫游平台并返回该平台记住的模式，调用方据此立刻重启漫游。 */
    val setRoamPlatform: (MusicPlatform) -> String,
    val setRoamMode: (String) -> Unit,
    val play: (List<Track>, Int) -> Unit,
    /** 开始漫游专用：队列打上漫游标记，普通 [play] 一律清掉。 */
    val playRoaming: (List<Track>, Int) -> Unit,
    /** Fetch the next roaming batch and play it (queue tail / exhausted). */
    val refillRoaming: () -> Unit,
    val playFromSearch: (Track) -> Unit,
    val toggleFavorite: (Track) -> Unit,
    val openPlaylist: (Playlist) -> Unit,
    val openTrackList: (TrackListRoute) -> Unit,
    val openRoam: () -> Unit,
    val login: () -> Unit,
    val logout: () -> Unit,
    val message: (String) -> Unit,
    val openSettings: () -> Unit,
    val openAccounts: () -> Unit,
    /** 「我的」展开账号行点选切换 (iOS AccountSwitcherHeader.select). */
    /** 返回是否真切成功，失败时调用方别收起展开行。 */
    val selectAccount: (AccountSlot) -> Boolean,
    val openSubPage: (SubPage) -> Unit,
    val openComments: (Track) -> Unit,
    val switchSource: (Track, MusicPlatform) -> Unit,
    val accountsChanged: () -> Unit,
    /** 手动切插件音源后清双路发声表 (插件无平台归属)。 */
    val clearServingTrack: (String) -> Unit,
    val commonPlatformChanged: () -> Unit,
    val refresh: () -> Unit,
)

private fun FfiSearchTrack.toTrack(): Track = Track(
    id = id.toString(),
    platform = MusicPlatform.NETEASE,
    title = name,
    artists = artistNames,
    album = albumName,
    coverUrl = albumPicUrl,
    durationMs = durationMs,
    subtitle = subtitle,
)

private fun FfiPlaylistSummary.toPlaylist(): Playlist = Playlist(
    id = id.toString(),
    platform = MusicPlatform.NETEASE,
    name = name,
    coverUrl = coverImgUrl,
    trackCount = trackCount,
    playCount = playCount,
)

/**
 * Turns any failure into a plain-language sentence for the screen.
 * The raw error (decoder text, HTTP codes) goes to the log only.
 */
/** runCatching that never swallows cancellation: a cancelled
 *  coroutine must unwind, not fall into error handling that then
 *  writes state / retries / logs a fake failure. */
private inline fun <T> catching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

private fun humanError(fallback: String, error: Throwable?): String {
    // Into RunLog, not just logcat: this is the funnel most UI failures
    // pass through （首页/搜索/歌单/登录）, and logcat-only meant the
    // 运行日志 page never saw them. Throttled by fallback text because
    // retry loops (QR-login polling) call this every 1.5 s.
    if (error != null) {
        RunLog.logThrottled(RunLog.Level.WARN, "ui", fallback, fallback, error)
    }
    return fallback
}

/**
 * Real installed versionName (build.gradle.kts kumoneVersion, injected by
 * the build workflow). About/settings/feedback and the update check must
 * read this instead of a hardcoded string — the old "0.1.1-Beta1" literal
 * stayed on screen through Beta11.
 */
private fun currentVersionName(context: Context): String =
    catching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "未知"

/**
 * Cross-platform same-song verification (strict, user rule
 * 对应版本严格匹配）: a same-title hit on another platform is
 * only the same song when ALL of these hold —
 * - normalised titles are exactly equal;
 * - both sides name an artist and the artist tokens overlap
 *   exactly (no substring matching: 王菲 must not match 王菲菲，
 *   and a wanted track with no artist never matches);
 * - the version-marker sets （现场/live/翻唱/伴奏/…) extracted
 *   with word boundaries are identical on both sides (the old
 *   substring test matched "live" inside "alive" and let a
 *   marker on the wanted side wave through any candidate);
 * - both durations are known and agree within tolerance
 *   (hard gate: unknown duration on either side rejects).
 * Candidates come back closest-duration first.
 */
private fun normalizeSongText(text: String): String =
    text.lowercase().filter { it.isLetterOrDigit() }

private fun artistTokens(artists: String): List<String> =
    artists.split('/', '、', ',', '&', ';', '；')
        .map { normalizeSongText(it.removeSuffix("feat.").removeSuffix("ft.")) }
        .filter { it.isNotEmpty() }

private val versionMarkers = listOf(
    "live", "现场", "演唱会", "翻唱", "cover", "伴奏", "instrumental",
    "karaoke", "remix", "混音", "dj版", "加速", "慢速", "钢琴版",
    "吉他版", "纯音乐", "片段", "试听", "demo", "清唱", "合唱版",
    "女声版", "男声版", "童声版", "粤语版", "国语版", "日语版", "韩语版",
)

/** Splits title/album/subtitle into segments on brackets and
 *  separators so markers match as whole words/segments, never as
 *  substrings of a longer word. */
private fun songTextSegments(track: Track): List<String> =
    listOf(track.title, track.album, track.subtitle.orEmpty())
        .flatMap { text ->
            text.lowercase().split(
                ' ', '(', ')', '（', '）', '[', ']', '【', '】',
                '-', '—', '_', '/', '·', ':', '：', ',', '，',
            )
        }
        .map { normalizeSongText(it) }
        .filter { it.isNotEmpty() }

private fun versionMarkerSet(track: Track): Set<String> {
    val segments = songTextSegments(track)
    return versionMarkers.filter { marker ->
        val normalized = normalizeSongText(marker)
        segments.any { segment ->
            segment == normalized ||
                // CJK version suffixes: 现场版 / 钢琴版 style segments
                // where the marker is the whole segment plus 版.
                segment == normalized + "版" ||
                // A segment that is exactly the marker with a
                // trailing version word, e.g. "liveversion".
                segment == normalized + "version"
        }
    }.toSet()
}

private fun sameSongCandidates(wanted: Track, candidates: List<Track>): List<Track> {
    val wantedTitle = normalizeSongText(wanted.title)
    if (wantedTitle.isEmpty()) return emptyList()
    // 歌手必填：no artist on the wanted side, no cross-platform match.
    val wantedArtists = artistTokens(wanted.artists)
    if (wantedArtists.isEmpty()) return emptyList()
    // 时长硬门：unknown wanted duration never matches.
    if (wanted.durationMs <= 0) return emptyList()
    val wantedMarkers = versionMarkerSet(wanted)
    val wantedAlbum = normalizeSongText(wanted.album)
    fun score(candidate: Track): Int {
        var value = 0
        val candidateArtists = artistTokens(candidate.artists)
        if (candidateArtists.toSet() == wantedArtists.toSet()) {
            value += 100
        } else if (wantedArtists.all { it in candidateArtists }) {
            value += 60
        }
        if (wantedAlbum.isNotEmpty() &&
            normalizeSongText(candidate.album) == wantedAlbum
        ) {
            value += 50
        }
        return value
    }
    return candidates.filter { candidate ->
        if (normalizeSongText(candidate.title) != wantedTitle) return@filter false
        // 版本标记词边界 + 双方集合一致：a live wanted track only
        // matches a live candidate, a studio track never matches
        // a live/cover/伴奏 candidate.
        if (versionMarkerSet(candidate) != wantedMarkers) return@filter false
        val candidateArtists = artistTokens(candidate.artists)
        if (candidateArtists.isEmpty()) return@filter false
        // Exact token overlap only.
        if (wantedArtists.none { it in candidateArtists }) return@filter false
        if (candidate.durationMs <= 0) return@filter false
        val diffMs = kotlin.math.abs(candidate.durationMs - wanted.durationMs)
        val toleranceMs = maxOf(10_000L, wanted.durationMs * 5 / 100)
        if (diffMs > toleranceMs) return@filter false
        true
    }.sortedWith(
        compareByDescending<Track> { score(it) }.thenBy {
            kotlin.math.abs(it.durationMs - wanted.durationMs)
        },
    )
}

/** Settings quality -> plugin/grey-chain quality (the grey chain
 *  used to hardcode LOSSLESS, ignoring the 音质 setting). */
private fun pluginQualityFor(quality: AudioQuality): PluginQuality =
    when (quality) {
        AudioQuality.STANDARD, AudioQuality.NAC -> PluginQuality.STANDARD
        AudioQuality.HIGHER -> PluginQuality.HIGHER
        AudioQuality.EXHIGH -> PluginQuality.EXHIGH
        AudioQuality.LOSSLESS -> PluginQuality.LOSSLESS
        AudioQuality.HIRES, AudioQuality.ZHENPIN, AudioQuality.ATMOS ->
            PluginQuality.HIRES
    }

/** Rank of a neteaseLevel-style quality string, for comparing a
 *  downloaded file's quality against the selected tier. */
private fun qualityRank(level: String): Int = when (level.lowercase()) {
    "standard" -> 0
    "higher" -> 1
    "exhigh" -> 2
    "lossless" -> 3
    "hires" -> 4
    else -> 0
}

@Composable
fun PinelyApp(settings: AppSettings) {
    // In-app language (iOS AppLanguage): follow the persisted choice;
    // t() reads I18n.current, so switching re-localizes in place.
    SideEffect { I18n.sync(settings) }
    val context = LocalContext.current
    // Long-lived objects (engine, clients, plugin manager, roaming)
    // must hold the application context, never the Activity: the
    // engine outlives recreation in PlaybackService, and an Activity
    // reference inside it (or its callbacks) leaked the whole
    // composition. UI-only work below still uses [context].
    val appContext = remember { context.applicationContext }
    val appVersionName = remember { currentVersionName(context) }
    val repository = remember { NeteaseRepository(appContext) }
    val store = remember { LocalStore(appContext) }
    // Process-wide engine: Activity recreation (rotation, dark-mode or
    // font-scale change — no configChanges in the manifest) must not
    // spawn a fresh engine with an empty queue while PlaybackService
    // keeps playing; that left currentTrack null and the mini player
    // gone mid-song. Reuse the live instance (release() clears it).
    val engine = remember { PlayerEngine.activeInstance ?: PlayerEngine(appContext) }
    val clients = remember { PlatformClients.create(appContext, repository) }
    // Plugin runtime (lx protocol, QuickJS): manager seeds the bundled
    // Pinely aggregate source on first run; rows sync into 查看音源 via LocalStore adapter.
    val pluginRuntimeRef = remember { arrayOfNulls<PluginRuntime>(1) }
    val pluginManager = remember {
        val adapter = object : AudioSourceStore {
            override fun audioSources(): List<AudioSourceItem> = store.audioSources()
            override fun saveAudioSources(items: List<AudioSourceItem>) =
                store.saveAudioSources(items)
        }
        PluginManager(
            appContext,
            onPluginsChanged = { plugins ->
                catching { PluginAudioSources.sync(adapter, plugins) }
                    .onFailure { RunLog.warn("plugin", "插件音源行同步失败", it) }
            },
            onInvalidate = { id -> pluginRuntimeRef[0]?.invalidate(id) },
            logger = { level, message -> RunLog.log(level, "plugin", message) },
        )
    }
    val pluginRuntime = remember {
        PluginRuntime(
            scriptProvider = { pluginManager.scriptSource(it) },
            logger = { level, message -> RunLog.log(level, "plugin", message) },
        ).also { pluginRuntimeRef[0] = it }
    }
    // The scheduler previously got no logger at all, so every 音源失败/
    // 试听跳过/超时/全部失败跳歌 record was dropped on the floor.
    val audioSourceScheduler = remember {
        AudioSourceScheduler(
            logger = { level, message -> RunLog.log(level, "source", message) },
        )
    }
    // Roaming: 网易云/汽水 only, 网易云 default (iOS screenshot default).
    val roamingEngine = remember {
        val web = NeteaseWebClient(appContext)
        val neteaseProvider = NeteaseRoamingProvider(web)
        val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
        RoamingEngine(
            providers = mapOf(
                MusicPlatform.NETEASE to neteaseProvider,
                MusicPlatform.SODA to RoamingBatchProvider { mode ->
                    val sodaMode = (mode as? RoamingMode.Soda)?.mode
                    if (soda == null || sodaMode == null) {
                        emptyList()
                    } else {
                        // data/soda has its own SodaRoamingMode enum; map by title.
                        val mapped = dev.yuxinqiao.kumone.data.soda.SodaRoamingMode.entries
                            .firstOrNull { it.title == sodaMode.title }
                        if (mapped == null) emptyList() else soda.roamingTracks(mapped)
                    }
                },
            ),
            neteaseTrash = neteaseProvider::trash,
        )
    }
    val scope = rememberCoroutineScope()
    // 漫游平台/模式 are UI state; persisted here until the data layer owns them.
    val uiPrefs = remember {
        context.applicationContext.getSharedPreferences("pinely-ui", 0)
    }

    // Navigation state is rememberSaveable (see savers above): any
    // Activity recreation must land back on the same tab / sub-page /
    // playlist / search / comments, never reset to 推荐. Explicit keys:
    // positional saveable keys shift if composition structure above
    // changes, which would restore the wrong slot (tab -> 推荐).
    var tab by rememberSaveable(key = "nav-tab", stateSaver = PinelyTabSaver) {
        mutableStateOf(PinelyTab.Recommend)
    }
    var detailPlaylist by rememberSaveable(key = "nav-detail", stateSaver = PlaylistSaver) {
        mutableStateOf<Playlist?>(null)
    }
    var trackListRoute by rememberSaveable(key = "nav-route", stateSaver = TrackListRouteSaver) {
        mutableStateOf<TrackListRoute?>(null)
    }
    var subPage by rememberSaveable(key = "nav-subpage", stateSaver = SubPageSaver) {
        mutableStateOf<SubPage?>(null)
    }
    var showSearch by rememberSaveable(key = "nav-search") { mutableStateOf(false) }
    var commentsTrack by rememberSaveable(key = "nav-comments", stateSaver = TrackSaver) {
        mutableStateOf<Track?>(null)
    }
    var sourceBanner by remember { mutableStateOf<String?>(null) }
    // Sleep timer as a persisted deadline, not a minute count:
    // recreation used to restart the full duration, and expiry
    // during resolve was dropped because isPlaying was false.
    var sleepDeadlineMs by rememberSaveable {
        mutableLongStateOf(uiPrefs.getLong("sleep_deadline_ms", 0L))
    }
    var updateInfo by remember { mutableStateOf<ReleaseInfo?>(null) }
    var showUpdateChangelog by remember { mutableStateOf(false) }
    var announcement by remember { mutableStateOf<RemoteAnnouncement?>(null) }
    var updateProgress by remember { mutableStateOf<Int?>(null) }
    // rememberSaveable：旋转已由 manifest configChanges 挡住不重建，
    // 但深色模式/字体/进程被杀重建时仍要停在播放页，别被关掉。
    var playerExpanded by rememberSaveable(key = "nav-player") { mutableStateOf(false) }
    // 进播放页前的导航快照：下滑关闭必须回到原来页面。播放页手势
    // 曾穿透到底栏误触「推荐」把 tab/子页清掉，关闭时按快照恢复兜底。
    var playerReturnTab by rememberSaveable(key = "nav-return-tab", stateSaver = PinelyTabSaver) {
        mutableStateOf(PinelyTab.Recommend)
    }
    var playerReturnDetail by rememberSaveable(key = "nav-return-detail", stateSaver = PlaylistSaver) {
        mutableStateOf<Playlist?>(null)
    }
    var playerReturnRoute by rememberSaveable(key = "nav-return-route", stateSaver = TrackListRouteSaver) {
        mutableStateOf<TrackListRoute?>(null)
    }
    var playerReturnSubPage by rememberSaveable(key = "nav-return-subpage", stateSaver = SubPageSaver) {
        mutableStateOf<SubPage?>(null)
    }
    var playerReturnSearch by rememberSaveable(key = "nav-return-search") { mutableStateOf(false) }
    // 播放页内专辑/歌手浮层横屏封面流：SHEET 雪层照封面流开关门控
    // 且不受倾斜（与资料库封面流同一规矩），状态由浮层报上来。
    var playerCoverFlowActive by remember { mutableStateOf(false) }
    fun expandPlayer() {
        playerReturnTab = tab
        playerReturnDetail = detailPlaylist
        playerReturnRoute = trackListRoute
        playerReturnSubPage = subPage
        playerReturnSearch = showSearch
        playerExpanded = true
    }
    fun closePlayer() {
        playerExpanded = false
        playerCoverFlowActive = false
        tab = playerReturnTab
        detailPlaylist = playerReturnDetail
        trackListRoute = playerReturnRoute
        subPage = playerReturnSubPage
        showSearch = playerReturnSearch
    }
    var loginVisible by rememberSaveable(key = "nav-login") { mutableStateOf(false) }
    // 横屏封面流全屏（我的/资料库）时整排底栏不组合（迷你条+菜单+搜索钮）。
    // Base page and playlist-detail overlay are composed at the same
    // time and both report cover-flow state; one shared boolean made
    // them fight (base SideEffect false vs detail true every
    // recomposition, bottom bar/snow flickering). Keep them apart:
    // the detail's report wins while it is open, the base report
    // takes over again on close.
    var baseCoverFlowActive by remember { mutableStateOf(false) }
    var detailCoverFlowActive by remember { mutableStateOf(false) }
    // Tab/search/route/detail scroll positions live at the root:
    // those screens leave composition on every tab or page switch,
    // and a list state remembered inside them died with them, so
    // returning always landed back at the top. Keyed saveable states
    // also survive recreation. Detail/route keep one state each and
    // are reset below when a different playlist/route opens.
    val recommendListState = rememberKeyedLazyListState("scroll-recommend")
    val exploreListState = rememberKeyedLazyListState("scroll-explore")
    val mineListState = rememberKeyedLazyListState("scroll-mine")
    val searchListState = rememberKeyedLazyListState("scroll-search")
    val searchArtistListState =
        rememberKeyedLazyListState("scroll-search-artist")
    val trackListState = rememberKeyedLazyListState("scroll-track-list")
    val detailListState = rememberKeyedLazyListState("scroll-detail")
    // Measured floating-bar height (see LocalBottomBarSpace). Starts
    // at an estimate so the first frame's spacers are close; the
    // bar's onSizeChanged replaces it with the real height including
    // navigation-bar inset. Retained while the bar is hidden
    // (player/comments/cover flow) so underlying pages do not
    // reflow under the overlay and jump on return.
    var measuredBottomBarSpace by remember { mutableStateOf<Dp?>(null) }
    // Which playlist/route the retained detail/route scroll state
    // belongs to; opening a different one starts at the top, while
    // recreation with the same one keeps the restored position.
    var detailScrollOwner by rememberSaveable(key = "scroll-detail-owner") {
        mutableStateOf("")
    }
    var trackListScrollOwner by rememberSaveable(
        key = "scroll-track-list-owner",
    ) { mutableStateOf("") }
    // 横屏规则照 iOS (IOSMainWindow.locksPortraitForCurrentPage)：
    // 嵌套页把自己的锁状态报上来——搜索里打开歌手主页是推入页
    // (放行横屏封面流)，资料库内部的最近播放/听歌报告/下载任务
    // 要锁，已下载页切到下载任务 tab 要锁。
    var searchArtistOpen by remember { mutableStateOf(false) }
    var libraryNestedPortraitLock by remember { mutableStateOf(false) }
    var downloadedTasksSelected by remember { mutableStateOf(false) }
    // 设置里打开的账号/插件/查看音源照 iOS 设置 sheet 锁竖屏；
    // 从我的页直接打开账号是推入页，放行。
    var settingsChildPortraitLock by remember { mutableStateOf(false) }
    // 平台账号页切网易云只翻两处 active 标记、不换共享 jar，而
    // repository.syncAccountSlot 见 active id 已一致就跳过换 jar，
    // 结果界面是新账号、请求还是旧账号。记住上次已知网易云
    // active id，accountsChanged 时发现变了就在 PinelyApp 这边
    // 补 switchAccount 真换 jar（见 env.accountsChanged）。
    var lastKnownNeteaseActiveId by remember {
        mutableStateOf(
            store.accountSlots(MusicPlatform.NETEASE)
                .firstOrNull { it.active }?.id,
        )
    }
    // 底栏收起（照 iOS 26 tabBarMinimizeBehavior(.onScrollDown)）：
    // 内容快速上滑（向下滚动）时四 tab 胶囊收成当前 tab 圆钮，
    // 迷你播放条落到同一排中间，搜索圆钮在右（截图形态）；
    // 向下回滑、点左圆钮展开。没歌时不收（中间没迷你胶囊）。
    var bottomBarMinimized by remember { mutableStateOf(false) }
    var bottomBarScrollAccum by remember { mutableFloatStateOf(0f) }

    var loggedIn by remember { mutableStateOf(repository.isLoggedIn()) }
    var refreshVersion by remember { mutableIntStateOf(0) }
    var favoritesVersion by remember { mutableIntStateOf(0) }
    // One in-flight platform sync per song: a rapid second heart tap
    // must not race two writes to the platform「我喜欢」.
    val favoriteSyncInFlight = remember { mutableSetOf<String>() }
    var accountsVersion by remember { mutableIntStateOf(0) }
    var commonVersion by remember { mutableIntStateOf(0) }
    var profile by remember { mutableStateOf<FfiUserProfile?>(null) }
    var dailyTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var recommended by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var personalized by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var userPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var homeLoading by remember { mutableStateOf(false) }
    var homeError by remember { mutableStateOf<String?>(null) }
    var exploreError by remember { mutableStateOf<String?>(null) }
    var loadingKey by remember { mutableStateOf<String?>(null) }
    // 初始化先从引擎进程级缓存恢复：横竖屏/重建后歌还在播、
    // onTrackStarted 不重触发，歌词不能从空开始。
    var lyrics by remember {
        mutableStateOf(
            engine.currentTrack?.let { engine.cachedLyrics(it.key) } ?: emptyList(),
        )
    }
    var lyricsKey by remember {
        mutableStateOf(
            engine.currentTrack?.key?.takeIf { engine.cachedLyrics(it).isNotEmpty() },
        )
    }
    var lyricsLoading by remember { mutableStateOf(false) }
    // Single-flight lyrics fetch: onTrackStarted, the current-track
    // effect, the player-open effect and the engine's lock-screen
    // fetch used to race up to four identical requests per song.
    val lyricsFetchInFlight = remember { mutableSetOf<String>() }
    // Start/finish reporting serialised in callback order: fired
    // as independent launches, a fast skip could deliver finish
    // before start. Callbacks run on the engine scope (not the
    // composition scope), so recreation cannot drop or leak them.
    val reportMutex = remember { kotlinx.coroutines.sync.Mutex() }
    // 双路时长上报: 队列曲 key -> 实际发声的跨平台曲目
    // (QQ/汽水同名兜底命中的那首)。同平台/插件/本地/下载
    // 发声不入表 = 只记队列平台一份, 不双倍。解析链每次
    // 返回前写表 (含预取), 开播/结算按表双路各报。
    val servingTracks = remember {
        java.util.concurrent.ConcurrentHashMap<String, Track>()
    }
    // First launch: full-screen onboarding until seen (iOS IOSMainWindow).
    var showOnboarding by remember {
        mutableStateOf(!settings.hasSeenOnboarding)
    }
    var banner by remember { mutableStateOf<String?>(null) }
    var roamPlatform by remember {
        mutableStateOf(
            catching {
                MusicPlatform.valueOf(
                    uiPrefs.getString("roam_platform", MusicPlatform.NETEASE.name)
                        ?: MusicPlatform.NETEASE.name,
                )
            }.getOrDefault(MusicPlatform.NETEASE).let {
                if (it == MusicPlatform.QQ) MusicPlatform.NETEASE else it
            },
        )
    }
    var roamMode by remember {
        mutableStateOf(uiPrefs.getString("roam_mode_${roamPlatform.name}", "默认模式") ?: "默认模式")
    }

    // PlayerEngine state may not be Compose-backed; a light tick keeps the
    // mini player / player page / current-row highlight in sync regardless.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500L)
            tick += 1L
        }
    }
    // Reading tick subscribes this composition to the 500ms refresh above.
    val tickValue = tick
    if (tickValue < 0L) return

    // 主界面环境色 follows the exact current track's artwork.
    LaunchedEffect(engine.currentTrack?.coverUrl) {
        MainWindowAmbientState.coverUrl = engine.currentTrack?.coverUrl
    }

    fun showMessage(text: String) {
        banner = text
    }

    LaunchedEffect(banner) {
        if (banner != null) {
            delay(3_500L)
            banner = null
        }
    }

    // 双路报时长分发: 队列平台照常记, 发声平台 (跨平台兜底
    // 命中的真实平台曲目) 也记一份; 同平台只记一次不双倍
    // (servingTracks 只存跨平台发声, 见解析链)。第三方插件/
    // 酷狗酷我/pyncmd/本地/下载无发声平台归属, 只记队列平台。
    // 本机统计不在这里双记, 仍只记队列曲一份。
    suspend fun reportStartDual(track: Track) {
        val targets = listOfNotNull(track, servingTracks[track.key])
            .distinctBy { it.platform }
        for (target in targets) {
            try {
                when (val c = clients[target.platform]) {
                    is NeteasePlatformClient -> c.reportPlayStart(target)
                    is QQPlatformClientImpl -> c.reportPlayStart(target)
                    is SodaPlatformClientImpl -> c.reportPlayStart(target)
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                RunLog.warn(
                    "player",
                    "播放上报失败（${target.platform.displayName}）：" +
                        "《${target.title}》",
                    error,
                )
            }
        }
    }

    suspend fun reportFinishDual(
        track: Track,
        seconds: Int,
        finished: Boolean,
    ) {
        val targets = listOfNotNull(track, servingTracks[track.key])
            .distinctBy { it.platform }
        // 结算完清表: 下一首同 key 重新解析会重写, 残留不能
        // 串到下一次播放。
        servingTracks.remove(track.key)
        for (target in targets) {
            try {
                when (val c = clients[target.platform]) {
                    is NeteasePlatformClient ->
                        c.reportPlayFinish(target, seconds)
                    is QQPlatformClientImpl ->
                        c.reportPlayFinish(target, seconds)
                    is SodaPlatformClientImpl ->
                        c.reportPlayFinish(target, seconds, finished)
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val retryNote =
                    if (target.platform == MusicPlatform.NETEASE) ""
                    else "，已进重试队列"
                RunLog.warn(
                    "player",
                    "播放时长上报失败（${target.platform.displayName}）：" +
                        "《${target.title}》${seconds}秒$retryNote",
                    error,
                )
            }
        }
    }

    SideEffect {
        engine.resolver = resolver@{ track, matchingGeneration, excludedUrls ->
            // Local files and finished downloads play offline first —
            // unless that exact file already died in the player
            // (bad-stream retry), in which case fall through to the
            // platform / grey chain instead of replaying it.
            if (track.id.startsWith("content://") || track.id.startsWith("file://")) {
                if (track.id in excludedUrls) {
                    throw IllegalStateException("本地文件播放失败：《${track.title}》")
                }
                RunLog.info("player", "本地文件播放：《${track.title}》")
                servingTracks.remove(track.key)
                return@resolver track.id
            }
            // Downloaded file: an explicit download is not the
            // audio cache, so enableAudioCache must not gate it
            // (turning cache off used to break offline playback of
            // downloaded songs). It only pre-empts the original
            // platform when its quality meets the selected tier;
            // a lower-quality download is the offline fallback
            // after the original platform fails (below).
            val downloadedUri = LibraryData.downloads(appContext)
                .localUri(track)?.toString()
                ?.takeIf { it !in excludedUrls }
            if (downloadedUri != null) {
                val recordQuality = LibraryData.downloads(appContext)
                    .recordFor(track)?.quality ?: "standard"
                if (qualityRank(recordQuality) >=
                    qualityRank(settings.audioQuality.neteaseLevel)
                ) {
                    RunLog.info("player", "已下载文件播放：《${track.title}》")
                    servingTracks.remove(track.key)
                    return@resolver downloadedUri
                }
            }
            // Plugin-platform search results carry a synthetic id
            // (plugin:<pluginId>:<trackId>); resolve them through
            // that plugin directly instead of a platform client.
            if (track.id.startsWith("plugin:")) {
                val rest = track.id.removePrefix("plugin:")
                val pluginId = rest.substringBefore(':')
                val pluginTrackId = rest.substringAfter(':', "")
                val plugin = pluginManager.plugins.value
                    .firstOrNull { it.id == pluginId && it.isEnabled }
                    ?: throw IllegalStateException(
                        "插件平台已关闭，无法播放《${track.title}》",
                    )
                val resolved = pluginRuntime.resolveAudioSource(
                    plugin,
                    track.copy(id = pluginTrackId),
                    pluginQualityFor(settings.audioQuality),
                ) ?: throw IllegalStateException(
                    "插件平台没给整曲：《${track.title}》",
                )
                val raw = resolved.url.trim()
                val url = when {
                    raw.startsWith("https://", ignoreCase = true) -> raw
                    raw.startsWith("http://", ignoreCase = true) ->
                        "https://" + raw.substring("http://".length)
                    else -> throw IllegalStateException(
                        "插件平台返回了不可用的链接",
                    )
                }
                if (url in excludedUrls ||
                    PreviewDetector.isPreviewUrl(url)
                ) {
                    throw IllegalStateException(
                        "插件平台返回试听/已证伪链接：《${track.title}》",
                    )
                }
                // 插件平台无平台归属: 只记队列平台。
                servingTracks.remove(track.key)
                return@resolver url
            }
            val client = clients[track.platform]
            if (client == null) {
                RunLog.error(
                    "player",
                    "${track.platform.displayName}暂未接通，无法播放《${track.title}》",
                )
                throw NotConnectedException(t("%@暂未接通", t(track.platform.displayName)))
            }
            try {
                val originalUrl = client.resolvePlayableUrl(track)
                // Bad-stream retry: the original platform handing back
                // the exact URL that just died (or a preview) is a
                // confirmed no-full-stream verdict for this attempt —
                // walk the 查看音源 order excluding it.
                if (originalUrl in excludedUrls ||
                    ((originalUrl.startsWith("http://", ignoreCase = true) ||
                        originalUrl.startsWith("https://", ignoreCase = true)) &&
                        PreviewDetector.isPreviewUrl(originalUrl))
                ) {
                    // 坏流/试听链接多半是网易云缓存里那条: 先失效,
                    // 免得下次播放/重试又把死链接递回来。
                    if (track.platform == MusicPlatform.NETEASE) {
                        track.id.toLongOrNull()?.let {
                            repository.invalidatePlaybackUrl(it)
                        }
                    }
                    throw NoFullStreamException(
                        "原平台返回已证伪/试听链接，换源重试",
                    )
                }
                // 原平台发声 = 队列平台, 只记一份。
                servingTracks.remove(track.key)
                originalUrl
            } catch (cancelled: CancellationException) {
                // User skipped / superseded: never walk sources for a
                // track nobody is waiting on anymore.
                throw cancelled
            } catch (originalError: Exception) {
                // Original platform exhausted (grey / no VIP / 风控）:
                // warn here, then the 查看音源 walk below logs each
                // source it tries and skips.
                RunLog.warn(
                    "source",
                    "原平台解析失败（${track.platform.displayName}）：《${track.title}》",
                    originalError,
                )
                // 原平台优先：only a confirmed no-full-stream verdict
                // may leave the platform, on every platform. Network /
                // login / 风控 / signing failures surface as-is instead
                // of乱切音源 (QQ/汽水 used to walk on ANY failure, so a
                // login expiry silently played another platform's
                // same-name song and hid the real problem).
                val confirmedNoFullStream = when (track.platform) {
                    MusicPlatform.NETEASE ->
                        originalError is NoFullStreamException
                    MusicPlatform.QQ ->
                        originalError is QQException.NoPlayableUrl
                    MusicPlatform.SODA ->
                        originalError is PreviewOnlyException ||
                            originalError is NoCorrespondingVersionException ||
                            originalError is NoFullStreamException
                }
                if (!confirmedNoFullStream) {
                    RunLog.error(
                        "source",
                        "原平台取流失败（${track.platform.displayName}，" +
                            "非确认无整曲），不切换音源：《${track.title}》",
                        originalError,
                    )
                    throw originalError
                }
                // Offline fallback: a downloaded copy at any
                // quality beats silence when the original platform
                // confirmed no full stream.
                if (downloadedUri != null) {
                    RunLog.info(
                        "player",
                        "原平台无整曲，改播已下载文件：《${track.title}》",
                    )
                    servingTracks.remove(track.key)
                    return@resolver downloadedUri
                }
                if (!settings.enableUnblock) {
                    RunLog.error(
                        "source",
                        "灰色歌曲解锁未开启，跳过歌曲《${track.title}》",
                    )
                    throw originalError
                }
                RunLog.info("source", "开始按查看音源顺序匹配：《${track.title}》")
                // Grey / no-VIP / original platform exhausted: walk the
                // 查看音源 order (plugins + other platforms), never preview.
                val providers = (if (settings.enablePluginAudioSources) {
                    AudioSourceScheduler.pluginProviders(pluginManager, pluginRuntime)
                } else {
                    emptyMap()
                }) + mapOf(
                    "builtin:qqmusic" to LambdaGreySource("builtin:qqmusic", "QQ音乐") { t, _ ->
                        if (t.platform == MusicPlatform.QQ) {
                            null
                        } else {
                            try {
                                val client = clients[MusicPlatform.QQ]
                                var url: String? = null
                                var serving: Track? = null
                                // Same title is not the same song:
                                // artist + duration must verify.
                                val candidates = sameSongCandidates(
                                    t,
                                    client?.search("${t.title} ${t.artists}").orEmpty(),
                                ).take(5)
                                for (candidate in candidates) {
                                    url = try {
                                        client?.resolvePlayableUrl(candidate)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (url != null && url !in excludedUrls &&
                                        !PreviewDetector.isPreviewUrl(url)
                                    ) {
                                        serving = candidate
                                        break
                                    }
                                    url = null
                                }
                                // 发声平台曲目带出去, 双路报时长
                                // 给发声平台也记一份。
                                url?.let { GreyResolution(it, serving) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                RunLog.warn(
                                    "source",
                                    "QQ音乐同名匹配失败：《${t.title}》",
                                    error,
                                )
                                null
                            }
                        }
                    },
                    "builtin:qishui" to LambdaGreySource("builtin:qishui", "汽水音乐") { t, _ ->
                        if (t.platform == MusicPlatform.SODA) {
                            null
                        } else {
                            try {
                                val client = clients[MusicPlatform.SODA]
                                var url: String? = null
                                var serving: Track? = null
                                val candidates = sameSongCandidates(
                                    t,
                                    client?.search("${t.title} ${t.artists}").orEmpty(),
                                ).take(5)
                                for (candidate in candidates) {
                                    url = try {
                                        client?.resolvePlayableUrl(candidate)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (url != null && url !in excludedUrls &&
                                        !PreviewDetector.isPreviewUrl(url)
                                    ) {
                                        serving = candidate
                                        break
                                    }
                                    url = null
                                }
                                // 发声平台曲目带出去, 双路报时长
                                // 给发声平台也记一份。
                                url?.let { GreyResolution(it, serving) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                RunLog.warn(
                                    "source",
                                    "汽水音乐同名匹配失败：《${t.title}》",
                                    error,
                                )
                                null
                            }
                        }
                    },
                    // pyncmd / 酷狗酷我 used to run serially inside the
                    // NetEase resolve (delaying this whole walk) while
                    // their 查看音源 rows had no provider here and were
                    // skipped by the scheduler. Now parallel legs.
                    "builtin:pyncmd" to LambdaGreySource("builtin:pyncmd", "pyncmd") { t, _ ->
                        // pyncmd 只补网易云队列曲 (同平台), 不双记。
                        repository.pyncmdUrl(t)?.let { GreyResolution(it) }
                    },
                    AudioSources.KUGOU_KUWO_ID to LambdaGreySource(
                        AudioSources.KUGOU_KUWO_ID, "酷狗 / 酷我",
                    ) { t, _ ->
                        // 酷狗/酷我无上报平台归属, 只记队列平台。
                        repository.kugouKuwoUrl(t)?.let { GreyResolution(it) }
                    },
                )
                val resolved = try {
                    audioSourceScheduler.resolve(
                        track = track,
                        quality = pluginQualityFor(settings.audioQuality),
                        order = store.audioSources(),
                        // Cache must not survive a switch/account
                        // change: master switches + active account
                        // per platform + enabled plugin set.
                        cacheScope = buildString {
                            append(settings.enableUnblock).append('|')
                            append(settings.enablePluginAudioSources)
                                .append('|')
                            MusicPlatform.entries.forEach { platform ->
                                append(platform.name).append('=')
                                append(
                                    store.accountSlots(platform)
                                        .firstOrNull { it.active }?.id
                                        ?: "-",
                                ).append('|')
                            }
                            append(
                                pluginManager.enabledPlugins
                                    .joinToString(",") { it.id },
                            )
                        },
                        providers = providers,
                        excludedUrls = excludedUrls,
                        onSourceSwitch = { row ->
                            // Prefetch (null generation) walks sources
                            // silently: no capsule, no banner over the
                            // song already playing.
                            if (matchingGeneration != null) {
                                sourceBanner = row.name
                                engine.notifySourceMatching(row.name, matchingGeneration)
                                RunLog.info("source", "已切换到${row.name}音源")
                            }
                        },
                    )
                } finally {
                    if (matchingGeneration != null) {
                        engine.notifySourceMatching(null, matchingGeneration)
                    }
                }
                if (resolved != null && matchingGeneration != null) {
                    engine.reportCurrentSource(resolved.displayName)
                }
                if (resolved != null) {
                    val serving = resolved.servingTrack
                    if (serving != null &&
                        serving.platform != track.platform
                    ) {
                        servingTracks[track.key] = serving
                        RunLog.info(
                            "player",
                            "双路报时长：队列${track.platform.displayName}" +
                                " + 发声${serving.platform.displayName}" +
                                "《${serving.title}》",
                        )
                    } else {
                        servingTracks.remove(track.key)
                    }
                }
                resolved?.url ?: throw originalError
            }
        }
        engine.onTrackStarted = trackStarted@{ track ->
            RunLog.info("player", "播放：${track.title} - ${track.artists}（${track.platform.displayName}）")
            // recordRecent/saveQueue do synchronous disk commits;
            // they used to run on the main thread at every track
            // start. IO now, ordered with the report below.
            val queueSnapshot = engine.queue
            val indexSnapshot = engine.currentIndex
            engine.launchCallback {
                withContext(Dispatchers.IO) {
                    store.recordRecent(track)
                    LibraryData.recent(appContext).record(track)
                    store.saveQueue(queueSnapshot, indexSnapshot)
                }
            }
            // 本机统计 is NOT recorded here: recording the full track
            // length at start counted a song skipped after two
            // seconds as a full listen, inflating total/ranked
            // seconds. It settles in onTrackFinished below with the
            // actual seconds listened.
            // Play reporting per original platform (iOS PlaybackReporter),
            // after READY (engine guarantee) and serialised with
            // finish reports through reportMutex.
            engine.launchCallback {
                reportMutex.withLock { reportStartDual(track) }
            }
            // Lyrics are fetched once by the current-track effect
            // below (single-flight); here only restore the cache.
            val cachedLyrics = engine.cachedLyrics(track.key)
            if (cachedLyrics.isNotEmpty()) {
                lyrics = cachedLyrics
                lyricsKey = track.key
                lyricsLoading = false
            }
        }
        engine.onTrackFinished = { track, seconds, finished ->
            // 本机统计 settlement: actual seconds listened this
            // session (pause/buffering excluded by the engine), so a
            // skip counts only what was heard, never the full track
            // length. seconds > 0 is guaranteed by settleSession;
            // a sub-second skip records nothing. Tracks with unknown
            // duration now count too — actual time needs no length.
            engine.launchCallback {
                withContext(Dispatchers.IO) {
                    LibraryData.stats(appContext).record(track, seconds)
                }
            }
            // Duration+count settlement per original platform.
            // QQ/Soda reporters enqueue to a persistent outbox first,
            // so a failed upload retries on the next play instead of
            // being lost; NetEase weblog is fire-and-forget like iOS
            // (no retry queue; failures are logged inside sendWeblog
            // and never reach the onFailure below).
            engine.launchCallback {
                reportMutex.withLock {
                    reportFinishDual(track, seconds, finished)
                }
            }
        }
        engine.onError = { text ->
            // 播放失败: 网易云缓存的流地址失效掉, 下次重解析
            // 而不是 10 分钟内反复递同一条死链接。handleFailure
            // 在跳下一首前发 onError, currentTrack 还是失败那首。
            engine.currentTrack
                ?.takeIf { it.platform == MusicPlatform.NETEASE }
                ?.id?.toLongOrNull()?.let {
                    repository.invalidatePlaybackUrl(it)
                }
            // No log here: PlayerEngine already records the failure
            // (with error code / skip target) in RunLog; logging again
            // in the callback would double every playback error.
            // Show what actually happened (skipped / stopped /
            // kept current source): the old fixed "已为你跳过" lied
            // whenever playback stopped or nothing was skipped.
            showMessage(text)
        }
    }

    // Unbind engine callbacks when this composition leaves: the
    // engine is process-wide, and stale callbacks captured the old
    // composition's state setters (leak + writes into a dead UI).
    // The tick recomposition rebinds via the SideEffect above.
    DisposableEffect(engine) {
        onDispose {
            engine.resolver = null
            engine.onTrackStarted = null
            engine.onTrackFinished = null
            engine.onQueueExhausted = null
            engine.onError = null
        }
    }
    // Restore the saved queue paused after process death
    // (savedQueue was written every track start but never read).
    LaunchedEffect(Unit) {
        if (engine.queue.isEmpty()) {
            val saved = withContext(Dispatchers.IO) { store.savedQueue() }
            if (saved.first.isNotEmpty() && engine.queue.isEmpty()) {
                engine.restoreQueue(saved.first, saved.second)
            }
        }
    }

    LaunchedEffect(refreshVersion) {
        homeLoading = true
        homeError = null
        exploreError = null
        if (loggedIn) {
            val accountResult = catching { repository.account() }
            profile = accountResult.getOrNull()
            if (accountResult.isFailure) {
                homeError = humanError(
                    t("账号信息加载失败，请稍后重试"),
                    accountResult.exceptionOrNull(),
                )
            }
            val dailyResult = catching { repository.dailySongs() }
            dailyTracks = dailyResult.getOrDefault(emptyList()).map { it.toTrack() }
            if (dailyResult.isFailure && homeError == null) {
                homeError = humanError(t("每日推荐加载失败，请稍后重试"), dailyResult.exceptionOrNull())
            }
            recommended = catching { repository.recommendedPlaylists() }
                .onFailure {
                    RunLog.warn("netease", "网易云推荐歌单加载失败，改用个性化推荐", it)
                }
                .getOrElse {
                    catching { repository.personalizedPlaylists() }
                        .onFailure {
                            RunLog.warn("netease", "网易云个性化推荐也加载失败", it)
                        }
                        .getOrDefault(emptyList())
                }
                .map { it.toPlaylist() }
            val uid = profile?.userId
            userPlaylists = if (uid != null && uid > 0) {
                catching { repository.userPlaylists(uid) }
                    .onFailure {
                        RunLog.warn("netease", "网易云我的歌单加载失败", it)
                    }
                    .getOrDefault(emptyList())
                    .map {
                        it.toPlaylist()
                            .copy(ownPlaylist = !it.subscribed)
                    }
            } else {
                emptyList()
            }
        } else {
            profile = null
            dailyTracks = emptyList()
            userPlaylists = emptyList()
            val result = catching { repository.personalizedPlaylists() }
            recommended = result.getOrDefault(emptyList()).map { it.toPlaylist() }
            if (result.isFailure) {
                homeError = humanError(t("推荐歌单加载失败，请稍后重试"), result.exceptionOrNull())
            }
        }
        val exploreResult = catching { repository.personalizedPlaylists(limit = 24) }
        personalized = exploreResult.getOrDefault(emptyList()).map { it.toPlaylist() }
        if (exploreResult.isFailure) {
            exploreError = humanError(t("精选歌单加载失败，请稍后重试"), exploreResult.exceptionOrNull())
        }
        homeLoading = false
        RunLog.info(
            "netease",
            "首页加载完成：每日推荐 ${dailyTracks.size} 首，" +
                "推荐歌单 ${recommended.size} 个，我的歌单 ${userPlaylists.size} 个",
        )
    }

    var roamingRefilling by remember { mutableStateOf(false) }

    fun playTracks(
        tracks: List<Track>,
        index: Int,
        isRoamingMode: Boolean = false,
    ) {
        if (tracks.isEmpty() || index !in tracks.indices) return
        // Playing anything ordinary ends the roaming session, so its
        // engine state cannot keep claiming active behind a normal song.
        if (!isRoamingMode && roamingEngine.state.value.isActive) {
            roamingEngine.stop()
        }
        loadingKey = tracks[index].key
        scope.launch {
            try {
                engine.playQueue(tracks, index, isRoamingMode)
            } catch (error: Exception) {
                if (error is NotConnectedException) {
                    RunLog.warn("player", "播放失败：${error.message}", error)
                }
                showMessage(
                    if (error is NotConnectedException) {
                        error.message ?: t("该平台暂未接通")
                    } else {
                        humanError(t("播放失败，请稍后重试"), error)
                    },
                )
            } finally {
                loadingKey = null
            }
        }
    }

    /**
     * Roaming queue tail: fetch the next batch and play it. Shared by
     * the roaming page's 下一首/不喜欢 at the last track and by the
     * player reaching the end of a roaming batch on its own, so roaming
     * does not just stop when the finite batch runs out. Guarded so a
     * manual next and the exhausted callback cannot fetch twice.
     */
    fun refillRoaming() {
        if (roamingRefilling || !engine.isRoamingMode) return
        roamingRefilling = true
        scope.launch {
            try {
                // The roaming engine only remembers the batch head, so
                // filter out everything already in the player queue here;
                // one retry covers a batch that was all repeats.
                var batch = emptyList<Track>()
                repeat(2) {
                    if (batch.isEmpty()) {
                        val queued = engine.queue.map { it.key }.toSet()
                        // Drain the engine buffer into the queue
                        // (fetching first only when it is empty) so
                        // upcoming is consumed, never left to grow.
                        var drained = roamingEngine.drainUpcoming()
                        if (drained.isEmpty()) {
                            roamingEngine.nextBatch()
                            drained = roamingEngine.drainUpcoming()
                        }
                        batch = drained
                            .distinctBy { it.key }
                            .filter { it.key !in queued }
                    }
                }
                if (roamingEngine.state.value.playback ==
                    RoamingPlaybackState.IDLE || !engine.isRoamingMode
                ) {
                    // Ordinary playback took over while fetching.
                } else if (batch.isEmpty()) {
                    showMessage(t("漫游暂时取不到歌，先登录对应平台再试"))
                } else {
                    playTracks(batch, 0, isRoamingMode = true)
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                RunLog.error("roaming", "漫游续批失败", error)
                showMessage(t("漫游暂时取不到歌，先登录对应平台再试"))
            } finally {
                roamingRefilling = false
            }
        }
    }

    LaunchedEffect(Unit) {
        engine.onQueueExhausted = {
            if (engine.isRoamingMode) refillRoaming()
        }
    }

    fun handleLoginSuccess(nickname: String?, avatarUrl: String?) {
        loggedIn = true
        loginVisible = false
        scope.launch {
            val account = catching { repository.account() }
                .onFailure {
                    RunLog.warn("login", "网易云登录成功但账号信息获取失败", it)
                }
                .getOrNull()
            val slotId = account?.userId?.takeIf { it > 0 }?.toString() ?: "netease-main"
            val existing = store.accountSlots(MusicPlatform.NETEASE)
                .firstOrNull { it.id == slotId }
            store.upsertAccountSlot(
                AccountSlot(
                    id = slotId,
                    platform = MusicPlatform.NETEASE,
                    nickname = account?.nickname ?: nickname ?: t("网易云账号"),
                    avatarUrl = account?.avatarUrl ?: avatarUrl,
                    customNickname = existing?.customNickname,
                    customAvatarUri = existing?.customAvatarUri,
                    active = true,
                    accountHandle = existing?.accountHandle,
                    membership = account?.let {
                        MembershipBadgeInfo.netease(it.vipType)
                    } ?: existing?.membership,
                ),
            )
            store.setActiveAccount(slotId, MusicPlatform.NETEASE)
            lastKnownNeteaseActiveId = slotId
            accountsVersion += 1
            refreshVersion += 1
            RunLog.info("login", "网易云登录成功")
            showMessage(t("网易云登录成功"))
        }
    }

    fun setSubPage(page: SubPage?) {
        // 设置子页链（账号/插件/查看音源互相跳转）保持锁竖屏；
        // 一旦离开这条链（回根页/进设置/去其他子页）立刻清标志，
        // 免得下次从我的页直达同名页还串着上次的锁。设置里打开
        // 子页时 onSettingsChildOpened 先置 true 再走这里，子页
        // 之间跳转不清，所以链内一直锁、链外不串。
        if (page != SubPage.Accounts && page != SubPage.Plugins &&
            page != SubPage.AudioSources
        ) {
            settingsChildPortraitLock = false
        }
        subPage = page
    }

    fun resetBottomBarMinimized() {
        bottomBarMinimized = false
        bottomBarScrollAccum = 0f
    }

    fun clearSubPages() {
        detailPlaylist = null
        trackListRoute = null
        setSubPage(null)
        showSearch = false
        commentsTrack = null
        // Nested pages report these flags up; leaving through the
        // bottom bar must not leak a stale portrait lock / cover
        // flow into the next page that reads the same flag.
        searchArtistOpen = false
        libraryNestedPortraitLock = false
        downloadedTasksSelected = false
        baseCoverFlowActive = false
        detailCoverFlowActive = false
    }

    // Atomic flags: the decision point below consumes the manual
    // upgrade, and a manual tap landing between the decision and
    // the finally must not be silently cleared with it.
    val checkingUpdate = remember {
        java.util.concurrent.atomic.AtomicBoolean(false)
    }
    // 手动检查撞上正在跑的自动检查时，把这次检查升级成手动的：
    // 结果照样给 toast/弹窗，不许点了没反应被吞掉。
    val checkUpdateManualUpgrade = remember {
        java.util.concurrent.atomic.AtomicBoolean(false)
    }
    fun checkUpdate(manual: Boolean) {
        if (!checkingUpdate.compareAndSet(false, true)) {
            if (manual) {
                checkUpdateManualUpgrade.set(true)
                showMessage(t("正在检查更新，请稍候"))
            }
            return
        }
        checkUpdateManualUpgrade.set(false)
        scope.launch {
            try {
            val latest = catching { repository.latestRelease() }
                .onFailure {
                    RunLog.logThrottled(
                        RunLog.Level.WARN, "app", "check-update", "检查更新失败", it,
                    )
                }
                .getOrNull()
            // latestRelease() 认共享正式版 v* 页（与 iOS IPA/TIPA
            // 同页、带安卓 APK 资产才算）和旧 android-v* 页；iOS-only
            // 的 v* 页没有 APK 资产，已在 latestRelease() 里滤掉。
            // 共享页的 tag 是 iOS 版本号（如 v0.2.1），安卓版本在
            // APK 资产名里（Pinely-Android-0.1.1.apk），两者本来就
            // 不相等——这里只验 tag 形状是共享正式版 vX.Y.Z 或旧
            // android-v<安卓版本>，绝不能拿 tag 跟安卓版本比相等，
            // 否则 0.1.0 查 0.1.1 会被误挡成「已是最新版本」。
            // 版本做语义比较而不是 !=：内部 Beta 包比已发布标签新
            // 时不许报"更新"降级，正式版同基线仍大于 Beta 照常报。
            val version = latest?.version.orEmpty()
                .removePrefix("android-v").removePrefix("v")
            val releaseTag = latest?.url.orEmpty()
                .substringAfter("/releases/tag/", "")
            val isAndroidRelease =
                releaseTag.matches(Regex("""v\d+\.\d+\.\d+""")) ||
                    releaseTag == "android-v$version"
            if (version.isNotBlank() && isAndroidRelease &&
                compareAppVersions(version, appVersionName) > 0
            ) {
                updateInfo = latest
            } else if (manual ||
                checkUpdateManualUpgrade.getAndSet(false)
            ) {
                // 请求失败别假报已是最新。
                showMessage(
                    t(
                        if (latest == null) {
                            "检查更新失败，请稍后重试"
                        } else {
                            "已是最新版本"
                        },
                    ),
                )
            }
            } finally {
                checkingUpdate.set(false)
                // A manual request that arrived after the decision
                // point was not consumed: run it now instead of
                // clearing it unseen.
                if (checkUpdateManualUpgrade.getAndSet(false)) {
                    checkUpdate(manual = true)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        // iOS: don't stack the update sheet over first-launch onboarding.
        if (settings.autoCheckUpdates && settings.hasSeenOnboarding) {
            checkUpdate(manual = false)
        }
    }
    LaunchedEffect(Unit) {
        // 远程公告：拉仓库 announcement.json，同一 id 只弹一次。
        if (settings.hasSeenOnboarding) {
            val fetched = RemoteAnnouncementFetcher.fetch(appVersionName)
            val seen = uiPrefs.getStringSet("seen_announcements", emptySet()) ?: emptySet()
            if (fetched != null && fetched.id !in seen) {
                announcement = fetched
            }
        }
    }
    // 切 tab / 进出搜索都复位底栏收起：收起形态没有 tab 可点，
    // 但漫游入口、搜索圆钮、播放页关闭恢复 tab 都能换页，旧页
    // 的收起状态和滚动累计不能串到新页。
    LaunchedEffect(tab, showSearch) {
        resetBottomBarMinimized()
    }
    LaunchedEffect(sourceBanner) {
        if (sourceBanner != null) {
            delay(3_000L)
            sourceBanner = null
        }
    }
    LaunchedEffect(sleepDeadlineMs) {
        val deadline = sleepDeadlineMs
        if (deadline > 0L) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining > 0L) delay(remaining)
            if (sleepDeadlineMs == deadline) {
                // Pause even mid-resolve: the engine holds the
                // pause until the track loads.
                engine.pausePlayback(engine.currentTrack?.key)
                sleepDeadlineMs = 0L
                uiPrefs.edit().remove("sleep_deadline_ms").apply()
            }
        }
    }

    val favoriteKeys = remember(favoritesVersion) {
        store.favorites().map { it.key }.toSet()
    }
    val accountSlots = remember(accountsVersion, refreshVersion) { store.accountSlots() }
    val commonPlatform = remember(commonVersion) { store.commonPlatform }
    val currentTrack = engine.currentTrack
    // No current track = nothing to expand: never let a restored
    // playerExpanded (rememberSaveable after process death) hide the
    // whole bottom row with no player page to show for it.
    LaunchedEffect(currentTrack == null) {
        if (currentTrack == null) {
            playerExpanded = false
            bottomBarMinimized = false
        }
    }
    // Single lyrics fetch path (single-flight per track key).
    // Original-platform lyrics only (iOS Beta36 rule); retries
    // empty/failed fetches so a transient 风控/网络 blip does not
    // pin the song to 暂无歌词， and failure is never cached.
    suspend fun fetchLyricsOnce(track: Track) {
        if (lyricsKey == track.key && lyrics.isNotEmpty()) return
        val cached = engine.cachedLyrics(track.key)
        if (cached.isNotEmpty()) {
            lyrics = cached
            lyricsKey = track.key
            lyricsLoading = false
            return
        }
        if (!lyricsFetchInFlight.add(track.key)) return
        try {
            lyrics = emptyList()
            lyricsKey = track.key
            lyricsLoading = true
            val client = clients[track.platform]
            if (client == null) {
                lyricsLoading = false
                lyricsKey = null
                return
            }
            var lines: List<LyricLine> = emptyList()
            for (attempt in 1..3) {
                if (engine.currentTrack?.key != track.key) return
                lines = try {
                    client.lyrics(track)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    RunLog.warn(
                        "lyrics",
                        "歌词加载失败（${track.platform.displayName}，" +
                            "第${attempt}次）：《${track.title}》",
                        error,
                    )
                    emptyList()
                }
                if (lines.isNotEmpty() || attempt == 3) break
                delay(attempt * 1_500L)
            }
            if (lines.isNotEmpty()) {
                // Feed the engine cache/lock screen even when the
                // player page is closed, so its own fetch never
                // duplicates this one.
                engine.updateLyrics(track.key, lines)
            } else {
                engine.clearLyrics(track.key)
            }
            if (lyricsKey == track.key) {
                lyrics = lines
                lyricsLoading = false
                // 失败/为空绝不缓存：清 key，打开播放页还能重拉。
                if (lines.isEmpty()) lyricsKey = null
            }
        } finally {
            lyricsFetchInFlight.remove(track.key)
        }
    }
    LaunchedEffect(currentTrack?.key) {
        val track = currentTrack ?: return@LaunchedEffect
        fetchLyricsOnce(track)
    }
    // Player-open retry for a failed/empty fetch at track start;
    // same single-flight guard, so it never duplicates a fetch
    // already running.
    LaunchedEffect(playerExpanded, currentTrack?.key) {
        val track = currentTrack ?: return@LaunchedEffect
        if (!playerExpanded) return@LaunchedEffect
        fetchLyricsOnce(track)
    }

    val env = PinelyEnv(
        repository = repository,
        clients = clients,
        roamingEngine = roamingEngine,
        pluginManager = pluginManager,
        pluginRuntime = pluginRuntime,
        settings = settings,
        store = store,
        engine = engine,
        loggedIn = loggedIn,
        profile = profile,
        accountSlots = accountSlots,
        dailyTracks = dailyTracks,
        recommended = recommended,
        personalized = personalized,
        userPlaylists = userPlaylists,
        homeLoading = homeLoading,
        homeError = homeError,
        exploreError = exploreError,
        favoriteKeys = favoriteKeys,
        currentKey = currentTrack?.key,
        loadingKey = loadingKey,
        commonPlatform = commonPlatform,
        roamPlatform = roamPlatform,
        roamMode = roamMode,
        setRoamPlatform = { platform ->
            roamPlatform = platform
            uiPrefs.edit().putString("roam_platform", platform.name).apply()
            // Each platform remembers its own mode (iOS behaviour).
            val saved = uiPrefs.getString("roam_mode_${platform.name}", "默认模式") ?: "默认模式"
            roamMode = if (saved in roamModes(platform)) saved else "默认模式"
            roamMode
        },
        setRoamMode = { mode ->
            roamMode = mode
            uiPrefs.edit().putString("roam_mode_${roamPlatform.name}", mode).apply()
        },
        play = { tracks, index -> playTracks(tracks, index) },
        playRoaming = { tracks, index ->
            playTracks(tracks, index, isRoamingMode = true)
        },
        refillRoaming = ::refillRoaming,
        playFromSearch = { track ->
            if (roamingEngine.state.value.isActive) roamingEngine.stop()
            loadingKey = track.key
            scope.launch {
                try {
                    engine.playInsertedIntoCurrentQueue(track)
                } catch (error: Exception) {
                    showMessage(humanError(t("播放失败，请稍后重试"), error))
                } finally {
                    loadingKey = null
                }
            }
        },
        toggleFavorite = { track ->
            if (!favoriteSyncInFlight.add(track.key)) {
                showMessage(t("正在同步收藏状态，请稍候"))
            } else {
            val nowFavorite = store.toggleFavorite(track)
            favoritesVersion += 1
            showMessage(
                if (nowFavorite) {
                    t("已加入我喜欢的音乐，正在同步到") + track.platform.displayName
                } else {
                    t("已取消收藏，正在同步到") + track.platform.displayName
                },
            )
            scope.launch {
                try {
                catching {
                    LikedPlaylists.setFavorite(context, clients, track, nowFavorite)
                }.onSuccess {
                    showMessage(
                        track.platform.displayName +
                            if (nowFavorite) t("我喜欢已同步") else t("已取消喜欢并同步"),
                    )
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    RunLog.warn(
                        "liked",
                        "${track.platform.displayName}收藏同步失败：《${track.title}》",
                        error,
                    )
                    showMessage(
                        userFacingMessage(
                            error,
                            t("本机状态已改，但同步到") +
                                track.platform.displayName + t("我喜欢失败"),
                        ),
                    )
                }
                } finally {
                    favoriteSyncInFlight.remove(track.key)
                }
            }
            }
        },
        openPlaylist = { playlist ->
            detailCoverFlowActive = false
            detailPlaylist = playlist
        },
        openTrackList = { route -> trackListRoute = route },
        openRoam = {
            clearSubPages()
            resetBottomBarMinimized()
            tab = PinelyTab.Roam
        },
        login = { loginVisible = true },
        logout = {
            RunLog.info("login", "网易云已退出登录")
            repository.logout()
            loggedIn = false
            store.accountSlots(MusicPlatform.NETEASE)
                .filter { it.active }
                .forEach { store.removeAccountSlot(it.id, it.platform) }
            lastKnownNeteaseActiveId = null
            accountsVersion += 1
            refreshVersion += 1
            showMessage(t("已退出网易云登录"))
        },
        message = ::showMessage,
        openSettings = { setSubPage(SubPage.Settings) },
        openAccounts = {
            settingsChildPortraitLock = false
            setSubPage(SubPage.Accounts)
        },
        selectAccount = { slot ->
            // 三平台切换的真实结果必须看：QQ/网易云返回 Boolean，
            // 汽水 setActiveAccount 是 Unit 且 id 不存在时静默
            // no-op，要回读确认。失败就不动 UI active/展示平台，
            // 免得界面切了、实际登录态还停在旧账号（假成功）。
            val switched = when (slot.platform) {
                MusicPlatform.QQ ->
                    (clients[MusicPlatform.QQ] as? QQPlatformClientImpl)
                        ?.switchAccount(slot.id) == true
                MusicPlatform.SODA -> {
                    val sodaStore = (clients[MusicPlatform.SODA]
                        as? SodaPlatformClientImpl)?.sessionStore
                    if (sodaStore == null ||
                        sodaStore.accounts().none { it.id == slot.id }
                    ) {
                        false
                    } else {
                        sodaStore.setActiveAccount(slot.id)
                        sodaStore.activeAccountId() == slot.id
                    }
                }
                MusicPlatform.NETEASE -> repository.switchAccount(slot.id)
            }
            if (!switched) {
                RunLog.warn(
                    "login",
                    "账号切换失败：${slot.platform.displayName}" +
                        "账号没有可用的登录态",
                )
                accountsVersion += 1
                showMessage(t("账号切换失败，请重新登录该账号"))
            } else {
                if (slot.platform == MusicPlatform.NETEASE) {
                    lastKnownNeteaseActiveId = slot.id
                }
                store.setActiveAccount(slot.id, slot.platform)
                store.selectedAccountPlatform = slot.platform
                accountsVersion += 1
                refreshVersion += 1
            }
            switched
        },
        openSubPage = { page -> setSubPage(page) },
        openComments = { track -> commentsTrack = track },
        switchSource = { track, platform ->
            scope.launch {
                val matched = try {
                    sameSongCandidates(
                        track,
                        clients[platform]
                            ?.search("${track.title} ${track.artists}")
                            .orEmpty(),
                    ).firstOrNull()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    RunLog.warn(
                        "source",
                        "手动切换音源搜索失败：${platform.displayName}《${track.title}》",
                        error,
                    )
                    null
                }
                if (matched == null) {
                    RunLog.warn(
                        "source",
                        "手动切换音源失败：${platform.displayName}没有同名歌曲《${track.title}》" +
                            "（或搜索失败）",
                    )
                    showMessage(t("%@没有这首歌", t(platform.displayName)))
                } else if (engine.currentTrack?.key != track.key) {
                    // Searched while the user skipped: never apply
                    // the switch to the new track.
                    RunLog.warn("source", "手动切换音源取消：当前歌曲已变化")
                } else {
                    RunLog.info(
                        "source",
                        "手动切换到${platform.displayName}音源：《${track.title}》",
                    )
                    sourceBanner = t(platform.displayName)
                    // Same song, another source: keep queue, index
                    // and position (the old playTracks(listOf(...))
                    // destroyed the queue and roaming state).
                    engine.replayCurrentWith(
                        platform.displayName,
                        expectedTrackKey = track.key,
                    ) {
                        val url = clients[platform]
                            ?.resolvePlayableUrl(matched)
                            ?: error("platform not connected")
                        // 手动切到跨平台发声: 双路表更新, 发声
                        // 平台开播补报 (队列平台开播已报过),
                        // 结算时两边各记时长。
                        if (matched.platform != track.platform) {
                            servingTracks[track.key] = matched
                            engine.launchCallback {
                                reportMutex.withLock {
                                    try {
                                        when (
                                            val c = clients[matched.platform]
                                        ) {
                                            is NeteasePlatformClient ->
                                                c.reportPlayStart(matched)
                                            is QQPlatformClientImpl ->
                                                c.reportPlayStart(matched)
                                            is SodaPlatformClientImpl ->
                                                c.reportPlayStart(matched)
                                            else -> Unit
                                        }
                                    } catch (
                                        cancelled: CancellationException,
                                    ) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        RunLog.warn(
                                            "player",
                                            "发声平台开播上报失败" +
                                                "（${matched.platform.displayName}）",
                                            error,
                                        )
                                    }
                                }
                            }
                        } else {
                            servingTracks.remove(track.key)
                        }
                        url
                    }
                }
            }
        },
        accountsChanged = {
            // 平台账号页切网易云只翻 active 标记、不换共享 jar
            // （见 lastKnownNeteaseActiveId 处注释）。发现网易云
            // active id 变了就补 switchAccount 真换 jar；换不了
            // （没存下 jar）就把 UI active 退回上一个并明说，
            // 不留假成功。删掉 active（变 null）不处理，交给
            // syncAccountSlot 清 jar；编辑资料/QQ汽水变动时 id
            // 不变不触发，免得拿旧 jar 覆盖刚刷新的 session。
            val neteaseActiveId = store.accountSlots(MusicPlatform.NETEASE)
                .firstOrNull { it.active }?.id
            if (neteaseActiveId != null &&
                neteaseActiveId != lastKnownNeteaseActiveId
            ) {
                if (repository.switchAccount(neteaseActiveId)) {
                    lastKnownNeteaseActiveId = neteaseActiveId
                } else {
                    val previousId = lastKnownNeteaseActiveId
                    if (previousId != null &&
                        store.accountSlots(MusicPlatform.NETEASE)
                            .any { it.id == previousId }
                    ) {
                        store.setActiveAccount(
                            previousId, MusicPlatform.NETEASE,
                        )
                        // 凭据侧 active 已被平台页翻到新 id，一并
                        // 切回（jar 本来就还是旧账号的）。
                        if (!repository.switchAccount(previousId)) {
                            RunLog.warn(
                                "login",
                                "账号切换失败后切回旧账号也失败",
                            )
                        }
                    }
                    RunLog.warn(
                        "login",
                        "平台账号页切网易云失败：账号没有可用的登录态",
                    )
                    showMessage(t("账号切换失败，请重新登录该账号"))
                }
            } else if (neteaseActiveId == null) {
                lastKnownNeteaseActiveId = null
            }
            accountsVersion += 1
        },
        clearServingTrack = { key -> servingTracks.remove(key) },
        commonPlatformChanged = { commonVersion += 1 },
        refresh = { refreshVersion += 1 },
    )

    // 横屏规则照 iOS (2027-01-01 用户定，推翻此前安卓全页可横屏)：
    // 推荐/精选/漫游/搜索根页、最近播放、听歌报告、下载任务、设置
    // 锁竖屏，横过来不做任何反应、从横屏页进来立刻转回竖屏；我的、
    // 歌单/专辑/歌手等推入页、每日推荐/云盘/收藏/本地/已下载等
    // 封面流页、播放页放行横屏 (allButUpsideDown 对应 SENSOR，
    // 竖+左右横不倒置)。大屏 (>=600dp，iPad 对应物) 不锁。
    // Effective cover-flow state: the detail overlay's report wins
    // while it is open (see base/detailCoverFlowActive above).
    val libraryCoverFlowActive = if (detailPlaylist != null) {
        detailCoverFlowActive
    } else {
        baseCoverFlowActive
    }
    // Reset retained scroll only when a different playlist/route
    // opens; recreation with the same owner keeps its position.
    LaunchedEffect(detailPlaylist?.platform, detailPlaylist?.id) {
        val owner = detailPlaylist?.let { "${it.platform.name}:${it.id}" }
        if (owner != null && owner != detailScrollOwner) {
            detailScrollOwner = owner
            detailListState.scrollToItem(0)
        }
    }
    LaunchedEffect(trackListRoute?.kind, trackListRoute?.title) {
        val owner = trackListRoute?.let { "${it.kind.name}:${it.title}" }
        if (owner != null && owner != trackListScrollOwner) {
            trackListScrollOwner = owner
            trackListState.scrollToItem(0)
        }
    }
    // Topmost layer decides the lock: player/comments/detail over a
    // locked page (settings/recent/...) must still rotate, and
    // closing them re-locks via the underlying page below.
    val locksPortrait = when {
        commentsTrack != null -> false
        playerExpanded && currentTrack != null -> false
        detailPlaylist != null -> false
        subPage == SubPage.Settings -> true
        showSearch -> !searchArtistOpen
        subPage != null -> when (subPage) {
            SubPage.Settings, SubPage.Recent, SubPage.Report -> true
            SubPage.Accounts, SubPage.Plugins, SubPage.AudioSources ->
                settingsChildPortraitLock
            SubPage.Downloaded -> downloadedTasksSelected
            SubPage.Library -> libraryNestedPortraitLock
            else -> false
        }
        trackListRoute != null -> trackListRoute!!.kind == TrackListKind.Recent
        else -> tab != PinelyTab.Mine
    }
    val isLargeScreen = LocalConfiguration.current.smallestScreenWidthDp >= 600
    fun hostActivity(): Activity? {
        var ctx: android.content.Context? = context
        while (ctx is ContextWrapper && ctx !is Activity) ctx = ctx.baseContext
        return ctx as? Activity
    }
    SideEffect {
        hostActivity()?.let { activity ->
            val wanted = if (locksPortrait && !isLargeScreen) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR
            }
            if (activity.requestedOrientation != wanted) {
                activity.requestedOrientation = wanted
            }
        }
    }
    // Leaving PinelyApp must not leak a portrait lock into whatever
    // the Activity shows next; the manifest default is sensor.
    DisposableEffect(Unit) {
        onDispose {
            hostActivity()?.requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }
    }

    // Root back closes the topmost overlay. Covered layers' own
    // handlers are gated off below (LocalBackHandlerEnabled), so
    // this and the top layer's internal handler (player album,
    // detail 多选, search artist...) are the only ones that can
    // fire, in registration order: internal first, root last.
    // Onboarding consumes back itself and disables this handler.
    BackHandler(
        enabled = !showOnboarding &&
            (playerExpanded || detailPlaylist != null ||
                trackListRoute != null || subPage != null ||
                showSearch || commentsTrack != null),
    ) {
        when {
            commentsTrack != null -> commentsTrack = null
            playerExpanded -> closePlayer()
            detailPlaylist != null -> {
                detailPlaylist = null
                detailCoverFlowActive = false
            }
            showSearch -> showSearch = false
            subPage != null -> setSubPage(null)
            trackListRoute != null -> trackListRoute = null
        }
    }
    // Floating-bar space for page spacers: measured height when the
    // bar has composed, an estimate (bar shape + lift + navigation
    // inset) before that. Settings has no bar, so its pages only
    // clear the navigation inset instead of a bar-sized hole.
    val navigationBarBottom = WindowInsets.navigationBars
        .asPaddingValues()
        .calculateBottomPadding()
    val estimatedBottomBarSpace = (when {
        bottomBarMinimized && currentTrack != null -> 54
        currentTrack != null -> 94
        else -> 46
    } + 4 + settings.bottomBarLiftDp).dp + navigationBarBottom
    val effectiveBottomBarSpace = if (
        subPage == SubPage.Settings && detailPlaylist == null &&
        !playerExpanded && commentsTrack == null
    ) {
        24.dp + navigationBarBottom
    } else {
        measuredBottomBarSpace ?: estimatedBottomBarSpace
    }

    if (loginVisible) {
        NeteaseQrLoginDialog(
            repository = repository,
            onDismiss = { loginVisible = false },
            onAuthenticated = { nickname, avatarUrl -> handleLoginSuccess(nickname, avatarUrl) },
        )
    }

    // 底栏收起手势（照 iOS onScrollDown）：根层 nestedScroll 只
    // 观察不消费——内容上滑累计够阈值或快速上滑甩动收起，
    // 回滑展开。播放页/设置/评论/横屏封面流时底栏本就不显示，
    // 不参与；没歌不收。
    // 阈值原是写死 px：160px 滚动累计 / 1200px/s 甩动 /
    // 72px 底栏拖动。改 dp 等价（按 density=3 换算约
    // 54dp / 400dp/s / 24dp），低密度机不再一滑就收、
    // 高密度机不再滑半天；界面大小缩放也跟着走。
    val bottomBarDensity = LocalDensity.current
    val bottomBarScrollThreshold by rememberUpdatedState(
        with(bottomBarDensity) { 54.dp.toPx() },
    )
    val bottomBarFlingThreshold by rememberUpdatedState(
        with(bottomBarDensity) { 400.dp.toPx() },
    )
    val bottomBarDragThresholdPx =
        with(bottomBarDensity) { 24.dp.toPx() }
    val bottomBarCanMinimize by rememberUpdatedState(
        currentTrack != null && !playerExpanded && commentsTrack == null &&
            subPage != SubPage.Settings && !libraryCoverFlowActive,
    )
    val bottomBarNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!bottomBarCanMinimize) return Offset.Zero
                val dy = available.y
                if (dy == 0f) return Offset.Zero
                // 换向就重新累计，免得上下小抖动攒够阈值误收。
                if ((dy < 0f) != (bottomBarScrollAccum < 0f)) {
                    bottomBarScrollAccum = 0f
                }
                bottomBarScrollAccum += dy
                when {
                    bottomBarScrollAccum < -bottomBarScrollThreshold -> {
                        bottomBarMinimized = true
                        bottomBarScrollAccum = 0f
                    }
                    bottomBarScrollAccum > bottomBarScrollThreshold -> {
                        bottomBarMinimized = false
                        bottomBarScrollAccum = 0f
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (bottomBarCanMinimize) {
                    // 快速上滑甩动立刻收，快速下滑立刻展开。
                    when {
                        available.y < -bottomBarFlingThreshold ->
                            bottomBarMinimized = true
                        available.y > bottomBarFlingThreshold ->
                            bottomBarMinimized = false
                    }
                    bottomBarScrollAccum = 0f
                }
                return Velocity.Zero
            }
        }
    }

    CompositionLocalProvider(
        LocalBottomBarSpace provides effectiveBottomBarSpace,
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .nestedScroll(bottomBarNestedScroll),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            val detail = detailPlaylist
            val route = trackListRoute
            // Base page stays composed under the playlist detail so
            // opening a 歌单/专辑 from search or the library and
            // backing out returns to the same results/route instead
            // of a reset page (detail used to sit behind showSearch /
            // subPage in this when and never became visible at all).
            // Covered layers stay composed (scroll/search state
            // intact on return) but must not answer the back key:
            // detail over base, player over both, comments over
            // player, onboarding over everything.
            val playerShown = playerExpanded && currentTrack != null
            CompositionLocalProvider(
                LocalBackHandlerEnabled provides (
                    detail == null && !playerShown &&
                        commentsTrack == null && !showOnboarding
                    ),
            ) {
            when {
                showSearch -> SearchScreen(
                    env = env,
                    onBack = { showSearch = false },
                    onCoverFlowActiveChanged = { baseCoverFlowActive = it },
                    onArtistOpenChanged = { searchArtistOpen = it },
                    listState = searchListState,
                    artistListState = searchArtistListState,
                )
                subPage != null -> SubPageContent(
                    env = env,
                    page = subPage!!,
                    onBack = { setSubPage(null) },
                    onCheckUpdate = { checkUpdate(manual = true) },
                    onLibraryCoverFlowActiveChanged = {
                        baseCoverFlowActive = it
                    },
                    onLibraryPortraitLockChanged = {
                        libraryNestedPortraitLock = it
                    },
                    onDownloadTasksSelectedChanged = {
                        downloadedTasksSelected = it
                    },
                    onSettingsChildOpened = {
                        settingsChildPortraitLock = true
                    },
                )
                route != null -> TrackListScreen(
                    env = env,
                    route = route,
                    onBack = { trackListRoute = null },
                    onCoverFlowActiveChanged = { baseCoverFlowActive = it },
                    listState = trackListState,
                )
                else -> when (tab) {
                    PinelyTab.Recommend -> RecommendScreen(
                        env,
                        listState = recommendListState,
                    )
                    PinelyTab.Explore -> ExploreScreen(
                        env,
                        listState = exploreListState,
                    )
                    PinelyTab.Roam -> RoamScreen(env)
                    PinelyTab.Mine -> MineScreen(
                        env,
                        onCoverFlowActiveChanged = {
                            baseCoverFlowActive = it
                        },
                        listState = mineListState,
                    )
                }
            }
            }
            if (detail != null) {
                CompositionLocalProvider(
                    LocalBackHandlerEnabled provides (
                        !playerShown && commentsTrack == null &&
                            !showOnboarding
                        ),
                ) {
                    PlaylistDetailScreen(
                        env = env,
                        playlist = detail,
                        onBack = {
                            detailPlaylist = null
                            detailCoverFlowActive = false
                        },
                        onCoverFlowActiveChanged = {
                            detailCoverFlowActive = it
                        },
                        listState = detailListState,
                    )
                }
            }
        }

        // Floating glass mini player + tab capsule + round search button,
        // hovering over the content like iOS 26. 播放页打开时整排不组合
        // （横竖屏一致，照 iOS 播放页无底栏/迷你条；此前只是被全屏
        // 播放页盖住，空白处触摸还会穿透到底栏按钮）。
        // 设置页不显示底栏/迷你条（照 iOS 设置页无底栏）。
        // 横屏封面流全屏只留封面流；从封面流打开歌单后底栏恢复。
        // 评论是单独全屏页，底栏/迷你条整排不组合。
        if (commentsTrack == null &&
            subPage != SubPage.Settings &&
            (!playerExpanded || currentTrack == null) &&
            !libraryCoverFlowActive
        ) Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { size ->
                    // Outermost modifier: size includes the
                    // navigation-bar inset and lift padding below,
                    // which is exactly what page spacers must clear.
                    val height = with(bottomBarDensity) {
                        size.height.toDp()
                    }
                    if (height > 0.dp) {
                        measuredBottomBarSpace = height
                    }
                }
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = (4 + settings.bottomBarLiftDp).dp)
                .animateContentSize(animationSpec = tween(240)),
        ) {
            val minimized = bottomBarMinimized && currentTrack != null
            Crossfade(
                targetState = minimized,
                animationSpec = tween(200),
                label = "bottomBarMinimize",
            ) { isMinimized ->
                if (isMinimized && currentTrack != null) {
                    // 收起形态（截图）：左当前 tab 圆钮（点按展开）+
                    // 中间迷你播放胶囊（只留暂停/播放，照 iOS inline
                    // accessory 无上一首/下一首）+ 右搜索圆钮，三件
                    // 同高。整排下滑拖动也展开。
                    var dragTotal = 0f
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(bottomBarDragThresholdPx) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragTotal = 0f },
                                    onVerticalDrag = { _, dragAmount ->
                                        dragTotal += dragAmount
                                    },
                                    onDragEnd = {
                                        if (dragTotal >
                                            bottomBarDragThresholdPx
                                        ) {
                                            bottomBarMinimized = false
                                        }
                                    },
                                )
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SelectedTabRoundButton(
                            tab = tab,
                            highlighted = !showSearch,
                            onClick = { bottomBarMinimized = false },
                        )
                        Spacer(Modifier.width(8.dp))
                        MinimizedMiniPlayer(
                            track = currentTrack,
                            isPlaying = engine.isPlaying,
                            onExpand = { expandPlayer() },
                            onToggle = { engine.toggle() },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        SearchRoundButton(
                            active = showSearch,
                            size = 54.dp,
                            onClick = {
                                clearSubPages()
                                resetBottomBarMinimized()
                                showSearch = true
                            },
                        )
                    }
                } else {
                    Column {
                        if (currentTrack != null) {
                            MiniPlayer(
                                track = currentTrack,
                                isPlaying = engine.isPlaying,
                                onExpand = { expandPlayer() },
                                onPrevious = { engine.previous() },
                                onToggle = { engine.toggle() },
                                onNext = { engine.next() },
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 在 tab 胶囊上快速上滑也收起（内容上滑
                            // 收起之外给底栏本身一条直达手势）。
                            var tabDragTotal = 0f
                            PinelyTabBar(
                                selected = if (showSearch) null else tab,
                                onSelect = { selected ->
                                    if (selected != tab) {
                                        resetBottomBarMinimized()
                                    }
                                    tab = selected
                                    clearSubPages()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .pointerInput(
                                        currentTrack != null,
                                        bottomBarDragThresholdPx,
                                    ) {
                                        if (currentTrack == null) {
                                            return@pointerInput
                                        }
                                        detectVerticalDragGestures(
                                            onDragStart = { tabDragTotal = 0f },
                                            onVerticalDrag = { _, dragAmount ->
                                                tabDragTotal += dragAmount
                                            },
                                            onDragEnd = {
                                                if (tabDragTotal <
                                                    -bottomBarDragThresholdPx
                                                ) {
                                                    bottomBarMinimized = true
                                                }
                                            },
                                        )
                                    },
                            )
                            Spacer(Modifier.width(8.dp))
                            SearchRoundButton(
                                active = showSearch,
                                onClick = {
                                    clearSubPages()
                                    resetBottomBarMinimized()
                                    showSearch = true
                                },
                            )
                        }
                    }
                }
            }
        }

        // 冬季下雪主层 (iOS IOSMainWindow overlay): over content and
        // the bottom bar. Master switch gates everything; landscape
        // cover flow additionally needs its own switch, and gravity
        // never applies in cover flow (snow falls straight there).
        // Paused while a full-screen cover is up — those run their
        // own sheet layer below, so nothing accumulates unseen.
        if (settings.winterSnowfall &&
            (!libraryCoverFlowActive || settings.winterSnowfallCoverFlow)
        ) {
            WinterSnowfall(
                settings = settings,
                layer = SnowLayer.MAIN,
                tiltEnabled = settings.winterSnowfallTilt &&
                    !libraryCoverFlowActive,
                paused = playerExpanded || commentsTrack != null ||
                    loginVisible || showOnboarding ||
                    updateInfo != null,
                modifier = Modifier.fillMaxSize(),
                coverFlow = libraryCoverFlowActive,
            )
        }

        if (playerExpanded && currentTrack != null) {
          // 全屏吃触摸：下滑/点按不穿透到底下页面和底栏误触推荐。
          Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LocalOpaquePageBackground.current)
                .pointerInput(Unit) { detectTapGestures { } },
          ) {
            CompositionLocalProvider(
                LocalSnowLayer provides SnowLayer.SHEET,
                LocalBackHandlerEnabled provides (
                    commentsTrack == null && !showOnboarding
                    ),
            ) {
                FullPlayerScreen(
                    env = env,
                    track = currentTrack,
                    lyrics = if (lyricsKey == currentTrack.key) lyrics else emptyList(),
                    lyricsLoading = lyricsLoading && lyricsKey == currentTrack.key,
                    sourceBanner = sourceBanner,
                    onClose = { closePlayer() },
                    onSleepTimer = { minutes ->
                        when {
                            minutes > 0 -> {
                                engine.clearSleepTimer()
                                val deadline = System.currentTimeMillis() +
                                    minutes * 60_000L
                                sleepDeadlineMs = deadline
                                uiPrefs.edit()
                                    .putLong("sleep_deadline_ms", deadline)
                                    .apply()
                            }
                            minutes < 0 -> {
                                // 当前歌曲结束时停止.
                                sleepDeadlineMs = 0L
                                uiPrefs.edit()
                                    .remove("sleep_deadline_ms").apply()
                                engine.setSleepAtEndOfCurrentTrack()
                            }
                            else -> {
                                sleepDeadlineMs = 0L
                                uiPrefs.edit()
                                    .remove("sleep_deadline_ms").apply()
                                engine.clearSleepTimer()
                            }
                        }
                    },
                    onCoverFlowActiveChanged = {
                        playerCoverFlowActive = it
                    },
                )
            }
            // 播放页下雪 (iOS nowPlayingPresentation sheetSnowfall):
            // own layer over the player, main layer paused beneath.
            WinterSnowfall(
                settings = settings,
                layer = SnowLayer.SHEET,
                tiltEnabled = settings.winterSnowfallTilt,
                paused = commentsTrack != null,
                modifier = Modifier.fillMaxSize(),
                // 专辑/歌手浮层横屏封面流时照封面流开关门控、不受倾斜。
                coverFlow = playerCoverFlowActive,
            )
          }
        }

        // 评论单独全屏页，盖在播放页之上：播放页点评论直接跳过来，
        // 不用先下滑关播放页；左上角返回（PageHeader）或系统返回
        // 关掉评论，底下播放页原样还在。底栏/迷你条已整排隐藏。
        commentsTrack?.let { comments ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LocalOpaquePageBackground.current)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                CompositionLocalProvider(
                    LocalSnowLayer provides SnowLayer.SHEET,
                    LocalBackHandlerEnabled provides !showOnboarding,
                ) {
                    CommentsPage(
                        track = comments,
                        clients = clients,
                        onBack = { commentsTrack = null },
                        message = ::showMessage,
                    )
                }
                WinterSnowfall(
                    settings = settings,
                    layer = SnowLayer.SHEET,
                    tiltEnabled = settings.winterSnowfallTilt,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        updateInfo?.let { info ->
            SnowfallAlertDialog(
                settings = settings,
                onDismissRequest = { if (updateProgress == null) updateInfo = null },
                title = { Text(t("发现新版本 %@", info.version)) },
                text = {
                    Column {
                        Text(
                            t(
                                if (updateProgress != null) {
                                    "正在下载更新 ${updateProgress}%，下载完自动打开安装，登录状态与设置保留。"
                                } else {
                                    "应用内下载并覆盖安装，登录状态与设置保留，不用卸载。"
                                },
                            ),
                        )
                        if (updateProgress == null) {
                            TextButton(
                                onClick = { showUpdateChangelog = true },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(t("查看更新日志"), color = PinelyColors.SpecifiedBlue)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = updateProgress == null,
                        onClick = {
                            if (info.apkUrl.isBlank()) {
                                updateInfo = null
                                catching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(info.url),
                                        ),
                                    )
                                }
                            } else if (!AppUpdater.canInstall(context)) {
                                showMessage(t("请先允许 Pinely 安装应用，回来再点下载"))
                                catching {
                                    context.startActivity(
                                        AppUpdater.installPermissionIntent(context),
                                    )
                                }
                            } else {
                                updateProgress = 0
                                scope.launch {
                                    catching {
                                        AppUpdater.download(context, info) { percent ->
                                            updateProgress = percent
                                        }
                                    }.onSuccess { apk ->
                                        updateProgress = null
                                        updateInfo = null
                                        catching { AppUpdater.install(context, apk) }
                                            .onFailure { showMessage(t("打开安装器失败，请重试")) }
                                    }.onFailure { error ->
                                        updateProgress = null
                                        RunLog.logThrottled(
                                            RunLog.Level.WARN, "app", "update-download",
                                            "应用内更新失败", error,
                                        )
                                        showMessage(error.message ?: t("下载更新失败，请稍后重试"))
                                    }
                                }
                            }
                        },
                    ) { Text(t("下载并安装"), color = PinelyColors.SpecifiedBlue) }
                },
                dismissButton = {
                    TextButton(
                        enabled = updateProgress == null,
                        onClick = { updateInfo = null },
                    ) { Text(t("以后再说")) }
                },
            )
        }

        if (updateInfo == null) announcement?.let { notice ->
            // 已投结果本机持久化：公告被更新弹窗顶掉再回来直接显示
            // 结果，不用再点一次。存 "选项|票数,票数,…"。
            val storedVote = remember(notice.id) {
                // Strict validation: mapNotNull silently dropped an
                // unparsable count and shifted every later option's
                // votes onto the wrong row. Any malformed piece
                // discards the whole stored vote.
                uiPrefs.getString("announcement_vote_${notice.id}", null)
                    ?.split("|")?.takeIf { it.size == 2 }?.let { parts ->
                        val option = parts[0].toIntOrNull()
                        val rawCounts = parts[1].split(",")
                        val counts = rawCounts.map { it.toIntOrNull() }
                        if (option != null &&
                            option in notice.pollOptions.indices &&
                            counts.size == notice.pollOptions.size &&
                            counts.all { it != null && it in 0..10_000_000 }
                        ) {
                            option to counts.filterNotNull()
                        } else {
                            null
                        }
                    }
            }
            var voteCounts by remember(notice.id) {
                mutableStateOf<List<Int>?>(storedVote?.second)
            }
            var votedOption by remember(notice.id) {
                mutableStateOf<Int?>(storedVote?.first)
            }
            var voting by remember(notice.id) { mutableStateOf(false) }
            var voteFailed by remember(notice.id) { mutableStateOf(false) }
            fun dismissAnnouncement() {
                val seen = (uiPrefs.getStringSet("seen_announcements", emptySet())
                    ?: emptySet()).toMutableSet()
                seen.add(notice.id)
                uiPrefs.edit().putStringSet("seen_announcements", seen).commit()
                announcement = null
            }
            SnowfallAlertDialog(
                onDismissRequest = { if (!voting) dismissAnnouncement() },
                title = { Text(notice.title) },
                text = {
                    Column {
                        Text(notice.body)
                        if (notice.pollOptions.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            val counts = voteCounts
                            if (counts == null) {
                                // Blank options are skipped for
                                // display but keep their original
                                // index for voting/counts.
                                notice.pollOptions.withIndex()
                                    .filter { it.value.isNotBlank() }
                                    .forEach { (index, option) ->
                                    TextButton(
                                        enabled = !voting,
                                        onClick = {
                                            voting = true
                                            voteFailed = false
                                            scope.launch {
                                                var token = uiPrefs.getString("voter_token", null)
                                                if (token.isNullOrBlank()) {
                                                    token = java.util.UUID.randomUUID().toString()
                                                    uiPrefs.edit()
                                                        .putString("voter_token", token).commit()
                                                }
                                                val result = RemoteAnnouncementFetcher.vote(
                                                    notice.id, index, token,
                                                    version = appVersionName,
                                                )
                                                voting = false
                                                if (result == null ||
                                                    result.counts.size !=
                                                    notice.pollOptions.size ||
                                                    result.optionIndex !in
                                                    notice.pollOptions.indices
                                                ) {
                                                    // A counts list that
                                                    // does not line up
                                                    // with the options
                                                    // must not be shown
                                                    // shifted.
                                                    voteFailed = true
                                                } else {
                                                    // 服务端认定的已投选项为准
                                                    // (重复投票时是先前投的
                                                    // 那项), 不是本次点击。
                                                    voteCounts = result.counts
                                                    votedOption = result.optionIndex
                                                    uiPrefs.edit().putString(
                                                        "announcement_vote_${notice.id}",
                                                        "${result.optionIndex}|" +
                                                            result.counts
                                                                .joinToString(","),
                                                    ).commit()
                                                }
                                            }
                                        },
                                    ) {
                                        Text(option, color = PinelyColors.SpecifiedBlue)
                                    }
                                }
                                if (voteFailed) {
                                    Text(t("投票失败，请稍后重试"))
                                }
                            } else {
                                val total = counts.sumOf { it.toLong() }.coerceAtLeast(1L)
                                notice.pollOptions.withIndex()
                                    .filter { it.value.isNotBlank() }
                                    .forEach { (index, option) ->
                                    val count = counts.getOrElse(index) { 0 }
                                    Text(
                                        "$option：$count 票（${count.toLong() * 100 / total}%）" +
                                            if (votedOption == index) "（已投）" else "",
                                        modifier = Modifier.padding(bottom = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !voting,
                        onClick = { dismissAnnouncement() },
                    ) {
                        Text(t("知道了"), color = PinelyColors.SpecifiedBlue)
                    }
                },
            )
        }

        if (showUpdateChangelog) {
            updateInfo?.let { info ->
                UpdateChangelogDialog(
                    version = info.version,
                    onDismiss = { showUpdateChangelog = false },
                )
            }
        }

        banner?.let { text ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .shadow(elevation = 10.dp, shape = RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.82f))
                        .clickable { banner = null }
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                )
            }
        }

        // 首启新手引导 (iOS fullScreenCover): finishing or skipping
        // sets hasSeenOnboarding inside OnboardingPage itself.
        if (showOnboarding) {
            // Full-screen cover: back must not fall through to the
            // page underneath (root handler is disabled above).
            BackHandler { }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LocalOpaquePageBackground.current)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                CompositionLocalProvider(
                    LocalSnowLayer provides SnowLayer.SHEET,
                    LocalBackHandlerEnabled provides false,
                ) {
                    OnboardingPage(settings = settings) {
                        showOnboarding = false
                    }
                }
                WinterSnowfall(
                    settings = settings,
                    layer = SnowLayer.SHEET,
                    tiltEnabled = settings.winterSnowfallTilt,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    }
}

// ---------------------------------------------------------------------------
// Shared small pieces
// ---------------------------------------------------------------------------

/** iOS large title: bold, left aligned, no subtitle clutter. */
@Composable
private fun isLandscape(): Boolean =
    LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

@Composable
private fun LargeTitleHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.displayMedium,
        fontSize = 25.sp,
        lineHeight = 30.sp,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
    )
}

@Composable
private fun SubPageHeader(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f))
                .border(
                    width = 0.7.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    shape = CircleShape,
                )
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            PinelyIcon(
                glyph = PinelyGlyph.ChevronLeft,
                color = MaterialTheme.colorScheme.onSurface,
                size = 18.dp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/** White grouped card on the pink-grey background (iOS grouped list). */
@Composable
private fun GroupedCard(content: @Composable () -> Unit) {
    // 自定义背景时卡面半透明，阴影会透过卡面在内侧形成更深一层
    // 方块（双层叠色）；此时去阴影，只留单层半透明。行本身无底色。
    val elevation = if (LocalCustomBackground.current != null) 0.dp else 2.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            // 冬季积雪：分组卡顶边接雪（照 PageKit.PageCard）。
            .snowLandingSurface(fullWidthCard = true)
            .shadow(elevation = elevation, shape = RoundedCornerShape(16.dp), clip = false)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        content()
    }
}

/**
 * Grouped-list row: bare glyph (no coloured tile, per screenshots),
 * title, optional subtitle, chevron. Divider is inset past the glyph.
 */
@Composable
private fun MenuRow(
    glyph: PinelyGlyph,
    title: String,
    subtitle: String? = null,
    glyphColor: Color = MaterialTheme.colorScheme.onSurface,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PinelyIcon(
                glyph = glyph,
                color = glyphColor,
                size = 20.dp,
                cutout = MaterialTheme.colorScheme.surface,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 14.5.sp,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PinelyIcon(
                glyph = PinelyGlyph.ChevronRight,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                size = 14.dp,
            )
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 44.dp, end = 14.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}


/**
 * 紧凑分区标题（四 tab 页专用）：Components.SectionHeader 的小一号版
 * （20sp/上20下10 → 18sp/上14下7），配色文案不变。
 */
@Composable
private fun CompactSectionHeader(
    title: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            fontSize = 18.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (actionText != null && onAction != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 3.dp, vertical = 3.dp),
            ) {
                Text(
                    text = actionText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PinelyIcon(
                    glyph = PinelyGlyph.ChevronRight,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 13.dp,
                )
            }
        }
    }
}

/** 紧凑多平台货架卡：内边距14/图标26/标题15 → 11·10/22/13.5。 */
@Composable
private fun CompactShelfCard(
    glyph: PinelyGlyph,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .snowLandingSurface()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        PinelyIcon(
            glyph = glyph,
            color = MaterialTheme.colorScheme.onSurface,
            size = 22.dp,
            cutout = MaterialTheme.colorScheme.surfaceVariant,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = title,
            fontSize = 13.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 紧凑歌单封面卡：标题13.5/间距7 → 12.5/5，封面圆角12 → 10。 */
@Composable
private fun CompactPlaylistCard(
    playlist: Playlist,
    modifier: Modifier = Modifier,
    showTrackCount: Boolean = false,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Column(modifier = modifier.clickable(onClick = onClick)) {
        Box(modifier = Modifier.snowLandingSurface()) {
            RemoteCover(
                url = playlist.coverUrl,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                cornerRadius = 10.dp,
                shadowElevation = 3.dp,
            )
            PlayCountBadge(
                playCount = playlist.playCount,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = playlist.name.ifBlank { "未命名歌单" },
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 16.sp,
        )
        val coverSubtitle = subtitle?.takeIf { it.isNotBlank() }
            ?: if (showTrackCount && playlist.trackCount > 0) {
                "${playlist.trackCount} 首"
            } else {
                null
            }
        if (coverSubtitle != null) {
            Spacer(Modifier.height(1.dp))
            Text(
                text = coverSubtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 紧凑分类胶囊：内边距14×7/字13.5 → 11×5/12.5。 */
@Composable
private fun CompactCategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val container = if (selected) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Text(
        text = label,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = content,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        maxLines = 1,
    )
}

/** 多平台货架， shared by 推荐 and 精选 exactly as in the screenshots. */
@Composable
private fun PlatformShelf(env: PinelyEnv) {
    val shelfCardWidth = if (isLandscape()) 216.dp else 132.dp
    CompactSectionHeader(title = t("多平台"))
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            CompactShelfCard(
                glyph = PinelyGlyph.MusicNote,
                title = t("QQ音乐"),
                subtitle = t("排行榜与歌单"),
                modifier = Modifier.width(shelfCardWidth),
                onClick = {
                    env.openSubPage(SubPage.QQBrowse)
                },
            )
        }
        item {
            CompactShelfCard(
                glyph = PinelyGlyph.Droplet,
                title = t("汽水场景"),
                subtitle = t("按场景听歌"),
                modifier = Modifier.width(shelfCardWidth),
                onClick = { env.openSubPage(SubPage.SodaScenes) },
            )
        }
        item {
            CompactShelfCard(
                glyph = PinelyGlyph.HeartCircle,
                title = t("跨平台收藏"),
                subtitle = t("各平台喜欢的歌"),
                modifier = Modifier.width(shelfCardWidth),
                onClick = {
                    env.openSubPage(SubPage.CrossPlatform)
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 推荐
// ---------------------------------------------------------------------------

@Composable
private fun RecommendScreen(env: PinelyEnv, listState: androidx.compose.foundation.lazy.LazyListState) {
    val landscape = isLandscape()
    val dayOfMonth = remember { Calendar.getInstance().get(Calendar.DAY_OF_MONTH) }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item { LargeTitleHeader(title = t("推荐")) }
        item {
            Spacer(Modifier.height(10.dp))
            // 横滑大卡：每日推荐（日期角标）+ 私人漫游紫卡。
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .width(if (landscape) 360.dp else 232.dp)
                            .height(if (landscape) 132.dp else 124.dp)
                            .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp), clip = false)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                if (env.loggedIn) {
                                    env.openTrackList(
                                        TrackListRoute("每日推荐", TrackListKind.Daily),
                                    )
                                } else {
                                    env.login()
                                }
                            },
                    ) {
                        val cover = env.dailyTracks.firstOrNull()?.coverUrl
                            ?: env.recommended.firstOrNull()?.coverUrl
                        RemoteCover(
                            url = cover,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 16.dp,
                            shadowElevation = 0.dp,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.Black.copy(alpha = 0.05f),
                                            Color.Black.copy(alpha = 0.62f),
                                        ),
                                    ),
                                ),
                        )
                        // 日期角标
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.92f))
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                repeat(3) {
                                    Box(
                                        modifier = Modifier
                                            .size(3.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.55f)),
                                    )
                                }
                            }
                            Text(
                                text = dayOfMonth.toString(),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                                lineHeight = 15.sp,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(14.dp),
                        ) {
                            Text(
                                text = t("每日推荐"),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = if (env.loggedIn) t("根据你的口味生成") else t("登录后根据你的口味生成"),
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
                item {
                    Box(
                        modifier = Modifier
                            .width(if (landscape) 320.dp else 204.dp)
                            .height(if (landscape) 132.dp else 124.dp)
                            .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp), clip = false)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(PinelyColors.RoamPurpleStart, PinelyColors.RoamPurpleEnd),
                                ),
                            )
                            .clickable { env.openRoam() },
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.92f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Wave,
                                color = PinelyColors.RoamPurpleEnd,
                                size = 17.dp,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(14.dp),
                        ) {
                            Text(
                                text = t("私人漫游"),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = t("从喜欢的歌开始漫游"),
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
            }
        }
        item { PlatformShelf(env) }
        val homeError = env.homeError
        if (homeError != null && env.recommended.isEmpty() && env.dailyTracks.isEmpty()) {
            item {
                LoadErrorHint(text = homeError, onRetry = env.refresh)
            }
        }
        if (env.homeLoading && env.dailyTracks.isEmpty() && env.recommended.isEmpty()) {
            item { CenterLoading() }
        }
        if (env.recommended.isNotEmpty()) {
            item { CompactSectionHeader(title = t("推荐歌单")) }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(
                        env.recommended,
                        key = { index, playlist ->
                            "rec-$index-${playlist.platform}-${playlist.id}"
                        },
                    ) { _, playlist ->
                        CompactPlaylistCard(
                            playlist = playlist,
                            modifier = Modifier.width(if (landscape) 168.dp else 128.dp),
                            onClick = { env.openPlaylist(playlist) },
                        )
                    }
                }
            }
        }
        if (env.loggedIn && env.dailyTracks.isNotEmpty()) {
            item {
                CompactSectionHeader(
                    title = t("今日歌曲"),
                    actionText = t("查看全部"),
                    onAction = {
                        env.openTrackList(TrackListRoute("每日推荐", TrackListKind.Daily))
                    },
                )
            }
            if (landscape) {
                // 横屏今日歌曲双列，别一列拉满宽屏。
                itemsIndexed(
                    env.dailyTracks.take(6).chunked(2),
                    key = { rowIndex, row -> "daily-row-$rowIndex-" + row.joinToString("-") { it.key } },
                ) { rowIndex, row ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        row.forEachIndexed { colIndex, track ->
                            Box(modifier = Modifier.weight(1f)) {
                                TrackRow(
                                    track = track,
                                    isCurrent = env.currentKey == track.key,
                                    isFavorite = track.key in env.favoriteKeys,
                                    loading = env.loadingKey == track.key,
                                    onClick = {
                                        env.play(env.dailyTracks, rowIndex * 2 + colIndex)
                                    },
                                    onFavorite = { env.toggleFavorite(track) },
                                )
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                itemsIndexed(
                    env.dailyTracks.take(6),
                    key = { index, track -> "daily-$index-${track.key}" },
                ) { index, track ->
                    TrackRow(
                        track = track,
                        isCurrent = env.currentKey == track.key,
                        isFavorite = track.key in env.favoriteKeys,
                        loading = env.loadingKey == track.key,
                        onClick = { env.play(env.dailyTracks, index) },
                        onFavorite = { env.toggleFavorite(track) },
                    )
                }
            }
        }
        if (!env.loggedIn) {
            item {
                Spacer(Modifier.height(12.dp))
                GroupedCard {
                    Column(modifier = Modifier.padding(13.dp)) {
                        Text(
                            text = t("登录网易云音乐"),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = t("扫码登录后可听每日推荐、同步我的歌单。QQ音乐与汽水音乐在账号页登录。"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = env.login,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                        ) {
                            Text(t("网易云扫码登录"), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(bottomBarSpace())) }
    }
}

// ---------------------------------------------------------------------------
// 精选
// ---------------------------------------------------------------------------

private val exploreCategories = listOf(
    "全部", "推荐歌单", "精品歌单", "排行榜", "官方",
    "华语", "流行", "摇滚", "民谣", "电子", "轻音乐", "说唱", "爵士", "古典",
    "影视原声", "ACG", "古风", "怀旧", "治愈", "放松", "伤感", "快乐",
    "学习", "工作", "运动", "驾车", "夜晚",
)

@Composable
private fun ExploreScreen(env: PinelyEnv, listState: androidx.compose.foundation.lazy.LazyListState) {
    val landscape = isLandscape()
    var category by rememberSaveable(key = "explore-category") {
        mutableStateOf("全部")
    }
    // iOS ExploreViewModel.categories in full — every category shows.
    var categories by remember { mutableStateOf(exploreCategories) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var toplists by remember { mutableStateOf<List<NeteaseToplist>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        categories = catching { loadExploreCategories(env.repository) }
            .getOrDefault(categories)
            .ifEmpty { exploreCategories }
    }
    LaunchedEffect(category, env.personalized, env.recommended) {
        loading = true
        error = null
        if (category == "排行榜") {
            // Keep the toplist shape so rows can show the iOS preview
            // tracks (ToplistGrid), not just playlist cards.
            val result = catching { env.repository.toplists() }
            toplists = result.getOrDefault(emptyList())
            playlists = toplists.map { it.toPlaylist() }
            if (result.isFailure && playlists.isEmpty()) {
                error = humanError(
                    t("精选歌单加载失败，请稍后重试"),
                    result.exceptionOrNull(),
                )
            }
        } else {
            toplists = emptyList()
            val result = catching {
                loadExplorePlaylists(env.repository, category)
            }
            playlists = result.getOrDefault(emptyList())
                .ifEmpty {
                    if (category == "全部") env.personalized else env.recommended
                }
            if (result.isFailure && playlists.isEmpty()) {
                error = humanError(
                    t("精选歌单加载失败，请稍后重试"),
                    result.exceptionOrNull(),
                )
            }
        }
        loading = false
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item { LargeTitleHeader(title = t("精选")) }
        item { PlatformShelf(env) }
        item {
            Spacer(Modifier.height(10.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                itemsIndexed(categories, key = { index, item -> "cat-$index-$item" }) { _, item ->
                    CompactCategoryChip(
                        label = t(item),
                        selected = item == category,
                        onClick = { category = item },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (loading && playlists.isEmpty()) {
            item { CenterLoading() }
        } else if (playlists.isEmpty()) {
            item {
                val exploreError = error ?: env.exploreError
                if (exploreError != null) {
                    LoadErrorHint(text = exploreError, onRetry = env.refresh)
                } else {
                    EmptyHint(t("「%@」暂时没有歌单，换个分类看看", t(category)))
                }
            }
        } else if (category == "排行榜" && toplists.isNotEmpty()) {
            itemsIndexed(
                toplists,
                key = { index, toplist -> "toplist-$index-${toplist.id}" },
            ) { _, toplist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.04f),
                        )
                        .clickable { env.openPlaylist(toplist.toPlaylist()) }
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RemoteCover(
                        url = toplist.coverUrl,
                        modifier = Modifier.size(80.dp),
                        cornerRadius = 10.dp,
                        shadowElevation = 0.dp,
                    )
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = toplist.name,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        toplist.updateFrequency
                            ?.takeIf { it.isNotBlank() }
                            ?.let { frequency ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = frequency,
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant.copy(alpha = 0.7f),
                                    maxLines = 1,
                                )
                            }
                        toplist.preview.take(3)
                            .forEachIndexed { index, preview ->
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "${index + 1}. ${preview.first}" +
                                        " - ${preview.second}",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        } else {
            itemsIndexed(
                playlists.chunked(if (landscape) 4 else 2),
                key = { rowIndex, row ->
                    "explore-row-$rowIndex-" +
                        row.joinToString("-") { "${it.platform}-${it.id}" }
                },
            ) { _, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { playlist ->
                        CompactPlaylistCard(
                            playlist = playlist,
                            modifier = Modifier.weight(1f),
                            onClick = { env.openPlaylist(playlist) },
                        )
                    }
                    repeat((if (landscape) 4 else 2) - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        item { Spacer(Modifier.height(bottomBarSpace())) }
    }
}

// ---------------------------------------------------------------------------
// 漫游
// ---------------------------------------------------------------------------

@Composable
private fun RoamScreen(env: PinelyEnv) {
    val landscape = isLandscape()
    var modeMenuOpen by remember { mutableStateOf(false) }
    var platformMenuOpen by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val modes = roamModes(env.roamPlatform)
    // Only a queue started from 开始漫游 counts as roaming. Keying this
    // off "a track is playing" made any ordinary song show as 正在漫游
    // with its cover/title and a 暂停漫游 button (iOS gates on isFMMode).
    val isRoamingMode = env.engine.isRoamingMode
    val currentTrack = if (isRoamingMode) env.engine.currentTrack else null
    val roaming = currentTrack != null && env.engine.isPlaying

    // 切平台/模式连点时只认最后一次：旧批次回来不许盖掉新平台的歌。
    var startGeneration by remember { mutableIntStateOf(0) }

    fun startRoaming(
        platform: MusicPlatform = env.roamPlatform,
        modeName: String = env.roamMode,
    ) {
        val generation = ++startGeneration
        starting = true
        scope.launch {
            try {
                val mode: RoamingMode = when (platform) {
                    MusicPlatform.NETEASE -> RoamingMode.Netease(
                        NeteaseRoamingMode.entries.firstOrNull { it.title == modeName }
                            ?: NeteaseRoamingMode.DEFAULT,
                    )
                    MusicPlatform.QQ -> RoamingMode.Netease(NeteaseRoamingMode.DEFAULT)
                    MusicPlatform.SODA -> RoamingMode.Soda(
                        dev.yuxinqiao.kumone.data.netease.SodaRoamingMode.entries
                            .firstOrNull { it.title == modeName }
                            ?: dev.yuxinqiao.kumone.data.netease.SodaRoamingMode.DEFAULT,
                    )
                }
                val first = env.roamingEngine.start(platform, mode)
                // Consume the engine buffer into the player queue:
                // leaving it in upcoming made it grow forever and
                // dedupe starved every later batch.
                env.roamingEngine.nextBatch()
                val queue = buildList {
                    if (first != null) add(first)
                    addAll(env.roamingEngine.drainUpcoming())
                }.distinctBy { it.key }
                if (generation != startGeneration) {
                    // 已切到别的平台/模式，这批是旧的，直接丢。
                } else if (env.roamingEngine.state.value.playback ==
                    RoamingPlaybackState.IDLE
                ) {
                    // The user played something ordinary while the batch
                    // was fetching; that stopped roaming, so do not
                    // stomp their song with this stale queue.
                } else if (queue.isEmpty()) {
                    // RoamingEngine already logged the fetch failure
                    // (per attempt + final ERROR); only prompt here.
                    env.message(t("漫游暂时取不到歌，先登录对应平台再试"))
                } else {
                    env.message(t("已按%@ · %@开始漫游", t(platform.displayName), t(modeName)))
                    env.playRoaming(queue, 0)
                }
            } catch (error: Exception) {
                if (generation == startGeneration) {
                    env.message(t("漫游启动失败，请稍后重试"))
                }
                RunLog.error(
                    "roaming",
                    "漫游启动失败（${platform.displayName} · $modeName）",
                    error,
                )
            } finally {
                if (generation == startGeneration) starting = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部右侧胶囊：模式下拉 + 平台切换。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            GlassPill(cornerRadius = 50.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
                ) {
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { modeMenuOpen = true }
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = t(env.roamMode),
                                fontSize = 13.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.width(4.dp))
                            PinelyIcon(
                                glyph = PinelyGlyph.ChevronDown,
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 14.dp,
                            )
                        }
                        SnowfallDropdownMenu(
                            expanded = modeMenuOpen,
                            onDismissRequest = { modeMenuOpen = false },
                            // 菜单别盖住顶部胶囊，往下让一截。
                            offset = DpOffset(0.dp, 10.dp),
                        ) {
                            modes.forEach { mode ->
                                DropdownMenuItem(
                                    text = { Text(t(mode)) },
                                    trailingIcon = if (mode == env.roamMode) {
                                        {
                                            PinelyIcon(
                                                glyph = PinelyGlyph.Check,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                size = 15.dp,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        modeMenuOpen = false
                                        if (mode != env.roamMode) {
                                            env.setRoamMode(mode)
                                            // 正在漫游切模式要立刻生效，
                                            // 只存偏好就是切了没反应。
                                            if (isRoamingMode) {
                                                startRoaming(
                                                    env.roamPlatform, mode,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { platformMenuOpen = true }
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = t(env.roamPlatform.displayName),
                                fontSize = 13.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.width(5.dp))
                            PinelyIcon(
                                glyph = PinelyGlyph.Swap,
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 15.dp,
                            )
                        }
                        SnowfallDropdownMenu(
                            expanded = platformMenuOpen,
                            onDismissRequest = { platformMenuOpen = false },
                            offset = DpOffset(0.dp, 10.dp),
                        ) {
                            listOf(MusicPlatform.NETEASE, MusicPlatform.SODA).forEach { platform ->
                                DropdownMenuItem(
                                    text = { Text(t(platform.displayName)) },
                                    trailingIcon = if (platform == env.roamPlatform) {
                                        {
                                            PinelyIcon(
                                                glyph = PinelyGlyph.Check,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                size = 15.dp,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        platformMenuOpen = false
                                        if (platform != env.roamPlatform) {
                                            val modeName = env.setRoamPlatform(platform)
                                            // 正在漫游就立刻按新平台换歌，
                                            // 只存偏好不重启就是视频里
                                            // 切了网易云歌还不变那毛病。
                                            // 没在漫游只记偏好，等点开始。
                                            if (isRoamingMode) {
                                                startRoaming(platform, modeName)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        LargeTitleHeader(title = t("漫游"))

        RoamCenter(
            landscape = landscape,
            currentTrack = currentTrack,
            roaming = roaming,
            starting = starting,
            isFavorite = currentTrack?.let { it.key in env.favoriteKeys } == true,
            onTrash = {
                // 不喜欢： drop the current track from the queue and move
                // on (fetching the next batch at the tail), then report
                // trash — NetEase only, Soda just skips (iOS fmTrash).
                val track = currentTrack
                if (track != null) {
                    val remaining = env.engine.queue
                        .drop(env.engine.currentIndex + 1)
                    if (remaining.isNotEmpty()) {
                        env.playRoaming(remaining, 0)
                    } else {
                        if (env.engine.isPlaying) env.engine.toggle()
                        env.refillRoaming()
                    }
                    scope.launch { env.roamingEngine.trash(track) }
                }
            },
            onNext = {
                if (env.engine.currentIndex < env.engine.queue.lastIndex) {
                    env.engine.next()
                } else {
                    env.refillRoaming()
                }
            },
            onToggleFavorite = {
                currentTrack?.let { env.toggleFavorite(it) }
            },
            onAction = {
                // Paused roaming resumes in place; only a non-roaming
                // page starts a fresh batch. (Keying this off `roaming`
                // alone restarted roaming from 继续漫游.)
                if (currentTrack != null) {
                    env.engine.toggle()
                    if (env.engine.isPlaying) {
                        env.roamingEngine.resume()
                    } else {
                        env.roamingEngine.pause()
                    }
                } else {
                    startRoaming()
                }
            },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.height(if (landscape) 8.dp else bottomBarSpace() - 24.dp))
    }
}


/** 漫游中央区：竖屏上下排，横屏左右排（封面左、标题按钮右），
 *  横屏高度不够竖排，封面按高度预算定边长不再按宽度撑爆。 */
@Composable
private fun RoamCenter(
    landscape: Boolean,
    currentTrack: Track?,
    roaming: Boolean,
    starting: Boolean,
    isFavorite: Boolean,
    onTrash: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val config = LocalConfiguration.current
    val coverSize = if (landscape) {
        (config.screenHeightDp - 170).coerceIn(96, 230).dp
    } else {
        (config.screenWidthDp * 0.60f).dp
    }
    val cover: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(coverSize)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val roamCoverUrl = currentTrack?.coverUrl
            if (roamCoverUrl != null) {
                RemoteCover(
                    url = roamCoverUrl,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 20.dp,
                    shadowElevation = 0.dp,
                )
            } else {
                PinelyIcon(
                    glyph = PinelyGlyph.RoamOutline,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    size = 60.dp,
                )
            }
        }
    }
    val info: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = currentTrack?.title ?: t("私人漫游"),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = if (currentTrack != null) {
                    currentTrack.artists.ifBlank { t("正在漫游") }
                } else {
                    t("根据你的口味漫游好音乐")
                },
                fontSize = 13.5.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            if (currentTrack == null) {
                // 蓝色例外：漫游开始按钮（iOS 未漫游时同款胶囊）。
                Button(
                    onClick = onAction,
                    enabled = !starting,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PinelyColors.SpecifiedBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .width(156.dp)
                        .height(42.dp)
                        .shadow(elevation = 12.dp, shape = RoundedCornerShape(50), clip = false),
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Wave,
                        color = Color.White,
                        size = 18.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (starting) t("正在准备…") else t("开始漫游"),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                // iOS FM controls: 不喜欢 / 暂停·继续（蓝圆）/ 下一首 / 喜欢。
                Row(
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoamCircleButton(
                        glyph = PinelyGlyph.Trash,
                        onClick = onTrash,
                    )
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .shadow(
                                elevation = 12.dp,
                                shape = CircleShape,
                                clip = false,
                            )
                            .clip(CircleShape)
                            .background(PinelyColors.SpecifiedBlue)
                            .clickable(onClick = onAction),
                        contentAlignment = Alignment.Center,
                    ) {
                        PinelyIcon(
                            glyph = if (roaming) {
                                PinelyGlyph.Pause
                            } else {
                                PinelyGlyph.Play
                            },
                            color = Color.White,
                            size = 26.dp,
                        )
                    }
                    RoamCircleButton(
                        glyph = PinelyGlyph.Next,
                        onClick = onNext,
                    )
                    RoamCircleButton(
                        glyph = PinelyGlyph.Heart,
                        glyphColor = if (isFavorite) {
                            PinelyColors.FavoriteRed
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        onClick = onToggleFavorite,
                    )
                }
            }
        }
    }
    if (landscape) {
        Row(
            modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover()
            Spacer(Modifier.width(36.dp))
            info()
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            cover()
            Spacer(Modifier.height(12.dp))
            info()
        }
    }
}

/** 漫游四圆钮的侧钮（iOS 48pt 浅底圆）：不喜欢 / 下一首 / 喜欢。 */
@Composable
private fun RoamCircleButton(
    glyph: PinelyGlyph,
    glyphColor: Color? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(
            glyph = glyph,
            color = glyphColor
                ?: MaterialTheme.colorScheme.onSurfaceVariant,
            size = 20.dp,
        )
    }
}

// ---------------------------------------------------------------------------
// 搜索（圆钮进入，不是 tab）
// ---------------------------------------------------------------------------

/** 搜索分类，照 iOS PlatformSearchCategory / SearchViewModel.Tab 五档。 */
private enum class SearchCategory(val label: String) {
    ALL("综合"),
    SONGS("单曲"),
    ARTISTS("歌手"),
    ALBUMS("专辑"),
    PLAYLISTS("歌单"),
}

private data class SearchArtist(
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    /** Platform-reported counts (iOS PlatformArtistRef); the artist
     * page's full-song fetch uses trackCount as its stop target. */
    val trackCount: Long? = null,
    val albumCount: Long? = null,
    /** Owning platform (aggregate results mix platforms). */
    val platform: MusicPlatform = MusicPlatform.NETEASE,
)

private data class CategorizedSearchResults(
    val tracks: List<Track> = emptyList(),
    val artists: List<SearchArtist> = emptyList(),
    val albums: List<Playlist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
) {
    /** Empty means the bucket this tab shows; 综合 needs all four empty. */
    fun isEmptyFor(category: SearchCategory): Boolean = when (category) {
        SearchCategory.ALL ->
            tracks.isEmpty() && artists.isEmpty() &&
                albums.isEmpty() && playlists.isEmpty()
        SearchCategory.SONGS -> tracks.isEmpty()
        SearchCategory.ARTISTS -> artists.isEmpty()
        SearchCategory.ALBUMS -> albums.isEmpty()
        SearchCategory.PLAYLISTS -> playlists.isEmpty()
    }
}

/**
 * One categorized search on one platform. QQ/汽水 go through their
 * data-layer searchCategory (risk-filter retry / smartbox / status
 * checks live there and throw plain-language errors); 网易云 has no
 * category entry in the data layer, so 歌手/专辑/歌单 read the same
 * /cloudsearch/pc iOS NeteaseAPI.search uses (type 100/10/1000),
 * while 单曲 keeps the proven client.search chain.
 */
private suspend fun fetchCategorizedSearch(
    env: PinelyEnv,
    neteaseWeb: NeteaseWebClient,
    platform: MusicPlatform,
    category: SearchCategory,
    keyword: String,
): CategorizedSearchResults {
    val client = env.clients[platform]
        ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
    return when (platform) {
        MusicPlatform.QQ -> {
            val qq = client as? QQPlatformClientImpl
                ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
            val result = qq.searchCategory(
                keyword,
                when (category) {
                    SearchCategory.ALL -> QQSearchCategory.ALL
                    SearchCategory.SONGS -> QQSearchCategory.SONGS
                    SearchCategory.ARTISTS -> QQSearchCategory.ARTISTS
                    SearchCategory.ALBUMS -> QQSearchCategory.ALBUMS
                    SearchCategory.PLAYLISTS -> QQSearchCategory.PLAYLISTS
                },
            )
            CategorizedSearchResults(
                tracks = result.tracks,
                artists = result.artists.map {
                    SearchArtist(
                        id = it.mid, name = it.name, avatarUrl = it.avatarUrl,
                        trackCount = it.trackCount?.toLong(),
                        albumCount = it.albumCount?.toLong(),
                        platform = MusicPlatform.QQ,
                    )
                },
                albums = result.albums,
                playlists = result.playlists,
            )
        }
        MusicPlatform.SODA -> {
            val soda = client as? SodaPlatformClientImpl
                ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
            val result = soda.searchCategory(
                keyword,
                when (category) {
                    SearchCategory.ALL -> SodaSearchCategory.ALL
                    SearchCategory.SONGS -> SodaSearchCategory.SONGS
                    SearchCategory.ARTISTS -> SodaSearchCategory.ARTISTS
                    SearchCategory.ALBUMS -> SodaSearchCategory.ALBUMS
                    SearchCategory.PLAYLISTS -> SodaSearchCategory.PLAYLISTS
                },
            )
            CategorizedSearchResults(
                tracks = result.tracks,
                artists = result.artists.map {
                    SearchArtist(
                        id = it.id, name = it.name, avatarUrl = it.avatarUrl,
                        trackCount = it.trackCount, albumCount = it.albumCount,
                        platform = MusicPlatform.SODA,
                    )
                },
                albums = result.albums,
                playlists = result.playlists,
            )
        }
        MusicPlatform.NETEASE -> when (category) {
            SearchCategory.SONGS ->
                CategorizedSearchResults(tracks = client.search(keyword))
            SearchCategory.ARTISTS -> CategorizedSearchResults(
                artists = parseNeteaseSearchArtists(
                    neteaseCloudSearch(neteaseWeb, keyword, type = 100, limit = 50),
                ),
            )
            SearchCategory.ALBUMS -> CategorizedSearchResults(
                albums = parseNeteaseSearchAlbums(
                    neteaseCloudSearch(neteaseWeb, keyword, type = 10, limit = 50),
                ),
            )
            SearchCategory.PLAYLISTS -> CategorizedSearchResults(
                playlists = parseNeteaseSearchPlaylists(
                    neteaseCloudSearch(neteaseWeb, keyword, type = 1000, limit = 50),
                ),
            )
            // 综合 fans out like iOS (单曲12/歌手10/专辑10/歌单10);
            // one dead part degrades to an empty shelf, all four dead
            // is a real error, never a fake 没有找到.
            SearchCategory.ALL -> coroutineScope {
                val songs = async { catching { client.search(keyword).take(12) } }
                val artists = async {
                    catching {
                        parseNeteaseSearchArtists(
                            neteaseCloudSearch(neteaseWeb, keyword, type = 100, limit = 10),
                        )
                    }
                }
                val albums = async {
                    catching {
                        parseNeteaseSearchAlbums(
                            neteaseCloudSearch(neteaseWeb, keyword, type = 10, limit = 10),
                        )
                    }
                }
                val playlists = async {
                    catching {
                        parseNeteaseSearchPlaylists(
                            neteaseCloudSearch(neteaseWeb, keyword, type = 1000, limit = 10),
                        )
                    }
                }
                val songResult = songs.await()
                val artistResult = artists.await()
                val albumResult = albums.await()
                val playlistResult = playlists.await()
                val failures = listOf(
                    songResult.exceptionOrNull(),
                    artistResult.exceptionOrNull(),
                    albumResult.exceptionOrNull(),
                    playlistResult.exceptionOrNull(),
                ).filterNotNull()
                if (failures.size == 4) throw failures.first()
                failures.forEach {
                    RunLog.warn("search", "网易云综合搜索分项失败，该分项暂空", it)
                }
                CategorizedSearchResults(
                    tracks = songResult.getOrDefault(emptyList()),
                    artists = artistResult.getOrDefault(emptyList()),
                    albums = albumResult.getOrDefault(emptyList()),
                    playlists = playlistResult.getOrDefault(emptyList()),
                )
            }
        }
    }
}

/** 搜索源五档，照 iOS AggregateSearchSource：网易云/QQ音乐/汽水音乐/
 *  插件平台/聚合。默认仍是常用音乐软件（用户定版），不改默认。 */
private enum class SearchSource(val label: String) {
    NETEASE("网易云音乐"),
    QQ("QQ音乐"),
    SODA("汽水音乐"),
    PLUGIN("插件平台"),
    AGGREGATE("聚合"),
    ;

    val platform: MusicPlatform?
        get() = when (this) {
            NETEASE -> MusicPlatform.NETEASE
            QQ -> MusicPlatform.QQ
            SODA -> MusicPlatform.SODA
            PLUGIN, AGGREGATE -> null
        }

    companion object {
        fun of(platform: MusicPlatform): SearchSource = when (platform) {
            MusicPlatform.NETEASE -> NETEASE
            MusicPlatform.QQ -> QQ
            MusicPlatform.SODA -> SODA
        }
    }
}

/** Plugin-platform search: enabled SEARCH-capability plugins,
 *  tracks only (artist/album/playlist refs have no page to open
 *  yet). Track ids encode the plugin so the resolver can play
 *  them through that plugin. */
private suspend fun fetchPluginSearch(
    env: PinelyEnv,
    keyword: String,
): CategorizedSearchResults {
    val plugins = env.pluginManager.enabledPlugins.filter {
        PluginCapability.SEARCH in it.manifest.capabilities
    }
    if (plugins.isEmpty()) {
        throw IllegalStateException(t("还没有启用支持搜索的插件平台"))
    }
    val tracks = mutableListOf<Track>()
    var lastError: Exception? = null
    for (plugin in plugins) {
        try {
            val result = env.pluginRuntime.search(
                plugin, PlatformSearchRequest(keyword = keyword),
            )
            tracks += result.tracks.map { ref ->
                Track(
                    id = "plugin:${plugin.id}:${ref.trackID}",
                    // No plugin platform exists in MusicPlatform;
                    // NETEASE is a carrier only — the resolver
                    // special-cases the plugin: id prefix, and
                    // reporting follows the queue platform rule.
                    platform = MusicPlatform.NETEASE,
                    title = ref.title,
                    artists = ref.artist,
                    album = ref.album.orEmpty(),
                    coverUrl = ref.coverURL,
                    durationMs = ref.durationMs ?: 0L,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            lastError = error
            RunLog.warn("search", "插件平台搜索失败：${plugin.manifest.name}", error)
        }
    }
    if (tracks.isEmpty() && lastError != null) throw lastError
    return CategorizedSearchResults(tracks = tracks.distinctBy { it.key })
}

/** Aggregate search: the three platforms (same category) plus
 *  plugin tracks, merged and de-duplicated; partial failures
 *  degrade, total failure throws. */
private suspend fun fetchAggregateSearch(
    env: PinelyEnv,
    neteaseWeb: NeteaseWebClient,
    category: SearchCategory,
    keyword: String,
): CategorizedSearchResults = coroutineScope {
    val platformJobs = MusicPlatform.entries.map { platform ->
        async {
            try {
                fetchCategorizedSearch(
                    env, neteaseWeb, platform, category, keyword,
                ) to null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                RunLog.warn(
                    "search",
                    "聚合搜索分项失败（${platform.displayName}），该分项暂空",
                    error,
                )
                null to error
            }
        }
    }
    val pluginJob = async {
        try {
            fetchPluginSearch(env, keyword) to null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            null to error
        }
    }
    val outcomes = platformJobs.map { it.await() } + pluginJob.await()
    val successes = outcomes.mapNotNull { it.first }
    if (successes.isEmpty()) {
        val firstError = outcomes.firstNotNullOfOrNull { it.second }
        throw firstError ?: IllegalStateException(t("搜索失败，请稍后重试"))
    }
    CategorizedSearchResults(
        tracks = successes.flatMap { it.tracks }.distinctBy { it.key },
        artists = successes.flatMap { it.artists }
            .distinctBy { "${it.platform}-${it.id}" },
        albums = successes.flatMap { it.albums }
            .distinctBy { "${it.platform}-${it.id}" },
        playlists = successes.flatMap { it.playlists }
            .distinctBy { "${it.platform}-${it.id}" },
    )
}

/** iOS NeteaseAPI.search: eapi /cloudsearch/pc, returns the result object. */
private suspend fun neteaseCloudSearch(
    web: NeteaseWebClient,
    keyword: String,
    type: Int,
    limit: Int,
): JSONObject = web.eapi(
    "/cloudsearch/pc",
    mapOf(
        "s" to keyword,
        "type" to type,
        "limit" to limit,
        "offset" to 0,
        "total" to true,
    ),
).optJSONObject("result") ?: JSONObject()

private fun parseNeteaseSearchArtists(result: JSONObject): List<SearchArtist> {
    val array = result.optJSONArray("artists") ?: return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            val name = item.optString("name")
            if (id <= 0L || name.isBlank()) continue
            add(
                SearchArtist(
                    id = id.toString(),
                    name = name,
                    avatarUrl = item.optString("picUrl").takeIf { it.isNotBlank() }
                        ?: item.optString("img1v1Url").takeIf { it.isNotBlank() },
                    trackCount = item.optLong("musicSize", 0L)
                        .takeIf { it > 0L },
                    albumCount = item.optLong("albumSize", 0L)
                        .takeIf { it > 0L },
                ),
            )
        }
    }
}

private fun parseNeteaseSearchAlbums(result: JSONObject): List<Playlist> {
    val array = result.optJSONArray("albums") ?: return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            val artistName = item.optJSONObject("artist")?.optString("name")
                ?.takeIf { it.isNotBlank() }
                ?: item.optJSONArray("artists")?.optJSONObject(0)
                    ?.optString("name")?.takeIf { it.isNotBlank() }
            add(
                Playlist(
                    // Same "album:<id>" ride-along as QQ/汽水 (iOS).
                    id = "album:$id",
                    platform = MusicPlatform.NETEASE,
                    name = item.optString("name"),
                    coverUrl = item.optString("picUrl").takeIf { it.isNotBlank() }
                        ?: item.optString("blurPicUrl").takeIf { it.isNotBlank() },
                    trackCount = item.optLong("size", 0L),
                    description = artistName,
                ),
            )
        }
    }
}

private fun parseNeteaseSearchPlaylists(result: JSONObject): List<Playlist> {
    val array = result.optJSONArray("playlists") ?: return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            add(
                Playlist(
                    id = id.toString(),
                    platform = MusicPlatform.NETEASE,
                    name = item.optString("name"),
                    coverUrl = item.optString("coverImgUrl").takeIf { it.isNotBlank() }
                        ?: item.optString("picUrl").takeIf { it.isNotBlank() },
                    trackCount = item.optLong("trackCount", 0L),
                    playCount = item.optLong("playCount", 0L),
                    description = item.optString("description")
                        .takeIf { it.isNotBlank() },
                ),
            )
        }
    }
}

/**
 * Artist tap: that artist's full song list on the same platform, in
 * server order (iOS artist page). 网易云 pages /v1/artist/songs,
 * QQ pages the name search to exhaustion, 汽水 takes the search
 * head plus per-album expansion — the paging lives in each data
 * client; this only routes and carries the reported track count
 * over as the stop target.
 */
private suspend fun fetchArtistTracks(
    env: PinelyEnv,
    neteaseWeb: NeteaseWebClient,
    platform: MusicPlatform,
    artist: SearchArtist,
): List<Track> {
    val client = env.clients[platform]
        ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
    return when (platform) {
        MusicPlatform.QQ -> {
            val qq = client as? QQPlatformClientImpl
                ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
            qq.artistTracks(
                QQArtist(
                    mid = artist.id, name = artist.name,
                    avatarUrl = artist.avatarUrl,
                    trackCount = artist.trackCount?.toInt(),
                    albumCount = artist.albumCount?.toInt(),
                ),
            )
        }
        MusicPlatform.SODA -> {
            val soda = client as? SodaPlatformClientImpl
                ?: throw NotConnectedException(t("%@搜索暂未接通", t(platform.displayName)))
            soda.artistTracks(
                SodaArtist(
                    id = artist.id, name = artist.name,
                    avatarUrl = artist.avatarUrl,
                    trackCount = artist.trackCount,
                    albumCount = artist.albumCount,
                ),
            )
        }
        MusicPlatform.NETEASE -> {
            val artistId = artist.id.toLongOrNull()
            if (artistId == null) {
                // No numeric id to page by (shouldn't happen from
                // search rows): name search, own rows only.
                val tracks = client.search(artist.name)
                val mine = tracks.filter {
                    it.artists.contains(artist.name, ignoreCase = true)
                }
                mine.ifEmpty { tracks }
            } else {
                neteaseArtistTracks(neteaseWeb, artistId)
            }
        }
    }
}

/**
 * 网易云 artist page (iOS ArtistDetailView.load): the /v1/artist
 * hotSongs head and the full paged list race; the full list wins
 * when it is longer, the head stands when paging fails — a failed
 * full fetch never blanks a page the head could fill. Both dead
 * is a real error, never a fake empty.
 */
private suspend fun neteaseArtistTracks(
    web: NeteaseWebClient,
    artistId: Long,
): List<Track> = coroutineScope {
    val head = async {
        catching {
            NeteaseTrackJson.parseArray(
                web.weapi("/v1/artist/$artistId")
                    .optJSONArray("hotSongs"),
            )
        }
    }
    val all = async {
        catching { neteaseArtistAllSongs(web, artistId) }
    }
    val headResult = head.await()
    val allResult = all.await()
    // runCatching also catches cancellation; never let a cancelled
    // page load masquerade as a fetched list.
    headResult.exceptionOrNull()?.let {
        if (it is CancellationException) throw it
    }
    allResult.exceptionOrNull()?.let {
        if (it is CancellationException) throw it
    }
    val headTracks = headResult.getOrNull()
    val allTracks = allResult.getOrNull()
    when {
        allTracks != null && allTracks.size > (headTracks?.size ?: 0) ->
            allTracks
        headTracks != null -> headTracks
        allTracks != null -> allTracks
        else -> {
            RunLog.warn(
                "search",
                "网易云歌手歌曲加载失败：id=$artistId",
                allResult.exceptionOrNull(),
            )
            throw allResult.exceptionOrNull()
                ?: headResult.exceptionOrNull()
                ?: IllegalStateException("网易云歌手歌曲加载失败")
        }
    }
}

/**
 * Every song by the artist (iOS NeteaseAPI.artistAllSongs): server
 * hot order preserved page by page (never re-sorted locally),
 * deduped by id keeping first occurrence. A later page failing
 * keeps the pages already fetched; only the first page failing
 * throws.
 */
private suspend fun neteaseArtistAllSongs(
    web: NeteaseWebClient,
    artistId: Long,
): List<Track> {
    val songs = mutableListOf<Track>()
    val seen = HashSet<String>()
    var offset = 0
    for (page in 0 until 100) {
        val response = try {
            web.weapi(
                "/v1/artist/songs",
                mapOf(
                    "id" to artistId,
                    "private_cloud" to true,
                    "work_type" to 1,
                    "order" to "hot",
                    "offset" to offset,
                    "limit" to 50,
                    "total" to true,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (page == 0) throw e
            RunLog.warn(
                "search",
                "网易云歌手歌曲第${page + 1}页失败，已保留前${songs.size}首",
                e,
            )
            break
        }
        val rawSongs = response.optJSONArray("songs")
        if (rawSongs == null || rawSongs.length() == 0) break
        for (song in NeteaseTrackJson.parseArray(rawSongs)) {
            if (seen.add(song.id)) songs += song
        }
        // Offset walks server rows, not parsed rows (iOS), so a
        // row the parser drops cannot re-fetch the same page.
        offset += rawSongs.length()
        if (response.has("more") && !response.optBoolean("more", true)) {
            break
        }
        val total = response.optLong("total", 0L)
        if (total > 0L && offset >= total) break
    }
    return songs
}

/** 紧凑分区标题：标题+右箭头整行可点（iOS SectionHeader），18sp→16sp。 */
@Composable
private fun SearchSectionHeader(title: String, onSeeAll: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSeeAll)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(3.dp))
        PinelyIcon(
            glyph = PinelyGlyph.ChevronRight,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 13.dp,
        )
    }
}

/** 紧凑歌手卡：圆头像+名字（iOS 128 圆图 → 72，名字 13→12.5）。 */
@Composable
private fun SearchArtistCard(
    artist: SearchArtist,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AvatarImage(url = artist.avatarUrl, size = 72.dp)
        Spacer(Modifier.height(5.dp))
        Text(
            text = artist.name,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SearchScreen(
    env: PinelyEnv,
    onBack: () -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    onArtistOpenChanged: (Boolean) -> Unit = {},
    listState: androidx.compose.foundation.lazy.LazyListState,
    artistListState: androidx.compose.foundation.lazy.LazyListState,
) {
    val landscape = isLandscape()
    val context = LocalContext.current
    val neteaseWeb = remember { NeteaseWebClient(context) }
    // Saveable with explicit keys: recreation (dark mode / font /
    // process death) returns to the same search instead of a blank
    // box; results themselves are re-fetched, not saved.
    var query by rememberSaveable(key = "search-query") {
        mutableStateOf("")
    }
    // Default source stays the 常用音乐软件 (user rule); the five
    // iOS sources are selectable in the segment row.
    var sourceName by rememberSaveable(key = "search-source") {
        mutableStateOf(SearchSource.of(env.commonPlatform).name)
    }
    val source = catching { SearchSource.valueOf(sourceName) }
        .getOrDefault(SearchSource.of(env.commonPlatform))
    val platform = source.platform ?: env.commonPlatform
    var category by rememberSaveable(key = "search-category") {
        mutableStateOf(SearchCategory.ALL)
    }
    var results by remember { mutableStateOf<CategorizedSearchResults?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchedKeyword by remember { mutableStateOf<String?>(null) }
    var artistView by remember { mutableStateOf<SearchArtist?>(null) }
    // 搜索根页锁竖屏，歌手主页是推入页放行横屏封面流 (照 iOS)。
    SideEffect { onArtistOpenChanged(artistView != null) }
    DisposableEffect(Unit) { onDispose { onArtistOpenChanged(false) } }
    var artistTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var artistLoading by remember { mutableStateOf(false) }
    var artistError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // Non-empty results per 平台+分类+关键词 (iOS cache): switching
    // back is instant; errors and empties are never cached, so a
    // retry or a platform switch always re-asks the platform.
    val cache = remember {
        object : LinkedHashMap<String, CategorizedSearchResults>(
            32, 0.75f, true,
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<
                    String, CategorizedSearchResults,
                    >,
            ): Boolean = size > 32
        }
    }
    var generation by remember { mutableIntStateOf(0) }
    var artistGeneration by remember { mutableIntStateOf(0) }

    fun runSearch(
        targetSource: SearchSource = source,
        targetCategory: SearchCategory = category,
    ) {
        artistView = null
        artistGeneration += 1
        artistLoading = false
        val keyword = query.trim()
        if (keyword.isEmpty()) return
        val ticket = ++generation
        // 缓存键带各平台当前账号: 搜索结果带会员/灰度标记,
        // 切账号后命中旧账号结果会串 (上限 32 条 LRU 在上面)。
        val accountKey = MusicPlatform.entries.joinToString(",") { p ->
            env.store.accountSlots(p).firstOrNull { it.active }?.id ?: "-"
        }
        val cacheKey =
            "${targetSource.name}|${targetCategory.name}|$accountKey|$keyword"
        cache[cacheKey]?.let { cached ->
            RunLog.info(
                "search",
                "搜索命中缓存（${targetSource.label} · ${targetCategory.label}）：$keyword",
            )
            results = cached
            searchError = null
            searchedKeyword = keyword
            searching = false
            return
        }
        searching = true
        searchError = null
        searchedKeyword = keyword
        RunLog.info(
            "search",
            "搜索开始（${targetSource.label} · ${targetCategory.label}）：$keyword",
        )
        scope.launch {
            try {
                when (targetSource) {
                    SearchSource.PLUGIN -> fetchPluginSearch(env, keyword)
                    SearchSource.AGGREGATE -> fetchAggregateSearch(
                        env, neteaseWeb, targetCategory, keyword,
                    )
                    else -> fetchCategorizedSearch(
                        env, neteaseWeb,
                        targetSource.platform ?: MusicPlatform.NETEASE,
                        targetCategory, keyword,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (ticket == generation) {
                    results = null
                    RunLog.warn(
                        "search",
                        "搜索失败（${targetSource.label} · ${targetCategory.label}）：$keyword",
                        error,
                    )
                    searchError = if (error is NotConnectedException) {
                        error.message
                            ?: t("%@搜索暂未接通", t(targetSource.label))
                    } else {
                        userFacingMessage(error, t("搜索失败，请稍后重试"))
                    }
                    searching = false
                }
                return@launch
            }.also { fetched ->
                if (ticket == generation) {
                    RunLog.info(
                        "search",
                        "搜索完成（${targetSource.label} · ${targetCategory.label}）：$keyword，" +
                            "单曲 ${fetched.tracks.size} / 歌手 ${fetched.artists.size} / " +
                            "专辑 ${fetched.albums.size} / 歌单 ${fetched.playlists.size}",
                    )
                    results = fetched
                    if (!fetched.isEmptyFor(targetCategory)) {
                        cache[cacheKey] = fetched
                    }
                    searching = false
                }
            }
        }
    }

    // 打字防抖自动搜 (iOS 400ms): typing searches without needing
    // the keyboard search key; blank clears, unchanged keyword
    // (manual search just ran) does not re-fire.
    LaunchedEffect(query) {
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            if (searchedKeyword != null) {
                generation += 1
                searching = false
                results = null
                searchError = null
                searchedKeyword = null
            }
            return@LaunchedEffect
        }
        delay(400L)
        if (query.trim() == keyword && searchedKeyword != keyword) {
            runSearch()
        }
    }

    fun openArtist(artist: SearchArtist) {
        val ticket = ++artistGeneration
        artistView = artist
        artistTracks = emptyList()
        artistError = null
        artistLoading = true
        val artistPlatform = artist.platform
        RunLog.info(
            "search",
            "歌手歌曲加载开始（${artistPlatform.displayName}）：${artist.name}",
        )
        scope.launch {
            catching {
                fetchArtistTracks(env, neteaseWeb, artistPlatform, artist)
            }
                .onSuccess { tracks ->
                    if (ticket != artistGeneration) return@onSuccess
                    RunLog.info(
                        "search",
                        "歌手歌曲加载完成（${artistPlatform.displayName}）：${artist.name}，" +
                            "${tracks.size} 首",
                    )
                    artistTracks = tracks
                }
                .onFailure { error ->
                    if (ticket != artistGeneration) return@onFailure
                    RunLog.warn(
                        "search",
                        "歌手歌曲加载失败（${artistPlatform.displayName}）：${artist.name}",
                        error,
                    )
                    artistError = userFacingMessage(error, t("搜索失败，请稍后重试"))
                }
            if (ticket == artistGeneration) artistLoading = false
        }
    }

    PinelyBackHandler(enabled = artistView != null) {
        artistView = null
        artistGeneration += 1
        artistLoading = false
    }
    // 歌手主页横屏封面流：点居中封面播该曲，底栏/迷你条删。
    artistView?.let { artist ->
        if (LandscapeTrackCoverFlow(
                artist.name, artistTracks, env.play,
                onBack = {
                    artistView = null
                    artistGeneration += 1
                    artistLoading = false
                },
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
        ) return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SubPageHeader(title = t("搜索"), onBack = onBack)
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 18.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PinelyIcon(
                glyph = PinelyGlyph.Search,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 18.dp,
            )
            Spacer(Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = t("搜索歌曲、歌手、专辑、歌单"),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            query = ""
                            generation += 1
                            artistGeneration += 1
                            searching = false
                            results = null
                            searchError = null
                            searchedKeyword = null
                            artistView = null
                            artistLoading = false
                        }
                        .padding(4.dp),
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Close,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 15.dp,
                    )
                }
            }
        }
        // 未输入搜索词时不显示平台选择条和分类条（iOS 2026-12-28）：
        // 空搜索页只留搜索框和提示；platform/category 状态保留，
        // 输入后两条带着原选择重新出现。
        if (query.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            // 平台分段选择：选中白胶囊。切平台立刻用当前关键词重搜，
            // 不再清空成空屏让用户误判搜索坏了。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(4.dp),
            ) {
                SearchSource.entries.forEach { item ->
                    val isSelected = item == source
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    Color.Transparent
                                },
                            )
                            .clickable {
                                if (item != source) {
                                    sourceName = item.name
                                    runSearch(targetSource = item)
                                }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = t(item.label),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // 分类分段：综合/单曲/歌手/专辑/歌单（iOS 五档），紧凑一号。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(4.dp),
            ) {
                SearchCategory.entries.forEach { item ->
                    val isSelected = item == category
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    Color.Transparent
                                },
                            )
                            .clickable {
                                if (item != category) {
                                    category = item
                                    runSearch(targetCategory = item)
                                }
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = t(item.label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        val currentArtist = artistView
        val currentResults = results
        when {
            currentArtist != null -> {
                // 歌手主页样式与播放页入口统一：大头像居中+名字+首数。
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .padding(start = 8.dp, top = 10.dp)
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                artistView = null
                                artistGeneration += 1
                                artistLoading = false
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.ChevronLeft,
                            color = MaterialTheme.colorScheme.onSurface,
                            size = 16.dp,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AvatarImage(url = currentArtist.avatarUrl, size = 100.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = currentArtist.name,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (artistTracks.isNotEmpty()) {
                            Text(
                                text = t("%lld 首歌曲", artistTracks.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = t("播放热门"),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.background,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.onSurface)
                                    .clickable { env.play(artistTracks, 0) }
                                    .padding(horizontal = 18.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                when {
                    artistLoading -> CenterLoading()
                    artistError != null -> LoadErrorHint(
                        text = artistError ?: t("搜索失败，请稍后重试"),
                        onRetry = { openArtist(currentArtist) },
                    )
                    artistTracks.isEmpty() -> EmptyHint(t("没有找到相关结果"))
                    else -> LazyColumn(state = artistListState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(
                            if (landscape) artistTracks.chunked(2)
                            else artistTracks.chunked(1),
                            key = { rowIndex, row ->
                                "artist-row-$rowIndex-" +
                                    row.joinToString("-") { it.key }
                            },
                        ) { rowIndex, row ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                row.forEachIndexed { colIndex, track ->
                                    Box(modifier = Modifier.weight(1f)) {
                                        TrackRow(
                                            track = track,
                                            isCurrent = env.currentKey == track.key,
                                            isFavorite = track.key in env.favoriteKeys,
                                            loading = env.loadingKey == track.key,
                                            onClick = {
                                                env.play(
                                                    artistTracks,
                                                    rowIndex * (if (landscape) 2 else 1) + colIndex,
                                                )
                                            },
                                            onFavorite = { env.toggleFavorite(track) },
                                        )
                                    }
                                }
                                if (landscape && row.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                        item { Spacer(Modifier.height(bottomBarSpace())) }
                    }
                }
            }
            searching -> CenterLoading()
            searchError != null -> LoadErrorHint(
                text = searchError ?: t("搜索失败，请稍后重试"),
                onRetry = { runSearch() },
            )
            currentResults != null &&
                !currentResults.isEmptyFor(category) -> {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    when (category) {
                        SearchCategory.ALL -> {
                            if (currentResults.tracks.isNotEmpty()) {
                                item {
                                    SearchSectionHeader(t("单曲")) {
                                        category = SearchCategory.SONGS
                                        runSearch(targetCategory = SearchCategory.SONGS)
                                    }
                                }
                                itemsIndexed(
                                    currentResults.tracks.take(6)
                                        .chunked(if (landscape) 2 else 1),
                                    key = { rowIndex, row ->
                                        "search-row-$rowIndex-" +
                                            row.joinToString("-") { it.key }
                                    },
                                ) { rowIndex, row ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        row.forEachIndexed { colIndex, track ->
                                            Box(modifier = Modifier.weight(1f)) {
                                                TrackRow(
                                                    track = track,
                                                    isCurrent = env.currentKey == track.key,
                                                    isFavorite = track.key in env.favoriteKeys,
                                                    loading = env.loadingKey == track.key,
                                                    onClick = { env.playFromSearch(track) },
                                                    onFavorite = {
                                                        env.toggleFavorite(track)
                                                    },
                                                )
                                            }
                                        }
                                        if (landscape && row.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                            if (currentResults.artists.isNotEmpty()) {
                                item {
                                    SearchSectionHeader(t("歌手")) {
                                        category = SearchCategory.ARTISTS
                                        runSearch(targetCategory = SearchCategory.ARTISTS)
                                    }
                                }
                                item {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        itemsIndexed(
                                            currentResults.artists.take(8),
                                            key = { index, artist ->
                                                "artist-$index-${artist.id}"
                                            },
                                        ) { _, artist ->
                                            SearchArtistCard(
                                                artist = artist,
                                                modifier = Modifier.width(if (landscape) 112.dp else 84.dp),
                                                onClick = { openArtist(artist) },
                                            )
                                        }
                                    }
                                }
                            }
                            if (currentResults.albums.isNotEmpty()) {
                                item {
                                    SearchSectionHeader(t("专辑")) {
                                        category = SearchCategory.ALBUMS
                                        runSearch(targetCategory = SearchCategory.ALBUMS)
                                    }
                                }
                                item {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        itemsIndexed(
                                            currentResults.albums.take(8),
                                            key = { index, album ->
                                                "album-$index-" +
                                                    "${album.platform}-${album.id}"
                                            },
                                        ) { _, album ->
                                            CompactPlaylistCard(
                                                playlist = album,
                                                modifier = Modifier.width(if (landscape) 168.dp else 128.dp),
                                                showTrackCount = true,
                                                subtitle = album.description,
                                                onClick = { env.openPlaylist(album) },
                                            )
                                        }
                                    }
                                }
                            }
                            if (currentResults.playlists.isNotEmpty()) {
                                item {
                                    SearchSectionHeader(t("歌单")) {
                                        category = SearchCategory.PLAYLISTS
                                        runSearch(targetCategory = SearchCategory.PLAYLISTS)
                                    }
                                }
                                item {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        itemsIndexed(
                                            currentResults.playlists.take(8),
                                            key = { index, playlist ->
                                                "playlist-$index-" +
                                                    "${playlist.platform}-" +
                                                    playlist.id
                                            },
                                        ) { _, playlist ->
                                            CompactPlaylistCard(
                                                playlist = playlist,
                                                modifier = Modifier.width(if (landscape) 168.dp else 128.dp),
                                                showTrackCount = true,
                                                onClick = { env.openPlaylist(playlist) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        SearchCategory.SONGS -> {
                            item {
                                Text(
                                    text = t("%lld 首", currentResults.tracks.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(
                                        start = 20.dp, top = 14.dp, bottom = 6.dp,
                                    ),
                                )
                            }
                            itemsIndexed(
                                currentResults.tracks.chunked(if (landscape) 2 else 1),
                                key = { rowIndex, row ->
                                    "search-row-$rowIndex-" +
                                        row.joinToString("-") { it.key }
                                },
                            ) { rowIndex, row ->
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    row.forEachIndexed { colIndex, track ->
                                        Box(modifier = Modifier.weight(1f)) {
                                            TrackRow(
                                                track = track,
                                                isCurrent = env.currentKey == track.key,
                                                isFavorite = track.key in env.favoriteKeys,
                                                loading = env.loadingKey == track.key,
                                                onClick = { env.playFromSearch(track) },
                                                onFavorite = { env.toggleFavorite(track) },
                                            )
                                        }
                                    }
                                    if (landscape && row.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        SearchCategory.ARTISTS -> {
                            item { Spacer(Modifier.height(10.dp)) }
                            itemsIndexed(
                                currentResults.artists.chunked(if (landscape) 6 else 3),
                                key = { index, _ -> "artists-row-$index" },
                            ) { _, rowArtists ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    rowArtists.forEach { artist ->
                                        SearchArtistCard(
                                            artist = artist,
                                            modifier = Modifier.weight(1f),
                                            onClick = { openArtist(artist) },
                                        )
                                    }
                                    for (i in rowArtists.size until if (landscape) 6 else 3) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        SearchCategory.ALBUMS, SearchCategory.PLAYLISTS -> {
                            val covers = if (category == SearchCategory.ALBUMS) {
                                currentResults.albums
                            } else {
                                currentResults.playlists
                            }
                            item { Spacer(Modifier.height(10.dp)) }
                            itemsIndexed(
                                covers.chunked(if (landscape) 6 else 3),
                                key = { index, _ -> "covers-row-$index" },
                            ) { _, rowCovers ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    rowCovers.forEach { cover ->
                                        CompactPlaylistCard(
                                            playlist = cover,
                                            modifier = Modifier.weight(1f),
                                            showTrackCount = true,
                                            subtitle = if (
                                                category == SearchCategory.ALBUMS
                                            ) {
                                                cover.description
                                            } else {
                                                null
                                            },
                                            onClick = { env.openPlaylist(cover) },
                                        )
                                    }
                                    for (i in rowCovers.size until if (landscape) 6 else 3) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(bottomBarSpace())) }
                }
            }
            searchedKeyword != null -> EmptyHint(t("没有找到相关结果"))
            else -> Column {
                EmptyHint(t("探索海量华语流行与经典音乐"))
                Text(
                    text = t("输入歌曲名称、歌手名或歌单关键字开始搜索"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 我的
// ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MineScreen(
    env: PinelyEnv,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    // iOS AccountSwitcherHeader: display account is the persisted
    // selected platform's active account, falling back to the common
    // platform, then any active account. Expanded rows list every
    // signed-in account in NetEase / QQ / Soda order.
    val allAccountSlots = remember(env.accountSlots) {
        env.accountSlots.sortedBy { it.platform.ordinal }
    }
    val activeSlot = env.store.selectedAccountPlatform?.let { selected ->
        allAccountSlots.firstOrNull { it.platform == selected && it.active }
    } ?: allAccountSlots.firstOrNull {
        it.platform == env.commonPlatform && it.active
    } ?: allAccountSlots.firstOrNull { it.active }
    var accountsExpanded by remember { mutableStateOf(false) }
    // 展开账号行长按编辑（头像+昵称，只存本机，三平台都行，
    // 与平台账号页长按同一套保存逻辑）。
    var editingSlot by remember { mutableStateOf<AccountSlot?>(null) }
    val favoritesCount = env.favoriteKeys.size
    val recent = remember(env.currentKey) { env.store.recentPlays() }
    val nickname = activeSlot?.displayName ?: env.profile?.nickname
    val avatarUrl = activeSlot?.customAvatarUri ?: activeSlot?.avatarUrl ?: env.profile?.avatarUrl
    // Membership badges keyed "PLATFORM:id" for the header and every
    // expanded row (iOS: badge follows each account, gated by
    // 设置 → 显示会员标识）. Only each platform's *active* account can
    // be queried (NetEase vip/info, QQ vip_login_base, Soda profile);
    // a non-active same-platform account shows no badge rather than a
    // fabricated level.
    fun badgeKey(slot: AccountSlot) = "${slot.platform.name}:${slot.id}"
    var memberships by remember(env.accountSlots, env.profile?.userId) {
        mutableStateOf<Map<String, MembershipBadgeInfo>>(
            buildMap {
                allAccountSlots.filter { it.active }.forEach { slot ->
                    val badge = when (slot.platform) {
                        MusicPlatform.QQ ->
                            (env.clients[MusicPlatform.QQ] as? QQPlatformClientImpl)
                                ?.membership()?.let { qq ->
                                    MembershipBadgeInfo(
                                        when (qq.kind) {
                                            QQMembership.SVIP ->
                                                MembershipKind.QQ_SVIP
                                            QQMembership.LUXURY_GREEN_DIAMOND ->
                                                MembershipKind.QQ_LUXURY_GREEN_DIAMOND
                                            QQMembership.GREEN_DIAMOND ->
                                                MembershipKind.QQ_GREEN_DIAMOND
                                        },
                                        qq.level,
                                    )
                                }
                        MusicPlatform.SODA -> null
                        MusicPlatform.NETEASE ->
                            if (env.profile?.userId?.toString() == slot.id) {
                                MembershipBadgeInfo.netease(
                                    env.profile?.vipType ?: 0L,
                                )
                            } else {
                                null
                            }
                    }
                    if (badge != null) put(badgeKey(slot), badge)
                }
            },
        )
    }
    LaunchedEffect(env.accountSlots, env.profile?.userId) {
        val fetched = memberships.toMutableMap()
        allAccountSlots.filter { it.active }.forEach { slot ->
            val key = badgeKey(slot)
            when (slot.platform) {
                MusicPlatform.QQ -> {
                    if (key !in fetched) {
                        val qq = env.clients[MusicPlatform.QQ]
                            as? QQPlatformClientImpl
                        catching { qq?.refreshProfile() }
                            .getOrNull()?.membership?.let { info ->
                                fetched[key] = MembershipBadgeInfo(
                                    when (info.kind) {
                                        QQMembership.SVIP ->
                                            MembershipKind.QQ_SVIP
                                        QQMembership.LUXURY_GREEN_DIAMOND ->
                                            MembershipKind.QQ_LUXURY_GREEN_DIAMOND
                                        QQMembership.GREEN_DIAMOND ->
                                            MembershipKind.QQ_GREEN_DIAMOND
                                    },
                                    info.level,
                                )
                            }
                    }
                }
                MusicPlatform.SODA -> {
                    val soda = env.clients[MusicPlatform.SODA]
                        as? SodaPlatformClientImpl
                    catching { soda?.accountProfile() }
                        .getOrNull()?.let { profile ->
                            if (profile.isVip ||
                                (profile.vipLevel ?: 0) > 0
                            ) {
                                fetched[key] = MembershipBadgeInfo(
                                    MembershipKind.SODA_VIP,
                                    profile.vipLevel,
                                )
                            }
                        }
                }
                MusicPlatform.NETEASE -> {
                    if (env.profile?.userId?.toString() == slot.id) {
                        env.repository.vipMembership()?.let {
                            fetched[key] = it
                        }
                    }
                }
            }
        }
        if (fetched != memberships) memberships = fetched
    }
    // 我的歌单 (bottom section): local playlists always first, then
    // every signed-in account's playlists across all three platforms
    // (each fetched with its own credentials, active accounts never
    // switched). No platform suffix in the title.
    val mineContext = LocalContext.current
    val localPlaylistStore = remember {
        LibraryData.localPlaylists(mineContext)
    }
    val localPlaylists by localPlaylistStore.playlists.collectAsState()
    var allAccountPlaylists by remember {
        mutableStateOf<List<Playlist>>(emptyList())
    }
    var allAccountPlaylistsLoading by remember { mutableStateOf(true) }
    LaunchedEffect(env.accountSlots) {
        allAccountPlaylistsLoading = true
        allAccountPlaylists = catching {
            MyPlaylists.loadAllAccounts(mineContext, env.clients)
        }.onFailure { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            RunLog.warn("my-playlists", "我的页全部账号歌单加载失败", error)
        }.getOrDefault(emptyList())
        allAccountPlaylistsLoading = false
    }

    // 我的页横屏直接变封面流（iOS IOSLibraryView.showsCoverFlow）：
    // 横屏 + 设置「横屏封面流」开 + 有歌单（本地置顶 + 全部已登录
    // 账号，与下方列表同一份数据）就整页换成封面墙，底栏/迷你条
    // 整排隐藏；转回竖屏、开关关掉、没歌单都回原列表。点居中
    // 封面打开歌单（本地进本地歌单页），打开后底栏恢复。
    // Edit dialog composed before the landscape cover-flow return
    // below, so rotating with it open does not make it vanish.
    editingSlot?.let { slot ->
        MineAccountEditDialog(
            slot = slot,
            onDismiss = { editingSlot = null },
            onSave = { nickname, avatarPath, clearAvatar ->
                // 本机编辑同时写凭据侧 store 和 UI slot 列表，
                // 与平台账号页长按编辑完全一致，免得两边漂移。
                val customAvatarUri =
                    if (clearAvatar) null
                    else avatarPath ?: slot.customAvatarUri
                when (slot.platform) {
                    MusicPlatform.QQ ->
                        (env.clients[MusicPlatform.QQ]
                            as? QQPlatformClientImpl)
                            ?.setCustomProfile(
                                slot.id, nickname, customAvatarUri,
                            )
                    MusicPlatform.SODA ->
                        (env.clients[MusicPlatform.SODA]
                            as? SodaPlatformClientImpl)
                            ?.sessionStore?.setCustomProfile(
                                slot.id, nickname, customAvatarUri,
                            )
                    MusicPlatform.NETEASE ->
                        NeteaseAccountStore(mineContext)
                            .setCustomProfile(
                                slot.id, nickname, customAvatarUri,
                            )
                }
                if (clearAvatar) {
                    // editAccountProfile 清不掉头像（null=保留），
                    // 直接 upsert。
                    val current = env.store.accountSlots(slot.platform)
                        .firstOrNull { it.id == slot.id } ?: slot
                    env.store.upsertAccountSlot(
                        current.copy(
                            customNickname = nickname,
                            customAvatarUri = null,
                        ),
                    )
                } else {
                    env.store.editAccountProfile(
                        id = slot.id,
                        platform = slot.platform,
                        nickname = nickname,
                        avatarUri = avatarPath,
                    )
                }
                editingSlot = null
                env.accountsChanged()
            },
            message = env.message,
        )
    }

    DisposableEffect(Unit) {
        onDispose { onCoverFlowActiveChanged(false) }
    }
    if (isLandscape() && env.settings.coverFlowEnabled) {
        val coverFlowItems = buildList {
            localPlaylists.forEach { local ->
                add(
                    LibCoverFlowItem(
                        id = "mine-local:${local.id}",
                        title = local.name,
                        subtitle = t("%lld 首", local.trackCount),
                        coverUrl = local.tracks.firstOrNull()?.coverUrl,
                        platform = null,
                        badge = t("本地歌单"),
                        onOpen = { env.openSubPage(SubPage.LocalPlaylists) },
                        coverData = local.coverData,
                    ),
                )
            }
            allAccountPlaylists.forEach { playlist ->
                add(
                    LibCoverFlowItem(
                        id = "mine-${playlist.platform.name}:" +
                            "${playlist.ownerAccountId ?: "-"}:${playlist.id}",
                        title = playlist.name,
                        subtitle = t("%lld 首", playlist.trackCount),
                        coverUrl = playlist.coverUrl,
                        platform = playlist.platform,
                        badge = null,
                        onOpen = { env.openPlaylist(playlist) },
                        // 自有我喜欢/抖音收藏套本机封面; 收藏的
                        // 歌单 ownPlaylist=false, 同名也不套。
                        likedCoverKey = LibLikedCoverStore.coverKeyFor(
                            playlist,
                            ownPlaylist = playlist.ownPlaylist,
                        ),
                    ),
                )
            }
        }.distinctBy { it.id }
        if (coverFlowItems.isNotEmpty()) {
            SideEffect { onCoverFlowActiveChanged(true) }
            LibCoverFlowPage(
                items = coverFlowItems,
                onBack = null,
                title = t("我的"),
            )
            return
        }
    }
    SideEffect { onCoverFlowActiveChanged(false) }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            // 设置齿轮必须在右上角（截图位置），在大标题上方。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .shadow(elevation = if (LocalCustomBackground.current != null) 0.dp else 6.dp, shape = CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                        .border(
                            width = 0.7.dp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                            shape = CircleShape,
                        )
                        .clickable(onClick = env.openSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Gear,
                        color = MaterialTheme.colorScheme.onSurface,
                        size = 19.dp,
                    )
                }
            }
            LargeTitleHeader(title = t("我的"))
        }
        item {
            Spacer(Modifier.height(10.dp))
            // 账号大卡 (iOS AccountSwitcherHeader): 点卡展开全部
            // 已登录账号 (头像+昵称+徽章+右侧平台名), 点行切换并
            // 收起, 末行蓝色「添加账号」进平台账号页; 再点卡头
            // 收起, 箭头在昵称/徽章后旋转。未登录保持登录入口。
            GroupedCard {
                Column(
                    modifier = Modifier.animateContentSize(
                        animationSpec = tween(250),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (nickname != null &&
                                    allAccountSlots.isNotEmpty()
                                ) {
                                    accountsExpanded = !accountsExpanded
                                } else {
                                    env.openAccounts()
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeSlot != null) {
                            AccountAvatar(slot = activeSlot, sizeDp = 52)
                        } else {
                            AvatarImage(url = avatarUrl, size = 52.dp)
                        }
                        Spacer(Modifier.width(14.dp))
                        if (nickname != null) {
                            // 昵称独占一整行、徽章挪到昵称下方：
                            // 原来昵称(weight, fill=false) 与尾部
                            // Spacer(weight) 平分剩余宽度，右边明明
                            // 空一大片昵称先被截成省略号；就算把
                            // 剩余全给昵称，长昵称加徽章同行也放不
                            // 下。两行后昵称拿到头像右侧全部宽度，
                            // 只有长到整行都放不下才省略。
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = nickname,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme
                                        .onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val badge = activeSlot?.let {
                                    memberships[badgeKey(it)]
                                }
                                if (badge != null &&
                                    env.settings.showMembershipBadge
                                ) {
                                    Spacer(Modifier.height(4.dp))
                                    MembershipBadge(info = badge)
                                }
                            }
                            if (allAccountSlots.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                PinelyIcon(
                                    glyph = PinelyGlyph.ChevronDown,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    size = 14.dp,
                                    modifier = Modifier.rotate(
                                        if (accountsExpanded) 180f else 0f,
                                    ),
                                )
                            }
                        } else {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = t("登录音乐账号"),
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme
                                        .onSurface,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = t(
                                        "网易云 / QQ音乐 / 汽水音乐扫码登录",
                                    ),
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (accountsExpanded && nickname != null) {
                        allAccountSlots.forEach { slot ->
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 80.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme
                                    .outlineVariant,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {
                                            // 切失败不收起，留在
                                            // 展开行能马上重选。
                                            if (env.selectAccount(slot)) {
                                                accountsExpanded = false
                                            }
                                        },
                                        onLongClick = {
                                            editingSlot = slot
                                        },
                                    )
                                    .padding(
                                        horizontal = 14.dp,
                                        vertical = 8.dp,
                                    ),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                            ) {
                                AccountAvatar(slot = slot, sizeDp = 40)
                                Spacer(Modifier.width(12.dp))
                                // 同卡头：昵称整行、徽章在昵称下方，
                                // 不再与尾部 Spacer 平分宽度被截断；
                                // 当前标记与平台名仍靠右。
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = slot.displayName,
                                        fontSize = 15.5.sp,
                                        color = MaterialTheme
                                            .colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow =
                                            TextOverflow.Ellipsis,
                                    )
                                    val badge =
                                        memberships[badgeKey(slot)]
                                    if (badge != null &&
                                        env.settings.showMembershipBadge
                                    ) {
                                        Spacer(Modifier.height(3.dp))
                                        MembershipBadge(info = badge)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                // 当前标记照平台账号页口径：
                                // slot.active = 该平台当前账号。
                                // 黑白随深浅，不占蓝色例外。
                                if (slot.active) {
                                    PinelyIcon(
                                        glyph = PinelyGlyph.Check,
                                        color = MaterialTheme
                                            .colorScheme.onSurface,
                                        size = 15.dp,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = t("当前"),
                                        fontSize = 13.sp,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = t(slot.platform.displayName),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 66.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme
                                .outlineVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = env.openAccounts)
                                .padding(
                                    horizontal = 14.dp, vertical = 10.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(40.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(
                                            PinelyColors.SpecifiedBlue,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    PinelyIcon(
                                        glyph = PinelyGlyph.Plus,
                                        color = Color.White,
                                        size = 15.dp,
                                        cutout = PinelyColors
                                            .SpecifiedBlue,
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = t("添加账号"),
                                fontSize = 15.5.sp,
                                color = PinelyColors.SpecifiedBlue,
                            )
                        }
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            // 资料库 / 已下载：白卡蓝图标（蓝色例外）。
            GroupedCard {
                MenuRow(
                    glyph = PinelyGlyph.Layers,
                    glyphColor = PinelyColors.SpecifiedBlue,
                    title = t("资料库"),
                    onClick = {
                        env.openSubPage(SubPage.Library)
                    },
                )
                MenuRow(
                    glyph = PinelyGlyph.DownloadCircle,
                    glyphColor = PinelyColors.SpecifiedBlue,
                    title = t("已下载"),
                    showDivider = false,
                    onClick = {
                        env.openSubPage(SubPage.Downloaded)
                    },
                )
            }
        }
        item {
            Text(
                text = t("我的音乐"),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 6.dp),
            )
            GroupedCard {
                MenuRow(
                    glyph = PinelyGlyph.Heart,
                    glyphColor = PinelyColors.FavoriteRed,
                    title = t("我喜欢的音乐"),
                    titleColor = PinelyColors.FavoriteRed,
                    subtitle = if (favoritesCount > 0) t("%lld 首", favoritesCount) else null,
                    onClick = {
                        env.openTrackList(
                            TrackListRoute("我喜欢的音乐", TrackListKind.Favorites),
                        )
                    },
                )
                MenuRow(
                    glyph = PinelyGlyph.Weave,
                    title = t("我的歌单"),
                    onClick = {
                        env.openSubPage(SubPage.LocalPlaylists)
                    },
                )
                MenuRow(
                    glyph = PinelyGlyph.Calendar,
                    title = t("每日推荐"),
                    onClick = {
                        if (env.loggedIn) {
                            env.openTrackList(
                                TrackListRoute("每日推荐", TrackListKind.Daily),
                            )
                        } else {
                            env.login()
                        }
                    },
                )
                MenuRow(
                    glyph = PinelyGlyph.Clock,
                    title = t("最近播放"),
                    subtitle = if (recent.isNotEmpty()) t("%lld 首", recent.size) else null,
                    onClick = { env.openSubPage(SubPage.Recent) },
                )
                MenuRow(
                    glyph = PinelyGlyph.Star,
                    title = t("我的收藏"),
                    showDivider = false,
                    onClick = { env.openSubPage(SubPage.CrossPlatform) },
                )
            }
        }
        item { CompactSectionHeader(title = t("我的歌单")) }
        // Local playlists always on top.
        itemsIndexed(
            localPlaylists,
            key = { index, local -> "mine-local-$index-${local.id}" },
        ) { _, local ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { env.openSubPage(SubPage.LocalPlaylists) }
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 本地歌单自带封面优先, 没有才用首曲封面 (与
                // 资料库/我的歌单行同一组件, 改封面全处同步)。
                LibLikedCoverArtwork(
                    likedCoverKey = null,
                    fallbackUrl = local.tracks.firstOrNull()?.coverUrl,
                    modifier = Modifier.size(42.dp),
                    cornerRadius = 9.dp,
                    shadowElevation = 3.dp,
                    coverData = local.coverData,
                )
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = local.name,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = t("%lld 首", local.trackCount) +
                            " · " + t("本地歌单"),
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PinelyIcon(
                    glyph = PinelyGlyph.ChevronRight,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    size = 14.dp,
                )
            }
        }
        if (allAccountPlaylists.isEmpty()) {
            if (localPlaylists.isEmpty()) {
                item {
                    when {
                        allAccountPlaylistsLoading -> CenterLoading()
                        else -> EmptyHint(t("这个账号下还没有歌单"))
                    }
                }
            }
        } else {
            itemsIndexed(
                allAccountPlaylists,
                key = { index, playlist ->
                    "mine-$index-${playlist.platform}-${playlist.id}"
                },
            ) { _, playlist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { env.openPlaylist(playlist) }
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 列表行只同步显示本机封面, 不挂长按编辑。
                    LibLikedCoverArtwork(
                        likedCoverKey = LibLikedCoverStore.coverKeyFor(
                            playlist,
                            ownPlaylist = playlist.ownPlaylist,
                        ),
                        fallbackUrl = playlist.coverUrl,
                        modifier = Modifier.size(42.dp),
                        cornerRadius = 9.dp,
                        shadowElevation = 3.dp,
                    )
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playlist.name,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = t("%lld 首 · 播放 %@", playlist.trackCount, formatPlayCount(playlist.playCount)),
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    PinelyIcon(
                        glyph = PinelyGlyph.ChevronRight,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        size = 14.dp,
                    )
                }
            }
        }
        item { Spacer(Modifier.height(bottomBarSpace())) }
    }
}

// ---------------------------------------------------------------------------
// 曲目列表页（收藏 / 每日推荐 / 最近播放 / 跨平台收藏）
// ---------------------------------------------------------------------------

@Composable
private fun TrackListScreen(
    env: PinelyEnv,
    route: TrackListRoute,
    onBack: () -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    // 我喜欢的音乐 is the three-platform liked-playlist page (iOS
    // LikedSongsView), not the device-local favorites list — a signed-in
    // account with no local hearts yet must still see its platform list.
    if (route.kind == TrackListKind.Favorites) {
        LikedSongsPage(
            store = env.store,
            onBack = onBack,
            play = env.play,
            message = env.message,
            onCoverFlowActiveChanged = onCoverFlowActiveChanged,
        )
        return
    }
    val favorites = remember(env.favoriteKeys) { env.store.favorites() }
    val recent = remember(env.currentKey) { env.store.recentPlays() }
    val tracks = when (route.kind) {
        TrackListKind.Favorites, TrackListKind.CrossPlatform -> favorites
        TrackListKind.Daily -> env.dailyTracks
        TrackListKind.Recent -> recent
    }
    // 每日推荐/跨平台收藏横屏封面流（最近播放不在名单里）。
    if (route.kind != TrackListKind.Recent &&
        LandscapeTrackCoverFlow(
            t(route.title), tracks, env.play, onBack,
            onCoverFlowActiveChanged,
        )
    ) return
    Column(modifier = Modifier.fillMaxSize()) {
        SubPageHeader(title = t(route.title), onBack = onBack)
        if (tracks.isEmpty()) {
            EmptyHint(
                when (route.kind) {
                    TrackListKind.Favorites -> t("还没有收藏，点歌曲右边的爱心收藏")
                    TrackListKind.CrossPlatform -> t("还没有跨平台收藏，各平台喜欢的歌会出现在这里")
                    TrackListKind.Daily -> t("每日推荐还没加载出来，下拉刷新试试")
                    TrackListKind.Recent -> t("还没有播放记录")
                },
            )
            if (route.kind == TrackListKind.Daily) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = t("重新加载"),
                        style = MaterialTheme.typography.labelLarge,
                        color = PinelyColors.SpecifiedBlue,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClick = env.refresh)
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { env.play(tracks, 0) },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.height(44.dp),
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Play,
                        color = MaterialTheme.colorScheme.onPrimary,
                        size = 15.dp,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(t("播放全部"))
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    text = t("%lld 首", tracks.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(tracks, key = { index, track -> "list-$index-${track.key}" }) { index, track ->
                    TrackRow(
                        track = track,
                        isCurrent = env.currentKey == track.key,
                        isFavorite = track.key in env.favoriteKeys,
                        loading = env.loadingKey == track.key,
                        onClick = { env.play(tracks, index) },
                        onFavorite = { env.toggleFavorite(track) },
                    )
                }
                item { Spacer(Modifier.height(bottomBarSpace())) }
            }
        }
    }
}

/**
 * 「我的」展开账号行长按编辑：头像+昵称只存本机。平台账号页的
 * AccountProfileEditDialog 是 private 拿不到，这里照同一形状
 * 在 PinelyApp 内补一份，保存口径与那边一致（见调用处）。
 */
@Composable
private fun MineAccountEditDialog(
    slot: AccountSlot,
    onDismiss: () -> Unit,
    onSave: (nickname: String?, avatarPath: String?, clearAvatar: Boolean) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nickname by remember(slot.id, slot.platform) {
        mutableStateOf(slot.customNickname ?: slot.nickname)
    }
    var pickedAvatarPath by remember(slot.id, slot.platform) {
        mutableStateOf<String?>(null)
    }
    var clearAvatar by remember(slot.id, slot.platform) {
        mutableStateOf(false)
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                catching {
                    val dir = File(context.filesDir, "account-avatars")
                        .apply { mkdirs() }
                    val target = File(
                        dir,
                        "${slot.platform.name}-${slot.id}-" +
                            "${System.currentTimeMillis()}.img",
                    )
                    context.contentResolver.openInputStream(uri)?.use {
                        input ->
                        target.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    } ?: error("unreadable")
                    // Validate it decodes before keeping it.
                    if (BitmapFactory.decodeFile(
                            target.absolutePath,
                        ) == null
                    ) {
                        target.delete()
                        error("undecodable")
                    }
                    target.absolutePath
                }.getOrNull()
            }
            if (path == null) {
                message(t("这张图片读不了，换一张试试"))
            } else {
                pickedAvatarPath = path
                clearAvatar = false
            }
        }
    }

    val previewSlot = slot.copy(
        customAvatarUri = when {
            clearAvatar -> null
            pickedAvatarPath != null -> pickedAvatarPath
            else -> slot.customAvatarUri
        },
    )

    SnowfallAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("编辑资料")) },
        text = {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { picker.launch("image/*") }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountAvatar(slot = previewSlot, sizeDp = 38)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = t("更换头像"),
                        fontSize = 15.5.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (slot.customAvatarUri != null && !clearAvatar) {
                    TextButton(
                        onClick = {
                            clearAvatar = true
                            pickedAvatarPath = null
                        },
                    ) {
                        Text(
                            t("恢复默认头像"),
                            color = PinelyColors.FavoriteRed,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it },
                    singleLine = true,
                    label = { Text(t("昵称")) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = t(
                        "只在本机保存和显示，不会上传到平台；" +
                            "「我的」里的账号同步更新。",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        nickname.trim().takeIf {
                            it.isNotBlank() && it != slot.nickname
                        },
                        pickedAvatarPath,
                        clearAvatar,
                    )
                },
            ) { Text(t("保存")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("取消")) }
        },
    )
}

// ---------------------------------------------------------------------------
// 歌单详情
// ---------------------------------------------------------------------------

@Composable
private fun PlaylistDetailScreen(
    env: PinelyEnv,
    playlist: Playlist,
    onBack: () -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    val context = LocalContext.current
    var tracks by remember(playlist.id, playlist.platform, playlist.ownerAccountId) {
        mutableStateOf<List<Track>>(emptyList())
    }
    var detailName by remember(playlist.id, playlist.ownerAccountId) { mutableStateOf(playlist.name) }
    var detailCover by remember(playlist.id, playlist.ownerAccountId) { mutableStateOf(playlist.coverUrl) }
    var loading by remember(playlist.id, playlist.ownerAccountId) { mutableStateOf(false) }
    var error by remember(playlist.id, playlist.ownerAccountId) { mutableStateOf<String?>(null) }
    var playlistQuery by remember(playlist.id, playlist.ownerAccountId) { mutableStateOf("") }
    // 右上角三点菜单: 下载全部 / 导入到本地歌单 (原播放行两圆钮)。
    var moreOpen by remember(playlist.id, playlist.platform, playlist.ownerAccountId) {
        mutableStateOf(false)
    }
    // 批量添加到歌单多选: long-press a track or tap 多选 to enter;
    // the target is always a local playlist, never a platform one.
    var selecting by remember(playlist.id, playlist.platform, playlist.ownerAccountId) {
        mutableStateOf(false)
    }
    var selectedKeys by remember(playlist.id, playlist.platform, playlist.ownerAccountId) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var pickerOpen by remember(playlist.id, playlist.platform, playlist.ownerAccountId) {
        mutableStateOf(false)
    }
    PinelyBackHandler(enabled = selecting) {
        selecting = false
        selectedKeys = emptySet()
    }
    fun toggleSelected(occurrenceId: String) {
        selectedKeys = if (occurrenceId in selectedKeys) {
            selectedKeys - occurrenceId
        } else {
            selectedKeys + occurrenceId
        }
    }
    fun finishBatchAdd(targetName: String, added: Int, picked: Int) {
        val skipped = picked - added
        env.message(
            if (skipped > 0) {
                "已添加 $added 首到本地歌单「$targetName」" +
                    "（$skipped 首已在歌单里或无法添加）"
            } else {
                "已添加 $added 首到本地歌单「$targetName」"
            },
        )
        pickerOpen = false
        selecting = false
        selectedKeys = emptySet()
    }
    // 歌单/专辑内搜索：原文 + 拼音首字母/全拼（iOS
    // TrackSearchMatcher，「孤独患者」打 gdhz/g/guduhuanzhe）。
    // Selection identity is per occurrence (same song twice in one
    // playlist = two rows), computed on the full list so filtering
    // does not renumber the copies that stay visible.
    val allEntries = remember(tracks) {
        occurrenceRows(tracks) { it.key }
    }
    val shownEntries = if (playlistQuery.isBlank()) {
        allEntries
    } else {
        allEntries.filter { entry ->
            TrackSearchMatcher.matches(
                playlistQuery,
                entry.value.title,
                entry.value.artists,
                entry.value.album,
            )
        }
    }
    val shownTracks = shownEntries.map { it.value }
    // Count/picked only ever count rows that still exist: a reload
    // replacing the track list must not leave phantom selections.
    val effectiveSelectedKeys = selectedKeys.intersect(
        allEntries.map { it.occurrenceId }.toSet(),
    )

    LaunchedEffect(playlist.id, playlist.platform, playlist.ownerAccountId) {
        loading = true
        error = null
        catching {
            when (playlist.platform) {
                MusicPlatform.NETEASE -> {
                    if (playlist.id.startsWith("album:")) {
                        // Search 专辑 ride as "album:<id>" (iOS); the
                        // album page reads /v1/album/<id> like the
                        // player's album page.
                        val albumId = playlist.id.removePrefix("album:")
                            .toLongOrNull()
                            ?: error(t("这个歌单暂时打不开"))
                        val response = NeteaseWebClient(context)
                            .weapi("/v1/album/$albumId")
                        val album = response.optJSONObject("album")
                        detailName = album?.optString("name")
                            ?.takeIf { it.isNotBlank() } ?: detailName
                        detailCover = album?.optString("picUrl")
                            ?.takeIf { it.isNotBlank() } ?: detailCover
                        NeteaseTrackJson.parseArray(
                            response.optJSONArray("songs"),
                        )
                    } else {
                        val id = playlist.id.toLongOrNull()
                            ?: error(t("这个歌单暂时打不开"))
                        val detail = env.repository.playlistDetail(
                            id, playlist.ownerAccountId,
                        )
                        detailName = detail.summary.name
                        detailCover = detail.summary.coverImgUrl ?: detailCover
                        detail.tracks.map { it.toTrack() }
                    }
                }
                MusicPlatform.QQ -> {
                    val qq = env.clients[MusicPlatform.QQ] as? QQPlatformClientImpl
                        ?: error(t("QQ音乐暂未接通"))
                    // Owner named: load with that account's cookie
                    // (same-id playlists must not cross accounts).
                    val detail = playlist.ownerAccountId?.let { owner ->
                        val cookie = qq.store.slots()
                            .firstOrNull { it.id == owner }?.cookie
                            ?: error(t("QQ音乐账号已退出，请重新登录后打开歌单"))
                        qq.playlistDetailFor(playlist.id, cookie)
                    } ?: qq.playlistDetail(playlist.id)
                    detailName = detail.playlist.name
                    detailCover = detail.playlist.coverUrl ?: detailCover
                    detail.tracks
                }
                MusicPlatform.SODA -> {
                    val soda = env.clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
                        ?: error(t("汽水音乐暂未接通"))
                    val ownerCookie = playlist.ownerAccountId?.let { owner ->
                        soda.sessionStore.accounts()
                            .firstOrNull { it.id == owner }?.cookie
                            ?: error(t("汽水音乐账号已退出，请重新登录后打开歌单"))
                    }
                    val (summary, sodaTracks) =
                        soda.playlistDetail(playlist, ownerCookie)
                    detailName = summary.name
                    detailCover = summary.coverUrl ?: detailCover
                    sodaTracks
                }
            }
        }.onSuccess { loaded ->
            RunLog.info(
                "playlist",
                "歌单加载成功（${playlist.platform.displayName}）：《$detailName》，" +
                    "${loaded.size} 首",
            )
            tracks = loaded
        }
            .onFailure { failure ->
                RunLog.warn(
                    "playlist",
                    "歌单加载失败（${playlist.platform.displayName}）：《${playlist.name}》" +
                        " id=${playlist.id}",
                    failure,
                )
                error = t("歌单加载失败，请稍后重试")
            }
        loading = false
    }

    // 歌单/专辑里横屏封面流（搜索专辑 album: 也走这里）。
    if (!selecting && playlistQuery.isBlank() &&
        LandscapeTrackCoverFlow(
            detailName, shownTracks, env.play, onBack,
            onCoverFlowActiveChanged,
        )
    ) return
    val likedCoverKey = LibLikedCoverStore.coverKeyFor(
        playlist,
        ownPlaylist = playlist.ownPlaylist,
    ) ?: LibLikedCoverStore.coverKeyFor(
        playlist.copy(name = detailName),
        ownPlaylist = playlist.ownPlaylist,
    )
    val likedCovers by LibLikedCoverStore.covers.collectAsState()
    val detailBackground = rememberCoverTintedBackground(
        base = LocalOpaquePageBackground.current,
        darkTheme = androidx.compose.foundation.isSystemInDarkTheme(),
        coverBytes = likedCoverKey?.let { likedCovers[it] },
        coverUrl = detailCover,
    )
    // 自定义背景时详情页自己画背景图+遮罩盖住底下页面,
    // 不再用封面染色实底把背景图吞掉; 没背景保持染色实底。
    val hasCustomBackground = LocalCustomBackground.current != null
    Box(modifier = Modifier.fillMaxSize()) {
    CustomBackgroundBackdrop(modifier = Modifier.fillMaxSize())
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (hasCustomBackground) Color.Transparent
                else detailBackground,
            )
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        SubPageHeader(
            title = t("歌单"),
            onBack = onBack,
            trailing = {
                Box {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.surface
                                    .copy(alpha = 0.75f),
                            )
                            .border(
                                width = 0.7.dp,
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.08f),
                                shape = CircleShape,
                            )
                            .clickable { moreOpen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.More,
                            color = MaterialTheme.colorScheme.onSurface,
                            size = 18.dp,
                        )
                    }
                    SnowfallDropdownMenu(
                        expanded = moreOpen,
                        onDismissRequest = { moreOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(t("下载全部")) },
                            leadingIcon = {
                                PinelyIcon(
                                    glyph = PinelyGlyph.DownloadCircle,
                                    color = MaterialTheme.colorScheme
                                        .onSurface,
                                    size = 17.dp,
                                )
                            },
                            enabled = tracks.isNotEmpty(),
                            onClick = {
                                moreOpen = false
                                LibraryData.downloads(context)
                                    .enqueueAll(tracks)
                                env.message(t("已加入下载"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(t("导入到本地歌单")) },
                            leadingIcon = {
                                PinelyIcon(
                                    glyph = PinelyGlyph.Plus,
                                    color = MaterialTheme.colorScheme
                                        .onSurface,
                                    size = 16.dp,
                                )
                            },
                            enabled = tracks.isNotEmpty(),
                            onClick = {
                                moreOpen = false
                                val (imported, count) = LibraryData
                                    .localPlaylists(context)
                                    .importAsLocalPlaylist(
                                        name = detailName.ifBlank {
                                            playlist.platform.displayName
                                        },
                                        intro = "从${playlist.platform.displayName}同步导入",
                                        tracks = tracks,
                                    )
                                env.message(
                                    "已导入到本地歌单「${imported.name}」" +
                                        "（$count 首）",
                                )
                            },
                        )
                    }
                }
            },
        )
        Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(12.dp))
                    Box {
                        // 平台歌单详情头: 自有我喜欢/抖音收藏显示
                        // 本机封面且长按可编辑/恢复默认; 公开/搜索/
                        // 推荐/收藏歌单 ownPlaylist=false, key 为
                        // null, 只显示平台封面。入口名与详情返回名
                        // 任一认出即算 (iOS PlatformViews 同款)。
                        LibLikedCoverArtwork(
                            likedCoverKey = likedCoverKey,
                            fallbackUrl = detailCover,
                            modifier = Modifier.size(192.dp),
                            cornerRadius = 16.dp,
                            shadowElevation = 12.dp,
                            editable = likedCoverKey != null,
                            likedPlaceholder = likedCoverKey != null &&
                                likedCoverKey !=
                                LibLikedCoverStore.KEY_DOUYIN,
                            message = env.message,
                        )
                        PlayCountBadge(
                            playCount = playlist.playCount,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp),
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = detailName,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SourceBadge(playlist.platform)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buildString {
                                if (playlist.trackCount > 0) append(t("%lld 首", playlist.trackCount))
                                if (playlist.playCount > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append(t("播放 %@", formatPlayCount(playlist.playCount)))
                                }
                            }.ifBlank { t("%@歌单", t(playlist.platform.displayName)) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    playlist.description?.takeIf { it.isNotBlank() }?.let { description ->
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (tracks.isNotEmpty()) env.play(tracks, 0) },
                            enabled = tracks.isNotEmpty(),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.weight(1f).height(46.dp),
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Play,
                                color = MaterialTheme.colorScheme.onPrimary,
                                size = 15.dp,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(t("播放全部"), style = MaterialTheme.typography.titleSmall)
                        }
                        Spacer(Modifier.width(12.dp))
                        Button(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    if (!env.engine.shuffle) env.engine.toggleShuffle()
                                    env.play(tracks, tracks.indices.random())
                                }
                            },
                            enabled = tracks.isNotEmpty(),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier.weight(1f).height(46.dp),
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Shuffle,
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 17.dp,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(t("随机播放"), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    // 歌单内搜索 (iOS supportsPlaylistSearch).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(50))
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                            )
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.Search,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            size = 16.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (playlistQuery.isEmpty()) {
                                Text(
                                    text = t("搜索歌曲、歌手"),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = playlistQuery,
                                onValueChange = { playlistQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography
                                    .bodyMedium.copy(
                                        color = MaterialTheme.colorScheme
                                            .onSurface,
                                    ),
                                cursorBrush = SolidColor(
                                    MaterialTheme.colorScheme.onSurface,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (playlistQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { playlistQuery = "" }
                                    .padding(4.dp),
                            ) {
                                PinelyIcon(
                                    glyph = PinelyGlyph.Close,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    size = 14.dp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (tracks.isNotEmpty() && !selecting) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { selecting = true }) {
                                Text(
                                    text = t("批量添加"),
                                    color = MaterialTheme.colorScheme
                                        .onSurface,
                                )
                            }
                        }
                    }
                }
            }
            if (loading) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CenterLoading()
                        Text(
                            text = t("正在加载歌单，搜索结果会继续更新…"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
            error?.let { text ->
                item {
                    Column {
                        if (playlist.trackCount > 0 &&
                            tracks.size < playlist.trackCount
                        ) {
                            Text(
                                text = t("歌单未完整加载，搜索结果可能不完整"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 6.dp),
                            )
                        }
                        LoadErrorHint(text = text, onRetry = env.refresh)
                    }
                }
            }
            itemsIndexed(
                shownEntries,
                key = { index, entry ->
                    "detail-$index-${entry.occurrenceId}"
                },
            ) { index, entry ->
                val track = entry.value
                TrackRow(
                    track = track,
                    isCurrent = env.currentKey == track.key,
                    isFavorite = track.key in env.favoriteKeys,
                    loading = env.loadingKey == track.key,
                    selecting = selecting,
                    selected = entry.occurrenceId in effectiveSelectedKeys,
                    onClick = {
                        if (selecting) {
                            toggleSelected(entry.occurrenceId)
                        } else {
                            env.play(shownTracks, index)
                        }
                    },
                    onLongClick = {
                        if (!selecting) {
                            selecting = true
                            selectedKeys = setOf(entry.occurrenceId)
                        }
                    },
                    onFavorite = if (selecting) {
                        null
                    } else {
                        { env.toggleFavorite(track) }
                    },
                )
            }
            item { Spacer(Modifier.height(bottomBarSpace())) }
        }
        if (selecting) {
            val shownKeys = shownEntries.map { it.occurrenceId }.toSet()
            BatchAddSelectionBar(
                selectedCount = effectiveSelectedKeys.size,
                allSelected = shownKeys.isNotEmpty() &&
                    shownKeys.all { it in effectiveSelectedKeys },
                onToggleSelectAll = {
                    selectedKeys = if (
                        shownKeys.isNotEmpty() &&
                        shownKeys.all { it in effectiveSelectedKeys }
                    ) {
                        effectiveSelectedKeys - shownKeys
                    } else {
                        effectiveSelectedKeys + shownKeys
                    }
                },
                onAdd = { pickerOpen = true },
                onDone = {
                    selecting = false
                    selectedKeys = emptySet()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomBarSpace() + 8.dp),
            )
        }
        }
    }
    }
    if (pickerOpen) {
        val playlistStore = LibraryData.localPlaylists(context)
        val localPlaylists by playlistStore.playlists.collectAsState()
        val picked = allEntries
            .filter { it.occurrenceId in effectiveSelectedKeys }
            .map { it.value }
        LocalPlaylistPickerDialog(
            playlists = localPlaylists,
            selectedCount = picked.size,
            onPick = { target ->
                val added = playlistStore.addAll(picked, target.id)
                finishBatchAdd(target.name, added, picked.size)
            },
            onCreateAndPick = { name ->
                val target = playlistStore.create(name)
                val added = playlistStore.addAll(picked, target.id)
                finishBatchAdd(target.name, added, picked.size)
            },
            onDismiss = { pickerOpen = false },
        )
    }
}

// ---------------------------------------------------------------------------
// 第二阶段子页面分发（设置/账号/插件/资料库/货架等独立文件页面）
// ---------------------------------------------------------------------------

@Composable
private fun SubPageContent(
    env: PinelyEnv,
    page: SubPage,
    onBack: () -> Unit,
    onCheckUpdate: () -> Unit,
    onLibraryCoverFlowActiveChanged: (Boolean) -> Unit = {},
    onLibraryPortraitLockChanged: (Boolean) -> Unit = {},
    onDownloadTasksSelectedChanged: (Boolean) -> Unit = {},
    onSettingsChildOpened: () -> Unit = {},
) {
    val context = LocalContext.current
    val appVersionName = remember { currentVersionName(context) }
    when (page) {
        SubPage.Settings -> SettingsPage(
            settings = env.settings,
            store = env.store,
            pluginManager = env.pluginManager,
            versionName = appVersionName,
            onBack = onBack,
            onOpenAccounts = { onSettingsChildOpened(); env.openSubPage(SubPage.Accounts) },
            onOpenPlugins = { onSettingsChildOpened(); env.openSubPage(SubPage.Plugins) },
            onOpenAudioSources = { onSettingsChildOpened(); env.openSubPage(SubPage.AudioSources) },
            onCheckUpdate = onCheckUpdate,
            onCommonPlatformChanged = env.commonPlatformChanged,
            message = env.message,
        )
        SubPage.Accounts -> AccountsPage(
            store = env.store,
            clients = env.clients,
            onBack = onBack,
            onLoginNetease = env.login,
            onAccountsChanged = env.accountsChanged,
            message = env.message,
            pluginManager = env.pluginManager,
            onOpenPlugins = { env.openSubPage(SubPage.Plugins) },
            onSelectAccount = env.selectAccount,
        )
        SubPage.Plugins -> PluginsPage(
            pluginManager = env.pluginManager,
            store = env.store,
            onBack = onBack,
            message = env.message,
            settings = env.settings,
            runtime = env.pluginRuntime,
        )
        SubPage.AudioSources -> AudioSourcesPage(
            store = env.store,
            pluginManager = env.pluginManager,
            onBack = onBack,
            onOpenPlugins = { env.openSubPage(SubPage.Plugins) },
            message = env.message,
        )
        SubPage.Downloaded -> DownloadedPage(
            onBack = onBack, play = env.play, message = env.message,
            onCoverFlowActiveChanged = onLibraryCoverFlowActiveChanged,
            onDownloadTasksSelectedChanged = onDownloadTasksSelectedChanged,
        )
        SubPage.Library -> LibraryPage(
            store = env.store,
            onBack = onBack,
            play = env.play,
            openPlaylist = env.openPlaylist,
            message = env.message,
            onCoverFlowActiveChanged = onLibraryCoverFlowActiveChanged,
            onPortraitLockChanged = onLibraryPortraitLockChanged,
        )
        SubPage.LocalMusic -> LocalMusicPage(
            onBack = onBack, play = env.play, message = env.message,
            onCoverFlowActiveChanged = onLibraryCoverFlowActiveChanged,
        )
        SubPage.Report -> ListeningReportPage(
            clients = env.clients, onBack = onBack, message = env.message,
        )
        SubPage.LocalPlaylists -> LocalPlaylistsPage(
            store = env.store, onBack = onBack, play = env.play, message = env.message,
            openPlatformPlaylist = env.openPlaylist,
            onCoverFlowActiveChanged = onLibraryCoverFlowActiveChanged,
        )
        SubPage.Recent -> RecentPlaysPage(
            store = env.store,
            clients = env.clients,
            onBack = onBack,
            play = env.play,
            message = env.message,
        )
        SubPage.QQBrowse -> QQBrowsePage(
            clients = env.clients,
            onBack = onBack,
            openPlaylist = env.openPlaylist,
            play = env.play,
            message = env.message,
        )
        SubPage.SodaScenes -> SodaScenesPage(
            clients = env.clients,
            onBack = onBack,
            openPlaylist = env.openPlaylist,
            play = env.play,
            message = env.message,
        )
        SubPage.CrossPlatform -> CrossPlatformPage(
            store = env.store,
            clients = env.clients,
            onBack = onBack,
            openPlaylist = env.openPlaylist,
            play = env.play,
            message = env.message,
            onCoverFlowActiveChanged = onLibraryCoverFlowActiveChanged,
        )
    }
}

// ---------------------------------------------------------------------------
// 网易云扫码登录
// ---------------------------------------------------------------------------

@Composable
private fun NeteaseQrLoginDialog(
    repository: NeteaseRepository,
    onDismiss: () -> Unit,
    onAuthenticated: (nickname: String?, avatarUrl: String?) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var session by remember { mutableStateOf<QrLoginSession?>(null) }
    var status by remember { mutableStateOf(t("正在生成登录二维码…")) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(attempt) {
        session = null
        error = null
        status = t("正在生成登录二维码…")
        RunLog.info("login", "网易云扫码登录：开始生成二维码")
        catching { repository.beginQrLogin() }
            .onSuccess {
                RunLog.info("login", "网易云扫码登录：二维码已生成，等待扫码")
                session = it
                status = t("使用网易云音乐 App 扫码登录")
            }
            .onFailure {
                error = humanError(t("二维码生成失败，请稍后重试"), it)
                status = t("二维码生成失败")
            }
    }

    LaunchedEffect(session?.key) {
        val key = session?.key ?: return@LaunchedEffect
        var transientFailures = 0
        var polls = 0
        var lastState: String? = null
        while (true) {
            delay(1_500L)
            polls += 1
            if (polls > 120) {
                RunLog.warn("login", "网易云扫码登录：二维码超时未扫码")
                status = t("二维码已超时，请生成新二维码")
                return@LaunchedEffect
            }
            val result = catching { repository.checkQrLogin(key) }
            if (result.isFailure) {
                transientFailures += 1
                error = if (transientFailures >= 3) {
                    t("网络或网易云风控暂时不可用，请稍后重试")
                } else {
                    humanError(t("登录状态查询失败，正在重试"), result.exceptionOrNull())
                }
                continue
            }
            transientFailures = 0
            val login = result.getOrThrow()
            // Stage transitions only — the poll itself runs every
            // 1.5 s and must not fill the log.
            if (login.state != lastState) {
                when (login.state) {
                    "scanned" -> RunLog.info(
                        "login", "网易云扫码登录：已扫码，等待确认",
                    )
                    "expired" -> RunLog.warn(
                        "login", "网易云扫码登录：二维码已过期",
                    )
                    else -> Unit
                }
                lastState = login.state
            }
            if (login.code == -462L || login.code == -460L) {
                RunLog.logThrottled(
                    RunLog.Level.WARN,
                    "login",
                    "netease-qr-verify",
                    "网易云扫码登录被风控拦截，要求完成验证（code=${login.code}）",
                )
            }
            status = when {
                login.state == "waiting" -> t("等待扫码…")
                login.state == "scanned" -> t("已扫码，请在网易云里确认登录")
                login.state == "success" -> t("登录成功")
                login.state == "expired" -> t("二维码已过期，点「新二维码」")
                login.code == -462L || login.code == -460L -> t("网易云要求完成验证，请稍后重试")
                else -> t("等待网易云确认…")
            }
            when (login.state) {
                "success" -> {
                    onAuthenticated(login.nickname, login.avatarUrl)
                    return@LaunchedEffect
                }
                "expired" -> return@LaunchedEffect
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("网易云扫码登录")) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                session?.url?.let { value ->
                    val bitmap = remember(value) { qrCodeBitmap(value) }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White)
                            .padding(12.dp),
                    ) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = t("网易云登录二维码"),
                            modifier = Modifier.size(224.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                error?.let { text ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { attempt += 1 }) { Text(t("新二维码")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("取消")) }
        },
    )
}

// ---------------------------------------------------------------------------
// 毛玻璃迷你播放条 + 胶囊底栏 + 独立搜索圆钮
// ---------------------------------------------------------------------------

@Composable
private fun MiniPlayer(
    track: Track,
    isPlaying: Boolean,
    onExpand: () -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    GlassPill(
        modifier = Modifier.fillMaxWidth().snowLandingSurface(),
        cornerRadius = 50.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onExpand)
                .padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteCover(
                url = track.coverUrl,
                modifier = Modifier.size(34.dp),
                cornerRadius = 8.dp,
                shadowElevation = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title.ifBlank { t("未知歌曲") },
                    fontSize = 12.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = track.artists.ifBlank { t(track.platform.displayName) },
                    fontSize = 11.sp,
                    lineHeight = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MiniControl(glyph = PinelyGlyph.Prev, size = 19.dp, onClick = onPrevious)
            MiniControl(
                glyph = if (isPlaying) PinelyGlyph.Pause else PinelyGlyph.Play,
                size = 21.dp,
                dark = true,
                onClick = onToggle,
            )
            MiniControl(glyph = PinelyGlyph.Next, size = 19.dp, onClick = onNext)
        }
    }
}

@Composable
private fun MiniControl(
    glyph: PinelyGlyph,
    size: androidx.compose.ui.unit.Dp,
    dark: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(
            glyph = glyph,
            color = if (dark) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            size = size,
        )
    }
}

@Composable
private fun PinelyTabBar(
    selected: PinelyTab?,
    onSelect: (PinelyTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassPill(modifier = modifier, cornerRadius = 50.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PinelyTab.entries.forEach { tab ->
                val isSelected = tab == selected
                // 蓝色例外：底栏选中态（蓝图标蓝字 + 灰胶囊底）。
                val color = if (isSelected) {
                    PinelyColors.SpecifiedBlue
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .clickable { onSelect(tab) }
                        .padding(top = 4.dp, bottom = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PinelyIcon(
                        glyph = tab.glyph,
                        color = color,
                        size = 20.dp,
                        cutout = MaterialTheme.colorScheme.surface,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = t(tab.label),
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = color,
                        // 界面大小拉到 200% 时每格只剩约 24dp，长译文
                        // 单行省略，别把胶囊撑高或挤重叠。
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchRoundButton(
    active: Boolean,
    size: androidx.compose.ui.unit.Dp = 46.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .snowLandingSurface()
            .shadow(elevation = if (LocalCustomBackground.current != null) 0.dp else 6.dp, shape = CircleShape, clip = false)
            .clip(CircleShape)
            .background(
                if (active) {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f)
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.97f)
                },
            )
            .border(
                width = 0.7.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(
            glyph = PinelyGlyph.Search,
            color = if (active) {
                PinelyColors.SpecifiedBlue
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            size = if (size > 46.dp) 23.dp else 20.dp,
        )
    }
}

/** 收起形态左圆钮：只剩当前 tab 图标（选中蓝），点按展开底栏。 */
@Composable
private fun SelectedTabRoundButton(
    tab: PinelyTab,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .snowLandingSurface()
            .shadow(elevation = if (LocalCustomBackground.current != null) 0.dp else 6.dp, shape = CircleShape, clip = false)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.97f))
            .border(
                width = 0.7.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(
            glyph = tab.glyph,
            color = if (highlighted) {
                PinelyColors.SpecifiedBlue
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            size = 25.dp,
            cutout = MaterialTheme.colorScheme.surface,
        )
    }
}

/**
 * 收起形态中间迷你胶囊：封面 + 歌名/歌手 + 暂停/播放，
 * 照 iOS inline accessory 不放上一首/下一首；点胶囊开播放页。
 */
@Composable
private fun MinimizedMiniPlayer(
    track: Track,
    isPlaying: Boolean,
    onExpand: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassPill(
        modifier = modifier.height(54.dp).snowLandingSurface(),
        cornerRadius = 50.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clickable(onClick = onExpand)
                .padding(start = 7.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteCover(
                url = track.coverUrl,
                modifier = Modifier.size(38.dp),
                cornerRadius = 9.dp,
                shadowElevation = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title.ifBlank { t("未知歌曲") },
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artists.ifBlank { t(track.platform.displayName) },
                    fontSize = 10.5.sp,
                    lineHeight = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MiniControl(
                glyph = if (isPlaying) PinelyGlyph.Pause else PinelyGlyph.Play,
                size = 22.dp,
                dark = true,
                onClick = onToggle,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 全屏播放页
// ---------------------------------------------------------------------------

@Composable
private fun FullPlayerScreen(
    env: PinelyEnv,
    track: Track,
    lyrics: List<LyricLine>,
    lyricsLoading: Boolean = false,
    sourceBanner: String?,
    onClose: () -> Unit,
    onSleepTimer: (Int) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val engine = env.engine
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var queueToggleSignal by remember { mutableStateOf(0) }
    val durationMs = if (engine.durationMs > 0) engine.durationMs else track.durationMs
    val isFavorite = track.key in env.favoriteKeys

    Box(modifier = Modifier.fillMaxSize()) {
        ImmersivePlayerScreen(
            track = track,
            lyrics = lyrics,
            lyricsLoading = lyricsLoading,
            isPlaying = engine.isPlaying,
            positionMs = engine.positionMs.coerceAtLeast(0L),
            durationMs = durationMs,
            isFavorite = isFavorite,
            settings = env.settings,
            queueContent = { PlayerQueueList(env = env) },
            onClose = onClose,
            onTogglePlay = { engine.toggle() },
            onPrevious = { engine.previous() },
            onNext = { engine.next() },
            onSeek = { engine.seekTo(it) },
            onToggleFavorite = { env.toggleFavorite(track) },
            onMore = { showMenu = true },
            onOpenComments = { env.openComments(track) },
            onOpenRoam = {
                onClose()
                env.openRoam()
            },
            queueToggleSignal = queueToggleSignal,
            onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            onVolume = {
                val audio = context.getSystemService(
                    android.content.Context.AUDIO_SERVICE,
                ) as? android.media.AudioManager
                audio?.adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_SAME,
                    android.media.AudioManager.FLAG_SHOW_UI,
                )
            },
        )
        if (showMenu) {
            PlayerMoreMenu(
                track = track,
                settings = env.settings,
                isFavorite = isFavorite,
                onDismiss = { showMenu = false },
                onToggleFavorite = { env.toggleFavorite(track) },
                onSwitchSource = { platform ->
                    showMenu = false
                    env.switchSource(track, platform)
                },
                onOpenComments = { env.openComments(track) },
                onOpenRoam = { onClose(); env.openRoam() },
                onVolume = {
                    val audio = context.getSystemService(
                        android.content.Context.AUDIO_SERVICE,
                    ) as? android.media.AudioManager
                    audio?.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_SAME,
                        android.media.AudioManager.FLAG_SHOW_UI,
                    )
                },
                onToggleQueue = { queueToggleSignal++ },
                onDownload = {
                    LibraryData.downloads(context)
                        .enqueue(track, env.settings.audioQuality.neteaseLevel)
                    env.message(t("已加入下载"))
                },
                onSleepTimer = onSleepTimer,
                message = env.message,
                // Injected plugin sources: plugin switch on, its
                // 查看音源 row present AND on (missing row is not
                // enabled), master switch on. The menu no longer
                // builds its own manager/runtime.
                pluginSources = if (!env.settings.enablePluginAudioSources) {
                    emptyList()
                } else {
                    val rows = env.store.audioSources()
                        .associateBy { it.id }
                    env.pluginManager.enabledAudioSourcePlugins
                        .filter { plugin ->
                            rows[PluginAudioSources.token(plugin.id)]
                                ?.enabled == true
                        }
                        .map {
                            dev.yuxinqiao.kumone.ui.pages.PluginSourceOption(
                                id = it.id,
                                name = it.manifest.name,
                            )
                        }
                },
                onSwitchPluginSource = { option ->
                    val plugin = env.pluginManager
                        .enabledAudioSourcePlugins
                        .firstOrNull { it.id == option.id }
                    if (plugin == null) {
                        env.message(t("这个插件音源已经关掉了，去插件页打开再试"))
                    } else {
                        env.message(t("音源匹配中"))
                        engine.replayCurrentWith(
                            option.name,
                            expectedTrackKey = track.key,
                        ) { current ->
                            val resolved = env.pluginRuntime
                                .resolveAudioSource(
                                    plugin,
                                    current,
                                    pluginQualityFor(
                                        env.settings.audioQuality,
                                    ),
                                ) ?: error("no stream")
                            val raw = resolved.url.trim()
                            val url = when {
                                raw.startsWith(
                                    "https://", ignoreCase = true,
                                ) -> raw
                                raw.startsWith(
                                    "http://", ignoreCase = true,
                                ) -> "https://" +
                                    raw.substring("http://".length)
                                else -> error("preview stream")
                            }
                            if (PreviewDetector.isPreviewUrl(url)) {
                                error("preview stream")
                            }
                            // 插件发声无平台归属: 清双路表,
                            // 结算只记队列平台。
                            env.clearServingTrack(current.key)
                            url
                        }
                    }
                },
            )
        }
        // Portrait-only playback-mode button (顺序/列表循环/
        // 单曲循环/随机 single-button cycle, persisted). The
        // landscape player keeps its three white transport
        // buttons and gets no extra control.
        if (!isLandscape()) {
            dev.yuxinqiao.kumone.ui.pages.PlaybackModeButton(
                engine = engine,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 56.dp, end = 16.dp),
            )
        }
        SourceSwitchBanner(
            sourceName = sourceBanner,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp),
        )
    }
}

@Composable
private fun PlayerBottomItem(
    glyph: PinelyGlyph,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
) {
    val color = if (active) activeColor else Color.White.copy(alpha = 0.75f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        PinelyIcon(glyph = glyph, color = color, size = 20.dp)
        Spacer(Modifier.height(3.dp))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun PlayerLyricsList(
    lyrics: List<LyricLine>,
    activeIndex: Int,
    showTranslation: Boolean = true,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0) {
            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 18.dp),
    ) {
        itemsIndexed(lyrics, key = { index, line -> "lyric-$index-${line.timeMs}" }) { index, line ->
            val isActive = index == activeIndex
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (isActive) 9.dp else 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = line.text,
                    style = if (isActive) {
                        MaterialTheme.typography.titleLarge
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                    color = Color.White.copy(alpha = if (isActive) 1f else 0.45f),
                    textAlign = TextAlign.Center,
                )
                line.translation?.takeIf { showTranslation && it.isNotBlank() }?.let { translation ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = translation,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = if (isActive) 0.8f else 0.35f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerQueueList(env: PinelyEnv) {
    val queue = env.engine.queue
    val currentIndex = env.engine.currentIndex
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (currentIndex in queue.indices) {
            listState.scrollToItem((currentIndex - 2).coerceAtLeast(0))
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        if (queue.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = t("播放队列是空的"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.6f),
                )
            }
            return@Column
        }
        Text(
            text = t("播放队列 · %lld 首", queue.size),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.padding(vertical = 10.dp),
        )
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(queue, key = { index, item -> "queue-$index-${item.key}" }) { index, item ->
                val isCurrent = index == currentIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent,
                        )
                        // Jump within the queue: replacing it via
                        // env.play exited roaming and rebuilt the
                        // shuffle order (iOS jumpTo keeps FM).
                        .clickable { env.engine.jumpToQueueIndex(index) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isCurrent) {
                        PinelyIcon(
                            glyph = PinelyGlyph.Wave,
                            color = Color.White,
                            size = 15.dp,
                            modifier = Modifier.width(24.dp),
                        )
                    } else {
                        Spacer(Modifier.width(24.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title.ifBlank { t("未知歌曲") },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = item.artists.ifBlank { t(item.platform.displayName) },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (item.durationMs > 0) {
                        Text(
                            text = formatDuration(item.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                }
            }
        }
    }
}
