package dev.yuxinqiao.kumone.data

/**
 * Pinely Android shared models. This file is the single source of truth for
 * cross-platform domain types (mirrors the iOS Track / PlatformTrackRef /
 * account-slot shapes in Sources/Kite/Core/Platforms). Do not redefine these
 * types in UI or playback code.
 */

enum class MusicPlatform(val displayName: String, val badge: String) {
    NETEASE("网易云音乐", "网易云"),
    QQ("QQ音乐", "QQ"),
    SODA("汽水音乐", "汽水"),
}

data class Track(
    val id: String,
    val platform: MusicPlatform,
    val title: String,
    val artists: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val subtitle: String? = null,
    /** Grey / no-VIP track: never play the preview, walk the audio-source order instead. */
    val grey: Boolean = false,
    /** VIP-only track (iOS fee == 1): drives the VIP标 on rows. */
    val vip: Boolean = false,
    /** Real album id/mid (网易云 album id, QQ albumMid, 汽水 album id),
     *  filled by the platform parsers. Plugin musicInfo forwards it
     *  (Dialen/星海 send albumId to their backends); it used to live
     *  only in side registries the plugin runtime could not reach,
     *  so plugins always received "". Null when the source payload
     *  did not carry one. */
    val albumId: String? = null,
    /** QQ file media_mid (strMediaMid), for plugin musicInfo. */
    val mediaMid: String? = null,
) {
    val key: String get() = "${platform.name}:$id"
}

data class Playlist(
    val id: String,
    val platform: MusicPlatform,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Long = 0L,
    val playCount: Long = 0L,
    val description: String? = null,
    /**
     * True only for the signed-in account's OWN playlist （创建的
     * 歌单 / 汽水自有歌单）, set at the known-own sources
     * (MyPlaylists / 资料库创建区）. Default false: 搜索 / 推荐 /
     * 货架 / 榜单 / 专辑等公开歌单与收藏的歌单都是 false, so the
     * 「我喜欢 / 抖音收藏」本机封面 (LibLikedCoverStore) can never
     * be misapplied to a same-named public playlist.
     */
    val ownPlaylist: Boolean = false,
    /**
     * Owning account slot id when this playlist came from a
     * specific signed-in account （我的歌单/全部账号聚合）.
     * Two accounts can own same-id playlists: dedupe keys and
     * detail loading must include the owner and use that
     * account's cookie, never whichever account is active.
     * Null for public/search/recommended playlists.
     */
    val ownerAccountId: String? = null,
)

/** One timed word (or short run) inside a lyric line: measured timing from
 *  NetEase `yrc` / Soda word tags / inline QQ word tags when the platform
 *  carries it (mirrors iOS `LyricWord`). [startMs] is absolute track time. */
data class LyricWord(
    val text: String,
    val startMs: Long,
    val durationMs: Long,
) {
    val endMs: Long get() = startMs + durationMs
}

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    /** Per-word measured timing for karaoke highlighting; empty when the
     *  platform only gave line timing (UI spreads the line instead).
     *  When non-empty, the words' text joined is exactly [text]. */
    val words: List<LyricWord> = emptyList(),
    /** When the line's singing ends (yrc/Soda line duration), if known. */
    val endMs: Long? = null,
)

/** One saved login slot. Platforms may hold many slots at once; logging in
 *  never evicts another slot (iOS rule). Custom nickname/avatar are local-only. */
data class AccountSlot(
    val id: String,
    val platform: MusicPlatform,
    val nickname: String,
    val avatarUrl: String? = null,
    val customNickname: String? = null,
    val customAvatarUri: String? = null,
    val active: Boolean = false,
    /**
     * Handle shown under the nickname （账号行副标题， iOS
     * accountHandle): "QQ号 xxx" / "抖音号 xxx". Only ever
     * what the platform actually reported — a non-numeric QQ
     * slot id (微信扫码 shapes) is NOT a 微信号 and stays null.
     */
    val accountHandle: String? = null,
    /** Membership as the platform reported it; null = unknown/none. */
    val membership: MembershipBadgeInfo? = null,
) {
    val displayName: String get() = customNickname?.takeIf { it.isNotBlank() } ?: nickname
}

/** Membership badge kinds, mirroring iOS `MembershipKind`. */
enum class MembershipKind {
    NETEASE_VINYL, NETEASE_SVIP,
    QQ_GREEN_DIAMOND, QQ_LUXURY_GREEN_DIAMOND, QQ_SVIP,
    SODA_VIP, GENERIC_VIP,
}

/**
 * Membership badge as the platform reports it (iOS `MembershipBadgeInfo`):
 * level is null when the platform confirms membership but reports no
 * level — never a fabricated level. Label e.g. "黑胶SVIP Lv7".
 */
data class MembershipBadgeInfo(val kind: MembershipKind, val level: Int? = null) {
    val label: String
        get() {
            val base = when (kind) {
                MembershipKind.NETEASE_VINYL -> "黑胶VIP"
                MembershipKind.NETEASE_SVIP -> "黑胶SVIP"
                MembershipKind.QQ_GREEN_DIAMOND -> "绿钻"
                MembershipKind.QQ_LUXURY_GREEN_DIAMOND -> "豪华绿钻"
                MembershipKind.QQ_SVIP -> "SVIP"
                MembershipKind.SODA_VIP -> "汽水会员"
                MembershipKind.GENERIC_VIP -> "VIP"
            }
            return if (level != null && level > 0) "$base Lv$level" else base
        }

    companion object {
        /** NetEase from profile `vipType` alone (110+ = 黑胶SVIP); no level known. */
        fun netease(vipType: Long): MembershipBadgeInfo? = when {
            vipType <= 0L -> null
            vipType >= 100L -> MembershipBadgeInfo(MembershipKind.NETEASE_SVIP)
            else -> MembershipBadgeInfo(MembershipKind.NETEASE_VINYL)
        }
    }
}

/** One row of 设置 → 查看音源. Locked rows (QQ/汽水/pyncmd) can be reordered
 *  but never switched off, matching iOS. */
data class AudioSourceItem(
    val id: String,
    val name: String,
    val locked: Boolean = false,
    val enabled: Boolean = true,
    val note: String? = null,
)

object AudioSources {
    /** Combined 酷狗/酷我 row id; last in the iOS default order. */
    const val KUGOU_KUWO_ID = "builtin:kugouKuwo"

    // Fresh-install seed for the builtin rows. Full default order
    // (2027-01-02): QQ音乐 / 汽水音乐 / 星海 / Dialen / pyncmd /
    // 酷狗·酷我 — the bundled plugin rows slot in before pyncmd via
    // PluginAudioSources.reconcile, so pyncmd sits fifth here, not
    // third. All rows default on (bundled plugins and 酷狗/酷我
    // default ON, manual off afterwards; QQ/汽水/pyncmd unlockable
    // since iOS v0.1.9).
    val defaults: List<AudioSourceItem> = listOf(
        AudioSourceItem("builtin:qqmusic", "QQ音乐"),
        AudioSourceItem("builtin:qishui", "汽水音乐"),
        AudioSourceItem(
            "builtin:pyncmd", "pyncmd",
            note = "补网易云会员歌曲",
        ),
        AudioSourceItem(KUGOU_KUWO_ID, "酷狗 / 酷我"),
        // Plugin rows (plugin:<id>) are owned by data/plugins
        // PluginAudioSources.sync: bundled 星海/Dialen slot in before
        // pyncmd in that order, imports before 酷狗/酷我. Do not
        // hardcode them here or deleted bundled plugins would
        // resurrect as zombie rows. Full default order: QQ / 汽水 /
        // 星海 / Dialen / pyncmd / 酷狗·酷我.
    )
}

/** Thrown by platform clients whose Beta1 implementation is only a skeleton.
 *  UI must surface this as 「Beta1 未接通」, never fake success. */
class NotConnectedException(message: String) : Exception(message)

/**
 * Platform client shape mirroring iOS AggregatePlatformService dispatch:
 * search / resolve playable URL / lyrics, always original-platform first.
 * Implementations: NeteasePlatformClient (real, wraps the Rust core),
 * QQMusicClient / SodaMusicClient (Beta1 skeletons).
 */
interface PlatformClient {
    val platform: MusicPlatform
    suspend fun search(keyword: String): List<Track>
    /** Returns a full-track playable URL. Must never return a preview URL. */
    suspend fun resolvePlayableUrl(track: Track): String
    suspend fun lyrics(track: Track): List<LyricLine>
}
