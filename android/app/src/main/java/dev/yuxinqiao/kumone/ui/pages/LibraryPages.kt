package dev.yuxinqiao.kumone.ui.pages

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.yuxinqiao.kumone.data.AppSettings
import dev.yuxinqiao.kumone.data.LocalStore
import dev.yuxinqiao.kumone.data.LikedLoadState
import dev.yuxinqiao.kumone.data.LikedPlaylistResult
import dev.yuxinqiao.kumone.data.LikedPlaylists
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.MyPlaylists
import dev.yuxinqiao.kumone.data.MyPlaylistsLoadState
import dev.yuxinqiao.kumone.data.NeteaseRepository
import dev.yuxinqiao.kumone.data.PlatformClient
import dev.yuxinqiao.kumone.data.PlatformClients
import dev.yuxinqiao.kumone.data.PlatformPlaylistsResult
import dev.yuxinqiao.kumone.data.Playlist
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import dev.yuxinqiao.kumone.data.userFacingMessage
import dev.yuxinqiao.kumone.ui.t
import dev.yuxinqiao.kumone.data.netease.CommentSortMode
import dev.yuxinqiao.kumone.data.netease.CrossPlatformFavoritesStore
import dev.yuxinqiao.kumone.data.netease.DownloadManager
import dev.yuxinqiao.kumone.data.netease.DownloadRecord
import dev.yuxinqiao.kumone.data.netease.DownloadStatus
import dev.yuxinqiao.kumone.data.netease.ListeningPeriod
import dev.yuxinqiao.kumone.data.netease.ListeningReport
import dev.yuxinqiao.kumone.data.netease.ListeningReportFetcher
import dev.yuxinqiao.kumone.data.netease.ListeningReportSync
import dev.yuxinqiao.kumone.data.netease.LocalAggregatePlaylist
import dev.yuxinqiao.kumone.data.netease.LocalAggregatePlaylistStore
import dev.yuxinqiao.kumone.data.netease.LocalListeningStatsStore
import dev.yuxinqiao.kumone.data.netease.LocalMusicScanner
import dev.yuxinqiao.kumone.data.netease.LocalTrack
import dev.yuxinqiao.kumone.data.netease.NeteaseExtras
import dev.yuxinqiao.kumone.data.netease.NeteaseWebClient
import dev.yuxinqiao.kumone.data.netease.PlatformListening
import dev.yuxinqiao.kumone.data.netease.RecentPlayEntry
import dev.yuxinqiao.kumone.data.netease.RecentPlays
import dev.yuxinqiao.kumone.data.netease.RecentPlaysStore
import dev.yuxinqiao.kumone.data.netease.SongComment
import dev.yuxinqiao.kumone.data.qq.QQPlatformClientImpl
import dev.yuxinqiao.kumone.data.soda.SodaPlatformClientImpl
import dev.yuxinqiao.kumone.data.toPlaylist
import dev.yuxinqiao.kumone.data.toTrack
import dev.yuxinqiao.kumone.ui.AvatarImage
import dev.yuxinqiao.kumone.ui.CustomBackgroundBackdrop
import dev.yuxinqiao.kumone.ui.LocalCustomBackground
import dev.yuxinqiao.kumone.ui.LocalOpaquePageBackground
import dev.yuxinqiao.kumone.ui.LocalBottomBarSpace
import dev.yuxinqiao.kumone.ui.PinelyBackHandler
import dev.yuxinqiao.kumone.ui.occurrenceRows
import dev.yuxinqiao.kumone.ui.rememberKeyedLazyListState
import dev.yuxinqiao.kumone.ui.PinelyColors
import dev.yuxinqiao.kumone.ui.PinelyGlyph
import dev.yuxinqiao.kumone.ui.PinelyIcon
import dev.yuxinqiao.kumone.ui.RemoteCover
import dev.yuxinqiao.kumone.ui.SnowfallAlertDialog
import dev.yuxinqiao.kumone.ui.BatchAddSelectionBar
import dev.yuxinqiao.kumone.ui.LocalPlaylistPickerDialog
import dev.yuxinqiao.kumone.ui.TrackSelectionCircle
import dev.yuxinqiao.kumone.ui.SnowfallDropdownMenu
import dev.yuxinqiao.kumone.ui.snowLandingSurface
import dev.yuxinqiao.kumone.ui.SourceBadge
import dev.yuxinqiao.kumone.ui.TrackSearchMatcher
import dev.yuxinqiao.kumone.ui.formatDuration
import dev.yuxinqiao.kumone.ui.formatPlayCount
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlinx.coroutines.withContext

/**
 * 资料库类页面：已下载 / 资料库 / 本地音乐 / 听歌报告 / 歌曲评论 /
 * 本地聚合歌单 / 最近播放。Ported from iOS DownloadedMusicView,
 * LibraryView (+ LikedSongsView), LocalMusicView, ListeningReportView,
 * SongCommentsColumn, LocalPlaylistsView and RecentsView.
 *
 * Colour rules: monochrome black/white following the colour scheme;
 * red only for the favorites heart /「我喜欢的音乐」and delete actions;
 * blue only for the specified 已下载 row icon. Captions are iOS verbatim
 * only — nothing invented.
 *
 * Wiring assumptions (coordinator injection points, see task report):
 * - The entry signatures carry no DownloadManager / stores, so this file
 *   keeps one process-wide instance of each store in [LibraryData].
 *   The download resolver here is the original-platform client only;
 *   the grey-track audio-source chain lives in PinelyApp and is NOT
 *   walked for downloads until the coordinator injects a shared
 *   DownloadManager with the full resolver.
 * - Playback of downloaded / local files needs the player resolver to
 *   short-circuit: downloaded tracks should resolve to
 *   DownloadManager.localUri(track) first, and local-music tracks carry
 *   their content:// URI as Track.id and must be returned as-is.
 * - RecentPlaysStore / LocalListeningStatsStore only fill up once the
 *   coordinator records plays into them; until then 最近播放 also shows
 *   LocalStore's recent list and the report's 本机统计 stays empty.
 */
internal object LibraryData {
    private var clients: Map<MusicPlatform, PlatformClient>? = null
    private var downloads: DownloadManager? = null
    private var localPlaylists: LocalAggregatePlaylistStore? = null
    private var favorites: CrossPlatformFavoritesStore? = null
    private var recent: RecentPlaysStore? = null
    private var stats: LocalListeningStatsStore? = null

    @Synchronized
    fun clients(context: Context): Map<MusicPlatform, PlatformClient> {
        val existing = clients
        if (existing != null) return existing
        val app = context.applicationContext
        return PlatformClients.create(app, NeteaseRepository(app)).also { clients = it }
    }

    @Synchronized
    fun downloads(context: Context): DownloadManager {
        val existing = downloads
        if (existing != null) return existing
        val app = context.applicationContext
        return DownloadManager(app) { track ->
            val client = clients(app)[track.platform]
                ?: throw IllegalStateException("${track.platform.displayName}暂未接通")
            client.resolvePlayableUrl(track)
        }.also { downloads = it }
    }

    @Synchronized
    fun localPlaylists(context: Context): LocalAggregatePlaylistStore =
        localPlaylists ?: LocalAggregatePlaylistStore(context.applicationContext)
            .also { localPlaylists = it }

    @Synchronized
    fun favorites(context: Context): CrossPlatformFavoritesStore =
        favorites ?: CrossPlatformFavoritesStore(context.applicationContext)
            .also { favorites = it }

    @Synchronized
    fun recent(context: Context): RecentPlaysStore =
        recent ?: RecentPlaysStore(context.applicationContext).also { recent = it }

    @Synchronized
    fun stats(context: Context): LocalListeningStatsStore =
        stats ?: LocalListeningStatsStore(context.applicationContext).also { stats = it }
}

// ---------------------------------------------------------------------------
// Small shared pieces
// ---------------------------------------------------------------------------

@Composable
private fun <T> rememberFlowValue(flow: StateFlow<T>): T {
    var value by remember(flow) { mutableStateOf(flow.value) }
    LaunchedEffect(flow) { flow.collect { value = it } }
    return value
}


// ---------------------------------------------------------------------------
// 「我喜欢的音乐」/「抖音收藏」本机封面 (iOS LikedCoverStore +
// LikedCoverArtwork): 长按歌单头封面编辑, 只存本机
// filesDir/liked-covers/<key>-liked.jpg, 不上传任何平台; 删掉
// 文件即恢复平台默认封面。三平台我喜欢各一份 (netease /
// qqmusic / qishui), 汽水「抖音收藏」单独一份 (douyin), 与汽水
// 我喜欢分开存。StateFlow 一处写入、全软件订阅处同步刷新。
//
// internal (not private) so PinelyApp / BrowsePages 的侧边栏、
// 我的页歌单行、歌单详情头、收藏到歌单弹窗后续可直接复用
// [LibLikedCoverStore.coverKeyFor] + [LibLikedCoverArtwork]
// 接入同一份封面, 不要再另存一份。
// ---------------------------------------------------------------------------

internal object LibLikedCoverStore {
    const val KEY_NETEASE = "netease"
    const val KEY_QQ = "qqmusic"
    const val KEY_SODA = "qishui"
    const val KEY_DOUYIN = "douyin"

    private val keys = listOf(KEY_NETEASE, KEY_QQ, KEY_SODA, KEY_DOUYIN)

    private val _covers =
        MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    val covers: StateFlow<Map<String, ByteArray>> = _covers.asStateFlow()

    @Volatile
    private var loaded = false

    /** The liked-cover key for a platform's own「我喜欢的音乐」. */
    fun keyForPlatform(platform: MusicPlatform): String = when (platform) {
        MusicPlatform.NETEASE -> KEY_NETEASE
        MusicPlatform.QQ -> KEY_QQ
        MusicPlatform.SODA -> KEY_SODA
    }

    /**
     * Which local cover (if any) a playlist row/detail shows.
     * Only the account's OWN playlists qualify ([ownPlaylist] =
     * 创建的歌单 / 汽水自有歌单): 收藏的歌单、搜索/推荐里的公开
     * 歌单哪怕同名「我喜欢…」也返回 null, 绝不误套本机封面。
     * QQ/汽水照 iOS LikedCoverStore.coverPlatformID 的标题口径
     * (汽水先认「抖音收藏」单独一份); 网易云 iOS 靠
     * specialType==5, 安卓 Playlist 模型没有该字段, 故收紧为
     * 「<昵称>喜欢的音乐」结尾 / 恰为「我喜欢」, 避免自己建的
     * 同名公开歌单误套。返回 null = 普通歌单, 显示平台封面。
     */
    fun coverKeyFor(playlist: Playlist, ownPlaylist: Boolean): String? {
        if (!ownPlaylist) return null
        val name = playlist.name.trim()
        return when (playlist.platform) {
            MusicPlatform.SODA -> when {
                name.contains("抖音收藏") -> KEY_DOUYIN
                name.contains("我喜欢") || name.contains("喜欢的音乐") ->
                    KEY_SODA
                else -> null
            }
            MusicPlatform.QQ ->
                if (name.contains("我喜欢") ||
                    name.contains("喜欢的音乐")
                ) {
                    KEY_QQ
                } else {
                    null
                }
            MusicPlatform.NETEASE ->
                if (name.endsWith("喜欢的音乐") || name == "我喜欢") {
                    KEY_NETEASE
                } else {
                    null
                }
        }
    }

    private fun directory(context: Context): File =
        File(context.applicationContext.filesDir, "liked-covers")

    private fun fileFor(context: Context, key: String): File =
        File(directory(context), "$key-liked.jpg")

    /** Load the saved covers once (small downscaled JPEGs). */
    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        _covers.value = keys.mapNotNull { key ->
            runCatching {
                // Saved covers are downscaled JPEGs; a file past
                // the cap is corrupt/foreign, never read whole.
                fileFor(context, key)
                    .takeIf { it.isFile && it.length() in 1..(8L * 1024 * 1024) }
                    ?.inputStream()?.use { it.libReadBytesLimited(8 * 1024 * 1024) }
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()?.let { key to it }
        }.toMap()
        loaded = true
    }

    /**
     * Save ([bytes] != null) or remove (恢复默认封面) one cover.
     * Call off the main thread; observers refresh via [covers].
     * Returns false when the file write/delete failed, in which
     * case the in-memory map is left untouched.
     */
    @Synchronized
    fun setCover(context: Context, key: String, bytes: ByteArray?): Boolean {
        if (key !in keys) return false
        ensureLoaded(context)
        val file = fileFor(context, key)
        val ok = runCatching {
            if (bytes != null) {
                directory(context).mkdirs()
                // Write-then-rename so a killed process never
                // leaves a half-written cover behind.
                val tmp = File(directory(context), "$key-liked.jpg.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    file.writeBytes(bytes)
                    tmp.delete()
                }
            } else if (file.exists()) {
                check(file.delete()) { "delete failed" }
            }
        }.isSuccess
        if (!ok) return false
        _covers.value = if (bytes != null) {
            _covers.value + (key to bytes)
        } else {
            _covers.value - key
        }
        return true
    }
}

/** Picked-cover read ceiling: a photo past this is not read into
 *  memory whole just to be downscaled (was readBytes() unbounded). */
private const val LIB_MAX_PICKED_COVER_BYTES = 32 * 1024 * 1024

/** Read at most [limit] bytes; null as soon as the stream passes it. */
private fun InputStream.libReadBytesLimited(limit: Int): ByteArray? {
    val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
    val buffer = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > limit) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/** Decode cover bytes downsampled to a ≤~1024px longest side
 *  (bounds first; was a full-size decode on the composition
 *  thread for every row/header showing a local cover). */
private fun libDecodeCoverBitmap(bytes: ByteArray) = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        null
    } else {
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) {
            sample *= 2
        }
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )?.asImageBitmap()
    }
}.getOrNull()

/** Downscale picked cover bytes to a ≤1024px JPEG (iOS downscaledJPEG). */
private fun libDownscaledCoverJpeg(bytes: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1024 ||
        bounds.outHeight / (sample * 2) >= 1024
    ) {
        sample *= 2
    }
    val decoded = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    val longest = maxOf(decoded.width, decoded.height)
    val bitmap = if (longest > 1024) {
        val scale = 1024f / longest
        Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        decoded
    }
    val out = ByteArrayOutputStream()
    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
    if (bitmap !== decoded) bitmap.recycle()
    decoded.recycle()
    return if (ok) out.toByteArray() else null
}

/**
 * Playlist artwork with the local liked/douyin cover applied:
 * 本机封面优先, 没有才用平台封面 ([fallbackUrl]); 恢复默认后
 * 自动回平台封面。[coverData] 是本地歌单自带封面 (与
 * [likedCoverKey] 互斥, 本地歌单不走我喜欢封面)。
 * [editable] 只给歌单头: 长按 → 编辑封面 / 恢复默认封面
 * (iOS 列表行只同步显示、不挂长按, 免得和行菜单打架)。
 * [likedPlaceholder]: 无平台封面时红底白心 (我喜欢头图形状)。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibLikedCoverArtwork(
    likedCoverKey: String?,
    fallbackUrl: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp,
    shadowElevation: Dp = 2.dp,
    editable: Boolean = false,
    likedPlaceholder: Boolean = false,
    coverData: ByteArray? = null,
    message: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    remember(context) { LibLikedCoverStore.ensureLoaded(context) }
    val covers = rememberFlowValue(LibLikedCoverStore.covers)
    val customBytes = coverData
        ?: likedCoverKey?.let { covers[it] }
    val bitmap = remember(customBytes) {
        customBytes?.let { bytes ->
            libDecodeCoverBitmap(bytes)
        }
    }
    if (!editable || likedCoverKey == null) {
        LibLikedCoverArtworkContent(
            bitmap = bitmap,
            fallbackUrl = fallbackUrl,
            modifier = modifier,
            cornerRadius = cornerRadius,
            shadowElevation = shadowElevation,
            likedPlaceholder = likedPlaceholder,
        )
        return
    }
    // 歌单头长按编辑 (iOS LikedCoverEditorModifier): 只存本机。
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                val raw = runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.use { it.libReadBytesLimited(LIB_MAX_PICKED_COVER_BYTES) }
                }.getOrNull()
                val jpeg = raw?.let { libDownscaledCoverJpeg(it) }
                jpeg != null && LibLikedCoverStore.setCover(
                    context,
                    likedCoverKey,
                    jpeg,
                )
            }
            if (!saved) {
                message?.invoke(t("这张图片读不了，换一张试试"))
            }
        }
    }
    Box {
        LibLikedCoverArtworkContent(
            bitmap = bitmap,
            fallbackUrl = fallbackUrl,
            modifier = modifier.combinedClickable(
                onClick = {},
                onLongClick = { menuOpen = true },
            ),
            cornerRadius = cornerRadius,
            shadowElevation = shadowElevation,
            likedPlaceholder = likedPlaceholder,
        )
        SnowfallDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            DropdownMenuItem(
                text = { Text(t("编辑封面")) },
                onClick = {
                    menuOpen = false
                    picker.launch("image/*")
                },
            )
            if (covers[likedCoverKey] != null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            t("恢复默认封面"),
                            color = Color(0xFFFF3B30),
                        )
                    },
                    onClick = {
                        menuOpen = false
                        scope.launch {
                            val removed = withContext(Dispatchers.IO) {
                                LibLikedCoverStore.setCover(
                                    context,
                                    likedCoverKey,
                                    null,
                                )
                            }
                            if (!removed) {
                                message?.invoke(
                                    t("恢复默认封面失败，请稍后重试"),
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}


/** Cover pixels only: 本机封面 > 我喜欢红心占位 > 平台封面。 */
@Composable
private fun LibLikedCoverArtworkContent(
    bitmap: androidx.compose.ui.graphics.ImageBitmap?,
    fallbackUrl: String?,
    modifier: Modifier,
    cornerRadius: Dp,
    shadowElevation: Dp,
    likedPlaceholder: Boolean,
) {
    val shape = RoundedCornerShape(cornerRadius)
    when {
        bitmap != null -> Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .shadow(elevation = shadowElevation, shape = shape, clip = false)
                .clip(shape),
        )
        fallbackUrl.isNullOrBlank() && likedPlaceholder -> Box(
            modifier = modifier
                .shadow(elevation = shadowElevation, shape = shape, clip = false)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(PinelyColors.FavoriteRed, Color(0xFFB3122E)),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            PinelyIcon(
                glyph = PinelyGlyph.Heart,
                color = Color.White,
                size = 42.dp,
            )
        }
        else -> RemoteCover(
            url = fallbackUrl,
            modifier = modifier,
            cornerRadius = cornerRadius,
            shadowElevation = shadowElevation,
        )
    }
}

/**
 * 左滑露出红色删除钮 (照 AccountRow 的手写滑动, 不用
 * SwipeToDismissBox): 点删除钮才删, [onDelete] 必须按条目 id
 * 删 (搜索过滤后下标对不上原列表, 按下标会删错歌)。
 * 调用方用 key(entry.id) 包住, 滑动状态不串到别的歌上。
 */
@Composable
private fun LibSwipeToDeleteRow(
    onDelete: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    // 多选时左滑删除关掉, 免得选歌时误滑删歌。
    if (!enabled) {
        content()
        return
    }
    val density = LocalDensity.current
    val deleteWidthPx = with(density) { 88.dp.toPx() }
    var offsetX by remember { mutableFloatStateOf(0f) }
    Box(modifier = Modifier.fillMaxWidth()) {
        // 自定义背景时卡片半透明: 没滑开绝不能把红色删除层
        // 垫在行底下, 否则整卡透成暗红、删除图标文字重影。
        if (offsetX < 0f) Box(
            modifier = Modifier
                .matchParentSize()
                .background(PinelyColors.FavoriteRed),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(88.dp)
                    .fillMaxHeight()
                    .clickable {
                        offsetX = 0f
                        onDelete()
                    },
                verticalArrangement = Arrangement.Center,
            ) {
                PinelyIcon(
                    glyph = PinelyGlyph.Trash,
                    color = Color.White,
                    size = 18.dp,
                )
                Text(
                    text = t("删除"),
                    color = Color.White,
                    fontSize = 11.5.sp,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                // 没滑开不叠第二层 surface, 只留 PageCard 一层
                // 半透明透背景 (照其他卡片); 滑开时行身不透明,
                // 免得红底从整行透出来。
                .background(
                    if (offsetX == 0f) {
                        Color.Transparent
                    } else {
                        MaterialTheme.colorScheme.surface.copy(alpha = 1f)
                    },
                )
                .pointerInput(onDelete) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            offsetX = if (offsetX < -deleteWidthPx / 2) {
                                -deleteWidthPx
                            } else {
                                0f
                            }
                        },
                        onDragCancel = { offsetX = 0f },
                    ) { _, dragAmount ->
                        offsetX = (offsetX + dragAmount)
                            .coerceIn(-deleteWidthPx, 0f)
                    }
                },
        ) {
            content()
        }
        // 滑开状态点行身先收回, 不误触播放/行内按钮。
        if (offsetX != 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(end = 88.dp)
                    .clickable { offsetX = 0f },
            )
        }
    }
}

private fun libFormatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = "B"
    for (next in units) {
        if (value < 1024.0) break
        value /= 1024.0
        unit = next
    }
    return String.format(Locale.US, "%.1f %s", value, unit)
}

/** iOS ListeningReportView.durationText. */
private fun libReportDuration(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    return when {
        hours > 0 -> "$hours 小时 $minutes 分钟"
        minutes > 0 -> "$minutes 分钟"
        else -> "${totalSeconds % 60} 秒"
    }
}

private fun libRelativeTime(timeMs: Long): String {
    if (timeMs <= 0L) return ""
    val diff = System.currentTimeMillis() - timeMs
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        diff < 30L * 86_400_000L -> "${diff / 86_400_000L} 天前"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMs))
    }
}

/**
 * 横屏双列卡片（最近播放/听歌报告/下载任务）：竖屏单列原样，
 * 横屏两列并排用满宽度，不再一列拉满整屏。
 */
@Composable
private fun <T> LibTwoColumnCard(
    items: List<T>,
    row: @Composable (index: Int, item: T, showDivider: Boolean) -> Unit,
) {
    val landscape = pageIsLandscape()
    PageCard {
        if (!landscape) {
            items.forEachIndexed { index, item ->
                row(index, item, index != items.lastIndex)
            }
        } else {
            items.chunked(2).forEachIndexed { chunkIndex, chunk ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    chunk.forEachIndexed { offset, item ->
                        Box(modifier = Modifier.weight(1f)) {
                            row(chunkIndex * 2 + offset, item, false)
                        }
                    }
                    if (chunk.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LibSegmented(
    options: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            Color.Transparent
                        },
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LibPillButton(
    text: String,
    glyph: PinelyGlyph? = null,
    filled: Boolean = false,
    enabled: Boolean = true,
    textColor: Color? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val content = textColor ?: if (filled) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (filled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (glyph != null) {
            PinelyIcon(
                glyph = glyph,
                color = if (enabled) content else content.copy(alpha = 0.4f),
                size = 13.dp,
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) content else content.copy(alpha = 0.4f),
            maxLines = 1,
        )
    }
}

@Composable
private fun LibIconButton(
    glyph: PinelyGlyph,
    color: Color = MaterialTheme.colorScheme.onSurface,
    size: Int = 22,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(glyph = glyph, color = color, size = size.dp)
    }
}

@Composable
private fun LibEmpty(title: String, subtitle: String? = null) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PinelyIcon(
            glyph = PinelyGlyph.MusicNote,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            size = 38.dp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LibConfirmDialog(
    title: String,
    text: String? = null,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    SnowfallAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = if (text != null) {
            { Text(text) }
        } else {
            null
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmText, color = Color(0xFFFF3B30))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(t("取消"), color = MaterialTheme.colorScheme.onSurface)
            }
        },
    )
}

/**
 * Track row with a free trailing slot (status / actions), matching the
 * shared TrackRow metrics. [subtitle] replaces the artists · album line.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibTrackRow(
    track: Track,
    subtitle: String? = null,
    trailingText: String? = null,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    // 批量添加到歌单多选: leading selection circle while selecting;
    // the caller routes onClick to toggling instead of playing.
    selecting: Boolean = false,
    selected: Boolean = false,
    // 本地歌单照 iOS: 歌手后跟平台徽标 (QQ音乐/网易云...),
    // 不再拼进副标题文字; 右侧只留时长, 不做爱心。
    platformBadge: Boolean = false,
    // 本地歌单长按拖动排序: 非空时行内同时跑点按播放与
    // 长按后竖拖, 拖满一行高回调一次 ±1 步 (调用方按 id
    // 解析当前下标再移动)。搜索/多选时调用方传 null 禁用。
    onDragStep: ((Int) -> Unit)? = null,
) {
    // 拖动中每移动一步列表就重组、回调 lambda 换新: 手势不能
    // 跟着重启 (会断拖), 回调走 updatedState 拿最新一份。
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDragStep by rememberUpdatedState(onDragStep)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    when {
                        onDragStep != null -> Modifier.pointerInput(
                            track.key,
                        ) {
                            coroutineScope {
                                launch {
                                    detectTapGestures(
                                        onTap = { currentOnClick?.invoke() },
                                    )
                                }
                                launch {
                                    var dragAccum = 0f
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { dragAccum = 0f },
                                        onDragEnd = { dragAccum = 0f },
                                        onDragCancel = { dragAccum = 0f },
                                    ) { change, dragAmount ->
                                        change.consume()
                                        dragAccum += dragAmount.y
                                        // 行高: 封面 46dp + 上下
                                        // padding 各 7dp。
                                        val step = 60.dp.toPx()
                                        while (dragAccum > step) {
                                            currentOnDragStep?.invoke(1)
                                            dragAccum -= step
                                        }
                                        while (dragAccum < -step) {
                                            currentOnDragStep?.invoke(-1)
                                            dragAccum += step
                                        }
                                    }
                                }
                            }
                        }
                        onClick != null && onLongClick != null -> Modifier.combinedClickable(
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                        onClick != null -> Modifier.clickable(onClick = onClick)
                        else -> Modifier
                    },
                )
                .padding(horizontal = 16.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                TrackSelectionCircle(selected = selected)
                Spacer(Modifier.width(12.dp))
            }
            RemoteCover(
                url = track.coverUrl,
                modifier = Modifier.size(46.dp),
                cornerRadius = 8.dp,
                shadowElevation = 3.dp,
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title.ifBlank { t("未知歌曲") },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                if (platformBadge) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = subtitle ?: track.artists
                                .ifBlank { track.platform.displayName },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        SourceBadge(track.platform)
                    }
                } else {
                    Text(
                        text = subtitle ?: listOf(track.artists, track.album)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { track.platform.displayName },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingText != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            } else if (track.durationMs > 0 && trailing == null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatDuration(track.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (trailing != null) trailing()
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 86.dp, end = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 已下载 (iOS DownloadedMusicView + DownloadTasksView in one page)
// ---------------------------------------------------------------------------

@Composable
fun DownloadedPage(
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    onDownloadTasksSelectedChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val manager = remember { LibraryData.downloads(context) }
    val records = rememberFlowValue(manager.records)
    val downloaded = records.filter { it.isDownloaded }
    val tasks = records.filter { !it.isDownloaded }
        .sortedByDescending { it.status.isWorking }
    var tab by rememberSaveable(key = "downloaded-tab") {
        mutableIntStateOf(0)
    }
    // 横屏照 iOS：已下载放行封面流，下载任务 tab 锁竖屏。
    SideEffect { onDownloadTasksSelectedChanged(tab == 1) }
    DisposableEffect(Unit) {
        onDispose { onDownloadTasksSelectedChanged(false) }
    }
    var selecting by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingRemoval by remember { mutableStateOf<List<DownloadRecord>?>(null) }
    var confirmCancelAll by remember { mutableStateOf(false) }

    // Selection is per occurrence and only counts rows that still
    // exist. The old prune keyed on downloaded.size only, so a
    // same-size replacement left phantom selections, and
    // allSelected compared sizes instead of membership.
    val downloadedEntries = remember(downloaded) {
        occurrenceRows(downloaded) { it.track.key }
    }
    val effectiveSelectedKeys = selectedKeys.intersect(
        downloadedEntries.map { it.occurrenceId }.toSet(),
    )
    LaunchedEffect(downloadedEntries) {
        if (downloadedEntries.isEmpty()) {
            selecting = false
            selectedKeys = emptySet()
        }
    }
    // Back exits selection first (also on the tasks tab, where the
    // selection bar is hidden but selecting may still be on).
    PinelyBackHandler(enabled = selecting) {
        selecting = false
        selectedKeys = emptySet()
    }

    pendingRemoval?.let { removal ->
        LibConfirmDialog(
            title = "移除所选的 ${removal.size} 首下载？",
            text = t("歌曲仍会保留在歌单中。"),
            confirmText = t("移除下载"),
            onConfirm = {
                removal.forEach { manager.delete(it.track) }
                selectedKeys = emptySet()
                selecting = false
                pendingRemoval = null
            },
            onDismiss = { pendingRemoval = null },
        )
    }
    if (confirmCancelAll) {
        LibConfirmDialog(
            title = t("取消未完成的下载？"),
            text = t("已完成的下载会保留。"),
            confirmText = t("取消下载"),
            onConfirm = {
                tasks.forEach { manager.delete(it.track) }
                confirmCancelAll = false
            },
            onDismiss = { confirmCancelAll = false },
        )
    }

    if (tab == 0 && !selecting && LandscapeTrackCoverFlow(t("已下载"), downloaded.map { it.track }, play, onBack, onCoverFlowActiveChanged)) return
    PageScaffold(
        title = t("已下载"),
        onBack = onBack,
        scrollKey = "scroll-downloaded",
        trailing = {
            if (tab == 0 && downloaded.isNotEmpty()) {
                Text(
                    text = if (selecting) t("完成") else t("选择"),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            selecting = !selecting
                            selectedKeys = emptySet()
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        },
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                LibSegmented(
                    options = listOf(
                        "已下载",
                        if (tasks.isEmpty()) "下载任务" else "下载任务 ${tasks.size}",
                    ),
                    selectedIndex = tab,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    tab = it
                    if (it != 0) {
                        selecting = false
                        selectedKeys = emptySet()
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (tab == 0) {
                    if (selecting) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已选择 ${effectiveSelectedKeys.size} 首",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            val allSelected =
                                downloadedEntries.isNotEmpty() &&
                                    downloadedEntries.all {
                                        it.occurrenceId in
                                            effectiveSelectedKeys
                                    }
                            LibPillButton(
                                text = if (allSelected) t("取消全选") else t("全选"),
                            ) {
                                selectedKeys = if (allSelected) {
                                    emptySet()
                                } else {
                                    downloadedEntries
                                        .map { it.occurrenceId }
                                        .toSet()
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            LibPillButton(
                                text = t("移除下载"),
                                enabled = effectiveSelectedKeys.isNotEmpty(),
                                textColor = Color(0xFFFF3B30),
                            ) {
                                pendingRemoval = downloadedEntries
                                    .filter {
                                        it.occurrenceId in
                                            effectiveSelectedKeys
                                    }
                                    .map { it.value }
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已下载 ${downloaded.size} 首" +
                                    if (downloaded.isEmpty()) {
                                        ""
                                    } else {
                                        " · ${libFormatBytes(manager.totalBytes())}"
                                    },
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            LibPillButton(
                                text = t("播放全部"),
                                glyph = PinelyGlyph.Play,
                                filled = true,
                                enabled = downloaded.isNotEmpty(),
                            ) {
                                play(downloaded.map { it.track }, 0)
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "任务：${tasks.size}",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        LibPillButton(
                            text = t("全部暂停"),
                            glyph = PinelyGlyph.Pause,
                            enabled = tasks.any {
                                it.status.isWorking ||
                                    it.status == DownloadStatus.QUEUED
                            },
                        ) {
                            tasks.forEach { manager.pause(it.track) }
                        }
                        Spacer(Modifier.width(8.dp))
                        LibPillButton(
                            text = t("继续全部"),
                            glyph = PinelyGlyph.Play,
                            enabled = tasks.any { it.status.canResume },
                        ) {
                            tasks.filter { it.status.canResume }
                                .forEach { manager.resume(it.track) }
                        }
                    }
                    if (tasks.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row {
                            LibPillButton(text = t("重试失败任务"), textColor = PinelyColors.SpecifiedBlue) {
                                val failed = tasks.filter {
                                    it.status == DownloadStatus.FAILED
                                }
                                if (failed.isEmpty()) {
                                    message(t("没有失败的下载任务"))
                                } else {
                                    failed.forEach { manager.resume(it.track) }
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            LibPillButton(
                                text = t("取消未完成任务"),
                                textColor = Color(0xFFFF3B30),
                            ) {
                                confirmCancelAll = true
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        if (tab == 0) {
            if (downloaded.isEmpty()) {
                item {
                    LibEmpty(
                        title = t("还没有下载歌曲"),
                        subtitle = t("在歌曲菜单或歌单页面选择下载，即可离线收听"),
                    )
                }
            } else {
                item {
                    PageCard {
                        downloadedEntries.forEachIndexed { index, entry ->
                            val record = entry.value
                            LibTrackRow(
                                track = record.track,
                                subtitle = listOf(
                                    record.track.artists,
                                    libFormatBytes(record.receivedBytes),
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                showDivider = index != downloaded.lastIndex,
                                onClick = {
                                    if (selecting) {
                                        selectedKeys = if (
                                            entry.occurrenceId in selectedKeys
                                        ) {
                                            selectedKeys - entry.occurrenceId
                                        } else {
                                            selectedKeys + entry.occurrenceId
                                        }
                                    } else {
                                        play(downloaded.map { it.track }, index)
                                    }
                                },
                                onLongClick = {
                                    if (!selecting) pendingRemoval = listOf(record)
                                },
                                trailing = {
                                    if (selecting) {
                                        val checked = entry.occurrenceId in effectiveSelectedKeys
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (checked) {
                                                        MaterialTheme.colorScheme.onSurface
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (checked) {
                                                PinelyIcon(
                                                    glyph = PinelyGlyph.Check,
                                                    color = MaterialTheme.colorScheme.surface,
                                                    size = 13.dp,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(4.dp))
                                    } else {
                                        LibIconButton(
                                            glyph = PinelyGlyph.Trash,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            size = 19,
                                        ) {
                                            pendingRemoval = listOf(record)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        } else {
            if (tasks.isEmpty()) {
                item { LibEmpty(title = t("暂无下载任务")) }
            } else {
                item {
                    LibTwoColumnCard(tasks) { index, record, showDivider ->
                            Column {
                                LibTrackRow(
                                    track = record.track,
                                    subtitle = record.errorMessage
                                        ?: record.status.label,
                                    showDivider = false,
                                    trailing = {
                                        when {
                                            record.status.canResume -> LibIconButton(
                                                glyph = PinelyGlyph.Play,
                                            ) { manager.resume(record.track) }
                                            record.status.isWorking ||
                                                record.status == DownloadStatus.QUEUED ->
                                                LibIconButton(
                                                    glyph = PinelyGlyph.Pause,
                                                ) { manager.pause(record.track) }
                                        }
                                        LibIconButton(
                                            glyph = PinelyGlyph.Close,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            size = 19,
                                        ) { manager.delete(record.track) }
                                    },
                                )
                                val progress = record.progress
                                if (progress != null &&
                                    record.status != DownloadStatus.QUEUED
                                ) {
                                    Column(
                                        modifier = Modifier.padding(
                                            start = 86.dp,
                                            end = 20.dp,
                                            bottom = 10.dp,
                                        ),
                                    ) {
                                        LinearProgressIndicator(
                                            progress = { progress },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "${libFormatBytes(record.receivedBytes)} / " +
                                                libFormatBytes(record.expectedBytes),
                                            fontSize = 10.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (showDivider) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 86.dp, end = 20.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

// ---------------------------------------------------------------------------
// 本地音乐 (MediaStore scan + file import; iOS LocalMusicView shape)
// ---------------------------------------------------------------------------

private fun libLocalPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

private fun libHasLocalPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(
        context,
        libLocalPermission(),
    ) == PackageManager.PERMISSION_GRANTED

/** Local files ride as Track with the content:// URI as id (see header). */
private fun LocalTrack.toLocalTrack(): Track = Track(
    id = contentUri.toString(),
    platform = MusicPlatform.NETEASE,
    title = title.ifBlank { "未知歌曲" },
    artists = artist,
    album = album,
    coverUrl = null,
    durationMs = durationMs,
    subtitle = "本地音乐",
)

private data class LibImportedLocal(
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
) {
    fun toTrack(): Track = Track(
        id = uri.toString(),
        platform = MusicPlatform.NETEASE,
        title = title.ifBlank { "未知歌曲" },
        artists = artist,
        durationMs = durationMs,
        subtitle = "本地音乐",
    )
}

private fun libReadImported(context: Context, uri: Uri): LibImportedLocal {
    var title = ""
    var artist = ""
    var durationMs = 0L
    runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_TITLE,
            ).orEmpty()
            artist = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_ARTIST,
            ).orEmpty()
            durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull() ?: 0L
        } finally {
            retriever.release()
        }
    }
    if (title.isBlank()) {
        title = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull().orEmpty().substringBeforeLast('.')
    }
    return LibImportedLocal(uri, title, artist, durationMs)
}

@Composable
fun LocalMusicPage(
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(libHasLocalPermission(context)) }
    var deniedOnce by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var query by rememberSaveable(key = "local-music-query") {
        mutableStateOf("")
    }
    val importPrefs = remember {
        context.applicationContext.getSharedPreferences(
            "pinely-local-music",
            Context.MODE_PRIVATE,
        )
    }
    var imported by remember { mutableStateOf<List<LibImportedLocal>>(emptyList()) }

    fun rescan() {
        if (!libHasLocalPermission(context)) return
        scanning = true
        scope.launch {
            scanned = runCatching { LocalMusicScanner(context).scan() }
                .getOrDefault(emptyList())
            scanning = false
        }
    }

    LaunchedEffect(Unit) {
        val saved = importPrefs.getStringSet("uris", emptySet()).orEmpty()
        if (saved.isNotEmpty()) {
            imported = withContext(Dispatchers.IO) {
                saved.mapNotNull { raw ->
                    runCatching { libReadImported(context, Uri.parse(raw)) }.getOrNull()
                }
            }
        }
        if (granted) rescan()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { ok ->
        granted = ok
        if (ok) {
            deniedOnce = false
            rescan()
        } else {
            deniedOnce = true
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    runCatching { libReadImported(context, uri) }.getOrNull()
                }
            }
            if (added.isEmpty()) {
                message(t("导入失败，换个音频文件试试"))
            } else {
                val merged = (imported + added)
                    .distinctBy { it.uri.toString() }
                imported = merged
                importPrefs.edit()
                    .putStringSet("uris", merged.map { it.uri.toString() }.toSet())
                    .apply()
            }
        }
    }

    val scannedTracks = scanned.orEmpty().map { it.toLocalTrack() }
    val importedTracks = imported.map { it.toTrack() }
    val allTracks = (importedTracks + scannedTracks)
        .distinctBy { it.id }
    val shown = if (query.isBlank()) {
        allTracks
    } else {
        allTracks.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.artists.contains(query, ignoreCase = true) ||
                it.album.contains(query, ignoreCase = true)
        }
    }
    val sizeById = remember(scanned) {
        scanned.orEmpty().associate { it.contentUri.toString() to it.sizeBytes }
    }

    if (query.isBlank() && LandscapeTrackCoverFlow(t("本地音乐"), allTracks, play, onBack, onCoverFlowActiveChanged)) return
    PageScaffold(
        title = t("本地音乐"),
        onBack = onBack,
        scrollKey = "scroll-local-music",
        trailing = {
            LibIconButton(glyph = PinelyGlyph.Plus) {
                importLauncher.launch("audio/*")
            }
        },
    ) {
        if (!granted) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.MusicNote,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        size = 38.dp,
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = if (deniedOnce) {
                            "没有读取本地音频的权限，Pinely 读不到手机里的歌曲。" +
                                "点下面重新授权，或者去系统设置里给 Pinely 打开「音乐和音频」权限。"
                        } else {
                            "Pinely 需要读取本地音频的权限，才能把手机里的歌曲列出来播放。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))
                    LibPillButton(text = t("授权读取本地音乐"), filled = true) {
                        permissionLauncher.launch(libLocalPermission())
                    }
                    if (deniedOnce) {
                        Spacer(Modifier.height(10.dp))
                        LibPillButton(text = t("去系统设置")) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}"),
                                    ),
                                )
                            }.onFailure { message(t("打不开系统设置，请手动到设置里授权")) }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    LibPillButton(text = t("导入音频文件"), glyph = PinelyGlyph.Plus) {
                        importLauncher.launch("audio/*")
                    }
                }
            }
        }

        if (granted || importedTracks.isNotEmpty()) {
            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "本地歌曲 ${allTracks.size} 首",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        LibPillButton(text = t("导入音频文件"), glyph = PinelyGlyph.Plus) {
                            importLauncher.launch("audio/*")
                        }
                        Spacer(Modifier.width(8.dp))
                        LibPillButton(
                            text = t("播放全部"),
                            glyph = PinelyGlyph.Play,
                            filled = true,
                            enabled = shown.isNotEmpty(),
                        ) {
                            play(shown, 0)
                        }
                    }
                    if (allTracks.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(t("搜索歌曲、歌手")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            when {
                scanning && scanned == null -> item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                shown.isEmpty() -> item {
                    LibEmpty(
                        title = t("还没有本地音乐"),
                        subtitle = t("从「文件」导入音频，离线也能播放"),
                    )
                }
                else -> item {
                    PageCard {
                        shown.forEachIndexed { index, track ->
                            val size = sizeById[track.id]
                            LibTrackRow(
                                track = track,
                                subtitle = listOf(
                                    track.artists,
                                    track.album,
                                    size?.let { libFormatBytes(it) } ?: "",
                                ).filter { it.isNotBlank() }.joinToString(" · ")
                                    .ifBlank { "本地音乐" },
                                trailingText = if (track.durationMs > 0) {
                                    formatDuration(track.durationMs)
                                } else {
                                    null
                                },
                                showDivider = index != shown.lastIndex,
                                onClick = { play(shown, index) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 资料库 (iOS LibraryView aggregate + LikedSongsView / 跨平台收藏 inside)
// ---------------------------------------------------------------------------

private enum class LibRoute {
    MAIN, FAVORITES, CROSS_FAVORITES, LOCAL_PLAYLISTS, DOWNLOADED,
    LOCAL_MUSIC, RECENT, REPORT, DAILY, CLOUD,
}

private fun libMergedFavorites(
    store: LocalStore,
    cross: CrossPlatformFavoritesStore,
): List<Track> {
    val seen = HashSet<String>()
    return (cross.favorites.value + store.favorites())
        .filter { seen.add(it.key) }
}

@Composable
fun LibraryPage(
    store: LocalStore,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    openPlaylist: (Playlist) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    onPortraitLockChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val libraryClients = remember { LibraryData.clients(context) }
    var route by rememberSaveable(key = "library-route") {
        mutableStateOf(LibRoute.MAIN)
    }
    // Hoisted so returning from a library sub-route keeps position.
    val libraryListState = rememberKeyedLazyListState("scroll-library")
    PinelyBackHandler(enabled = route != LibRoute.MAIN) { route = LibRoute.MAIN }
    // 横屏封面流全屏：通知父层隐藏迷你播放条+底部菜单；离开资料库
    // 或进子路由必须恢复，别把底栏永久吞了。
    DisposableEffect(Unit) {
        onDispose {
            onCoverFlowActiveChanged(false)
            onPortraitLockChanged(false)
        }
    }
    // Only routes with no cover flow of their own report false here.
    // Reporting false for every sub-route fought the child page's
    // true report (parent SideEffect runs first, child second, every
    // recomposition toggled the flag and the bottom bar with it).
    SideEffect {
        if (route == LibRoute.RECENT || route == LibRoute.REPORT) {
            onCoverFlowActiveChanged(false)
        }
    }
    // 横屏照 iOS：资料库内部最近播放/听歌报告锁竖屏，下载任务
    // tab 由 DownloadedPage 回报；其余路由 (收藏/本地/云盘/每日
    // 推荐/已下载/我的歌单/资料库主页) 放行横屏封面流。
    var libraryDownloadTasksSelected by remember { mutableStateOf(false) }
    SideEffect {
        onPortraitLockChanged(
            route == LibRoute.RECENT || route == LibRoute.REPORT ||
                (route == LibRoute.DOWNLOADED && libraryDownloadTasksSelected),
        )
    }

    when (route) {
        LibRoute.FAVORITES -> {
            LibFavoritesPage(
                store = store,
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.CROSS_FAVORITES -> {
            LibCrossFavoritesPage(
                store = store,
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.LOCAL_PLAYLISTS -> {
            LocalPlaylistsPage(
                store = store,
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
                openPlatformPlaylist = openPlaylist,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.DOWNLOADED -> {
            DownloadedPage(
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
                onDownloadTasksSelectedChanged = {
                    libraryDownloadTasksSelected = it
                },
            )
            return
        }
        LibRoute.LOCAL_MUSIC -> {
            LocalMusicPage(
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.RECENT -> {
            RecentPlaysPage(
                store = store,
                clients = libraryClients,
                onBack = { route = LibRoute.MAIN },
                play = play,
                message = message,
            )
            return
        }
        LibRoute.REPORT -> {
            ListeningReportPage(
                clients = libraryClients,
                onBack = { route = LibRoute.MAIN },
                message = message,
            )
            return
        }
        LibRoute.DAILY -> {
            LibDailyPage(
                onBack = { route = LibRoute.MAIN },
                play = play,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.CLOUD -> {
            LibCloudPage(
                onBack = { route = LibRoute.MAIN },
                play = play,
                onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            )
            return
        }
        LibRoute.MAIN -> Unit
    }

    val crossFavorites = remember { LibraryData.favorites(context) }
    val crossList = rememberFlowValue(crossFavorites.favorites)
    val localPlaylistsStore = remember { LibraryData.localPlaylists(context) }
    val localPlaylists = rememberFlowValue(localPlaylistsStore.playlists)
    val downloadManager = remember { LibraryData.downloads(context) }
    val downloadRecords = rememberFlowValue(downloadManager.records)
    val recentStore = remember { LibraryData.recent(context) }
    val recentEntries = rememberFlowValue(recentStore.entries)

    var localMusicCount by remember { mutableStateOf<Int?>(null) }
    var createdPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var subscribedPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var playlistsLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        if (libHasLocalPermission(context)) {
            localMusicCount = runCatching {
                LocalMusicScanner(context).scan().size
            }.getOrNull()
        }
        val clients = LibraryData.clients(context)
        val created = mutableListOf<Playlist>()
        val subscribed = mutableListOf<Playlist>()
        // 网易云: subscribed flag splits 创建 / 收藏.
        runCatching {
            val repository = NeteaseRepository(context)
            val uid = repository.account()?.userId
            if (uid != null && uid > 0) {
                repository.userPlaylists(uid).forEach { summary ->
                    // ownPlaylist 打标供点进 PinelyApp 歌单详情头
                    // 认本机封面: 创建=true, 收藏=false。
                    if (summary.subscribed) {
                        subscribed.add(
                            summary.toPlaylist()
                                .copy(ownPlaylist = false),
                        )
                    } else {
                        created.add(
                            summary.toPlaylist()
                                .copy(ownPlaylist = true),
                        )
                    }
                }
            }
        }
        // QQ音乐: only the created bucket enters 创建的歌单 (iOS).
        (clients[MusicPlatform.QQ] as? QQPlatformClientImpl)?.let { qq ->
            if (qq.isLoggedIn()) {
                runCatching { qq.userPlaylists() }.getOrNull()?.let { playlists ->
                    created.addAll(
                        playlists.created.map {
                            it.copy(ownPlaylist = true)
                        },
                    )
                    subscribed.addAll(
                        playlists.subscribed.map {
                            it.copy(ownPlaylist = false)
                        },
                    )
                }
            }
        }
        // 汽水音乐: own playlists as returned (no created/collected split).
        (clients[MusicPlatform.SODA] as? SodaPlatformClientImpl)?.let { soda ->
            if (soda.isLoggedIn()) {
                runCatching { soda.userPlaylists() }.getOrNull()?.let {
                    created.addAll(
                        it.map { playlist ->
                            playlist.copy(ownPlaylist = true)
                        },
                    )
                }
            }
        }
        createdPlaylists = created
        subscribedPlaylists = subscribed
        playlistsLoading = false
    }

    val downloadedCount = downloadRecords.count { it.isDownloaded }
    val recentCount = run {
        val keys = recentEntries.map { it.track.key }.toSet()
        recentEntries.size + store.recentPlays().count { it.key !in keys }
    }

    // 横屏封面流 (iOS LibraryView.showsCoverFlow): landscape + the
    // 设置 switch on + at least one playlist to browse replaces the
    // list with the Cover Flow wall. Portrait, switch off, or no
    // playlists (not logged in anywhere) keeps the list exactly.
    val coverFlowEnabled = rememberCoverFlowEnabled()
    val isLandscape = LocalConfiguration.current.orientation ==
        Configuration.ORIENTATION_LANDSCAPE
    if (coverFlowEnabled && isLandscape) {
        val coverFlowItems = buildList {
            localPlaylists.forEach { playlist ->
                add(
                    LibCoverFlowItem(
                        id = "local:${playlist.id}",
                        title = playlist.name,
                        subtitle = "${playlist.trackCount} 首",
                        coverUrl = playlist.entries.firstOrNull()?.track?.coverUrl,
                        platform = null,
                        badge = t("本地歌单"),
                        onOpen = { route = LibRoute.LOCAL_PLAYLISTS },
                        coverData = playlist.coverData,
                    ),
                )
            }
            // 创建的歌单是自己的 (我喜欢/抖音收藏套本机封面);
            // 收藏的歌单是别人的, 同名也不套。
            (createdPlaylists.map { it to true } +
                subscribedPlaylists.map { it to false })
                .forEach { (playlist, own) ->
                    add(
                        LibCoverFlowItem(
                            id = "${playlist.platform.name}:${playlist.id}",
                            title = playlist.name,
                            subtitle = "${playlist.trackCount} 首",
                            coverUrl = playlist.coverUrl,
                            platform = playlist.platform,
                            badge = null,
                            onOpen = { openPlaylist(playlist) },
                            likedCoverKey = LibLikedCoverStore
                                .coverKeyFor(playlist, ownPlaylist = own),
                        ),
                    )
                }
        }.distinctBy { it.id }
        if (coverFlowItems.isNotEmpty()) {
            SideEffect { onCoverFlowActiveChanged(true) }
            LibCoverFlowPage(items = coverFlowItems, onBack = onBack)
            return
        }
    }
    SideEffect { onCoverFlowActiveChanged(false) }

    PageScaffold(
        title = t("资料库"),
        onBack = onBack,
        listState = libraryListState,
    ) {
        item { PageSectionHeader(t("我的音乐")) }
        item {
            PageCard {
                PageRow(
                    title = t("我喜欢的音乐"),
                    glyph = PinelyGlyph.Heart,
                    glyphColor = PinelyColors.FavoriteRed,
                    titleColor = PinelyColors.FavoriteRed,
                    onClick = { route = LibRoute.FAVORITES },
                )
                PageRow(
                    title = t("我的歌单"),
                    value = "${localPlaylists.size} 个",
                    glyph = PinelyGlyph.Weave,
                    onClick = { route = LibRoute.LOCAL_PLAYLISTS },
                )
                // iOS LibraryView order: 每日推荐 after 我的歌单，
                // 音乐云盘 after 收藏.
                PageRow(
                    title = t("每日推荐"),
                    glyph = PinelyGlyph.Calendar,
                    onClick = { route = LibRoute.DAILY },
                )
                PageRow(
                    title = t("最近播放"),
                    value = "$recentCount 首",
                    glyph = PinelyGlyph.Clock,
                    onClick = { route = LibRoute.RECENT },
                )
                PageRow(
                    title = t("跨平台收藏"),
                    value = "${crossList.size} 首",
                    glyph = PinelyGlyph.HeartCircle,
                    onClick = { route = LibRoute.CROSS_FAVORITES },
                )
                PageRow(
                    title = t("音乐云盘"),
                    glyph = PinelyGlyph.DownloadCircle,
                    onClick = { route = LibRoute.CLOUD },
                )
                PageRow(
                    title = t("听歌报告"),
                    glyph = PinelyGlyph.Wave,
                    showDivider = false,
                    onClick = { route = LibRoute.REPORT },
                )
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
        item {
            PageCard {
                PageRow(
                    title = t("已下载"),
                    value = "$downloadedCount 首",
                    glyph = PinelyGlyph.DownloadCircle,
                    glyphColor = PinelyColors.SpecifiedBlue,
                    onClick = { route = LibRoute.DOWNLOADED },
                )
                PageRow(
                    title = t("本地音乐"),
                    value = localMusicCount?.let { "$it 首" },
                    glyph = PinelyGlyph.Layers,
                    showDivider = false,
                    onClick = { route = LibRoute.LOCAL_MUSIC },
                )
            }
        }

        if (localPlaylists.isNotEmpty() || createdPlaylists.isNotEmpty()) {
            item { PageSectionHeader(t("创建的歌单")) }
            item {
                PageCard {
                    localPlaylists.forEachIndexed { index, playlist ->
                        LibPlaylistRow(
                            name = playlist.name,
                            coverUrl = playlist.entries.firstOrNull()?.track?.coverUrl,
                            coverData = playlist.coverData,
                            badge = t("本地歌单"),
                            trackCount = playlist.trackCount.toLong(),
                            showDivider = index != localPlaylists.lastIndex ||
                                createdPlaylists.isNotEmpty(),
                        ) { route = LibRoute.LOCAL_PLAYLISTS }
                    }
                    createdPlaylists.forEachIndexed { index, playlist ->
                        LibPlaylistRow(
                            name = playlist.name,
                            coverUrl = playlist.coverUrl,
                            platform = playlist.platform,
                            trackCount = playlist.trackCount,
                            showDivider = index != createdPlaylists.lastIndex,
                            likedCoverKey = LibLikedCoverStore
                                .coverKeyFor(playlist, ownPlaylist = true),
                        ) { openPlaylist(playlist) }
                    }
                }
            }
        }
        if (subscribedPlaylists.isNotEmpty()) {
            item { PageSectionHeader(t("收藏的歌单")) }
            item {
                PageCard {
                    subscribedPlaylists.forEachIndexed { index, playlist ->
                        LibPlaylistRow(
                            name = playlist.name,
                            coverUrl = playlist.coverUrl,
                            platform = playlist.platform,
                            trackCount = playlist.trackCount,
                            showDivider = index != subscribedPlaylists.lastIndex,
                            // 收藏的歌单是别人的: 不套我喜欢本机封面。
                            likedCoverKey = LibLikedCoverStore
                                .coverKeyFor(playlist, ownPlaylist = false),
                        ) { openPlaylist(playlist) }
                    }
                }
            }
        }
        if (playlistsLoading) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 横屏封面流 (iOS CoverFlowView / CoverFlowMath, verbatim geometry)
// ---------------------------------------------------------------------------

/**
 * Live 设置 → 横屏封面流 value. Observed via the settings prefs so a
 * toggle in 设置 takes effect without recreating this page (a fresh
 * AppSettings instance would not see the settings page's writes).
 */
@Composable
private fun rememberCoverFlowEnabled(): Boolean {
    val context = LocalContext.current
    val prefs = remember {
        context.applicationContext.getSharedPreferences(
            AppSettings.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
    }
    var enabled by remember {
        mutableStateOf(prefs.getBoolean(AppSettings.KEY_COVER_FLOW, true))
    }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == AppSettings.KEY_COVER_FLOW) {
                enabled = prefs.getBoolean(AppSettings.KEY_COVER_FLOW, true)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

data class LibCoverFlowItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val platform: MusicPlatform?,
    val badge: String?,
    val onOpen: () -> Unit,
    /** 我喜欢/抖音收藏本机封面 key (LibLikedCoverStore); null = 平台封面。 */
    val likedCoverKey: String? = null,
    /** 本地歌单自带封面字节; 有则优先于首曲封面 (iOS coverData)。 */
    val coverData: ByteArray? = null,
)

/** iOS CoverFlowMath, ported 1:1. */
private object LibCoverFlowMath {
    /** Horizontal distance between neighbouring cover centres. */
    fun stride(coverSize: Float): Float = coverSize * 0.62f

    fun clampedIndex(index: Int, count: Int): Int =
        if (count <= 0) 0 else index.coerceIn(0, count - 1)

    /** Y rotation: side covers turn toward the centre, saturating. */
    fun rotationDegrees(distance: Float): Float =
        -distance.coerceIn(-2f, 2f) * 32f

    fun scale(distance: Float): Float =
        1f - minOf(kotlin.math.abs(distance), 3f) * 0.09f

    fun opacity(distance: Float): Float =
        1f - minOf(kotlin.math.abs(distance), 4f) * 0.14f

    /**
     * Rubber-banding past either end of the strip, capped at one
     * cover of overshoot: an unbounded rubber band let a stale
     * position (list shrank under it) or a long drag park the strip
     * many covers past the end with nothing centred.
     */
    fun rubberBanded(position: Float, count: Int): Float {
        if (count <= 0 || !position.isFinite()) return 0f
        val last = (count - 1).toFloat()
        return when {
            position < 0f -> (position * 0.35f).coerceAtLeast(-1f)
            position > last ->
                last + ((position - last) * 0.35f).coerceAtMost(1f)
            else -> position
        }
    }

    /** Hard clamp into the strip (no rubber band). */
    fun clampedPosition(position: Float, count: Int): Float =
        if (count <= 0 || !position.isFinite()) {
            0f
        } else {
            position.coerceIn(0f, (count - 1).toFloat())
        }
}

/**
 * 横屏封面流 — landscape library browsing: covers with a floor
 * reflection flip past the centre, a light haptic tick per cover, tap
 * a side cover to centre it, tap the centred cover to open it (iOS
 * CoverFlowView behaviour). Manual drag + snap, same as iOS.
 */

/**
 * 曲目列表页横屏封面流（云盘/收藏/本地/跨平台/已下载/每日推荐/
 * 专辑/歌手/歌单共用）：横屏 + 设置「横屏封面流」开 + 有曲目时
 * 整页换封面墙，点居中封面播放该曲；通知父层删底栏+迷你条。
 * 返回 true 表示已接管整页，调用方直接 return。
 */
@Composable
fun LandscapeTrackCoverFlow(
    title: String,
    tracks: List<Track>,
    play: (List<Track>, Int) -> Unit,
    onBack: () -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    badgeOf: (Track) -> String? = { null },
    subtitleOf: (Track) -> String = { track ->
        listOf(track.artists, track.album)
            .filter { it.isNotBlank() }.joinToString(" · ")
    },
): Boolean {
    val enabled = rememberCoverFlowEnabled()
    val landscape = LocalConfiguration.current.orientation ==
        Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(Unit) {
        onDispose { onCoverFlowActiveChanged(false) }
    }
    if (!enabled || !landscape || tracks.isEmpty()) {
        SideEffect { onCoverFlowActiveChanged(false) }
        return false
    }
    SideEffect { onCoverFlowActiveChanged(true) }
    LibCoverFlowPage(
        items = tracks.mapIndexed { index, track ->
            LibCoverFlowItem(
                id = "${track.key}:$index",
                title = track.title,
                subtitle = subtitleOf(track),
                coverUrl = track.coverUrl,
                platform = if (badgeOf(track) == null) track.platform else null,
                badge = badgeOf(track),
                onOpen = { play(tracks, index) },
            )
        },
        onBack = onBack,
        title = title,
        header = header,
    )
    return true
}

/**
 * 横屏封面流沉浸式：隐藏系统状态栏（时间/电量那条），
 * 边缘滑动可临时唤出、松手自动再藏；离开封面流（转回竖屏/
 * 返回列表）恢复显示。只藏状态栏，导航栏不动。
 * LibCoverFlowPage 是所有封面流的唯一出口且只在横屏出现，
 * 竖屏页面根本不进这里，不受影响。
 */
/** 在屏封面流计数：封面流跳封面流时旧页恢复不能盖掉新页隐藏。 */
private var coverFlowStatusBarHolders = 0

@Composable
private fun HideStatusBarImmersive() {
    val view = LocalView.current
    DisposableEffect(view) {
        var context: Context? = view.context
        while (context is ContextWrapper && context !is Activity) {
            context = context.baseContext
        }
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        coverFlowStatusBarHolders++
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.statusBars())
        onDispose {
            coverFlowStatusBarHolders--
            if (coverFlowStatusBarHolders <= 0) {
                coverFlowStatusBarHolders = 0
                controller?.show(WindowInsetsCompat.Type.statusBars())
                controller?.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            }
        }
    }
}

@Composable
fun LibCoverFlowPage(
    items: List<LibCoverFlowItem>,
    onBack: (() -> Unit)?,
    title: String = t("资料库"),
    header: (@Composable () -> Unit)? = null,
) {
    HideStatusBarImmersive()
    // 封面流是覆盖层：自定义背景时 colorScheme.background 是
    // Transparent，直接用它底下页面（歌单名/列表文字）会透
    // 出来跟封面流标题叠影。自己画背景图+遮罩盖住底下页面，
    // 没自定义背景用不透明页底；顶部标题与底部居中标题各一处。
    val hasCustomBackground = LocalCustomBackground.current != null
    Box(modifier = Modifier.fillMaxSize()) {
    CustomBackgroundBackdrop(modifier = Modifier.fillMaxSize())
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (hasCustomBackground) Color.Transparent
                else LocalOpaquePageBackground.current,
            ),
    ) {
        // 我的页横屏封面流照 iOS：只有「我的」标题+设置齿轮的
        // 导航栏，没有返回（转回竖屏即回列表）；资料库保留返回。
        if (header != null) {
            header()
        } else if (onBack != null) {
            PageHeader(title = title, onBack = onBack)
        } else {
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 2.dp),
            )
        }
        LibCoverFlow(
            items = items,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )
    }
    }
}

@Composable
private fun LibCoverFlow(items: List<LibCoverFlowItem>, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    // Centred position in covers (fractional while dragging), iOS `position`.
    val position = remember { Animatable(0f) }
    // Synchronous drag accumulator; Animatable snaps are async, so
    // reading position.value mid-drag would lag behind the finger.
    var dragPosition by remember {
        androidx.compose.runtime.mutableFloatStateOf(0f)
    }
    var lastHapticIndex by remember { mutableIntStateOf(-1) }
    val centredIndex = LibCoverFlowMath.clampedIndex(
        kotlin.math.round(position.value).toInt(),
        items.size,
    )

    // The list can shrink under a centred position (delete, filter,
    // account switch, refresh): centredIndex was clamped for the
    // label but position itself stayed past the end, so every cover
    // sat >4.5 away, nothing rendered, and dragging rubber-banded
    // around the stale offset. Snap position (and the drag
    // accumulator) back into the strip whenever it falls outside.
    // 换了一整组封面（进另一个歌单/专辑）位置重置回第一张；
    // 同组刷新（首尾 id 不变）不打断当前浏览位置。
    val itemsSignature = remember(items) {
        Triple(items.size, items.firstOrNull()?.id, items.lastOrNull()?.id)
    }
    var lastSignature by remember { mutableStateOf(itemsSignature) }
    LaunchedEffect(itemsSignature) {
        if (itemsSignature != lastSignature) {
            lastSignature = itemsSignature
            position.snapTo(0f)
            dragPosition = 0f
            lastHapticIndex = -1
        }
    }

    LaunchedEffect(items.size) {
        val clamped = LibCoverFlowMath.clampedPosition(
            position.value,
            items.size,
        )
        if (clamped != position.value) {
            position.snapTo(clamped)
        }
        dragPosition = LibCoverFlowMath.clampedPosition(
            dragPosition,
            items.size,
        )
        if (lastHapticIndex >= items.size) {
            lastHapticIndex = items.lastIndex
        }
    }

    // Light tick per cover passed (iOS UISelectionFeedbackGenerator).
    LaunchedEffect(centredIndex) {
        if (lastHapticIndex >= 0 && centredIndex != lastHapticIndex) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        lastHapticIndex = centredIndex
    }

    fun moveTo(index: Int) {
        val target = LibCoverFlowMath.clampedIndex(index, items.size).toFloat()
        dragPosition = target
        scope.launch {
            // iOS spring(response: 0.42, dampingFraction: 0.86).
            position.animateTo(
                target,
                spring(dampingRatio = 0.86f, stiffness = 224f),
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(0.dp))
            .semantics { contentDescription = t("封面流") },
    ) {
        // Size by total column height (cover + reflection + labels
        // ≈ 1.34×cover + 56) so the centred cover never overflows.
        val coverSizeDp = minOf(
            230f,
            maxOf(120f, (maxHeight.value - 56f) / 1.34f),
        ).dp
        val stridePx = with(density) {
            LibCoverFlowMath.stride(coverSizeDp.toPx())
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(items.size, stridePx) {
                    val velocityTracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragPosition = position.value
                            velocityTracker.resetTracking()
                        },
                        onDragEnd = {
                            // Flick velocity carries one extra cover at
                            // most; the snap itself stays predictable.
                            val velocityX = velocityTracker.calculateVelocity().x
                            val flick = (-velocityX * 0.18f / stridePx)
                                .coerceIn(-1f, 1f)
                            // dragPosition is the synchronous
                            // accumulator; position.value lags the
                            // async snaps and snapped back a cover.
                            moveTo(
                                kotlin.math.round(dragPosition + flick).toInt(),
                            )
                        },
                        onDragCancel = {
                            moveTo(kotlin.math.round(dragPosition).toInt())
                        },
                    ) { change, dragAmount ->
                        velocityTracker.addPosition(
                            change.uptimeMillis,
                            change.position,
                        )
                        dragPosition -= dragAmount / stridePx
                        val target = LibCoverFlowMath.rubberBanded(
                            dragPosition,
                            items.size,
                        )
                        scope.launch { position.snapTo(target) }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // 只遍历可见窗口（居中 ±5），不再每帧扫全部封面；
            // 长歌单几百首时每帧 forEachIndexed 是纯浪费。
            val firstVisible = maxOf(
                0, kotlin.math.floor(position.value).toInt() - 5,
            )
            val lastVisible = minOf(
                items.lastIndex, kotlin.math.ceil(position.value).toInt() + 5,
            )
            for (index in firstVisible..lastVisible) {
                val item = items[index]
                val distance = index - position.value
                if (kotlin.math.abs(distance) <= 4.5f) {
                    key("$index:${item.id}") {
                        LibCoverFlowCover(
                            item = item,
                            coverSize = coverSizeDp,
                            distance = distance,
                            modifier = Modifier
                                .offset(
                                    x = with(density) {
                                        (distance * stridePx).toDp()
                                    },
                                )
                                .zIndex(100f - kotlin.math.abs(distance)),
                            onClick = {
                                if (index == centredIndex) {
                                    item.onOpen()
                                } else {
                                    moveTo(index)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibCoverFlowCover(
    item: LibCoverFlowItem,
    coverSize: androidx.compose.ui.unit.Dp,
    distance: Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    Column(
        modifier = modifier
            .graphicsLayer {
                val scale = LibCoverFlowMath.scale(distance)
                scaleX = scale
                scaleY = scale
                alpha = LibCoverFlowMath.opacity(distance)
                rotationY = LibCoverFlowMath.rotationDegrees(distance)
                // iOS perspective 0.55: a short camera distance keeps
                // the 3D turn pronounced.
                cameraDistance = 10f * density.density
            }
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = "${item.title}，${item.subtitle}"
            }
            .padding(bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LibLikedCoverArtwork(
            likedCoverKey = item.likedCoverKey,
            fallbackUrl = item.coverUrl,
            coverData = item.coverData,
            // 封面顶边积雪，只居中那张接 (iOS CoverFlowView
            // snowLandingSurface(enabled: abs(distance) < 0.5)).
            modifier = Modifier
                .size(coverSize)
                .snowLandingSurface(
                    enabled = kotlin.math.abs(distance) < 0.5f,
                ),
            cornerRadius = 14.dp,
            shadowElevation = 10.dp,
        )
        Spacer(Modifier.height(2.dp))
        // Floor reflection: flipped copy fading out under the cover.
        Box(
            modifier = Modifier
                .width(coverSize)
                .height(coverSize * 0.32f)
                .clip(RoundedCornerShape(0.dp))
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.35f),
                                Color.Transparent,
                            ),
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            LibLikedCoverArtwork(
                likedCoverKey = item.likedCoverKey,
                fallbackUrl = item.coverUrl,
                coverData = item.coverData,
                modifier = Modifier
                    // requiredSize: the reflection box is only 0.32×
                    // tall and must clip, not squash, the flipped cover.
                    .requiredSize(coverSize)
                    .graphicsLayer { scaleY = -1f },
                cornerRadius = 14.dp,
                shadowElevation = 0.dp,
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(
            modifier = Modifier
                .width(coverSize + 40.dp)
                .graphicsLayer {
                    alpha = if (kotlin.math.abs(distance) < 0.5f) 1f else 0f
                }
                .offset(y = (-6).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = item.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val platform = item.platform
            if (platform != null) {
                SourceBadge(platform)
            } else if (item.badge != null) {
                Text(
                    text = item.badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 每日推荐 / 音乐云盘 (iOS DailySongsView / CloudView; 入口在资料库，
// 小字全部 iOS 原文）
// ---------------------------------------------------------------------------

@Composable
private fun LibDailyPage(
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        errorMessage = null
        val repository = NeteaseRepository(context)
        if (!repository.isLoggedIn()) {
            // iOS DailySongsView.load guard, verbatim.
            errorMessage = t("登录后才能查看每日推荐")
            loading = false
            return@LaunchedEffect
        }
        try {
            tracks = repository.dailySongs().map { it.toTrack() }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            errorMessage = userFacingMessage(
                e,
                "每日推荐加载失败，请稍后重试",
            )
        }
        loading = false
    }

    if (LandscapeTrackCoverFlow(t("每日推荐"), tracks, play, onBack, onCoverFlowActiveChanged)) return
    PageScaffold(
        title = t("每日推荐"),
        onBack = onBack,
        scrollKey = "scroll-daily",
    ) {
        item {
            PageCaption(t("根据你的音乐口味 · 每天 6:00 更新"))
        }
        when {
            loading && tracks.isEmpty() -> item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            errorMessage != null && tracks.isEmpty() -> item {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LibEmpty(title = errorMessage.orEmpty())
                    TextButton(onClick = { reload++ }) { Text(t("重试"), color = PinelyColors.SpecifiedBlue) }
                }
            }
            tracks.isEmpty() -> item {
                LibEmpty(
                    title = t("暂无每日推荐"),
                    subtitle = t("多听几首歌培养口味，每天 6:00 更新"),
                )
            }
            else -> {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { play(tracks, 0) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.Play,
                            color = MaterialTheme.colorScheme.onSurface,
                            size = 18.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = t("播放全部"),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                item {
                    PageCard {
                        tracks.forEachIndexed { index, track ->
                            LibTrackRow(
                                track = track,
                                showDivider = index != tracks.lastIndex,
                                onClick = { play(tracks, index) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibCloudPage(
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var sizeInfo by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        try {
            val page = NeteaseRepository(context).cloudSongs()
            tracks = page.tracks
            val size = page.sizeBytes
            val maxSize = page.maxSizeBytes
            sizeInfo = if (size != null && maxSize != null && maxSize > 0) {
                // iOS CloudView size line, verbatim format.
                "已使用 ${"%.1f".format(size / 1_073_741_824.0)} GB / " +
                    "${"%.0f".format(maxSize / 1_073_741_824.0)} GB"
            } else {
                null
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Exception) {
            // iOS CloudView.load swallows failure into the empty state.
            tracks = emptyList()
        }
        loading = false
    }

    if (LandscapeTrackCoverFlow(t("音乐云盘"), tracks, play, onBack, onCoverFlowActiveChanged)) return
    PageScaffold(
        title = t("音乐云盘"),
        onBack = onBack,
        scrollKey = "scroll-cloud",
    ) {
        if (sizeInfo != null || tracks.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sizeInfo.orEmpty(),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (tracks.isNotEmpty()) {
                        Row(
                            modifier = Modifier.clickable { play(tracks, 0) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Play,
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 16.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = t("播放全部"),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
        when {
            loading && tracks.isEmpty() -> item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            tracks.isEmpty() -> item {
                LibEmpty(
                    title = t("云盘还没有歌曲"),
                    subtitle = t("在网易云音乐客户端上传的歌曲会出现在这里"),
                )
            }
            else -> item {
                PageCard {
                    tracks.forEachIndexed { index, track ->
                        LibTrackRow(
                            track = track,
                            showDivider = index != tracks.lastIndex,
                            onClick = { play(tracks, index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibPlaylistRow(
    name: String,
    coverUrl: String?,
    badge: String? = null,
    platform: MusicPlatform? = null,
    trackCount: Long,
    showDivider: Boolean = true,
    likedCoverKey: String? = null,
    coverData: ByteArray? = null,
    onClick: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibLikedCoverArtwork(
                likedCoverKey = likedCoverKey,
                fallbackUrl = coverUrl,
                coverData = coverData,
                modifier = Modifier.size(40.dp),
                cornerRadius = 8.dp,
                shadowElevation = 2.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name.ifBlank { t("未命名歌单") },
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (platform != null) {
                        SourceBadge(platform)
                        Spacer(Modifier.width(6.dp))
                    } else if (badge != null) {
                        Text(
                            text = badge,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            // 黑白随深浅 (not a blue exception).
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = "$trackCount 首",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            PinelyIcon(
                glyph = PinelyGlyph.ChevronRight,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 16.dp,
            )
        }
        if (showDivider) PageDivider(startIndent = 76)
    }
}

/**
 * 我喜欢的音乐 (iOS LikedSongsView): platform switcher over each
 * platform's own liked playlist pulled from the server, default tab =
 * 常用音乐软件 (first signed-in platform when the common one is signed
 * out). Header + rows mirror the iOS compact playlist header: cover,
 * title + 首数/播放次数， 播放全部 capsule + download circle +
 * heart/plus circle, then cover/title/VIP/歌手/红心/时长 rows.
 * Device-local hearts merge in behind the platform list; they are
 * never the whole page on their own.
 */
@Composable
fun LikedSongsPage(
    store: LocalStore,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    LibFavoritesPage(store = store, onBack = onBack, play = play, message = message, onCoverFlowActiveChanged = onCoverFlowActiveChanged)
}

@Composable
private fun LibFavoritesPage(
    store: LocalStore,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val cross = remember { LibraryData.favorites(context) }
    val crossList = rememberFlowValue(cross.favorites)
    val clients = remember { LibraryData.clients(context) }
    val platforms = MusicPlatform.entries
    var platformIndex by remember {
        val initial = LikedPlaylists.initialPlatform(
            common = store.commonPlatform,
            signedIn = LikedPlaylists.signedInPlatforms(context, clients),
        )
        mutableIntStateOf(platforms.indexOf(initial).coerceAtLeast(0))
    }
    val platform = platforms[platformIndex]
    // Per-platform results survive tab switches (iOS keeps platformRef);
    // 重试 evicts the current platform's entry and refetches.
    val cache = remember { mutableMapOf<MusicPlatform, LikedPlaylistResult>() }
    var result by remember { mutableStateOf<LikedPlaylistResult?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(platform, reloadKey) {
        val cached = cache[platform]
        if (cached != null) {
            result = cached
            loading = false
            return@LaunchedEffect
        }
        loading = true
        result = null
        val loaded = LikedPlaylists.load(context, platform, clients)
        cache[platform] = loaded
        result = loaded
        loading = false
    }

    val localTracks = remember(crossList, platform, reloadKey) {
        libMergedFavorites(store, cross).filter { it.platform == platform }
    }
    val shown = remember(result, localTracks) {
        LikedPlaylists.merge(result?.tracks.orEmpty(), localTracks)
    }
    val playlist = result?.playlist
    val headerCount = maxOf(
        shown.size.toLong(),
        playlist?.trackCount ?: 0L,
    )
    val coverUrl = playlist?.coverUrl ?: shown.firstOrNull()?.coverUrl

    fun retry() {
        cache.remove(platform)
        reloadKey += 1
    }

    fun removeShown(track: Track) {
        result?.let { current ->
            val updated = current.copy(
                tracks = current.tracks.filterNot { it.key == track.key },
            )
            cache[platform] = updated
            result = updated
        }
    }

    val unlikeInFlight = remember { mutableSetOf<String>() }

    fun onHeart(track: Track) {
        // A platform row stays visible while its unlike syncs; a
        // second tap must not launch a duplicate sync.
        if (!unlikeInFlight.add(track.key)) return
        // Every row here is liked (platform list merged with local
        // hearts), so a tap always unlikes: local stores first, then
        // the same unlike syncs to the track's own platform「我喜欢」
        // and is read back there. A platform row stays visible until
        // the sync lands; on failure it remains, because the platform
        // still has the song.
        val isPlatformTrack = result?.tracks?.any { it.key == track.key } == true
        cross.remove(track)
        if (store.isFavorite(track)) store.toggleFavorite(track)
        if (!isPlatformTrack) removeShown(track)
        message(t("已取消收藏，正在同步到") + track.platform.displayName)
        scope.launch {
            try {
            runCatching {
                LikedPlaylists.setFavorite(context, clients, track, favorite = false)
            }.onSuccess {
                removeShown(track)
                message(track.platform.displayName + t("已取消喜欢并同步"))
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                RunLog.warn(
                    "liked",
                    "${track.platform.displayName}取消喜欢同步失败：《${track.title}》",
                    error,
                )
                message(
                    userFacingMessage(
                        error,
                        t("本机已取消，但同步到") +
                            track.platform.displayName + t("我喜欢失败，刷新后可能恢复"),
                    ),
                )
            }
            } finally {
                unlikeInFlight.remove(track.key)
            }
        }
    }

    fun downloadAll() {
        LibraryData.downloads(context).enqueueAll(shown)
        message(t("已加入下载"))
    }

    fun importOrHeartbeat() {
        if (platform == MusicPlatform.NETEASE) {
            val playlistId = playlist?.id
            if (playlistId == null || shown.isEmpty()) {
                message(t("心动模式暂时不可用"))
            } else {
                scope.launch {
                    val tracks = runCatching {
                        LikedPlaylists.heartbeat(
                            context,
                            playlistId,
                            shown.random(),
                        )
                    }.getOrDefault(emptyList())
                    if (tracks.isEmpty()) {
                        message(t("心动模式暂时不可用"))
                    } else {
                        play(tracks, 0)
                        message(t("已开启心动模式"))
                    }
                }
            }
        } else {
            val (imported, count) = LibraryData
                .localPlaylists(context)
                .importAsLocalPlaylist(
                    name = t("我喜欢的音乐"),
                    intro = "从${platform.displayName}同步导入",
                    tracks = shown,
                )
            message(
                "已导入到本地歌单「${imported.name}」" +
                    "（$count 首）",
            )
        }
    }

    // 我喜欢横屏照 iOS：左上返回圆钮、顶部三平台分段、右上更多，
    // 封面流居中大封面+倒影，下方歌名/歌手/平台胶囊。
    if (LandscapeTrackCoverFlow(
            title = t("我喜欢的音乐"),
            tracks = shown,
            play = play,
            onBack = onBack,
            onCoverFlowActiveChanged = onCoverFlowActiveChanged,
            subtitleOf = { it.artists },
            badgeOf = { t(it.platform.displayName) },
            header = {
                var moreOpen by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant
                                    .copy(alpha = 0.55f),
                            )
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant
                                    .copy(alpha = 0.6f),
                                CircleShape,
                            )
                            .clickable { onBack() },
                        contentAlignment = Alignment.Center,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.ChevronLeft,
                            color = MaterialTheme.colorScheme.onBackground,
                            size = 22.dp,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Row(
                        modifier = Modifier
                            .weight(2.6f)
                            .clip(RoundedCornerShape(50))
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant
                                    .copy(alpha = 0.45f),
                            )
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant
                                    .copy(alpha = 0.6f),
                                RoundedCornerShape(50),
                            )
                            .padding(4.dp),
                    ) {
                        platforms.forEachIndexed { index, item ->
                            val selected = index == platformIndex
                            Text(
                                text = t(item.displayName),
                                fontSize = 14.sp,
                                fontWeight = if (selected) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Normal
                                },
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.surface
                                                .copy(alpha = 0.85f)
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .clickable {
                                        if (index != platformIndex) {
                                            result = cache[platforms[index]]
                                            loading = result == null
                                            platformIndex = index
                                        }
                                    }
                                    .padding(vertical = 9.dp),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Box {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant
                                        .copy(alpha = 0.55f),
                                )
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant
                                        .copy(alpha = 0.6f),
                                    CircleShape,
                                )
                                .clickable { moreOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.More,
                                color = MaterialTheme.colorScheme.onBackground,
                                size = 22.dp,
                            )
                        }
                        SnowfallDropdownMenu(
                            expanded = moreOpen,
                            onDismissRequest = { moreOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(t("播放全部")) },
                                onClick = {
                                    moreOpen = false
                                    if (shown.isNotEmpty()) play(shown, 0)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(t("下载全部")) },
                                onClick = {
                                    moreOpen = false
                                    downloadAll()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (platform == MusicPlatform.NETEASE) {
                                            t("心动模式")
                                        } else {
                                            t("导入到本地歌单")
                                        },
                                    )
                                },
                                onClick = {
                                    moreOpen = false
                                    importOrHeartbeat()
                                },
                            )
                        }
                    }
                }
            },
        )
    ) return
    PageScaffold(
        title = t("我喜欢的音乐"),
        onBack = onBack,
        scrollKey = "scroll-liked",
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(8.dp))
                LibSegmented(
                    options = platforms.map { t(it.displayName) },
                    selectedIndex = platformIndex,
                    modifier = Modifier.fillMaxWidth(),
                ) { index ->
                    if (index != platformIndex) {
                        // Swap in the target tab's cached result (or a
                        // loading state) immediately; never paint the
                        // previous platform's tracks under the new tab.
                        result = cache[platforms[index]]
                        loading = result == null
                        platformIndex = index
                    }
                }
            }
        }
        if (shown.isNotEmpty()) {
            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        // 我喜欢头封面: 长按换本机封面 (三平台各一
                        // 份, 只存本机), 恢复默认回平台封面; 无平
                        // 台封面时红底白心。列表/封面流同步同一份。
                        LibLikedCoverArtwork(
                            likedCoverKey = LibLikedCoverStore
                                .keyForPlatform(platform),
                            fallbackUrl = coverUrl,
                            modifier = Modifier.size(104.dp),
                            cornerRadius = 12.dp,
                            shadowElevation = 8.dp,
                            editable = true,
                            likedPlaceholder = true,
                            message = message,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = t("我喜欢的音乐"),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = buildString {
                                    append(t("%lld 首", headerCount))
                                    val playCount = playlist?.playCount ?: 0L
                                    if (playCount > 0L) {
                                        append(" · ")
                                        append(
                                            t(
                                                "%@ 次播放",
                                                formatPlayCount(playCount),
                                            ),
                                        )
                                    } else if (platform != MusicPlatform.NETEASE) {
                                        append(" · ")
                                        append(t(platform.displayName))
                                    }
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 播放全部 black capsule (white in dark mode).
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.onSurface)
                                .clickable { play(shown, 0) },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Play,
                                color = MaterialTheme.colorScheme.surface,
                                size = 13.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = t("播放全部 (%lld)", shown.size),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.surface,
                                maxLines = 1,
                            )
                        }
                        LibCircleButton(glyph = PinelyGlyph.DownloadCircle) {
                            LibraryData.downloads(context).enqueueAll(shown)
                            message(t("已加入下载"))
                        }
                        if (platform == MusicPlatform.NETEASE) {
                            // 心动模式 (iOS heart circle on the liked list).
                            LibCircleButton(glyph = PinelyGlyph.HeartCircle) {
                                val playlistId = playlist?.id
                                if (playlistId == null) {
                                    message(t("心动模式暂时不可用"))
                                } else {
                                    scope.launch {
                                        val tracks = runCatching {
                                            LikedPlaylists.heartbeat(
                                                context,
                                                playlistId,
                                                shown.random(),
                                            )
                                        }.getOrDefault(emptyList())
                                        if (tracks.isEmpty()) {
                                            message(t("心动模式暂时不可用"))
                                        } else {
                                            play(tracks, 0)
                                            message(t("已开启心动模式"))
                                        }
                                    }
                                }
                            }
                        } else {
                            // QQ/汽水： import into a local playlist (iOS +).
                            LibCircleButton(glyph = PinelyGlyph.Plus) {
                                val (imported, count) = LibraryData
                                    .localPlaylists(context)
                                    .importAsLocalPlaylist(
                                        name = t("我喜欢的音乐"),
                                        intro = "从${platform.displayName}同步导入",
                                        tracks = shown,
                                    )
                                message(
                                    "已导入到本地歌单「${imported.name}」" +
                                        "（$count 首）",
                                )
                            }
                        }
                    }
                    if (result?.state == LikedLoadState.FAILED) {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = result?.errorMessage
                                    ?: t("歌单加载失败"),
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            LibPillButton(text = t("重试"), textColor = PinelyColors.SpecifiedBlue) { retry() }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            itemsIndexed(
                shown,
                key = { index, track -> "liked-$index-${track.key}" },
            ) { index, track ->
                LibLikedTrackRow(
                    track = track,
                    onClick = { play(shown, index) },
                    onHeart = { onHeart(track) },
                )
            }
        } else {
            item {
                when {
                    loading -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    else -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        LibEmpty(
                            title = when (result?.state) {
                                LikedLoadState.SIGNED_OUT -> when (platform) {
                                    MusicPlatform.NETEASE ->
                                        t("登录后查看你喜欢的音乐")
                                    MusicPlatform.QQ ->
                                        t("登录后查看QQ音乐我喜欢的音乐")
                                    MusicPlatform.SODA ->
                                        t("登录后查看汽水音乐我喜欢的音乐")
                                }
                                LikedLoadState.NOT_FOUND -> when (platform) {
                                    MusicPlatform.NETEASE ->
                                        t("未找到网易云音乐「我喜欢」歌单")
                                    MusicPlatform.QQ ->
                                        t("未找到QQ音乐「我喜欢」歌单")
                                    MusicPlatform.SODA ->
                                        t("未找到汽水音乐「我喜欢」歌单")
                                }
                                LikedLoadState.FAILED -> t("歌单加载失败")
                                else -> t("歌单里还没有歌曲")
                            },
                            subtitle = if (
                                result?.state == LikedLoadState.FAILED
                            ) {
                                result?.errorMessage
                            } else {
                                null
                            },
                        )
                        LibPillButton(text = t("重试"), textColor = PinelyColors.SpecifiedBlue) { retry() }
                    }
                }
            }
        }
    }
}

/** 38dp circle action beside 播放全部 (iOS compact header buttons). */
@Composable
private fun LibCircleButton(glyph: PinelyGlyph, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PinelyIcon(
            glyph = glyph,
            color = MaterialTheme.colorScheme.onSurface,
            size = 19.dp,
        )
    }
}

/**
 * Liked-list row at iOS pitch: 44 cover, title + VIP标， 歌手，
 * red heart, fixed-width duration. Every row here is already liked,
 * so the heart is always red (iOS likedHeart).
 */
@Composable
private fun LibLikedTrackRow(
    track: Track,
    onClick: () -> Unit,
    onHeart: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteCover(
            url = track.coverUrl,
            modifier = Modifier.size(44.dp),
            cornerRadius = 8.dp,
            shadowElevation = 3.dp,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.title.ifBlank { t("未知歌曲") },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (track.grey && !track.vip) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (track.vip) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "VIP",
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.8f),
                                shape = RoundedCornerShape(3.dp),
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = track.artists.ifBlank {
                    track.album.ifBlank { track.platform.displayName }
                },
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(onClick = onHeart),
            contentAlignment = Alignment.Center,
        ) {
            PinelyIcon(
                glyph = PinelyGlyph.Heart,
                color = PinelyColors.FavoriteRed,
                size = 17.dp,
            )
        }
        if (track.durationMs > 0L) {
            Text(
                text = formatDuration(track.durationMs),
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(36.dp),
            )
        } else {
            Spacer(Modifier.width(36.dp))
        }
    }
}

@Composable
private fun LibCrossFavoritesPage(
    store: LocalStore,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val cross = remember { LibraryData.favorites(context) }
    val crossList = rememberFlowValue(cross.favorites)
    val clients = remember { LibraryData.clients(context) }
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    val shown = remember(crossList, reloadKey) {
        libMergedFavorites(store, cross)
    }

    if (LandscapeTrackCoverFlow(t("跨平台收藏"), shown, play, onBack, onCoverFlowActiveChanged)) return
    PageScaffold(
        title = t("跨平台收藏"),
        onBack = onBack,
        scrollKey = "scroll-cross-favorites",
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${shown.size} 首",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    LibPillButton(
                        text = t("播放全部"),
                        glyph = PinelyGlyph.Play,
                        filled = true,
                        enabled = shown.isNotEmpty(),
                    ) { play(shown, 0) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (shown.isEmpty()) {
            item { LibEmpty(title = t("还没有跨平台收藏")) }
        } else {
            item {
                PageCard {
                    shown.forEachIndexed { index, track ->
                        LibTrackRow(
                            track = track,
                            subtitle = listOf(
                                track.artists,
                                track.platform.displayName,
                            ).filter { it.isNotBlank() }.joinToString(" · "),
                            showDivider = index != shown.lastIndex,
                            onClick = { play(shown, index) },
                            trailing = {
                                LibIconButton(
                                    glyph = PinelyGlyph.Heart,
                                    color = PinelyColors.FavoriteRed,
                                    size = 20,
                                ) {
                                    cross.remove(track)
                                    if (store.isFavorite(track)) {
                                        store.toggleFavorite(track)
                                    }
                                    reloadKey += 1
                                    message(
                                        t("已取消收藏，正在同步到") +
                                            track.platform.displayName,
                                    )
                                    scope.launch {
                                        runCatching {
                                            LikedPlaylists.setFavorite(
                                                context, clients, track,
                                                favorite = false,
                                            )
                                        }.onSuccess {
                                            message(
                                                track.platform.displayName +
                                                    t("已取消喜欢并同步"),
                                            )
                                        }.onFailure { error ->
                                            if (error is
                                                kotlinx.coroutines.CancellationException
                                            ) {
                                                throw error
                                            }
                                            RunLog.warn(
                                                "liked",
                                                "${track.platform.displayName}" +
                                                    "取消喜欢同步失败：《${track.title}》",
                                                error,
                                            )
                                            message(
                                                userFacingMessage(
                                                    error,
                                                    t("本机已取消，但同步到") +
                                                        track.platform.displayName +
                                                        t("我喜欢失败"),
                                                ),
                                            )
                                        }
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

// ---------------------------------------------------------------------------
// 听歌报告 (iOS ListeningReportView)
// 口径：网易云/QQ 只显示平台同步、不叠加本机统计，同步不到显示
// 暂无同步、不拿本机统计冒充。汽水 = 平台同步 + 本机统计，分开标注。
// ---------------------------------------------------------------------------

@Composable
fun ListeningReportPage(
    clients: Map<MusicPlatform, PlatformClient>,
    onBack: () -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    var period by rememberSaveable(key = "report-period") {
        mutableStateOf(ListeningPeriod.WEEK)
    }
    var platforms by remember { mutableStateOf<List<PlatformListening>>(emptyList()) }
    var syncing by remember { mutableStateOf(true) }
    var detailPlatform by rememberSaveable(key = "report-detail-platform") {
        mutableStateOf<MusicPlatform?>(null)
    }
    var backupVersion by remember { mutableIntStateOf(0) }
    PinelyBackHandler(enabled = detailPlatform != null) { detailPlatform = null }

    val reportScope = rememberCoroutineScope()
    val statsExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(
            "application/json",
        ),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        reportScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = LibraryData.stats(context).exportBackup()
                    context.contentResolver.openOutputStream(uri)
                        ?.use { out -> out.write(bytes) }
                        ?: throw IllegalStateException("写不进这个文件")
                }.isSuccess
            }
            message(if (ok) t("备份文件已导出") else t("导出失败，换个位置再试"))
        }
    }
    val statsImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        reportScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 64 MB ceiling: a backup past that is not a
                    // Pinely stats file; never read it whole.
                    val bytes = context.contentResolver
                        .openInputStream(uri)
                        ?.use { it.libReadBytesLimited(64 * 1024 * 1024) }
                        ?: throw IllegalStateException("读不到这个文件")
                    LibraryData.stats(context).importBackup(bytes)
                }
            }
            result.onSuccess { added ->
                backupVersion += 1
                message(
                    if (added > 0) {
                        "已导入 $added 条听歌记录"
                    } else {
                        "这份备份已经导入过了"
                    },
                )
            }.onFailure { error ->
                message(
                    userFacingMessage(
                        error,
                        "导入失败，这不是 Pinely 本机听歌统计备份文件",
                    ),
                )
            }
        }
    }

    LaunchedEffect(period, backupVersion) {
        syncing = true
        val neteaseWeb = NeteaseWebClient(context)
        val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
        val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
        val signedIn = mutableSetOf<MusicPlatform>()
        if (neteaseWeb.isLoggedIn) signedIn.add(MusicPlatform.NETEASE)
        if (qq?.isLoggedIn() == true) signedIn.add(MusicPlatform.QQ)
        if (soda?.isLoggedIn() == true) signedIn.add(MusicPlatform.SODA)
        val uid = if (MusicPlatform.NETEASE in signedIn) {
            runCatching { NeteaseRepository(context).account()?.userId }
                .getOrNull()?.takeIf { it > 0 }
        } else {
            null
        }
        val fetcher = ListeningReportFetcher(
            netease = NeteaseExtras(neteaseWeb),
            syncedRowsProvider = { platform, forPeriod ->
                when (platform) {
                    MusicPlatform.QQ -> {
                        val rows = qq?.recentPlays().orEmpty()
                            .filter { it.plays > 0 }
                        val fromMs = LocalListeningStatsStore
                            .periodStartMs(forPeriod, System.currentTimeMillis())
                        rows.filter { row ->
                            when {
                                forPeriod == ListeningPeriod.ALL -> true
                                row.playedAtMs == null -> false
                                else -> row.playedAtMs >= fromMs
                            }
                        }.map { it.track to it.plays }
                            .takeIf { it.isNotEmpty() }
                    }
                    MusicPlatform.SODA -> soda?.recentPlayCounts(
                        // WEEK 只算本周播过的行 (计数仍是累计,
                        // 数据层 cumulative 标注); ALL 不限。
                        fromMs = if (forPeriod == ListeningPeriod.WEEK) {
                            LocalListeningStatsStore.periodStartMs(
                                forPeriod, System.currentTimeMillis(),
                            )
                        } else {
                            null
                        },
                    )
                    MusicPlatform.NETEASE -> null
                }
            },
        )
        val synced = runCatching {
            fetcher.fetchSynced(
                period = period,
                neteaseUid = uid,
                qqSignedIn = MusicPlatform.QQ in signedIn,
                sodaSignedIn = MusicPlatform.SODA in signedIn,
            )
        }.getOrDefault(emptyMap())
        val local = LibraryData.stats(context).platformReports(period)
        platforms = ListeningReportSync.combine(local, synced, signedIn)
        syncing = false
    }

    val detail = platforms.firstOrNull { it.platform == detailPlatform }
    if (detail != null) {
        LibReportDetailPage(
            platform = detail,
            period = period,
            onBack = { detailPlatform = null },
        )
        return
    }

    val total = ListeningReportSync.total(platforms)
    val periods = ListeningPeriod.entries

    PageScaffold(
        title = t("听歌报告"),
        onBack = onBack,
        scrollKey = "scroll-report",
        trailing = {
            if (syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(4.dp))
            }
            // iOS toolbar ShareLink（分享听歌报告）: renders the summary
            // card to a PNG and shares it; text fallback if the image
            // path fails. Hidden until there is something to share
            // (iOS renderShareCard returns nil at playCount == 0).
            if (total.playCount > 0) {
                TextButton(
                    onClick = {
                        reportScope.launch {
                            val shared = withContext(Dispatchers.IO) {
                                runCatching {
                                    libShareReportCard(
                                        context, period, total, platforms,
                                    )
                                }.isSuccess
                            }
                            if (!shared) {
                                runCatching {
                                    val text = libReportShareText(
                                        period, total, platforms,
                                    )
                                    val intent = Intent(Intent.ACTION_SEND)
                                        .apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                    context.startActivity(
                                        Intent.createChooser(
                                            intent, t("分享听歌报告"),
                                        ),
                                    )
                                }
                                // No invented failure toast: iOS
                                // ShareLink has no failure text.
                            }
                        }
                    },
                ) {
                    Text(
                        text = t("分享"),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                LibSegmented(
                    options = periods.map { it.title },
                    selectedIndex = periods.indexOf(period),
                    modifier = Modifier.fillMaxWidth(),
                ) { period = periods[it] }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (syncing && platforms.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        } else if (total.playCount == 0 && platforms.none { it.isSignedIn } && !syncing) {
            item {
                LibEmpty(
                    title = t("这段时间还没有听歌记录"),
                    subtitle = t("播放一些音乐，报告会从这里开始统计"),
                )
            }
        } else {
            item {
                Spacer(Modifier.height(8.dp))
                PageCard {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Wave,
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 18.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "听歌报告 · ${period.title}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Pinely",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = libReportDuration(total.totalSeconds),
                            fontSize = 29.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            LibReportStat(
                                value = "${total.playCount}",
                                // QQ/汽水计数是平台累计, 不是本期
                                // 增量: cumulative 时标累计次数。
                                label = t(
                                    if (total.cumulative) {
                                        "累计次数"
                                    } else {
                                        "播放次数"
                                    },
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            LibReportStat(
                                value = "${total.distinctTracks}",
                                label = t("听过的歌曲"),
                                modifier = Modifier.weight(1f),
                            )
                            LibReportStat(
                                value = total.topArtists.firstOrNull()?.name ?: "—",
                                label = t("最常听的歌手"),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        total.topTracks.firstOrNull()?.let { top ->
                            Spacer(Modifier.height(16.dp))
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RemoteCover(
                                    url = top.track.coverUrl,
                                    modifier = Modifier.size(40.dp),
                                    cornerRadius = 8.dp,
                                    shadowElevation = 2.dp,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = t("最常听"),
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${top.track.title} · ${top.track.artists}",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${top.plays} 次",
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            item { PageSectionHeader(t("各平台听歌时长")) }
            item {
                PageCard {
                    platforms.forEachIndexed { index, platform ->
                        val signedOutEmpty = !platform.isSignedIn &&
                            platform.report.playCount == 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (signedOutEmpty) {
                                        message(
                                            "登录入口在「我的」页，" +
                                                "登录${platform.displayName}后这里会同步听歌数据",
                                        )
                                    } else {
                                        detailPlatform = platform.platform
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinelyIcon(
                                glyph = when (platform.platform) {
                                    MusicPlatform.NETEASE -> PinelyGlyph.MusicNote
                                    MusicPlatform.QQ -> PinelyGlyph.HeartCircle
                                    MusicPlatform.SODA -> PinelyGlyph.Droplet
                                },
                                color = MaterialTheme.colorScheme.onSurface,
                                size = 20.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = platform.displayName,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = when {
                                        signedOutEmpty -> t("未登录 · 去登录")
                                        // 空报告标签走数据层
                                        // (ListeningSource.NONE =
                                        // 暂无同步), 不在 UI 硬编码
                                        // 另一套说法。
                                        platform.report.playCount == 0 ->
                                            t(platform.source.label)
                                        platform.cumulativeCounts ->
                                            t(platform.source.label) +
                                                " · 累计次数"
                                        else -> platform.source.label
                                    },
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = libReportDuration(
                                        platform.report.totalSeconds,
                                    ),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${platform.report.playCount} 次",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            PinelyIcon(
                                glyph = PinelyGlyph.ChevronRight,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 16.dp,
                            )
                        }
                        if (index != platforms.lastIndex) {
                            PageDivider(startIndent = 54)
                        }
                    }
                }
            }
            item {
                PageCaption(
                    "平台同步的时长按播放次数 × 歌曲长度估算；网易云音乐和 QQ音乐只显示平台同步" +
                        "（Pinely 播放已计入），同步不到时显示暂无同步、不拿本机统计冒充；" +
                        "汽水音乐再加上 Pinely 本机统计，合计为两者相加，" +
                        "本机播放若已同步到平台可能重复计算。",
                )
            }
            if (total.topTracks.isNotEmpty()) {
                item { PageSectionHeader(t("常听歌曲")) }
                item {
                    LibTwoColumnCard(total.topTracks) { index, ranked, showDivider ->
                        LibRankedTrackRow(
                            index = index,
                            track = ranked.track,
                            plays = ranked.plays,
                            showDivider = showDivider,
                        )
                    }
                }
            }
            if (total.topArtists.isNotEmpty()) {
                item { PageSectionHeader(t("常听歌手")) }
                item {
                    LibTwoColumnCard(total.topArtists) { index, artist, showDivider ->
                        LibRankedArtistRow(
                            index = index,
                            name = artist.name,
                            plays = artist.plays,
                            seconds = artist.seconds,
                            showDivider = showDivider,
                        )
                    }
                }
            }
        }
            // 本机统计备份 (iOS ListeningReportView section + footer).
            item { PageSectionHeader(t("本机统计备份")) }
            item {
                PageCard {
                    PageRow(
                        title = t("导出本机统计备份"),
                        glyph = PinelyGlyph.Swap,
                        showChevron = false,
                        onClick = {
                            statsExportLauncher.launch(
                                "pinely-listening-stats.json",
                            )
                        },
                    )
                    PageRow(
                        title = t("导入本机统计备份"),
                        glyph = PinelyGlyph.DownloadCircle,
                        showChevron = false,
                        showDivider = false,
                        onClick = {
                            statsImportLauncher.launch(arrayOf("*/*"))
                        },
                    )
                }
                PageCaption(
                    t(
                        "把这台设备上的本机听歌记录导出成备份文件，换设备后在新设备导入即可合并；" +
                            "重复导入同一文件不会重复计算。",
                    ),
                )
            }
    }
}

/**
 * Renders the iOS ListeningReportShareCard content to a PNG in cache
 * and opens the system share sheet (iOS renderShareCard). Monochrome
 * black card / white text per the 黑白 rule; labels are iOS verbatim.
 * Throws on failure so the caller can fall back to text sharing.
 */
private fun libShareReportCard(
    context: Context,
    period: ListeningPeriod,
    total: ListeningReport,
    platforms: List<PlatformListening>,
) {
    val width = 1080
    val played = platforms.filter { it.report.playCount > 0 }
    val top = total.topTracks.firstOrNull()
    val height = 720 +
        (if (played.size > 1) 150 else 0) +
        (if (top != null) 170 else 0)
    val bitmap = android.graphics.Bitmap.createBitmap(
        width, height, android.graphics.Bitmap.Config.ARGB_8888,
    )
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG,
    ).apply { color = android.graphics.Color.WHITE }
    val pad = 72f
    var y = 120f

    paint.textSize = 44f
    paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
    canvas.drawText("听歌报告 · ${period.title}", pad, y, paint)
    paint.textAlign = android.graphics.Paint.Align.RIGHT
    paint.textSize = 40f
    canvas.drawText("Pinely", width - pad, y, paint)
    paint.textAlign = android.graphics.Paint.Align.LEFT

    y += 150f
    paint.textSize = 104f
    canvas.drawText(libReportDuration(total.totalSeconds), pad, y, paint)

    y += 120f
    val stats = buildList {
        add("${total.playCount}" to "播放次数")
        add("${total.distinctTracks}" to "听过的歌曲")
        total.topArtists.firstOrNull()?.let { add(it.name to "最常听的歌手") }
    }
    val columnWidth = (width - pad * 2) / stats.size
    stats.forEachIndexed { index, (value, label) ->
        val x = pad + columnWidth * index
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.textSize = 52f
        val clipped = if (paint.measureText(value) > columnWidth - 24f) {
            var text = value
            while (text.isNotEmpty() &&
                paint.measureText("$text…") > columnWidth - 24f
            ) {
                text = text.dropLast(1)
            }
            "$text…"
        } else {
            value
        }
        canvas.drawText(clipped, x, y, paint)
        paint.typeface = android.graphics.Typeface.DEFAULT
        paint.textSize = 34f
        paint.alpha = 190
        canvas.drawText(label, x, y + 52f, paint)
        paint.alpha = 255
    }
    y += 52f

    if (played.size > 1) {
        y += 130f
        val platformWidth = (width - pad * 2) / played.size
        played.forEachIndexed { index, platform ->
            val x = pad + platformWidth * index
            paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
            paint.textSize = 44f
            canvas.drawText(
                libReportDuration(platform.report.totalSeconds), x, y, paint,
            )
            paint.typeface = android.graphics.Typeface.DEFAULT
            paint.textSize = 34f
            paint.alpha = 190
            canvas.drawText(platform.displayName, x, y + 52f, paint)
            paint.alpha = 255
        }
        y += 52f
    }

    if (top != null) {
        y += 110f
        paint.typeface = android.graphics.Typeface.DEFAULT
        paint.textSize = 34f
        paint.alpha = 190
        canvas.drawText("最常听", pad, y, paint)
        paint.alpha = 255
        y += 58f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.textSize = 42f
        val line = "${top.track.title} · ${top.track.artists}"
        val maxWidth = width - pad * 2 - 160f
        val clipped = if (paint.measureText(line) > maxWidth) {
            var text = line
            while (text.isNotEmpty() &&
                paint.measureText("$text…") > maxWidth
            ) {
                text = text.dropLast(1)
            }
            "$text…"
        } else {
            line
        }
        canvas.drawText(clipped, pad, y, paint)
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        paint.typeface = android.graphics.Typeface.DEFAULT
        canvas.drawText("${top.plays} 次", width - pad, y, paint)
        paint.textAlign = android.graphics.Paint.Align.LEFT
    }

    val dir = File(context.cacheDir, "shared-reports").apply { mkdirs() }
    val file = File(dir, "pinely-listening-report-${period.name.lowercase()}.png")
    file.outputStream().use { out ->
        check(
            bitmap.compress(
                android.graphics.Bitmap.CompressFormat.PNG, 100, out,
            ),
        ) { "分享图生成失败" }
    }
    bitmap.recycle()
    val uri = FileProvider.getUriForFile(
        context, "${context.packageName}.fileprovider", file,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, t("分享听歌报告")))
}

/** Plain-text version of the share card, used when image sharing fails. */
private fun libReportShareText(
    period: ListeningPeriod,
    total: ListeningReport,
    platforms: List<PlatformListening>,
): String = buildString {
    appendLine("听歌报告 · ${period.title}")
    appendLine(libReportDuration(total.totalSeconds))
    appendLine("播放次数 ${total.playCount} · 听过的歌曲 ${total.distinctTracks}")
    total.topArtists.firstOrNull()?.let {
        appendLine("最常听的歌手 ${it.name}")
    }
    val played = platforms.filter { it.report.playCount > 0 }
    if (played.size > 1) {
        appendLine(
            played.joinToString(" · ") {
                "${it.displayName} ${libReportDuration(it.report.totalSeconds)}"
            },
        )
    }
    total.topTracks.firstOrNull()?.let { top ->
        appendLine("最常听 ${top.track.title} · ${top.track.artists}（${top.plays} 次）")
    }
    append("Pinely")
}

@Composable
private fun LibReportStat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = value,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LibRankedTrackRow(
    index: Int,
    track: Track,
    plays: Int,
    showDivider: Boolean,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${index + 1}",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(28.dp),
            )
            RemoteCover(
                url = track.coverUrl,
                modifier = Modifier.size(40.dp),
                cornerRadius = 8.dp,
                shadowElevation = 2.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title.ifBlank { t("未知歌曲") },
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artists,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "$plays 次",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showDivider) PageDivider(startIndent = 104)
    }
}

@Composable
private fun LibRankedArtistRow(
    index: Int,
    name: String,
    plays: Int,
    seconds: Int,
    showDivider: Boolean,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${index + 1}",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(28.dp),
            )
            Text(
                text = name,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$plays 次 · ${libReportDuration(seconds)}",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showDivider) PageDivider(startIndent = 48)
    }
}

@Composable
private fun LibReportDetailPage(
    platform: PlatformListening,
    period: ListeningPeriod,
    onBack: () -> Unit,
) {
    val report: ListeningReport = platform.report
    PageScaffold(
        title = platform.displayName,
        onBack = onBack,
        scrollKey = "scroll-report-${platform.platform.name}",
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            PageCard {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "${platform.displayName} · ${period.title}",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = libReportDuration(report.totalSeconds),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (report.cumulative) {
                            "累计次数 ${report.playCount} 次 · " +
                                "${report.distinctTracks} 首歌曲"
                        } else {
                            "${report.playCount} 次播放 · " +
                                "${report.distinctTracks} 首歌曲"
                        },
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val synced = platform.syncedReport
                    val local = platform.localReport
                    if (synced != null && local != null) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "平台同步 ${libReportDuration(synced.totalSeconds)}" +
                                " · ${synced.playCount} 次",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "本机统计 ${libReportDuration(local.totalSeconds)}" +
                                " · ${local.playCount} 次",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "合计为两者相加；本机播放若已同步到平台可能重复计算。" +
                                "平台同步时长按播放次数 × 歌曲长度估算",
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (synced != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = t("时长按播放次数 × 歌曲长度估算"),
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (report.playCount == 0) {
            item {
                LibEmpty(
                    title = t("这段时间还没有听歌记录"),
                    subtitle = when {
                        !platform.isSignedIn ->
                            "登录后可同步这个平台的听歌数据"
                        // 网易云/QQ 空报告是同步不到，不是没播过。
                        platform.platform != MusicPlatform.SODA ->
                            "暂无同步到的听歌记录"
                        else -> "在这个平台播放一些音乐，报告会从这里开始统计"
                    },
                )
            }
        } else {
            if (report.topTracks.isNotEmpty()) {
                item { PageSectionHeader(t("常听歌曲")) }
                item {
                    PageCard {
                        report.topTracks.forEachIndexed { index, ranked ->
                            LibRankedTrackRow(
                                index = index,
                                track = ranked.track,
                                plays = ranked.plays,
                                showDivider = index != report.topTracks.lastIndex,
                            )
                        }
                    }
                }
            }
            if (report.topArtists.isNotEmpty()) {
                item { PageSectionHeader(t("常听歌手")) }
                item {
                    PageCard {
                        report.topArtists.forEachIndexed { index, artist ->
                            LibRankedArtistRow(
                                index = index,
                                name = artist.name,
                                plays = artist.plays,
                                seconds = artist.seconds,
                                showDivider = index != report.topArtists.lastIndex,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 歌曲评论 (iOS SongCommentsColumn: same song matched on the three
// platforms, comments merged, each row tagged with its source platform.
// Read-only — no data-layer endpoint exists for posting a comment.)
// ---------------------------------------------------------------------------

private fun libNormalizeForMatch(text: String): String {
    val builder = StringBuilder()
    var depth = 0
    for (character in text.lowercase()) {
        when {
            character == '（' || character == '(' -> depth += 1
            character == '）' || character == ')' -> depth = maxOf(0, depth - 1)
            depth == 0 && (character.isLetterOrDigit()) -> builder.append(character)
        }
    }
    return builder.toString()
}

/** iOS PlaybackSourceMatcher.score; null = no match. */
private fun libMatchScore(wanted: Track, candidate: Track): Int? {
    val wantedTitle = libNormalizeForMatch(wanted.title)
    val title = libNormalizeForMatch(candidate.title)
    if (wantedTitle.isEmpty() || title.isEmpty()) return null
    var score = when {
        title == wantedTitle -> 100
        title.contains(wantedTitle) || wantedTitle.contains(title) -> 70
        else -> return null
    }
    val wantedArtist = libNormalizeForMatch(wanted.artists)
    val artist = libNormalizeForMatch(candidate.artists)
    if (wantedArtist.isNotEmpty() && artist.isNotEmpty()) {
        score += when {
            artist == wantedArtist -> 40
            artist.contains(wantedArtist) || wantedArtist.contains(artist) -> 25
            else -> {
                val parts = wanted.artists
                    .split('/', '、', ',', '&')
                    .map { libNormalizeForMatch(it) }
                    .filter { it.isNotEmpty() }
                if (parts.none { artist.contains(it) }) return null
                15
            }
        }
    }
    if (wanted.durationMs > 0 && candidate.durationMs > 0) {
        val diff = kotlin.math.abs(wanted.durationMs - candidate.durationMs)
        if (diff > 15_000L) return null
        score += if (diff <= 3_000L) 20 else 5
    }
    return score
}

private data class LibCommentFetch(
    val comments: List<SongComment>,
    val total: Int,
    val more: Boolean,
)

@Composable
fun CommentsPage(
    track: Track,
    clients: Map<MusicPlatform, PlatformClient>,
    onBack: () -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLocal = track.id.startsWith("content://") || track.id.startsWith("file://")
    var comments by remember(track.key) { mutableStateOf<List<SongComment>>(emptyList()) }
    var total by remember(track.key) { mutableIntStateOf(0) }
    var sortMode by remember { mutableStateOf(CommentSortMode.HOT) }
    var loading by remember(track.key) { mutableStateOf(!isLocal) }
    var loadingMore by remember { mutableStateOf(false) }
    var failed by remember(track.key) { mutableStateOf(false) }
    var matched by remember(track.key) {
        mutableStateOf<Map<MusicPlatform, Track>>(emptyMap())
    }
    var pages by remember(track.key) {
        mutableStateOf<Map<MusicPlatform, Int>>(emptyMap())
    }
    var exhausted by remember(track.key) {
        mutableStateOf<Set<MusicPlatform>>(emptySet())
    }
    var reloadKey by remember { mutableIntStateOf(0) }

    suspend fun fetchPage(
        platform: MusicPlatform,
        matchedTrack: Track,
        page: Int,
    ): LibCommentFetch {
        val pageSize = 20
        return when (platform) {
            MusicPlatform.NETEASE -> {
                val id = matchedTrack.id.toLongOrNull()
                    ?: return LibCommentFetch(emptyList(), 0, false)
                val result = NeteaseExtras(NeteaseWebClient(context))
                    .songComments(id, limit = pageSize, offset = page * pageSize)
                val rows = if (page == 0) {
                    result.hotComments + result.comments
                } else {
                    result.comments
                }
                LibCommentFetch(rows, result.total, result.more)
            }
            MusicPlatform.QQ -> {
                val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
                    ?: return LibCommentFetch(emptyList(), 0, false)
                val result = qq.comments(matchedTrack, page, pageSize)
                LibCommentFetch(
                    comments = result.comments.map { comment ->
                        SongComment(
                            commentId = comment.id.toLongOrNull()
                                ?: comment.id.hashCode().toLong(),
                            nickname = comment.author,
                            avatarUrl = comment.avatarUrl,
                            content = comment.content,
                            timeMs = comment.timeMs ?: 0L,
                            likedCount = comment.likedCount,
                            platform = MusicPlatform.QQ,
                        )
                    },
                    total = result.total,
                    more = result.hasMore,
                )
            }
            MusicPlatform.SODA -> {
                val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
                    ?: return LibCommentFetch(emptyList(), 0, false)
                val result = soda.comments(matchedTrack, page, pageSize)
                    ?: return LibCommentFetch(emptyList(), 0, false)
                LibCommentFetch(
                    comments = result.comments.map { comment ->
                        SongComment(
                            commentId = comment.id.toLongOrNull()
                                ?: comment.id.hashCode().toLong(),
                            nickname = comment.author,
                            avatarUrl = comment.avatarUrl,
                            content = comment.content,
                            timeMs = comment.timeMs,
                            likedCount = comment.likedCount
                                .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                            platform = MusicPlatform.SODA,
                        )
                    },
                    total = result.total,
                    more = result.hasMore,
                )
            }
        }
    }

    suspend fun fetchPages(firstPage: Boolean) {
        val collected = mutableListOf<SongComment>()
        var collectedTotal = 0
        var failures = 0
        val nextPages = pages.toMutableMap()
        val nextExhausted = exhausted.toMutableSet()
        for (platform in MusicPlatform.entries) {
            if (platform in nextExhausted) continue
            val matchedTrack = matched[platform] ?: continue
            val page = nextPages[platform] ?: 0
            val result = runCatching { fetchPage(platform, matchedTrack, page) }
            val fetched = result.getOrNull()
            if (fetched == null) {
                nextExhausted.add(platform)
                failures += 1
                continue
            }
            collected.addAll(fetched.comments)
            if (firstPage) collectedTotal += fetched.total
            nextPages[platform] = page + 1
            if (!fetched.more || fetched.comments.isEmpty()) {
                nextExhausted.add(platform)
            }
        }
        pages = nextPages
        exhausted = nextExhausted
        if (firstPage) {
            total = collectedTotal
            comments = CommentSortMode.merged(emptyList(), collected)
            failed = comments.isEmpty() && failures > 0
        } else {
            comments = CommentSortMode.merged(comments, collected)
        }
    }

    LaunchedEffect(track.key, reloadKey) {
        if (isLocal) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val found = mutableMapOf<MusicPlatform, Track>()
        for (platform in MusicPlatform.entries) {
            if (platform == track.platform) {
                found[platform] = track
            } else {
                val client = clients[platform] ?: continue
                val candidates = runCatching {
                    client.search("${track.title} ${track.artists}")
                }.getOrDefault(emptyList())
                val best = candidates
                    .mapNotNull { candidate ->
                        libMatchScore(track, candidate)?.let { candidate to it }
                    }
                    .maxByOrNull { it.second }
                    ?.first
                if (best != null) found[platform] = best
            }
        }
        matched = found
        pages = emptyMap()
        exhausted = MusicPlatform.entries.filter { it !in found }.toSet()
        fetchPages(firstPage = true)
        loading = false
    }

    val displayed = CommentSortMode.sorted(comments, sortMode)
    val hasMore = matched.keys.any { it !in exhausted }

    // 评论是单独全屏页（无底栏/迷你条），底部只留小空白。
    PageScaffold(
        title = t("歌曲评论"),
        onBack = onBack,
        bottomSpace = 24.dp,
        scrollKey = "scroll-comments-${track.key}",
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title.ifBlank { t("未知歌曲") },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (total > 0) {
                                "${track.artists} · $total 条"
                            } else {
                                track.artists
                            },
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    LibSegmented(
                        options = listOf(t("热门"), t("最新")),
                        selectedIndex = if (sortMode == CommentSortMode.HOT) 0 else 1,
                        modifier = Modifier.width(116.dp),
                    ) { index ->
                        sortMode = if (index == 0) {
                            CommentSortMode.HOT
                        } else {
                            CommentSortMode.LATEST
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        when {
            isLocal -> item {
                LibEmpty(
                    title = t("本地歌曲没有评论"),
                    subtitle = t("评论来自网易云音乐、QQ音乐与汽水音乐"),
                )
            }
            loading && comments.isEmpty() -> item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = t("评论加载中…"),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            failed && comments.isEmpty() -> item {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LibEmpty(title = t("评论加载失败"))
                    LibPillButton(text = t("重试"), textColor = PinelyColors.SpecifiedBlue) { reloadKey += 1 }
                }
            }
            comments.isEmpty() -> item {
                LibEmpty(
                    title = t("还没有评论"),
                    subtitle = t("来听这首歌的人还没有留下评论"),
                )
            }
            else -> {
                item {
                    PageCard {
                        displayed.forEachIndexed { index, comment ->
                            LibCommentRow(comment)
                            if (index != displayed.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 62.dp, end = 20.dp),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    }
                }
                if (hasMore) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            LibPillButton(
                                text = if (loadingMore) t("加载中…") else t("加载更多评论"),
                                enabled = !loadingMore,
                            ) {
                                loadingMore = true
                                scope.launch {
                                    fetchPages(firstPage = false)
                                    loadingMore = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibCommentRow(comment: SongComment) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        AvatarImage(url = comment.avatarUrl, size = 28.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = comment.nickname.ifBlank {
                        when (comment.platform) {
                            MusicPlatform.NETEASE -> t("网易云用户")
                            MusicPlatform.QQ -> t("QQ音乐用户")
                            MusicPlatform.SODA -> t("汽水音乐用户")
                        }
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val whenText = libRelativeTime(comment.timeMs)
                if (whenText.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = whenText,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (comment.likedCount > 0) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Heart,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 12.dp,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "${comment.likedCount}",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val replied = comment.repliedTo.firstOrNull {
                it.content.isNotEmpty()
            }
            if (replied != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "回复 ${replied.nickname}：${replied.content}",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(8.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = comment.content,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Row {
                Spacer(Modifier.weight(1f))
                Text(
                    text = comment.sourceDisplayName,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 本地聚合歌单 (iOS LocalPlaylistsView)
// ---------------------------------------------------------------------------

@Composable
private fun LibPlaylistCover(playlist: LocalAggregatePlaylist, size: Int = 52, cornerRadius: Int = 8) {
    val bitmap = remember(playlist.id, playlist.coverData?.size) {
        playlist.coverData?.let { bytes ->
            libDecodeCoverBitmap(bytes)
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(cornerRadius.dp)),
        )
    } else {
        RemoteCover(
            url = playlist.entries.firstOrNull()?.track?.coverUrl,
            modifier = Modifier.size(size.dp),
            cornerRadius = cornerRadius.dp,
            shadowElevation = 3.dp,
        )
    }
}

/**
 * 我的歌单 (iOS LocalPlaylistsView): 本地歌单常驻置顶，then
 * 常用音乐软件's platform section, then the other platforms. Platform playlists
 * are read-only sync (view / play / 导入到本地歌单）; only local
 * playlists are deletable or multi-selectable, and the platform
 * sections hide while selecting, exactly like iOS.
 *
 * [openPlatformPlaylist] is the host's full playlist-detail opener
 * (LibraryPage passes it). The 我的页 entry in PinelyApp does not
 * inject one yet, so a null opener falls back to the in-page detail
 * below instead of a dead row.
 */
@Composable
fun LocalPlaylistsPage(
    store: LocalStore,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    openPlatformPlaylist: ((Playlist) -> Unit)? = null,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlistStore = remember { LibraryData.localPlaylists(context) }
    val playlists = rememberFlowValue(playlistStore.playlists)
    val clients = remember { LibraryData.clients(context) }
    val commonPlatform = store.commonPlatform
    val orderedPlatforms = remember(commonPlatform) {
        MyPlaylists.orderedPlatforms(commonPlatform)
    }
    // Null result = still syncing; signed-out platforms start settled
    // so their 登录后同步 hint never flashes a spinner first.
    var platformResults by remember {
        val signedIn = MyPlaylists.signedInPlatforms(context, clients)
        mutableStateOf<Map<MusicPlatform, PlatformPlaylistsResult?>>(
            MusicPlatform.entries.associateWith { platform ->
                if (platform in signedIn) {
                    null
                } else {
                    PlatformPlaylistsResult(
                        platform,
                        state = MyPlaylistsLoadState.SIGNED_OUT,
                    )
                }
            },
        )
    }
    var importingId by remember { mutableStateOf<String?>(null) }
    // (歌单, 是否自己创建的): 收藏的歌单详情不套我喜欢本机封面。
    var openPlatform by remember {
        mutableStateOf<Pair<Playlist, Boolean>?>(null)
    }

    fun loadPlatform(platform: MusicPlatform) {
        platformResults = platformResults + (platform to null)
        scope.launch {
            val result = MyPlaylists.load(context, platform, clients)
            platformResults = platformResults + (platform to result)
        }
    }

    LaunchedEffect(Unit) {
        MusicPlatform.entries
            .filter { platformResults[it] == null }
            .forEach { platform ->
                launch {
                    val result = MyPlaylists.load(context, platform, clients)
                    platformResults = platformResults + (platform to result)
                }
            }
    }

    fun openSyncedPlaylist(playlist: Playlist, ownPlaylist: Boolean) {
        val opener = openPlatformPlaylist
        if (opener != null) {
            opener(playlist)
        } else {
            openPlatform = playlist to ownPlaylist
        }
    }

    // iOS context-menu 导入到本地歌单： copy into a new local
    // aggregate playlist; the platform playlist is never touched.
    fun importSyncedPlaylist(playlist: Playlist) {
        if (importingId != null) return
        importingId = "${playlist.platform.name}:" +
            "${playlist.ownerAccountId ?: "-"}:${playlist.id}"
        scope.launch {
            try {
                val tracks = MyPlaylists.loadTracks(context, playlist, clients)
                if (tracks.isEmpty()) {
                    message(t("歌单里没有可导入的歌曲"))
                } else {
                    val (imported, added) = playlistStore.importAsLocalPlaylist(
                        name = playlist.name.ifBlank { t("未命名歌单") },
                        intro = "从${playlist.platform.displayName}同步导入",
                        tracks = tracks,
                    )
                    message("已导入到本地歌单「${imported.name}」（$added 首）")
                }
            } catch (error: kotlin.coroutines.cancellation.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(
                    userFacingMessage(
                        error,
                        "${playlist.platform.displayName}歌单导入失败，请稍后重试",
                    ),
                )
            } finally {
                importingId = null
            }
        }
    }

    var openId by rememberSaveable(key = "my-playlists-open-id") {
        mutableStateOf<String?>(null)
    }
    // Hoisted so returning from a playlist detail keeps position.
    val playlistsListState =
        rememberKeyedLazyListState("scroll-my-playlists")
    var editing by remember { mutableStateOf<LocalAggregatePlaylist?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<LocalAggregatePlaylist?>(null) }
    var showSodaImport by remember { mutableStateOf(false) }
    var exportTargetId by remember { mutableStateOf<String?>(null) }
    // iOS LocalPlaylistsView multi-select batch delete.
    var isSelecting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Count/delete only playlists that still exist (deleted or
    // re-imported under a new id while selecting left phantoms).
    val effectiveSelection = selection.intersect(
        playlists.map { it.id }.toSet(),
    )
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    PinelyBackHandler(enabled = openId != null) { openId = null }
    PinelyBackHandler(enabled = openPlatform != null) { openPlatform = null }
    PinelyBackHandler(enabled = isSelecting && openId == null && openPlatform == null) {
        isSelecting = false
        selection = emptySet()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)
                        ?.use { it.libReadBytesLimited(64 * 1024 * 1024) }
                        ?: throw IllegalStateException("读不到这个文件")
                    playlistStore.importBackup(bytes)
                }
            }
            result.onSuccess { playlist ->
                message("已恢复歌单「${playlist.name}」")
            }.onFailure { error ->
                message(
                    userFacingMessage(
                        error,
                        "导入失败，这不是 Pinely 本地歌单备份文件",
                    ),
                )
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(
            "application/octet-stream",
        ),
    ) { uri ->
        val playlistId = exportTargetId
        exportTargetId = null
        if (uri == null || playlistId == null) {
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = playlistStore.exportData(playlistId)
                        ?: throw IllegalStateException("歌单不存在")
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                    } ?: throw IllegalStateException("写不进这个文件")
                }.isSuccess
            }
            message(if (ok) t("备份文件已导出") else t("导出失败，换个位置再试"))
        }
    }

    fun exportPlaylist(playlist: LocalAggregatePlaylist) {
        exportTargetId = playlist.id
        exportLauncher.launch(playlistStore.exportFileName(playlist.id))
    }

    fun sharePlaylist(playlist: LocalAggregatePlaylist) {
        val authority = "${context.packageName}.fileprovider"
        val providerReady = runCatching {
            context.packageManager.resolveContentProvider(authority, 0) != null
        }.getOrDefault(false)
        if (!providerReady) {
            // No FileProvider in the manifest yet (coordinator injection):
            // fall back to saving the backup file instead of crashing.
            message(t("暂时不能直接分享备份文件，先为你导出保存"))
            exportPlaylist(playlist)
            return
        }
        scope.launch {
            val shared = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = playlistStore.exportData(playlist.id)
                        ?: throw IllegalStateException("歌单不存在")
                    val dir = File(context.cacheDir, "shared-playlists")
                        .apply { mkdirs() }
                    val file = File(dir, playlistStore.exportFileName(playlist.id))
                    file.writeBytes(bytes)
                    val uri = FileProvider.getUriForFile(context, authority, file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        Intent.createChooser(intent, t("导出备份文件")),
                    )
                }.isSuccess
            }
            if (!shared) message(t("分享失败，改用导出备份文件试试"))
        }
    }

    // 我的歌单横屏封面流接管整页时通知父层删底栏+迷你条；
    // 离开本页兜底恢复（详情页封面流有自己的通知）。
    DisposableEffect(Unit) {
        onDispose { onCoverFlowActiveChanged(false) }
    }
    val openPlaylist = playlists.firstOrNull { it.id == openId }
    val detailPlatform = openPlatform
    if (detailPlatform != null) {
        LibSyncedPlaylistDetail(
            playlist = detailPlatform.first,
            ownPlaylist = detailPlatform.second,
            clients = clients,
            onBack = { openPlatform = null },
            play = play,
            message = message,
            onCoverFlowActiveChanged = onCoverFlowActiveChanged,
        )
    } else if (openPlaylist != null) {
        LibLocalPlaylistDetail(
            store = store,
            playlist = openPlaylist,
            onBack = { openId = null },
            play = play,
            message = message,
            onEdit = { editing = openPlaylist },
            onExport = { exportPlaylist(openPlaylist) },
            onShare = { sharePlaylist(openPlaylist) },
            onDelete = { pendingDelete = openPlaylist },
            onCoverFlowActiveChanged = onCoverFlowActiveChanged,
        )
    } else {
        // 我的歌单横屏封面流 (iOS LocalPlaylistsView.showsCoverFlow):
        // 横屏 + 设置「横屏封面流」开 + 非多选 + 有歌单时整页换
        // 封面墙，本地置顶、常用平台其次、其他平台最后，照竖屏
        // 列表顺序；点居中封面进对应歌单。竖屏/开关关/多选/全空
        // （未登录且无本地歌单）保留列表的创建/导入/同步提示。
        val coverFlowEnabled = rememberCoverFlowEnabled()
        val isLandscape = LocalConfiguration.current.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        var showCoverFlow = false
        if (coverFlowEnabled && isLandscape && !isSelecting) {
            val coverFlowItems = buildList {
                playlists.forEach { playlist ->
                    add(
                        LibCoverFlowItem(
                            id = "local:${playlist.id}",
                            title = playlist.name,
                            subtitle = "${playlist.trackCount} 首",
                            coverUrl = playlist.entries.firstOrNull()
                                ?.track?.coverUrl,
                            platform = null,
                            badge = t("本地歌单"),
                            onOpen = { openId = playlist.id },
                            coverData = playlist.coverData,
                        ),
                    )
                }
                orderedPlatforms.forEach { platform ->
                    val result = platformResults[platform]
                        ?: return@forEach
                    val rows = result.created.map { it to "创建的歌单" } +
                        result.subscribed.map { it to "收藏的歌单" }
                    rows.forEach { (playlist, kind) ->
                        add(
                            LibCoverFlowItem(
                                id = "${platform.name}:${playlist.ownerAccountId ?: "-"}:" +
                                    "${playlist.id}:$kind",
                                title = playlist.name,
                                subtitle = if (platform == MusicPlatform.SODA) {
                                    "${playlist.trackCount} 首"
                                } else {
                                    "${playlist.trackCount} 首 · ${t(kind)}"
                                },
                                coverUrl = playlist.coverUrl,
                                platform = platform,
                                badge = null,
                                onOpen = {
                                    openSyncedPlaylist(
                                        playlist,
                                        ownPlaylist =
                                            kind == "创建的歌单",
                                    )
                                },
                                likedCoverKey = LibLikedCoverStore
                                    .coverKeyFor(
                                        playlist,
                                        ownPlaylist =
                                            kind == "创建的歌单",
                                    ),
                            ),
                        )
                    }
                }
            }
            if (coverFlowItems.isNotEmpty()) {
                showCoverFlow = true
                SideEffect { onCoverFlowActiveChanged(true) }
                LibCoverFlowPage(
                    items = coverFlowItems.distinctBy { it.id },
                    onBack = onBack,
                    title = t("我的歌单"),
                )
            }
        }
        // No early return for the cover flow: creating/editing/
        // delete dialogs below must stay composed in landscape too
        // (rotating with a dialog open used to make it vanish).
        if (!showCoverFlow) {
        SideEffect { onCoverFlowActiveChanged(false) }
        PageScaffold(
            title = t("我的歌单"),
            onBack = onBack,
            listState = playlistsListState,
            trailing = {
                // iOS toolbar: 多选 / 完成 (only with local playlists).
                if (isSelecting) {
                    TextButton(
                        onClick = {
                            isSelecting = false
                            selection = emptySet()
                        },
                    ) {
                        Text(
                            text = t("完成"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else if (playlists.isNotEmpty()) {
                    TextButton(onClick = { isSelecting = true }) {
                        Text(
                            text = t("多选"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            },
        ) {
            // 本地歌单常驻置顶，then 常用音乐软件 section and the
            // other platforms; platform sections hide while selecting.
            item { PageSectionHeader(t("本地歌单")) }
            // iOS hides 创建/导入 while selecting.
            if (!isSelecting) item {
                PageCard {
                    PageRow(
                        title = t("创建歌单"),
                        glyph = PinelyGlyph.Plus,
                        showChevron = false,
                        onClick = { creating = true },
                    )
                    PageRow(
                        title = t("导入歌单"),
                        glyph = PinelyGlyph.DownloadCircle,
                        showChevron = false,
                        showDivider = false,
                        onClick = {
                            importLauncher.launch(arrayOf("*/*"))
                        },
                    )
                }
            }
            if (playlists.isEmpty()) {
                item {
                    PageCaption(t("还没有本地歌单，在下面新建一个"))
                    PageCaption(
                        "还没有本地聚合歌单，把网易云、QQ音乐、汽水音乐的歌放进同一个歌单，" +
                            "只存在这台手机上，还能导出备份",
                    )
                }
            } else {
                item { Spacer(Modifier.height(16.dp)) }
                item {
                    PageCard {
                        playlists.forEachIndexed { index, playlist ->
                            LibLocalPlaylistRow(
                                playlist = playlist,
                                showDivider = index != playlists.lastIndex,
                                selecting = isSelecting,
                                selected = playlist.id in effectiveSelection,
                                onClick = {
                                    if (isSelecting) {
                                        selection = if (playlist.id in selection) {
                                            selection - playlist.id
                                        } else {
                                            selection + playlist.id
                                        }
                                    } else {
                                        openId = playlist.id
                                    }
                                },
                                onEdit = { editing = playlist },
                                onExport = { exportPlaylist(playlist) },
                                onShare = { sharePlaylist(playlist) },
                                onDelete = { pendingDelete = playlist },
                            )
                        }
                    }
                }
            }
            // iOS bottom bar while selecting: 已选 N 个歌单 + red 删除
            // (disabled with an empty selection). Rendered as the last
            // list item; PageScaffold has no sticky-footer slot.
            if (isSelecting) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "已选 ${effectiveSelection.size} 个歌单",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showBatchDeleteConfirm = true },
                            enabled = effectiveSelection.isNotEmpty(),
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Trash,
                                color = if (effectiveSelection.isEmpty()) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                        .copy(alpha = 0.4f)
                                } else {
                                    Color(0xFFFF3B30)
                                },
                                size = 16.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = t("删除"),
                                color = if (effectiveSelection.isEmpty()) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                        .copy(alpha = 0.4f)
                                } else {
                                    Color(0xFFFF3B30)
                                },
                            )
                        }
                    }
                }
            }
            if (!isSelecting) {
                orderedPlatforms.forEach { platform ->
                    libPlatformPlaylistsSection(
                        platform = platform,
                        result = platformResults[platform],
                        importingId = importingId,
                        onOpen = ::openSyncedPlaylist,
                        onImport = ::importSyncedPlaylist,
                        onRetry = { loadPlatform(platform) },
                        onSodaShareImport = { showSodaImport = true },
                    )
                }
            }
        }
        }
    }

    if (showBatchDeleteConfirm) {
        // iOS confirmationDialog, verbatim.
        LibConfirmDialog(
            title = "删除选中的 ${effectiveSelection.size} 个歌单？",
            text = t("删除后不可恢复，已导出的备份文件不受影响"),
            confirmText = t("删除歌单"),
            onConfirm = {
                effectiveSelection.forEach { playlistStore.delete(it) }
                if (openId in effectiveSelection) openId = null
                selection = emptySet()
                isSelecting = false
                showBatchDeleteConfirm = false
            },
            onDismiss = { showBatchDeleteConfirm = false },
        )
    }
    if (creating) {
        LibPlaylistEditDialog(
            existing = null,
            onDismiss = { creating = false },
            onSave = { name, intro, coverData ->
                val created = playlistStore.create(name, intro, coverData)
                creating = false
                openId = created.id
            },
            message = message,
        )
    }
    editing?.let { target ->
        LibPlaylistEditDialog(
            existing = target,
            onDismiss = { editing = null },
            onSave = { name, intro, coverData ->
                playlistStore.update(target.id, name, intro, coverData)
                editing = null
            },
            message = message,
        )
    }
    pendingDelete?.let { target ->
        LibConfirmDialog(
            title = t("确认删除歌单？"),
            text = "确定要删除「${target.name}」吗？删除后不可恢复，已导出的备份文件不受影响",
            confirmText = t("删除歌单"),
            onConfirm = {
                playlistStore.delete(target.id)
                if (openId == target.id) openId = null
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
    if (showSodaImport) {
        LibSodaShareImportDialog(
            onDismiss = { showSodaImport = false },
            onImported = { playlist ->
                showSodaImport = false
                openId = playlist.id
            },
            message = message,
        )
    }
}

/**
 * One platform's synced-playlist section (iOS neteaseSection /
 * qqSection / sodaSection). Header is the platform name + badge;
 * the card holds exactly one of: syncing row, 未登录 hint (iOS
 * verbatim, per platform), human-readable error + 重试， 暂无同步
 * hint, or the 创建/收藏 rows. 汽水 always ends with the share-link
 * import row, signed in or not (iOS).
 */
private fun LazyListScope.libPlatformPlaylistsSection(
    platform: MusicPlatform,
    result: PlatformPlaylistsResult?,
    importingId: String?,
    onOpen: (Playlist, Boolean) -> Unit,
    onImport: (Playlist) -> Unit,
    onRetry: () -> Unit,
    onSodaShareImport: () -> Unit,
) {
    item(key = "my-playlists-${platform.name}") {
        Row(
            modifier = Modifier.padding(
                start = 28.dp, end = 14.dp, top = 12.dp, bottom = 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = t(platform.displayName),
                fontSize = 12.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            SourceBadge(platform)
        }
        PageCard {
            val sodaRowFollows = platform == MusicPlatform.SODA
            when {
                result == null -> LibSyncStateRow(
                    text = t(
                        when (platform) {
                            MusicPlatform.NETEASE -> "正在同步网易云音乐歌单…"
                            MusicPlatform.QQ -> "正在同步QQ音乐歌单…"
                            MusicPlatform.SODA -> "正在同步汽水音乐歌单…"
                        },
                    ),
                    loading = true,
                    showDivider = sodaRowFollows,
                )
                result.state == MyPlaylistsLoadState.SIGNED_OUT ->
                    LibSyncStateRow(
                        text = t(
                            when (platform) {
                                MusicPlatform.NETEASE ->
                                    "未登录，登录后同步你在网易云创建和收藏的歌单"
                                MusicPlatform.QQ ->
                                    "未登录，登录后同步你在QQ音乐创建和收藏的歌单"
                                MusicPlatform.SODA ->
                                    "未登录，登录后同步你在汽水音乐创建和收藏的歌单"
                            },
                        ),
                        showDivider = sodaRowFollows,
                    )
                result.state == MyPlaylistsLoadState.FAILED ->
                    LibSyncStateRow(
                        text = result.errorMessage
                            ?: "${platform.displayName}歌单同步失败，请稍后重试",
                        onRetry = onRetry,
                        showDivider = sodaRowFollows,
                    )
                result.isEmpty -> LibSyncStateRow(
                    text = t("暂无同步到的歌单，下拉刷新试试"),
                    onRetry = onRetry,
                    showDivider = sodaRowFollows,
                )
                else -> {
                    val rows = result.created.map { it to "创建的歌单" } +
                        result.subscribed.map { it to "收藏的歌单" }
                    rows.forEachIndexed { index, (playlist, kind) ->
                        LibSyncedPlaylistRow(
                            playlist = playlist,
                            // 汽水 has no 创建/收藏 split on iOS.
                            kind = if (platform == MusicPlatform.SODA) {
                                null
                            } else {
                                kind
                            },
                            importing = importingId ==
                                "${platform.name}:${playlist.id}",
                            importEnabled = importingId == null,
                            showDivider = index != rows.lastIndex ||
                                sodaRowFollows,
                            likedCoverKey = LibLikedCoverStore
                                .coverKeyFor(
                                    playlist,
                                    // 汽水无创建/收藏分栏, 同步到的
                                    // 都是自有歌单 (含抖音收藏)。
                                    ownPlaylist = kind == "创建的歌单" ||
                                        platform == MusicPlatform.SODA,
                                ),
                            onClick = {
                                onOpen(
                                    playlist,
                                    kind == "创建的歌单" ||
                                        platform == MusicPlatform.SODA,
                                )
                            },
                            onImport = { onImport(playlist) },
                        )
                    }
                }
            }
            if (sodaRowFollows) {
                PageRow(
                    title = t("粘贴汽水歌单分享链接导入"),
                    glyph = PinelyGlyph.Swap,
                    showChevron = false,
                    showDivider = false,
                    onClick = onSodaShareImport,
                )
            }
        }
    }
}

/** Syncing / hint / error row inside a platform section card. */
@Composable
private fun LibSyncStateRow(
    text: String,
    loading: Boolean = false,
    onRetry: (() -> Unit)? = null,
    showDivider: Boolean = false,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = text,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (onRetry != null) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = t("重试"),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    // Retry is blue (iOS v0.1.8).
                    color = PinelyColors.SpecifiedBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        if (showDivider) PageDivider(startIndent = 16)
    }
}

/**
 * Synced platform playlist row (iOS neteaseRow / platformRow) at the
 * compact density: 42dp cover, 44dp row, 13sp title, badge + 首数 ·
 * 创建/收藏 subtitle. Long-press imports to a local playlist (iOS
 * context menu); the row itself is never deletable here.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibSyncedPlaylistRow(
    playlist: Playlist,
    kind: String?,
    importing: Boolean,
    importEnabled: Boolean,
    showDivider: Boolean,
    likedCoverKey: String? = null,
    onClick: () -> Unit,
    onImport: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                )
                .padding(horizontal = 16.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 列表行只同步显示本机封面, 不挂长按编辑 (iOS)。
            LibLikedCoverArtwork(
                likedCoverKey = likedCoverKey,
                fallbackUrl = playlist.coverUrl,
                modifier = Modifier.size(42.dp),
                cornerRadius = 8.dp,
                shadowElevation = 2.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name.ifBlank { t("未命名歌单") },
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SourceBadge(playlist.platform)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (kind == null) {
                            "${playlist.trackCount} 首"
                        } else {
                            "${playlist.trackCount} 首 · ${t(kind)}"
                        },
                        fontSize = 11.sp,
                        lineHeight = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (importing) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                PinelyIcon(
                    glyph = PinelyGlyph.ChevronRight,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 14.dp,
                )
            }
        }
        if (showDivider) PageDivider(startIndent = 68)
    }
    SnowfallDropdownMenu(
        expanded = menuOpen,
        onDismissRequest = { menuOpen = false },
    ) {
        DropdownMenuItem(
            text = { Text(t("导入到本地歌单")) },
            enabled = importEnabled,
            onClick = {
                menuOpen = false
                onImport()
            },
        )
    }
}

/**
 * In-page detail for a synced playlist, used only when the host did
 * not inject its playlist-detail opener (我的页 entry). Tracks load
 * from the original platform; tap plays, 播放全部 starts the list.
 */
@Composable
private fun LibSyncedPlaylistDetail(
    playlist: Playlist,
    clients: Map<MusicPlatform, PlatformClient>,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    ownPlaylist: Boolean = false,
    message: ((String) -> Unit)? = null,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var tracks by remember(
        playlist.platform, playlist.id, playlist.ownerAccountId,
    ) {
        mutableStateOf<List<Track>?>(null)
    }
    var error by remember(
        playlist.platform, playlist.id, playlist.ownerAccountId,
    ) {
        mutableStateOf<String?>(null)
    }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        playlist.platform, playlist.id,
        playlist.ownerAccountId, reloadKey,
    ) {
        tracks = null
        error = null
        try {
            tracks = MyPlaylists.loadTracks(context, playlist, clients)
        } catch (failure: kotlin.coroutines.cancellation.CancellationException) {
            throw failure
        } catch (failure: Exception) {
            error = userFacingMessage(
                failure,
                "${playlist.platform.displayName}歌单加载失败，请稍后重试",
            )
        }
    }

    // iOS PlatformViews: plus circle in the header and 导入到本地歌单
    // in the ellipsis menu both copy this playlist into a new local
    // playlist; the platform playlist itself is never touched.
    fun importToLocal() {
        val loaded = tracks.orEmpty()
        if (loaded.isEmpty()) {
            message?.invoke(t("歌单里没有可导入的歌曲"))
            return
        }
        val (imported, count) = LibraryData.localPlaylists(context)
            .importAsLocalPlaylist(
                name = playlist.name.ifBlank {
                    playlist.platform.displayName
                },
                intro = "从${playlist.platform.displayName}同步导入",
                tracks = loaded,
            )
        message?.invoke(
            "已导入到本地歌单「${imported.name}」（$count 首）",
        )
    }
    var moreOpen by remember { mutableStateOf(false) }
    // 批量添加到歌单多选: target is always a local playlist.
    var selecting by remember(
        playlist.platform, playlist.id, playlist.ownerAccountId,
    ) {
        mutableStateOf(false)
    }
    var selectedKeys by remember(
        playlist.platform, playlist.id, playlist.ownerAccountId,
    ) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var pickerOpen by remember(
        playlist.platform, playlist.id, playlist.ownerAccountId,
    ) {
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
    // Per-occurrence identity + effective (still-existing) selection,
    // same as the platform playlist detail in PinelyApp.
    val trackEntries = remember(tracks) {
        occurrenceRows(tracks.orEmpty()) { it.key }
    }
    val effectiveSelectedKeys = selectedKeys.intersect(
        trackEntries.map { it.occurrenceId }.toSet(),
    )
    fun finishBatchAdd(targetName: String, added: Int, picked: Int) {
        val skipped = picked - added
        message?.invoke(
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

    if (!selecting && LandscapeTrackCoverFlow(playlist.name.ifBlank { t("未命名歌单") }, tracks.orEmpty(), play, onBack, onCoverFlowActiveChanged)) return
    Box(modifier = Modifier.fillMaxSize()) {
    PageScaffold(
        title = playlist.name.ifBlank { t("未命名歌单") },
        onBack = onBack,
        scrollKey = "scroll-synced-${playlist.platform.name}-${playlist.id}",
        trailing = {
            if (!tracks.isNullOrEmpty()) {
                Box {
                    LibIconButton(glyph = PinelyGlyph.More) {
                        moreOpen = true
                    }
                    SnowfallDropdownMenu(
                        expanded = moreOpen,
                        onDismissRequest = { moreOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(t("导入到本地歌单")) },
                            onClick = {
                                moreOpen = false
                                importToLocal()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(t("批量添加")) },
                            onClick = {
                                moreOpen = false
                                selecting = true
                            },
                        )
                    }
                }
            }
        },
    ) {
        item {
            Row(
                modifier = Modifier.padding(
                    start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 自己的我喜欢/抖音收藏: 长按换本机封面, 与
                // 列表/封面流同步; 收藏的公开歌单 key 为 null,
                // 只显示平台封面、不可编辑。
                val likedCoverKey = LibLikedCoverStore
                    .coverKeyFor(playlist, ownPlaylist = ownPlaylist)
                LibLikedCoverArtwork(
                    likedCoverKey = likedCoverKey,
                    fallbackUrl = playlist.coverUrl
                        ?: tracks?.firstOrNull()?.coverUrl,
                    modifier = Modifier.size(42.dp),
                    cornerRadius = 8.dp,
                    shadowElevation = 2.dp,
                    editable = likedCoverKey != null,
                    likedPlaceholder = likedCoverKey != null &&
                        likedCoverKey != LibLikedCoverStore.KEY_DOUYIN,
                    message = message,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playlist.name.ifBlank { t("未命名歌单") },
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SourceBadge(playlist.platform)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${tracks?.size?.toLong() ?: playlist.trackCount} 首",
                            fontSize = 11.sp,
                            lineHeight = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LibPillButton(
                    text = t("播放全部"),
                    glyph = PinelyGlyph.Play,
                    filled = true,
                    enabled = !tracks.isNullOrEmpty(),
                ) {
                    tracks?.let { play(it, 0) }
                }
                Spacer(Modifier.width(10.dp))
                // iOS header plus circle （收藏 = 导入到本地歌单）.
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.06f),
                        )
                        .clickable(enabled = !tracks.isNullOrEmpty()) {
                            importToLocal()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Plus,
                        color = MaterialTheme.colorScheme.onSurface,
                        size = 16.dp,
                    )
                }
            }
        }
        when {
            error != null -> item {
                PageCard {
                    LibSyncStateRow(
                        text = error.orEmpty(),
                        onRetry = { reloadKey += 1 },
                    )
                }
            }
            tracks == null -> item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            tracks.orEmpty().isEmpty() -> item {
                LibEmpty(title = t("歌单里还没有歌曲"))
            }
            else -> item {
                val loaded = tracks.orEmpty()
                PageCard {
                    trackEntries.forEachIndexed { index, entry ->
                        val track = entry.value
                        LibTrackRow(
                            track = track,
                            showDivider = index != loaded.lastIndex,
                            selecting = selecting,
                            selected = entry.occurrenceId in
                                effectiveSelectedKeys,
                            onClick = {
                                if (selecting) {
                                    toggleSelected(entry.occurrenceId)
                                } else {
                                    play(loaded, index)
                                }
                            },
                            onLongClick = {
                                if (!selecting) {
                                    selecting = true
                                    selectedKeys = setOf(entry.occurrenceId)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    if (selecting) {
        val loadedKeys = trackEntries.map { it.occurrenceId }.toSet()
        BatchAddSelectionBar(
            selectedCount = effectiveSelectedKeys.size,
            allSelected = loadedKeys.isNotEmpty() &&
                loadedKeys.all { it in effectiveSelectedKeys },
            onToggleSelectAll = {
                selectedKeys = if (
                    loadedKeys.isNotEmpty() &&
                    loadedKeys.all { it in effectiveSelectedKeys }
                ) {
                    effectiveSelectedKeys - loadedKeys
                } else {
                    effectiveSelectedKeys + loadedKeys
                }
            },
            onAdd = { pickerOpen = true },
            onDone = {
                selecting = false
                selectedKeys = emptySet()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LocalBottomBarSpace.current + 8.dp),
        )
    }
    }
    if (pickerOpen) {
        val playlistStore = LibraryData.localPlaylists(context)
        val localPlaylists = rememberFlowValue(playlistStore.playlists)
        val picked = trackEntries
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibLocalPlaylistRow(
    playlist: LocalAggregatePlaylist,
    showDivider: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    selecting: Boolean = false,
    selected: Boolean = false,
    // 本地歌单照 iOS: 歌手后跟平台徽标 (QQ音乐/网易云...),
    // 不再拼进副标题文字; 右侧只留时长, 不做爱心。
    platformBadge: Boolean = false,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { if (!selecting) menuOpen = true },
                )
                .padding(horizontal = 16.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                // iOS selection checkmark circle, monochrome.
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        PinelyIcon(
                            glyph = PinelyGlyph.Check,
                            color = MaterialTheme.colorScheme.surface,
                            size = 14.dp,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
            }
            LibPlaylistCover(playlist, size = 42)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name.ifBlank { "未命名歌单" },
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "${playlist.trackCount} 首 · 本地歌单",
                    fontSize = 11.sp,
                    lineHeight = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!selecting) Box {
                LibIconButton(
                    glyph = PinelyGlyph.More,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ) { menuOpen = true }
                SnowfallDropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(t("编辑歌单")) },
                        onClick = {
                            menuOpen = false
                            onEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("导出备份文件")) },
                        onClick = {
                            menuOpen = false
                            onExport()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("分享备份文件")) },
                        onClick = {
                            menuOpen = false
                            onShare()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("删除"), color = Color(0xFFFF3B30)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
        if (showDivider) PageDivider(startIndent = 68)
    }
}

@Composable
private fun LibPlaylistEditDialog(
    existing: LocalAggregatePlaylist?,
    onDismiss: () -> Unit,
    onSave: (String, String, ByteArray?) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var intro by remember(existing?.id) { mutableStateOf(existing?.intro ?: "") }
    var coverData by remember(existing?.id) {
        mutableStateOf(existing?.coverData)
    }
    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)
                        // +1 so an exactly-at-cap file still reads;
                        // past that the read aborts instead of
                        // buffering the whole image to check size.
                        ?.use { it.libReadBytesLimited(8 * 1024 * 1024 + 1) }
                }.getOrNull()
            }
            when {
                bytes == null -> message(t("封面图片太大了，换一张小一点的"))
                bytes.size > 8 * 1024 * 1024 -> message(t("封面图片太大了，换一张小一点的"))
                else -> coverData = bytes
            }
        }
    }
    val previewBitmap = remember(coverData) {
        coverData?.let { bytes ->
            libDecodeCoverBitmap(bytes)
        }
    }

    SnowfallAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) t("新建本地歌单") else t("编辑歌单")) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.MusicNote,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 21.dp,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = t("选择封面"),
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { coverPicker.launch("image/*") }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                        if (coverData != null) {
                            Text(
                                text = t("移除封面"),
                                fontSize = 13.5.sp,
                                color = Color(0xFFFF3B30),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { coverData = null }
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = t("歌单名称"),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text(t("给歌单起个名字")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = t("简介"),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = intro,
                    onValueChange = { intro = it },
                    placeholder = { Text(t("写点什么介绍这个歌单（可选）")) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (name.isBlank()) {
                        message(t("先给歌单起个名字"))
                    } else {
                        onSave(name.trim(), intro.trim(), coverData)
                    }
                },
            ) {
                Text(t("保存"), color = MaterialTheme.colorScheme.onSurface)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(t("取消"), color = MaterialTheme.colorScheme.onSurface)
            }
        },
    )
}

@Composable
private fun LibSodaShareImportDialog(
    onDismiss: () -> Unit,
    onImported: (LocalAggregatePlaylist) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    SnowfallAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("导入汽水歌单")) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(t("粘贴汽水歌单分享链接")) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = t("在汽水音乐里分享歌单、复制链接粘贴到这里，不用登录就能导入到本地歌单。"),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !importing,
                onClick = {
                    importing = true
                    scope.launch {
                        val soda = LibraryData.clients(context)[MusicPlatform.SODA]
                            as? SodaPlatformClientImpl
                        val result = runCatching {
                            val (playlist, tracks) = soda?.sharedPlaylist(text)
                                ?: throw IllegalStateException("汽水音乐暂未接通")
                            if (tracks.isEmpty()) {
                                throw IllegalStateException("歌单里没有可导入的歌曲")
                            }
                            LibraryData.localPlaylists(context)
                                .importAsLocalPlaylist(
                                    name = playlist.name.ifBlank { "汽水音乐歌单" },
                                    intro = "从汽水音乐同步导入",
                                    tracks = tracks,
                                )
                        }
                        importing = false
                        result.onSuccess { (playlist, count) ->
                            message(
                                "已导入到本地歌单「${playlist.name}」（$count 首）",
                            )
                            onImported(playlist)
                        }.onFailure {
                            message(t("导入失败：链接里没找到歌单，或汽水接口未返回数据"))
                        }
                    }
                },
            ) {
                Text(
                    if (importing) t("导入中…") else t("导入"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(t("取消"), color = MaterialTheme.colorScheme.onSurface)
            }
        },
    )
}

@Composable
private fun LibLocalPlaylistDetail(
    store: LocalStore,
    playlist: LocalAggregatePlaylist,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onCoverFlowActiveChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val playlistStore = remember { LibraryData.localPlaylists(context) }
    var adding by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // 批量添加到歌单多选: selection by entry id (search-filter
    // safe), target is another local playlist — never this one,
    // never a platform playlist.
    // Hoisted so returning from 添加歌曲 keeps scroll position.
    val detailListState = rememberKeyedLazyListState(
        "scroll-local-detail-${playlist.id}",
    )
    var selecting by remember(playlist.id) { mutableStateOf(false) }
    // 同一套多选两种用途: 批量添加 (默认) / 批量移除 (右上菜单进)。
    var removingMode by remember(playlist.id) { mutableStateOf(false) }
    var selectedEntryIds by remember(playlist.id) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var pickerOpen by remember(playlist.id) { mutableStateOf(false) }
    // Effective selection: entries deleted elsewhere while selecting
    // must not inflate the count or the picked list.
    val effectiveSelectedEntryIds = selectedEntryIds.intersect(
        playlist.entries.map { it.id }.toSet(),
    )
    fun toggleSelected(entryId: String) {
        selectedEntryIds = if (entryId in selectedEntryIds) {
            selectedEntryIds - entryId
        } else {
            selectedEntryIds + entryId
        }
    }
    fun finishBatchAdd(targetName: String, added: Int, picked: Int) {
        val skipped = picked - added
        message(
            if (skipped > 0) {
                "已添加 $added 首到本地歌单「$targetName」" +
                    "（$skipped 首已在歌单里或无法添加）"
            } else {
                "已添加 $added 首到本地歌单「$targetName」"
            },
        )
        pickerOpen = false
        selecting = false
        removingMode = false
        selectedEntryIds = emptySet()
    }
    // 歌单内搜索 (iOS 2026-12-27): 原文 + 拼音首字母/全拼
    // (孤独患者 gdhz / g / guduhuanzhe), 见 TrackSearchMatcher。
    var showSearch by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    // One back press, one layer: adding page first, then selection,
    // then in-playlist search. All three used to be enabled at once
    // and whichever registered last won.
    PinelyBackHandler(enabled = adding) { adding = false }
    PinelyBackHandler(enabled = !adding && selecting) {
        selecting = false
        removingMode = false
        selectedEntryIds = emptySet()
    }
    PinelyBackHandler(enabled = !adding && !selecting && showSearch) {
        filter = ""
        showSearch = false
    }

    if (pickerOpen) {
        val localPlaylists = rememberFlowValue(playlistStore.playlists)
        val picked = playlist.entries
            .filter { it.id in effectiveSelectedEntryIds }
            .map { it.track }
        LocalPlaylistPickerDialog(
            // 目标只能本地歌单, 且不含当前这张 (加给自己全是重复)。
            playlists = localPlaylists.filter { it.id != playlist.id },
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

    if (adding) {
        LibAddTracksPage(
            store = store,
            playlist = playlist,
            onBack = { adding = false },
            message = message,
        )
        return
    }

    val tracks = playlist.tracks
    val isFiltering = showSearch && filter.isNotBlank()
    val shownEntries = remember(playlist.entries, showSearch, filter) {
        if (!showSearch || filter.isBlank()) {
            playlist.entries
        } else {
            playlist.entries.filter { entry ->
                TrackSearchMatcher.matches(
                    filter,
                    entry.track.title,
                    entry.track.artists,
                    entry.track.album,
                )
            }
        }
    }
    val shownTracks = remember(shownEntries) {
        shownEntries.map { it.track }
    }
    // 搜索时退出横屏封面流回列表 (iOS !showSearch); 传空列表
    // 让它不接管, 调用点保持无条件。
    if (LandscapeTrackCoverFlow(
            playlist.name.ifBlank { t("本地歌单") },
            if (showSearch || selecting) emptyList() else tracks,
            play,
            onBack,
            onCoverFlowActiveChanged,
        )
    ) return
    Box(modifier = Modifier.fillMaxSize()) {
    PageScaffold(
        title = playlist.name.ifBlank { t("本地歌单") },
        onBack = onBack,
        listState = detailListState,
        header = {
            // 照 iOS 本地歌单顶栏: 返回圆钮 + 标题居中 +
            // 「编辑」胶囊 + 三点圆钮 (毛玻璃底)。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.55f),
                        )
                        .border(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant
                                .copy(alpha = 0.6f),
                            CircleShape,
                        )
                        .clickable { onBack() },
                    contentAlignment = Alignment.Center,
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.ChevronLeft,
                        color = MaterialTheme.colorScheme.onSurface,
                        size = 20.dp,
                    )
                }
                Text(
                    text = playlist.name.ifBlank { t("本地歌单") },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                )
                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.55f),
                        )
                        .border(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant
                                .copy(alpha = 0.6f),
                            RoundedCornerShape(50),
                        )
                        .clickable { onEdit() }
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = t("编辑"),
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant
                                    .copy(alpha = 0.55f),
                            )
                            .border(
                                0.5.dp,
                                MaterialTheme.colorScheme.outlineVariant
                                    .copy(alpha = 0.6f),
                                CircleShape,
                            )
                            .clickable { menuOpen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.More,
                            color = MaterialTheme.colorScheme.onSurface,
                            size = 20.dp,
                        )
                    }
                SnowfallDropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(t("在歌单内查找")) },
                        onClick = {
                            menuOpen = false
                            showSearch = true
                        },
                    )
                    if (playlist.entries.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(t("批量添加")) },
                            onClick = {
                                menuOpen = false
                                removingMode = false
                                selectedEntryIds = emptySet()
                                selecting = true
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    t("批量移除"),
                                    color = Color(0xFFFF3B30),
                                )
                            },
                            onClick = {
                                menuOpen = false
                                removingMode = true
                                selectedEntryIds = emptySet()
                                selecting = true
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(t("编辑歌单")) },
                        onClick = {
                            menuOpen = false
                            onEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("导出备份文件")) },
                        onClick = {
                            menuOpen = false
                            onExport()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("分享备份文件")) },
                        onClick = {
                            menuOpen = false
                            onShare()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(t("删除歌单"), color = Color(0xFFFF3B30)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                    }
                }
            }
        },
    ) {
        if (showSearch) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text(t("搜索歌单内歌曲")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            filter = ""
                            showSearch = false
                        },
                    ) {
                        Text(
                            t("取消"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        item {
            // 照 iOS 头部: 封面左, 歌单名 + 首数在右;
            // 播放全部宽钮 + 添加歌曲。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.Top) {
                    LibPlaylistCover(playlist, size = 128, cornerRadius = 12)
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = playlist.name.ifBlank { t("本地歌单") },
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${playlist.trackCount} 首 · 仅保存在本机",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (playlist.intro.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = playlist.intro,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    LibPillButton(
                        text = "播放全部 (${playlist.trackCount})",
                        glyph = PinelyGlyph.Play,
                        filled = true,
                        enabled = tracks.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { play(tracks, 0) }
                    Spacer(Modifier.width(10.dp))
                    LibPillButton(text = t("添加歌曲"), glyph = PinelyGlyph.Plus) {
                        adding = true
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        if (isFiltering) {
            item {
                PageCaption(
                    t("找到 %lld 首匹配歌曲", shownEntries.size),
                )
            }
        }
        when {
            tracks.isEmpty() -> item {
                LibEmpty(title = t("歌单里还没有歌曲，去搜索或歌单里长按歌曲添加到这里"))
            }
            shownEntries.isEmpty() -> item {
                LibEmpty(
                    title = t("没有匹配的歌曲"),
                    subtitle = t("试试其他歌名、歌手或专辑"),
                )
            }
            else -> item {
                // 照 iOS: 歌曲行无大卡容器, 直接排在背景上。
                Column {
                    shownEntries.forEachIndexed { index, entry ->
                        // 左滑删除按 entry.id 删: 搜索过滤后 index
                        // 是显示列表下标, 拿去索引原 entries 会
                        // 删错歌 (iOS 2026-12-28 同款修复)。
                        key(entry.id) {
                            LibSwipeToDeleteRow(
                                enabled = !selecting,
                                onDelete = {
                                    playlistStore.removeEntry(
                                        entry.id,
                                        playlist.id,
                                    )
                                    message(t("已从歌单移除"))
                                },
                            ) {
                                LibTrackRow(
                                    track = entry.track,
                                    subtitle = entry.track.artists,
                                    platformBadge = true,
                                    showDivider = false,
                                    selecting = selecting,
                                    selected = entry.id in
                                        effectiveSelectedEntryIds,
                                    // 搜索结果点播: 队列是过滤后列表
                                    // (iOS 同款), 不是整张歌单。
                                    // 多选时点行只切换选中。
                                    onClick = {
                                        if (selecting) {
                                            toggleSelected(entry.id)
                                        } else {
                                            play(shownTracks, index)
                                        }
                                    },
                                    // 长按拖动排序 (删上下箭头);
                                    // 搜索时禁用 (iOS moveDisabled:
                                    // 过滤后下标对不上原顺序),
                                    // 多选时禁用; 左滑删除照常,
                                    // 常驻删除图标已删。批量添加
                                    // 入口在右上菜单。
                                    onDragStep = if (
                                        selecting || isFiltering
                                    ) {
                                        null
                                    } else {
                                        { delta ->
                                            playlistStore.moveEntryById(
                                                playlist.id,
                                                entry.id,
                                                delta,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (selecting) {
        val shownIds = shownEntries.map { it.id }.toSet()
        BatchAddSelectionBar(
            selectedCount = effectiveSelectedEntryIds.size,
            allSelected = shownIds.isNotEmpty() &&
                shownIds.all { it in effectiveSelectedEntryIds },
            onToggleSelectAll = {
                selectedEntryIds = if (
                    shownIds.isNotEmpty() &&
                    shownIds.all { it in effectiveSelectedEntryIds }
                ) {
                    effectiveSelectedEntryIds - shownIds
                } else {
                    effectiveSelectedEntryIds + shownIds
                }
            },
            onAdd = {
                if (removingMode) {
                    val removed = playlistStore.removeEntries(
                        effectiveSelectedEntryIds,
                        playlist.id,
                    )
                    message("已从歌单移除 $removed 首")
                    selecting = false
                    removingMode = false
                    selectedEntryIds = emptySet()
                } else {
                    pickerOpen = true
                }
            },
            onDone = {
                selecting = false
                removingMode = false
                selectedEntryIds = emptySet()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LocalBottomBarSpace.current + 8.dp),
            actionText = if (removingMode) "移除" else "添加到歌单",
            destructive = removingMode,
        )
    }
    }
}

@Composable
private fun LibAddTracksPage(
    store: LocalStore,
    playlist: LocalAggregatePlaylist,
    onBack: () -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clients = remember { LibraryData.clients(context) }
    val playlistStore = remember { LibraryData.localPlaylists(context) }
    val playlists = rememberFlowValue(playlistStore.playlists)
    val current = playlists.firstOrNull { it.id == playlist.id } ?: playlist
    val existingKeys = current.entries.map { it.identityKey }.toSet()

    var query by remember { mutableStateOf("") }
    var sourceTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var sourceTitle by remember { mutableStateOf<String?>(null) }
    var isPlaylistSource by remember { mutableStateOf(false) }
    var playlistFilter by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var searchErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var platformPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var playlistErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var loadingPlaylists by remember { mutableStateOf(true) }
    var loadGeneration by remember { mutableIntStateOf(0) }
    // 点歌单进对应歌单的添加子页 (不再把歌曲塞到本页下方逼用户下滑);
    // 返回时主列表用自己记住的滚动状态, 回到点进去前的位置。
    var sourceOpen by remember { mutableStateOf(false) }
    val mainListState = rememberKeyedLazyListState(
        "scroll-add-tracks-${playlist.id}",
    )
    val sourceListState = rememberKeyedLazyListState(
        "scroll-add-source-${playlist.id}",
    )
    LaunchedEffect(sourceOpen) {
        if (sourceOpen) sourceListState.scrollToItem(0)
    }

    fun add(track: Track) {
        if (playlistStore.add(track, playlist.id)) {
            message("已添加到「${current.name}」")
        } else {
            message("这首歌已经在「${current.name}」里了")
        }
    }

    // 批量添加多选: target is this local playlist; already-added
    // tracks are not selectable and select-all skips them.
    var selecting by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    fun closeSource() {
        // 还在加载就返回: 作废这一趟, 别让它回来把子页又顶开。
        loadGeneration += 1
        loading = false
        selecting = false
        selectedKeys = emptySet()
        sourceOpen = false
    }
    PinelyBackHandler(enabled = selecting || sourceOpen) {
        if (selecting) {
            selecting = false
            selectedKeys = emptySet()
        } else {
            closeSource()
        }
    }
    fun toggleSelected(track: Track) {
        selectedKeys = if (track.key in selectedKeys) {
            selectedKeys - track.key
        } else {
            selectedKeys + track.key
        }
    }

    fun show(
        tracks: List<Track>,
        title: String,
        playlistSource: Boolean,
        openSource: Boolean = false,
    ) {
        selecting = false
        selectedKeys = emptySet()
        if (openSource) sourceOpen = true
        val seen = HashSet<String>()
        sourceTracks = tracks.filter { seen.add(it.key) }
        sourceTitle = title
        isPlaylistSource = playlistSource
        playlistFilter = ""
        errorMessage = if (sourceTracks.isEmpty()) t("这里还没有歌曲") else null
    }

    fun loadSource(title: String, loader: suspend () -> List<Track>) {
        val generation = ++loadGeneration
        // 先进子页再加载, 标题立刻是这张歌单, 加载圈在子页里转。
        sourceOpen = true
        sourceTitle = title
        isPlaylistSource = true
        sourceTracks = emptyList()
        playlistFilter = ""
        selecting = false
        selectedKeys = emptySet()
        loading = true
        errorMessage = null
        searchErrors = emptyList()
        scope.launch {
            try {
                val tracks = loader()
                if (generation != loadGeneration) return@launch
                show(tracks, title, playlistSource = true)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != loadGeneration) return@launch
                RunLog.warn("library", "添加歌曲来源加载失败：$title", error)
                sourceTracks = emptyList()
                sourceTitle = title
                isPlaylistSource = true
                errorMessage = userFacingMessage(
                    error,
                    t("加载失败，请稍后重试"),
                )
            } finally {
                if (generation == loadGeneration) loading = false
            }
        }
    }

    // 已有歌单 (iOS loadPlatformPlaylists): every platform's created +
    // subscribed playlists, loaded on appear. Signed-out platforms
    // simply contribute no rows; failures are named, not hidden.
    LaunchedEffect(Unit) {
        val results = coroutineScope {
            MusicPlatform.entries.map { platform ->
                async { MyPlaylists.load(context, platform, clients) }
            }.map { it.await() }
        }
        val seen = HashSet<String>()
        platformPlaylists = results.flatMap { it.created + it.subscribed }
            .filter { seen.add("${it.platform.name}:${it.id}") }
        playlistErrors = results
            .filter { it.state == MyPlaylistsLoadState.FAILED }
            .map {
                it.errorMessage
                    ?: "${it.platform.displayName}歌单同步失败，请稍后重试"
            }
        loadingPlaylists = false
    }

    // Global search across the three platforms (iOS searchable,
    // 350ms debounce). A generation guard keeps a slow earlier
    // search from overwriting a newer one or a picked source.
    LaunchedEffect(query) {
        // Claim the generation immediately, on every query change
        // including clearing. It used to be claimed only after the
        // 350ms debounce, so a slow earlier search (non-cooperative
        // client calls ignore effect cancellation) could complete
        // inside the next query's debounce window, overwrite the
        // screen with stale results and clear the spinner; clearing
        // the query never invalidated it at all, so results popped
        // back after the box was emptied.
        val generation = ++loadGeneration
        selecting = false
        selectedKeys = emptySet()
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            if (!sourceOpen) loading = false
            return@LaunchedEffect
        }
        delay(350L)
        if (generation != loadGeneration) return@LaunchedEffect
        loading = true
        errorMessage = null
        // Three platforms in parallel (iOS aggregate search); one
        // platform failing keeps the other platforms' hits.
        val perPlatform = coroutineScope {
            MusicPlatform.entries.map { platform ->
                async {
                    val client = clients[platform]
                        ?: return@async platform to
                            Result.success(emptyList<Track>())
                    platform to try {
                        Result.success(client.search(keyword))
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                }
            }.map { it.await() }
        }
        val collected = mutableListOf<Track>()
        val failures = mutableListOf<String>()
        for ((platform, outcome) in perPlatform) {
            outcome.onSuccess { collected.addAll(it) }
                .onFailure { error ->
                    RunLog.error(
                        "library",
                        "添加歌曲页${platform.displayName}搜索失败",
                        error,
                    )
                    failures.add(
                        userFacingMessage(
                            error,
                            "${platform.displayName}搜索失败，请稍后重试",
                        ),
                    )
                }
        }
        if (generation != loadGeneration) return@LaunchedEffect
        searchErrors = failures
        show(collected, t("搜索结果"), playlistSource = false)
        if (collected.isEmpty() && failures.isNotEmpty()) {
            errorMessage = failures.first()
        }
        if (generation == loadGeneration) loading = false
    }

    val filteredTracks = remember(sourceTracks, isPlaylistSource, playlistFilter) {
        if (!isPlaylistSource || playlistFilter.isBlank()) {
            sourceTracks
        } else {
            sourceTracks.filter { track ->
                TrackSearchMatcher.matches(
                    playlistFilter,
                    track.title,
                    track.artists,
                    track.album,
                )
            }
        }
    }
    // Effective selection: still in the source list and not already
    // in the target playlist (single-add while selecting, or a
    // source reload, used to leave phantom counts).
    val effectiveSelectedKeys = selectedKeys.intersect(
        sourceTracks.map { it.key }.toSet() - existingKeys,
    )
    val localSources = playlists.filter { it.id != playlist.id }

    Box(modifier = Modifier.fillMaxSize()) {
    PageScaffold(
        title = if (sourceOpen) {
            sourceTitle ?: t("添加歌曲")
        } else {
            t("添加歌曲")
        },
        onBack = { if (sourceOpen) closeSource() else onBack() },
        listState = if (sourceOpen) sourceListState else mainListState,
    ) {
        if (!sourceOpen) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(t("搜索歌曲、歌手")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        if (query.isBlank()) {
            item { PageSectionHeader(t("我喜欢的音乐")) }
            item {
                PageCard {
                    MusicPlatform.entries.forEachIndexed { index, platform ->
                        LibAddSourceRow(
                            title = platform.displayName,
                            badge = t("我喜欢的音乐"),
                            coverUrl = null,
                            heart = true,
                            showDivider = index != MusicPlatform.entries.lastIndex,
                        ) {
                            loadSource("${platform.displayName} · ${t("我喜欢的音乐")}") {
                                val result = LikedPlaylists.load(
                                    context, platform, clients,
                                )
                                when (result.state) {
                                    LikedLoadState.OK -> LikedPlaylists.merge(
                                        result.tracks,
                                        libMergedFavorites(
                                            store,
                                            LibraryData.favorites(context),
                                        ).filter { it.platform == platform },
                                    )
                                    LikedLoadState.SIGNED_OUT ->
                                        throw IllegalStateException(
                                            "未登录${platform.displayName}",
                                        )
                                    LikedLoadState.NOT_FOUND ->
                                        throw IllegalStateException(
                                            t("未找到我喜欢的音乐歌单"),
                                        )
                                    LikedLoadState.FAILED ->
                                        throw IllegalStateException(
                                            result.errorMessage
                                                ?: "${platform.displayName}" +
                                                "我喜欢的音乐加载失败，请稍后重试",
                                        )
                                }
                            }
                        }
                    }
                }
            }
            item { PageSectionHeader(t("已有歌单")) }
            if (loadingPlaylists) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            playlistErrors.forEach { error ->
                item { PageCaption(error) }
            }
            if (localSources.isEmpty() && platformPlaylists.isEmpty() &&
                !loadingPlaylists
            ) {
                item { PageCaption(t("还没有已有歌单")) }
            }
            if (localSources.isNotEmpty() || platformPlaylists.isNotEmpty()) {
                item {
                    PageCard {
                        val rows = localSources.size + platformPlaylists.size
                        var rowIndex = 0
                        localSources.forEach { source ->
                            val index = rowIndex++
                            LibAddSourceRow(
                                title = source.name,
                                badge = t("本地歌单"),
                                subtitle = "${source.entries.size} 首",
                                coverUrl = source.entries.firstOrNull()
                                    ?.track?.coverUrl,
                                heart = false,
                                showDivider = index != rows - 1,
                            ) {
                                loadGeneration += 1
                                loading = false
                                searchErrors = emptyList()
                                show(
                                    source.entries.map { it.track },
                                    source.name,
                                    playlistSource = true,
                                    openSource = true,
                                )
                            }
                        }
                        platformPlaylists.forEach { source ->
                            val index = rowIndex++
                            LibAddSourceRow(
                                title = source.name,
                                badge = source.platform.badge,
                                subtitle = if (source.trackCount > 0) {
                                    "${source.trackCount} 首"
                                } else {
                                    null
                                },
                                coverUrl = source.coverUrl,
                                heart = false,
                                showDivider = index != rows - 1,
                            ) {
                                loadSource(source.name) {
                                    MyPlaylists.loadTracks(
                                        context, source, clients,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        // loading 也要进: 从歌单子页返回后再搜索时 isPlaylistSource
        // 还是 true, 不加的话搜索加载圈会被藏住。
        if (sourceOpen || !isPlaylistSource || loading) {
        if (loading) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        } else if (sourceTitle != null) {
            if (!sourceOpen) {
                item { PageSectionHeader(sourceTitle ?: "") }
            }
            if (!selecting && filteredTracks.any {
                    it.key !in existingKeys
                }
            ) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        LibPillButton(text = t("批量添加")) {
                            selecting = true
                        }
                    }
                }
            }
            searchErrors.drop(
                if (sourceTracks.isEmpty() && searchErrors.isNotEmpty()) 1 else 0,
            ).forEach { error ->
                item { PageCaption(error) }
            }
            if (isPlaylistSource && sourceTracks.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        OutlinedTextField(
                            value = playlistFilter,
                            onValueChange = { playlistFilter = it },
                            placeholder = { Text(t("搜索歌单内歌曲")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            val shownError = errorMessage
            if (shownError != null) {
                item { LibEmpty(title = shownError) }
            } else if (filteredTracks.isEmpty()) {
                item { LibEmpty(title = t("没有找到相关结果")) }
            } else {
                item {
                    PageCard {
                        filteredTracks.forEachIndexed { index, track ->
                            val added = track.key in existingKeys
                            LibTrackRow(
                                track = track,
                                subtitle = listOf(
                                    track.artists,
                                    track.platform.displayName,
                                ).filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                trailingText = if (added) t("已添加") else null,
                                showDivider = index != filteredTracks.lastIndex,
                                selecting = selecting && !added,
                                selected = track.key in effectiveSelectedKeys,
                                onClick = {
                                    when {
                                        added -> Unit
                                        selecting -> toggleSelected(track)
                                        else -> add(track)
                                    }
                                },
                                onLongClick = {
                                    if (!added && !selecting) {
                                        selecting = true
                                        selectedKeys = setOf(track.key)
                                    }
                                },
                                trailing = if (selecting) {
                                    null
                                } else {
                                    {
                                        if (!added) {
                                            LibIconButton(
                                                glyph = PinelyGlyph.Plus,
                                            ) {
                                                add(track)
                                            }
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
    }
    if (selecting) {
        val selectableKeys = filteredTracks
            .filter { it.key !in existingKeys }
            .map { it.key }
            .toSet()
        BatchAddSelectionBar(
            selectedCount = effectiveSelectedKeys.size,
            allSelected = selectableKeys.isNotEmpty() &&
                selectableKeys.all { it in effectiveSelectedKeys },
            onToggleSelectAll = {
                selectedKeys = if (
                    selectableKeys.isNotEmpty() &&
                    selectableKeys.all { it in effectiveSelectedKeys }
                ) {
                    effectiveSelectedKeys - selectableKeys
                } else {
                    effectiveSelectedKeys + selectableKeys
                }
            },
            onAdd = {
                val picked = sourceTracks
                    .filter { it.key in effectiveSelectedKeys }
                val added = playlistStore.addAll(picked, playlist.id)
                val skipped = picked.size - added
                message(
                    if (skipped > 0) {
                        "已添加 $added 首到「${current.name}」" +
                            "（$skipped 首已在歌单里或无法添加）"
                    } else {
                        "已添加 $added 首到「${current.name}」"
                    },
                )
                selecting = false
                selectedKeys = emptySet()
            },
            onDone = {
                selecting = false
                selectedKeys = emptySet()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LocalBottomBarSpace.current + 8.dp),
        )
    }
    }
}

@Composable
private fun LibAddSourceRow(
    title: String,
    badge: String,
    subtitle: String? = null,
    coverUrl: String?,
    heart: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (heart) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PinelyIcon(
                        glyph = PinelyGlyph.Heart,
                        color = PinelyColors.FavoriteRed,
                        size = 22.dp,
                    )
                }
            } else {
                RemoteCover(
                    url = coverUrl,
                    modifier = Modifier.size(40.dp),
                    cornerRadius = 8.dp,
                    shadowElevation = 2.dp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            PinelyIcon(
                glyph = PinelyGlyph.ChevronRight,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 16.dp,
            )
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp, end = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 最近播放 (iOS RecentsView: 最新播放 / 最近一周 / 所有时间)
// ---------------------------------------------------------------------------

private enum class LibRecentMode(val title: String) {
    LATEST("最新播放"), WEEK("最近一周"), ALL("所有时间"),
}

@Composable
fun RecentPlaysPage(
    store: LocalStore,
    clients: Map<MusicPlatform, PlatformClient>,
    onBack: () -> Unit,
    play: (List<Track>, Int) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val recentStore = remember { LibraryData.recent(context) }
    var mode by remember { mutableStateOf(LibRecentMode.LATEST) }
    var entries by remember { mutableStateOf<List<RecentPlayEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var clearedLocal by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(mode, reloadKey) {
        loading = entries.isEmpty()
        val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
        val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
        val loaded = runCatching {
            when (mode) {
                LibRecentMode.LATEST -> {
                    val aggregated = recentStore.aggregated(
                        syncedProvider = { platform ->
                            when (platform) {
                                MusicPlatform.QQ -> qq?.recentPlays().orEmpty()
                                    .map { row ->
                                        RecentPlayEntry(
                                            track = row.track,
                                            playedAtMs = row.playedAtMs ?: 0L,
                                            playCount = row.plays.takeIf { it > 0 },
                                            source = RecentPlayEntry.Source.SYNCED,
                                        )
                                    }
                                MusicPlatform.SODA -> soda?.latestPlays().orEmpty()
                                    .map { row ->
                                        RecentPlayEntry(
                                            track = row.track,
                                            playedAtMs = row.playedAtMs ?: 0L,
                                            playCount = row.plays,
                                            source = RecentPlayEntry.Source.SYNCED,
                                        )
                                    }
                                // 网易云 has no timestamped recent API; this
                                // device's local records cover it (iOS).
                                MusicPlatform.NETEASE -> emptyList()
                            }
                        },
                    )
                    if (clearedLocal) {
                        aggregated
                    } else {
                        val known = aggregated.map { it.track.key }.toSet()
                        aggregated + store.recentPlays()
                            .filter { it.key !in known }
                            .map { track ->
                                RecentPlayEntry(
                                    track = track,
                                    playedAtMs = 0L,
                                    source = RecentPlayEntry.Source.LOCAL,
                                )
                            }
                    }
                }
                LibRecentMode.WEEK, LibRecentMode.ALL -> {
                    val week = mode == LibRecentMode.WEEK
                    val lists = mutableListOf<List<RecentPlayEntry>>()
                    if (!clearedLocal) lists.add(recentStore.entries.value)
                    // 网易云 counted ranking (week / all).
                    runCatching {
                        val uid = NeteaseRepository(context).account()?.userId
                        if (uid != null && uid > 0) {
                            lists.add(
                                RecentPlaysStore.neteaseSyncedEntries(
                                    NeteaseExtras(NeteaseWebClient(context)),
                                    uid,
                                    week = week,
                                ),
                            )
                        }
                    }
                    val fromMs = System.currentTimeMillis() -
                        7L * 24 * 3600 * 1000
                    runCatching {
                        qq?.recentPlays().orEmpty()
                            .filter { row ->
                                !week || (row.playedAtMs ?: 0L) >= fromMs
                            }
                            .map { row ->
                                RecentPlayEntry(
                                    track = row.track,
                                    playedAtMs = row.playedAtMs ?: 0L,
                                    playCount = row.plays.takeIf { it > 0 },
                                    source = RecentPlayEntry.Source.SYNCED,
                                )
                            }
                    }.getOrNull()?.let { lists.add(it) }
                    runCatching {
                        soda?.recentPlays(week = week).orEmpty()
                            .map { row ->
                                RecentPlayEntry(
                                    track = row.track,
                                    playedAtMs = row.playedAtMs ?: 0L,
                                    playCount = row.plays,
                                    source = RecentPlayEntry.Source.SYNCED,
                                )
                            }
                    }.getOrNull()?.let { lists.add(it) }
                    // Counted ranking: plays first, then recency (iOS).
                    RecentPlays.merge(*lists.toTypedArray<List<RecentPlayEntry>>())
                        .sortedWith(
                            compareByDescending<RecentPlayEntry> {
                                it.playCount ?: 0
                            }.thenByDescending { it.playedAtMs },
                        )
                }
            }
        }.getOrDefault(emptyList())
        entries = loaded
        loading = false
    }

    if (confirmClear) {
        LibConfirmDialog(
            title = t("清空最近播放？"),
            text = t("只清空这台设备上的播放记录，平台同步的记录不受影响。"),
            confirmText = t("清空"),
            onConfirm = {
                recentStore.clear()
                clearedLocal = true
                confirmClear = false
                reloadKey += 1
                message(t("已清空本机播放记录"))
            },
            onDismiss = { confirmClear = false },
        )
    }

    val tracks = entries.map { it.track }
    PageScaffold(
        title = t("最近播放"),
        onBack = onBack,
        scrollKey = "scroll-recent",
        trailing = {
            LibIconButton(
                glyph = PinelyGlyph.Trash,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 20,
            ) {
                if (entries.isEmpty()) {
                    message(t("暂无播放记录"))
                } else {
                    confirmClear = true
                }
            }
        },
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LibSegmented(
                        options = LibRecentMode.entries.map { it.title },
                        selectedIndex = LibRecentMode.entries.indexOf(mode),
                        modifier = Modifier.weight(1f),
                    ) { mode = LibRecentMode.entries[it] }
                    Spacer(Modifier.width(10.dp))
                    LibPillButton(
                        text = t("播放全部"),
                        glyph = PinelyGlyph.Play,
                        filled = true,
                        enabled = tracks.isNotEmpty(),
                    ) { play(tracks, 0) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        when {
            loading && entries.isEmpty() -> item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            entries.isEmpty() -> item {
                LibEmpty(title = t("暂无播放记录"))
            }
            else -> item {
                LibTwoColumnCard(entries) { index, entry, showDivider ->
                        val trailing = entry.playCount?.let { count ->
                            "${entry.platform.displayName} · $count 次"
                        } ?: entry.platform.displayName
                        LibTrackRow(
                            track = entry.track,
                            subtitle = entry.track.artists
                                .ifBlank { entry.platform.displayName },
                            trailingText = trailing,
                            showDivider = showDivider,
                            onClick = { play(tracks, index) },
                            onLongClick = {
                                recentStore.remove(entry.track)
                                entries = entries.filterNot {
                                    it.track.key == entry.track.key
                                }
                                message(t("已移除这条播放记录"))
                            },
                        )
                    }
                }
            }
        }
    }
