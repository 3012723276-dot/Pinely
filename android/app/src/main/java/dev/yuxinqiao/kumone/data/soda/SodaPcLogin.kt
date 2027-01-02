package dev.yuxinqiao.kumone.data.soda

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.userFacingMessage
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/**
 * PC scan-login helper (data layer only; the Compose UI owns the WebView).
 *
 * The passport QR flow is bound to the official security SDK session
 * (sdk-glue + ttwid + bdms inside a browser): manual HTTP polling of
 * check_qrconnect answers error_code=7 after every scan, so — exactly
 * like iOS Beta31 — get_qrcode / check_qrconnect run from inside an
 * isolated WebView page that loads the official sdk-glue. Do NOT add a
 * native HTTP polling path; it is a proven dead end.
 *
 * Isolation on Android: CookieManager/WebStorage are process-global, so
 * before loading we clear all cookies, web storage and cache (the iOS
 * non-persistent data store analogue), and wipe again on detach so a
 * harvested session never lingers in the shared jar. A previous
 * account's session can therefore never be harvested as this login's
 * result. On confirmation the session cookies are harvested from
 * CookieManager and MUST contain sessionid/sessionid_ss, otherwise it
 * is an error, not a login.
 *
 * Fingerprint consistency (the Android-only 2046 suspect): the UA
 * string alone is NOT enough. A stock Android WebView still reports
 * `navigator.userAgentData` / Sec-CH-UA client hints as Android +
 * mobile, flatly contradicting the Windows Chrome UA — exactly the
 * kind of spoof tell bdms/passport risk scoring punishes, and a tell
 * iOS WKWebView (no UA-CH at all) never had. We therefore override the
 * UA metadata to Windows/desktop/x86 to match [SodaHttp.PC_USER_AGENT]
 * whenever the installed WebView supports it. Remaining tells we
 * cannot erase from inside a WebView (navigator.platform, touch,
 * WebGL renderer, screen) are why 2046 can still occur.
 *
 * error_code 2046 (extra security verification): the 2027-01-01
 * device log shows it at scan-poll stage with a full std_verify_*
 * biz_params set and NO verify URL, on a WebView whose UA-metadata
 * override is unsupported (Android client hints contradicting the
 * Windows UA — a plausible risk-score trigger, not proven sole
 * cause). The page therefore (a) shims JS-visible fingerprint
 * fields to Windows/desktop before sdk-glue loads, and (b) runs
 * the in-page verification flow: retain biz_params in-page, expand
 * via /passport/safe/pack_verify_ways_data/, render the official
 * ucWebSecondVerify component if the SDK exposes it, then resend
 * check_qrconnect with biz_params + isResend=true on the same
 * token. Device logs (2027-01-02) prove the component is NOT
 * exposed in this WebView, but pack_verify_ways_data DOES return
 * data.url / data.schema / data.verify_ticket — so when no
 * component exists, the pack url (or an https schema) is opened
 * as the official verification page in a second WebView sharing
 * the cookie jar, while this page keeps polling; the user tapping
 * 已完成验证 signals back in-page, and the next poll resends with
 * biz_params + verify_ticket + isResend=true on the same token.
 * Only with neither component nor usable url does it fall back to
 * onChallenge2046. Unverified on device; iOS still has no
 * challenge implementation.
 *
 * 2027-01-02 rework (behaviour reference: Antunes QishuiPassportWeb,
 * read-only, clean-room rewrite, no signer): the component was
 * never actually loaded before — decision.url is the official
 * verify JS bundle, not a page, and it needs React 17 UMD
 * (bundled MIT assets) plus a single options-object call with
 * verifyFinishCallback. The decision is resp+data merged and
 * unwrapped (verify_decision/...), pack_verify_ways_data is only
 * for verify_from=verify_center with the flattened decision as
 * the form, biz_params are parsed AFTER expansion, token/next
 * are omitted from the resend, isResend rides the query, polling
 * pauses while verification is open and the QR deadline extends.
 * Verify-host XHR/fetch (auth/verify zijieapi, verify.snssdk,
 * rmc/mssdk bytedance, bff-pc) is proxied natively because CORS
 * from the api.qishui.com origin blocks it in-page.
 */
interface SodaLoginCallback {
    /** QR content URL to render for the Soda app to scan. */
    fun onQr(url: String)

    /** Human status line, e.g. 已扫码，请在手机上确认. */
    fun onStatus(text: String, isError: Boolean)

    /** Harvested Cookie header containing sessionid/sessionid_ss. */
    fun onConfirmed(cookieHeader: String)

    fun onError(message: String)

    /**
     * error_code 2046 at [stage] （取码/扫码轮询）: passport wants extra
     * verification for this account/device/IP. The QR is dead; verify
     * in the Soda app if it prompts, then retry from a clean isolation
     * (the UI's retry also rotates the PC device).
     */
    fun onChallenge2046(
        stage: String,
        description: String?,
        verifyUrl: String?,
        shape: String?,
    ) {
        onError(SodaPcLoginHelper.challenge2046Message(stage))
    }

    /**
     * 2046 official verification page from pack_verify_ways_data
     * (component not exposed): UI shows [url] in a second WebView
     * sharing the cookie jar; the login page keeps polling and
     * resends with biz_params + verify_ticket once the UI signals
     * completion back into the login WebView.
     */
    fun onChallengeUrl(url: String) {
        onChallenge2046("扫码轮询", null, url, null)
    }

    /** In-page 2046 verification is rendering: UI must expand the
     * (normally 1dp hidden) login WebView so the user can complete
     * it. Polling continues in the same page/token. */
    fun onChallengeVisible() {}

    /** In-page verification finished/failed: UI must hide the
     * login WebView again (it otherwise stays opaque fullscreen
     * over the QR/status UI forever). */
    fun onChallengeHidden() {}

    /**
     * 2046 pack schema was an app deep link and native already
     * handed it to the official app ([opened] = intent accepted).
     * UI prompts the user to finish there and tap 已完成验证,
     * which signals the polling page to resend with the ticket.
     */
    fun onChallengeDeepLink(opened: Boolean) {
        onChallenge2046("扫码轮询", null, null, null)
    }
}

class SodaPcLoginHelper(private val http: SodaHttp) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bridge: Bridge? = null

    /**
     * Login-session generation. The UI recreates the WebView on every
     * refresh, and the old view's dispose can land AFTER the new view
     * has already started (Compose key swap) — the previous code let
     * that stale detach cancel the NEW bridge, and let a slow device
     * registration configure a destroyed view. Every start bumps the
     * generation; stale completions and stale detaches are no-ops.
     */
    private val generation = AtomicInteger(0)

    /** WebView owning the current generation, for detach identity. */
    @Volatile private var activeWebView: WebView? = null

    /**
     * Registers/reuses the PC device on a background thread, then
     * configures + loads [webView] on the main thread. Safe to call
     * from any thread. [resetPcDevice] is the explicit 2046 retry:
     * register a fresh PC device instead of reusing the persisted one
     * a challenge may be bound to.
     */
    fun start(
        webView: WebView,
        callback: SodaLoginCallback,
        resetPcDevice: Boolean = false,
    ) {
        val gen = generation.incrementAndGet()
        activeWebView = webView
        Thread {
            val device = try {
                http.pcDevice(forceNew = resetPcDevice)
            } catch (e: Exception) {
                mainHandler.post {
                    if (generation.get() == gen) {
                        callback.onError(
                            userFacingMessage(e, "汽水PC客户端设备注册失败，请重试"),
                        )
                    }
                }
                return@Thread
            }
            mainHandler.post {
                if (generation.get() == gen) {
                    configureAndLoad(webView, device, callback, gen)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Configures [webView] (Windows Chrome UA + matching UA client
     * hints, JS + DOM storage, third-party cookies for the SDK
     * session, no file/content access), wipes cookies/cache/storage,
     * then loads the SDK login page. Must be called on the main
     * thread. The page itself is invisible plumbing; the UI renders
     * the QR from [SodaLoginCallback.onQr] and may keep it hidden.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun configureAndLoad(
        webView: WebView,
        device: SodaSessionStore.PcDevice,
        callback: SodaLoginCallback,
    ) {
        val gen = generation.incrementAndGet()
        activeWebView = webView
        configureAndLoad(webView, device, callback, gen)
    }

    @SuppressLint("SetJavaScriptEnabled", "Deprecated")
    private fun configureAndLoad(
        webView: WebView,
        device: SodaSessionStore.PcDevice,
        callback: SodaLoginCallback,
        gen: Int,
    ) {
        // A new session supersedes any previous bridge, whichever
        // WebView it was attached to.
        bridge?.cancelled = true
        val nonce = java.util.UUID.randomUUID().toString()
        val newBridge = Bridge(webView, callback, nonce)
        bridge = newBridge
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            // IndexedDB/WebSQL for the SDK, like desktop Chrome and
            // WKWebView; wiped with the rest of the isolation below.
            databaseEnabled = true
            userAgentString = SodaHttp.PC_USER_AGENT
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            // The page only talks https to qishui/douyin hosts; deny
            // every local-file/content path outright.
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // No HTTP cache across (or within) logins: sdk-glue/bdms
            // are fetched fresh into the wiped isolation every time,
            // the closest analogue of iOS's non-persistent store.
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        applyWindowsUserAgentMetadata(webView)
        // The JS bridge must never be exposed to a navigated-to page:
        // this WebView only ever runs our loadDataWithBaseURL page
        // (QR get/poll + in-page verify component are XHR/iframe,
        // never top-level navigation). Block every main-frame
        // navigation away from it instead of letting the stock
        // client load arbitrary http/https/scheme targets with the
        // bridge and the shared cookie jar attached.
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest,
            ): Boolean {
                val target = request.url?.toString().orEmpty()
                if (target == "about:blank") return false
                RunLog.warn(
                    "qishui",
                    "汽水登录页拦截顶层跳转：" + verifyUrlForLog(target),
                )
                return true
            }

            // POST/redirect navigations bypass
            // shouldOverrideUrlLoading; the only main-frame page
            // allowed here is our own loadDataWithBaseURL page.
            override fun onPageStarted(
                view: WebView,
                pageUrl: String?,
                favicon: android.graphics.Bitmap?,
            ) {
                val target = pageUrl.orEmpty()
                if (target.isEmpty() || target == "about:blank" ||
                    target.startsWith(BASE_URL)
                ) {
                    return
                }
                RunLog.warn(
                    "qishui",
                    "汽水登录页拦截顶层跳转(pageStarted)：" +
                        verifyUrlForLog(target),
                )
                view.stopLoading()
            }

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                // React 17 UMD for the official ucWebSecondVerify
                // component (it externalises React); injected once
                // per login page from bundled MIT assets, never
                // fetched from a third-party CDN into this
                // cookie-bearing page.
                if (pageUrl != null && pageUrl.startsWith(BASE_URL) &&
                    generation.get() == gen && !newBridge.cancelled &&
                    !newBridge.reactInjected
                ) {
                    newBridge.reactInjected = true
                    injectReact(view)
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: android.webkit.SslErrorHandler,
                error: android.net.http.SslError,
            ) {
                handler.cancel()
            }
        }
        webView.addJavascriptInterface(newBridge, JS_INTERFACE_NAME)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        // Fresh jar per QR so a previous account's session can never
        // be harvested as this login's result. Load only after the
        // cookie wipe lands, and only if this session is still the
        // current one (a refresh may have superseded it meanwhile).
        wipeIsolation(webView) {
            if (generation.get() == gen && !newBridge.cancelled) {
                webView.loadDataWithBaseURL(
                    BASE_URL,
                    loginPageHtml(device, newBridge.nonce),
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        }
    }

    @Volatile private var reactAssetsCache: String? = null

    private fun injectReact(webView: WebView) {
        val js = reactAssetsCache ?: try {
            val assets = webView.context.assets
            val react = assets.open("qishui/react.production.min.js")
                .bufferedReader().use { it.readText() }
            val reactDom = assets.open(
                "qishui/react-dom.production.min.js",
            ).bufferedReader().use { it.readText() }
            (react + "\n" + reactDom +
                "\nwindow.__pinelyReactReady&&window.__pinelyReactReady();")
                .also { reactAssetsCache = it }
        } catch (e: Exception) {
            RunLog.warn("qishui", "汽水2046 React资产读取失败", e)
            return
        }
        runCatching { webView.evaluateJavascript(js, null) }
    }

    /**
     * Wipes the process-global WebView state (cookies, web storage,
     * cache, history, form data, SSL preferences), then runs
     * [onWiped] on the main thread once the cookie jar is empty.
     * Service-worker registrations/cache storage have no public
     * clear API; nothing in this flow registers one, and LOAD_NO_CACHE
     * plus the storage wipe cover the stores sdk-glue actually uses.
     */
    private fun wipeIsolation(webView: WebView, onWiped: () -> Unit) {
        try {
            webView.clearCache(true)
            webView.clearHistory()
            webView.clearFormData()
            webView.clearSslPreferences()
        } catch (_: Exception) {
            // WebView may already be destroyed by the UI layer.
        }
        try {
            WebStorage.getInstance().deleteAllData()
        } catch (_: Exception) {
            // Best-effort isolation; cookie wipe below is critical.
        }
        val cookieManager = CookieManager.getInstance()
        cookieManager.removeSessionCookies(null)
        cookieManager.removeAllCookies {
            cookieManager.flush()
            onWiped()
        }
    }

    /**
     * Stops the page, removes the JS bridge and wipes the isolation
     * so the harvested session does not linger in the shared cookie
     * jar. Call when leaving login UI. A detach for a superseded
     * WebView (refresh race) is a no-op and must not cancel or wipe
     * the current session.
     */
    fun detach(webView: WebView) {
        if (activeWebView !== webView) return
        activeWebView = null
        generation.incrementAndGet()
        bridge?.cancelled = true
        bridge = null
        try {
            webView.stopLoading()
            webView.removeJavascriptInterface(JS_INTERFACE_NAME)
        } catch (_: Exception) {
            // WebView may already be destroyed by the UI layer.
        }
        wipeIsolation(webView) {}
    }

    private inner class Bridge(
        private val webView: WebView,
        private val callback: SodaLoginCallback,
        /** Per-session bridge nonce, known only to our page script
         *  closure — component/sdk scripts calling the bridge
         *  directly cannot forge confirmed/proxy messages. */
        val nonce: String,
    ) {
        @Volatile var cancelled = false
        @Volatile var reactInjected = false
        @Volatile private var confirmed = false

        @JavascriptInterface
        fun postMessage(json: String) {
            if (cancelled) return
            // The bridge is reachable from every frame/script in
            // the login page (sdk-glue, verify component): cap the
            // payload and validate every field natively instead of
            // trusting page-side shapes.
            if (json.length > 64 * 1024) return
            val message = try {
                JSONObject(json)
            } catch (_: Exception) {
                return
            }
            if (message.optString("nonce") != nonce) {
                RunLog.warn("qishui", "汽水登录桥拒绝无nonce消息")
                return
            }
            when (message.optString("type")) {
                "qr" -> {
                    val url = message.optString("url")
                    // QR image URL is rendered by the UI: only
                    // Soda/Douyin https hosts, never an arbitrary
                    // page-chosen image/tracker URL.
                    if (dev.yuxinqiao.kumone.data.TrustedHosts
                            .isTrustedSodaUrl(url)
                    ) {
                        // Never log the URL: it carries the scan token.
                        RunLog.info("qishui", "汽水PC客户端二维码已生成（官方安全SDK会话）")
                        mainHandler.post { if (!cancelled) callback.onQr(url) }
                    }
                }
                "status" -> {
                    val text = message.optString("text").take(300)
                    val isError = message.optBoolean("isError", false)
                    mainHandler.post { if (!cancelled) callback.onStatus(text, isError) }
                }
                "confirmed" -> {
                    if (confirmed) return
                    confirmed = true
                    mainHandler.post { harvestCookies(attempt = 0) }
                }
                "challenge2046" -> {
                    val stage = message.optString("stage")
                        .take(40).ifEmpty { "扫码轮询" }
                    val description = message.optString("description")
                        .take(300).takeIf { it.isNotEmpty() }
                    val verifyUrl = message.optString("verifyUrl")
                        .takeIf { SodaPcLoginHelper.isAllowedVerifyUrl(it) }
                    // Response SHAPE only (key paths + types + verify
                    // ways, values stripped in-page): this is the
                    // evidence needed to pin the challenge contract
                    // next round if no verify URL was offered.
                    val shape = message.optString("shape")
                        .takeIf { it.isNotEmpty() }?.take(600)
                    // Stage + server description are the only evidence
                    // distinguishing 取码风控 from 扫码后账号风控 in a
                    // user-exported log; RunLog redacts token-shaped
                    // values before storing.
                    RunLog.warn(
                        "qishui",
                        "汽水PC客户端登录被要求额外安全验证（2046，阶段=$stage" +
                            (description?.let { "，服务端描述=$it" } ?: "") +
                            (verifyUrl?.let {
                                "，验证页=" + SodaPcLoginHelper.verifyUrlForLog(it)
                            } ?: "，响应无验证链接") +
                            (shape?.let { "，响应形状=$it" } ?: "") + "）",
                    )
                    mainHandler.post {
                        if (!cancelled) {
                            callback.onChallenge2046(
                                stage, description, verifyUrl, shape,
                            )
                        }
                    }
                }
                "challengeUrl" -> {
                    // Pack verify candidates, best first (specific
                    // verify fields before generic url, known hosts
                    // before deep links at the same rank). Native
                    // re-validates EVERY candidate (server-controlled
                    // URLs, never trust blindly) and falls through
                    // to the next one when a candidate is rejected
                    // or a deep link cannot be opened — previously
                    // the single picked URL being refused (unknown
                    // host https) or unopenable dead-ended 2046
                    // even when a usable deep link/page followed.
                    // Logs are scheme+host+redacted path only.
                    val candidates = mutableListOf<String>()
                    val urls = message.optJSONArray("urls")
                    if (urls != null) {
                        for (i in 0 until minOf(urls.length(), 8)) {
                            val u = urls.optString(i)
                            if (u.isNotEmpty() && u !in candidates) {
                                candidates += u
                            }
                        }
                    }
                    val single = message.optString("url")
                    if (single.isNotEmpty() && single !in candidates) {
                        candidates.add(0, single)
                    }
                    mainHandler.post {
                        if (cancelled) return@post
                        var handedOff = false
                        var sawDeepLink = false
                        for ((index, url) in candidates.withIndex()) {
                            if (SodaPcLoginHelper.isAllowedDeepLink(url)) {
                                sawDeepLink = true
                                val opened = SodaPcLoginHelper
                                    .openDeepLink(webView.context, url)
                                RunLog.info(
                                    "qishui",
                                    "汽水2046候选#${index + 1}官方App深链=" +
                                        SodaPcLoginHelper
                                            .verifyUrlForLog(url) +
                                        "，打开=" + opened,
                                )
                                if (opened) {
                                    callback.onChallengeDeepLink(true)
                                    handedOff = true
                                    break
                                }
                                // App missing/refused: fall through
                                // to the next candidate instead of
                                // stranding the user on a dead link.
                            } else if (SodaPcLoginHelper
                                    .isAllowedVerifyUrl(url)
                            ) {
                                RunLog.info(
                                    "qishui",
                                    "汽水2046候选#${index + 1}官方验证页=" +
                                        SodaPcLoginHelper
                                            .verifyUrlForLog(url),
                                )
                                callback.onChallengeUrl(url)
                                handedOff = true
                                break
                            } else {
                                RunLog.warn(
                                    "qishui",
                                    "汽水2046候选#${index + 1}不在允许名单，" +
                                        "已拒绝并试下一个：" +
                                        SodaPcLoginHelper
                                            .verifyUrlForLog(url) +
                                        "，拒因=" +
                                        SodaPcLoginHelper
                                            .verifyRejectReason(url),
                                )
                            }
                        }
                        if (!handedOff && sawDeepLink) {
                            // Deep link(s) exist but none opened and
                            // no page candidate followed: keep the
                            // manual route (verify in the official
                            // app, tap 已完成验证, resend with this
                            // ticket) instead of resetting it away.
                            callback.onChallengeDeepLink(false)
                        } else if (!handedOff) {
                            // Nothing usable: reset the in-page
                            // state machine (urlOpen was set before
                            // posting) so the next 2046 poll re-packs
                            // with a FRESH ticket instead of waiting
                            // forever on a page that never opened.
                            // The JS side caps re-pack cycles.
                            runCatching {
                                webView.evaluateJavascript(
                                    "window.__pinelyVerifyReset && " +
                                        "window.__pinelyVerifyReset()",
                                    null,
                                )
                            }
                            callback.onChallenge2046(
                                "扫码轮询", null, null, null,
                            )
                        }
                    }
                }
                "challengeHidden" -> {
                    mainHandler.post { if (!cancelled) callback.onChallengeHidden() }
                }
                "challengeVisible" -> {
                    RunLog.info("qishui", "汽水2046验证组件已在登录页内显示，等待用户完成验证")
                    mainHandler.post { if (!cancelled) callback.onChallengeVisible() }
                }
                "verifyLog" -> {
                    // Native redaction: JS text may carry URLs with
                    // tickets; shape them and redact bare tokens.
                    val raw = message.optString("text").take(600)
                    val text = RunLog.redact(
                        Regex("https?://[^\\s\"'<>]+")
                            .replace(raw) { verifyUrlForLog(it.value) },
                    )
                    if (text.isNotEmpty()) RunLog.warn("qishui", text)
                }
                "error" -> {
                    val text = message.optString("text").take(300)
                        .ifEmpty { "汽水扫码登录失败，请刷新二维码重试" }
                    RunLog.warn("qishui", text)
                    mainHandler.post { if (!cancelled) callback.onError(text) }
                }
            }
        }

        /** X-Ss-Stub value for passport POST bodies (md5 upper hex). */
        @JavascriptInterface
        fun md5Upper(text: String, bridgeNonce: String): String = try {
            if (bridgeNonce != nonce) return ""
            if (text.length > 512 * 1024) return ""
            val digest = java.security.MessageDigest.getInstance("MD5")
                .digest(text.toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            ""
        }

        /**
         * Native proxy for the verify component's cross-origin
         * XHR/fetch. Exact https hosts only (the passport verify
         * backends CORS-block the api.qishui.com origin in-page);
         * cookies come from the shared jar (target host + api
         * host), Set-Cookie goes back to both, redirects are NOT
         * followed (a redirect must not carry the session to an
         * unlisted host), sizes are capped, and only host+status
         * are logged — never path/query/body.
         */
        @JavascriptInterface
        fun httpProxy(
            method: String,
            urlStr: String,
            headersJson: String,
            body: String,
            bridgeNonce: String,
        ): String {
            fun reply(status: Int, text: String, type: String = ""): String =
                JSONObject().put("status", status).put("text", text)
                    .put("contentType", type).toString()
            if (cancelled || bridgeNonce != nonce) return reply(403, "")
            val uri = runCatching { java.net.URI(urlStr) }.getOrNull()
                ?: return reply(403, "")
            val host = uri.host?.lowercase() ?: return reply(403, "")
            val path = (uri.path ?: "").lowercase()
            if (uri.scheme?.lowercase() != "https" ||
                uri.userInfo != null || host !in VERIFY_PROXY_HOSTS ||
                (uri.port != -1 && uri.port != 443) ||
                VERIFY_PROXY_PATH_PREFIXES.none { path.startsWith(it) }
            ) {
                RunLog.warn("qishui", "汽水2046代理拒绝 host=" + host)
                return reply(403, "")
            }
            val verb = method.uppercase().takeIf {
                it in setOf("GET", "POST", "PUT")
            } ?: return reply(403, "")
            if (body.length > 512 * 1024) return reply(413, "")
            var conn: java.net.HttpURLConnection? = null
            return try {
                conn = (java.net.URL(urlStr).openConnection()
                    as java.net.HttpURLConnection).apply {
                    requestMethod = verb
                    connectTimeout = 15000
                    readTimeout = 20000
                    instanceFollowRedirects = false
                    setRequestProperty(
                        "User-Agent", SodaHttp.PC_USER_AGENT,
                    )
                    // Cookie domain isolation: only cookies the jar
                    // itself scopes to THIS target host ride along.
                    // The old code also attached api.qishui.com's
                    // cookies to auth/verify hosts (session leaking
                    // across domains) and wrote their Set-Cookie
                    // back into the api.qishui.com jar (a verify
                    // host planting qishui session cookies).
                    val cm = CookieManager.getInstance()
                    cm.getCookie(urlStr)?.takeIf { it.isNotEmpty() }
                        ?.let { setRequestProperty("Cookie", it) }
                    runCatching { JSONObject(headersJson) }
                        .getOrNull()?.let { hdrs ->
                            val keys = hdrs.keys()
                            var forwarded = 0
                            while (keys.hasNext() && forwarded < 32) {
                                val k = keys.next()
                                val lower = k.lowercase()
                                // Header allowlist: the verify
                                // component needs content negotiation
                                // + ByteDance trace/csrf headers, not
                                // arbitrary Authorization/Origin/
                                // Referer spoofing through native.
                                val allowed = lower in setOf(
                                    "content-type", "accept",
                                    "accept-language", "x-ss-stub",
                                ) || lower.startsWith("x-tt-") ||
                                    lower.startsWith("x-bd-")
                                if (!allowed) continue
                                val value = hdrs.optString(k, "")
                                if (value.length > 4096 ||
                                    value.any { it == '\r' || it == '\n' }
                                ) {
                                    continue
                                }
                                setRequestProperty(k, value)
                                forwarded++
                            }
                        }
                }
                if (body.isNotEmpty() && verb != "GET") {
                    conn.doOutput = true
                    conn.outputStream.use {
                        it.write(body.toByteArray(Charsets.UTF_8))
                    }
                }
                val status = conn.responseCode
                val cm = CookieManager.getInstance()
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null &&
                        k.equals("set-cookie", ignoreCase = true)
                    ) {
                        values.forEach { sc ->
                            // Same-host only, and only when any
                            // Domain attribute actually domain-
                            // matches the responding host.
                            if (setCookieDomainAllowed(host, sc)) {
                                cm.setCookie(urlStr, sc)
                            }
                        }
                    }
                }
                cm.flush()
                val stream = if (status < 400) {
                    conn.inputStream
                } else {
                    conn.errorStream
                }
                val bytes = stream?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 2 * 1024 * 1024) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                RunLog.info(
                    "qishui",
                    "汽水2046代理 host=" + host + " status=" + status,
                )
                reply(
                    status,
                    String(bytes, Charsets.UTF_8),
                    conn.contentType ?: "",
                )
            } catch (e: Exception) {
                RunLog.warn(
                    "qishui",
                    "汽水2046代理失败 host=" + host,
                    e,
                )
                reply(0, "")
            } finally {
                conn?.disconnect()
            }
        }

        /** True when [setCookie]'s Domain attribute (if any)
         *  domain-matches [host]; host-only cookies always pass. */
        private fun setCookieDomainAllowed(
            host: String,
            setCookie: String,
        ): Boolean {
            val domain = setCookie.split(';').drop(1)
                .map { it.trim() }
                .firstOrNull { it.startsWith("domain=", ignoreCase = true) }
                ?.substringAfter('=')?.trim()?.trimStart('.')?.lowercase()
                ?: return true
            return domain.isNotEmpty() &&
                dev.yuxinqiao.kumone.data.TrustedHosts
                    .domainMatches(host, domain)
        }

        /** Confirmation sets sessionid; give the cookie write retries to land. */
        private fun harvestCookies(attempt: Int) {
            if (cancelled) return
            val cookieManager = CookieManager.getInstance()
            cookieManager.flush()
            val harvested = mutableListOf<Triple<String, String, String>>()
            for (host in HARVEST_HOSTS) {
                val header = cookieManager.getCookie("https://$host/") ?: continue
                for ((name, value) in SodaSessionStore.cookieFields(header)) {
                    harvested += Triple(name, value, host)
                }
            }
            val header = SodaSessionStore.cookieHeaderFromHarvest(harvested)
            when {
                SodaSessionStore.hasSession(header) -> {
                    verifyConfirmedOnServer(header)
                }
                attempt < 5 -> mainHandler.postDelayed({ harvestCookies(attempt + 1) }, 500)
                else -> {
                    // Cookie NAMES only, never values (iOS parity).
                    RunLog.warn(
                        "qishui",
                        "汽水PC客户端扫码已确认但没拿到 sessionid，cookie名=" +
                            harvested.map { it.first }.distinct().sorted()
                                .joinToString(","),
                    )
                    callback.onError("扫码已确认但没拿到登录态，请刷新二维码重试")
                }
            }
        }

        /**
         * A harvested sessionid is not proof: ask the server who
         * this cookie is (pc/me, then me/profile) before saving.
         * Only an explicit account answer confirms the login.
         */
        private fun verifyConfirmedOnServer(header: String) {
            Thread {
                val ok = listOf("pc/me", "me/profile").any { path ->
                    runCatching {
                        val data = http.get(
                            http.apiUrl(path, SodaHttp.baseQuery()),
                            explicitCookie = header,
                            quiet = true,
                        )
                        SodaParsers.parseUserId(data) != null ||
                            SodaParsers.statusCode(data) == 0
                    }.getOrDefault(false)
                }
                mainHandler.post {
                    if (cancelled) return@post
                    if (ok) {
                        RunLog.info(
                            "qishui",
                            "汽水PC客户端扫码已确认且服务端核验通过",
                        )
                        callback.onConfirmed(header)
                    } else {
                        RunLog.warn(
                            "qishui",
                            "汽水扫码拿到sessionid但服务端核验未通过",
                        )
                        callback.onError(
                            "扫码已确认但登录态核验未通过，请刷新二维码重试",
                        )
                    }
                }
            }.apply { isDaemon = true }.start()
        }
    }

    companion object {
        /**
         * Overrides UA client hints to match the Windows Chrome UA string.
         * Without this the WebView still advertises Android/mobile via
         * Sec-CH-UA and navigator.userAgentData — a spoof tell iOS never
         * had. Best-effort: old WebViews without the feature keep the
         * stock hints (logged, so a 2046 report shows whether it applied).
         */
            internal fun applyWindowsUserAgentMetadata(webView: WebView) {
            if (!WebViewFeature.isFeatureSupported(
                    WebViewFeature.USER_AGENT_METADATA,
                )
            ) {
                RunLog.warn(
                    "qishui",
                    "汽水登录 WebView 不支持 UA 元数据覆盖，client hints 仍为安卓身份",
                )
                return
            }
            try {
                fun brand(name: String, major: String, full: String) =
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand(name)
                        .setMajorVersion(major)
                        .setFullVersion(full)
                        .build()
                val metadata = UserAgentMetadata.Builder()
                    .setBrandVersionList(
                        listOf(
                            // Chrome 120's GREASE brand/version pair.
                            brand("Not_A Brand", "8", "8.0.0.0"),
                            brand("Chromium", "120", "120.0.0.0"),
                            brand("Google Chrome", "120", "120.0.0.0"),
                        ),
                    )
                    .setFullVersion("120.0.0.0")
                    .setPlatform("Windows")
                    .setPlatformVersion("10.0.0")
                    .setArchitecture("x86")
                    .setBitness(64)
                    .setModel("")
                    .setMobile(false)
                    .setWow64(false)
                    .build()
                WebSettingsCompat.setUserAgentMetadata(webView.settings, metadata)
            } catch (e: Exception) {
                RunLog.warn("qishui", "汽水登录 UA 元数据覆盖失败", e)
            }
        }

        const val JS_INTERFACE_NAME = "PinelySodaLogin"
        const val BASE_URL = "https://api.qishui.com/passport/"
        private val VERIFY_PROXY_PATH_PREFIXES = listOf(
            "/passport/", "/verify/", "/captcha/", "/safe/",
            "/account/", "/uc/", "/second_verify", "/light/",
            "/webcast/", "/aweme/",
        )
        private val VERIFY_PROXY_HOSTS = setOf(
            "auth.zijieapi.com", "verify.zijieapi.com",
            "verify.snssdk.com", "rmc.bytedance.com",
            "mssdk.bytedance.com", "bff-pc.qishui.com",
        )
        private val HARVEST_HOSTS = listOf(
            "api.qishui.com",
            "www.qishui.com",
            "qishui.douyin.com",
            "bff-pc.qishui.com",
            "douyin.com",
            "iesdouyin.com",
            "snssdk.com",
        )

        /**
         * Accurate 2046 copy: the challenge is raised by passport for
         * this account/device/IP, the QR is already dead, and there
         * is no in-app challenge page to complete (iOS has none
         * either) — so say what actually helps instead of implying
         * the Soda app is necessarily showing a verification prompt.
         */
        /**
         * A 2046 verify URL is only ever opened in the challenge
         * WebView when it is https on a ByteDance passport host —
         * the response is server-controlled, never trust it blindly.
         */
        fun isAllowedVerifyUrl(url: String): Boolean {
            val uri = runCatching { java.net.URI(url) }.getOrNull()
                ?: return false
            if (uri.scheme?.lowercase() != "https") return false
            // Credentials-in-URL and odd ports are never a legit
            // passport verify page; both are phishing/confusion
            // shapes (and userinfo must never reach a log either).
            if (uri.userInfo != null) return false
            if (uri.port != -1 && uri.port != 443) return false
            val host = uri.host?.lowercase() ?: return false
            // Static assets (captcha/passport JS bundles such as
            // index.umd.production.js) are not verification pages;
            // opening one shows raw source as text. Reject them.
            val path = (uri.path ?: "").lowercase()
            if (STATIC_ASSET_EXTENSIONS.any { path.endsWith(it) }) {
                return false
            }
            val hostOk = VERIFY_HOST_SUFFIXES.any {
                host == it || host.endsWith(".$it")
            }
            val pathOk = VERIFY_PATH_MARKERS.any { path.contains(it) }
            return hostOk && pathOk
        }

        /**
         * Log-safe URL shape: scheme + host + REDACTED path only.
         * Query/fragment are dropped (verify ticket), userinfo is
         * never emitted, and any path segment that looks like a
         * token (long, or mixed letters+digits, or after a
         * ticket/token-ish segment) is masked — passport verify
         * URLs do carry tickets in path segments, not just query.
         * Plain word segments (passport/safe/verify) stay readable
         * so the log still identifies the page.
         */
        fun verifyUrlForLog(url: String): String {
            val uri = runCatching { java.net.URI(url) }.getOrNull()
                ?: return "(无法解析,len=${url.length})"
            val scheme = (uri.scheme ?: "?").lowercase().take(24)
            val host = uri.host?.lowercase() ?: "-"
            val segments = (uri.path ?: "").split('/')
                .filter { it.isNotEmpty() }
            val redacted = segments.mapIndexed { i, segment ->
                val prev = segments.getOrNull(i - 1)?.lowercase()
                val tokenish = segment.length >= 12 ||
                    (segment.length >= 8 &&
                        segment.any { it.isDigit() }) ||
                    segment.contains('%') ||
                    prev in setOf(
                        "ticket", "token", "verify_ticket",
                        "auth_ticket", "session", "code",
                    )
                if (tokenish) "***" else segment.take(32)
            }
            val path = if (redacted.isEmpty()) {
                ""
            } else {
                "/" + redacted.joinToString("/")
            }
            return "$scheme://$host$path"
        }

        /** Why [isAllowedVerifyUrl] refused, for the run log. */
        fun verifyRejectReason(url: String): String {
            if (url.isBlank()) return "empty"
            val uri = runCatching { java.net.URI(url) }.getOrNull()
                ?: return "unparseable"
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https") return "scheme=${scheme?.take(24)}"
            if (uri.userInfo != null) return "userinfo"
            if (uri.port != -1 && uri.port != 443) {
                return "port=${uri.port}"
            }
            val host = uri.host?.lowercase() ?: return "no-host"
            val path = (uri.path ?: "").lowercase()
            if (STATIC_ASSET_EXTENSIONS.any { path.endsWith(it) }) {
                return "static-asset"
            }
            if (VERIFY_HOST_SUFFIXES.none {
                    host == it || host.endsWith(".$it")
                }
            ) {
                return "host-not-allowlisted:$host"
            }
            return "path-not-verify:$host"
        }

        /**
         * ByteDance app deep link from pack data.schema. EXACT
         * schemes only — the old prefix match let lookalikes such
         * as douyinevil:// or lunaXYZ:// (any app can register
         * those) through as "official". The one patterned family
         * is snssdk<digits> (snssdk1128 = Douyin; ByteDance apps
         * each own a numeric snssdk scheme), digits only.
         */
        fun isAllowedDeepLink(url: String): Boolean {
            val uri = runCatching { java.net.URI(url) }.getOrNull()
                ?: return false
            if (uri.userInfo != null) return false
            val scheme = uri.scheme?.lowercase() ?: return false
            // Only schemes with a known official owner package:
            // generic snssdk/bytedance and other snssdk<digits>
            // could hand the verify ticket to any app.
            return scheme in DEEP_LINK_SCHEMES
        }

        private val DEEP_LINK_SCHEMES = setOf(
            "qishui", "douyin", "snssdk1128",
            "iesdouyin", "aweme", "luna",
            // Device log 2027-01-02: pack data.schema is an
            // sslocal:// link (ByteDance in-app local routing);
            // rejecting it dead-ended verification when the
            // only other candidate was the component JS bundle.
            "sslocal",
        )

        /**
         * Official packages a deep-link scheme may be pinned to,
         * where the owning app is known. Pinning stops a
         * lookalike app that registered the same exact scheme
         * from receiving the verify ticket in the link. Schemes
         * with no known owner (generic bytedance/snssdk<other>)
         * stay unpinned — exact-scheme check still applies.
         */
        private fun deepLinkPackages(scheme: String): List<String> =
            when (scheme) {
                // 汽水音乐 (Luna).
                "qishui", "luna" -> listOf("com.luna.music")
                // 抖音.
                "douyin", "aweme", "iesdouyin", "snssdk1128" ->
                    listOf("com.ss.android.ugc.aweme")
                // sslocal routes inside whichever official app
                // owns the session; try Soda, then Douyin.
                "sslocal" -> listOf(
                    "com.luna.music", "com.ss.android.ugc.aweme",
                )
                else -> emptyList()
            }

        /**
         * Opens an allowlisted deep link, pinned to the official
         * package when one is known for its scheme. A pinned
         * failure (app absent / different build) is reported as
         * not opened so the caller can fall back to the next
         * candidate — it never retries unpinned, which would hand
         * the ticket to whatever app claimed the scheme.
         */
        fun openDeepLink(
            context: android.content.Context,
            url: String,
        ): Boolean {
            if (!isAllowedDeepLink(url)) return false
            val scheme = runCatching { java.net.URI(url).scheme }
                .getOrNull()?.lowercase() ?: return false
            val packages = deepLinkPackages(scheme)
            if (packages.isEmpty()) return false // never unpinned
            for (pkg in packages) {
                val intent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url),
                ).addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK,
                )
                intent.setPackage(pkg)
                if (runCatching { context.startActivity(intent) }
                        .isSuccess
                ) {
                    return true
                }
            }
            return false
        }

        private val STATIC_ASSET_EXTENSIONS = listOf(
            ".js", ".mjs", ".css", ".json", ".map", ".png", ".jpg",
            ".jpeg", ".gif", ".svg", ".webp", ".ico", ".woff",
            ".woff2", ".ttf",
        )

        // Passport/verify pages only — static CDN suffixes are
        // component assets, never pages to open with the bridge.
        private val VERIFY_HOST_SUFFIXES = listOf(
            "douyin.com", "qishui.com", "iesdouyin.com",
            "snssdk.com", "bytedance.com", "zijieapi.com",
            "bytedanceapi.com",
        )
        private val VERIFY_PATH_MARKERS = listOf(
            "passport", "verify", "safe", "auth", "second",
            "captcha", "account", "login",
        )

        fun challenge2046Message(stage: String): String =
            "汽水在${stage}环节要求额外安全验证（2046），这张二维码已失效。" +
                "先打开汽水音乐 App 看有没有安全验证提示，有就完成它；" +
                "然后点「清隔离并换新PC设备重试」重新扫码。" +
                "反复出现多半是账号或当前网络被风控，换个网络或稍后再试。"

        /** User-facing message for a passport error_code, or null for 0. */
        fun messageForErrorCode(code: Int, stage: String): String? = when (code) {
            0 -> null
            2046 -> challenge2046Message(stage)
            2, 7 -> "汽水二维码已失效，请刷新二维码重试"
            else -> "汽水PC客户端${stage}失败（错误码：$code）"
        }

        /**
         * The in-page login script (official sdk-glue session + QR
         * get/poll), adapted from the iOS SodaPCLoginWebView page:
         * same protocol facts, bridge swapped to the Android
         * JavascriptInterface, plus explicit 2046 recognition.
         * The QR encodes scan_login with the token from
         * qrcode_index_url; polling uses the response token. The two
         * tickets must not be mixed up.
         */
        fun loginPageHtml(
            device: SodaSessionStore.PcDevice,
            nonce: String = "",
        ): String =
            PAGE_TEMPLATE
                .replace("__DEVICE_ID__", device.id)
                .replace("__INSTALL_ID__", device.install)
                .replace("__BRIDGE_NONCE__", nonce)

        private val PAGE_TEMPLATE = """
            <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>登录汽水音乐</title><style>
            html,body{margin:0;padding:0;background:#fff;color:#111;
              font-family:sans-serif}
            #pinely-verify{display:none;padding:16px}
            #pinely-verify h1{font-size:18px;margin:0 0 8px}
            #pinely-verify p{font-size:14px;color:#555}
            </style></head><body>
            <div id="pinely-verify"><h1>汽水安全验证</h1>
            <p>请完成下方验证，完成后会自动继续登录。</p>
            <div id="pinely-verify-root"></div></div><script>
            (function () {
              // Fingerprint consistency shim, installed before
              // sdk-glue/bdms load: when the WebView cannot override
              // UA metadata, JS still reports Android/mobile via
              // navigator.userAgentData + platform + touch, flatly
              // contradicting the Windows Chrome UA string. Align
              // the JS-visible fields with that UA. This cannot fix
              // Sec-CH-UA request headers (only UA-metadata support
              // can), so it reduces, not eliminates, the tell.
              try {
                var brands = [
                  { brand: 'Not_A Brand', version: '8' },
                  { brand: 'Chromium', version: '120' },
                  { brand: 'Google Chrome', version: '120' }];
                var uaData = {
                  brands: brands, mobile: false, platform: 'Windows',
                  getHighEntropyValues: function () {
                    return Promise.resolve({
                      architecture: 'x86', bitness: '64',
                      brands: brands, fullVersionList: brands.map(
                        function (b) { return { brand: b.brand,
                          version: b.version + '.0.0.0' }; }),
                      mobile: false, model: '',
                      platform: 'Windows', platformVersion: '10.0.0',
                      uaFullVersion: '120.0.0.0', wow64: false });
                  },
                  toJSON: function () { return { brands: brands,
                    mobile: false, platform: 'Windows' }; } };
                Object.defineProperty(navigator, 'userAgentData',
                  { value: uaData, configurable: true });
                Object.defineProperty(navigator, 'platform',
                  { value: 'Win32', configurable: true });
                Object.defineProperty(navigator, 'maxTouchPoints',
                  { value: 0, configurable: true });
                Object.defineProperty(navigator, 'vendor',
                  { value: 'Google Inc.', configurable: true });
              } catch (e) { /* best-effort shim */ }
              var api = 'https://api.qishui.com';
              var device = { id: '__DEVICE_ID__', install: '__INSTALL_ID__' };
              var bridgeNonce = '__BRIDGE_NONCE__';
              var post = function (msg) {
                msg.nonce = bridgeNonce;
                window.PinelySodaLogin.postMessage(JSON.stringify(msg));
              };
              var delay = function (ms) {
                return new Promise(function (r) { setTimeout(r, ms); });
              };
              // Verify-component cross-origin proxy: the official
              // component XHRs auth/verify backends that CORS-block
              // this origin, so exact-host requests go through the
              // native bridge (allowlist enforced natively too).
              (function installVerifyProxy() {
                var hosts = { 'auth.zijieapi.com': 1,
                  'verify.zijieapi.com': 1, 'verify.snssdk.com': 1,
                  'rmc.bytedance.com': 1, 'mssdk.bytedance.com': 1,
                  'bff-pc.qishui.com': 1 };
                var pathPrefixes = ['/passport/', '/verify/',
                  '/captcha/', '/safe/', '/account/', '/uc/',
                  '/second_verify', '/light/', '/webcast/',
                  '/aweme/'];
                function target(addr) {
                  try {
                    var u = new URL(String(addr), location.href);
                    var pathOk = pathPrefixes.some(function (p) {
                      return u.pathname.toLowerCase()
                        .indexOf(p) === 0;
                    });
                    return u.protocol === 'https:' &&
                      !u.username && !u.password &&
                      (!u.port || u.port === '443') && pathOk &&
                      hosts[u.hostname] ? u.href : null;
                  } catch (e) { return null; }
                }
                function proxy(method, url, headers, body) {
                  var raw = window.PinelySodaLogin.httpProxy(
                    method, url, JSON.stringify(headers || {}),
                    body == null ? '' : String(body), bridgeNonce);
                  return JSON.parse(raw);
                }
                var origOpen = XMLHttpRequest.prototype.open;
                var origHdr =
                  XMLHttpRequest.prototype.setRequestHeader;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function (m, u) {
                  this.__pinelyTarget = target(u);
                  this.__pinelyMethod =
                    String(m || 'GET').toUpperCase();
                  this.__pinelyHeaders = {};
                  return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.setRequestHeader =
                  function (k, v) {
                    if (this.__pinelyTarget) {
                      this.__pinelyHeaders[String(k)] = String(v);
                    }
                    return origHdr.apply(this, arguments);
                  };
                XMLHttpRequest.prototype.send = function (body) {
                  if (!this.__pinelyTarget) {
                    return origSend.apply(this, arguments);
                  }
                  var x = this;
                  setTimeout(function () {
                    function def(k, v) {
                      try {
                        Object.defineProperty(x, k,
                          { configurable: true, value: v });
                      } catch (e) {}
                    }
                    function emit(n) {
                      try { x.dispatchEvent(new Event(n)); }
                      catch (e) {}
                    }
                    try {
                      var r = proxy(x.__pinelyMethod,
                        x.__pinelyTarget, x.__pinelyHeaders, body);
                      def('status', r.status || 0);
                      def('statusText', '');
                      def('responseURL', x.__pinelyTarget);
                      def('responseText', r.text || '');
                      var resp = r.text || '';
                      if (x.responseType === 'json') {
                        try { resp = JSON.parse(resp || 'null'); }
                        catch (e) { resp = null; }
                      } else if (x.responseType === 'blob') {
                        resp = new Blob([resp],
                          { type: r.contentType || '' });
                      }
                      def('response', resp);
                      def('readyState', 4);
                      if (x.onreadystatechange) {
                        x.onreadystatechange();
                      }
                      emit('readystatechange');
                      if (x.onload) x.onload();
                      emit('load');
                      if (x.onloadend) x.onloadend();
                      emit('loadend');
                    } catch (e) {
                      def('readyState', 4);
                      if (x.onerror) x.onerror();
                      emit('error');
                      if (x.onloadend) x.onloadend();
                      emit('loadend');
                    }
                  }, 0);
                };
                var origFetch = window.fetch;
                window.fetch = function (input, init) {
                  var addr = typeof input === 'string'
                    ? input : (input && input.url);
                  var t = target(addr);
                  if (!t) return origFetch.apply(this, arguments);
                  var method = String((init && init.method) ||
                    (typeof input === 'object' && input.method) ||
                    'GET').toUpperCase();
                  var headers = {};
                  try {
                    if (init && init.headers) {
                      new Headers(init.headers).forEach(
                        function (v, k) { headers[k] = v; });
                    }
                  } catch (e) {}
                  var body = init && init.body != null
                    ? String(init.body) : '';
                  return Promise.resolve().then(function () {
                    var r = proxy(method, t, headers, body);
                    var st = r.status >= 200 && r.status <= 599
                      ? r.status : 502;
                    var nullBody = st === 204 || st === 205 ||
                      st === 304;
                    return new Response(
                      nullBody ? null : (r.text || ''),
                      { status: st,
                        headers: r.contentType
                          ? { 'content-type': r.contentType } : {} });
                  });
                };
              })();
              // msToken seed: bdms/passport expect xmst/xmsty in
              // localStorage and msToken on passport requests; a
              // missing seed is another fingerprint tell.
              var msSeed = (function () {
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ' +
                  'abcdefghijklmnopqrstuvwxyz0123456789-_';
                var bytes = new Uint8Array(118);
                crypto.getRandomValues(bytes);
                var out = '';
                for (var i = 0; i < bytes.length; i++) {
                  out += chars[bytes[i] % chars.length];
                }
                return out + '==';
              })();
              try {
                localStorage.setItem('xmst', msSeed);
                localStorage.setItem('xmsty', msSeed);
              } catch (e) {}
              var cookie = function (name) {
                var parts = document.cookie.split(';');
                for (var i = 0; i < parts.length; i++) {
                  var p = parts[i].trim();
                  if (p.indexOf(name + '=') === 0) return p.slice(name.length + 1);
                }
                return '';
              };
              var traceBytes = new Uint8Array(4);
              crypto.getRandomValues(traceBytes);
              var trace = Array.from(traceBytes, function (v) {
                return v.toString(16).padStart(2, '0');
              }).join('');
              var traceFull = trace + trace + trace + trace;
              var portrait = (crypto.randomUUID ? crypto.randomUUID()
                : String(Date.now()) + Math.random()) + '.login';
              document.cookie = 'biz_trace_id=' + trace + ';path=/;Secure;SameSite=Lax';
              var sourceInfo = '';
              function request(path, fields, body, json) {
                var url = new URL(path, api);
                if (fields) Object.keys(fields).forEach(function (k) {
                  url.searchParams.set(k, fields[k]);
                });
                var headers = { Accept: 'application/json, text/javascript' };
                if (path.indexOf('/passport/') === 0) {
                  url.searchParams.set('p_zt', window['${'$'}SECURE_VERSION'] || '0');
                  url.searchParams.set('p_bd',
                    (window._sdkGlueVersionMap || {}).bdmsVersion || '0');
                  url.searchParams.set('request_host', 'app://resources');
                  url.searchParams.set('account_sdk_source_info', sourceInfo);
                  url.searchParams.set('msToken', msSeed);
                  headers['x-tt-passport-csrf-token'] =
                    cookie('passport_csrf_token') ||
                    cookie('passport_csrf_token_default');
                  headers['x-tt-passport-verify-portrait'] = portrait;
                  headers['x-tt-passport-trace-id'] = trace;
                  headers['x-tt-trace-id'] = '00-' + traceFull +
                    '-' + traceFull.slice(0, 16) + '-01';
                  if (typeof body === 'string' && body) {
                    try {
                      headers['x-ss-stub'] =
                        window.PinelySodaLogin.md5Upper(body, bridgeNonce);
                    } catch (e) {}
                  }
                }
                if (body != null) {
                  headers['Content-Type'] = json
                    ? 'application/json'
                    : 'application/x-www-form-urlencoded';
                }
                var controller = new AbortController();
                var timer = setTimeout(function () { controller.abort(); }, 15000);
                return fetch(url.href, {
                  method: body == null ? 'GET' : 'POST',
                  credentials: 'include', redirect: 'error',
                  headers: headers, body: body, signal: controller.signal
                }).then(function (response) {
                  if (!response.ok) {
                    throw new Error('汽水登录接口暂时不可用（HTTP ' +
                      response.status + '）');
                  }
                  return response.text();
                }).then(function (text) {
                  if (text.length > 2 * 1024 * 1024) {
                    throw new Error('汽水登录响应过大');
                  }
                  return JSON.parse(text);
                }).finally(function () { clearTimeout(timer); });
              }
              // 2046 challenge extraction: passport's identity-
              // verification step may carry a verify URL / ways /
              // auth ticket in the response (official dialog turns
              // into 身份验证 and polls verify_auth_ticket until
              // check_qrconnect confirms). We surface any https URL
              // on a passport-ish field for the native challenge
              // WebView, plus a value-free SHAPE (key paths + types)
              // for the run log so the contract can be pinned from a
              // user log when no URL is offered.
              // Host suffixes native will accept for a verify page
              // (keep in sync with VERIFY_HOST_SUFFIXES natively).
              // A candidate on any other host is refused natively,
              // so it must never outrank a usable deep link/page.
              var knownVerifyHost =
                /(^|\.)(douyin\.com|qishui\.com|iesdouyin\.com|snssdk\.com|bytedance\.com|zijieapi\.com|bytedanceapi\.com)$/;
              var verifyPathOk = function (pathname) {
                var p = String(pathname || '').toLowerCase();
                return ['passport', 'verify', 'safe', 'auth',
                  'second', 'captcha', 'account', 'login']
                  .some(function (k) { return p.indexOf(k) >= 0; });
              };
              // How specific a field name is as a verify target:
              // dedicated verify fields first, generic url last
              // (data.url is as often a help/protocol/avatar link
              // as the verify page — it must not win by walk
              // order). Nested under verify_ways boosts a field:
              // that url belongs to an actual verification way.
              function verifyFieldRank(field, path) {
                var base = { verify_url: 0, verification_url: 0,
                  verifyUrl: 0, auth_url: 1, schema: 1,
                  deep_link: 1, deeplink: 1, redirect_url: 2,
                  jump_url: 2, open_url: 2, target_url: 2,
                  url: 3 }[field];
                if (base == null) base = 3;
                if (path && path.indexOf('verify_way') >= 0 &&
                    base > 0) base -= 1;
                return base;
              }
              function challengeInfo(value) {
                // NOTE: no generic 'url'/'captcha_url' — those carry
                // captcha JS bundle assets (index.umd.production.js),
                // which render as raw source text if opened as a page.
                var urlFields = ['verify_url', 'verification_url',
                  'verifyUrl', 'redirect_url', 'jump_url', 'auth_url'];
                var found = [], ways = '', hasTicket = false;
                var shape = [];
                function walk(node, path, depth) {
                  if (!node || typeof node !== 'object' || depth > 4) return;
                  Object.keys(node).slice(0, 40).forEach(function (k) {
                    var v = node[k];
                    var p = path ? path + '.' + k : k;
                    shape.push(p + ':' + (Array.isArray(v) ? 'array'
                      : typeof v));
                    if (urlFields.indexOf(k) >= 0 &&
                        typeof v === 'string') {
                      // Collect ALL, rank later: the first walked
                      // URL used to win even on an unknown host
                      // (native then refused it and the usable
                      // one behind it was lost). Userinfo / odd
                      // port / static asset are never verify pages.
                      try {
                        var u = new URL(v.trim());
                        if (u.protocol === 'https:' && !u.username &&
                            !u.password &&
                            (!u.port || u.port === '443') &&
                            !/\.(js|mjs|css|json|map|png|jpe?g|gif|svg|webp|ico|woff2?|ttf)$/i
                              .test(u.pathname)) {
                          found.push({ url: u.href,
                            rank: verifyFieldRank(k, p),
                            known: knownVerifyHost
                              .test(u.hostname.toLowerCase()) &&
                              verifyPathOk(u.pathname),
                            order: found.length });
                        }
                      } catch (e) { /* not a URL, ignore */ }
                    }
                    if ((k === 'verify_way_name_list' ||
                         k === 'verify_ways' || k === 'verify_way') &&
                        typeof v === 'string') ways = v.slice(0, 120);
                    if (k.indexOf('auth_ticket') >= 0 && v) hasTicket = true;
                    walk(v, p, depth + 1);
                  });
                }
                walk(value, '', 0);
                found.sort(function (a, b) {
                  if (a.known !== b.known) return a.known ? -1 : 1;
                  if (a.rank !== b.rank) return a.rank - b.rank;
                  return a.order - b.order;
                });
                return { url: found.length ? found[0].url : '',
                  shape: shape.slice(0, 60).join(',') +
                    (ways ? ' ways=' + ways : '') +
                    ' authTicket=' + hasTicket };
              }
              function checked(value, stage) {
                var codes = [value && value.data && value.data.error_code,
                  value && value.error_code, value && value.status_code];
                var code = null;
                for (var i = 0; i < codes.length; i++) {
                  var n = Number(codes[i]);
                  if (Number.isFinite(n) && n !== 0) { code = n; break; }
                }
                if (code !== null || !value || value.message !== 'success') {
                  var err;
                  if (code === 2046) {
                    err = new Error('汽水要求额外安全验证（2046）');
                    err.sodaCode = 2046;
                    err.sodaStage = stage;
                    var desc = (value && value.data &&
                        value.data.description) ||
                      (value && value.description) || '';
                    err.sodaDescription = String(desc).slice(0, 200);
                    var info = challengeInfo(value);
                    err.sodaVerifyUrl = info.url;
                    err.sodaShape = info.shape;
                    // Retained in-page only (never posted native):
                    // biz_params drives pack_verify_ways_data and
                    // the isResend resend of the original request.
                    err.sodaData = value || {};
                  } else if (code === 2 || code === 7) {
                    err = new Error('汽水二维码已失效，请刷新二维码重试');
                    err.sodaCode = code;
                  } else {
                    err = new Error('汽水PC客户端' + stage + '失败（错误码：' +
                      (code === null ? '未提供' : code) + '）');
                    err.sodaCode = code;
                  }
                  throw err;
                }
                return value.data;
              }

              // ---- 2046 in-page verification (clean-room from the
              // documented behaviour: pack_verify_ways_data expand
              // -> official ucWebSecondVerify component -> resend
              // original request with biz_params + isResend=true).
              // State machine, resettable: done used to latch
              // forever, so a second 2046 (or a premature manual
              // 已完成验证 tap) resent the OLD ticket in a poll
              // loop until QR expiry and never re-packed. Now a
              // new biz_params fingerprint, a still-2046 resend
              // after a grace of polls, a native rejection of all
              // candidates, or the wait timeout each reset to a
              // fresh pack (new ticket), capped per login so a
              // permanently-refused challenge cannot spin.
              var verifyState = { running: false, done: false,
                resendParams: null, pendingResend: null,
                promise: null, waitDone: null, doneResolve: null,
                urlOpen: false, cycle: 0, packs: 0,
                fingerprint: '', doneFingerprint: '',
                donePolls: 0 };
              var MAX_VERIFY_PACKS = 3;
              // In-page only identity of a challenge: which
              // biz_params it arrived with. Never posted/logged.
              function bizFingerprint(biz) {
                return Object.keys(biz || {}).sort().map(
                  function (k) {
                    var v = biz[k];
                    return k + '=' + (v != null &&
                      typeof v === 'object' ? '[obj]' : String(v));
                  }).join('&');
              }
              function resetVerifyState(reason) {
                var resolve = verifyState.doneResolve;
                verifyState.done = false;
                verifyState.urlOpen = false;
                verifyState.resendParams = null;
                verifyState.pendingResend = null;
                verifyState.doneFingerprint = '';
                verifyState.donePolls = 0;
                verifyState.waitDone = null;
                verifyState.doneResolve = null;
                // cycle bump invalidates any stale
                // __pinelyVerifyDone closure from the old round;
                // packs is NOT reset (cap must survive resets).
                verifyState.cycle += 1;
                if (reason) {
                  post({ type: 'verifyLog', text:
                    '汽水2046验证状态重置（' + reason +
                    '），下一次2046重新pack拿新票，已pack=' +
                    verifyState.packs + '/' + MAX_VERIFY_PACKS });
                }
                if (resolve) resolve(false);
              }
              // Native calls this when every candidate was
              // refused/unopenable or the verify page navigated
              // somewhere blocked: unstick urlOpen so the next
              // 2046 poll re-packs instead of waiting forever.
              window.__pinelyVerifyReset = function () {
                if (verifyState.done) return false;
                resetVerifyState('native拒绝全部候选');
                return true;
              };
              function markVerifyDone(pending) {
                verifyState.done = true;
                verifyState.urlOpen = false;
                verifyState.resendParams = pending;
                verifyState.pendingResend = null;
                verifyState.doneFingerprint =
                  verifyState.fingerprint;
                verifyState.donePolls = 0;
                post({ type: 'challengeHidden' });
                post({ type: 'status',
                  text: '验证完成，正在继续登录…',
                  isError: false });
                if (verifyState.doneResolve) {
                  var resolve = verifyState.doneResolve;
                  verifyState.doneResolve = null;
                  resolve(true);
                }
              }
              // Error messages can embed a full verify URL
              // (ticket in query/path/userinfo); strip any
              // scheme://... run before it reaches the log.
              function scrubForLog(text) {
                return String(text).replace(
                  /[a-z][a-z0-9+.-]*:\/\/[^\s'"]+/gi,
                  function (m) {
                    var host = '';
                    try { host = new URL(m).hostname; }
                    catch (e) { host = ''; }
                    return m.split(':')[0].toLowerCase() +
                      '://' + (host || '-') + '/***';
                  }).slice(0, 200);
              }
              function shapeOf(value) {
                var out = [];
                (function walk(node, path, depth) {
                  if (!node || typeof node !== 'object' || depth > 4) return;
                  Object.keys(node).slice(0, 40).forEach(function (k) {
                    var v = node[k];
                    var pth = path ? path + '.' + k : k;
                    out.push(pth + ':' + (Array.isArray(v) ? 'array'
                      : typeof v));
                    walk(v, pth, depth + 1);
                  });
                })(value, '', 0);
                return out.slice(0, 60).join(',');
              }
              // Official verify page from the pack response.
              // Device log 2027-01-02: data.url and data.schema
              // are strings and data.verify_ways is an OBJECT
              // (not an array), yet the old picker said "no
              // usable url/schema" — it only accepted https://
              // non-asset strings at the top level and only
              // walked verify_ways when it was an array, so an
              // http/protocol-relative URL, an app deep link in
              // schema, or a URL nested in the verify_ways
              // object were all silently dropped with no reason
              // logged. Now: deep-collect every url/schema-ish
              // field, normalise http and protocol-relative to
              // https, accept known ByteDance app deep links as
              // a fallback route, and log a value-free diagnosis
              // (field, scheme, host, extension, length, reject
              // reason — never the query, which may carry the
              // verify ticket).
              // Returns ranked candidates (best first) for native
              // to try in order with fallthrough, plus a
              // value-free diagnosis. Ranking: field specificity
              // (verify_url/schema before generic url), then page
              // before deep link at the same rank, then discovery
              // order — stable, no unshift reversal (the old
              // unshift made the LAST known-host page win).
              // Unknown-host https is rejected here, not merely
              // deprioritised: native refuses it, and as the sole
              // pick it used to shadow a usable deep link.
              // Diagnosis never carries userinfo, path, query or
              // fragment (ticket can hide in any of them): field,
              // rank, scheme, host, extension, length, verdict.
              function packVerifyUrl(packedData) {
                var candidates = [], diag = [], seen = {};
                // Only schemes with a known official owner
                // package (native pins them); generic
                // snssdk/bytedance/other snssdk<digits> refused.
                var deepSchemes = ['qishui', 'douyin', 'snssdk1128',
                  'iesdouyin', 'aweme', 'luna', 'sslocal'];
                function isDeepScheme(scheme) {
                  return deepSchemes.indexOf(scheme) >= 0;
                }
                function describe(field, path, v) {
                  if (typeof v !== 'string') {
                    diag.push(path + ':not-string'); return;
                  }
                  var raw = v.trim();
                  if (!raw) { diag.push(path + ':empty'); return; }
                  var norm = raw;
                  if (norm.indexOf('//') === 0) norm = 'https:' + norm;
                  if (/^http:\/\//i.test(norm)) {
                    norm = 'https://' + norm.slice(7);
                  }
                  var u = null;
                  try { u = new URL(norm); } catch (e) { u = null; }
                  if (!u) {
                    diag.push(path + ':unparseable len=' +
                      raw.length);
                    return;
                  }
                  var scheme = u.protocol.replace(/:$/, '')
                    .toLowerCase();
                  var host = (u.hostname || '').toLowerCase();
                  var ext = ((u.pathname || '')
                    .match(/\.([a-z0-9]+)$/i) || [])[1] || '';
                  var asset = /^(js|mjs|css|json|map|png|jpe?g|gif|svg|webp|ico|woff2?|ttf)$/i
                    .test(ext);
                  var rank = verifyFieldRank(field, path);
                  var tag = path + ' r' + rank + ':' + scheme +
                    '://' + (host || '-') +
                    (ext ? '.' + ext.toLowerCase() : '') +
                    ' len=' + raw.length;
                  function accept(url, kind) {
                    if (seen[url]) {
                      diag.push(tag + ' dup'); return;
                    }
                    seen[url] = true;
                    candidates.push({ url: url, kind: kind,
                      rank: rank, order: candidates.length });
                    diag.push(tag + ' OK-' + kind);
                  }
                  if (u.username || u.password) {
                    diag.push(tag + ' reject=userinfo');
                  } else if (asset) {
                    diag.push(tag + ' reject=static-asset');
                  } else if (scheme === 'https') {
                    if (!host) {
                      diag.push(tag + ' reject=no-host');
                    } else if (u.port && u.port !== '443') {
                      diag.push(tag + ' reject=port');
                    } else if (!knownVerifyHost.test(host) ||
                        !verifyPathOk(u.pathname)) {
                      diag.push(tag + ' reject=unknown-host');
                    } else {
                      accept(u.href, 'page');
                    }
                  } else if (isDeepScheme(scheme)) {
                    accept(raw, 'deeplink');
                  } else {
                    diag.push(tag + ' reject=scheme');
                  }
                }
                var urlFields = ['url', 'verify_url',
                  'verification_url', 'verifyUrl', 'redirect_url',
                  'jump_url', 'auth_url', 'schema', 'deep_link',
                  'deeplink', 'open_url', 'target_url'];
                (function walk(node, path, depth) {
                  if (!node || typeof node !== 'object' ||
                      depth > 5) return;
                  Object.keys(node).slice(0, 60).forEach(
                    function (k) {
                      var v = node[k];
                      var pth = path ? path + '.' + k : k;
                      if (urlFields.indexOf(k) >= 0) {
                        describe(k, pth, v);
                      }
                      walk(v, pth, depth + 1);
                    });
                })(packedData, 'data', 0);
                candidates.sort(function (a, b) {
                  if (a.rank !== b.rank) return a.rank - b.rank;
                  if (a.kind !== b.kind) {
                    return a.kind === 'page' ? -1 : 1;
                  }
                  return a.order - b.order;
                });
                var urls = candidates.slice(0, 6).map(
                  function (c) { return c.url; });
                return { url: urls[0] || '', urls: urls,
                  diag: diag.slice(0, 12).join(' | ') ||
                    'no url/schema field at all' };
              }
              // Decision = resp merged with resp.data, unwrapping
              // verify_decision / verify_center_decision_conf /
              // decision_conf (object or JSON string) for missing
              // fields. The old code only kept resp.data and looked
              // for a component global that is never exposed until
              // decision.url (the official verify JS bundle) is
              // loaded as a script with React present.
              function asObject(v) {
                if (v && typeof v === 'object') return v;
                if (typeof v === 'string' &&
                    v.trim().indexOf('{') === 0) {
                  try { return JSON.parse(v); } catch (e) {}
                }
                return null;
              }
              function unwrapDecision(raw, depth) {
                var out = {};
                Object.keys(raw || {}).forEach(function (k) {
                  out[k] = raw[k];
                });
                if ((depth || 0) >= 4) return out;
                ['verify_decision', 'verify_center_decision_conf',
                  'decision_conf'].forEach(function (key) {
                  var child = asObject(raw && raw[key]);
                  if (!child) return;
                  var nested = unwrapDecision(child, (depth || 0) + 1);
                  Object.keys(nested).forEach(function (k) {
                    if (out[k] == null ||
                        String(out[k]).trim() === '') {
                      out[k] = nested[k];
                    }
                  });
                });
                return out;
              }
              function decisionOf(value) {
                var merged = {};
                Object.keys(value || {}).forEach(function (k) {
                  merged[k] = value[k];
                });
                var data = (value && value.data) || {};
                Object.keys(data).forEach(function (k) {
                  merged[k] = data[k];
                });
                delete merged.data;
                return unwrapDecision(merged, 0);
              }
              function parseBizParams(raw) {
                var out = {};
                var obj = asObject(raw);
                if (obj) {
                  Object.keys(obj).forEach(function (k) {
                    if (obj[k] != null &&
                        typeof obj[k] !== 'object') {
                      out[k] = String(obj[k]);
                    }
                  });
                  return out;
                }
                if (typeof raw === 'string' &&
                    raw.indexOf('=') >= 0) {
                  raw.split('&').forEach(function (part) {
                    var eq = part.indexOf('=');
                    if (eq > 0) {
                      try {
                        out[decodeURIComponent(part.slice(0, eq))] =
                          decodeURIComponent(
                            part.slice(eq + 1).replace(/\+/g, '%20'));
                      } catch (e) {
                        out[part.slice(0, eq)] = part.slice(eq + 1);
                      }
                    }
                  });
                }
                return out;
              }
              // decision.url / verify_url / h5_url is the official
              // verify component script (string, or {host,path}),
              // NOT a page to open. Exact ByteDance static hosts.
              function resolveComponentUrl(decision) {
                var keys = ['url', 'verify_url', 'h5_url'];
                for (var i = 0; i < keys.length; i++) {
                  var raw = decision[keys[i]];
                  var addr = '';
                  var obj = asObject(raw);
                  if (typeof raw === 'string') {
                    addr = raw.trim();
                    if (addr.indexOf('{') === 0 ||
                        addr.indexOf('[') === 0) continue;
                  } else if (obj) {
                    var host = String(obj.host || '').trim()
                      .replace(/^https:\/\//i, '');
                    var path = String(obj.path || '').trim();
                    if (host) {
                      if (path.indexOf('/') !== 0) path = '/' + path;
                      addr = 'https://' + host + path;
                    }
                  }
                  if (!addr) continue;
                  try {
                    var u = new URL(addr, api);
                    var host = u.hostname.toLowerCase();
                    var staticHosts = { 'auth.zijieapi.com': 1,
                      'verify.zijieapi.com': 1 };
                    var staticSuffixes = ['.bytecdn.cn',
                      '.pstatp.com', '.bytegecko.com',
                      '.bytedstatic.com', '.bytescm.com',
                      '.douyinstatic.com',
                      '.yhgfb-cn-static.com'];
                    var hostOk = !!staticHosts[host] ||
                      staticSuffixes.some(function (sfx) {
                        return host.slice(-sfx.length) === sfx;
                      });
                    var path = u.pathname.toLowerCase();
                    var keywordOk = host === 'auth.zijieapi.com' ||
                      ['verify', 'passport', 'captcha',
                        'security', 'second'].some(function (k) {
                          return path.indexOf(k) >= 0;
                        });
                    if (u.protocol === 'https:' && !u.username &&
                        !u.password &&
                        (!u.port || u.port === '443') && hostOk &&
                        path.slice(-3) === '.js' && keywordOk) {
                      return u.href;
                    }
                  } catch (e) {}
                }
                return '';
              }
              function loadScriptOnce(src, useCors) {
                return new Promise(function (resolve, reject) {
                  var script = document.createElement('script');
                  script.charset = 'utf-8';
                  if (useCors) script.crossOrigin = 'anonymous';
                  script.src = src;
                  var timer = setTimeout(function () {
                    script.remove();
                    reject(new Error('component timeout'));
                  }, 15000);
                  script.onload = function () {
                    clearTimeout(timer); resolve();
                  };
                  script.onerror = function () {
                    clearTimeout(timer); script.remove();
                    if (useCors) {
                      loadScriptOnce(src, false)
                        .then(resolve, reject);
                    } else {
                      reject(new Error('component unavailable'));
                    }
                  };
                  document.head.appendChild(script);
                });
              }
              function waitReact() {
                if (window.React && window.ReactDOM) {
                  return Promise.resolve(true);
                }
                return new Promise(function (resolve) {
                  var timer = setTimeout(function () {
                    resolve(!!(window.React && window.ReactDOM));
                  }, 10000);
                  window.__pinelyReactReady = function () {
                    clearTimeout(timer);
                    resolve(!!(window.React && window.ReactDOM));
                  };
                });
              }
              // Official component, single options object +
              // verifyFinishCallback({status:true}). Renders
              // itself fullscreen; native expands this WebView.
              function runComponent(decision, general, pending) {
                var resourceUrl = resolveComponentUrl(decision);
                if (!resourceUrl) return Promise.resolve('failed');
                decision.url = resourceUrl;
                var host = '';
                try { host = new URL(resourceUrl).hostname; }
                catch (e) {}
                post({ type: 'verifyLog', text:
                  '汽水2046 加载官方验证组件 host=' + host });
                post({ type: 'challengeVisible' });
                return waitReact().then(function (hasReact) {
                  if (!hasReact) {
                    post({ type: 'verifyLog', text:
                      '汽水2046 React未就绪，组件无法渲染' });
                    return 'failed';
                  }
                  window.ucSecondVerifyReact = window.React;
                  window.ucSecondVerifyReactDom = window.ReactDOM;
                  window['${'$'}${'$'}account_verify_portrait_id'] =
                    String(decision.verify_portrait_id || portrait);
                  var event = asObject(decision.event_params) || {};
                  var resource = new URL(resourceUrl);
                  resource.searchParams.set('aid', '386088');
                  resource.searchParams.set('verify_reason',
                    String(event.verify_reason || ''));
                  resource.searchParams.set('verify_scene',
                    String(event.verify_scene || ''));
                  var load = typeof window.ucWebSecondVerify ===
                      'function'
                    ? Promise.resolve()
                    : loadScriptOnce(resource.href, true);
                  return load.then(function () {
                    if (typeof window.ucWebSecondVerify !==
                        'function') {
                      throw new Error('verification unavailable');
                    }
                    var box = document.getElementById('pinely-verify');
                    if (box) box.style.display = 'block';
                    var rootEl =
                      document.getElementById('pinely-verify-root');
                    if (rootEl) rootEl.replaceChildren();
                    return new Promise(function (resolve) {
                      var finished = false;
                      var timer = setTimeout(function () {
                        finish({ status: false });
                      }, 300000);
                      function finish(r) {
                        if (finished) return;
                        finished = true;
                        clearTimeout(timer);
                        window.__pinelyVerifyCancel = null;
                        var box2 =
                          document.getElementById('pinely-verify');
                        if (box2) box2.style.display = 'none';
                        var st = r && r.status;
                        resolve(st === true || st === 1 ||
                          st === 'success' || st === 'true'
                          ? 'verified' : 'failed');
                      }
                      window.__pinelyVerifyCancel = function () {
                        finish({ status: false });
                      };
                      var options = {};
                      Object.keys(decision).forEach(function (k) {
                        options[k] = decision[k];
                      });
                      options.aid = 386088;
                      options.isNewVerifyUI = true;
                      options.event_params = event;
                      options.generalParams = general;
                      options.verifyFinishCallback = finish;
                      options.newSecondVerifyWebOptions = {
                        host: api, verifyAppName: '汽水音乐移动端' };
                      options.newSecondVerificationCall = {
                        reportAppLog: function () {} };
                      options.fun =
                        decision.verify_from === 'verify_center'
                          ? 'verify_center' : 'verify';
                      options.uc_account_verify_version = '1.0.29';
                      options.monitorTime = {
                        startTime: Date.now(),
                        fetchEndTime: Date.now(),
                        scriptLoadStartTime: 0,
                        scriptLoadEndTime: Date.now(),
                        renderStartTime: Date.now() };
                      window.ucWebSecondVerify(options);
                    });
                  }).then(function (result) {
                    if (result === 'verified') {
                      markVerifyDone(pending);
                    } else {
                      post({ type: 'challengeHidden' });
                      post({ type: 'verifyLog', text:
                        '汽水2046 验证组件未完成（取消/超时/失败）' });
                    }
                    return result;
                  });
                }).catch(function (e) {
                  post({ type: 'challengeHidden' });
                  post({ type: 'verifyLog', text:
                    '汽水2046 验证组件加载失败：' +
                    scrubForLog(e && e.message || e) });
                  return 'failed';
                });
              }
              // Resolves 'verified' (component completed in-page),
              // 'url' (official verify page/deep link handed to
              // native; caller pauses polling until the done
              // signal, then resends), or 'failed'.
              function runVerification(data, common) {
                var decision = decisionOf(data);
                if (!decision.verify_portrait_id) {
                  decision.verify_portrait_id = portrait;
                }
                var biz = parseBizParams(decision.biz_params);
                var fingerprint = bizFingerprint(biz);
                if (verifyState.done) {
                  if (fingerprint ===
                      verifyState.doneFingerprint) {
                    return Promise.resolve('verified');
                  }
                  resetVerifyState('新2046挑战');
                }
                if (verifyState.urlOpen) return Promise.resolve('url');
                if (verifyState.running) {
                  return verifyState.promise ||
                    Promise.resolve('failed');
                }
                if (verifyState.packs >= MAX_VERIFY_PACKS) {
                  post({ type: 'verifyLog', text:
                    '汽水2046已pack ' + verifyState.packs +
                    ' 次仍未通过，不再自动重pack，等刷新二维码' });
                  return Promise.resolve('failed');
                }
                verifyState.packs += 1;
                verifyState.fingerprint = fingerprint;
                verifyState.running = true;
                var general = {
                  device_id: device.id, install_id: device.install,
                  did: device.id, iid: device.install,
                  device_platform: 'PC', version_code: '3.5.2' };
                post({ type: 'verifyLog', text:
                  '汽水2046 decision verify_from=' +
                  String(decision.verify_from || '-') +
                  ' bizKeys=' + Object.keys(biz).join(',') +
                  ' hasUrl=' + !!decision.url +
                  ' hasVerifyUrl=' + !!decision.verify_url });
                var expand = Promise.resolve();
                if (decision.verify_from === 'verify_center' ||
                    !resolveComponentUrl(decision)) {
                  // Pack form is the flattened decision (objects
                  // JSON-stringified) + aid + general, minus
                  // is_login — biz_params alone is not enough.
                  var packBody = new URLSearchParams();
                  Object.keys(decision).forEach(function (k) {
                    var v = decision[k];
                    if (v == null) return;
                    packBody.set(k, typeof v === 'object'
                      ? JSON.stringify(v) : String(v));
                  });
                  packBody.set('aid', '386088');
                  packBody.delete('is_login');
                  Object.keys(general).forEach(function (k) {
                    packBody.set(k, String(general[k]));
                  });
                  expand = request(
                    '/passport/safe/pack_verify_ways_data/',
                    { aid: '386088' }, String(packBody))
                  .then(function (packed) {
                    post({ type: 'verifyLog', text:
                      '汽水2046 pack_verify_ways_data 响应形状=' +
                      shapeOf(packed) });
                    var expanded = decisionOf(packed);
                    Object.keys(expanded).forEach(function (k) {
                      decision[k] = expanded[k];
                    });
                    if (!decision.verify_portrait_id) {
                      decision.verify_portrait_id = portrait;
                    }
                  });
                }
                verifyState.promise = expand.then(function () {
                  // biz_params AFTER expansion (pack may replace
                  // them); token/next never ride the resend.
                  biz = parseBizParams(decision.biz_params);
                  var pending = {};
                  Object.keys(biz).forEach(function (k) {
                    if (k !== 'token' && k !== 'next') {
                      pending[k] = biz[k];
                    }
                  });
                  if (decision.verify_ticket &&
                      !pending.verify_ticket) {
                    pending.verify_ticket =
                      String(decision.verify_ticket);
                  }
                  post({ type: 'verifyLog', text:
                    '汽水2046 重发参数keys=' +
                    Object.keys(pending).join(',') });
                  function openVerifyPage() {
                    var picked = packVerifyUrl(decision);
                    post({ type: 'verifyLog', text:
                      '汽水2046 pack url/schema 候选诊断：' +
                      picked.diag });
                    var componentUrl =
                      resolveComponentUrl(decision);
                    var urls = picked.urls.filter(function (u) {
                      return u !== componentUrl;
                    });
                    if (!urls.length) return '';
                    verifyState.pendingResend = pending;
                    verifyState.urlOpen = true;
                    verifyState.cycle += 1;
                    var cycle = verifyState.cycle;
                    window.__pinelyVerifyDone = function () {
                      if (verifyState.done) return 'already-done';
                      if (!verifyState.urlOpen ||
                          verifyState.cycle !== cycle) return false;
                      markVerifyDone(verifyState.pendingResend);
                      return true;
                    };
                    verifyState.waitDone = new Promise(
                      function (resolve) {
                        verifyState.doneResolve = resolve;
                        setTimeout(function () {
                          if (!verifyState.done &&
                              verifyState.urlOpen &&
                              verifyState.cycle === cycle) {
                            resetVerifyState('等待验证超时');
                          }
                        }, 300000);
                      });
                    post({ type: 'challengeUrl',
                      url: urls[0], urls: urls });
                    return 'url';
                  }
                  return runComponent(decision, general, pending)
                    .then(function (result) {
                      if (result === 'verified') return result;
                      var viaUrl = openVerifyPage();
                      post({ type: 'verifyLog', text: viaUrl
                        ? '汽水2046 组件未完成，改走 pack ' +
                          'url/schema 官方验证页/深链'
                        : '汽水2046 组件未完成且无可用 ' +
                          'url/schema，无法完成验证' });
                      return viaUrl || 'failed';
                    });
                }).catch(function (e) {
                  post({ type: 'verifyLog', text:
                    '汽水2046 pack_verify_ways_data 失败：' +
                    scrubForLog(e && e.message || e) });
                  return 'failed';
                }).then(function (result) {
                  verifyState.running = false;
                  return result;
                });
                return verifyState.promise;
              }
              function loadSDK() {
                return new Promise(function (resolve, reject) {
                  var script = document.createElement('script');
                  script.charset = 'utf-8';
                  script.src = 'https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/glue/1.0.0.36/sdk-glue.js';
                  var timer = setTimeout(function () {
                    reject(new Error('汽水官方登录组件加载超时'));
                  }, 20000);
                  script.onload = function () { clearTimeout(timer); resolve(); };
                  script.onerror = function () {
                    clearTimeout(timer);
                    reject(new Error('汽水官方登录组件无法加载'));
                  };
                  document.head.appendChild(script);
                }).then(function () {
                  window._SdkGlueInit({
                    self: { aid: 386088, pageId: 24554 },
                    bdms: { aid: 386088, paths: ['/passport'] }
                  });
                  var deadline = Date.now() + 20000;
                  function wait() {
                    if (typeof (window.bdms || {}).init === 'function' &&
                        !(window._SdkGlueLoadingMap || {}).bdms) {
                      return Promise.resolve();
                    }
                    if (Date.now() > deadline) {
                      return Promise.reject(
                        new Error('汽水官方登录组件初始化超时'));
                    }
                    return delay(100).then(wait);
                  }
                  return wait();
                }).then(function () {
                  var graphics = {};
                  try {
                    var canvas = document.createElement('canvas');
                    var gl = canvas.getContext('webgl');
                    var ext = gl && gl.getExtension(
                      'WEBGL_debug_renderer_info');
                    if (ext) {
                      graphics = {
                        vendor: gl.getParameter(
                          ext.UNMASKED_VENDOR_WEBGL),
                        renderer: gl.getParameter(
                          ext.UNMASKED_RENDERER_WEBGL) };
                    }
                  } catch (e) {}
                  var storageSize = 0;
                  try {
                    for (var si = 0; si < localStorage.length; si++) {
                      storageSize += (localStorage.getItem(
                        localStorage.key(si)) || '').length;
                    }
                  } catch (e) {}
                  var info = {
                    hardwareConcurrency: navigator.hardwareConcurrency,
                    webdriver: navigator.webdriver === true,
                    chromedriver: typeof window.chromedriver !==
                      'undefined',
                    plugins: (navigator.plugins || []).length,
                    permissions: [],
                    innerHeight: innerHeight, innerWidth: innerWidth,
                    outerHeight: outerHeight, outerWidth: outerWidth,
                    localStorage: { isSupportLStorage: true,
                      size: storageSize, write: true },
                    webgl: graphics,
                    notificationPermission:
                      (window.Notification || {}).permission || 'none',
                    request_host: 'resources',
                    request_pathname: '/main.asar/main.html',
                    browser: { t: String(Date.now()).split('')
                      .reverse().join(''),
                      bit_protocol: 'false', bit_helper: false }
                  };
                  sourceInfo = Array.from(
                    new TextEncoder().encode(JSON.stringify(info)),
                    function (v) { return (v ^ 5).toString(16); }).join('');
                  var options = {
                    aid: 386088, service: 'api.qishui.com', host: api,
                    unionHost: '', union: false, needFid: false, fid: '',
                    migrate_priority: 0
                  };
                  return request('/ttwid/check/', null,
                    JSON.stringify(options), true).then(function (state) {
                    if (!Number.isFinite(Number(state.status_code))) {
                      throw new Error('汽水浏览器会话初始化失败');
                    }
                    if (Number(state.status_code) > 1001) {
                      var next = Object.assign({}, options,
                        { migrate_info: state.migrate_info });
                      return request('/ttwid/register/', null,
                        JSON.stringify(next), true).then(function (reg) {
                        if (Number(reg.status_code) !== 0) {
                          throw new Error('汽水浏览器会话注册失败');
                        }
                      });
                    }
                  });
                });
              }
              var common = null;
              function login() {
                return loadSDK().then(function () {
                  common = {
                    aid: '386088', passport_jssdk_version: '2.4.13',
                    passport_jssdk_type: 'normal', is_from_ttaccountsdk: '1',
                    account_sdk_source: 'web', language: 'zh',
                    is_new_login: '1', is_from_iesaccountsaas: '1',
                    device_platform: 'PC', version_code: '3.7.0',
                    device_id: device.id, did: device.id,
                    install_id: device.install, iid: device.install,
                    biz_trace_id: trace, p_js_v: '2.4.13', p_js_t: 'pro',
                    p_ver: '1.0.29'
                  };
                  var extra = {
                    next: api, need_logo: 'false',
                    need_short_url: 'false', is_new_login: '1'
                  };
                  var qrFields = Object.assign({}, common, extra);
                  if (verifyState.done && verifyState.resendParams) {
                    Object.keys(verifyState.resendParams)
                      .forEach(function (k) {
                        if (!(k in qrFields)) {
                          qrFields[k] =
                            verifyState.resendParams[k];
                        }
                      });
                    qrFields.isResend = 'true';
                  }
                  return request('/passport/web/get_qrcode/',
                    qrFields, undefined)
                  .then(function (value) {
                    var data = checked(value, '取码');
                    var original = new URL(data.qrcode_index_url);
                    var scanToken = original.searchParams.get('token');
                    if (original.origin !== 'https://bff-pc.qishui.com' ||
                        !scanToken || typeof data.token !== 'string') {
                      throw new Error('汽水返回的二维码无效');
                    }
                    var scan = new URL(
                      'https://bff-pc.qishui.com/light/invoke/scan_login');
                    scan.search = String(new URLSearchParams({
                      token: scanToken, os: 'Windows',
                      computer_name: 'Pinely'
                    })).replace(/\+/g, '%20');
                    post({ type: 'qr', url: scan.href });
                    var body = String(new URLSearchParams(
                      Object.assign({}, extra,
                        { is_frontier: 'true', token: data.token })));
                    var deadline = Date.now() + 210000;
                    var challengeExtended = false;
                    var disconnects = 0;
                    var challengePosted = false;
                    function poll() {
                      if (Date.now() >= deadline) {
                        throw new Error('汽水二维码已过期，请刷新二维码重试');
                      }
                      return delay(2000).then(function () {
                        var pollBody = body;
                        var pollCommon = common;
                        if (verifyState.resendParams) {
                          var params = new URLSearchParams(body);
                          Object.keys(verifyState.resendParams)
                            .forEach(function (k) {
                              var v = verifyState.resendParams[k];
                              // Append-only: biz_params must never
                              // overwrite token/next/is_frontier.
                              if (v != null &&
                                  typeof v !== 'object' &&
                                  !params.has(k)) {
                                params.set(k, String(v));
                              }
                            });
                          pollBody = String(params);
                          pollCommon = Object.assign({}, common,
                            { isResend: 'true' });
                        }
                        return request('/passport/web/check_qrconnect/',
                          pollCommon, pollBody);
                      }).then(function (value) {
                        disconnects = 0;
                        var result = checked(value, '扫码轮询');
                        var state = String(result && result.status);
                        if (state === 'confirmed' || state === '3') {
                          post({ type: 'confirmed' });
                          return;
                        }
                        if (state === 'scanned' || state === '2') {
                          post({ type: 'status',
                            text: '已扫码，请在手机上确认', isError: false });
                          return poll();
                        }
                        if (state === 'new' || state === '1') return poll();
                        throw new Error('汽水二维码已失效，请刷新二维码重试');
                      }).catch(function (error) {
                        if (error && error.sodaCode === 2046) {
                          if (!challengeExtended) {
                            challengeExtended = true;
                            deadline = Math.max(deadline,
                              Date.now() + 600000);
                          }
                          // Run the in-page verification first
                          // (pack -> ucWebSecondVerify -> resend
                          // with biz_params/isResend on this same
                          // token). Only if no component can be
                          // rendered, surface the challenge to the
                          // UI once and keep polling in case the
                          // user verifies in the Soda app.
                          if (verifyState.done) {
                            // Verification claimed done (component
                            // or manual tap) but the resend still
                            // answers 2046. Grace of 2 polls for
                            // server-side propagation, then treat
                            // it as not-actually-verified: reset
                            // and re-pack a FRESH ticket from this
                            // 2046's biz_params instead of resending
                            // the old ticket until QR expiry. This
                            // is the detection a manual tap lacks.
                            verifyState.donePolls += 1;
                            if (verifyState.donePolls < 2) {
                              return delay(3000).then(poll);
                            }
                            resetVerifyState('重发仍2046');
                            challengePosted = false;
                            post({ type: 'status',
                              text: '验证还没生效，正在重新打开验证…',
                              isError: false });
                          }
                          return runVerification(
                            error.sodaData || {}, common)
                          .then(function (result) {
                            // 'url': official verify page is up in
                            // native; keep polling this token —
                            // after 已完成验证 the resend carries
                            // biz_params + verify_ticket.
                            if (result !== 'failed') {
                              challengePosted = false;
                            }
                            if (result === 'failed' &&
                                !challengePosted) {
                              challengePosted = true;
                              post({ type: 'challenge2046',
                                stage: error.sodaStage || '扫码轮询',
                                description:
                                  error.sodaDescription || '',
                                verifyUrl: error.sodaVerifyUrl || '',
                                shape: error.sodaShape || '' });
                            }
                            if (result === 'url' &&
                                verifyState.waitDone) {
                              // Pause polling while the verify
                              // page/deep link is open; hammering
                              // check_qrconnect every 3s during
                              // verification burns the challenge.
                              return verifyState.waitDone
                                .then(function () { return poll(); });
                            }
                            return delay(3000).then(poll);
                          });
                        }
                        if ((error instanceof TypeError ||
                             error.name === 'AbortError') &&
                            ++disconnects <= 2) {
                          return poll();
                        }
                        throw error;
                      });
                    }
                    return poll();
                  });
                });
              }
              function startLogin(attempt) {
                return login().catch(function (error) {
                if (error && error.sodaCode === 2046 &&
                    attempt < 2 &&
                    error.sodaStage === '取码') {
                  return runVerification(error.sodaData || {},
                    common || {}).then(function (result) {
                    if (result === 'verified') {
                      return startLogin(attempt + 1);
                    }
                    if (result === 'url' && verifyState.waitDone) {
                      // Verify page is up; only re-ask for a QR
                      // after the user signals completion.
                      return verifyState.waitDone.then(
                        function (done) {
                          if (done) return startLogin(attempt + 1);
                          post({ type: 'challenge2046',
                            stage: error.sodaStage || '',
                            description:
                              error.sodaDescription || '',
                            verifyUrl: error.sodaVerifyUrl || '',
                            shape: error.sodaShape || '' });
                        });
                    }
                    post({ type: 'challenge2046',
                      stage: error.sodaStage || '',
                      description: error.sodaDescription || '',
                      verifyUrl: error.sodaVerifyUrl || '',
                      shape: error.sodaShape || '' });
                  });
                }
                if (error && error.sodaCode === 2046) {
                  post({ type: 'challenge2046',
                    stage: error.sodaStage || '',
                    description: error.sodaDescription || '',
                    verifyUrl: error.sodaVerifyUrl || '',
                    shape: error.sodaShape || '' });
                  return;
                }
                var message = /^汽水/.test(error.message || '')
                  ? error.message
                  : '汽水登录连接中断，请检查网络后刷新二维码重试';
                post({ type: 'error', text: message });
                });
              }
              startLogin(0);
            })();
            </script></body></html>
        """.trimIndent()
    }
}
