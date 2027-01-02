package dev.yuxinqiao.kumone.data.netease

import android.content.Context
import android.util.Base64
import dev.yuxinqiao.kumone.data.DurableStore
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local aggregate playlists + cross-platform favorites.
 * Ported from iOS `LocalAggregatePlaylistStore.swift` and
 * `CrossPlatformFavoritesStore.swift`.
 *
 * Playlists live only on this device (never uploaded), mix 网易云/QQ/汽水
 * tracks in one manually-ordered list, and export/import as `.kiteplaylist`
 * JSON backup files. The envelope and the per-track encoding intentionally
 * match the iOS Codable shapes (`format: "kite.local-playlist"`, version 1,
 * ISO-8601 dates, cover as base64, tracks in iOS Track shape with
 * `kitePlatformRef` for QQ/汽水）, so a backup exported on iPhone imports on
 * Android and vice versa.
 */

data class LocalPlaylistEntry(
    val id: String = UUID.randomUUID().toString(),
    val track: Track,
    val addedAtMs: Long = System.currentTimeMillis(),
) {
    /** Stable identity of the underlying song, used to refuse duplicates. */
    val identityKey: String get() = track.key
}

data class LocalAggregatePlaylist(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val intro: String = "",
    /** JPEG cover bytes, stored inline so backups are self-contained. */
    val coverData: ByteArray? = null,
    val entries: List<LocalPlaylistEntry> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val tracks: List<Track> get() = entries.map { it.track }
    val trackCount: Int get() = entries.size

    // ByteArray needs content equality for a data class.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LocalAggregatePlaylist) return false
        return id == other.id && name == other.name && intro == other.intro &&
            entries == other.entries && createdAtMs == other.createdAtMs &&
            updatedAtMs == other.updatedAtMs &&
            ((coverData == null && other.coverData == null) ||
                (coverData != null && other.coverData != null &&
                    coverData.contentEquals(other.coverData)))
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + entries.hashCode()
        result = 31 * result + (coverData?.contentHashCode() ?: 0)
        return result
    }
}

class LocalPlaylistBackupException(message: String) : Exception(message)

/** `.kiteplaylist` backup envelope encode/decode (iOS LocalPlaylistBackup). */
object LocalPlaylistBackup {
    const val FORMAT_IDENTIFIER = "kite.local-playlist"
    const val CURRENT_VERSION = 1
    const val FILE_EXTENSION = "kiteplaylist"
    const val MAX_ENTRIES = 5000
    const val MAX_COVER_BYTES = 8 * 1024 * 1024
    const val MAX_BACKUP_BYTES = 32 * 1024 * 1024

    fun encode(playlist: LocalAggregatePlaylist): ByteArray {
        val envelope = JSONObject()
            .put("format", FORMAT_IDENTIFIER)
            .put("version", CURRENT_VERSION)
            .put("exportedAt", iso8601(System.currentTimeMillis()))
            .put("playlist", encodePlaylist(playlist))
        return envelope.toString(2).toByteArray(Charsets.UTF_8)
    }

    /**
     * Parses and validates a backup file, returning a cleaned playlist:
     * trimmed name, unrestorable/duplicate entries dropped (order kept),
     * oversized cover dropped, fresh id so import never overwrites.
     */
    fun decode(data: ByteArray): LocalAggregatePlaylist {
        if (data.size > MAX_BACKUP_BYTES) {
            throw LocalPlaylistBackupException("备份文件过大，无法导入")
        }
        val envelope = runCatching {
            JSONObject(String(data, Charsets.UTF_8))
        }.getOrElse {
            throw LocalPlaylistBackupException("这不是 Pinely 本地歌单备份文件")
        }
        if (envelope.optString("format") != FORMAT_IDENTIFIER) {
            throw LocalPlaylistBackupException("这不是 Pinely 本地歌单备份文件")
        }
        val version = envelope.optInt("version", CURRENT_VERSION)
        if (version !in 1..CURRENT_VERSION) {
            throw LocalPlaylistBackupException(
                "备份文件版本 $version 不受支持，请更新 Pinely 后再导入",
            )
        }
        val raw = envelope.optJSONObject("playlist")
            ?.let { decodePlaylist(it, MAX_ENTRIES) }
            ?: throw LocalPlaylistBackupException("这不是 Pinely 本地歌单备份文件")
        val name = raw.name.trim()
        if (name.isEmpty()) {
            throw LocalPlaylistBackupException("备份文件里的歌单没有名称")
        }
        val seen = HashSet<String>()
        val entries = raw.entries
            .filter { isRestorable(it.track) && seen.add(it.identityKey) }
            .take(MAX_ENTRIES)
        if (entries.isEmpty()) {
            throw LocalPlaylistBackupException("备份文件里没有可恢复的歌曲")
        }
        return raw.copy(
            id = UUID.randomUUID().toString(),
            name = name,
            coverData = raw.coverData?.takeIf { it.size <= MAX_COVER_BYTES },
            entries = entries,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    /** A track that can be rebuilt after restore: any platform track with a
     *  non-empty id. (Local files are never accepted, as on iOS.) */
    fun isRestorable(track: Track): Boolean = track.id.isNotBlank() &&
        (track.platform != MusicPlatform.NETEASE ||
            (track.id.toLongOrNull() ?: 0L) > 0L)

    // ---- iOS-shape JSON ----

    internal fun encodePlaylist(playlist: LocalAggregatePlaylist): JSONObject {
        val obj = JSONObject()
            .put("id", playlist.id.uppercase())
            .put("name", playlist.name)
            .put("intro", playlist.intro)
            .put("createdAt", iso8601(playlist.createdAtMs))
            .put("updatedAt", iso8601(playlist.updatedAtMs))
        playlist.coverData?.let {
            obj.put("coverData", Base64.encodeToString(it, Base64.NO_WRAP))
        }
        val entries = JSONArray()
        playlist.entries.forEach { entry ->
            entries.put(
                JSONObject()
                    .put("id", entry.id.uppercase())
                    .put("track", encodeIosTrack(entry.track))
                    .put("addedAt", iso8601(entry.addedAtMs)),
            )
        }
        obj.put("entries", entries)
        return obj
    }

    internal fun decodePlaylist(
        obj: JSONObject,
        maxEntries: Int = Int.MAX_VALUE,
    ): LocalAggregatePlaylist {
        val entriesArray = obj.optJSONArray("entries")
        val entries = buildList {
            if (entriesArray != null) {
                for (i in 0 until entriesArray.length()) {
                    if (size >= maxEntries) break
                    val entryObj = entriesArray.optJSONObject(i) ?: continue
                    val track = entryObj.optJSONObject("track")
                        ?.let { decodeIosTrack(it) } ?: continue
                    add(
                        LocalPlaylistEntry(
                            id = entryObj.optString("id")
                                .takeIf { it.isNotBlank() }
                                ?: UUID.randomUUID().toString(),
                            track = track,
                            addedAtMs = parseIso8601(entryObj.optString("addedAt"))
                                ?: System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        val createdAt = parseIso8601(obj.optString("createdAt"))
            ?: System.currentTimeMillis()
        return LocalAggregatePlaylist(
            id = obj.optString("id").takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString(),
            name = obj.optString("name").take(200),
            intro = obj.optString("intro").take(2_000),
            coverData = obj.optString("coverData")
                .takeIf {
                    it.isNotBlank() &&
                        it.length <= MAX_COVER_BYTES * 4 / 3 + 1024
                }
                ?.let {
                    runCatching { Base64.decode(it, Base64.DEFAULT) }
                        .getOrNull()
                        ?.takeIf { bytes -> bytes.size <= MAX_COVER_BYTES }
                },
            entries = entries,
            createdAtMs = createdAt,
            updatedAtMs = parseIso8601(obj.optString("updatedAt")) ?: createdAt,
        )
    }

    /**
     * Android [Track] -> iOS Track Codable shape. 网易云 tracks keep their
     * positive numeric id; QQ/汽水 tracks get the same negative FNV-1a id
     * iOS computes plus a `kitePlatformRef`, so iOS can import the file.
     */
    internal fun encodeIosTrack(track: Track): JSONObject {
        val platformId = when (track.platform) {
            MusicPlatform.NETEASE -> "netease"
            MusicPlatform.QQ -> "qqmusic"
            MusicPlatform.SODA -> "qishui"
        }
        val numericId = if (track.platform == MusicPlatform.NETEASE) {
            track.id.toLongOrNull() ?: 0L
        } else {
            platformTrackId(platformId, track.id)
        }
        val artists = JSONArray()
        track.artists.split(" / ").filter { it.isNotBlank() }.forEach { name ->
            artists.put(JSONObject().put("id", 0).put("name", name))
        }
        val album = JSONObject()
            .put("id", 0)
            .put("name", track.album)
        track.coverUrl?.let { album.put("picUrl", it) }
        val obj = JSONObject()
            .put("id", numericId)
            .put("name", track.title)
            .put("ar", artists)
            .put("al", album)
            .put("dt", track.durationMs)
            .put("alia", JSONArray())
            .put(
                "tns",
                JSONArray().also { array ->
                    track.subtitle?.let { array.put(it) }
                },
            )
            .put("fee", if (track.grey) 1 else 0)
            .put("mv", 0)
            .put("no", 0)
        if (track.platform != MusicPlatform.NETEASE) {
            val ref = JSONObject()
                .put("platformID", platformId)
                .put("trackID", track.id)
                .put("title", track.title)
                .put("artist", track.artists)
                .put("album", track.album)
                .put("durationMS", track.durationMs)
            track.coverUrl?.let { ref.put("coverURL", it) }
            obj.put("kitePlatformRef", ref)
        }
        // Full-fidelity Android sidecar: the iOS shape above cannot
        // carry subtitle/grey/vip distinctly (fee==1 conflates
        // grey and VIP), nor albumId/mediaMid, so a local playlist
        // round-trip used to silently drop them. iOS Codable
        // ignores unknown keys; Android decode prefers this block
        // and falls back to the iOS shape for iPhone exports.
        obj.put(
            "pinelyTrack",
            JSONObject()
                .put("id", track.id)
                .put("platform", track.platform.name)
                .put("title", track.title)
                .put("artists", track.artists)
                .put("album", track.album)
                .put("coverUrl", track.coverUrl ?: "")
                .put("durationMs", track.durationMs)
                .put("subtitle", track.subtitle ?: "")
                .put("grey", track.grey)
                .put("vip", track.vip)
                .put("albumId", track.albumId ?: "")
                .put("mediaMid", track.mediaMid ?: ""),
        )
        return obj
    }

    /** iOS Track shape -> Android [Track]; null for local-file tracks. */
    internal fun decodeIosTrack(obj: JSONObject): Track? {
        if (obj.has("kiteLocalFile") && !obj.isNull("kiteLocalFile")) return null
        obj.optJSONObject("pinelyTrack")?.let { full ->
            val platform = runCatching {
                MusicPlatform.valueOf(full.optString("platform"))
            }.getOrNull()
            val id = full.optString("id")
            if (platform != null && id.isNotBlank()) {
                return Track(
                    id = id.take(200),
                    platform = platform,
                    title = full.optString("title").take(500),
                    artists = full.optString("artists").take(500),
                    album = full.optString("album").take(500),
                    coverUrl = full.optString("coverUrl").take(2_048)
                        .takeIf { it.isNotBlank() },
                    durationMs = full.optLong("durationMs")
                        .coerceAtLeast(0L),
                    subtitle = full.optString("subtitle").take(2_048)
                        .takeIf { it.isNotBlank() },
                    grey = full.optBoolean("grey"),
                    vip = full.optBoolean("vip"),
                    albumId = full.optString("albumId").take(2_048)
                        .takeIf { it.isNotBlank() },
                    mediaMid = full.optString("mediaMid").take(2_048)
                        .takeIf { it.isNotBlank() },
                )
            }
        }
        val ref = obj.optJSONObject("kitePlatformRef")
        if (ref != null) {
            val platform = when (ref.optString("platformID")) {
                "qqmusic" -> MusicPlatform.QQ
                "qishui" -> MusicPlatform.SODA
                "netease" -> MusicPlatform.NETEASE
                else -> return null
            }
            val trackId = ref.optString("trackID").takeIf { it.isNotBlank() }
                ?: return null
            return Track(
                id = trackId.take(200),
                platform = platform,
                title = ref.optString("title")
                    .ifBlank { obj.optString("name") }.take(500),
                artists = ref.optString("artist").take(500),
                album = ref.optString("album").take(500),
                coverUrl = ref.optString("coverURL").take(2_048)
                    .takeIf { it.isNotBlank() },
                durationMs = ref.optLong("durationMS").coerceAtLeast(0L),
                // Legacy iOS-shape rows: recover what the envelope
                // does carry instead of dropping it on import.
                subtitle = obj.optJSONArray("tns")?.optString(0)
                    ?.takeIf { it.isNotBlank() },
                grey = obj.optInt("fee") == 1,
                vip = obj.optInt("fee") == 1,
            )
        }
        val id = obj.optLong("id", 0L)
        if (id <= 0L) return null
        val artistsArray = obj.optJSONArray("ar") ?: obj.optJSONArray("artists")
        val artists = buildList {
            if (artistsArray != null) {
                for (i in 0 until minOf(artistsArray.length(), 50)) {
                    val name = artistsArray.optJSONObject(i)
                        ?.optString("name").orEmpty().take(500)
                    if (name.isNotBlank()) add(name)
                }
            }
        }
        val albumObj = obj.optJSONObject("al") ?: obj.optJSONObject("album")
        return Track(
            id = id.toString(),
            platform = MusicPlatform.NETEASE,
            title = obj.optString("name").take(500),
            artists = artists.joinToString(" / ").take(500),
            album = albumObj?.optString("name").orEmpty().take(500),
            coverUrl = albumObj?.optString("picUrl")?.take(2_048)
                ?.takeIf { it.isNotBlank() },
            durationMs = obj.optLong("dt", obj.optLong("duration"))
                .coerceAtLeast(0L),
            subtitle = obj.optJSONArray("tns")?.optString(0)
                ?.takeIf { it.isNotBlank() },
            grey = obj.optInt("fee") == 1,
        )
    }

    /** iOS `Track.platformTrackID`: negative FNV-1a, below -2^62. */
    internal fun platformTrackId(platformId: String, trackId: String): Long {
        var hash = 0xcbf29ce484222325uL
        for (byte in "platform\u0000$platformId\u0000$trackId".toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toInt() and 0xFF).toULong()
            hash *= 0x100000001b3uL
        }
        return -(1L shl 62) - (hash and 0x1fff_ffff_ffff_ffffuL).toLong() - 1L
    }

    internal fun iso8601(epochMs: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(epochMs))
    }

    internal fun parseIso8601(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        for (pattern in patterns) {
            val format = SimpleDateFormat(pattern, Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            runCatching { format.parse(raw)?.time }.getOrNull()?.let { return it }
        }
        return raw.toLongOrNull()
    }
}

/**
 * Device-global aggregate playlist store (not account-scoped: these belong
 * to the phone), persisted as a JSON index in filesDir. Manual ordering is
 * the stored entry order; [moveEntry] is the drag-reorder primitive.
 */
class LocalAggregatePlaylistStore(context: Context) {

    companion object {
        /** Shared across instances: per-instance locks raced. */
        private val SHARED_LOCK = Any()
    }
    private val directory = File(
        context.applicationContext.filesDir, "local-playlists",
    ).apply { mkdirs() }
    private val indexFile = File(directory, "playlists.json")
    private val lock get() = SHARED_LOCK

    private val _playlists = MutableStateFlow(load())
    val playlists: StateFlow<List<LocalAggregatePlaylist>> = _playlists.asStateFlow()

    fun playlist(id: String): LocalAggregatePlaylist? =
        _playlists.value.firstOrNull { it.id == id }

    fun create(
        name: String,
        intro: String = "",
        coverData: ByteArray? = null,
    ): LocalAggregatePlaylist {
        val playlist = LocalAggregatePlaylist(
            name = name.trim(),
            intro = intro,
            coverData = coverData,
        )
        synchronized(lock) {
            _playlists.update { listOf(playlist) + it }
            persist()
        }
        return playlist
    }

    fun update(id: String, name: String, intro: String, coverData: ByteArray?) {
        mutate(id) {
            it.copy(name = name.trim(), intro = intro, coverData = coverData)
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            _playlists.update { list -> list.filterNot { it.id == id } }
            persist()
        }
    }

    fun delete(ids: Set<String>) {
        synchronized(lock) {
            _playlists.update { list -> list.filterNot { it.id in ids } }
            persist()
        }
    }

    /** Append a track unless already present. Returns whether it was added. */
    fun add(track: Track, playlistId: String): Boolean {
        if (!LocalPlaylistBackup.isRestorable(track)) return false
        var added = false
        mutate(playlistId) { playlist ->
            if (playlist.entries.any { it.identityKey == track.key }) {
                playlist
            } else {
                added = true
                playlist.copy(
                    entries = playlist.entries + LocalPlaylistEntry(track = track),
                )
            }
        }
        return added
    }

    /**
     * Batch append (批量添加到歌单): one mutate + one persist for the
     * whole selection instead of add() per track re-writing the index
     * every time. Duplicates — already in the playlist or repeated
     * inside [tracks] itself — and unrestorable tracks are skipped;
     * order follows [tracks]. Returns how many were actually added,
     * so callers report added vs skipped honestly. Target is always a
     * local aggregate playlist; platform playlists are never written.
     */
    fun addAll(tracks: List<Track>, playlistId: String): Int {
        var added = 0
        mutate(playlistId) { playlist ->
            val seen = playlist.entries
                .map { it.identityKey }
                .toMutableSet()
            val fresh = tracks.filter {
                LocalPlaylistBackup.isRestorable(it) && seen.add(it.key)
            }
            added = fresh.size
            if (fresh.isEmpty()) {
                playlist
            } else {
                playlist.copy(
                    entries = playlist.entries +
                        fresh.map { LocalPlaylistEntry(track = it) },
                )
            }
        }
        return added
    }

    fun removeEntry(entryId: String, playlistId: String) {
        mutate(playlistId) { playlist ->
            playlist.copy(
                entries = playlist.entries.filterNot { it.id == entryId },
            )
        }
    }

    /** 批量移除: one mutation for the whole selection. */
    fun removeEntries(entryIds: Set<String>, playlistId: String): Int {
        if (entryIds.isEmpty()) return 0
        var removed = 0
        mutate(playlistId) { playlist ->
            val kept = playlist.entries.filterNot { it.id in entryIds }
            removed = playlist.entries.size - kept.size
            playlist.copy(entries = kept)
        }
        return removed
    }

    /** Manual reorder: move the entry at [fromIndex] to [toIndex]. */
    fun moveEntry(playlistId: String, fromIndex: Int, toIndex: Int) {
        mutate(playlistId) { playlist ->
            val entries = playlist.entries.toMutableList()
            if (fromIndex !in entries.indices) return@mutate playlist
            val entry = entries.removeAt(fromIndex)
            entries.add(toIndex.coerceIn(0, entries.size), entry)
            playlist.copy(entries = entries)
        }
    }

    /**
     * Drag-reorder step by entry id: the index is resolved fresh
     * inside the mutation because rows move under the finger and a
     * captured index goes stale between drag steps.
     */
    fun moveEntryById(playlistId: String, entryId: String, delta: Int) {
        mutate(playlistId) { playlist ->
            val entries = playlist.entries.toMutableList()
            val fromIndex = entries.indexOfFirst { it.id == entryId }
            if (fromIndex < 0) return@mutate playlist
            val toIndex = fromIndex + delta
            if (toIndex !in entries.indices) return@mutate playlist
            val entry = entries.removeAt(fromIndex)
            entries.add(toIndex, entry)
            playlist.copy(entries = entries)
        }
    }

    /**
     * Copy a synced platform playlist into a new local aggregate playlist
     * (for backup/export). Duplicates/unrestorable tracks drop, order is
     * preserved, a name clash gets the「导入」suffix. The platform playlist
     * itself is never touched.
     */
    fun importAsLocalPlaylist(
        name: String,
        intro: String = "",
        tracks: List<Track>,
    ): Pair<LocalAggregatePlaylist, Int> {
        val seen = HashSet<String>()
        val entries = tracks
            .filter { LocalPlaylistBackup.isRestorable(it) && seen.add(it.key) }
            .map { LocalPlaylistEntry(track = it) }
        val playlist = LocalAggregatePlaylist(
            name = uniqueName(name.trim(), _playlists.value.map { it.name }),
            intro = intro,
            entries = entries,
        )
        synchronized(lock) {
            _playlists.update { listOf(playlist) + it }
            persist()
        }
        return playlist to entries.size
    }

    /** Export bytes for a `.kiteplaylist` file (share/save via UI). */
    fun exportData(playlistId: String): ByteArray? =
        playlist(playlistId)?.let { LocalPlaylistBackup.encode(it) }

    /** Suggested export file name, e.g. `我的歌单.kiteplaylist`. */
    fun exportFileName(playlistId: String): String {
        val name = playlist(playlistId)?.name
            ?.replace(Regex("[/\\\\:*?\"<>|]"), "_")
            ?.takeIf { it.isNotBlank() } ?: "playlist"
        return "$name.${LocalPlaylistBackup.FILE_EXTENSION}"
    }

    /** Import a backup file; a name clash renames with「导入」, never overwrites. */
    fun importBackup(data: ByteArray): LocalAggregatePlaylist {
        val decoded = LocalPlaylistBackup.decode(data)
        val playlist = decoded.copy(
            name = uniqueName(decoded.name, _playlists.value.map { it.name }),
        )
        synchronized(lock) {
            _playlists.update { listOf(playlist) + it }
            persist()
        }
        return playlist
    }

    private fun mutate(
        id: String,
        change: (LocalAggregatePlaylist) -> LocalAggregatePlaylist,
    ) {
        synchronized(lock) {
            _playlists.update { list ->
                list.map { playlist ->
                    if (playlist.id == id) {
                        change(playlist).copy(
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        playlist
                    }
                }
            }
            persist()
        }
    }

    private fun load(): List<LocalAggregatePlaylist> {
        if (!indexFile.exists()) return emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }
            .getOrNull() ?: return emptyList()
        // Per-playlist salvage; a broken envelope still yields its
        // complete playlists, and the raw file is backed up before
        // any rewrite of the salvaged list.
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val playlists = salvaged.objects.mapNotNull { obj ->
            runCatching { LocalPlaylistBackup.decodePlaylist(obj) }
                .getOrNull()
                .also { if (it == null) dropped++ }
        }.distinctBy { it.id }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptFile(indexFile)
            RunLog.warn(
                "store",
                "本地歌单数据有损坏行，已抢救${playlists.size}个歌单并备份原文件",
            )
        }
        return playlists
    }

    private fun persist() {
        val array = JSONArray()
        _playlists.value.forEach { playlist ->
            array.put(LocalPlaylistBackup.encodePlaylist(playlist))
        }
        if (DurableStore.blocksEmptyFileOverwrite(
                indexFile, _playlists.value.isEmpty(),
            )
        ) {
            RunLog.warn("store", "本地歌单数据损坏，已保留原文件，未用空列表覆写")
            return
        }
        DurableStore.writeTextAtomically(indexFile, array.toString())
    }

    companion object {
        fun uniqueName(name: String, existing: List<String>): String {
            if (name !in existing) return name
            val imported = "$name（导入）"
            if (imported !in existing) return imported
            var number = 2
            while ("$name（导入 $number）" in existing) number += 1
            return "$name（导入 $number）"
        }
    }
}

/**
 * Cross-platform favorites: one local list holding tracks from all three
 * platforms, de-duplicated by track key, newest first (iOS
 * CrossPlatformFavoritesStore). On iOS 网易云 favorites live in 我喜欢的音乐
 * and this store holds QQ/汽水； on Android it accepts all three so the
 * aggregated favorites page has one source — coordinator decides whether
 * 网易云 likes also sync to the platform via [NeteaseExtras.likeTrack].
 */
class CrossPlatformFavoritesStore(context: Context) {

    companion object {
        private val SHARED_LOCK = Any()
    }
    private val directory = File(
        context.applicationContext.filesDir, "platforms",
    ).apply { mkdirs() }
    private val indexFile = File(directory, "favorites.json")
    private val lock get() = SHARED_LOCK

    private val _favorites = MutableStateFlow(load())
    val favorites: StateFlow<List<Track>> = _favorites.asStateFlow()

    fun contains(track: Track): Boolean =
        _favorites.value.any { it.key == track.key }

    /** Returns the new favorite state. */
    fun toggle(track: Track): Boolean = synchronized(lock) {
        if (contains(track)) {
            _favorites.update { list -> list.filterNot { it.key == track.key } }
            persist()
            false
        } else {
            _favorites.update { list -> listOf(track) + list }
            persist()
            true
        }
    }

    fun add(track: Track) {
        synchronized(lock) {
            if (!contains(track)) {
                _favorites.update { list -> listOf(track) + list }
                persist()
            }
        }
    }

    fun remove(track: Track) {
        synchronized(lock) {
            _favorites.update { list -> list.filterNot { it.key == track.key } }
            persist()
        }
    }

    fun byPlatform(platform: MusicPlatform): List<Track> =
        _favorites.value.filter { it.platform == platform }

    private fun load(): List<Track> {
        if (!indexFile.exists()) return emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }
            .getOrNull() ?: return emptyList()
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val tracks = salvaged.objects.mapNotNull { obj ->
            TrackJson.decode(obj).also { if (it == null) dropped++ }
        }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptFile(indexFile)
            RunLog.warn(
                "store",
                "跨平台收藏数据有损坏行，已抢救${tracks.size}首并备份原文件",
            )
        }
        return deduplicated(tracks)
    }

    private fun persist() {
        if (DurableStore.blocksEmptyFileOverwrite(
                indexFile, _favorites.value.isEmpty(),
            )
        ) {
            RunLog.warn("store", "跨平台收藏数据损坏，已保留原文件，未用空列表覆写")
            return
        }
        DurableStore.writeTextAtomically(
            indexFile,
            TrackJson.encodeList(_favorites.value).toString(),
        )
    }

    companion object {
        /** First occurrence (newest) wins, order preserved. */
        fun deduplicated(tracks: List<Track>): List<Track> {
            val seen = HashSet<String>()
            return tracks.filter { seen.add(it.key) }
        }
    }
}
