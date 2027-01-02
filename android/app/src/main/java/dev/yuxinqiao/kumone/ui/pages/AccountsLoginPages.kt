package dev.yuxinqiao.kumone.ui.pages

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yuxinqiao.kumone.data.AccountSlot
import dev.yuxinqiao.kumone.data.LocalStore
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.PlatformClient
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.plugins.PluginManager
import dev.yuxinqiao.kumone.ui.t
import dev.yuxinqiao.kumone.ui.SnowfallAlertDialog
import dev.yuxinqiao.kumone.data.netease.NeteaseAccountStore
import dev.yuxinqiao.kumone.data.qq.QQPlatformClientImpl
import dev.yuxinqiao.kumone.data.qq.QQQRLogin
import dev.yuxinqiao.kumone.data.soda.SodaLoginCallback
import dev.yuxinqiao.kumone.data.soda.SodaPcLoginHelper
import dev.yuxinqiao.kumone.data.soda.SodaPlatformClientImpl
import dev.yuxinqiao.kumone.ui.AvatarImage
import dev.yuxinqiao.kumone.ui.PinelyColors
import dev.yuxinqiao.kumone.ui.PinelyGlyph
import dev.yuxinqiao.kumone.ui.PinelyIcon
import dev.yuxinqiao.kumone.ui.qrCodeBitmap
import dev.yuxinqiao.kumone.ui.PinelyBackHandler
import dev.yuxinqiao.kumone.ui.rememberKeyedLazyListState
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 平台账号 + QQ/汽水扫码登录 (second-stage port of iOS
 * PlatformAccountsView / LoginCenterView QQQRLoginView /
 * QishuiLoginView).
 *
 * Slot truth is split on Android: credentials live in each platform's
 * session store (QQSessionStore / SodaSessionStore, reached through
 * the clients map or a same-prefs instance), while [LocalStore] holds
 * the UI-facing slot list the「我的」page reads. Every mutation here
 * (switch / delete / local profile edit / fresh login) is applied to
 * both so the two never drift. Logging in never evicts another slot.
 *
 * Colour rules: monochrome emphasis, red only for delete, blue only
 * for the 添加账号 rows. Captions are iOS verbatim only. The iOS QQ
 * caption mentioning 本机钥匙串 is omitted on Android (no keychain;
 * rewriting it is not allowed) — see the stage report.
 */

// ---------------------------------------------------------------------------
// 平台账号
// ---------------------------------------------------------------------------

private enum class LoginSubPage { QQ, SODA }

@Composable
fun AccountsPage(
    store: LocalStore,
    clients: Map<MusicPlatform, PlatformClient>,
    onBack: () -> Unit,
    onLoginNetease: () -> Unit,
    onAccountsChanged: () -> Unit,
    message: (String) -> Unit,
    pluginManager: PluginManager? = null,
    onOpenPlugins: (() -> Unit)? = null,
    // Root coordinator's verified switch (platform result read back,
    // 网易云 jar swapped, UI flipped only on success). Preferred over
    // the local fallback below so this page and「我的」never disagree
    // about whether a switch actually happened.
    onSelectAccount: ((AccountSlot) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val qqClient = remember(clients) {
        clients[MusicPlatform.QQ] as? QQPlatformClientImpl
            ?: QQPlatformClientImpl(context)
    }
    val neteaseStore = remember { NeteaseAccountStore(context) }
    val sodaClient = remember(clients) {
        clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
            ?: SodaPlatformClientImpl(context)
    }

    // rememberSaveable: recreation stays on the QQ/汽水 login sub-page
    var subPage by rememberSaveable(key = "accounts-subpage") {
        mutableStateOf<LoginSubPage?>(null)
    }
    // Hoisted so returning from QQ/汽水 login keeps scroll position.
    val accountsListState = rememberKeyedLazyListState("scroll-accounts")
    var version by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<AccountSlot?>(null) }
    var pendingDeletion by remember { mutableStateOf<AccountSlot?>(null) }

    // Merge platform-store slots (credentials) into the UI slot list so
    // an account logged in elsewhere still shows here, preserving any
    // local-only custom nickname/avatar already recorded.
    val slots = remember(version) {
        // 网易云 too: if the LocalStore UI archive was damaged or
        // lost, the credential slots rebuild the list here instead
        // of the accounts vanishing (and syncAccountSlot must
        // never read a missing UI list as "delete every jar").
        val platformSlots = qqClient.accountSlots() +
            sodaClient.accountSlots() + neteaseStore.accountSlots()
        val local = store.accountSlots()
        platformSlots.forEach { slot ->
            val existing = local.firstOrNull {
                it.id == slot.id && it.platform == slot.platform
            }
            store.upsertAccountSlot(
                slot.copy(
                    customNickname = slot.customNickname ?: existing?.customNickname,
                    customAvatarUri = slot.customAvatarUri ?: existing?.customAvatarUri,
                    accountHandle = slot.accountHandle ?: existing?.accountHandle,
                    membership = slot.membership ?: existing?.membership,
                ),
            )
        }
        // Active flags follow the platform stores for QQ/汽水.
        platformSlots.forEach { slot ->
            if (slot.active) store.setActiveAccount(slot.id, slot.platform)
        }
        store.accountSlots()
    }

    fun reload() {
        version += 1
        onAccountsChanged()
    }

    fun select(slot: AccountSlot) {
        if (onSelectAccount != null) {
            // Coordinator verifies the real switch (incl. the
            // 网易云 cookie jar) and only then flips the UI active
            // flag + display platform; on failure it messages and
            // leaves everything untouched. Just re-read here.
            onSelectAccount(slot)
            version += 1
            return
        }
        // Fallback (no coordinator callback): verify each platform's
        // real result before touching the UI. QQ/网易云 return
        // Boolean; 汽水 setActiveAccount is Unit and silently no-ops
        // on an unknown id, so existence + read-back are required.
        // 网易云 jar swap still happens via onAccountsChanged.
        val switched = when (slot.platform) {
            MusicPlatform.QQ -> qqClient.switchAccount(slot.id) &&
                qqClient.accountSlots().firstOrNull { it.active }?.id ==
                slot.id
            MusicPlatform.SODA -> {
                val sodaStore = sodaClient.sessionStore
                if (sodaStore.accounts().none { it.id == slot.id }) {
                    false
                } else {
                    sodaStore.setActiveAccount(slot.id)
                    sodaStore.activeAccountId() == slot.id
                }
            }
            MusicPlatform.NETEASE -> neteaseStore.setActiveAccount(slot.id) &&
                neteaseStore.activeAccountId() == slot.id
        }
        if (!switched) {
            message(t("账号切换失败，请重新登录该账号"))
            version += 1
            return
        }
        store.setActiveAccount(slot.id, slot.platform)
        // iOS profileStore.select: the tapped platform becomes the
        // 「我的」header display account too.
        store.selectedAccountPlatform = slot.platform
        reload()
    }

    fun delete(slot: AccountSlot) {
        when (slot.platform) {
            MusicPlatform.QQ -> qqClient.removeAccount(slot.id)
            MusicPlatform.SODA -> sodaClient.sessionStore.removeAccount(slot.id)
            MusicPlatform.NETEASE -> neteaseStore.removeAccount(slot.id)
        }
        store.removeAccountSlot(slot.id, slot.platform)
        // If the deleted slot was active, the platform store promoted
        // the next one; mirror that into the UI list.
        val promoted = when (slot.platform) {
            MusicPlatform.QQ -> qqClient.accountSlots().firstOrNull { it.active }
            MusicPlatform.SODA -> sodaClient.accountSlots().firstOrNull { it.active }
            MusicPlatform.NETEASE ->
                neteaseStore.accountSlots().firstOrNull { it.active }
        }
        if (promoted != null) store.setActiveAccount(promoted.id, promoted.platform)
        message("已删除${slot.platform.displayName}账号")
        reload()
    }

    // System back closes the login sub-page instead of leaving
    // 平台账号 entirely (gated: inert under player/comments).
    PinelyBackHandler(enabled = subPage != null) { subPage = null }
    when (subPage) {
        LoginSubPage.QQ -> {
            QQLoginPage(
                store = store,
                onBack = { subPage = null },
                onSuccess = {
                    subPage = null
                    reload()
                },
                message = message,
            )
            return
        }
        LoginSubPage.SODA -> {
            SodaLoginPage(
                store = store,
                onBack = { subPage = null },
                onSuccess = {
                    subPage = null
                    reload()
                },
                message = message,
            )
            return
        }
        null -> Unit
    }

    editing?.let { slot ->
        AccountProfileEditDialog(
            slot = slot,
            onDismiss = { editing = null },
            onSave = { nickname, avatarPath, clearAvatar ->
                // Local-only edit, applied to both stores.
                when (slot.platform) {
                    MusicPlatform.QQ -> qqClient.setCustomProfile(
                        slot.id,
                        nickname,
                        if (clearAvatar) null else avatarPath ?: slot.customAvatarUri,
                    )
                    MusicPlatform.SODA -> sodaClient.sessionStore.setCustomProfile(
                        slot.id,
                        nickname,
                        if (clearAvatar) null else avatarPath ?: slot.customAvatarUri,
                    )
                    MusicPlatform.NETEASE -> neteaseStore.setCustomProfile(
                        slot.id,
                        nickname,
                        if (clearAvatar) null else avatarPath ?: slot.customAvatarUri,
                    )
                }
                if (clearAvatar) {
                    // LocalStore.editAccountProfile cannot clear the
                    // avatar (null keeps it), so upsert directly.
                    val current = store.accountSlots(slot.platform)
                        .firstOrNull { it.id == slot.id } ?: slot
                    store.upsertAccountSlot(
                        current.copy(
                            customNickname = nickname,
                            customAvatarUri = null,
                        ),
                    )
                } else {
                    store.editAccountProfile(
                        id = slot.id,
                        platform = slot.platform,
                        nickname = nickname,
                        avatarUri = avatarPath,
                    )
                }
                editing = null
                reload()
            },
            message = message,
        )
    }

    pendingDeletion?.let { slot ->
        SnowfallAlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = {
                Text("删除${slot.platform.displayName}账号「${slot.displayName}」？")
            },
            text = {
                Text(t("删除后将退出该平台账号，需要重新登录才能恢复；本地歌单和下载不受影响。"))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletion = null
                        delete(slot)
                    },
                ) {
                    Text(t("删除"), color = PinelyColors.FavoriteRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletion = null }) { Text(t("取消")) }
            },
        )
    }

    PageScaffold(
        title = t("平台账号"),
        onBack = onBack,
        listState = accountsListState,
    ) {
        item {
            // iOS Beta34: hint sits directly under the title.
            PageCaption(
                "长按任意账号可以编辑资料（头像和昵称），只在本机生效，不会上传到平台；「我的」里的账号同步显示。",
            )
        }
        MusicPlatform.entries.forEach { platform ->
            val platformSlots = slots.filter { it.platform == platform }
            item(key = "accounts-header-${platform.name}") {
                PageSectionHeader(platform.displayName)
            }
            item(key = "accounts-card-${platform.name}") {
                PageCard {
                    platformSlots.forEachIndexed { index, slot ->
                        key("account-$index-${slot.platform}-${slot.id}") {
                        AccountRow(
                            slot = slot,
                            // iOS List separator also sits between the
                            // last account and the 添加账号 row.
                            showDivider = true,
                            onClick = { select(slot) },
                            onLongPress = { editing = slot },
                            onDelete = { pendingDeletion = slot },
                        )
                        }
                    }
                    AddAccountRow(
                        label = when {
                            platformSlots.isNotEmpty() -> t("添加账号")
                            platform == MusicPlatform.NETEASE -> t("登录音乐账号")
                            platform == MusicPlatform.QQ -> t("QQ音乐扫码登录")
                            else -> t("汽水音乐登录")
                        },
                        glyph = when (platform) {
                            // iOS icons: person.crop.circle.badge.plus /
                            // qrcode / drop.fill.
                            MusicPlatform.NETEASE -> PinelyGlyph.PersonPlus
                            MusicPlatform.QQ -> PinelyGlyph.QrCode
                            MusicPlatform.SODA -> PinelyGlyph.Droplet
                        },
                        showDivider = false,
                        onClick = {
                            when (platform) {
                                MusicPlatform.NETEASE -> onLoginNetease()
                                MusicPlatform.QQ -> subPage = LoginSubPage.QQ
                                MusicPlatform.SODA -> subPage = LoginSubPage.SODA
                            }
                        },
                    )
                    // iOS: the empty-platform caption is a row inside
                    // the same section card, under the login row.
                    if (platformSlots.isEmpty() &&
                        platform != MusicPlatform.NETEASE
                    ) {
                        PageDivider(startIndent = 58)
                        Text(
                            text = if (platform == MusicPlatform.SODA) {
                                t("汽水扫码登录")
                            } else {
                                // iOS caption, 钥匙串 adapted to 本机.
                                t(
                                    "使用 QQ 扫码登录，用于解析会员歌曲；" +
                                        "登录态只保存在本机，不会上传，也不会提供给插件",
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 10.dp,
                            ),
                        )
                    }
                }
            }
        }
        // 插件平台 (iOS PlatformAccountsView last section).
        item { PageSectionHeader(t("插件平台")) }
        item {
            // Bundled sources are direct built-ins, not plugin platforms.
            val plugins = pluginManager?.visiblePlugins.orEmpty()
            PageCard {
                if (plugins.isEmpty()) {
                    Column(
                        modifier = Modifier.padding(
                            horizontal = 20.dp,
                            vertical = 14.dp,
                        ),
                    ) {
                        Text(
                            text = t("还没有插件平台"),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        if (onOpenPlugins != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = t("去插件页安装"),
                                fontSize = 14.sp,
                                color = PinelyColors.SpecifiedBlue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onOpenPlugins() }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                } else {
                    plugins.forEachIndexed { index, plugin ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinelyIcon(
                                glyph = PinelyGlyph.Layers,
                                // iOS: enabled plugin icon is updateBlue.
                                color = if (plugin.isEnabled) {
                                    PinelyColors.SpecifiedBlue
                                } else {
                                    MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                },
                                size = 20.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = plugin.manifest.name,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (plugin.isEnabled) {
                                        t("已启用")
                                    } else {
                                        t("未启用")
                                    },
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                            Text(
                                text = plugin.manifest.capabilities
                                    .joinToString(" · ") { it.displayName },
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (index != plugins.lastIndex ||
                            onOpenPlugins != null
                        ) {
                            PageDivider(startIndent = 54)
                        }
                    }
                    if (onOpenPlugins != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenPlugins() }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // iOS NavigationLink label takes the blue tint.
                            PinelyIcon(
                                glyph = PinelyGlyph.Queue,
                                color = PinelyColors.SpecifiedBlue,
                                size = 20.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = t("管理插件"),
                                fontSize = 14.sp,
                                color = PinelyColors.SpecifiedBlue,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Blue 添加账号 row — the one blue exception on this page. */
@Composable
private fun AddAccountRow(
    label: String,
    glyph: PinelyGlyph,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PinelyIcon(
                glyph = glyph,
                color = PinelyColors.SpecifiedBlue,
                size = 21.dp,
                cutout = MaterialTheme.colorScheme.surface,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = label,
                fontSize = 15.5.sp,
                color = PinelyColors.SpecifiedBlue,
            )
        }
        if (showDivider) PageDivider(startIndent = 58)
    }
}

/**
 * Account row: tap switches the active account, long-press edits the
 * local profile, swipe-left reveals the red 删除 button (iOS Beta29;
 * tapping it still asks for confirmation). Hand-rolled swipe instead
 * of SwipeToDismissBox for API stability.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountRow(
    slot: AccountSlot,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onDelete: () -> Unit,
) {
    val density = LocalDensity.current
    val deleteWidthPx = with(density) { 88.dp.toPx() }
    var offsetX by remember(slot.id, slot.platform) { mutableFloatStateOf(0f) }

    Column {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Red delete action, exactly as wide as the swipe has
            // revealed. It must not sit full-width behind the row:
            // with a custom background the card/row are translucent,
            // so a常驻 red layer showed through as a pink block over
            // the「当前」label even when the row was closed.
            val revealDp = with(density) { (-offsetX).toDp() }
            if (offsetX < 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(revealDp)
                        .fillMaxHeight()
                        .background(PinelyColors.FavoriteRed)
                        .clickable(enabled = offsetX <= -deleteWidthPx / 2) {
                            offsetX = 0f
                            onDelete()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (revealDp > 44.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(offsetX.roundToInt(), 0) }
                    .combinedClickable(
                        onClick = {
                            if (offsetX != 0f) offsetX = 0f else onClick()
                        },
                        onLongClick = onLongPress,
                    )
                    .pointerInput(slot.id, slot.platform) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                offsetX =
                                    if (offsetX < -deleteWidthPx / 2) -deleteWidthPx else 0f
                            },
                            onDragCancel = { offsetX = 0f },
                        ) { _, dragAmount ->
                            offsetX = (offsetX + dragAmount)
                                .coerceIn(-deleteWidthPx, 0f)
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountAvatar(slot = slot, sizeDp = 44)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = slot.displayName,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = accountSubtitle(slot),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (slot.active) {
                    Text(
                        text = t("当前"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (showDivider) PageDivider(startIndent = 72)
    }
}

/**
 * 账号行副标题照 iOS PlatformAccountsView.subtitle:
 * accountHandle (QQ号/抖音号) 优先; QQ 无 handle 时数字 id
 * 拼 QQ号 (非数字 id 不是微信号, 不编); 网易云有会员显示
 * 「已登录 · VIP」; 其余「已登录」。
 */
private fun accountSubtitle(slot: AccountSlot): String {
    slot.accountHandle?.takeIf { it.isNotBlank() }?.let { return it }
    return when (slot.platform) {
        MusicPlatform.QQ ->
            if (slot.id.isNotEmpty() && slot.id.all { it.isDigit() }) {
                "QQ号 ${slot.id}"
            } else {
                "已登录"
            }
        MusicPlatform.NETEASE ->
            if (slot.membership != null) "已登录 · VIP" else "已登录"
        MusicPlatform.SODA -> "已登录"
    }
}

/** Custom avatar is a local file; AvatarImage only loads http covers. */
@Composable
/** Shared with the「我的」expanded account switcher rows. */
fun AccountAvatar(slot: AccountSlot, sizeDp: Int) {
    val localBitmap = rememberLocalAvatar(slot.customAvatarUri)
    if (localBitmap != null) {
        Image(
            bitmap = localBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape),
        )
    } else {
        AvatarImage(url = slot.avatarUrl, size = sizeDp.dp)
    }
}

@Composable
private fun rememberLocalAvatar(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(path.removePrefix("file://"))
                    if (!file.exists() || file.length() > 20L * 1024 * 1024) {
                        null
                    } else {
                        // 采样解码：头像只显示几十 dp，原图全尺寸解码
                        // 能把内存打爆。先读 bounds 再按 512px 采样。
                        val bounds = BitmapFactory.Options().apply {
                            inJustDecodeBounds = true
                        }
                        BitmapFactory.decodeFile(file.absolutePath, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            null
                        } else {
                            var sample = 1
                            while (bounds.outWidth / (sample * 2) >= 512 ||
                                bounds.outHeight / (sample * 2) >= 512
                            ) {
                                sample *= 2
                            }
                            BitmapFactory.decodeFile(
                                file.absolutePath,
                                BitmapFactory.Options().apply {
                                    inSampleSize = sample
                                },
                            )?.asImageBitmap()
                        }
                    }
                }.getOrNull()
            }
        }
    }
    return bitmap
}

// ---------------------------------------------------------------------------
// 编辑资料 (long-press, local-only)
// ---------------------------------------------------------------------------

@Composable
private fun AccountProfileEditDialog(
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
    var clearAvatar by remember(slot.id, slot.platform) { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.filesDir, "account-avatars")
                        .apply { mkdirs() }
                    // slot id 来自平台数据，可能带 / 等路径字符：
                    // 净化后拼文件名，并核对落点仍在头像目录内。
                    val safeSlotId = slot.id
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .take(80)
                        .ifBlank { "account" }
                    val target = File(
                        dir,
                        "${slot.platform.name}-$safeSlotId-" +
                            "${System.currentTimeMillis()}.img",
                    )
                    if (target.canonicalFile.parentFile != dir.canonicalFile) {
                        error("bad_path")
                    }
                    // 大小上限 10MB，流式限读不整包进内存。
                    val copied = context.contentResolver.openInputStream(uri)
                        ?.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > 10 * 1024 * 1024) {
                                    error("too_large")
                                }
                                out.write(buffer, 0, read)
                            }
                            out.toByteArray()
                        } ?: error("unreadable")
                    target.writeBytes(copied)
                    // Validate by bounds + sampled decode, never a
                    // full-size decode of an arbitrary picked image.
                    val bounds = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeFile(target.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 512 ||
                        bounds.outHeight / (sample * 2) >= 512
                    ) {
                        sample *= 2
                    }
                    val decodable = bounds.outWidth > 0 &&
                        bounds.outHeight > 0 &&
                        bounds.outWidth <= 12_000 &&
                        bounds.outHeight <= 12_000 &&
                        BitmapFactory.decodeFile(
                            target.absolutePath,
                            BitmapFactory.Options().apply {
                                inSampleSize = sample
                            },
                        ) != null
                    if (!decodable) {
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
                        Text(t("恢复默认头像"), color = PinelyColors.FavoriteRed)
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
                    text = t("只在本机保存和显示，不会上传到平台；「我的」里的账号同步更新。"),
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
// QQ音乐扫码登录 (QQ / 微信双通道)
// ---------------------------------------------------------------------------

@Composable
fun QQLoginPage(
    store: LocalStore,
    onBack: () -> Unit,
    onSuccess: (AccountSlot) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val client = remember { QQPlatformClientImpl(context) }
    var channel by remember { mutableStateOf(QQQRLogin.Channel.QQ) }
    var attempt by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<QQQRLogin.State?>(null) }
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var finished by remember { mutableStateOf(false) }

    LaunchedEffect(channel, attempt) {
        state = null
        qrBitmap = null
        finished = false
        client.loginFlow(channel).collect { next ->
            state = next
            when (next) {
                is QQQRLogin.State.QrReady -> {
                    qrBitmap = withContext(Dispatchers.IO) {
                        runCatching {
                            BitmapFactory.decodeByteArray(
                                next.imageBytes, 0, next.imageBytes.size,
                            )?.asImageBitmap()
                        }.getOrNull()
                    }
                }
                is QQQRLogin.State.Success -> {
                    if (!finished) {
                        finished = true
                        val slot = next.slot
                        val existing = store.accountSlots(MusicPlatform.QQ)
                            .firstOrNull { it.id == slot.id }
                        val merged = slot.copy(
                            customNickname =
                                slot.customNickname ?: existing?.customNickname,
                            customAvatarUri =
                                slot.customAvatarUri ?: existing?.customAvatarUri,
                            active = true,
                        )
                        store.upsertAccountSlot(merged)
                        store.setActiveAccount(merged.id, MusicPlatform.QQ)
                        message(t("登录成功！"))
                        onSuccess(merged)
                    }
                }
                else -> Unit
            }
        }
    }

    val appName = if (channel == QQQRLogin.Channel.QQ) "QQ" else "微信"
    val expired = state is QQQRLogin.State.Expired
    val scanned = state as? QQQRLogin.State.Scanned
    val failed = state as? QQQRLogin.State.Failed

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PageHeader(title = t("QQ音乐扫码登录"), onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Segmented QQ扫码 / 微信扫码, monochrome.
            Row(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(2.dp),
            ) {
                listOf(
                    QQQRLogin.Channel.QQ to t("QQ扫码"),
                    QQQRLogin.Channel.WECHAT to t("微信扫码"),
                ).forEach { (item, label) ->
                    val selected = channel == item
                    Text(
                        text = label,
                        fontSize = 13.5.sp,
                        fontWeight = if (selected) {
                            FontWeight.SemiBold
                        } else {
                            FontWeight.Normal
                        },
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    Color.Transparent
                                },
                            )
                            .clickable { channel = item }
                            .padding(vertical = 7.dp),
                    )
                }
            }

            Text(
                text = if (channel == QQQRLogin.Channel.QQ) {
                    t(
                        "使用 QQ 扫码登录，用于解析会员歌曲；" +
                            "登录态只保存在本机，不会上传，也不会提供给插件",
                    )
                } else {
                    t("使用微信扫码登录 QQ音乐")
                },
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )

            Box(
                modifier = Modifier
                    .size(208.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .clickable(enabled = expired) { attempt += 1 },
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = qrBitmap
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier
                            .size(180.dp)
                            .alpha(if (expired || scanned != null) 0.25f else 1f),
                    )
                } else {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                when {
                    expired -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = t("二维码已失效"),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.Black,
                        )
                        MonochromeButton(label = t("刷新")) { attempt += 1 }
                    }
                    scanned != null -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        PinelyIcon(
                            glyph = PinelyGlyph.Check,
                            color = Color(0xFF34C759),
                            size = 29.dp,
                        )
                        Text(
                            text = t("已扫码"),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.Black,
                        )
                        Text(
                            text = scanned.nickname?.let {
                                "$it，请在 $appName 上确认"
                            } ?: "请在 $appName 上确认",
                            fontSize = 10.5.sp,
                            color = Color.DarkGray,
                            textAlign = TextAlign.Center,
                        )
                    }
                    else -> Unit
                }
            }

            when {
                failed != null -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 20.dp),
                ) {
                    Text(
                        text = failed.message,
                        fontSize = 11.5.sp,
                        color = PinelyColors.FavoriteRed,
                        textAlign = TextAlign.Center,
                    )
                    MonochromeButton(label = t("重试")) { attempt += 1 }
                }
                state == null -> StatusText("正在获取二维码…")
                state is QQQRLogin.State.Waiting ||
                    state is QQQRLogin.State.QrReady ->
                    StatusText("打开 $appName，扫一扫登录")
                scanned != null -> StatusText("等待 $appName 确认…")
                expired -> StatusText("二维码已失效，请刷新")
                state is QQQRLogin.State.Success -> StatusText("登录成功！")
                else -> StatusText("正在完成登录…")
            }

            Text(
                text = "只有一台设备？截图二维码，到 $appName 的扫一扫里选择相册识别，然后回到这里即可",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun StatusText(text: String) {
    Text(
        text = text,
        fontSize = 11.5.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
}

/** Retry/refresh button: blue per iOS v0.1.8 (only used for 刷新/重试). */
@Composable
private fun MonochromeButton(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(PinelyColors.SpecifiedBlue)
            .clickable { onClick() }
            .padding(horizontal = 22.dp, vertical = 8.dp),
    )
}

// ---------------------------------------------------------------------------
// 汽水音乐登录 (isolated WebView PC scan, via SodaPcLoginHelper)
// ---------------------------------------------------------------------------

@Composable
fun SodaLoginPage(
    store: LocalStore,
    onBack: () -> Unit,
    onSuccess: (AccountSlot) -> Unit,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { SodaPlatformClientImpl(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var session by remember { mutableIntStateOf(0) }
    var qrUrl by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    // 2046: QR is dead, offer the clean-isolation + fresh-PC-device
    // retry instead of leaving a scannable-looking dead code up.
    var challenge2046 by remember { mutableStateOf(false) }
    var pendingResetDevice by remember { mutableStateOf(false) }
    // 2046 verify page (when passport offered one): shown in a
    // second WebView sharing the same cookie jar, while the hidden
    // login WebView keeps polling check_qrconnect — verification
    // flips it to confirmed on the same token.
    var challengeUrl by remember { mutableStateOf<String?>(null) }
    // 2046 in-page verification rendering inside the login WebView:
    // expand it from 1dp hidden to a usable verify surface.
    var challengeVisible by remember { mutableStateOf(false) }
    var challengeDeepLink by remember { mutableStateOf(false) }
    // True when challengeUrl came from the pack flow, whose
    // polling page installed __pinelyVerifyDone and must be
    // signalled (and can refuse a stale/premature tap). The
    // challenge2046 verifyUrl fallback has no such handler:
    // dismissing it just returns to plain polling.
    var challengeUrlNeedsSignal by remember { mutableStateOf(false) }
    // Login WebView handle at page level so the pack verify page's
    // 已完成验证 tap can signal completion back into the polling
    // page (which then resends with biz_params + verify_ticket).
    var loginWebView by remember { mutableStateOf<WebView?>(null) }

    val qrBitmap = remember(qrUrl) {
        qrUrl?.let { runCatching { qrCodeBitmap(it) }.getOrNull() }
    }

    fun restart(resetDevice: Boolean = false) {
        qrUrl = null
        status = ""
        statusIsError = false
        finished = false
        challenge2046 = false
        challengeUrl = null
        challengeVisible = false
        challengeDeepLink = false
        challengeUrlNeedsSignal = false
        pendingResetDevice = resetDevice
        session += 1
    }

    // Signals manual verification completion into the polling
    // page and only treats it as done when the page accepts:
    // __pinelyVerifyDone returns true for this round's open
    // page/deep link, "already-done" for a repeat tap, and
    // false for a stale/premature/expired tap. Previously the
    // result was ignored and the UI declared 验证完成 even when
    // nothing was signalled. Real completion is still detected
    // server-side by the poll (still-2046 resets + re-packs).
    fun signalVerifyDone(onAccepted: () -> Unit) {
        val webView = loginWebView
        if (webView == null) {
            status = "验证还没打开或已过期，请刷新二维码重试"
            statusIsError = true
            return
        }
        webView.evaluateJavascript(
            "window.__pinelyVerifyDone && " +
                "window.__pinelyVerifyDone()",
        ) { result ->
            mainHandler.post {
                if (result == "true" ||
                    result == "\"already-done\""
                ) {
                    onAccepted()
                } else {
                    status = "验证还没打开或已过期，" +
                        "请等验证页出现后再点，或刷新二维码重试"
                    statusIsError = true
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PageHeader(title = t("汽水音乐登录"), onBack = onBack)

        // Full-size invisible isolated WebView driving the official
        // SDK QR flow (1dp gave bdms a 1x1 viewport fingerprint);
        // SodaPcLoginHelper clears cookies/cache/storage, sets the
        // desktop UA and harvests sessionid on confirmation. The
        // native UI renders the QR it posts back. When the 2046
        // component renders in-page, the same WebView comes to the
        // front opaque and fullscreen.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
        key(session) {
            var webViewRef by remember { mutableStateOf<WebView?>(null) }
            // (loginWebView hoisted above mirrors webViewRef)
            // Snapshot for this session only; a later plain refresh
            // resets pendingResetDevice before bumping the session.
            val resetDevice = remember(session) { pendingResetDevice }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).also { webView ->
                        webViewRef = webView
                        loginWebView = webView
                        client.loginHelper.start(
                            webView,
                            object : SodaLoginCallback {
                                override fun onQr(url: String) {
                                    mainHandler.post {
                                        qrUrl = url
                                        status = ""
                                        statusIsError = false
                                        challenge2046 = false
                                        challengeUrl = null
                                        challengeUrlNeedsSignal = false
                                        challengeDeepLink = false
                                        challengeVisible = false
                                    }
                                }

                                override fun onStatus(
                                    text: String,
                                    isError: Boolean,
                                ) {
                                    mainHandler.post {
                                        status = text
                                        statusIsError = isError
                                        if (text.startsWith("验证完成")) {
                                            challenge2046 = false
                                            challengeDeepLink = false
                                            challengeVisible = false
                                        }
                                    }
                                }

                                override fun onConfirmed(cookieHeader: String) {
                                    mainHandler.post {
                                        if (finished) return@post
                                        finished = true
                                        status = t("已确认，正在保存登录态…")
                                        statusIsError = false
                                        scope.launch {
                                            val slot = runCatching {
                                                val id = client.saveLogin(cookieHeader)
                                                client.accountSlots()
                                                    .firstOrNull { it.id == id }
                                            }.getOrNull()
                                            if (slot == null) {
                                                finished = false
                                                status =
                                                    "扫码成功但保存登录态失败，请刷新二维码重试"
                                                statusIsError = true
                                            } else {
                                                val existing = store
                                                    .accountSlots(MusicPlatform.SODA)
                                                    .firstOrNull { it.id == slot.id }
                                                val merged = slot.copy(
                                                    customNickname = slot.customNickname
                                                        ?: existing?.customNickname,
                                                    customAvatarUri = slot.customAvatarUri
                                                        ?: existing?.customAvatarUri,
                                                    active = true,
                                                )
                                                store.upsertAccountSlot(merged)
                                                store.setActiveAccount(
                                                    merged.id, MusicPlatform.SODA,
                                                )
                                                message(t("汽水PC客户端扫码已确认，登录态已保存"))
                                                onSuccess(merged)
                                            }
                                        }
                                    }
                                }

                                override fun onError(errorMessage: String) {
                                    mainHandler.post {
                                        status = errorMessage
                                        statusIsError = true
                                    }
                                }

                                override fun onChallengeVisible() {
                                    mainHandler.post {
                                        challengeVisible = true
                                        challenge2046 = true
                                        qrUrl = null
                                        status = "汽水要求安全验证，" +
                                            "请完成上方验证，完成后会自动继续登录"
                                        statusIsError = false
                                    }
                                }

                                override fun onChallengeHidden() {
                                    mainHandler.post {
                                        challengeVisible = false
                                    }
                                }

                                override fun onChallengeUrl(url: String) {
                                    mainHandler.post {
                                        // Pack official verify page;
                                        // login WebView keeps polling
                                        // behind it on the same token.
                                        qrUrl = null
                                        challenge2046 = true
                                        challengeVisible = false
                                        challengeUrlNeedsSignal = true
                                        challengeUrl = url
                                        status = "汽水要求安全验证，" +
                                            "请在下方完成验证，完成后点" +
                                            "「已完成验证」会自动继续登录"
                                        statusIsError = false
                                    }
                                }

                                override fun onChallengeDeepLink(
                                    opened: Boolean,
                                ) {
                                    mainHandler.post {
                                        qrUrl = null
                                        challenge2046 = true
                                        challengeVisible = false
                                        challengeDeepLink = true
                                        status = if (opened) {
                                            "已打开官方App验证，" +
                                                "完成后回来点" +
                                                "「已完成验证」"
                                        } else {
                                            "官方App深链打不开，" +
                                                "先打开汽水音乐App" +
                                                "完成验证，再回来点" +
                                                "「已完成验证」"
                                        }
                                        statusIsError = false
                                    }
                                }

                                override fun onChallenge2046(
                                    stage: String,
                                    description: String?,
                                    verifyUrl: String?,
                                    shape: String?,
                                ) {
                                    mainHandler.post {
                                        challengeVisible = false
                                        // QR taken down (cannot be
                                        // rescanned); polling continues
                                        // in the hidden WebView while
                                        // the user verifies.
                                        qrUrl = null
                                        challenge2046 = true
                                        challengeUrlNeedsSignal = false
                                        challengeUrl = verifyUrl
                                        status = if (verifyUrl != null) {
                                            "汽水要求身份验证，请在下方完成验证，" +
                                                "完成后会自动继续登录"
                                        } else {
                                            SodaPcLoginHelper
                                                .challenge2046Message(stage)
                                        }
                                        statusIsError = true
                                    }
                                }
                            },
                            resetPcDevice = resetDevice,
                        )
                    }
                },
                modifier = Modifier
                    .matchParentSize()
                    .zIndex(if (challengeVisible) 2f else 0f)
                    .alpha(if (challengeVisible) 1f else 0.01f),
            )
            DisposableEffect(session) {
                onDispose {
                    webViewRef?.let { webView ->
                        client.loginHelper.detach(webView)
                        webView.destroy()
                    }
                    if (loginWebView === webViewRef) loginWebView = null
                    webViewRef = null
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(1f)
                .alpha(if (challengeVisible) 0f else 1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (qrBitmap != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(12.dp),
                ) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = null,
                        modifier = Modifier.size(220.dp),
                    )
                }
            } else if (challengeUrl != null) {
                // Challenge page replaces the QR box; no spinner —
                // the user is verifying, polling runs behind it.
                ChallengeWebView(
                    url = challengeUrl!!,
                    onDone = {
                        if (challengeUrlNeedsSignal) {
                            // Pack flow: only dismiss once the
                            // polling page accepts the signal
                            // (next check_qrconnect then resends
                            // with biz_params + verify_ticket +
                            // isResend=true). A refused tap keeps
                            // the page up with an honest status.
                            signalVerifyDone {
                                challengeUrl = null
                                challengeUrlNeedsSignal = false
                                status = "验证完成，正在继续登录…"
                                statusIsError = false
                            }
                        } else {
                            challengeUrl = null
                            status = "验证完成，正在继续登录…"
                            statusIsError = false
                        }
                    },
                    onBlocked = {
                        // Verify page tried to leave the
                        // allowlist: reset the in-page state so
                        // the next 2046 re-packs a fresh ticket
                        // instead of waiting on a blocked page.
                        loginWebView?.evaluateJavascript(
                            "window.__pinelyVerifyReset && " +
                                "window.__pinelyVerifyReset()",
                            null,
                        )
                        challengeUrl = null
                        challengeUrlNeedsSignal = false
                        status = "验证页跳到了不允许的地址，已拦截。" +
                            "请点「清隔离并换新PC设备重试」"
                        statusIsError = true
                    },
                )
            } else {
                Box(
                    modifier = Modifier.size(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (challenge2046 || statusIsError) {
                        // Terminal/challenge state: stop spinning.
                        Text(
                            text = "⚠",
                            fontSize = 44.sp,
                            color = PinelyColors.FavoriteRed,
                        )
                    } else {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Text(
                text = t("汽水扫码：请自备两台设备，用另一台设备的汽水音乐 App 扫码（PC客户端登录，播放和歌单同步都靠它）。"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp, start = 32.dp, end = 32.dp),
            )
            if (status.isNotEmpty()) {
                Text(
                    text = status,
                    fontSize = if (statusIsError) 15.sp else 12.sp,
                    fontWeight = if (statusIsError) {
                        FontWeight.SemiBold
                    } else {
                        FontWeight.Normal
                    },
                    color = if (statusIsError) {
                        PinelyColors.FavoriteRed
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, start = 32.dp, end = 32.dp),
                )
            }
            if (challengeDeepLink) {
                Text(
                    text = t("已完成验证"),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = PinelyColors.SpecifiedBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            signalVerifyDone {
                                challengeDeepLink = false
                                status = "验证完成，正在继续登录…"
                                statusIsError = false
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            if (challenge2046) {
                // 2046 retry: fresh isolation (every restart wipes
                // cookies/storage/cache) PLUS a newly registered PC
                // device, in case the challenge is bound to the
                // persisted device_id. Plain refresh keeps the device.
                Text(
                    text = t("清隔离并换新PC设备重试"),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = PinelyColors.SpecifiedBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { restart(resetDevice = true) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Text(
                text = t("刷新二维码"),
                fontSize = 15.5.sp,
                color = PinelyColors.SpecifiedBlue,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { restart() }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (challengeVisible) {
            Text(
                text = t("取消验证"),
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = PinelyColors.SpecifiedBlue,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .zIndex(3f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        loginWebView?.evaluateJavascript(
                            "window.__pinelyVerifyCancel && " +
                                "window.__pinelyVerifyCancel()",
                            null,
                        )
                        challengeVisible = false
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        }
    }
}


/**
 * 2046 identity-verification page. Shares the process cookie jar
 * with the hidden login WebView (never wiped here), so completing
 * verification is visible to the still-polling check_qrconnect —
 * Android has no per-WebView cookie store, so that sharing is
 * bounded instead: EVERY main-frame navigation (not just the
 * first, natively validated URL) must stay on allowlisted
 * ByteDance https hosts, http is upgraded, app deep links must
 * match the exact-scheme allowlist and are pinned to the
 * official package, and everything else (arbitrary https,
 * intent/file/content/javascript schemes, lookalike deep links)
 * is blocked and reported via [onBlocked]. File/content access
 * is off, mixed content is never allowed, and SSL errors cancel.
 */
@SuppressLint("SetJavaScriptEnabled", "Deprecated")
@Composable
private fun ChallengeWebView(
    url: String,
    onDone: () -> Unit,
    onBlocked: () -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    // Non-state holder: written from AndroidView factory/update.
    val loadedUrl = remember { arrayOfNulls<String>(1) }
    DisposableEffect(Unit) {
        onDispose {
            // Stop/destroy only — never wipe cookies here, the
            // jar is shared with the still-polling login page.
            webViewRef?.let { webView ->
                runCatching {
                    webView.stopLoading()
                    webView.destroy()
                }
            }
            webViewRef = null
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    with(settings) {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        userAgentString =
                            dev.yuxinqiao.kumone.data.soda
                                .SodaHttp.PC_USER_AGENT
                        allowFileAccess = false
                        allowContentAccess = false
                        allowFileAccessFromFileURLs = false
                        allowUniversalAccessFromFileURLs = false
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                        mediaPlaybackRequiresUserGesture = true
                        mixedContentMode = android.webkit.WebSettings
                            .MIXED_CONTENT_NEVER_ALLOW
                        cacheMode = android.webkit.WebSettings
                            .LOAD_NO_CACHE
                    }
                    android.webkit.CookieManager.getInstance()
                        .setAcceptThirdPartyCookies(this, true)
                    // Same Windows UA-metadata override as the
                    // login page, else Sec-CH-UA contradicts the
                    // PC UA inside the verify page itself.
                    dev.yuxinqiao.kumone.data.soda.SodaPcLoginHelper
                        .applyWindowsUserAgentMetadata(this)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request:
                                android.webkit.WebResourceRequest,
                        ): Boolean {
                            val target =
                                request.url?.toString().orEmpty()
                            return handleChallengeNavigation(
                                view, target, onBlocked,
                            )
                        }

                        // Redirects and POST navigations can
                        // bypass shouldOverrideUrlLoading; catch
                        // a main frame that lands off-allowlist.
                        override fun onPageStarted(
                            view: WebView,
                            pageUrl: String?,
                            favicon: android.graphics.Bitmap?,
                        ) {
                            val target = pageUrl.orEmpty()
                            if (target.isEmpty() ||
                                target == "about:blank" ||
                                SodaPcLoginHelper
                                    .isAllowedVerifyUrl(target)
                            ) {
                                return
                            }
                            if (target.startsWith(
                                    "http://", ignoreCase = true,
                                )
                            ) {
                                val upgraded =
                                    "https://" + target.substring(7)
                                if (SodaPcLoginHelper
                                        .isAllowedVerifyUrl(upgraded)
                                ) {
                                    view.stopLoading()
                                    view.loadUrl(upgraded)
                                    return
                                }
                            }
                            RunLog.warn(
                                "qishui",
                                "汽水2046验证页跳转到不允许地址，已拦截：" +
                                    SodaPcLoginHelper
                                        .verifyUrlForLog(target),
                            )
                            view.stopLoading()
                            onBlocked()
                        }

                        override fun onReceivedSslError(
                            view: WebView,
                            handler:
                                android.webkit.SslErrorHandler,
                            error: android.net.http.SslError,
                        ) {
                            handler.cancel()
                        }
                    }
                    loadedUrl[0] = url
                    loadUrl(url)
                }
            },
            update = { webView ->
                // A fresh challenge round replaces the URL while
                // this composable stays up; factory alone would
                // keep showing the previous round's page.
                if (loadedUrl[0] != url) {
                    loadedUrl[0] = url
                    webView.loadUrl(url)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp)),
        )
        Text(
            text = t("已完成验证"),
            fontSize = 15.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onDone() }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * One main-frame navigation from the 2046 verify page. Returns
 * true when the WebView must not load [target] itself.
 */
private fun handleChallengeNavigation(
    view: WebView,
    target: String,
    onBlocked: () -> Unit,
): Boolean {
    if (target == "about:blank") return false
    if (SodaPcLoginHelper.isAllowedVerifyUrl(target)) return false
    // Cleartext bounce to an allowlisted host: upgrade instead
    // of sending the shared session cookies over http.
    if (target.startsWith("http://", ignoreCase = true)) {
        val upgraded = "https://" + target.substring(7)
        if (SodaPcLoginHelper.isAllowedVerifyUrl(upgraded)) {
            view.loadUrl(upgraded)
            return true
        }
    }
    // Verify pages often bounce to the official app; exact
    // scheme + pinned package only, never arbitrary schemes.
    if (SodaPcLoginHelper.isAllowedDeepLink(target)) {
        val opened = SodaPcLoginHelper
            .openDeepLink(view.context, target)
        RunLog.info(
            "qishui",
            "汽水2046验证页深链=" +
                SodaPcLoginHelper.verifyUrlForLog(target) +
                "，打开=" + opened,
        )
        return true
    }
    RunLog.warn(
        "qishui",
        "汽水2046验证页拦截不允许跳转：" +
            SodaPcLoginHelper.verifyUrlForLog(target) +
            "，拒因=" +
            SodaPcLoginHelper.verifyRejectReason(target),
    )
    onBlocked()
    return true
}
