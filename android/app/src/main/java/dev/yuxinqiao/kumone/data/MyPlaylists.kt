package dev.yuxinqiao.kumone.data

import android.content.Context
import dev.yuxinqiao.kumone.data.qq.QQPlatformClientImpl
import dev.yuxinqiao.kumone.data.soda.SodaPlatformClientImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 「我的歌单」platform aggregation (iOS LocalPlaylistsView): each
 * platform's own playlists synced read-only — 网易云 / QQ音乐 split
 * into 创建的歌单 vs 收藏的歌单， 汽水音乐 as one undivided list
 * (iOS shows no kind label for soda). Local aggregate playlists stay
 * a separate section owned by the page; nothing here writes to a
 * platform or deletes anything.
 *
 * [MyPlaylistsLoadState] keeps the section states honest: signed-out
 * (show the iOS 登录后同步 hint) and load-failed (human-readable
 * error + 重试） are different rows, never one blanket empty state.
 * Loading is the page's concern (a null result), matching iOS where
 * qqPlaylists / sodaPlaylists start nil.
 */
enum class MyPlaylistsLoadState { OK, SIGNED_OUT, FAILED }

data class PlatformPlaylistsResult(
    val platform: MusicPlatform,
    /** 创建的歌单 (soda: every synced playlist, iOS has no split). */
    val created: List<Playlist> = emptyList(),
    /** 收藏的歌单 (always empty for soda). */
    val subscribed: List<Playlist> = emptyList(),
    val state: MyPlaylistsLoadState = MyPlaylistsLoadState.OK,
    val errorMessage: String? = null,
) {
    val isEmpty: Boolean get() = created.isEmpty() && subscribed.isEmpty()
}

object MyPlaylists {

    /** Owner of a synced playlist, carried on the model itself
     *  ([Playlist.ownerAccountId]) so same-id playlists from two
     *  accounts never cross. */
    fun ownerOf(playlist: Playlist): String? = playlist.ownerAccountId

    /**
     * Section order (iOS Beta33): 常用音乐软件 first, then the local
     * section (the page inserts it), then the remaining platforms in
     * 网易云 / QQ音乐 / 汽水音乐 order. Display only — it must never
     * influence playback-source order.
     */
    fun orderedPlatforms(common: MusicPlatform): List<MusicPlatform> =
        listOf(common) + MusicPlatform.entries.filter { it != common }

    /** Cheap synchronous sign-in probe, shared with 我喜欢的音乐. */
    fun signedInPlatforms(
        context: Context,
        clients: Map<MusicPlatform, PlatformClient>,
    ): Set<MusicPlatform> = LikedPlaylists.signedInPlatforms(context, clients)

    suspend fun load(
        context: Context,
        platform: MusicPlatform,
        clients: Map<MusicPlatform, PlatformClient>,
    ): PlatformPlaylistsResult = try {
        when (platform) {
            MusicPlatform.NETEASE -> loadNetease(context)
            MusicPlatform.QQ -> loadQq(clients)
            MusicPlatform.SODA -> loadSoda(clients)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        RunLog.warn("my-playlists", "${platform.displayName}歌单同步失败", error)
        PlatformPlaylistsResult(
            platform = platform,
            state = MyPlaylistsLoadState.FAILED,
            errorMessage = userFacingMessage(
                error,
                "${platform.displayName}歌单同步失败，请稍后重试",
            ),
        )
    }

    private suspend fun loadNetease(context: Context): PlatformPlaylistsResult {
        val repository = NeteaseRepository(context)
        if (!repository.isLoggedIn()) {
            return PlatformPlaylistsResult(
                MusicPlatform.NETEASE,
                state = MyPlaylistsLoadState.SIGNED_OUT,
            )
        }
        val uid = repository.account()?.userId
        if (uid == null || uid <= 0L) {
            return PlatformPlaylistsResult(
                MusicPlatform.NETEASE,
                state = MyPlaylistsLoadState.SIGNED_OUT,
            )
        }
        // The subscribed flag splits 创建 / 收藏 (iOS AccountStore).
        val summaries = repository.userPlaylists(uid, limit = 1000)
        // ownPlaylist 只在这种已知自有来源打标: 创建=true,
        // 收藏=false (同名公开歌单不套我喜欢本机封面)。
        val created = summaries.filter { !it.subscribed }
            .map {
                it.toPlaylist().copy(
                    ownPlaylist = true,
                    ownerAccountId = uid.toString(),
                )
            }
        val subscribed = summaries.filter { it.subscribed }
            .map {
                it.toPlaylist().copy(
                    ownPlaylist = false,
                    ownerAccountId = uid.toString(),
                )
            }
        return PlatformPlaylistsResult(
            platform = MusicPlatform.NETEASE,
            created = likedFirst(dedupe(created)),
            subscribed = dedupe(subscribed, exclude = created),
        )
    }

    private suspend fun loadQq(
        clients: Map<MusicPlatform, PlatformClient>,
    ): PlatformPlaylistsResult {
        val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
            ?: return PlatformPlaylistsResult(
                MusicPlatform.QQ,
                state = MyPlaylistsLoadState.FAILED,
                errorMessage = "QQ音乐暂未接通",
            )
        if (!qq.isLoggedIn()) {
            return PlatformPlaylistsResult(
                MusicPlatform.QQ,
                state = MyPlaylistsLoadState.SIGNED_OUT,
            )
        }
        // Created / collected split already classified by the QQ
        // client (上一轮接的收藏接口）; reuse it read-only.
        val playlists = qq.userPlaylists()
        val owner = qq.store.activeSlotId()
        val created = playlists.created.map {
            it.copy(ownPlaylist = true, ownerAccountId = owner)
        }
        return PlatformPlaylistsResult(
            platform = MusicPlatform.QQ,
            created = likedFirst(dedupe(created)),
            subscribed = dedupe(
                playlists.subscribed.map {
                    it.copy(ownPlaylist = false, ownerAccountId = owner)
                },
                exclude = created,
            ),
        )
    }

    private suspend fun loadSoda(
        clients: Map<MusicPlatform, PlatformClient>,
    ): PlatformPlaylistsResult {
        val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
            ?: return PlatformPlaylistsResult(
                MusicPlatform.SODA,
                state = MyPlaylistsLoadState.FAILED,
                errorMessage = "汽水音乐暂未接通",
            )
        if (!soda.isLoggedIn()) {
            return PlatformPlaylistsResult(
                MusicPlatform.SODA,
                state = MyPlaylistsLoadState.SIGNED_OUT,
            )
        }
        // iOS lists soda playlists undivided (kind = nil); a stale
        // session throws a Chinese re-login message, which surfaces
        // as FAILED, not as the signed-out hint.
        return PlatformPlaylistsResult(
            platform = MusicPlatform.SODA,
            // 汽水同步到的都是自有歌单 (含抖音收藏)。
            created = likedFirst(
                dedupe(
                    soda.userPlaylists().map {
                        it.copy(
                            ownPlaylist = true,
                            ownerAccountId =
                                soda.sessionStore.activeAccountId(),
                        )
                    },
                ),
            ),
        )
    }

    /**
     * 「我喜欢」first in every platform section of 我的歌单: the three
     * platforms' liked playlists must be visible at the top of their
     * section, never buried under created/subscribed lists (or lost
     * to dedupe). Title match only — a same-named subscribed list is
     * not promoted, ownPlaylist must already be true.
     */
    fun isLikedPlaylist(playlist: Playlist): Boolean =
        playlist.ownPlaylist && (
            playlist.name.contains("我喜欢") ||
                playlist.name.contains("喜欢的音乐")
            )

    fun likedFirst(playlists: List<Playlist>): List<Playlist> =
        playlists.sortedByDescending { isLikedPlaylist(it) }

    /** One row per platform+owner+id; created wins over
     *  subscribed. Same id under two owners is two rows. */
    private fun dedupe(
        playlists: List<Playlist>,
        exclude: List<Playlist> = emptyList(),
    ): List<Playlist> {
        fun key(playlist: Playlist): String =
            "${playlist.platform.name}:${playlist.ownerAccountId ?: "-"}:" +
                playlist.id
        val seen = exclude.mapTo(HashSet()) { key(it) }
        return playlists.filter {
            it.id.isNotBlank() && seen.add(key(it))
        }
    }

    /**
     * Every playlist of EVERY signed-in account on all three
     * platforms (「我的」页底部「我的歌单」区）: each saved account is
     * fetched with its own credentials, in parallel, without
     * switching any platform's active account. One account failing
     * (expired session etc.) is logged and skipped — it never blanks
     * the other accounts. Local playlists are the page's own section
     * and always render above this list.
     */
    suspend fun loadAllAccounts(
        context: Context,
        clients: Map<MusicPlatform, PlatformClient>,
    ): List<Playlist> = coroutineScope {
        val netease = async {
            runCatching {
                NeteaseRepository(context)
                    .allAccountPlaylistsWithOwner()
                    .map { (owner, summary) ->
                        summary.toPlaylist()
                            .copy(
                                ownPlaylist = !summary.subscribed,
                                ownerAccountId = owner,
                            ) to owner
                    }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                RunLog.warn("my-playlists", "网易云全部账号歌单加载失败", error)
            }.getOrDefault(emptyList())
        }
        val qq = async {
            val client = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
            if (client == null) {
                emptyList()
            } else {
                client.store.slots().flatMap { slot ->
                    runCatching {
                        val result = client.api.userPlaylists(slot.id, slot.cookie)
                        (result.created.map {
                            it.copy(
                                ownPlaylist = true,
                                ownerAccountId = slot.id,
                            )
                        } + result.subscribed.map {
                            it.copy(
                                ownPlaylist = false,
                                ownerAccountId = slot.id,
                            )
                        }).map { it to slot.id }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        RunLog.warn(
                            "my-playlists",
                            "QQ音乐账号歌单加载失败（跳过该账号）",
                            error,
                        )
                    }.getOrDefault(emptyList())
                }
            }
        }
        val soda = async {
            val client = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
            if (client == null) {
                emptyList()
            } else {
                client.sessionStore.accounts().flatMap { account ->
                    runCatching {
                        client.userPlaylists(account.cookie)
                            .map {
                                it.copy(
                                    ownPlaylist = true,
                                    ownerAccountId = account.id,
                                ) to account.id
                            }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        RunLog.warn(
                            "my-playlists",
                            "汽水音乐账号歌单加载失败（跳过该账号）",
                            error,
                        )
                    }.getOrDefault(emptyList())
                }
            }
        }
        // Dedupe key includes the owner: two accounts' same-id
        // playlists are two rows, not one.
        val seen = HashSet<String>()
        (netease.await() + qq.await() + soda.await())
            .sortedByDescending { isLikedPlaylist(it.first) }
            .filter { (playlist, owner) ->
                playlist.id.isNotBlank() && seen.add(
                    "${playlist.platform.name}:$owner:${playlist.id}",
                )
            }
            .map { it.first }
    }

    /**
     * Tracks of one synced playlist, for 导入到本地歌单 and for the
     * in-page detail fallback when the host did not inject its own
     * playlist-detail opener. Original platform only, read-only.
     */
    suspend fun loadTracks(
        context: Context,
        playlist: Playlist,
        clients: Map<MusicPlatform, PlatformClient>,
    ): List<Track> = when (playlist.platform) {
        MusicPlatform.NETEASE -> {
            val id = playlist.id.toLongOrNull()
                ?: error("网易云歌单打开失败，请稍后重试")
            NeteaseRepository(context)
                .playlistDetail(id, playlist.ownerAccountId)
                .tracks.map { it.toTrack() }
        }
        MusicPlatform.QQ -> {
            val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
                ?: error("QQ音乐暂未接通")
            val owner = playlist.ownerAccountId
            if (owner != null) {
                // Owner named but its cookie is gone: fail loudly
                // instead of loading under the active account
                // (same-id playlist of another account).
                val ownerCookie = qq.store.slots()
                    .firstOrNull { it.id == owner }?.cookie
                    ?: error("QQ音乐账号已退出，请重新登录后打开歌单")
                qq.playlistDetailFor(playlist.id, ownerCookie).tracks
            } else {
                qq.playlistDetail(playlist.id).tracks
            }
        }
        MusicPlatform.SODA -> {
            val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
                ?: error("汽水音乐暂未接通")
            // Soda detail throws on an empty track list; a playlist
            // the server itself reports as empty is genuinely empty.
            val ownerCookie = playlist.ownerAccountId?.let { owner ->
                soda.sessionStore.accounts()
                    .firstOrNull { it.id == owner }?.cookie
                    ?: error("汽水音乐账号已退出，请重新登录后打开歌单")
            }
            try {
                soda.playlistDetail(playlist, ownerCookie).second
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (playlist.trackCount == 0L) emptyList() else throw error
            }
        }
    }
}
