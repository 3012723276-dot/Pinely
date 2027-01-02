package dev.yuxinqiao.kumone.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local persistence for Pinely Android Beta1 (SharedPreferences + JSON, no new
 * dependencies). Covers favorites, recent plays, queue snapshot, settings
 * (常用音乐软件 / 查看音源 order+switches), and multi-account slots with
 * local-only custom nickname/avatar. Credentials themselves stay in each
 * platform client's own session store, never here.
 */
class LocalStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext
        .getSharedPreferences("pinely-local", Context.MODE_PRIVATE)

    // ---- favorites ----
    fun favorites(): List<Track> = readTracks(KEY_FAVORITES)

    fun isFavorite(track: Track): Boolean = favorites().any { it.key == track.key }

    /** Returns true if the track is now a favorite. */
    fun toggleFavorite(track: Track): Boolean = synchronized(LOCK) {
        val current = favorites().toMutableList()
        val existing = current.indexOfFirst { it.key == track.key }
        return if (existing >= 0) {
            current.removeAt(existing)
            writeTracks(KEY_FAVORITES, current)
            false
        } else {
            current.add(0, track)
            writeTracks(KEY_FAVORITES, current)
            true
        }
    }

    // ---- recent plays ----
    fun recentPlays(): List<Track> = readTracks(KEY_RECENT)

    fun recordRecent(track: Track) {
        synchronized(LOCK) {
            val current = recentPlays()
                .filterNot { it.key == track.key }.toMutableList()
            current.add(0, track)
            writeTracks(KEY_RECENT, current.take(200))
        }
    }

    // ---- queue snapshot ----
    fun saveQueue(tracks: List<Track>, index: Int) {
        synchronized(LOCK) {
            writeTracks(KEY_QUEUE, tracks)
            if (!prefs.edit().putInt(KEY_QUEUE_INDEX, index).commit()) {
                RunLog.warn("store", "播放队列位置保存失败（commit 未成功）")
            }
        }
    }

    fun savedQueue(): Pair<List<Track>, Int> {
        val tracks = readTracks(KEY_QUEUE)
        // A crash between the two writes can leave a stale index;
        // clamp instead of trusting it past the queue end.
        val index = DurableStore.safeInt(prefs, KEY_QUEUE_INDEX, 0)
            .coerceIn(0, maxOf(0, tracks.size - 1))
        return tracks to index
    }

    // ---- settings ----
    /** 常用音乐软件: only decides which platform's library shows first.
     *  It must never influence playback-source order (iOS rule). */
    var commonPlatform: MusicPlatform
        get() = runCatching {
            MusicPlatform.valueOf(
                DurableStore.safeString(prefs, KEY_COMMON_PLATFORM) ?: "",
            )
        }.getOrDefault(MusicPlatform.NETEASE)
        set(value) {
            prefs.edit().putString(KEY_COMMON_PLATFORM, value.name).apply()
        }

    /** 「我的」账号卡当前显示的平台 (iOS selectedPlatformID):
     *  tapping an account in the expanded switcher / 平台账号页
     *  persists it; null falls back to [commonPlatform]. Separate
     *  from 常用音乐软件, which must not be hijacked by switching. */
    var selectedAccountPlatform: MusicPlatform?
        get() = runCatching {
            MusicPlatform.valueOf(
                DurableStore.safeString(
                    prefs, KEY_SELECTED_ACCOUNT_PLATFORM,
                ) ?: "",
            )
        }.getOrNull()
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_SELECTED_ACCOUNT_PLATFORM)
                else putString(KEY_SELECTED_ACCOUNT_PLATFORM, value.name)
            }.apply()
        }

    fun audioSources(): List<AudioSourceItem> {
        val raw = DurableStore.safeString(prefs, KEY_AUDIO_SOURCES)
        if (raw == null) {
            // Fresh install: rows are seeded in the new default order
            // (QQ / 汽水 / 星海 / Dialen / pyncmd / 酷狗·酷我), so the
            // one-time old-default migration below must never fire on
            // an order this user later sorts by hand.
            if (!DurableStore.safeBoolean(
                    prefs, KEY_AUDIO_ORDER_MIGRATED, false,
                )) {
                prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
            }
            return AudioSources.defaults
        }
        // Parse row by row: one corrupt row must not throw away the
        // whole saved (possibly hand-sorted) list and fall back to
        // defaults over the user's order. Salvaged rows keep their
        // exact order; missing default rows are merged back below.
        val array = runCatching { JSONArray(raw) }.getOrNull()
        if (array == null) {
            // Envelope broken: keep the raw order on disk (backed
            // up) instead of letting the next save overwrite it
            // with defaults.
            DurableStore.backupCorruptPreference(
                prefs, KEY_AUDIO_SOURCES, raw,
            )
        }
        var droppedRows = 0
        val parsed = if (array == null) {
            emptyList()
        } else {
            buildList {
                for (i in 0 until array.length()) {
                    val row = runCatching {
                        val obj = array.getJSONObject(i)
                        AudioSourceItem(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            // iOS v0.1.9: QQ/汽水/pyncmd unlocked;
                            // ignore saved locked.
                            locked = false,
                            enabled = obj.optBoolean("enabled", true),
                            note = obj.optString("note")
                                .takeIf { it.isNotBlank() },
                        )
                    }.getOrNull()
                    if (row == null || row.id.isBlank()) {
                        droppedRows++
                    } else {
                        add(row)
                    }
                }
            }
        }
        // Duplicate ids are corruption too: keep the first occurrence
        // (its position/state) and drop later copies.
        val saved = parsed.distinctBy { it.id }
        if (saved.size != parsed.size) droppedRows++
        if (saved.isEmpty()) {
            // Corrupt / empty archive: defaults are shown, but the
            // migration flag MUST be set here. Leaving it unset meant
            // the next list the user saved by hand (e.g. sorted into
            // the old default order on purpose) still looked like an
            // unmigrated old default and got reordered under them.
            // The corrupt raw value is left in place until the user
            // actually changes something (saveAudioSources overwrites).
            if (!DurableStore.safeBoolean(
                    prefs, KEY_AUDIO_ORDER_MIGRATED, false,
                )) {
                prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
            }
            return AudioSources.defaults
        }
        if (droppedRows > 0 &&
            !DurableStore.safeBoolean(
                    prefs, KEY_AUDIO_ORDER_MIGRATED, false,
                )
        ) {
            // Partially corrupt archive: the salvaged order is the
            // user's, never migration material — a dropped row could
            // otherwise make a hand-sorted list look exactly like the
            // old default. Setting the flag makes
            // migrateBundledDefaultOrderOnce a no-op below.
            prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
        }
        // Merge in any default rows the saved list lacks (added by a
        // newer build), mirroring iOS `normalizedAudioSourceOrder`:
        // saved rows keep their exact order/state — a user-sorted list
        // is never reset — and each missing row slots in before
        // 酷狗/酷我, which itself appends last when missing.
        val merged = migrateBundledDefaultOrderOnce(saved).toMutableList()
        for (row in AudioSources.defaults) {
            if (merged.any { it.id == row.id }) continue
            val kugouIndex = merged.indexOfFirst {
                it.id == AudioSources.KUGOU_KUWO_ID
            }
            if (row.id != AudioSources.KUGOU_KUWO_ID && kugouIndex >= 0) {
                merged.add(kugouIndex, row)
            } else {
                merged.add(row)
            }
        }
        return merged
    }

    /**
     * One-time default-order migration (2027-01-02): the bundled
     * default moved from QQ / 汽水 / pyncmd / Dialen / 星海 / 酷狗·酷我
     * to QQ / 汽水 / 星海 / Dialen / pyncmd / 酷狗·酷我.
     *
     * A saved list migrates only when its *bundled* rows are exactly
     * the old default in relative order — same six rows, same order,
     * nothing dragged. Imported-plugin rows (any id outside the six)
     * do not block migration: importing a plugin is not hand-sorting
     * the bundled rows, and requiring an exact six-row list left
     * those users stuck on the old default forever. Imported rows
     * keep their exact slots; the six bundled rows are refilled into
     * the bundled slots in the new order, each row's switch state
     * carried over. (Obsolete bundled rows from older builds count
     * as imported here and likewise keep their slot.)
     *
     * Any other bundled order — hand-sorted, a bundled row missing,
     * duplicates already deduped by the caller — is treated as the
     * user's own sorting and left completely alone. The flag is set
     * either way, so manually recreating the old order later is
     * never swapped back.
     */
    private fun migrateBundledDefaultOrderOnce(
        saved: List<AudioSourceItem>,
    ): List<AudioSourceItem> {
        if (DurableStore.safeBoolean(
                    prefs, KEY_AUDIO_ORDER_MIGRATED, false,
                )) return saved
        val bundledIds = saved.map { it.id }
            .filter { it in OLD_DEFAULT_AUDIO_SOURCE_ID_SET }
        if (bundledIds != OLD_DEFAULT_AUDIO_SOURCE_IDS) {
            prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
            return saved
        }
        val byId = saved.associateBy { it.id }
        val reorderedBundled = ArrayDeque(
            NEW_DEFAULT_AUDIO_SOURCE_IDS.mapNotNull { byId[it] },
        )
        if (reorderedBundled.size != OLD_DEFAULT_AUDIO_SOURCE_IDS.size) {
            prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
            return saved
        }
        val reordered = saved.map { row ->
            if (row.id in OLD_DEFAULT_AUDIO_SOURCE_ID_SET) {
                reorderedBundled.removeFirst()
            } else {
                row
            }
        }
        saveAudioSources(reordered)
        prefs.edit().putBoolean(KEY_AUDIO_ORDER_MIGRATED, true).apply()
        return reordered
    }

    fun saveAudioSources(items: List<AudioSourceItem>) {
        synchronized(LOCK) { saveAudioSourcesLocked(items) }
    }

    private fun saveAudioSourcesLocked(items: List<AudioSourceItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("locked", false)
                    .put("enabled", item.enabled)
                    .put("note", item.note ?: ""),
            )
        }
        // Any explicit save is the user (or plugin reconcile acting
        // on a list audioSources() already returned) touching the
        // list: mark the one-time default-order migration done so a
        // hand-sorted order saved from here on can never be mistaken
        // for an unmigrated old default and reordered. Callers all
        // read audioSources() before saving, so migration has had
        // its chance by the time this runs; the migration's own save
        // sets the same flag.
        prefs.edit()
            .putString(KEY_AUDIO_SOURCES, array.toString())
            .putBoolean(KEY_AUDIO_ORDER_MIGRATED, true)
            .apply()
    }

    // ---- account slots ----
    fun accountSlots(platform: MusicPlatform? = null): List<AccountSlot> {
        val raw = DurableStore.safeString(prefs, KEY_ACCOUNTS)
            ?: return emptyList()
        // Row-by-row salvage: one corrupt slot must not empty the
        // whole UI list — an empty list used to make
        // NeteaseRepository.syncAccountSlot delete every saved
        // credential jar. Dropped rows keep their raw archive in a
        // backup key before any rewrite.
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val all = salvaged.objects.mapNotNull { obj ->
            runCatching {
                AccountSlot(
                    id = obj.getString("id").takeIf { it.isNotBlank() }
                        ?: return@runCatching null,
                    platform = MusicPlatform.valueOf(obj.getString("platform")),
                    nickname = obj.optString("nickname"),
                    avatarUrl = obj.optString("avatarUrl").takeIf { it.isNotBlank() },
                    customNickname = obj.optString("customNickname").takeIf { it.isNotBlank() },
                    customAvatarUri = obj.optString("customAvatarUri").takeIf { it.isNotBlank() },
                    active = obj.optBoolean("active"),
                    accountHandle = obj.optString("accountHandle")
                        .takeIf { it.isNotBlank() },
                    membership = obj.optJSONObject("membership")
                        ?.let { m ->
                            MembershipKind.entries.firstOrNull {
                                it.name == m.optString("kind")
                            }?.let { kind ->
                                MembershipBadgeInfo(
                                    kind,
                                    m.optInt("level", 0)
                                        .takeIf { level -> level > 0 },
                                )
                            }
                        },
                )
            }.getOrNull().also { if (it == null) dropped++ }
        }.distinctBy { it.platform to it.id }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptPreference(prefs, KEY_ACCOUNTS, raw)
        }
        return if (platform == null) all else all.filter { it.platform == platform }
    }

    /** Insert or update a slot without evicting other accounts. */
    fun upsertAccountSlot(slot: AccountSlot) {
        synchronized(LOCK) {
            val all = accountSlots().toMutableList()
            val index = all.indexOfFirst {
                it.id == slot.id && it.platform == slot.platform
            }
            if (index >= 0) all[index] = slot else all.add(slot)
            writeAccountSlots(all)
        }
    }

    fun removeAccountSlot(id: String, platform: MusicPlatform) {
        synchronized(LOCK) {
            val removed = accountSlots().firstOrNull {
                it.id == id && it.platform == platform
            }
            CredentialCipher.deleteLocalAvatarFile(
                removed?.customAvatarUri,
                appContext.filesDir, appContext.cacheDir,
            )
            // Corrupt backup may hold the deleted slot's avatar URI.
            prefs.edit().remove("$KEY_ACCOUNTS.corrupt-backup").apply()
            writeAccountSlots(
                accountSlots().filterNot {
                    it.id == id && it.platform == platform
                },
            )
        }
    }

    fun setActiveAccount(id: String, platform: MusicPlatform) {
        synchronized(LOCK) {
            writeAccountSlots(
                accountSlots().map {
                    if (it.platform == platform) {
                        it.copy(active = it.id == id)
                    } else {
                        it
                    }
                },
            )
        }
    }

    /** Long-press edit: local-only custom nickname/avatar, never uploaded. */
    fun editAccountProfile(id: String, platform: MusicPlatform, nickname: String?, avatarUri: String?) {
        synchronized(LOCK) { editAccountProfileLocked(id, platform, nickname, avatarUri) }
    }

    private fun editAccountProfileLocked(id: String, platform: MusicPlatform, nickname: String?, avatarUri: String?) {
        writeAccountSlots(
            accountSlots().map {
                if (it.id == id && it.platform == platform) {
                    it.copy(
                        customNickname = nickname?.takeIf { name -> name.isNotBlank() },
                        customAvatarUri = avatarUri ?: it.customAvatarUri,
                    )
                } else {
                    it
                }
            },
        )
    }

    private fun writeAccountSlots(slots: List<AccountSlot>) {
        val array = JSONArray()
        slots.forEach { slot ->
            array.put(
                JSONObject()
                    .put("id", slot.id)
                    .put("platform", slot.platform.name)
                    .put("nickname", slot.nickname)
                    .put("avatarUrl", slot.avatarUrl ?: "")
                    .put("customNickname", slot.customNickname ?: "")
                    .put("customAvatarUri", slot.customAvatarUri ?: "")
                    .put("active", slot.active)
                    .put("accountHandle", slot.accountHandle ?: "")
                    .apply {
                        slot.membership?.let { info ->
                            put(
                                "membership",
                                JSONObject()
                                    .put("kind", info.kind.name)
                                    .put("level", info.level ?: 0),
                            )
                        }
                    },
            )
        }
        if (slots.isEmpty() &&
            DurableStore.blocksEmptyOverwrite(
                DurableStore.safeString(prefs, KEY_ACCOUNTS),
            )
        ) {
            // Load failed, not "all accounts deleted": never let an
            // incidental empty write wipe the (backed-up) archive.
            DurableStore.backupCorruptPreference(
                prefs, KEY_ACCOUNTS, DurableStore.safeString(prefs, KEY_ACCOUNTS),
            )
            RunLog.warn("store", "账号列表数据损坏，已保留原数据，未用空列表覆写")
            return
        }
        if (!prefs.edit().putString(KEY_ACCOUNTS, array.toString()).commit()) {
            RunLog.warn("store", "账号列表保存失败（commit 未成功）")
        }
    }

    // ---- track JSON ----
    private fun readTracks(key: String): List<Track> {
        val raw = DurableStore.safeString(prefs, key) ?: return emptyList()
        // Row-by-row salvage (favorites / recent / queue): one bad
        // row drops only itself, a broken envelope still yields its
        // complete objects, and the raw archive is backed up before
        // any rewrite of the salvaged list.
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val tracks = salvaged.objects.mapNotNull { obj ->
            runCatching {
                Track(
                    id = obj.getString("id").takeIf { it.isNotBlank() }
                        ?: return@runCatching null,
                    platform = MusicPlatform.valueOf(obj.getString("platform")),
                    title = obj.optString("title"),
                    artists = obj.optString("artists"),
                    album = obj.optString("album"),
                    coverUrl = obj.optString("coverUrl").takeIf { it.isNotBlank() },
                    durationMs = obj.optLong("durationMs"),
                    subtitle = obj.optString("subtitle").takeIf { it.isNotBlank() },
                    grey = obj.optBoolean("grey"),
                    vip = obj.optBoolean("vip"),
                    albumId = obj.optString("albumId").takeIf { it.isNotBlank() },
                    mediaMid = obj.optString("mediaMid").takeIf { it.isNotBlank() },
                )
            }.getOrNull().also { if (it == null) dropped++ }
        }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptPreference(prefs, key, raw)
        }
        return tracks
    }

    private fun writeTracks(key: String, tracks: List<Track>) {
        val array = JSONArray()
        tracks.forEach { track ->
            array.put(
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
        }
        if (tracks.isEmpty() &&
            DurableStore.blocksEmptyOverwrite(
                DurableStore.safeString(prefs, key),
            )
        ) {
            DurableStore.backupCorruptPreference(
                prefs, key, DurableStore.safeString(prefs, key),
            )
            RunLog.warn("store", "本地列表数据损坏，已保留原数据，未用空列表覆写（$key）")
            return
        }
        if (!prefs.edit().putString(key, array.toString()).commit()) {
            RunLog.warn("store", "本地列表保存失败（commit 未成功，$key）")
        }
    }

    companion object {
        // One lock for every LocalStore instance: favorites/recent/
        // queue/account slots are read-modify-write, and several
        // instances (UI + repository) used to race each other.
        private val LOCK = Any()

        const val KEY_FAVORITES = "favorites"
        const val KEY_RECENT = "recent"
        const val KEY_QUEUE = "queue"
        const val KEY_QUEUE_INDEX = "queue_index"
        const val KEY_COMMON_PLATFORM = "common_platform"
        const val KEY_SELECTED_ACCOUNT_PLATFORM = "selected_account_platform"
        const val KEY_AUDIO_SOURCES = "audio_sources"
        const val KEY_AUDIO_ORDER_MIGRATED =
            "audio_sources_default_order_xinghai_dialen_20270102"

        // Exact old/new bundled default 查看音源 orders; see
        // migrateBundledDefaultOrderOnce. Plugin tokens match
        // PluginAudioSources.token / BundledAudioSources ids.
        val OLD_DEFAULT_AUDIO_SOURCE_IDS = listOf(
            "builtin:qqmusic",
            "builtin:qishui",
            "builtin:pyncmd",
            "plugin:bundled-dialen",
            "plugin:bundled-xinghai-qs",
            AudioSources.KUGOU_KUWO_ID,
        )
        val NEW_DEFAULT_AUDIO_SOURCE_IDS = listOf(
            "builtin:qqmusic",
            "builtin:qishui",
            "plugin:bundled-xinghai-qs",
            "plugin:bundled-dialen",
            "builtin:pyncmd",
            AudioSources.KUGOU_KUWO_ID,
        )
        val OLD_DEFAULT_AUDIO_SOURCE_ID_SET =
            OLD_DEFAULT_AUDIO_SOURCE_IDS.toSet()
        const val KEY_ACCOUNTS = "account_slots"
    }
}
