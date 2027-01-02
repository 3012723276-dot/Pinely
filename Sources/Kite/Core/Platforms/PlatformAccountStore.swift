import Combine
import Foundation
import Security

/// Stage 5: credentials for built-in platforms other than NetEase.
///
/// QQ Music login is the ptlogin QR flow (`QQQRLoginClient`); 汽水音乐
/// has no public QR API, so its login is an in-app web sign-in whose
/// session cookie is captured from the web view. Both cookies live only
/// in the Keychain, are attached only to their own platform's requests,
/// and never reach logs or the plugin sandbox.
@MainActor
final class PlatformAccountStore: ObservableObject {
    static let shared = PlatformAccountStore()

    @Published private(set) var hasQQCookie: Bool
    @Published private(set) var hasQishuiCookie: Bool
    /// Beta18: every signed-in account id per platform — logging
    /// in another account adds a slot instead of kicking the old
    /// one out. The active id is the one requests use.
    @Published private(set) var qqAccountIDs: [String]
    @Published private(set) var qishuiAccountIDs: [String]
    @Published private(set) var neteaseAccountIDs: [String]

    /// QQ number parsed from the cookie (`uin=o123456`), for vkey calls
    /// and display. Not a secret by itself; computed from the Keychain so
    /// non-isolated callers (QQMusicClient) can read it.
    nonisolated var qqUin: String? {
        qqCookie.flatMap(Self.parseUin)
    }

    /// Serializes every read-modify-write of the account
    /// slots: a background cookie refresh racing a delete
    /// must not resurrect the deleted account, and two
    /// logins must not lose each other's slot.
    private nonisolated static let mutationLock = NSRecursiveLock()

    private nonisolated static let service = "im.missuo.Kite.platform-accounts"
    private nonisolated static let qqCookieAccount = "qqmusic-cookie"
    private nonisolated static let qishuiCookieAccount = "qishui-cookie"
    private nonisolated static let qqAccountsAccount = "qqmusic-accounts"
    private nonisolated static let qishuiAccountsAccount = "qishui-accounts"
    private nonisolated static let neteaseAccountsAccount = "netease-accounts"

    /// One saved login slot. Cookie stays in the Keychain only.
    struct SavedAccount: Codable, Equatable {
        var id: String
        var cookie: String
    }

    private init() {
        // Derive locally first: reading qqAccountIDs/qishuiAccountIDs
        // before every stored property is set is self access during
        // partial initialization, which Swift rejects.
        let qqIDs = Self.qqAccounts().map(\.id)
        let qishuiIDs = Self.qishuiAccounts().map(\.id)
        let neteaseIDs = Self.neteaseAccounts().map(\.id)

        qqAccountIDs = qqIDs
        qishuiAccountIDs = qishuiIDs
        neteaseAccountIDs = neteaseIDs
        hasQQCookie = !qqIDs.isEmpty
        hasQishuiCookie = !qishuiIDs.isEmpty
    }

    private func syncPublished() {
        qqAccountIDs = Self.qqAccounts().map(\.id)
        qishuiAccountIDs = Self.qishuiAccounts().map(\.id)
        neteaseAccountIDs = Self.neteaseAccounts().map(\.id)
        hasQQCookie = !qqAccountIDs.isEmpty
        hasQishuiCookie = !qishuiAccountIDs.isEmpty
    }

    // MARK: - Multi-account slots (Beta18)

    private nonisolated static func loadAccounts(
        key: String, legacyKey: String,
        identify: (String) -> String
    ) -> [SavedAccount] {
        if let raw = keychainRead(account: key) {
            // The multi-account slot exists: a decode failure
            // must never fall through to the legacy single
            // slot, which would overwrite every saved account
            // with that one stale login. Surface as empty and
            // leave both Keychain items untouched.
            guard let data = raw.data(using: .utf8),
                  let decoded = try? JSONDecoder().decode(
                      [SavedAccount].self, from: data)
            else { return [] }
            return decoded
        }
        // Migrate the pre-Beta18 single slot.
        if let legacy = keychainRead(account: legacyKey) {
            let migrated = [SavedAccount(id: identify(legacy),
                                         cookie: legacy)]
            saveAccounts(migrated, key: key)
            return migrated
        }
        return []
    }

    /// True when a slot list exists but does not decode:
    /// it is quarantined read-only — saves refuse rather
    /// than overwrite every saved account with the
    /// recovered/empty view.
    nonisolated static func accountsCorrupt(key: String) -> Bool {
        guard let raw = keychainRead(account: key) else { return false }
        guard let data = raw.data(using: .utf8) else { return true }
        return (try? JSONDecoder().decode(
            [SavedAccount].self, from: data)) == nil
    }

    private nonisolated static func saveAccounts(
        _ accounts: [SavedAccount], key: String
    ) -> Bool {
        if accountsCorrupt(key: key) { return false }
        guard let data = try? JSONEncoder().encode(accounts),
              let raw = String(data: data, encoding: .utf8)
        else { return false }
        return keychainWrite(raw, account: key)
    }

    nonisolated static func qqAccounts() -> [SavedAccount] {
        loadAccounts(key: qqAccountsAccount,
                     legacyKey: qqCookieAccount) {
            parseUin($0) ?? stableID($0)
        }
    }

    nonisolated static func qishuiAccounts() -> [SavedAccount] {
        loadAccounts(key: qishuiAccountsAccount,
                     legacyKey: qishuiCookieAccount) {
            qishuiAccountID($0)
        }
    }

    nonisolated static func neteaseAccounts() -> [SavedAccount] {
        loadAccounts(key: neteaseAccountsAccount,
                     legacyKey: "netease-cookie-unused") {
            stableID($0)
        }
    }

    /// Stable per-account id for 汽水 from uid_tt when present.
    nonisolated static func qishuiAccountID(_ cookie: String) -> String {
        let fields = cookieFields(cookie)
        if let uid = fields["uid_tt"] ?? fields["uid_tt_ss"]
                ?? fields["luna_open_id"] ?? fields["open_id"],
           !uid.isEmpty {
            return uid
        }
        return stableID(fields["sessionid"] ?? cookie)
    }

    nonisolated static func stableID(_ value: String) -> String {
        var hash: UInt64 = 1469598103934665603
        for byte in value.utf8 {
            hash ^= UInt64(byte)
            hash &*= 1099511628211
        }
        return String(hash, radix: 16)
    }

    private nonisolated static func activeID(platform: String) -> String? {
        UserDefaults.standard.string(
            forKey: "platformAccounts.active.\(platform)")
    }

    private nonisolated static func setActiveID(
        _ id: String?, platform: String
    ) {
        let key = "platformAccounts.active.\(platform)"
        if let id {
            UserDefaults.standard.set(id, forKey: key)
        } else {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    private nonisolated static func activeAccount(
        _ accounts: [SavedAccount], platform: String
    ) -> SavedAccount? {
        let candidate: SavedAccount?
        if let id = activeID(platform: platform) {
            // Stale active id: never silently become
            // somebody else (accounts.first).
            candidate = accounts.first(where: { $0.id == id })
        } else {
            // No recorded choice is only unambiguous with
            // a single slot (legacy migration).
            candidate = accounts.count == 1 ? accounts.first : nil
        }
        guard let candidate else { return nil }
        // Stored cookie must belong to the slot id.
        switch platform {
        case "qqmusic":
            guard parseUin(candidate.cookie) == candidate.id
            else { return nil }
        case "qishui":
            let fields = cookieFields(candidate.cookie)
            if fields["uid_tt"] != nil
                || fields["uid_tt_ss"] != nil
                || fields["luna_open_id"] != nil {
                guard qishuiAccountID(candidate.cookie)
                        == candidate.id else { return nil }
            }
        case "netease":
            guard let data = candidate.cookie.data(using: .utf8),
                  let cookies = try? JSONDecoder().decode(
                      [String: String].self, from: data),
                  cookies["MUSIC_U"]?.isEmpty == false
            else { return nil }
        default:
            break
        }
        return candidate
    }

    nonisolated static var activeQQAccountID: String? {
        activeAccount(qqAccounts(), platform: "qqmusic")?.id
    }

    nonisolated static var activeQishuiAccountID: String? {
        activeAccount(qishuiAccounts(), platform: "qishui")?.id
    }

    /// Upserts a slot and makes it active; other accounts stay.
    private nonisolated static func upsert(
        id: String, cookie: String, key: String,
        accounts: [SavedAccount], platform: String
    ) -> Bool {
        mutationLock.lock(); defer { mutationLock.unlock() }
        // Re-read under lock: caller's snapshot may predate
        // another login/delete.
        let accounts = loadAccounts(
            key: key, legacyKey: "unused-legacy-\(key)") { $0 }
        var list = accounts
        if let index = list.firstIndex(where: { $0.id == id }) {
            list[index].cookie = cookie
        } else {
            list.append(SavedAccount(id: id, cookie: cookie))
        }
        guard saveAccounts(list, key: key) else { return false }
        setActiveID(id, platform: platform)
        return true
    }

    /// Switching verifies the slot's cookie actually belongs
    /// to that slot id — a planted/mismatched cookie must not
    /// become the active identity under another account's id.
    @discardableResult
    func activateQQAccount(id: String) -> Bool {
        guard let slot = Self.qqAccounts().first(
            where: { $0.id == id }),
              Self.isPlausibleQQCookie(slot.cookie),
              Self.parseUin(slot.cookie) == id
        else { return false }
        Self.setActiveID(id, platform: "qqmusic")
        syncPublished()
        return true
    }

    @discardableResult
    func activateQishuiAccount(id: String) -> Bool {
        guard let slot = Self.qishuiAccounts().first(
            where: { $0.id == id }),
              Self.isPlausibleQishuiCookie(slot.cookie),
              Self.qishuiAccountID(slot.cookie) == id
        else { return false }
        Self.setActiveID(id, platform: "qishui")
        syncPublished()
        return true
    }

    /// False when the Keychain write failed: active id and
    /// published state stay as they were instead of faking
    /// a deletion that never persisted.
    @discardableResult
    func removeQQAccount(id: String) -> Bool {
        Self.mutationLock.lock()
        defer { Self.mutationLock.unlock() }
        var list = Self.qqAccounts()
        list.removeAll { $0.id == id }
        guard Self.saveAccounts(list, key: Self.qqAccountsAccount)
        else { syncPublished(); return false }
        if Self.activeID(platform: "qqmusic") == id {
            Self.setActiveID(list.first?.id, platform: "qqmusic")
        }
        if list.isEmpty {
            Self.keychainDelete(account: Self.qqCookieAccount)
        }
        syncPublished()
        return true
    }

    @discardableResult
    func removeQishuiAccount(id: String) -> Bool {
        Self.mutationLock.lock()
        defer { Self.mutationLock.unlock() }
        var list = Self.qishuiAccounts()
        list.removeAll { $0.id == id }
        guard Self.saveAccounts(
            list, key: Self.qishuiAccountsAccount)
        else { syncPublished(); return false }
        if Self.activeID(platform: "qishui") == id {
            Self.setActiveID(list.first?.id, platform: "qishui")
        }
        if list.isEmpty {
            Self.keychainDelete(account: Self.qishuiCookieAccount)
        }
        // The deleted account's decrypted full tracks go
        // with it; they were only ever its entitlement.
        SodaMusicClient.purgeDecryptedCache(accountID: id)
        syncPublished()
        #if os(iOS)
        Task { @MainActor in await SodaWebBridge.clearSession() }
        #endif
        return true
    }

    /// NetEase saved slots: cookie is the JSON auth-cookie dict.
    @discardableResult
    func saveNeteaseAccount(
        userID: Int, cookies: [String: String]
    ) -> Bool {
        // Only a real auth cookie may occupy a slot; an empty
        // MUSIC_U snapshot would fake a signed-in account.
        guard userID > 0,
              cookies["MUSIC_U"]?.isEmpty == false,
              let data = try? JSONEncoder().encode(
                  cookies.filter {
                      ["MUSIC_U", "__csrf"].contains($0.key)
                  }),
              let raw = String(data: data, encoding: .utf8)
        else { return false }
        let saved = Self.upsert(
            id: String(userID), cookie: raw,
            key: Self.neteaseAccountsAccount,
            accounts: Self.neteaseAccounts(),
            platform: "netease")
        syncPublished()
        return saved
    }

    func neteaseCookies(userID: Int) -> [String: String]? {
        guard let slot = Self.neteaseAccounts().first(
            where: { $0.id == String(userID) }),
              let data = slot.cookie.data(using: .utf8)
        else { return nil }
        return try? JSONDecoder().decode(
            [String: String].self, from: data)
    }

    @discardableResult
    func removeNeteaseAccount(userID: Int) -> Bool {
        Self.mutationLock.lock()
        defer { Self.mutationLock.unlock() }
        var list = Self.neteaseAccounts()
        list.removeAll { $0.id == String(userID) }
        let saved = Self.saveAccounts(
            list, key: Self.neteaseAccountsAccount)
        if saved,
           Self.activeID(platform: "netease") == String(userID) {
            Self.setActiveID(list.first?.id, platform: "netease")
        }
        syncPublished()
        return saved
    }

    /// The raw cookie for `QQMusicClient` only. Read fresh from the
    /// Keychain so it is never kept in a published property.
    nonisolated var qqCookie: String? {
        Self.storedQQCookie
    }

    /// Static Keychain read for non-isolated callers (QQMusicClient),
    /// which cannot touch the MainActor-isolated `shared`.
    nonisolated static var storedQQCookie: String? {
        activeAccount(qqAccounts(), platform: "qqmusic")?.cookie
    }

    nonisolated static var storedQQUin: String? {
        storedQQCookie.flatMap(parseUin)
    }

    /// Cookie for one specific slot, so a queued report can
    /// still speak for the account that earned it after the
    /// user switches to another account. Nil when the slot
    /// is gone (deleted) or its cookie does not belong to it.
    nonisolated static func qqCookie(
        accountID: String
    ) -> String? {
        guard let slot = qqAccounts().first(
            where: { $0.id == accountID }),
              parseUin(slot.cookie) == accountID
        else { return nil }
        return slot.cookie
    }

    nonisolated static func qishuiCookie(
        accountID: String
    ) -> String? {
        guard let slot = qishuiAccounts().first(
            where: { $0.id == accountID })
        else { return nil }
        let fields = cookieFields(slot.cookie)
        if fields["uid_tt"] != nil || fields["uid_tt_ss"] != nil,
           qishuiAccountID(slot.cookie) != accountID {
            return nil
        }
        return slot.cookie
    }

    enum AccountError: LocalizedError {
        case invalidCookie
        case keychainFailed

        var errorDescription: String? {
            switch self {
            case .invalidCookie:
                return String(localized: "登录态不完整，请重新扫码登录")
            case .keychainFailed:
                return String(localized: "无法保存到钥匙串")
            }
        }
    }

    /// Saves the cookie assembled by the QQ QR login flow.
    func saveQQCookie(_ raw: String) throws {
        let cookie = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isPlausibleQQCookie(cookie) else {
            throw AccountError.invalidCookie
        }
        guard let uin = Self.parseUin(cookie) else {
            throw AccountError.invalidCookie
        }
        guard Self.upsert(
            id: uin,
            cookie: cookie, key: Self.qqAccountsAccount,
            accounts: Self.qqAccounts(), platform: "qqmusic")
        else { throw AccountError.keychainFailed }
        syncPublished()
        RunLogStore.shared.log("QQ音乐账号已扫码登录", category: "qqmusic")
    }

    @discardableResult
    func clearQQCookie() -> Bool {
        if let id = Self.activeQQAccountID {
            guard removeQQAccount(id: id) else { return false }
        }
        RunLogStore.shared.log("QQ音乐账号已退出", category: "qqmusic")
        return true
    }

    /// A usable QQ web cookie carries the account id plus a session key.
    nonisolated static func isPlausibleQQCookie(_ cookie: String) -> Bool {
        let fields = cookieFields(cookie)
        guard fields["uin"] != nil else { return false }
        return fields["qm_keyst"] != nil || fields["qqmusic_key"] != nil
            || fields["p_skey"] != nil
    }

    nonisolated static func parseUin(_ cookie: String) -> String? {
        guard var uin = cookieFields(cookie)["uin"] else { return nil }
        uin = uin.trimmingCharacters(in: .whitespaces)
        if uin.hasPrefix("o") { uin.removeFirst() }
        // Strict: the whole value must be digits. Extracting
        // digits from an encrypted/alphanumeric uin invents
        // an identity that belongs to nobody.
        guard !uin.isEmpty, uin.allSatisfy(\.isNumber),
              uin.contains(where: { $0 != "0" }) else { return nil }
        let trimmed = uin.drop(while: { $0 == "0" })
        return String(trimmed)
    }

    nonisolated static func cookieFields(_ cookie: String) -> [String: String] {
        var fields: [String: String] = [:]
        for pair in cookie.split(separator: ";") {
            let parts = pair.split(separator: "=", maxSplits: 1)
            guard parts.count == 2 else { continue }
            let key = parts[0].trimmingCharacters(in: .whitespaces)
            let value = parts[1].trimmingCharacters(in: .whitespaces)
            if !key.isEmpty, !value.isEmpty { fields[key] = value }
        }
        return fields
    }


    // MARK: - 汽水音乐 (web sign-in session)

    nonisolated static var storedQishuiCookie: String? {
        activeAccount(qishuiAccounts(), platform: "qishui")?.cookie
    }

    /// Saves the session cookie captured from the 汽水 web sign-in.
    /// For now this only preserves the login state; scene playlists
    /// still come from the existing NetEase/QQ shelves.
    func saveQishuiCookie(_ raw: String) throws {
        let cookie = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isPlausibleQishuiCookie(cookie) else {
            throw AccountError.invalidCookie
        }
        guard Self.upsert(
            id: Self.qishuiAccountID(cookie),
            cookie: cookie, key: Self.qishuiAccountsAccount,
            accounts: Self.qishuiAccounts(), platform: "qishui")
        else { throw AccountError.keychainFailed }
        syncPublished()
        RunLogStore.shared.log("汽水音乐账号已登录", category: "qishui")
    }

    /// Merges refreshed Set-Cookie fields into the stored session
    /// (names only are ever logged). Keeps the long-lived refresh
    /// cookies (sid_guard / sessionid_ss / uid_tt ...) the Luna
    /// web client rotates, instead of freezing the login-day set.
    nonisolated static func mergedQishuiCookie(
        existing: String, refreshed: [String: String]
    ) -> String {
        var fields = cookieFields(existing)
        for (key, value) in refreshed where !value.isEmpty {
            fields[key] = value
        }
        return fields.keys.sorted()
            .map { "\($0)=\(fields[$0] ?? "")" }
            .joined(separator: "; ")
    }

    /// Merges refreshed fields into the slot they were
    /// fetched for. `expectedAccountID` is the snapshot taken
    /// before the network round-trip: if the user switched
    /// accounts meanwhile, the refresh is dropped instead of
    /// landing in (and re-activating) the wrong slot. A
    /// refresh that changes uid_tt is a different identity
    /// and is likewise refused.
    nonisolated static func updateQishuiCookie(
        refreshed: [String: String],
        expectedAccountID: String? = nil
    ) {
        mutationLock.lock(); defer { mutationLock.unlock() }
        // Target the slot the refresh was fetched for, even
        // if another account is active now; writing it
        // directly never flips the active id.
        guard !refreshed.isEmpty,
              let targetID = expectedAccountID
                  ?? activeAccount(qishuiAccounts(),
                                   platform: "qishui")?.id,
              let active = qishuiAccounts().first(
                  where: { $0.id == targetID })
        else { return }
        let existingFields = cookieFields(active.cookie)
        for key in ["uid_tt", "uid_tt_ss", "luna_user_id"] {
            if let old = existingFields[key],
               let new = refreshed[key], old != new {
                return
            }
        }
        let merged = mergedQishuiCookie(existing: active.cookie,
                                        refreshed: refreshed)
        guard isPlausibleQishuiCookie(merged) else { return }
        // Write the slot directly: upsert would also flip the
        // active id, which a background refresh must not do.
        // A slot created before uid_tt was known carries a
        // hash id; once a refresh reveals the real uid the
        // slot id migrates to it (collapsing any duplicate),
        // so slot id and cookie identity never drift apart.
        var list = qishuiAccounts()
        guard let index = list.firstIndex(
            where: { $0.id == active.id }) else { return }
        let identity = qishuiAccountID(merged)
        let mergedFields = cookieFields(merged)
        let identityKnown = mergedFields["uid_tt"] != nil
            || mergedFields["uid_tt_ss"] != nil
        if identityKnown, identity != active.id {
            list.removeAll { $0.id == identity }
            guard let moved = list.firstIndex(
                where: { $0.id == active.id }) else { return }
            list[moved] = SavedAccount(id: identity,
                                       cookie: merged)
            if saveAccounts(list, key: qishuiAccountsAccount),
               activeID(platform: "qishui") == active.id {
                setActiveID(identity, platform: "qishui")
            }
            return
        }
        list[index].cookie = merged
        _ = saveAccounts(list, key: qishuiAccountsAccount)
    }

    @discardableResult
    func clearQishuiCookie() -> Bool {
        if let id = Self.activeQishuiAccountID {
            guard removeQishuiAccount(id: id) else { return false }
        }
        RunLogStore.shared.log("汽水音乐账号已退出", category: "qishui")
        return true
    }

    /// A signed-in Douyin/汽水 web session carries a session id cookie.
    nonisolated static func isPlausibleQishuiCookie(
        _ cookie: String
    ) -> Bool {
        let fields = cookieFields(cookie)
        return fields["sessionid"] != nil || fields["sessionid_ss"] != nil
            || fields["sid_tt"] != nil
            || fields["luna_access_code"] != nil
    }

    /// Filters web-view cookies down to the Douyin/汽水 session set and
    /// assembles a Cookie header. Pure so tests can pin the domains.
    nonisolated static func qishuiCookieHeader(
        from cookies: [(name: String, value: String, domain: String)]
    ) -> String {
        let domains = ["douyin.com", "iesdouyin.com", "snssdk.com", "qishui.com"]
        var fields: [String: String] = [:]
        for cookie in cookies.sorted(by: { $0.domain.count < $1.domain.count })
        where !cookie.value.isEmpty
            && !cookie.name.hasPrefix("luna_")
            && domains.contains(where: {
                domainMatches(host: cookie.domain, domain: $0)
            }) {
            fields[cookie.name] = cookie.value
        }
        return fields.keys.sorted()
            .map { "\($0)=\(fields[$0] ?? "")" }
            .joined(separator: "; ")
    }

    // MARK: - Host / cookie hygiene

    /// Exact-or-subdomain match: `evildouyin.com` and
    /// `douyin.com.evil.com` never match `douyin.com`
    /// (a bare hasSuffix check let both through).
    nonisolated static func domainMatches(
        host: String, domain: String
    ) -> Bool {
        var host = host.lowercased()
            .trimmingCharacters(in: .whitespaces)
        if host.hasPrefix(".") { host.removeFirst() }
        var domain = domain.lowercased()
            .trimmingCharacters(in: .whitespaces)
        if domain.hasPrefix(".") { domain.removeFirst() }
        if domain.hasSuffix(".") { domain.removeLast() }
        // Reject public suffixes / malformed domains:
        // Domain=com, Domain=.com.cn, ports, userinfo,
        // empty labels must never scope a cookie.
        let labels = domain.split(separator: ".",
                                  omittingEmptySubsequences: false)
        guard labels.count >= 2,
              labels.allSatisfy({ !$0.isEmpty }),
              !domain.contains(":"), !domain.contains("@"),
              !domain.contains("/"), !domain.contains(" "),
              !["com.cn", "net.cn", "org.cn", "gov.cn",
                "co.jp", "co.uk", "com.hk", "com.tw",
                "com.au", "co.kr"].contains(domain),
              !host.isEmpty, !host.contains(":"),
              !host.contains("@")
        else { return false }
        return host == domain || host.hasSuffix("." + domain)
    }

    nonisolated static func isTrustedSodaURL(_ url: URL) -> Bool {
        guard url.scheme == "https", let host = url.host
        else { return false }
        return ["qishui.com", "douyin.com", "iesdouyin.com",
                "snssdk.com"].contains {
            domainMatches(host: host, domain: $0)
        }
    }

    nonisolated static func isTrustedQQURL(_ url: URL) -> Bool {
        guard url.scheme == "https", let host = url.host
        else { return false }
        return domainMatches(host: host, domain: "qq.com")
            || domainMatches(host: host, domain: "weixin.qq.com")
    }

    /// Outbound 汽水 session header: luna_* car-credential
    /// fields (incl. the guard private key) are local-only
    /// signing material and never ride a Cookie header.
    nonisolated static func sodaSessionCookieHeader(
        _ cookie: String
    ) -> String? {
        let session = cookieFields(cookie)
            .filter { !$0.key.hasPrefix("luna_") }
        guard !session.isEmpty else { return nil }
        return session.keys.sorted()
            .map { "\($0)=\(session[$0] ?? "")" }
            .joined(separator: "; ")
    }

    /// A URLSession that can neither read nor plant cookies
    /// in the shared jar; callers attach the stored session
    /// explicitly, only to allowlisted hosts.
    nonisolated static func cookieFreeSession() -> URLSession {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        return URLSession(configuration: config,
                          delegate: CredentialRedirectGuard(),
                          delegateQueue: nil)
    }

    // MARK: - Keychain (generic password, this-device only)

    private nonisolated static func keychainRead(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    private nonisolated static func keychainWrite(_ value: String,
                                                  account: String) -> Bool {
        // Update in place first: delete-then-add lost the
        // whole platform slot list whenever the add failed
        // after the delete had already landed.
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let update: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String:
                kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemUpdate(
            identity as CFDictionary, update as CFDictionary)
        if status == errSecSuccess { return true }
        guard status == errSecItemNotFound else { return false }
        var query = identity
        query[kSecAttrAccessible as String] =
            kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        query[kSecValueData as String] = Data(value.utf8)
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    private nonisolated static func keychainDelete(account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
    }
}


/// Strips credential headers when a redirect crosses to a
/// different host, so a 302 off an allowlisted API host
/// cannot carry the session cookie / access token to an
/// arbitrary server. Same-host redirects keep headers.
private final class CredentialRedirectGuard: NSObject,
    URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        var request = request
        let fromHost = response.url?.host?.lowercased()
        let toHost = request.url?.host?.lowercased()
        let downgrade = response.url?.scheme?.lowercased()
                == "https"
            && request.url?.scheme?.lowercased() != "https"
        let portChange = (response.url?.port ?? 443)
            != (request.url?.port ?? 443)
        if fromHost != toHost || downgrade || portChange {
            for header in ["Cookie", "access-token",
                           "Authorization"] {
                request.setValue(nil, forHTTPHeaderField: header)
            }
        }
        completionHandler(request)
    }
}

/// Secondary credentials (vkey cache, report outboxes,
/// session uid/sid, device ids) in Keychain, migrating
/// any plaintext UserDefaults copy on first read and
/// deleting the plaintext afterwards.
enum SecureSecondaryStore {
    private static let service = "im.missuo.Kite.secondary"

    static func string(forKey key: String) -> String? {
        if let value = read(account: key) { return value }
        if let legacy = UserDefaults.standard.string(forKey: key),
           !legacy.isEmpty {
            if write(legacy, account: key) {
                UserDefaults.standard.removeObject(forKey: key)
            }
            return legacy
        }
        return nil
    }

    @discardableResult
    static func setString(_ value: String?, forKey key: String) -> Bool {
        UserDefaults.standard.removeObject(forKey: key)
        guard let value, !value.isEmpty else {
            delete(account: key)
            return true
        }
        return write(value, account: key)
    }

    static func data(forKey key: String) -> Data? {
        if let raw = read(account: key) {
            return Data(base64Encoded: raw)
        }
        if let legacy = UserDefaults.standard.data(forKey: key) {
            if write(legacy.base64EncodedString(), account: key) {
                UserDefaults.standard.removeObject(forKey: key)
            }
            return legacy
        }
        return nil
    }

    @discardableResult
    static func setData(_ value: Data?, forKey key: String) -> Bool {
        UserDefaults.standard.removeObject(forKey: key)
        guard let value else {
            delete(account: key)
            return true
        }
        return write(value.base64EncodedString(), account: key)
    }

    private static func read(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(
                query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func write(_ value: String,
                              account: String) -> Bool {
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let update: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String:
                kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemUpdate(
            identity as CFDictionary, update as CFDictionary)
        if status == errSecSuccess { return true }
        guard status == errSecItemNotFound else { return false }
        var query = identity
        query[kSecAttrAccessible as String] =
            kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        query[kSecValueData as String] = Data(value.utf8)
        return SecItemAdd(query as CFDictionary, nil)
            == errSecSuccess
    }

    private static func delete(account: String) {
        SecItemDelete([
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ] as CFDictionary)
    }
}
