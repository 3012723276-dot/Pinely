package dev.yuxinqiao.kumone.data.netease

import android.content.Context
import android.content.SharedPreferences
import dev.yuxinqiao.kumone.data.AccountSlot
import dev.yuxinqiao.kumone.data.MembershipBadgeInfo
import dev.yuxinqiao.kumone.data.MembershipKind
import dev.yuxinqiao.kumone.data.MusicPlatform
import dev.yuxinqiao.kumone.data.CredentialCipher
import dev.yuxinqiao.kumone.data.DurableStore
import dev.yuxinqiao.kumone.data.RunLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * NetEase account slots with their cookie jars, mirroring
 * SodaSessionStore / QQSessionStore semantics (iOS PlatformAccountStore):
 * - many accounts may be signed in at once; a new login upserts its own
 *   slot and never evicts another account;
 * - the active slot's cookie jar is the one copied into the shared
 *   `netease-session` jar that the Rust UniFFI core reads per request
 *   (the core itself is stateless: every builder takes a cookie map,
 *   there is no core-side login to switch);
 * - custom nickname/avatar are local-only overrides, never uploaded;
 * - deleting a slot only removes local state (no server logout).
 *
 * The UI slot list lives in LocalStore (no credentials there, by
 * design); this store is the credential side. NeteaseRepository keeps
 * the two in sync: it captures the jar into a slot after login/account
 * fetch, and before each request it follows the LocalStore active flag
 * so 账号切换 / 删除 in the accounts page actually swaps the jar the
 * Rust core sees instead of only flipping a UI flag.
 *
 * Cookies sit in app-private SharedPreferences (MODE_PRIVATE), same as
 * the existing `netease-session` jar and the QQ/汽水 stores.
 */
class NeteaseAccountStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** One saved login slot; the cookie jar never leaves this class
     *  except into the shared session jar. */
    data class SavedAccount(
        val id: String,
        val cookies: Map<String, String>,
        val nickname: String = "",
        val avatarUrl: String? = null,
        val customNickname: String? = null,
        val customAvatarUri: String? = null,
        /** 黑胶/SVIP as last reported by profile vipType /
         *  membership endpoint; null = none/unknown. */
        val membership: MembershipBadgeInfo? = null,
    )

    @Synchronized
    fun accounts(): List<SavedAccount> {
        val stored = DurableStore.safeString(prefs, KEY_ACCOUNTS)
            ?: return emptyList()
        val raw = CredentialCipher.decryptOrPlain(stored)
            ?: return emptyList()
        // Row-by-row salvage + raw backup: one corrupt slot must
        // not empty the credential list (the next save would then
        // overwrite every login with the salvaged remainder).
        val salvaged = DurableStore.salvageJsonArray(raw)
        var dropped = salvaged.dropped
        val accounts = salvaged.objects.mapNotNull { obj ->
            runCatching {
                val id = obj.optString("id")
                val cookies = decodeCookies(obj.optJSONObject("cookies"))
                if (id.isEmpty() || cookies.isEmpty()) {
                    null
                } else {
                    SavedAccount(
                        id = id,
                        cookies = cookies,
                        nickname = obj.optString("nickname"),
                        avatarUrl = obj.optString("avatarUrl").ifEmpty { null },
                        customNickname = obj.optString("customNickname")
                            .ifEmpty { null },
                        customAvatarUri = obj.optString("customAvatarUri")
                            .ifEmpty { null },
                        membership = obj.optJSONObject("membership")
                            ?.let { m ->
                                MembershipKind.entries.firstOrNull {
                                    it.name == m.optString("kind")
                                }?.let { kind ->
                                    MembershipBadgeInfo(
                                        kind,
                                        m.optInt("level", 0).takeIf {
                                            level -> level > 0
                                        },
                                    )
                                }
                            },
                    )
                }
            }.getOrNull().also { if (it == null) dropped++ }
        }.distinctBy { it.id }
        if (salvaged.corrupt || dropped > 0) {
            DurableStore.backupCorruptPreference(prefs, KEY_ACCOUNTS, raw)
        }
        if (!CredentialCipher.isEncrypted(stored) && accounts.isNotEmpty()) {
            val encrypted = CredentialCipher.encryptOrPlain(stored)
            if (encrypted != stored) {
                prefs.edit().putString(KEY_ACCOUNTS, encrypted).commit()
            }
        }
        return accounts
    }

    private fun saveAccounts(accounts: List<SavedAccount>) {
        val array = JSONArray()
        for (account in accounts) {
            val cookies = JSONObject()
            account.cookies.forEach { (name, value) -> cookies.put(name, value) }
            array.put(
                JSONObject()
                    .put("id", account.id)
                    .put("cookies", cookies)
                    .put("nickname", account.nickname)
                    .put("avatarUrl", account.avatarUrl ?: "")
                    .put("customNickname", account.customNickname ?: "")
                    .put("customAvatarUri", account.customAvatarUri ?: "")
                    .apply {
                        account.membership?.let { info ->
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
        val stored = DurableStore.safeString(prefs, KEY_ACCOUNTS)
        val existingRaw = CredentialCipher.decryptOrPlain(stored)
        if (stored != null && existingRaw == null) {
            RunLog.warn("store", "网易云账号密文无法解密，已保留原数据，未覆写")
            return
        }
        if (accounts.isEmpty() &&
            DurableStore.blocksEmptyOverwrite(existingRaw)
        ) {
            DurableStore.backupCorruptPreference(
                prefs, KEY_ACCOUNTS, existingRaw,
            )
            RunLog.warn("store", "网易云账号数据损坏，已保留原数据，未用空列表覆写")
            return
        }
        // commit(), not apply(): this is the login itself.
        if (!prefs.edit().putString(
                KEY_ACCOUNTS,
                CredentialCipher.encryptOrPlain(array.toString()),
            ).commit()) {
            RunLog.warn("store", "网易云账号保存失败（commit 未成功）")
        }
    }

    private fun decodeCookies(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key)
                if (key.isNotEmpty() && value.isNotEmpty()) put(key, value)
            }
        }
    }

    /**
     * Captures [cookies] as slot [id] and makes it active. Other
     * accounts stay signed in. A jar without MUSIC_U is not a login and
     * is ignored (returns false), so anonymous jars never become slots.
     */
    @Synchronized
    fun upsertAccount(
        id: String,
        cookies: Map<String, String>,
        nickname: String = "",
        avatarUrl: String? = null,
        makeActive: Boolean = true,
        membership: MembershipBadgeInfo? = null,
        /** True when [membership] is an authoritative verdict
         *  (profile vipType), so null clears a stale badge. */
        membershipKnown: Boolean = false,
    ): Boolean {
        if (id.isEmpty() || cookies["MUSIC_U"].isNullOrBlank()) return false
        val existing = accounts()
        val previous = existing.firstOrNull { it.id == id }
        val merged = SavedAccount(
            id = id,
            cookies = cookies,
            nickname = nickname.ifEmpty { previous?.nickname ?: "" },
            avatarUrl = avatarUrl ?: previous?.avatarUrl,
            customNickname = previous?.customNickname,
            customAvatarUri = previous?.customAvatarUri,
            membership = when {
                // vipType verdict without level must not erase a
                // level the membership endpoint already gave.
                membership != null && membership.level == null &&
                    previous?.membership?.kind == membership.kind &&
                    previous.membership.level != null ->
                    previous.membership
                membership != null -> membership
                membershipKnown -> null
                else -> previous?.membership
            },
        )
        saveAccounts(existing.filter { it.id != id } + merged)
        if (!makeActive) return true
        if (!prefs.edit().putString(KEY_ACTIVE_ID, id).commit()) {
            RunLog.warn("store", "网易云当前账号保存失败（commit 未成功）")
        }
        return true
    }

    /** Refreshes the active slot's jar after Set-Cookie absorption, so a
     *  later switch back restores the freshest cookies, not stale ones. */
    /**
     * Merge [cookies] into the slot that owned [ownerMusicU] before
     * this refresh (rotation may change MUSIC_U itself, so matching
     * on the new value alone would miss the owning slot).
     */
    @Synchronized
    fun refreshCookiesForOwner(
        ownerMusicU: String?,
        cookies: Map<String, String>,
    ) {
        if (ownerMusicU.isNullOrBlank()) return
        if (cookies["MUSIC_U"].isNullOrBlank()) return
        val owner = accounts().firstOrNull {
            it.cookies["MUSIC_U"] == ownerMusicU
        } ?: return
        if (owner.cookies == cookies) return
        saveAccounts(
            accounts().map {
                if (it.id == owner.id) it.copy(cookies = cookies) else it
            },
        )
    }

    @Synchronized
    fun refreshActiveCookies(cookies: Map<String, String>) {
        // Merge into the slot that owns this MUSIC_U, whichever
        // account is active now: a refresh that started before a
        // switch must land in its own slot, never the new active
        // one, and a fresh login's jar (no owning slot yet) is
        // captured by upsertAccount, not here.
        val musicU = cookies["MUSIC_U"]?.takeIf { it.isNotBlank() } ?: return
        val owner = accounts().firstOrNull {
            it.cookies["MUSIC_U"] == musicU
        } ?: return
        if (owner.cookies == cookies) return
        saveAccounts(
            accounts().map {
                if (it.id == owner.id) it.copy(cookies = cookies) else it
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

    /** Removes one slot locally; if it was active, the next slot becomes
     *  active. Returns the promoted slot id, or null when none remain. */
    @Synchronized
    fun removeAccount(id: String): String? {
        val removed = accounts().firstOrNull { it.id == id }
        val remaining = accounts().filter { it.id != id }
        saveAccounts(remaining)
        CredentialCipher.deleteLocalAvatarFile(
            removed?.customAvatarUri,
            appContext.filesDir, appContext.cacheDir,
        )
        prefs.edit().remove("$KEY_ACCOUNTS.corrupt-backup").commit()
        if (activeAccountId() == id) {
            val next = remaining.lastOrNull()?.id
            val editor = prefs.edit()
            if (next == null) {
                editor.remove(KEY_ACTIVE_ID)
            } else {
                editor.putString(KEY_ACTIVE_ID, next)
            }
            if (!editor.commit()) {
                RunLog.warn("store", "网易云账号删除保存失败（commit 未成功）")
            }
            return next
        }
        return activeAccountId()
    }

    fun activeAccountId(): String? =
        DurableStore.safeString(prefs, KEY_ACTIVE_ID)

    /** Makes [id] the active slot; false when no such slot is saved. */
    @Synchronized
    fun setActiveAccount(id: String): Boolean {
        if (accounts().none { it.id == id }) return false
        if (!prefs.edit().putString(KEY_ACTIVE_ID, id).commit()) {
            RunLog.warn("store", "网易云当前账号保存失败（commit 未成功）")
        }
        return true
    }

    /** No active slot (logged out / UI has no active flag). Saved
     *  slots stay for a later explicit switch; [activeAccount] is
     *  then null, never an arbitrary saved slot. */
    @Synchronized
    fun clearActiveAccount() {
        if (!prefs.edit().remove(KEY_ACTIVE_ID).commit()) {
            RunLog.warn("store", "网易云当前账号清除失败（commit 未成功）")
        }
    }

    /**
     * The explicitly active slot, or null. No last-slot fallback:
     * silently promoting an arbitrary saved account after the
     * active id was cleared/lost is exactly how requests end up
     * running as the wrong account. Callers that need a login
     * check [activeAccountId] / this, and the accounts page can
     * re-select a saved slot explicitly.
     */
    fun activeAccount(): SavedAccount? {
        val activeId = activeAccountId() ?: return null
        return accounts().firstOrNull { it.id == activeId }
    }

    /** Shared-model view of the slots for the account switcher UI. */
    fun accountSlots(): List<AccountSlot> {
        val activeId = activeAccount()?.id
        return accounts().map { account ->
            AccountSlot(
                id = account.id,
                platform = MusicPlatform.NETEASE,
                nickname = account.nickname.ifEmpty { "网易云账号" },
                avatarUrl = account.avatarUrl,
                customNickname = account.customNickname,
                customAvatarUri = account.customAvatarUri,
                active = account.id == activeId,
                membership = account.membership,
            )
        }
    }

    private companion object {
        const val PREFS_NAME = "netease-accounts"
        const val KEY_ACCOUNTS = "accounts"
        const val KEY_ACTIVE_ID = "active_id"
    }
}
