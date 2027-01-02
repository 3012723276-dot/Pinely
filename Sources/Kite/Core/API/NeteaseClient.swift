import Foundation
import CryptoKit
import os.log
import Security

enum NeteaseAPIError: LocalizedError {
    case http(Int)
    case business(code: Int, message: String?)
    case needLogin
    case decoding(String)

    var errorDescription: String? {
        switch self {
        case .http(let status): return String(localized: "网络错误 (\(status))")
        case .business(let code, let message): return message ?? String(localized: "接口错误 (\(code))")
        case .needLogin: return String(localized: "需要登录")
        case .decoding: return String(localized: "数据加载失败，请稍后重试")
        }
    }
}

/// Transport layer for NetEase Cloud Music. Owns the cookie jar and performs
/// weapi / eapi encrypted requests.
final class NeteaseClient: @unchecked Sendable {
    static let shared: NeteaseClient = {
        #if DEBUG
        if KitePaths.isOfflineUITest {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.protocolClasses = [OfflineUITestProtocol.self]
            return NeteaseClient(configuration: configuration)
        }
        #endif
        return NeteaseClient()
    }()

    private static let log = Logger(subsystem: "im.missuo.Kite", category: "api")
    private static let userAgent =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

    private let session: URLSession
    private let cookieLock = NSLock()
    // Serialize mutations and disk snapshots without blocking cookie readers.
    private let cookieWriteLock = NSLock()
    private var cookies: [String: String] = [:]
    private static let bindingKey = "__Kite_session_binding"
    private var sessionBinding: String?
    private var authEpoch: UInt64 = 0
    private let cookieFileURL: URL?
    /// Keychain account for the auth cookies (MUSIC_U/__csrf
    /// + session binding). Derived from the cookie directory
    /// so isolated clients (tests, import candidates with
    /// persistence) never share one slot.
    private let keychainAccount: String?

    init(cookieDirectory: URL? = nil, configuration: URLSessionConfiguration? = nil, persistsCookies: Bool = true) {
        let config = configuration ?? URLSessionConfiguration.default
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        config.timeoutIntervalForRequest = 15
        session = URLSession(configuration: config)

        guard persistsCookies else {
            cookieFileURL = nil
            keychainAccount = nil
            return
        }

        let support = cookieDirectory ?? KitePaths.applicationSupport
        try? FileManager.default.createDirectory(at: support, withIntermediateDirectories: true)
        let url = support.appendingPathComponent("cookies.json")
        cookieFileURL = url
        keychainAccount = "netease-auth-"
            + String(Self.fingerprint(support.path).prefix(16))
        var stored: [String: String] = [:]
        if let data = try? Data(contentsOf: url),
           let decoded = try? JSONDecoder().decode(
               [String: String].self, from: data) {
            stored = decoded
        }
        // Auth material lives in the Keychain (this-device
        // only, never in a backup); cookies.json keeps only
        // non-auth cookies. A legacy file that still carries
        // MUSIC_U is migrated on first launch and rewritten
        // without it; if the Keychain write fails the file
        // is kept but excluded from backup and locked down.
        let legacyAuth = stored.filter {
            ["MUSIC_U", "__csrf", Self.bindingKey].contains($0.key)
        }
        var auth = Self.keychainRead(account: keychainAccount!)
            .flatMap { $0.data(using: .utf8) }
            .flatMap {
                try? JSONDecoder().decode(
                    [String: String].self, from: $0)
            } ?? [:]
        if auth["MUSIC_U"] == nil, legacyAuth["MUSIC_U"] != nil {
            auth = legacyAuth
            if Self.keychainWrite(auth, account: keychainAccount!) {
                stored = stored.filter {
                    !["MUSIC_U", "__csrf", Self.bindingKey]
                        .contains($0.key)
                }
                Self.writeCookieFile(stored, to: url)
            } else {
                Self.excludeFromBackup(url)
            }
        } else if !legacyAuth.isEmpty {
            // Keychain already authoritative: scrub the
            // plaintext copy a legacy build left behind.
            stored = stored.filter {
                !["MUSIC_U", "__csrf", Self.bindingKey]
                    .contains($0.key)
            }
            Self.writeCookieFile(stored, to: url)
        }
        cookies = stored
        for (key, value) in auth where key != Self.bindingKey {
            cookies[key] = value
        }
        let savedBinding = auth[Self.bindingKey]
        sessionBinding = cookies["MUSIC_U"].map {
            savedBinding ?? Self.fingerprint($0)
        }
    }

    // MARK: - Cookies

    var isLoggedIn: Bool { cookie(named: "MUSIC_U") != nil }

    /// Identifies the login across token renewals; a new sign-in gets a new binding.
    var authenticationFingerprint: String? {
        cookieLock.lock(); defer { cookieLock.unlock() }
        return sessionBinding
    }

    private static func fingerprint(_ token: String) -> String {
        SHA256.hash(data: Data(token.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private var authenticationState: (epoch: UInt64, binding: String?) {
        cookieLock.lock(); defer { cookieLock.unlock() }
        return (authEpoch, sessionBinding)
    }

    private func isCurrent(_ authentication: (epoch: UInt64, binding: String?)) -> Bool {
        cookieLock.lock(); defer { cookieLock.unlock() }
        return authentication.epoch == authEpoch || (authentication.binding != nil && authentication.binding == sessionBinding)
    }

    func authenticationCookies() -> [String: String] {
        cookieLock.lock(); defer { cookieLock.unlock() }
        return cookies.filter { ["MUSIC_U", "__csrf"].contains($0.key) }
    }

    func cookie(named name: String) -> String? {
        cookieLock.lock(); defer { cookieLock.unlock() }
        return cookies[name]
    }

    @discardableResult
    func setCookies(_ new: [String: String], expectedEpoch: UInt64? = nil, preservingSession: Bool = false) -> Bool {
        cookieWriteLock.lock(); defer { cookieWriteLock.unlock() }
        cookieLock.lock()
        if let expectedEpoch, expectedEpoch != authEpoch { cookieLock.unlock(); return false }
        if let token = new["MUSIC_U"], token != cookies["MUSIC_U"] {
            authEpoch += 1
            if !preservingSession || sessionBinding == nil { sessionBinding = Self.fingerprint(token) }
            if new["__csrf"] == nil {
                cookies.removeValue(forKey: "__csrf")
            }
        }
        for (k, v) in new where k != Self.bindingKey { cookies[k] = v }
        var snapshot = cookies
        snapshot[Self.bindingKey] = sessionBinding
        cookieLock.unlock()
        return persist(snapshot)
    }

    /// Commit a verified sign-in durably before changing the live cookie jar.
    /// Disk failures leave the current authentication untouched.
    func replaceAuthentication(with authentication: [String: String]) throws {
        guard let token = authentication["MUSIC_U"], !token.isEmpty else { throw NeteaseAPIError.needLogin }
        cookieWriteLock.lock(); defer { cookieWriteLock.unlock() }
        cookieLock.lock()
        var snapshot = cookies
        cookieLock.unlock()
        snapshot.removeValue(forKey: "MUSIC_U")
        snapshot.removeValue(forKey: "__csrf")
        snapshot.merge(authentication.filter { ["MUSIC_U", "__csrf"].contains($0.key) }) { _, new in new }
        try commitAuthentication(snapshot, binding: Self.fingerprint(token))
    }

    /// The caller holds cookieWriteLock so a failed disk write cannot leave the
    /// persisted and live authentication states disagreeing.
    private func commitAuthentication(_ snapshot: [String: String], binding: String?) throws {
        if let cookieFileURL, let keychainAccount {
            // Non-auth file first: if that write fails, the
            // Keychain (and the live login) stay untouched.
            let plain = snapshot.filter {
                !["MUSIC_U", "__csrf", Self.bindingKey]
                    .contains($0.key)
            }
            try JSONEncoder().encode(plain).write(
                to: cookieFileURL, options: .atomic)
            Self.excludeFromBackup(cookieFileURL)
            var auth = snapshot.filter {
                ["MUSIC_U", "__csrf"].contains($0.key)
            }
            auth[Self.bindingKey] = binding
            guard Self.keychainWrite(auth, account: keychainAccount)
            else { throw NeteaseAPIError.needLogin }
        }
        cookieLock.lock()
        cookies = snapshot
        sessionBinding = binding
        authEpoch += 1
        cookieLock.unlock()
    }

    /// Ingests a `;;`-joined raw cookie string as returned by the QR login check.
    func ingestCookieString(_ raw: String) {
        var parsed: [String: String] = [:]
        for cookie in raw.components(separatedBy: ";;") {
            guard let pair = cookie.components(separatedBy: ";").first,
                  let eq = pair.firstIndex(of: "=") else { continue }
            let name = pair[..<eq].trimmingCharacters(in: .whitespaces)
            let value = String(pair[pair.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            guard !name.isEmpty, !value.isEmpty else { continue }
            parsed[name] = value
        }
        setCookies(parsed)
    }

    func clearAuthCookies() throws {
        cookieWriteLock.lock(); defer { cookieWriteLock.unlock() }
        cookieLock.lock()
        var snapshot = cookies
        cookieLock.unlock()
        snapshot.removeValue(forKey: "MUSIC_U")
        snapshot.removeValue(forKey: "__csrf")
        try commitAuthentication(snapshot, binding: nil)
    }

    @discardableResult
    private func persist(_ snapshot: [String: String]) -> Bool {
        guard let cookieFileURL, let keychainAccount else {
            return true
        }
        let plain = snapshot.filter {
            !["MUSIC_U", "__csrf", Self.bindingKey].contains($0.key)
        }
        if let data = try? JSONEncoder().encode(plain) {
            try? data.write(to: cookieFileURL, options: .atomic)
            Self.excludeFromBackup(cookieFileURL)
        }
        var auth = snapshot.filter {
            ["MUSIC_U", "__csrf"].contains($0.key)
        }
        auth[Self.bindingKey] = snapshot[Self.bindingKey]
        let ok = Self.keychainWrite(auth, account: keychainAccount)
        if !ok {
            Task { @MainActor in
                RunLogStore.shared.log(
                    "网易云登录态写入钥匙串失败",
                    level: .warning, category: "account")
            }
        }
        return ok
    }

    private static func writeCookieFile(
        _ cookies: [String: String], to url: URL
    ) {
        if let data = try? JSONEncoder().encode(cookies) {
            try? data.write(to: url, options: .atomic)
            excludeFromBackup(url)
        }
    }

    private static func excludeFromBackup(_ url: URL) {
        var url = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
        try? FileManager.default.setAttributes(
            [.posixPermissions: 0o600], ofItemAtPath: url.path)
    }

    // MARK: - Keychain (auth cookies, this-device only)

    private static let keychainService =
        "im.missuo.Kite.netease-client"

    private static func keychainRead(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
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

    private static func keychainWrite(
        _ auth: [String: String], account: String
    ) -> Bool {
        guard let data = try? JSONEncoder().encode(auth) else {
            return false
        }
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: account,
        ]
        let update: [String: Any] = [
            kSecValueData as String: data,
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
        query[kSecValueData as String] = data
        return SecItemAdd(query as CFDictionary, nil)
            == errSecSuccess
    }

    private func cookieHeader(extra: [String: String], overrides: [String: String] = [:]) -> String {
        cookieLock.lock()
        var all = cookies
        cookieLock.unlock()
        for (k, v) in extra where all[k] == nil { all[k] = v }
        for (k, v) in overrides { all[k] = v }
        return all.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
    }

    private func absorbSetCookies(from response: HTTPURLResponse, url: URL, epoch: UInt64, preservingSession: Bool) -> Bool {
        guard let fields = response.allHeaderFields as? [String: String] else { return true }
        let parsed = HTTPCookie.cookies(withResponseHeaderFields: fields, for: url)
        guard !parsed.isEmpty else { return true }
        var new: [String: String] = [:]
        for c in parsed where !c.value.isEmpty && c.value != "\"\"" {
            new[c.name] = c.value
        }
        return setCookies(new, expectedEpoch: epoch, preservingSession: preservingSession)
    }

    // MARK: - Requests

    /// POST to `https://music.163.com/weapi<path>` with weapi encryption.
    func weapi(_ path: String, _ payload: [String: Any] = [:],
               cookieOverrides: [String: String] = [:], absorbResponseCookies: Bool = true) async throws -> Data {
        let authentication = authenticationState
        var body = payload
        let csrf = cookieOverrides["__csrf"] ?? cookie(named: "__csrf")
        body["csrf_token"] = csrf ?? ""
        let json = try JSONSerialization.data(withJSONObject: body)
        let form = NeteaseCrypto.weapi(payload: json)

        var components = URLComponents()
        components.scheme = "https"
        components.host = "music.163.com"
        let pathParts = path.split(separator: "?", maxSplits: 1)
        components.path = "/weapi" + String(pathParts.first ?? "")
        var queryItems: [URLQueryItem] = []
        if pathParts.count > 1 {
            queryItems = URLComponents(
                string: "?\(pathParts[1])")?.queryItems ?? []
        }
        if let csrf, !csrf.isEmpty {
            queryItems.append(URLQueryItem(
                name: "csrf_token", value: csrf))
        }
        components.queryItems = queryItems.isEmpty ? nil : queryItems
        guard let url = components.url else {
            throw URLError(.badURL)
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("https://music.163.com", forHTTPHeaderField: "Referer")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue(cookieHeader(extra: ["os": "pc", "appver": "3.1.17"], overrides: cookieOverrides),
                         forHTTPHeaderField: "Cookie")
        request.httpBody = Self.encodeForm(form)
        return try await perform(request, authentication: authentication, absorbResponseCookies: absorbResponseCookies)
    }

    /// POST to `https://interface.music.163.com/eapi<path>` with eapi encryption.
    /// The digest is computed over the corresponding `/api<path>` path.
    func eapi(_ path: String, _ payload: [String: Any] = [:],
              cookieOverrides: [String: String] = [:]) async throws -> Data {
        let authentication = authenticationState
        let apiPath = "/api" + path
        var body = payload
        var header: [String: String] = [
            "os": "pc",
            "appver": "3.1.17",
            "osver": "Version 14.0 (Build 23A344)",
            "deviceId": "Kite",
            "requestId": String(Int.random(in: 20_000_000...30_000_000)),
            "clientSign": "",
            "versioncode": "140",
            "buildver": String(Int(Date().timeIntervalSince1970)),
            "resolution": "1920x1080",
            "channel": "",
        ]
        if let musicU = cookie(named: "MUSIC_U") { header["MUSIC_U"] = musicU }
        if let csrf = cookie(named: "__csrf") { header["__csrf"] = csrf }
        body["header"] = header
        let json = try JSONSerialization.data(withJSONObject: body)
        let form = NeteaseCrypto.eapi(apiPath: apiPath, payload: json)

        let url = URL(string: "https://interface.music.163.com/eapi\(path)")!
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("https://music.163.com", forHTTPHeaderField: "Referer")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue(cookieHeader(extra: ["os": "pc", "appver": "3.1.17"], overrides: cookieOverrides),
                         forHTTPHeaderField: "Cookie")
        request.httpBody = Self.encodeForm(form)
        return try await perform(request, authentication: authentication)
    }

    private func perform(_ request: URLRequest, authentication: (epoch: UInt64, binding: String?), absorbResponseCookies: Bool = true) async throws -> Data {
        try Task.checkCancellation()
        // A request sent without a login carries no account's data, so a login
        // finishing while it is in flight does not make its answer stale.
        let anonymous = authentication.binding == nil
        guard anonymous || isCurrent(authentication) else { throw CancellationError() }
        let (data, response) = try await session.data(for: request)
        guard anonymous || isCurrent(authentication) else { throw CancellationError() }
        guard let http = response as? HTTPURLResponse else { throw NeteaseAPIError.http(-1) }
        let refreshSucceeded = request.url?.path == "/weapi/login/token/refresh"
            && (200..<300).contains(http.statusCode)
            && (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["code"] as? Int == 200
        if absorbResponseCookies,
           !absorbSetCookies(from: http, url: request.url!, epoch: authentication.epoch, preservingSession: refreshSucceeded) {
            // A reply from before a token renewal still belongs to this login,
            // but its older Set-Cookie must not roll back the renewed credentials.
            guard isCurrent(authentication) else { throw CancellationError() }
        }
        guard (200..<300).contains(http.statusCode) else {
            Self.log.error("HTTP \(http.statusCode) for \(request.url?.path ?? "?")")
            throw NeteaseAPIError.http(http.statusCode)
        }
        return data
    }

    /// Performs a request and decodes the response, surfacing business-level errors.
    func decoded<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let code = obj["code"] as? Int, code != 200 {
            if code == 301 { throw NeteaseAPIError.needLogin }
            let message = (obj["message"] as? String) ?? (obj["msg"] as? String)
            throw NeteaseAPIError.business(code: code, message: message)
        }
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch {
            Self.log.error("Decoding \(String(describing: T.self)) failed: \(error)")
            throw NeteaseAPIError.decoding(String(describing: error))
        }
    }

    private static func encodeForm(_ fields: [String: String]) -> Data {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        let encoded = fields.map { key, value in
            let v = value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
            return "\(key)=\(v)"
        }.joined(separator: "&")
        return Data(encoded.utf8)
    }
}

#if DEBUG
private final class OfflineUITestProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)) }
    override func stopLoading() {}
}
#endif
