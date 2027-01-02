import Foundation
#if os(iOS)
import WebKit

/// Hidden-WKWebView JS channel for Soda endpoints that answer the
/// native client with an empty body (`track_v2` playback,
/// `pc/me` → `pc/user/playlist` sync).
///
/// Feasibility notes (probed 2026-12-24, unauthenticated):
/// - The official qishui.douyin.com page is a download landing
///   page; its bundle loads no BDMS/a_bogus signing component and
///   makes no api.qishui.com calls, so there is no official JS
///   signer to borrow.
/// - api.qishui.com sends no Access-Control-Allow-Origin for the
///   qishui.douyin.com origin (preflight 403), so cross-origin
///   fetch from the official page is CORS-blocked.
/// - What remains possible: a same-origin page on
///   api.qishui.com itself (loadHTMLString with that base URL),
///   stored login cookies injected into the web view's cookie
///   store, and fetch(credentials:"include"). That reproduces a
///   browser TLS/cookie environment but still produces no
///   a_bogus signature — if the empty body is purely signature
///   gating, this channel will also come back empty and callers
///   fall back to the native request and explicit errors.
///
/// Session hygiene: the cached web view is bound to one account
/// id. Switching or signing out clears every cookie and all
/// website data before the next fetch, so a stale session can
/// never answer for the new (or no) account; luna_* car
/// credential fields are never injected.
@MainActor
enum SodaWebBridge {
    enum BridgeError: Error {
        case empty
        case timeout
        case script(String)
        case httpStatus(Int)
        case untrustedURL
        case signedOut
        case accountChanged
    }

    private static var webView: WKWebView?
    private static var loaded = false
    /// Account whose session is currently injected, if any.
    private static var injectedAccountID: String?

    /// Drops the injected session and all website data.
    /// Called on sign-out / account removal, and internally
    /// whenever the active account no longer matches the
    /// injected one.
    static func clearSession() async {
        injectedAccountID = nil
        guard let webView else { return }
        webView.stopLoading()
        let store = webView.configuration.websiteDataStore
        let cookies = await store.httpCookieStore.allCookies()
        for cookie in cookies {
            await store.httpCookieStore.delete(cookie)
        }
        await store.removeData(
            ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(),
            modifiedSince: .distantPast)
        // Reload the blank same-origin page so no page state
        // from the old session survives either.
        webView.loadHTMLString(
            "<!doctype html><html><body></body></html>",
            baseURL: URL(string: "https://api.qishui.com/"))
        try? await Task.sleep(for: .milliseconds(300))
    }

    /// GET `url` through the hidden web view; returns body data.
    /// Throws on empty body / non-2xx / timeout / JS failure /
    /// untrusted host / signed-out so callers can degrade to
    /// the native request instead of trusting an error page.
    static func fetch(_ url: URL) async throws -> Data {
        guard PlatformAccountStore.isTrustedSodaURL(url) else {
            throw BridgeError.untrustedURL
        }
        guard let accountID =
                PlatformAccountStore.activeQishuiAccountID,
              let cookie = PlatformAccountStore.storedQishuiCookie,
              PlatformAccountStore.qishuiAccountID(cookie)
                  == accountID
                  || PlatformAccountStore.cookieFields(cookie)["uid_tt"]
                      == nil
        else {
            // Signed out (or slot/cookie mismatch): purge any
            // residue instead of fetching as the old identity.
            await clearSession()
            throw BridgeError.signedOut
        }
        let view = try await readyWebView()
        if injectedAccountID != accountID {
            await clearSession()
            await injectCookies(cookie,
                                into: view.configuration
                                    .websiteDataStore)
            injectedAccountID = accountID
        }
        let script = """
        const response = await fetch(url, {credentials: "include", \
        headers: {"Accept": "application/json"}});
        const text = await response.text();
        return JSON.stringify({status: response.status, body: text});
        """
        let result: Any?
        do {
            result = try await withThrowingTaskGroup(of: Any?.self) { group in
                group.addTask { @MainActor in
                    try await view.callAsyncJavaScript(
                        script, arguments: ["url": url.absoluteString],
                        in: nil, contentWorld: .page)
                }
                group.addTask {
                    try await Task.sleep(for: .seconds(12))
                    throw BridgeError.timeout
                }
                defer { group.cancelAll() }
                return try await group.next() ?? nil
            }
        } catch let error as BridgeError {
            throw error
        } catch {
            throw BridgeError.script(error.localizedDescription)
        }
        // The account switched while the fetch was in flight:
        // this body belongs to the old session, not the new
        // account the caller now speaks for.
        guard PlatformAccountStore.activeQishuiAccountID
                == accountID else {
            throw BridgeError.accountChanged
        }
        guard let json = result as? String,
              let data = json.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data)
                as? [String: Any],
              let status = (object["status"] as? NSNumber)?.intValue
        else {
            throw BridgeError.empty
        }
        guard (200..<300).contains(status) else {
            throw BridgeError.httpStatus(status)
        }
        guard let body = object["body"] as? String, !body.isEmpty,
              let bodyData = body.data(using: .utf8) else {
            throw BridgeError.empty
        }
        return bodyData
    }

    private static func readyWebView() async throws -> WKWebView {
        if let webView, loaded { return webView }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        let view = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1),
                             configuration: configuration)
        view.customUserAgent =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0 Safari/537.36"
        // Same-origin blank page on the API host: fetch then needs
        // no CORS grant and carries the injected cookies.
        // Cookies are injected by fetch() after the account
        // check, never here.
        view.loadHTMLString("<!doctype html><html><body></body></html>",
                            baseURL: URL(string: "https://api.qishui.com/"))
        // Give the blank page a moment to commit; callAsyncJavaScript
        // against an uncommitted page throws and callers degrade.
        try? await Task.sleep(for: .milliseconds(600))
        webView = view
        loaded = true
        return view
    }

    private static func injectCookies(_ header: String,
                                      into store: WKWebsiteDataStore) async {
        for (name, value) in PlatformAccountStore.cookieFields(header)
        where !name.hasPrefix("luna_") {
            for domain in [".qishui.com", ".douyin.com"] {
                if let cookie = HTTPCookie(properties: [
                    .name: name, .value: value, .domain: domain,
                    .path: "/", .secure: "TRUE",
                ]) {
                    await store.httpCookieStore.setCookie(cookie)
                }
            }
        }
    }
}
#endif
