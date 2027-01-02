package dev.yuxinqiao.kumone.data

import android.content.Context
import dev.yuxinqiao.kumone.core.FfiPlaylistSummary
import dev.yuxinqiao.kumone.data.netease.NeteaseExtras
import dev.yuxinqiao.kumone.data.netease.NeteaseTrackJson
import dev.yuxinqiao.kumone.data.netease.NeteaseWebClient
import dev.yuxinqiao.kumone.data.netease.SharedPrefsNeteaseCookieStore
import dev.yuxinqiao.kumone.data.netease.SnapshotNeteaseCookieStore
import dev.yuxinqiao.kumone.data.qq.QQPlatformClientImpl
import dev.yuxinqiao.kumone.data.soda.SodaPlatformClientImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * 「我喜欢的音乐」aggregation (iOS LikedSongsView): each platform tab is
 * that platform's own liked playlist pulled from the server — 网易云
 * 「<昵称>喜欢的音乐」(specialType 5 on iOS; the Rust FFI summary does
 * not carry specialType, so it is matched by title, then the first
 * created list, mirroring iOS `likedSongsPlaylist`'s fallback), QQ音乐
 * 「我喜欢」, 汽水音乐「我喜欢」. The page must never render the
 * device-local favorites list alone as if it were the platform list:
 * a freshly signed-in account has no local hearts yet, which is
 * exactly the Beta2 "我喜欢的音乐什么都没有" report.
 *
 * Local hearts still merge in (platform order first, local-only tracks
 * of the same platform appended) so a song hearted inside Pinely but
 * not yet synced to the platform does not vanish from the page.
 *
 * [LikedLoadState] keeps the empty states honest: signed-out /
 * liked-playlist-not-found / load-failed / genuinely-empty are four
 * different screens, never one blanket "还没有喜欢的音乐".
 */
enum class LikedLoadState { OK, SIGNED_OUT, NOT_FOUND, FAILED }

data class LikedPlaylistResult(
    val platform: MusicPlatform,
    /** The platform liked playlist (cover / counts for the header). */
    val playlist: Playlist? = null,
    /** Server tracks of the liked playlist, platform order. */
    val tracks: List<Track> = emptyList(),
    val state: LikedLoadState = LikedLoadState.OK,
    val errorMessage: String? = null,
) {
    val signedIn: Boolean get() = state != LikedLoadState.SIGNED_OUT
}

object LikedPlaylists {

    /**
     * Default tab: 设置 → 常用音乐软件 first (display only, iOS rule).
     * When the common platform is not signed in but another one is,
     * land on the first signed-in platform instead of an empty
     * signed-out tab — the common platform still wins whenever it is
     * signed in.
     */
    fun initialPlatform(
        common: MusicPlatform,
        signedIn: Set<MusicPlatform>,
    ): MusicPlatform {
        if (common in signedIn || signedIn.isEmpty()) return common
        return MusicPlatform.entries.firstOrNull { it in signedIn } ?: common
    }

    /** Cheap synchronous sign-in probe per platform (cookie presence). */
    fun signedInPlatforms(
        context: Context,
        clients: Map<MusicPlatform, PlatformClient>,
    ): Set<MusicPlatform> {
        val signedIn = mutableSetOf<MusicPlatform>()
        if (runCatching { NeteaseRepository(context).isLoggedIn() }
                .getOrDefault(false)
        ) {
            signedIn.add(MusicPlatform.NETEASE)
        }
        if ((clients[MusicPlatform.QQ] as? QQPlatformClientImpl)
                ?.isLoggedIn() == true
        ) {
            signedIn.add(MusicPlatform.QQ)
        }
        if ((clients[MusicPlatform.SODA] as? SodaPlatformClientImpl)
                ?.isLoggedIn() == true
        ) {
            signedIn.add(MusicPlatform.SODA)
        }
        return signedIn
    }

    /**
     * Platform tracks first (server order), then local-only favorites
     * of the same platform; de-duplicated by track key. A local copy
     * of a platform track never replaces the fresher server row.
     */
    fun merge(platformTracks: List<Track>, localTracks: List<Track>): List<Track> {
        val seen = HashSet<String>()
        return (platformTracks + localTracks).filter { seen.add(it.key) }
    }

    /**
     * 网易云 liked summary fallback: own playlist whose name is
     * exactly 我喜欢 or ends 喜欢的音乐. Never an arbitrary first
     * row — that opened some other playlist as 我喜欢. The stable
     * specialType==5 identity is tried first in loadNetease.
     */
    fun neteaseLikedSummary(
        summaries: List<FfiPlaylistSummary>,
    ): FfiPlaylistSummary? =
        summaries.firstOrNull {
            !it.subscribed &&
                (it.name == "我喜欢" || it.name.endsWith("喜欢的音乐"))
        }

    suspend fun load(
        context: Context,
        platform: MusicPlatform,
        clients: Map<MusicPlatform, PlatformClient>,
    ): LikedPlaylistResult = try {
        when (platform) {
            MusicPlatform.NETEASE -> loadNetease(context)
            MusicPlatform.QQ -> loadQq(clients)
            MusicPlatform.SODA -> loadSoda(clients)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        RunLog.warn("liked", "${platform.displayName}我喜欢加载失败", error)
        LikedPlaylistResult(
            platform = platform,
            state = LikedLoadState.FAILED,
            errorMessage = userFacingMessage(
                error,
                "${platform.displayName}我喜欢的音乐加载失败，请稍后重试",
            ),
        )
    }

    private suspend fun loadNetease(context: Context): LikedPlaylistResult {
        val repository = NeteaseRepository(context)
        if (!repository.isLoggedIn()) {
            return LikedPlaylistResult(
                MusicPlatform.NETEASE,
                state = LikedLoadState.SIGNED_OUT,
            )
        }
        val uid = repository.account()?.userId
        if (uid == null || uid <= 0L) {
            return LikedPlaylistResult(
                MusicPlatform.NETEASE,
                state = LikedLoadState.SIGNED_OUT,
            )
        }
        val summaries = repository.userPlaylists(uid, limit = 1000)
        // Stable identity: specialType==5 + own creator uid from
        // the web user/playlist payload, before any title match.
        val stableId = runCatching {
            val response = NeteaseWebClient(context).weapi(
                "/user/playlist",
                mapOf("uid" to uid, "limit" to 1000, "offset" to 0),
            )
            val array = response.optJSONArray("playlist")
            var found: Long? = null
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val creatorUid = item.optJSONObject("creator")
                        ?.optLong("userId") ?: 0L
                    if (item.optInt("specialType") == 5 &&
                        creatorUid == uid
                    ) {
                        found = item.optLong("id").takeIf { it > 0 }
                        break
                    }
                }
            }
            found
        }.getOrNull()
        val liked = summaries.firstOrNull { it.id == stableId }
            ?: neteaseLikedSummary(summaries)
            ?: return LikedPlaylistResult(
                MusicPlatform.NETEASE,
                state = LikedLoadState.NOT_FOUND,
            )
        // Web detail first: it carries fee (VIP标) + privileges and the
        // full track list (iOS /v6/playlist/detail n=100000). The Rust
        // FFI detail is the proven fallback when the web shape fails.
        val web = try {
            neteaseWebDetail(context, liked.id, uid.toString())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            RunLog.warn("liked", "网易云我喜欢 web 详情失败，回落 FFI", error)
            null
        }
        if (web != null && (web.tracks.isNotEmpty() || liked.trackCount == 0L)) {
            return web
        }
        val detail = repository.playlistDetail(liked.id, uid.toString())
        return LikedPlaylistResult(
            platform = MusicPlatform.NETEASE,
            playlist = detail.summary.toPlaylist().let { summary ->
                summary.copy(
                    ownerAccountId = uid.toString(),
                    coverUrl = summary.coverUrl ?: liked.coverImgUrl,
                    trackCount = maxOf(summary.trackCount, liked.trackCount),
                    playCount = maxOf(summary.playCount, liked.playCount),
                )
            },
            tracks = detail.tracks.map { it.toTrack() },
        )
    }

    private suspend fun neteaseWebDetail(
        context: Context,
        playlistId: Long,
        ownerAccountId: String? = null,
    ): LikedPlaylistResult {
        val response = NeteaseWebClient(context).weapi(
            "/v6/playlist/detail",
            mapOf("id" to playlistId, "n" to 100_000, "s" to 8),
        )
        val playlist = response.optJSONObject("playlist")
            ?: error("网易云未返回歌单详情，请重试")
        val privileges = HashMap<Long, JSONObject>()
        response.optJSONArray("privileges")?.let { array ->
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                privileges[item.optLong("id")] = item
            }
        }
        val tracks = NeteaseTrackJson.parseArray(playlist.optJSONArray("tracks"))
            .map { track ->
                val privilege = privileges[track.id.toLongOrNull() ?: -1L]
                val pl = privilege?.optInt("pl", -1) ?: -1
                if (privilege != null && pl == 0 && !track.grey) {
                    track.copy(grey = true)
                } else {
                    track
                }
            }
        if (tracks.size < playlist.optLong("trackCount")) {
            RunLog.warn(
                "liked",
                "网易云我喜欢未读全：${tracks.size}/" +
                    "${playlist.optLong("trackCount")}首",
            )
        }
        return LikedPlaylistResult(
            platform = MusicPlatform.NETEASE,
            playlist = Playlist(
                id = playlist.optLong("id", playlistId).toString(),
                platform = MusicPlatform.NETEASE,
                name = playlist.optString("name"),
                coverUrl = playlist.optString("coverImgUrl")
                    .takeIf { it.isNotBlank() },
                trackCount = playlist.optLong("trackCount"),
                playCount = playlist.optLong("playCount"),
                description = playlist.optString("description")
                    .takeIf { it.isNotBlank() },
                ownerAccountId = ownerAccountId,
            ),
            tracks = tracks,
        )
    }

    private suspend fun loadQq(
        clients: Map<MusicPlatform, PlatformClient>,
        snapshot: Pair<String, String>? = null,
    ): LikedPlaylistResult {
        val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
            ?: return LikedPlaylistResult(
                MusicPlatform.QQ,
                state = LikedLoadState.FAILED,
                errorMessage = "QQ音乐暂未接通",
            )
        if (snapshot == null && !qq.isLoggedIn()) {
            return LikedPlaylistResult(
                MusicPlatform.QQ,
                state = LikedLoadState.SIGNED_OUT,
            )
        }
        val playlists = if (snapshot != null) {
            qq.userPlaylistsFor(snapshot.first, snapshot.second)
        } else {
            qq.userPlaylists()
        }
        // playlists.liked is the dirId-201 row (stable); fallback
        // is exact title among own created only.
        val liked = playlists.liked
            ?: playlists.created.firstOrNull {
                it.name == "我喜欢" || it.name.endsWith("喜欢的音乐")
            }
            ?: return LikedPlaylistResult(
                MusicPlatform.QQ,
                state = LikedLoadState.NOT_FOUND,
            )
        val detail = if (snapshot != null) {
            qq.playlistDetailFor(liked.id, snapshot.second)
        } else {
            qq.playlistDetail(liked.id)
        }
        return LikedPlaylistResult(
            platform = MusicPlatform.QQ,
            playlist = detail.playlist.copy(
                ownerAccountId = snapshot?.first ?: qq.store.activeSlotId(),
                name = detail.playlist.name.ifBlank { liked.name },
                coverUrl = detail.playlist.coverUrl ?: liked.coverUrl,
                trackCount = maxOf(
                    detail.playlist.trackCount,
                    liked.trackCount,
                    detail.tracks.size.toLong(),
                ),
                playCount = maxOf(detail.playlist.playCount, liked.playCount),
            ),
            tracks = detail.tracks,
        )
    }

    private suspend fun loadSoda(
        clients: Map<MusicPlatform, PlatformClient>,
        cookieSnapshot: String? = null,
    ): LikedPlaylistResult {
        val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
            ?: return LikedPlaylistResult(
                MusicPlatform.SODA,
                state = LikedLoadState.FAILED,
                errorMessage = "汽水音乐暂未接通",
            )
        if (cookieSnapshot == null && !soda.isLoggedIn()) {
            return LikedPlaylistResult(
                MusicPlatform.SODA,
                state = LikedLoadState.SIGNED_OUT,
            )
        }
        val playlists = soda.userPlaylists(cookieSnapshot)
        val accountId = cookieSnapshot?.let {
            dev.yuxinqiao.kumone.data.soda.SodaSessionStore.accountId(it)
        } ?: soda.sessionStore.activeAccount()?.id
        val liked = soda.likedPlaylist(playlists, accountId)
            ?: return LikedPlaylistResult(
                MusicPlatform.SODA,
                state = LikedLoadState.NOT_FOUND,
            )
        // Soda detail throws on an empty track list; a liked playlist
        // the server itself reports as empty is genuinely empty, not
        // a load failure.
        val detail = try {
            soda.playlistDetail(liked, cookieSnapshot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (liked.trackCount == 0L) {
                return LikedPlaylistResult(
                    platform = MusicPlatform.SODA,
                    playlist = liked.copy(ownerAccountId = accountId),
                    tracks = emptyList(),
                )
            }
            throw error
        }
        return LikedPlaylistResult(
            platform = MusicPlatform.SODA,
            playlist = detail.first.copy(
                ownerAccountId = accountId,
                name = detail.first.name.ifBlank { liked.name },
                coverUrl = detail.first.coverUrl ?: liked.coverUrl,
                trackCount = maxOf(
                    detail.first.trackCount,
                    liked.trackCount,
                    detail.second.size.toLong(),
                ),
                playCount = maxOf(detail.first.playCount, liked.playCount),
            ),
            tracks = detail.second,
        )
    }

    /**
     * 心动模式 (iOS intelligenceList): queue generated from a seed song
     * in the liked playlist. Returns empty when unavailable; the UI
     * says so instead of faking a shuffle.
     */
    suspend fun heartbeat(
        context: Context,
        playlistId: String,
        seed: Track,
    ): List<Track> {
        val songId = seed.id.toLongOrNull() ?: return emptyList()
        val listId = playlistId.toLongOrNull() ?: return emptyList()
        val response = NeteaseWebClient(context).weapi(
            "/playmode/intelligence/list",
            mapOf(
                "songId" to songId,
                "type" to "fromPlayOne",
                "playlistId" to listId,
                "startMusicId" to songId,
                "count" to 1,
            ),
        )
        val data = response.optJSONArray("data") ?: return emptyList()
        return buildList {
            for (i in 0 until data.length()) {
                val info = data.optJSONObject(i)?.optJSONObject("songInfo")
                    ?: continue
                NeteaseTrackJson.parse(info)?.let(::add)
            }
        }
    }

    /** 网易云 unlike sync for a heart tap on the liked page. */
    suspend fun neteaseUnlike(context: Context, track: Track) {
        setFavorite(context, emptyMap(), track, favorite = false)
    }

    /**
     * Sync one heart to the track's own platform「我喜欢」.
     *
     * The write is read back from the platform liked list before it
     * counts as synced: QQ in particular can answer code 0 while
     * silently dropping a write it dislikes, and a bare HTTP 200
     * from Soda proves nothing either. One delayed re-read absorbs
     * ordinary eventual consistency; still mismatched after that is
     * reported as a failure instead of fake success. Callers keep
     * the local heart either way and surface the failure.
     */
    suspend fun setFavorite(
        context: Context,
        clients: Map<MusicPlatform, PlatformClient>,
        track: Track,
        favorite: Boolean,
    ) {
        // Account snapshot captured once at entry: the write and
        // its read-back belong to this account even if the user
        // switches accounts while they run. Re-reading "active"
        // per step is how a heart landed in account A got
        // "verified" against account B's liked list.
        when (track.platform) {
            MusicPlatform.NETEASE -> {
                val jar = SharedPrefsNeteaseCookieStore(context).snapshot()
                if (jar["MUSIC_U"].isNullOrBlank()) {
                    throw IllegalStateException(
                        "未登录网易云音乐，本机状态已改但未同步到网易云我喜欢",
                    )
                }
                val id = track.id.toLongOrNull()?.takeIf { it > 0L }
                    ?: throw IllegalStateException("网易云收藏同步失败：歌曲 ID 无效")
                val extras = NeteaseExtras(
                    NeteaseWebClient(SnapshotNeteaseCookieStore(jar)),
                )
                val uid = extras.accountUid()
                    ?: throw IllegalStateException(
                        "网易云收藏同步前未拿到账号，本机状态已改但未同步",
                    )
                extras.likeTrack(id, like = favorite)
                verifyFavorite(track, favorite) {
                    id in extras.likedTrackIds(uid)
                }
            }
            MusicPlatform.QQ -> {
                val qq = clients[MusicPlatform.QQ] as? QQPlatformClientImpl
                    ?: throw IllegalStateException("QQ音乐暂未接通，本机状态已改但未同步")
                val slot = qq.store.activeSlot()
                    ?: throw IllegalStateException(
                        "未登录QQ音乐，本机状态已改但未同步到QQ我喜欢",
                    )
                val snapshot = slot.id to slot.cookie
                qq.setLiked(track, favorite, snapshot.second)
                verifyFavorite(track, favorite) {
                    // Dedicated ids readback via dirId-201, paged
                    // to completion; full-detail fallback only
                    // when the stable id is unknown.
                    val mids = qq.api.likedTrackMids(
                        snapshot.first, snapshot.second,
                    )
                    if (mids != null) {
                        track.id in mids
                    } else {
                        val result = loadQq(clients, snapshot)
                        if (result.state != LikedLoadState.OK) {
                            throw IllegalStateException(
                                result.errorMessage
                                    ?: "QQ音乐我喜欢回读失败",
                            )
                        }
                        result.tracks.any { it.key == track.key }
                    }
                }
            }
            MusicPlatform.SODA -> {
                val soda = clients[MusicPlatform.SODA] as? SodaPlatformClientImpl
                    ?: throw IllegalStateException("汽水音乐暂未接通，本机状态已改但未同步")
                val account = soda.sessionStore.activeAccount()
                    ?: throw IllegalStateException(
                        "未登录汽水音乐，本机状态已改但未同步到汽水我喜欢",
                    )
                soda.setLiked(track, favorite, account.cookie)
                verifyFavorite(track, favorite) {
                    val ids = soda.likedTrackIds(account.id, account.cookie)
                    if (ids != null) {
                        track.id in ids
                    } else {
                        val result = loadSoda(clients, account.cookie)
                        if (result.state != LikedLoadState.OK) {
                            throw IllegalStateException(
                                result.errorMessage
                                    ?: "汽水音乐我喜欢回读失败",
                            )
                        }
                        result.tracks.any { it.key == track.key }
                    }
                }
            }
        }
        RunLog.info(
            "liked",
            "${track.platform.displayName}收藏已同步到我喜欢：" +
                "《${track.title}》favorite=$favorite",
        )
    }

    /** Read-back through [readPresent], which closes over the
     *  same account snapshot as the write. */
    private suspend fun verifyFavorite(
        track: Track,
        favorite: Boolean,
        readPresent: suspend () -> Boolean,
    ) {
        var lastError: Exception? = null
        for (attempt in 1..2) {
            if (attempt > 1) delay(1_200L)
            try {
                if (readPresent() == favorite) return
                lastError = IllegalStateException(
                    "${track.platform.displayName}收藏同步未生效：" +
                        "回读我喜欢${if (favorite) "没有这首歌" else "仍有这首歌"}",
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError
            ?: IllegalStateException("${track.platform.displayName}收藏同步确认失败")
    }
}
