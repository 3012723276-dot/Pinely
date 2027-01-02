package dev.yuxinqiao.kumone.data.qq

import android.content.Context
import android.content.SharedPreferences
import dev.yuxinqiao.kumone.data.AccountSlot
import dev.yuxinqiao.kumone.data.CredentialCipher
import dev.yuxinqiao.kumone.data.DurableStore
import dev.yuxinqiao.kumone.data.MembershipBadgeInfo
import dev.yuxinqiao.kumone.data.MembershipKind
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.RunLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * QQ account slots + session persistence in its own SharedPreferences
 * file (iOS: PlatformAccountStore keychain slots + PlatformAccountProfile
 * local edits). Rules carried over from iOS:
 * - Many QQ accounts may be signed in at once; a new login upserts by
 *   uin and never evicts another slot.
 * - One active account; switching only changes the active id.
 * - Custom nickname/avatar (long-press edit) are local-only, stored
 *   per slot, never uploaded; deleting a slot clears its edits.
 * - Deleting a slot is local only (no server logout), like iOS.
 *
 * Cookies live only here; they must never enter logs or reports.
 */
class QQSessionStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** One stored slot: shared [AccountSlot] fields + credential + membership. */
    data class StoredSlot(
        val id: String, // digits-only uin
        val cookie: String,
        val nickname: String,
        val avatarUrl: String? = null,
        val customNickname: String? = null,
        val customAvatarUri: String? = null,
        val membership: QQMembershipInfo? = null,
    ) {
        fun toAccountSlot(active: Boolean): AccountSlot = AccountSlot(
            id = id,
            platform = MusicPlatform.QQ,
            nickname = nickname,
            avatarUrl = avatarUrl,
            customNickname = customNickname,
            customAvatarUri = customAvatarUri,
            active = active,
            // iOS qqHandle: 数字 uin 才是 QQ号; 非数字 id
            // (微信扫码 shapes) 不是微信号, 不编。
            accountHandle = id.takeIf {
                it.isNotEmpty() && it.all { c -> c.isDigit() }
            }?.let { "QQ号 $it" },
            membership = membership?.let { info ->
                MembershipBadgeInfo(
                    when (info.kind) {
                        QQMembership.SVIP -> MembershipKind.QQ_SVIP
                        QQMembership.LUXURY_GREEN_DIAMOND ->
                            MembershipKind.QQ_LUXURY_GREEN_DIAMOND
                        QQMembership.GREEN_DIAMOND ->
                            MembershipKind.QQ_GREEN_DIAMOND
                    },
                    info.level,
                )
            },
        )
    }

    @Synchronized
    fun slots(): List<StoredSlot> {
        val stored = DurableStore.safeString(prefs, KEY_SLOTS)
            ?: return emptyList()
        // Encrypted at rest (Keystore AES-GCM); a plain value is a
        // pre-migration archive and is rewritten encrypted below.
        // Undecryptable ciphertext reads as empty here but
        // saveSlots refuses to overwrite it.
        val raw = CredentialCipher.decryptOrPlain(stored)
            ?: return emptyList()
        // Row-by-row salvage + raw backup (see DurableStore): one
        // corrupt slot must not empty every QQ login.
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val slots = salvaged.objects.mapNotNull { o ->
            runCatching {
                val id = o.optString("id").ifEmpty { return@runCatching null }
                val cookie = o.optString("cookie").ifEmpty { return@runCatching null }
                StoredSlot(
                    id = id,
                    cookie = cookie,
                    nickname = o.optString("nickname").ifEmpty { "QQ音乐账号" },
                    avatarUrl = o.optString("avatarUrl").ifEmpty { null },
                    customNickname = o.optString("customNickname").ifEmpty { null },
                    customAvatarUri = o.optString("customAvatarUri").ifEmpty { null },
                    membership = o.optJSONObject("membership")?.let { m ->
                        val kind = QQMembership.entries.firstOrNull { it.name == m.optString("kind") }
                        kind?.let {
                            QQMembershipInfo(
                                it,
                                m.optInt("level", 0).takeIf { level -> level > 0 },
                            )
                        }
                    },
                )
            }.getOrNull().also { if (it == null) dropped++ }
        }.distinctBy { it.id }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptPreference(prefs, KEY_SLOTS, raw)
        }
        if (!CredentialCipher.isEncrypted(stored) && slots.isNotEmpty()) {
            // Migrate legacy plaintext credentials to encrypted.
            val encrypted = CredentialCipher.encryptOrPlain(stored)
            if (encrypted != stored) {
                prefs.edit().putString(KEY_SLOTS, encrypted).commit()
            }
        }
        return slots
    }

    @Synchronized
    private fun saveSlots(slots: List<StoredSlot>) {
        val array = JSONArray()
        for (slot in slots) {
            val o = JSONObject()
                .put("id", slot.id)
                .put("cookie", slot.cookie)
                .put("nickname", slot.nickname)
            slot.avatarUrl?.let { o.put("avatarUrl", it) }
            slot.customNickname?.let { o.put("customNickname", it) }
            slot.customAvatarUri?.let { o.put("customAvatarUri", it) }
            slot.membership?.let { m ->
                o.put(
                    "membership",
                    JSONObject().put("kind", m.kind.name).put("level", m.level ?: 0),
                )
            }
            array.put(o)
        }
        // commit(), not apply(): the cookie is the login. apply() is
        // async on disk, so a process kill right after QR login could
        // lose the slot and the next launch would show no playlists
        // for an account the user just signed in (iOS keychain is
        // synchronous). The file is tiny.
        val stored = DurableStore.safeString(prefs, KEY_SLOTS)
        val existingRaw = CredentialCipher.decryptOrPlain(stored)
        if (stored != null && existingRaw == null) {
            RunLog.warn("store", "QQ账号密文无法解密，已保留原数据，未覆写")
            return
        }
        if (slots.isEmpty() &&
            DurableStore.blocksEmptyOverwrite(existingRaw)
        ) {
            DurableStore.backupCorruptPreference(
                prefs, KEY_SLOTS, existingRaw,
            )
            RunLog.warn("store", "QQ账号数据损坏，已保留原数据，未用空列表覆写")
            return
        }
        if (!prefs.edit().putString(
                KEY_SLOTS,
                CredentialCipher.encryptOrPlain(array.toString()),
            ).commit()) {
            RunLog.warn("store", "QQ账号保存失败（commit 未成功）")
        }
    }

    fun accountSlots(): List<AccountSlot> {
        val activeId = activeSlotId()
        return slots().map { it.toAccountSlot(active = it.id == activeId) }
    }

    /** Explicitly active uin only; no first-slot fallback (a lost
     *  active id must not silently run as an arbitrary account). */
    fun activeSlotId(): String? =
        DurableStore.safeString(prefs, KEY_ACTIVE_ID)?.takeIf { id -> slots().any { it.id == id } }

    fun activeSlot(): StoredSlot? {
        val id = activeSlotId() ?: return null
        return slots().firstOrNull { it.id == id }
    }

    /** Active account's cookie header, or null when signed out. */
    fun activeCookie(): String? = activeSlot()?.cookie

    /** Active account's digits-only uin, or null when signed out. */
    fun activeUin(): String? = activeSlot()?.id

    /**
     * Insert or refresh a login slot and make it active. An existing
     * slot with the same uin keeps its local custom nickname/avatar;
     * other accounts are untouched (never evicted).
     */
    @Synchronized
    fun upsertLogin(
        cookie: String,
        nickname: String,
        avatarUrl: String? = null,
        membership: QQMembershipInfo? = null,
    ): StoredSlot {
        val uin = QQHttp.parseUin(cookie)
            ?: throw QQException.BadResponse("QQ登录态缺少 uin")
        val existing = slots()
        val previous = existing.firstOrNull { it.id == uin }
        val slot = StoredSlot(
            id = uin,
            cookie = cookie,
            nickname = nickname.ifBlank { previous?.nickname ?: "QQ音乐账号" },
            avatarUrl = avatarUrl ?: previous?.avatarUrl,
            customNickname = previous?.customNickname,
            customAvatarUri = previous?.customAvatarUri,
            membership = membership ?: previous?.membership,
        )
        saveSlots(existing.filter { it.id != uin } + slot)
        prefs.edit().putString(KEY_ACTIVE_ID, uin).commit()
        return slot
    }

    /** Refresh profile fields of a slot without touching its cookie/edits. */
    @Synchronized
    fun updateProfile(
        id: String,
        nickname: String? = null,
        avatarUrl: String? = null,
        membership: QQMembershipInfo? = null,
        clearMembership: Boolean = false,
    ) {
        val updated = slots().map { slot ->
            if (slot.id != id) slot else slot.copy(
                nickname = nickname?.takeIf { it.isNotBlank() } ?: slot.nickname,
                avatarUrl = avatarUrl ?: slot.avatarUrl,
                membership = if (clearMembership) null else membership ?: slot.membership,
            )
        }
        saveSlots(updated)
    }

    @Synchronized
    fun setActive(id: String): Boolean {
        if (slots().none { it.id == id }) return false
        prefs.edit().putString(KEY_ACTIVE_ID, id).commit()
        return true
    }

    /** Local-only delete (no server logout); clears the slot's local edits. */
    @Synchronized
    fun removeSlot(id: String) {
        val removed = slots().firstOrNull { it.id == id }
        val remaining = slots().filter { it.id != id }
        saveSlots(remaining)
        // Delete residue: corrupt backups hold the deleted cookie,
        // the outbox/vkey cache/android session are account-scoped,
        // and the custom avatar file is local-only data.
        CredentialCipher.deleteLocalAvatarFile(
            removed?.customAvatarUri,
            appContext.filesDir, appContext.cacheDir,
        )
        val editor = prefs.edit()
            .remove("$KEY_SLOTS.corrupt-backup")
            .remove("qqPlayReportOutbox.v1.corrupt-backup")
        // Outbox entries for the deleted uin.
        DurableStore.safeString(prefs, "qqPlayReportOutbox.v1")?.let { raw ->
            val kept = runCatching {
                val array = JSONArray(raw)
                val out = JSONArray()
                for (i in 0 until array.length()) {
                    val row = array.optJSONObject(i) ?: continue
                    if (row.optString("uin") != id) out.put(row)
                }
                out
            }.getOrNull()
            if (kept != null) {
                if (kept.length() == 0) {
                    editor.remove("qqPlayReportOutbox.v1")
                } else {
                    editor.putString(
                        "qqPlayReportOutbox.v1", kept.toString(),
                    )
                }
            }
        }
        // Vkey cache entries keyed "$uin|$songMid".
        val cache = vkeyCache().filterKeys { !it.startsWith("$id|") }
        if (cache.isEmpty()) {
            editor.remove(KEY_VKEY_CACHE)
        } else {
            editor.putString(
                KEY_VKEY_CACHE,
                CredentialCipher.encryptOrPlain(
                    JSONObject(cache as Map<*, *>).toString(),
                ),
            )
        }
        if (DurableStore.safeString(prefs, "qqAndroidSessionUin") == id) {
            editor.remove("qqAndroidSessionUin")
                .remove("qqAndroidSessionUID")
                .remove("qqAndroidSessionSID")
                .remove("qqAndroidSessionAt")
        }
        editor.commit()
        if (DurableStore.safeString(prefs, KEY_ACTIVE_ID) == id) {
            val next = remaining.firstOrNull()?.id
            prefs.edit().apply {
                if (next == null) remove(KEY_ACTIVE_ID) else putString(KEY_ACTIVE_ID, next)
            }.commit()
        }
    }

    /** Long-press edit: local-only custom nickname/avatar (null clears). */
    @Synchronized
    fun setCustomProfile(id: String, customNickname: String?, customAvatarUri: String?) {
        val updated = slots().map { slot ->
            if (slot.id != id) slot else slot.copy(
                customNickname = customNickname?.takeIf { it.isNotBlank() },
                customAvatarUri = customAvatarUri?.takeIf { it.isNotBlank() },
            )
        }
        saveSlots(updated)
    }

    // ---- Playback / report device state (iOS UserDefaults equivalents) ----

    /** Persistent random guid; QQ binds the issued vkey to it. */
    fun vkeyGuid(): String {
        DurableStore.safeString(prefs, KEY_GUID)?.let { return it }
        val guid = (100_000_000..999_999_999).random().toString()
        prefs.edit().putString(KEY_GUID, guid).apply()
        return guid
    }

    /** Last issued vkey per songMid (bounded), for the listening-time report. */
    @Synchronized
    fun cacheVkey(uin: String, songMid: String, vkey: String?) {
        if (vkey.isNullOrEmpty() || uin.isEmpty()) return
        // Keyed by account: a vkey issued to account A must never
        // ride in account B's listening-time report.
        val key = "$uin|$songMid"
        val cache = vkeyCache().toMutableMap()
        cache[key] = vkey
        while (cache.size > 200) {
            val victim = cache.keys.firstOrNull { it != key } ?: break
            cache.remove(victim)
        }
        prefs.edit().putString(
            KEY_VKEY_CACHE,
            CredentialCipher.encryptOrPlain(
                JSONObject(cache as Map<*, *>).toString(),
            ),
        ).apply()
    }

    fun cachedVkey(uin: String, songMid: String): String? =
        vkeyCache()["$uin|$songMid"]?.ifEmpty { null }

    private fun vkeyCache(): Map<String, String> {
        val raw = CredentialCipher.decryptOrPlain(
            DurableStore.safeString(prefs, KEY_VKEY_CACHE),
        ) ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.optString(it) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** Persistent Android device identity for the imusic_tj report comm. */
    data class AndroidDevice(
        val openUDID: String,
        val openUDID2: String,
        val androidID: String,
        val model: String = "Pixel 8",
        val osVersion: String = "14",
    )

    fun androidDevice(): AndroidDevice {
        fun persisted(key: String, length: Int): String {
            DurableStore.safeString(prefs, key)?.takeIf { it.isNotEmpty() }?.let { return it }
            val value = UUID.randomUUID().toString().replace("-", "").lowercase().take(length)
            prefs.edit().putString(key, value).apply()
            return value
        }
        return AndroidDevice(
            openUDID = persisted("qqAndroidOpenUDID", 32),
            openUDID2 = persisted("qqAndroidOpenUDID2", 32),
            androidID = persisted("qqAndroidAid", 16),
        )
    }

    /** Cached GetSession uid/sid for one uin (24h), iOS qqAndroidSession. */
    data class AndroidSession(val uid: String, val sid: String)

    fun cachedAndroidSession(uin: String): AndroidSession? {
        if (DurableStore.safeString(prefs, "qqAndroidSessionUin") != uin) {
            return null
        }
        val uid = CredentialCipher.decryptOrPlain(
            DurableStore.safeString(prefs, "qqAndroidSessionUID"),
        )?.ifEmpty { null } ?: return null
        val sid = CredentialCipher.decryptOrPlain(
            DurableStore.safeString(prefs, "qqAndroidSessionSID"),
        )?.ifEmpty { null } ?: return null
        val at = DurableStore.safeLong(prefs, "qqAndroidSessionAt", 0L)
        if (System.currentTimeMillis() / 1000 - at >= 86_400) return null
        return AndroidSession(uid, sid)
    }

    fun saveAndroidSession(uin: String, session: AndroidSession) {
        prefs.edit()
            .putString("qqAndroidSessionUin", uin)
            .putString(
                "qqAndroidSessionUID",
                CredentialCipher.encryptOrPlain(session.uid),
            )
            .putString(
                "qqAndroidSessionSID",
                CredentialCipher.encryptOrPlain(session.sid),
            )
            .putLong("qqAndroidSessionAt", System.currentTimeMillis() / 1000)
            .apply()
    }

    /** Raw string slot for the play-report outbox (QQPlayReporter owns the shape). */
    fun rawString(key: String): String? =
        DurableStore.safeString(prefs, key)

    fun putRawString(key: String, value: String) {
        // Outbox durability: a queued play report must survive the
        // process being killed right after enqueue.
        if (!prefs.edit().putString(key, value).commit()) {
            RunLog.warn("store", "QQ上报队列保存失败（commit 未成功）")
        }
    }

    /** Preserve a corrupt raw value before a salvaged rewrite. */
    fun backupCorruptRaw(key: String, raw: String?) {
        DurableStore.backupCorruptPreference(prefs, key, raw)
    }

    /**
     * Settings → 音质 mapped to the QQ ladder. QQ playback used to
     * hard-code ATMOS in the platform client, so the quality
     * setting never applied to QQ.
     */
    fun preferredQuality(): QQQuality {
        val raw = appContext.getSharedPreferences(
            "pinely-settings", Context.MODE_PRIVATE,
        ).let { DurableStore.safeString(it, "settings.audioQuality") }
        return when (raw?.lowercase()) {
            // AudioQuality tiers without a QQ rung map to the
            // nearest one; unset = settings default （极高）.
            null, "", "exhigh", "higher" -> QQQuality.EXHIGH
            else -> QQQuality.fromToken(raw.lowercase())
        }
    }

    /** Slot by uin, for account-scoped work (outbox flush) that
     *  must use that account's own cookie, not the active one. */
    fun slot(id: String): StoredSlot? = slots().firstOrNull { it.id == id }

    companion object {
        private const val PREFS_NAME = "pinely_qq_accounts"
        private const val KEY_SLOTS = "qqmusic-accounts"
        private const val KEY_ACTIVE_ID = "qqmusic-active-account"
        private const val KEY_GUID = "qqmusicVkeyGuid"
        private const val KEY_VKEY_CACHE = "qqVkeyCache.v1"
    }
}
