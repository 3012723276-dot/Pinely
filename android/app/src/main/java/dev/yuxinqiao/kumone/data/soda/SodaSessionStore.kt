package dev.yuxinqiao.kumone.data.soda

import android.content.Context
import android.content.SharedPreferences
import dev.yuxinqiao.kumone.data.AccountSlot
import dev.yuxinqiao.kumone.data.DurableStore
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.RunLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Soda account slots + PC device identity, persisted in SharedPreferences.
 * Mirrors iOS PlatformAccountStore semantics:
 * - many accounts may be signed in at once; a new login upserts its own
 *   slot and never evicts another account;
 * - the active slot's cookie is the one playback/reporting attach;
 * - custom nickname/avatar are local-only overrides, never uploaded;
 * - deleting a slot only removes local state (no server logout).
 *
 * NOTE: cookies sit in app-private SharedPreferences (MODE_PRIVATE), the
 * Android analogue available without extra dependencies. If the app later
 * adopts EncryptedSharedPreferences / Keystore wrapping, swap the backing
 * store here only — callers use this API surface.
 */
class SodaSessionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** One saved login slot; cookie never leaves this class except as a header. */
    data class SavedAccount(
        val id: String,
        val cookie: String,
        val nickname: String = "",
        val avatarUrl: String? = null,
        val customNickname: String? = null,
        val customAvatarUri: String? = null,
    )

    /** Registered PC device identity, reused across logins like the official client. */
    data class PcDevice(val id: String, val install: String)

    // ---- account slots ----

    @Synchronized
    fun accounts(): List<SavedAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        // Row-by-row salvage + raw backup (see DurableStore).
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val accounts = salvaged.objects.mapNotNull { obj ->
            runCatching {
                val id = obj.optString("id")
                val cookie = obj.optString("cookie")
                if (id.isEmpty() || cookie.isEmpty()) {
                    null
                } else {
                    SavedAccount(
                        id = id,
                        cookie = cookie,
                        nickname = obj.optString("nickname"),
                        avatarUrl = obj.optString("avatarUrl").ifEmpty { null },
                        customNickname = obj.optString("customNickname").ifEmpty { null },
                        customAvatarUri = obj.optString("customAvatarUri").ifEmpty { null },
                    )
                }
            }.getOrNull().also { if (it == null) dropped++ }
        }.distinctBy { it.id }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptPreference(prefs, KEY_ACCOUNTS, raw)
        }
        return accounts
    }

    private fun saveAccounts(accounts: List<SavedAccount>) {
        val array = JSONArray()
        for (account in accounts) {
            array.put(
                JSONObject()
                    .put("id", account.id)
                    .put("cookie", account.cookie)
                    .put("nickname", account.nickname)
                    .put("avatarUrl", account.avatarUrl ?: "")
                    .put("customNickname", account.customNickname ?: "")
                    .put("customAvatarUri", account.customAvatarUri ?: ""),
            )
        }
        if (accounts.isEmpty() &&
            DurableStore.blocksEmptyOverwrite(
                prefs.getString(KEY_ACCOUNTS, null),
            )
        ) {
            DurableStore.backupCorruptPreference(
                prefs, KEY_ACCOUNTS, prefs.getString(KEY_ACCOUNTS, null),
            )
            RunLog.warn("store", "汽水账号数据损坏，已保留原数据，未用空列表覆写")
            return
        }
        // commit(), not apply(): this is the login itself.
        if (!prefs.edit().putString(KEY_ACCOUNTS, array.toString()).commit()) {
            RunLog.warn("store", "汽水账号保存失败（commit 未成功）")
        }
    }

    /**
     * Upserts the slot for [cookie] and makes it active. Other accounts
     * stay signed in. Returns the slot id. The cookie must carry a real
     * session (sessionid / sessionid_ss) — car-only luna_* material is
     * not a Luna session and is rejected, as on iOS.
     */
    @Synchronized
    fun upsertAccount(cookie: String, nickname: String = "", avatarUrl: String? = null): String {
        val trimmed = cookie.trim()
        require(hasSession(trimmed)) { "汽水登录态缺少 sessionid，请重新扫码登录" }
        val id = accountId(trimmed)
        val existing = accounts()
        val previous = existing.firstOrNull { it.id == id }
        val merged = SavedAccount(
            id = id,
            cookie = trimmed,
            nickname = nickname.ifEmpty { previous?.nickname ?: "" },
            avatarUrl = avatarUrl ?: previous?.avatarUrl,
            customNickname = previous?.customNickname,
            customAvatarUri = previous?.customAvatarUri,
        )
        saveAccounts(existing.filter { it.id != id } + merged)
        if (!prefs.edit().putString(KEY_ACTIVE_ID, id).commit()) {
            RunLog.warn("store", "汽水当前账号保存失败（commit 未成功）")
        }
        return id
    }

    /** Refreshes nickname/avatar of an existing slot without touching its cookie. */
    @Synchronized
    fun updateProfile(id: String, nickname: String, avatarUrl: String?) {
        val all = accounts()
        if (all.none { it.id == id }) return
        saveAccounts(
            all.map {
                if (it.id == id) {
                    it.copy(
                        nickname = if (nickname.isNotEmpty()) nickname else it.nickname,
                        avatarUrl = avatarUrl ?: it.avatarUrl,
                    )
                } else {
                    it
                }
            },
        )
    }

    /** Local-only custom nickname/avatar (long-press edit); null clears. */
    @Synchronized
    fun setCustomProfile(id: String, customNickname: String?, customAvatarUri: String?) {
        val all = accounts()
        if (all.none { it.id == id }) return
        saveAccounts(
            all.map {
                if (it.id == id) {
                    it.copy(
                        customNickname = customNickname?.ifBlank { null },
                        customAvatarUri = customAvatarUri?.ifBlank { null },
                    )
                } else {
                    it
                }
            },
        )
    }

    /** Removes one slot locally; if it was active, the next slot becomes active. */
    @Synchronized
    fun removeAccount(id: String) {
        val remaining = accounts().filter { it.id != id }
        saveAccounts(remaining)
        if (activeAccountId() == id) {
            val editor = prefs.edit()
            val next = remaining.lastOrNull()?.id
            if (next == null) editor.remove(KEY_ACTIVE_ID) else editor.putString(KEY_ACTIVE_ID, next)
            if (!editor.commit()) {
                RunLog.warn("store", "汽水账号删除保存失败（commit 未成功）")
            }
        }
    }

    fun activeAccountId(): String? = prefs.getString(KEY_ACTIVE_ID, null)

    @Synchronized
    fun setActiveAccount(id: String) {
        if (accounts().any { it.id == id }) {
            if (!prefs.edit().putString(KEY_ACTIVE_ID, id).commit()) {
                RunLog.warn("store", "汽水当前账号保存失败（commit 未成功）")
            }
        }
    }

    /** Explicitly active slot only; no last-slot fallback (a lost
     *  active id must not silently run as an arbitrary account). */
    fun activeAccount(): SavedAccount? {
        val activeId = activeAccountId() ?: return null
        return accounts().firstOrNull { it.id == activeId }
    }

    /** Saved slot by id, for account-scoped work (outbox flush,
     *  favorite read-back) pinned to that account's own cookie. */
    fun account(id: String): SavedAccount? =
        accounts().firstOrNull { it.id == id }

    /** Active slot's raw cookie string, or null when signed out. */
    fun activeCookie(): String? = activeAccount()?.cookie

    /** Shared-model view of the slots for the account switcher UI. */
    fun accountSlots(): List<AccountSlot> {
        val activeId = activeAccount()?.id
        return accounts().map { account ->
            AccountSlot(
                id = account.id,
                platform = MusicPlatform.SODA,
                nickname = account.nickname.ifEmpty { "汽水音乐账号" },
                avatarUrl = account.avatarUrl,
                customNickname = account.customNickname,
                customAvatarUri = account.customAvatarUri,
                active = account.id == activeId,
            )
        }
    }

    /**
     * Merges refreshed Set-Cookie fields into the active slot, keeping
     * long-lived fields the server did not rotate (iOS mergedQishuiCookie).
     */
    @Synchronized
    fun mergeRefreshedCookieFields(
        refreshed: Map<String, String>,
        expectedAccountId: String? = null,
        expectedSessionId: String? = null,
    ) {
        // luna_* is car-ticket signing material, never a web
        // session field: a refresh response must not plant or
        // rotate it into the stored cookie (it is stripped from
        // every outbound header, and must not accumulate here).
        val clean = refreshed.filterKeys { !it.startsWith("luna_") }
            .filterValues { it.isNotEmpty() }
        if (clean.isEmpty()) return
        // Merge only into the account the refresh started for. A
        // switch mid-refresh must not write account A's rotated
        // session into account B's slot; the sessionid identity
        // check also refuses a refresh that would silently turn
        // the slot into a different login.
        val target = when {
            expectedAccountId != null -> account(expectedAccountId)
            else -> activeAccount()
        } ?: return
        if (expectedSessionId != null &&
            cookieFields(target.cookie)["sessionid"] != expectedSessionId &&
            cookieFields(target.cookie)["sessionid_ss"] != expectedSessionId
        ) {
            return
        }
        val fields = cookieFields(target.cookie).toMutableMap()
        fields.putAll(clean)
        val merged = fields.entries.sortedBy { it.key }
            .joinToString("; ") { "${it.key}=${it.value}" }
        if (!hasSession(merged)) return
        saveAccounts(accounts().map { if (it.id == target.id) it.copy(cookie = merged) else it })
    }

    // ---- PC device identity ----

    fun storedPcDevice(): PcDevice? {
        val id = prefs.getString(KEY_PC_DEVICE_ID, null)
        val install = prefs.getString(KEY_PC_INSTALL_ID, null)
        if (id.isNullOrEmpty() || install.isNullOrEmpty()) return null
        if (!id.all { it.isDigit() } || !install.all { it.isDigit() }) return null
        return PcDevice(id, install)
    }

    fun savePcDevice(device: PcDevice) {
        prefs.edit()
            .putString(KEY_PC_DEVICE_ID, device.id)
            .putString(KEY_PC_INSTALL_ID, device.install)
            .apply()
    }

    /**
     * Forgets the registered PC device so the next [SodaHttp.pcDevice]
     * registers a fresh one. Only for the explicit 2046
     * 「清隔离并换新PC设备重试」path: a challenge can be bound to the
     * persisted device_id, and retrying with the same id would hit it
     * forever. Normal logins keep reusing the device like iOS.
     */
    fun clearPcDevice() {
        prefs.edit()
            .remove(KEY_PC_DEVICE_ID)
            .remove(KEY_PC_INSTALL_ID)
            .apply()
    }

    /** Stable fallback device id for applog when no PC device is registered. */
    @Synchronized
    fun applogFallbackDeviceId(): String {
        prefs.getString(KEY_APPLOG_FALLBACK_DID, null)?.let {
            if (it.isNotEmpty()) return it
        }
        val seed = (System.currentTimeMillis() % 10_000_000_000_000L)
        val did = "100000" + seed.toString().padStart(13, '0')
        prefs.edit().putString(KEY_APPLOG_FALLBACK_DID, did).apply()
        return did
    }

    // ---- report outbox (recently-played writes awaiting verification) ----

    fun loadOutboxJson(): String? = prefs.getString(KEY_OUTBOX, null)

    fun backupCorruptOutbox(raw: String?) {
        DurableStore.backupCorruptPreference(prefs, KEY_OUTBOX, raw)
    }

    fun saveOutboxJson(json: String?) {
        val editor = prefs.edit()
        if (json.isNullOrEmpty()) editor.remove(KEY_OUTBOX) else editor.putString(KEY_OUTBOX, json)
        if (!editor.commit()) {
            RunLog.warn("store", "汽水上报队列保存失败（commit 未成功）")
        }
    }

    companion object {
        private const val PREFS_NAME = "pinely_soda_session"
        private const val KEY_ACCOUNTS = "qishui-accounts"
        private const val KEY_ACTIVE_ID = "platformAccounts.active.qishui"
        private const val KEY_PC_DEVICE_ID = "qishuiPCDeviceID"
        private const val KEY_PC_INSTALL_ID = "qishuiPCInstallID"
        private const val KEY_APPLOG_FALLBACK_DID = "qishuiApplogFallbackDID"
        private const val KEY_OUTBOX = "sodaPlayReportOutbox.v1"

        /** "a=1; b=2" -> {a=1, b=2}; empty values dropped. */
        fun cookieFields(cookie: String): Map<String, String> {
            val fields = LinkedHashMap<String, String>()
            for (pair in cookie.split(";")) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) fields[key] = value
            }
            return fields
        }

        /** True when the cookie carries a real Luna session. */
        fun hasSession(cookie: String): Boolean {
            val fields = cookieFields(cookie)
            return fields.containsKey("sessionid") || fields.containsKey("sessionid_ss")
        }

        /**
         * Builds a Cookie header from harvested WebView cookies, keeping
         * only Soda/Douyin domains; longer (more specific) domains win.
         * Input pairs are (name, value, domain).
         */
        fun cookieHeaderFromHarvest(cookies: List<Triple<String, String, String>>): String {
            val domains = listOf("douyin.com", "iesdouyin.com", "snssdk.com", "qishui.com")
            val fields = LinkedHashMap<String, String>()
            for ((name, value, domain) in cookies.sortedBy { it.third.length }) {
                if (value.isEmpty() || name.startsWith("luna_")) continue
                val host = domain.trim().trimStart('.').lowercase()
                if (domains.any { host == it || host.endsWith(".$it") }) {
                    fields[name] = value
                }
            }
            return fields.entries.sortedBy { it.key }
                .joinToString("; ") { "${it.key}=${it.value}" }
        }

        /** Stable per-account id from uid_tt when present (iOS qishuiAccountID). */
        fun accountId(cookie: String): String {
            val fields = cookieFields(cookie)
            val uid = fields["uid_tt"] ?: fields["uid_tt_ss"]
            if (!uid.isNullOrEmpty()) return uid
            return stableId(fields["sessionid"] ?: cookie)
        }

        /** FNV-1a 64-bit, hex — same shape as iOS stableID. */
        fun stableId(value: String): String {
            var hash = 1469598103934665603L // iOS stableID seed, verbatim
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                hash = hash xor (byte.toLong() and 0xff)
                hash *= 1099511628211L
            }
            return java.lang.Long.toUnsignedString(hash, 16)
        }
    }
}
