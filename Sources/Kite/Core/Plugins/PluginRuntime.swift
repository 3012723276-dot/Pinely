import CryptoKit
import Foundation
import JavaScriptCore

/// Stage 4: sandboxed JavaScript runtime for plugins and lx-music style
/// custom-source scripts.
///
/// Security boundary (plugins are untrusted input):
/// - Each plugin gets its own `JSVirtualMachine` + `JSContext`, confined to
///   a dedicated serial queue. No file-system, keychain, cookie or account
///   objects are exposed; the only host surface is `kite.*` / `lx.*` below.
/// - Network access is a single host fetch: HTTPS only (plain-http URLs
///   and redirect hops are upgraded to https before anything is sent),
///   per-request total deadline (script `timeout`, else 10 s), 2 MB
///   streaming response cap, `Cookie`/`Authorization` request
///   headers stripped.
/// - Every call has a watchdog timeout. A script that never answers (or
///   loops forever) is abandoned — its context is dropped and the next
///   call starts a fresh one — so a bad plugin cannot hang playback.
/// - Script exceptions and failures are logged to the run log and surface
///   as a nil/throw to the caller, which falls back to the next source.
///
/// Host API for native Kite plugins (callback style, Promise also accepted):
/// ```js
/// kite.register({
///   resolveAudioSource(track, quality, callback) {
///     kite.fetch("https://example.com/url?id=" + track.id, null, (err, res) => {
///       if (err) return callback(err);
///       callback(null, { url: JSON.parse(res.body).url });
///     });
///   },
///   search(request, callback) { /* stage 5 */ },
/// });
/// ```
/// lx-music scripts use the familiar `lx.on('request', …)` /
/// `lx.send('inited', …)` / `lx.request(url, options, callback)` surface,
/// reimplemented here from the public convention.
final class PluginRuntime: @unchecked Sendable {
    static let shared = PluginRuntime()

    enum RuntimeError: LocalizedError {
        case scriptUnavailable
        case noHandler(String)
        case timedOut
        case scriptError(String)
        case invalidResult
        case previewRejected(String)

        var errorDescription: String? {
            switch self {
            case .scriptUnavailable: return "Plugin script unavailable"
            case .noHandler(let name): return "Plugin has no \(name) handler"
            case .timedOut: return "Plugin timed out"
            case .scriptError(let message): return message
            case .invalidResult: return "Plugin returned an invalid result"
            case .previewRejected(let why): return why
            }
        }
    }

    /// One declared lx source (`wy`, `tx`, …) from `lx.send('inited', …)`.
    struct LXSourceDeclaration: Equatable {
        var actions: [String] = []
        var qualitys: [String] = []
    }

    private final class Session: @unchecked Sendable {
        let plugin: InstalledPlugin
        let queue = DispatchQueue(label: "kite.plugin.session")
        var context: JSContext?
        var nativeHandlers: [String: JSValue] = [:]
        var lxRequestHandler: JSValue?
        var lxSources: [String: LXSourceDeclaration] = [:]
        var loadError: String?
        var loaded = false
        var isLoading = false
        /// Live JS timers (setTimeout/setInterval), keyed by timer id.
        /// Only touched on `queue`.
        var timers: [Int: DispatchWorkItem] = [:]
        var nextTimerID = 1

        init(plugin: InstalledPlugin) { self.plugin = plugin }
    }

    private let lock = NSLock()
    private var sessions: [String: Session] = [:]
    /// lx scripts walk several fallback lines and verify each
    /// link before answering; 15 s killed healthy slow chains
    /// (and dropped the context), so the watchdog is 30 s.
    private let callTimeout: TimeInterval = 30
    private let fetchTimeout: TimeInterval = 10
    private let maximumFetchBytes = 2 * 1024 * 1024

    private init() {}

    /// Drops a plugin's context (install/update/disable/delete/timeout).
    func invalidate(pluginID: String) {
        lock.lock()
        let session = sessions[pluginID]
        sessions[pluginID] = nil
        lock.unlock()
        // Cancel pending timers so they cannot keep the dropped
        // context (or an interval) alive after invalidation.
        if let session {
            session.queue.async {
                for item in session.timers.values { item.cancel() }
                session.timers.removeAll()
            }
        }
    }

    // MARK: - Public entry points

    /// Resolves a playable URL for `track` through one plugin, or nil when
    /// the plugin cannot serve it. Never throws: failures are logged and
    /// the caller falls through to the next source.
    func resolveAudioSource(plugin: InstalledPlugin, track: Track,
                            quality: AudioQuality) async -> PluginResolvedSource? {
        await resolveAudioSource(plugin: plugin, track: track, quality: quality, script: nil)
    }

    /// Script-injecting variant used by tests; production passes nil and
    /// the script is read from `PluginManager`.
    func resolveAudioSource(plugin: InstalledPlugin, track: Track,
                            quality: AudioQuality,
                            script scriptOverride: String?) async -> PluginResolvedSource? {
        do {
            let session = try await loadedSession(for: plugin, scriptOverride: scriptOverride)
            let urlString: String
            var resultMeta: [String: Any]?
            if plugin.origin == .lxCustomSource {
                let resolved = try await lxMusicURL(session: session, track: track, quality: quality)
                urlString = resolved.url
                resultMeta = resolved.meta
            } else {
                let payload: [String: Any] = [
                    "track": Self.trackPayload(track),
                    "quality": quality.rawValue,
                ]
                let data = try await callNativeHandler(
                    session: session, name: "resolveAudioSource", payload: payload)
                guard let result = try? JSONDecoder().decode(
                    PlatformPlaybackURLResult.self, from: data) else {
                    throw RuntimeError.invalidResult
                }
                urlString = result.url
                resultMeta = (try? JSONSerialization.jsonObject(with: data))
                    as? [String: Any]
            }
            // Plugins routinely return plain-http CDN links (NetEase
            // m801.music.126.net etc.); upgrade to https like the
            // first-party clients do instead of rejecting the result.
            guard let url = Self.upgradedHTTPSURL(from: urlString) else {
                throw RuntimeError.invalidResult
            }
            // User rule: a preview is never played, from any source.
            // Reject trial-marked URLs and results carrying trial
            // flags / a declared stream duration far below the
            // track's, so the caller falls to the next source
            // instead of playing a 30/60 s fragment.
            if PluginPreviewDetector.isPreviewURL(url) {
                throw RuntimeError.previewRejected("插件返回了试听链接")
            }
            if let resultMeta {
                if PluginPreviewDetector.hasPreviewMarker(resultMeta) {
                    throw RuntimeError.previewRejected("插件返回了试听标记")
                }
                let declaredMS = PluginPreviewDetector.declaredDurationMS(resultMeta)
                if PluginPreviewDetector.isPreviewDuration(
                    trackDurationMS: track.durationMS, streamDurationMS: declaredMS) {
                    throw RuntimeError.previewRejected("插件返回了试听时长")
                }
                if PluginPreviewDetector.isDurationMismatch(
                    trackDurationMS: track.durationMS, streamDurationMS: declaredMS) {
                    throw RuntimeError.previewRejected("插件返回的时长与原曲不符")
                }
            }
            return PluginResolvedSource(
                pluginID: plugin.id, displayName: plugin.manifest.name, url: url)
        } catch {
            await log("插件音源失败（\(plugin.manifest.name)）：\(error.localizedDescription)",
                      level: .warning)
            return nil
        }
    }

    /// Stage 5 adapter: calls a native plugin's platform handler and
    /// returns its JSON result for the caller to decode into the
    /// `Platform*Result` models.
    func platformRequest(plugin: InstalledPlugin, capability: PluginCapability,
                         payload: [String: Any]) async throws -> Data {
        let session = try await loadedSession(for: plugin)
        return try await callNativeHandler(
            session: session, name: capability.rawValue, payload: payload)
    }

    /// Declared lx sources for a custom-source script, after loading it.
    /// Used by the plugins UI to show what a script claims to support.
    func lxDeclarations(plugin: InstalledPlugin) async -> [String: LXSourceDeclaration] {
        guard let session = try? await loadedSession(for: plugin) else { return [:] }
        return await withCheckedContinuation { continuation in
            session.queue.async { continuation.resume(returning: session.lxSources) }
        }
    }

    // MARK: - Session loading

    private func loadedSession(for plugin: InstalledPlugin,
                               scriptOverride: String? = nil) async throws -> Session {
        lock.lock()
        let session = sessions[plugin.id] ?? Session(plugin: plugin)
        sessions[plugin.id] = session
        lock.unlock()

        let script: String?
        if let scriptOverride {
            script = scriptOverride
        } else {
            script = await MainActor.run { PluginManager.shared.scriptSource(for: plugin) }
        }
        guard let script else { throw RuntimeError.scriptUnavailable }

        return try await withCheckedThrowingContinuation { continuation in
            session.queue.async {
                if !session.loaded {
                    self.load(session: session, script: script)
                }
                if let loadError = session.loadError {
                    continuation.resume(throwing: RuntimeError.scriptError(loadError))
                } else {
                    continuation.resume(returning: session)
                }
            }
        }
    }

    /// Runs on the session queue.
    private func load(session: Session, script: String) {
        session.loaded = true
        session.isLoading = true
        defer { session.isLoading = false }
        guard let context = JSContext(virtualMachine: JSVirtualMachine()) else {
            session.loadError = "JavaScriptCore unavailable"
            return
        }
        session.context = context
        let pluginName = session.plugin.manifest.name
        context.exceptionHandler = { [weak self, weak session] _, exception in
            let message = exception?.toString() ?? "unknown script error"
            if session?.isLoading == true {
                session?.loadError = session?.loadError ?? message
            }
            Task { await self?.log("插件脚本异常（\(pluginName)）：\(message)", level: .error) }
        }
        installHostAPI(session: session, context: context)
        context.evaluateScript(Self.prelude, withSourceURL: URL(string: "kite://plugin-prelude.js"))
        context.evaluateScript(
            script,
            withSourceURL: URL(string: "kite://plugins/\(session.plugin.id).js"))
        if session.nativeHandlers.isEmpty, session.lxRequestHandler == nil,
           session.loadError == nil {
            session.loadError = "脚本未注册任何处理器（kite.register 或 lx.on）"
        }
    }

    private func installHostAPI(session: Session, context: JSContext) {
        let pluginName = session.plugin.manifest.name

        let logBlock: @convention(block) (String, String) -> Void = { [weak self] level, message in
            let runLevel: RunLogStore.Level = level == "error" ? .error
                : level == "warning" ? .warning : .info
            Task {
                await self?.log("插件（\(pluginName)）：\(message)", level: runLevel)
            }
        }
        let registerBlock: @convention(block) (JSValue) -> Void = { [weak session] handlers in
            guard let session, handlers.isObject else { return }
            for name in ["resolveAudioSource", "search", "playlist", "comments", "lyrics"] {
                if let handler = handlers.objectForKeyedSubscript(name),
                   !handler.isUndefined, !handler.isNull {
                    session.nativeHandlers[name] = handler
                }
            }
        }
        let fetchBlock: @convention(block) (String, JSValue, JSValue) -> Void =
            { [weak self, weak session] url, options, callback in
                guard let self, let session else { return }
                self.performFetch(session: session, urlString: url,
                                  options: options, callback: callback, lxStyle: false)
            }
        let lxRequestBlock: @convention(block) (String, JSValue, JSValue) -> Void =
            { [weak self, weak session] url, options, callback in
                guard let self, let session else { return }
                self.performFetch(session: session, urlString: url,
                                  options: options, callback: callback, lxStyle: true)
            }
        let lxOnBlock: @convention(block) (String, JSValue) -> Void =
            { [weak session] event, handler in
                guard let session, event == "request" else { return }
                session.lxRequestHandler = handler
            }
        let lxSendBlock: @convention(block) (String, JSValue) -> Void =
            { [weak session] event, payload in
                guard let session, event == "inited",
                      let object = payload.toObject() as? [String: Any],
                      let sources = object["sources"] as? [String: Any] else { return }
                for (key, value) in sources {
                    guard let declaration = value as? [String: Any] else { continue }
                    session.lxSources[key] = LXSourceDeclaration(
                        actions: declaration["actions"] as? [String] ?? [],
                        qualitys: declaration["qualitys"] as? [String] ?? [])
                }
            }
        let md5Block: @convention(block) (String) -> String = { input in
            Insecure.MD5.hash(data: Data(input.utf8))
                .map { String(format: "%02x", $0) }.joined()
        }
        // JavaScriptCore has no timers; lx scripts use setTimeout for
        // request races/retries, so the host provides them (the prelude
        // wraps these as the global setTimeout/setInterval/clear*).
        let setTimeoutBlock: @convention(block) (JSValue, Double) -> Int =
            { [weak self, weak session] callback, delayMS in
                guard let self, let session else { return 0 }
                return self.scheduleTimer(session: session, callback: callback,
                                          delayMS: delayMS, repeats: false)
            }
        let setIntervalBlock: @convention(block) (JSValue, Double) -> Int =
            { [weak self, weak session] callback, delayMS in
                guard let self, let session else { return 0 }
                return self.scheduleTimer(session: session, callback: callback,
                                          delayMS: delayMS, repeats: true)
            }
        let clearTimerBlock: @convention(block) (Int) -> Void =
            { [weak session] timerID in
                guard let session else { return }
                session.timers[timerID]?.cancel()
                session.timers[timerID] = nil
            }

        let kite = JSValue(newObjectIn: context)!
        kite.setObject(logBlock, forKeyedSubscript: "log" as NSString)
        kite.setObject(registerBlock, forKeyedSubscript: "register" as NSString)
        kite.setObject(fetchBlock, forKeyedSubscript: "fetch" as NSString)
        kite.setObject(setTimeoutBlock, forKeyedSubscript: "__setTimeout" as NSString)
        kite.setObject(setIntervalBlock, forKeyedSubscript: "__setInterval" as NSString)
        kite.setObject(clearTimerBlock, forKeyedSubscript: "__clearTimer" as NSString)
        context.setObject(kite, forKeyedSubscript: "kite" as NSString)

        let lx = JSValue(newObjectIn: context)!
        lx.setObject(lxOnBlock, forKeyedSubscript: "on" as NSString)
        lx.setObject(lxSendBlock, forKeyedSubscript: "send" as NSString)
        lx.setObject(lxRequestBlock, forKeyedSubscript: "request" as NSString)
        lx.setObject(md5Block, forKeyedSubscript: "__md5" as NSString)
        context.setObject(lx, forKeyedSubscript: "lx" as NSString)
    }

    /// Schedules a JS timer callback on the session queue (the only
    /// queue allowed to touch the context). Called from JS, so already
    /// on that queue. Delays are clamped so a script cannot park a
    /// timer (and the context it retains) forever or spin an interval.
    private func scheduleTimer(session: Session, callback: JSValue,
                               delayMS: Double, repeats: Bool) -> Int {
        let timerID = session.nextTimerID
        session.nextTimerID += 1
        let clampedMS = min(max(delayMS.isFinite ? delayMS : 0, repeats ? 10 : 0), 120_000)
        func arm() {
            let item = DispatchWorkItem { [weak session] in
                guard let session else { return }
                if repeats {
                    // Cleared (or invalidated) while queued: stay dead.
                    guard session.timers[timerID] != nil else { return }
                    _ = callback.call(withArguments: [])
                    // The callback may have cleared itself.
                    if session.timers[timerID] != nil { arm() }
                } else {
                    session.timers[timerID] = nil
                    _ = callback.call(withArguments: [])
                }
            }
            session.timers[timerID] = item
            session.queue.asyncAfter(deadline: .now() + clampedMS / 1000, execute: item)
        }
        arm()
        return timerID
    }

    /// JS prelude: console forwarding, lx constants and the small
    /// `lx.utils.buffer` surface custom-source scripts commonly use.
    private static let prelude = """
    globalThis.console = {
      log: (...a) => kite.log('info', a.map(String).join(' ')),
      warn: (...a) => kite.log('warning', a.map(String).join(' ')),
      error: (...a) => kite.log('error', a.map(String).join(' ')),
    };
    globalThis.setTimeout = (callback, delay, ...args) =>
      kite.__setTimeout(() => callback(...args), Number(delay) || 0);
    globalThis.setInterval = (callback, delay, ...args) =>
      kite.__setInterval(() => callback(...args), Number(delay) || 0);
    globalThis.clearTimeout = (id) => kite.__clearTimer(Number(id) || 0);
    globalThis.clearInterval = (id) => kite.__clearTimer(Number(id) || 0);
    globalThis.setImmediate = (callback, ...args) =>
      kite.__setTimeout(() => callback(...args), 0);
    globalThis.clearImmediate = (id) => kite.__clearTimer(Number(id) || 0);
    lx.EVENT_NAMES = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' };
    lx.version = '2.0.0';
    lx.env = 'mobile';
    (() => {
      const b64chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
      function bytesToBase64(bytes) {
        let out = '';
        for (let i = 0; i < bytes.length; i += 3) {
          const a = bytes[i], b = bytes[i + 1], c = bytes[i + 2];
          out += b64chars[a >> 2];
          out += b64chars[((a & 3) << 4) | ((b ?? 0) >> 4)];
          out += b === undefined ? '=' : b64chars[((b & 15) << 2) | ((c ?? 0) >> 6)];
          out += c === undefined ? '=' : b64chars[c & 63];
        }
        return out;
      }
      function base64ToBytes(text) {
        const clean = String(text).replace(/[^A-Za-z0-9+/=]/g, '');
        const bytes = [];
        for (let i = 0; i < clean.length; i += 4) {
          const a = b64chars.indexOf(clean[i]), b = b64chars.indexOf(clean[i + 1]);
          const c = b64chars.indexOf(clean[i + 2]), d = b64chars.indexOf(clean[i + 3]);
          bytes.push((a << 2) | (b >> 4));
          if (clean[i + 2] !== '=') bytes.push(((b & 15) << 4) | (c >> 2));
          if (clean[i + 3] !== '=') bytes.push(((c & 3) << 6) | d);
        }
        return bytes;
      }
      function utf8Bytes(text) {
        const encoded = unescape(encodeURIComponent(String(text)));
        return Array.from(encoded, ch => ch.charCodeAt(0));
      }
      function bytesToUtf8(bytes) {
        return decodeURIComponent(escape(String.fromCharCode(...bytes)));
      }
      function makeBuffer(bytes) {
        return {
          toString(encoding) {
            if (encoding === 'base64') return bytesToBase64(bytes);
            if (encoding === 'hex') return bytes.map(b => b.toString(16).padStart(2, '0')).join('');
            return bytesToUtf8(bytes);
          },
        };
      }
      // JavaScriptCore lacks atob/btoa too; scripts use them for
      // base64 of binary strings.
      globalThis.btoa = (text) => {
        const bytes = Array.from(String(text), ch => {
          const code = ch.charCodeAt(0);
          if (code > 255) throw new Error('btoa: character out of range');
          return code;
        });
        return bytesToBase64(bytes);
      };
      globalThis.atob = (text) =>
        String.fromCharCode(...base64ToBytes(text));
      lx.utils = {
        buffer: {
          from(input, encoding) {
            if (Array.isArray(input)) return makeBuffer(input);
            if (encoding === 'base64') return makeBuffer(base64ToBytes(input));
            if (encoding === 'hex') {
              const bytes = [];
              const text = String(input);
              for (let i = 0; i + 1 < text.length; i += 2) bytes.push(parseInt(text.substr(i, 2), 16));
              return makeBuffer(bytes);
            }
            return makeBuffer(utf8Bytes(input));
          },
          bufToString(buf, encoding) { return buf.toString(encoding); },
        },
        crypto: {
          md5(text) { return lx.__md5(String(text)); },
          aesEncrypt() { throw new Error('aesEncrypt is not supported by Kite plugins'); },
          rsaEncrypt() { throw new Error('rsaEncrypt is not supported by Kite plugins'); },
        },
      };
    })();
    """

    // MARK: - Host fetch

    /// Plain-http URLs (plugin fetch targets, returned CDN links,
    /// redirect hops) are upgraded to https instead of refused: lx
    /// scripts routinely embed `http://` endpoints whose hosts serve
    /// the same path over TLS. Any other scheme is rejected.
    private static func upgradedHTTPSURL(from raw: String) -> URL? {
        var components = URLComponents(
            string: raw.trimmingCharacters(in: .whitespacesAndNewlines))
        if components?.scheme?.lowercased() == "http" {
            components?.scheme = "https"
            // An explicit :80 would point TLS at the plain-http port.
            if components?.port == 80 { components?.port = nil }
        }
        guard let url = components?.url,
              url.scheme?.lowercased() == "https", url.host != nil else {
            return nil
        }
        return url
    }

    /// Shared host-fetch session. One session for every plugin
    /// fetch (connection reuse across the many small requests a
    /// fallback chain makes — a fresh session per fetch paid a
    /// TLS handshake every time and chains timed out), no cookie
    /// jar for scripts to ride on. Responses stream through the
    /// delegate so an over-cap body is cut off as soon as it
    /// crosses the cap instead of downloading in full first:
    /// lx precheck/probe requests ask for `Range: bytes=0-511`,
    /// but CDNs that ignore Range returned the whole song, and
    /// several of those in parallel saturated the link until
    /// the real API requests timed out with them.
    private final class FetchSession: NSObject,
        URLSessionDataDelegate, @unchecked Sendable {
        static let shared = FetchSession()

        private final class State {
            var response: HTTPURLResponse?
            var data = Data()
            let maximumBytes: Int
            /// Range requests only need status/headers (plus a
            /// body sniff); deliver once this many bytes arrived
            /// even if the server ignored the Range header.
            let partialLimit: Int?
            let completion: (Data?, HTTPURLResponse?, Error?) -> Void
            var deadline: DispatchWorkItem?
            var finished = false

            init(maximumBytes: Int, partialLimit: Int?,
                 completion: @escaping (Data?, HTTPURLResponse?, Error?) -> Void) {
                self.maximumBytes = maximumBytes
                self.partialLimit = partialLimit
                self.completion = completion
            }
        }

        private let lock = NSLock()
        private var states: [Int: State] = [:]
        private lazy var session: URLSession = {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.httpCookieStorage = nil
            configuration.httpShouldSetCookies = false
            configuration.httpMaximumConnectionsPerHost = 8
            return URLSession(configuration: configuration,
                              delegate: self, delegateQueue: nil)
        }()

        func fetch(_ request: URLRequest, timeout: TimeInterval,
                   maximumBytes: Int, partialLimit: Int?,
                   completion: @escaping (Data?, HTTPURLResponse?, Error?) -> Void) {
            let task = session.dataTask(with: request)
            let state = State(maximumBytes: maximumBytes,
                              partialLimit: partialLimit,
                              completion: completion)
            lock.lock()
            states[task.taskIdentifier] = state
            lock.unlock()
            // Total deadline, not just URLRequest's idle timeout:
            // a trickling whole-song download used to hold a
            // fetch (and the plugin chain behind it) far past
            // the timeout the script asked for.
            let deadline = DispatchWorkItem { [weak self, weak task] in
                task?.cancel()
                self?.finish(taskID: task?.taskIdentifier ?? -1,
                             data: nil,
                             error: NSError(
                                domain: NSURLErrorDomain,
                                code: NSURLErrorTimedOut,
                                userInfo: [NSLocalizedDescriptionKey: "请求超时"]))
            }
            state.deadline = deadline
            DispatchQueue.global(qos: .utility)
                .asyncAfter(deadline: .now() + timeout, execute: deadline)
            task.resume()
        }

        private func finish(taskID: Int, data: Data?, error: Error?) {
            lock.lock()
            guard let state = states[taskID], !state.finished else {
                lock.unlock()
                return
            }
            state.finished = true
            states[taskID] = nil
            lock.unlock()
            state.deadline?.cancel()
            state.completion(data, state.response, error)
        }

        private func state(for task: URLSessionTask) -> State? {
            lock.lock()
            defer { lock.unlock() }
            return states[task.taskIdentifier]
        }

        // Upgrades http redirect hops to https so a fetch that
        // started (after upgrading) on https cannot be bounced
        // back to plain http mid-chain; non-http(s) hops stop
        // the redirect.
        func urlSession(
            _ session: URLSession, task: URLSessionTask,
            willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest,
            completionHandler: @escaping (URLRequest?) -> Void
        ) {
            guard let target = request.url,
                  let upgraded = PluginRuntime.upgradedHTTPSURL(
                      from: target.absoluteString) else {
                completionHandler(nil)
                return
            }
            var next = request
            next.url = upgraded
            completionHandler(next)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                        didReceive response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
            state(for: dataTask)?.response = response as? HTTPURLResponse
            completionHandler(.allow)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                        didReceive data: Data) {
            guard let state = state(for: dataTask), !state.finished else { return }
            state.data.append(data)
            if let partialLimit = state.partialLimit,
               state.data.count >= partialLimit {
                let partial = state.data.prefix(partialLimit)
                finish(taskID: dataTask.taskIdentifier,
                       data: Data(partial), error: nil)
                dataTask.cancel()
            } else if state.data.count > state.maximumBytes {
                finish(taskID: dataTask.taskIdentifier, data: nil,
                       error: NSError(
                        domain: "PluginRuntime", code: 1,
                        userInfo: [NSLocalizedDescriptionKey: "Response too large"]))
                dataTask.cancel()
            }
        }

        func urlSession(_ session: URLSession, task: URLSessionTask,
                        didCompleteWithError error: Error?) {
            guard let state = state(for: task) else { return }
            if let error {
                finish(taskID: task.taskIdentifier, data: nil, error: error)
            } else {
                finish(taskID: task.taskIdentifier,
                       data: state.data, error: nil)
            }
        }
    }

    /// Runs the host fetch (http upgraded to https, see
    /// `upgradedHTTPSURL`); the JS callback fires back on the
    /// session queue. `lxStyle` answers in the lx shape
    /// `{statusCode, headers, body}` with JSON bodies pre-parsed.
    private func performFetch(session: Session, urlString: String,
                              options: JSValue, callback: JSValue, lxStyle: Bool) {
        func fail(_ message: String) {
            session.queue.async {
                // lx scripts expect an Error (`err.message`); a bare
                // string made every failure log "undefined" (星海's
                // httpFetch rejects with err, then reads e.message).
                let error = JSValue(newErrorFromMessage: message,
                                    in: callback.context)!
                _ = callback.call(withArguments: [error, NSNull()])
            }
        }
        guard let url = Self.upgradedHTTPSURL(from: urlString) else {
            fail("Only http/https URLs are allowed")
            return
        }
        let optionsObject = options.isObject ? options.toObject() as? [String: Any] : nil
        // lx scripts pass `timeout` (ms) per request; honour it
        // within sane bounds instead of always cutting at 10 s.
        let requestedTimeout = (optionsObject?["timeout"] as? NSNumber)?.doubleValue
        let effectiveTimeout = requestedTimeout.map {
            min(max($0 > 100 ? $0 / 1000 : $0, 1), 30)
        } ?? fetchTimeout
        var request = URLRequest(url: url, timeoutInterval: effectiveTimeout)
        request.httpMethod = (optionsObject?["method"] as? String)?.uppercased() ?? "GET"
        if let headers = optionsObject?["headers"] as? [String: Any] {
            for (key, value) in headers {
                let lower = key.lowercased()
                // Never forward credential-shaped headers from a script.
                guard lower != "cookie", lower != "authorization" else { continue }
                request.setValue(String(describing: value), forHTTPHeaderField: key)
            }
        }
        if let body = optionsObject?["body"] as? String {
            request.httpBody = Data(body.utf8)
        } else if let body = optionsObject?["form"] as? [String: Any] {
            request.httpBody = Data(Self.formEncoded(body).utf8)
            if request.value(forHTTPHeaderField: "Content-Type") == nil {
                request.setValue("application/x-www-form-urlencoded",
                                 forHTTPHeaderField: "Content-Type")
            }
        }

        // Range requests (lx precheck/probe) only need the
        // status and headers; if the server ignores Range and
        // streams the whole song, deliver early instead of
        // downloading it all (see FetchSession).
        var partialLimit: Int?
        if let range = request.value(forHTTPHeaderField: "Range") {
            partialLimit = 256 * 1024
            let parts = range.replacingOccurrences(of: "bytes=", with: "")
                .split(separator: "-")
            if parts.count == 2, let start = Int(parts[0]),
               let end = Int(parts[1]), end >= start {
                partialLimit = min(maximumFetchBytes,
                                   max(256 * 1024, end - start + 1))
            }
        }
        FetchSession.shared.fetch(
            request, timeout: effectiveTimeout,
            maximumBytes: maximumFetchBytes,
            partialLimit: partialLimit
        ) { data, response, error in
            if let error {
                fail(error.localizedDescription)
                return
            }
            guard let http = response,
                  http.url?.scheme?.lowercased() == "https" else {
                fail("Invalid response")
                return
            }
            let bodyData = data ?? Data()
            let bodyText = String(data: bodyData, encoding: .utf8) ?? ""
            session.queue.async {
                if lxStyle {
                    var body: Any = bodyText
                    if let parsed = try? JSONSerialization.jsonObject(with: bodyData) {
                        body = parsed
                    }
                    let result: [String: Any] = [
                        "statusCode": http.statusCode,
                        "headers": http.allHeaderFields.reduce(into: [String: Any]()) {
                            $0[String(describing: $1.key)] = String(describing: $1.value)
                        },
                        "body": body,
                    ]
                    _ = callback.call(withArguments: [NSNull(), result])
                } else {
                    let result: [String: Any] = [
                        "status": http.statusCode,
                        "body": bodyText,
                    ]
                    _ = callback.call(withArguments: [NSNull(), result])
                }
            }
        }
    }

    private static func formEncoded(_ fields: [String: Any]) -> String {
        fields.map { key, value in
            let encodedKey = key.addingPercentEncoding(
                withAllowedCharacters: .alphanumerics) ?? key
            let encodedValue = String(describing: value).addingPercentEncoding(
                withAllowedCharacters: .alphanumerics) ?? ""
            return "\(encodedKey)=\(encodedValue)"
        }.joined(separator: "&")
    }

    // MARK: - Handler invocation

    /// One-shot continuation guard so timeout and callback cannot both win.
    private final class ResumeOnce {
        private let lock = NSLock()
        private var resumed = false
        func claim() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            if resumed { return false }
            resumed = true
            return true
        }
    }

    private func callNativeHandler(session: Session, name: String,
                                   payload: [String: Any]) async throws -> Data {
        let once = ResumeOnce()
        return try await withCheckedThrowingContinuation { continuation in
            scheduleTimeout(session: session, once: once) {
                continuation.resume(throwing: RuntimeError.timedOut)
            }
            session.queue.async {
                guard let handler = session.nativeHandlers[name] else {
                    if once.claim() {
                        continuation.resume(throwing: RuntimeError.noHandler(name))
                    }
                    return
                }
                let callback: @convention(block) (JSValue, JSValue) -> Void = { error, result in
                    guard once.claim() else { return }
                    if !error.isNull, !error.isUndefined {
                        continuation.resume(
                            throwing: RuntimeError.scriptError(error.toString() ?? "plugin error"))
                    } else if let data = Self.jsonData(from: result) {
                        continuation.resume(returning: data)
                    } else {
                        continuation.resume(throwing: RuntimeError.invalidResult)
                    }
                }
                // Handlers receive one request object (track/quality merged
                // in for resolveAudioSource) plus the callback.
                var request = payload
                if name == "resolveAudioSource",
                   let track = payload["track"] as? [String: Any] {
                    request = track
                    request["quality"] = payload["quality"]
                }
                let returned = handler.call(withArguments: [request, callback])
                self.settle(returned: returned, once: once, continuation: continuation)
            }
        }
    }

    /// Handles handlers that return a value or a Promise instead of (or in
    /// addition to) using the callback. Runs on the session queue.
    private func settle(returned: JSValue?, once: ResumeOnce,
                        continuation: CheckedContinuation<Data, Error>) {
        guard let returned, !returned.isUndefined, !returned.isNull else { return }
        if let then = returned.objectForKeyedSubscript("then"), then.isObject || !then.isUndefined,
           returned.isObject {
            let onFulfilled: @convention(block) (JSValue) -> Void = { value in
                guard once.claim() else { return }
                if let data = Self.jsonData(from: value) {
                    continuation.resume(returning: data)
                } else {
                    continuation.resume(throwing: RuntimeError.invalidResult)
                }
            }
            let onRejected: @convention(block) (JSValue) -> Void = { error in
                guard once.claim() else { return }
                continuation.resume(
                    throwing: RuntimeError.scriptError(error.toString() ?? "plugin error"))
            }
            _ = returned.invokeMethod("then", withArguments: [onFulfilled, onRejected])
        } else if let data = Self.jsonData(from: returned), once.claim() {
            continuation.resume(returning: data)
        }
    }

    private func lxMusicURL(session: Session, track: Track,
                            quality: AudioQuality) async throws
        -> (url: String, meta: [String: Any]?) {
        let once = ResumeOnce()
        return try await withCheckedThrowingContinuation { continuation in
            scheduleTimeout(session: session, once: once) {
                continuation.resume(throwing: RuntimeError.timedOut)
            }
            session.queue.async {
                guard let handler = session.lxRequestHandler else {
                    if once.claim() {
                        continuation.resume(throwing: RuntimeError.noHandler("lx request"))
                    }
                    return
                }
                // Ask the script for the track's own platform first
                // (wy 网易云 / tx QQ / qs 汽水 / kw 酷我 / kg 酷狗 /
                // mg 咪咕): always asking wy made QQ/汽水 tracks
                // resolve through the wrong catalogue (or fail on a
                // synthetic id). Fall back through the other
                // declared sources offering musicUrl.
                let declared = session.lxSources
                let preferred = Self.lxSourceKey(for: track)
                let fallbackOrder = [preferred, "wy", "tx", "qs", "kw", "kg", "mg"]
                let sourceKey = fallbackOrder.first {
                    declared[$0]?.actions.contains("musicUrl") == true
                } ?? fallbackOrder.first { declared[$0] != nil }
                    ?? declared.first(where: {
                        $0.value.actions.contains("musicUrl")
                    })?.key ?? preferred
                let declaredQualitys = declared[sourceKey]?.qualitys ?? []
                let lxQuality = LXQuality.bestMatch(for: quality, declared: declaredQualitys)
                let request: [String: Any] = [
                    "action": "musicUrl",
                    "source": sourceKey,
                    "info": [
                        "type": lxQuality,
                        "musicInfo": Self.lxMusicInfo(track, source: sourceKey,
                                                  qualitys: declaredQualitys),
                    ],
                ]
                let returned = handler.call(withArguments: [request])
                guard let returned, !returned.isUndefined, !returned.isNull else {
                    if once.claim() {
                        continuation.resume(throwing: RuntimeError.invalidResult)
                    }
                    return
                }
                if returned.isString {
                    if once.claim() {
                        continuation.resume(returning: (returned.toString(), nil))
                    }
                    return
                }
                let onFulfilled: @convention(block) (JSValue) -> Void = { value in
                    guard once.claim() else { return }
                    if value.isString, let url = value.toString() {
                        continuation.resume(returning: (url, nil))
                    } else if let object = value.toObject() as? [String: Any],
                              let url = (object["url"] as? String)
                                ?? ((object["data"] as? [String: Any])?["url"] as? String) {
                        continuation.resume(returning: (url, object))
                    } else {
                        continuation.resume(throwing: RuntimeError.invalidResult)
                    }
                }
                let onRejected: @convention(block) (JSValue) -> Void = { error in
                    guard once.claim() else { return }
                    let message = error.isObject
                        ? (error.objectForKeyedSubscript("message")?.toString() ?? "lx source error")
                        : (error.toString() ?? "lx source error")
                    continuation.resume(throwing: RuntimeError.scriptError(message))
                }
                _ = returned.invokeMethod("then", withArguments: [onFulfilled, onRejected])
            }
        }
    }

    private func scheduleTimeout(session: Session, once: ResumeOnce,
                                 onTimeout: @escaping () -> Void) {
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + callTimeout) {
            [weak self] in
            guard once.claim() else { return }
            // Only abandon the context when the script is
            // actually wedged (its queue no longer runs work).
            // A merely slow async chain keeps its context: the
            // promise can still settle and populate the
            // script's own cache, and the next track does not
            // pay a full script reload + token refetch (the
            // 472 KB 七零喵 script timed out, was dropped, and
            // started cold on every grey track).
            let probe = DispatchSemaphore(value: 0)
            session.queue.async { probe.signal() }
            if probe.wait(timeout: .now() + 0.5) == .timedOut {
                self?.invalidate(pluginID: session.plugin.id)
            }
            onTimeout()
        }
    }

    private static func jsonData(from value: JSValue) -> Data? {
        if value.isString, let string = value.toString() {
            // A bare string is treated as a playback URL for convenience.
            return try? JSONSerialization.data(withJSONObject: ["url": string])
        }
        guard let object = value.toObject(),
              JSONSerialization.isValidJSONObject(object) else { return nil }
        return try? JSONSerialization.data(withJSONObject: object)
    }

    /// lx source key for the track's own platform.
    private static func lxSourceKey(for track: Track) -> String {
        switch track.platformRef?.platformID {
        case "qqmusic", "qq", "tx": return "tx"
        case "qishui", "soda", "qs": return "qs"
        case "kuwo", "kw": return "kw"
        case "kugou", "kg": return "kg"
        case "migu", "mg": return "mg"
        default: return "wy"
        }
    }

    private static func trackPayload(_ track: Track) -> [String: Any] {
        var payload: [String: Any] = [
            "id": track.platformRef?.trackID ?? String(track.id),
            "name": track.name,
            "artist": track.artistNames,
            "artists": track.artists.map(\.name),
            "album": track.album.name,
            "albumId": track.platformRef?.extra?["albumID"] ?? String(track.album.id),
            "durationMS": track.durationMS,
            "duration": track.durationMS / 1000,
            "platform": track.platformRef?.platformID ?? "netease",
            "source": lxSourceKey(for: track),
        ]
        if let cover = track.platformRef?.coverURL ?? track.album.picUrl {
            payload["img"] = cover
            payload["pic"] = cover
        }
        return payload
    }

    private static func lxMusicInfo(_ track: Track, source: String,
                                    qualitys: [String] = []) -> [String: Any] {
        // Real platform id, never the synthetic negative hash a
        // platform track carries in `track.id` — scripts keyed on
        // songmid (QQ mid / 汽水 id) could not resolve it.
        let songmid = track.platformRef?.trackID ?? String(track.id)
        // 酷狗 scripts key on `hash`; same value until a real
        // hash is known, matching lx-music's own fallback.
        let hash = track.platformRef?.extra?["hash"]
            ?? track.platformRef?.extra?["mainHash"] ?? songmid
        let seconds = track.durationMS / 1000
        var info: [String: Any] = [
            "songmid": songmid,
            "hash": hash,
            "name": track.name,
            "singer": track.artistNames,
            "albumName": track.album.name,
            "albumId": track.platformRef?.extra?["albumID"]
                ?? String(track.album.id),
            "album_id": track.platformRef?.extra?["albumID"]
                ?? String(track.album.id),
            "albumMid": track.platformRef?.extra?["albumID"] ?? "",
            // lx convention: interval is "m:ss"; duration seconds
            // for scripts that read that instead.
            "interval": String(format: "%d:%02d", seconds / 60, seconds % 60),
            "duration": seconds,
            "durationMS": track.durationMS,
            "source": source,
        ]
        if let cover = track.platformRef?.coverURL ?? track.album.picUrl {
            info["img"] = cover
            info["pic"] = cover
        }
        if let mediaMid = track.platformRef?.extra?["mediaMid"] {
            info["mediaMid"] = mediaMid
            info["strMediaMid"] = mediaMid
        }
        if !qualitys.isEmpty {
            info["types"] = qualitys.map { ["type": $0] }
            // Per-quality entries carry the hash: 酷狗 lines read
            // `_types[quality].hash` (星海 kg sends it as `hash`
            // alongside `mainHash`) and an empty dict dropped it.
            info["_types"] = Dictionary(
                uniqueKeysWithValues: qualitys.map { ($0, ["hash": hash]) })
        }
        return info
    }

    private func log(_ message: String, level: RunLogStore.Level) async {
        await MainActor.run {
            RunLogStore.shared.log(message, level: level, category: "plugin")
        }
    }
}

/// Kite quality → lx-music quality keys, and picking the best declared
/// quality that does not exceed what the user asked for.
enum LXQuality {
    /// Ladder including the tiers scripts actually declare above
    /// flac (星海: hires/spatial/atmos/atmos_plus/master; Dialen
    /// wy: hires). The old ladder stopped at flac24bit, so those
    /// declarations were filtered out and a Hi-Res request always
    /// degraded to flac. Spatial/atmos rank below hires so a
    /// Hi-Res request picks hires over a multichannel tier, while
    /// an atmos request still lands on atmos/spatial.
    static let ordered = [
        "128k", "192k", "320k", "flac", "flac24bit",
        "spatial", "atmos", "atmos_plus", "hires",
        "jyeffect", "sky", "master", "jymaster",
    ]

    static func lxQuality(for quality: AudioQuality) -> String {
        switch quality {
        case .standard, .nac: return "128k"
        case .higher: return "192k"
        case .exhigh: return "320k"
        case .lossless: return "flac"
        case .hires: return "hires"
        case .zhenpin: return "master"
        case .atmos: return "atmos"
        }
    }

    static func bestMatch(for quality: AudioQuality, declared: [String]) -> String {
        let wanted = lxQuality(for: quality)
        guard !declared.isEmpty else { return wanted }
        let wantedRank = ordered.firstIndex(of: wanted) ?? ordered.count - 1
        let candidates = declared.filter { ordered.contains($0) }
        guard !candidates.isEmpty else { return declared[0] }
        let atOrBelow = candidates.filter {
            (ordered.firstIndex(of: $0) ?? 0) <= wantedRank
        }
        if let best = atOrBelow.max(by: {
            (ordered.firstIndex(of: $0) ?? 0) < (ordered.firstIndex(of: $1) ?? 0)
        }) {
            return best
        }
        return candidates.min(by: {
            (ordered.firstIndex(of: $0) ?? 0) < (ordered.firstIndex(of: $1) ?? 0)
        }) ?? wanted
    }
}

/// Recognises previews so grey-track resolution skips a source
/// instead of playing a trial fragment (user rule: a preview is
/// never played, from any source). Ported from the Android
/// `PreviewDetector`: URL path/query markers, trial fields in the
/// result object, and a declared stream duration far below (or
/// far above) the track's. Signed-token query *values* are not
/// scanned, so a random token containing "trial" cannot
/// false-positive.
enum PluginPreviewDetector {
    private static let pathMarkers = [
        "preview", "trial", "audition", "tryout", "shiting",
        "try-listen", "trylisten", "free-trial", "freetrial", "free_trial",
        "/sample", "sample_", "_sample", "-sample",
        "_30s", "-30s", "/30s/", "30s.",
        "_60s", "-60s", "/60s/", "60s.",
    ]
    private static let queryMarkerKeys: Set<String> = [
        "ispreview", "preview", "istrial", "trial", "freetrial",
        "isfreetrial", "trylisten", "audition", "isaudition",
    ]
    private static let truthyValues: Set<String> = ["1", "true", "yes", "y"]
    private static let markerFieldKeys: Set<String> = [
        "ispreview", "previewonly", "preview",
        "istrial", "trialonly", "trial",
        "isfreetrial", "freetrial", "freetrialinfo",
        "isaudition", "auditiononly", "audition",
        "istrylisten", "trylisten",
    ]

    private static func normalized(_ key: String) -> String {
        key.lowercased().filter { $0.isLetter || $0.isNumber }
    }

    static func isPreviewURL(_ url: URL) -> Bool {
        let path = url.path.lowercased()
        if pathMarkers.contains(where: { path.contains($0) }) { return true }
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        for item in components?.queryItems ?? [] {
            let key = normalized(item.name)
            let value = (item.value ?? "").lowercased()
            if queryMarkerKeys.contains(key), truthyValues.contains(value) {
                return true
            }
            if ["type", "playtype", "listentype"].contains(key),
               ["preview", "trial", "audition", "try"].contains(value) {
                return true
            }
        }
        return false
    }

    static func hasPreviewMarker(_ object: [String: Any], depth: Int = 0) -> Bool {
        for (key, value) in object {
            let normalizedKey = normalized(key)
            if markerFieldKeys.contains(normalizedKey), isTruthyMarker(value) {
                return true
            }
            if ["type", "playtype", "listentype"].contains(normalizedKey),
               let text = value as? String,
               ["preview", "trial", "audition", "try"].contains(text.lowercased()) {
                return true
            }
            if depth < 2 {
                if let nested = value as? [String: Any],
                   hasPreviewMarker(nested, depth: depth + 1) { return true }
                if let array = value as? [[String: Any]],
                   array.contains(where: { hasPreviewMarker($0, depth: depth + 1) }) {
                    return true
                }
            }
        }
        return false
    }

    private static func isTruthyMarker(_ value: Any) -> Bool {
        switch value {
        case let flag as Bool: return flag
        case let number as NSNumber: return number.doubleValue != 0
        case let text as String: return truthyValues.contains(text.lowercased())
        case let dict as [String: Any]: return !dict.isEmpty
        case let array as [Any]: return !array.isEmpty
        default: return false
        }
    }

    static func declaredDurationMS(_ object: [String: Any], depth: Int = 0) -> Int? {
        var nested: [String: Any]?
        for (key, value) in object {
            let normalizedKey = normalized(key)
            let number = (value as? NSNumber)?.doubleValue
                ?? (value as? String).flatMap(Double.init)
            if let number, number > 0 {
                switch normalizedKey {
                case "durationms", "streamdurationms", "playdurationms":
                    return Int(number)
                case "duration", "streamduration", "playduration", "interval":
                    return number >= 10_000 ? Int(number) : Int(number * 1000)
                default:
                    break
                }
            }
            if nested == nil, ["data", "result", "info"].contains(normalizedKey),
               let dict = value as? [String: Any] {
                nested = dict
            }
        }
        if depth < 2, let nested {
            return declaredDurationMS(nested, depth: depth + 1)
        }
        return nil
    }

    static func isPreviewDuration(trackDurationMS: Int,
                                  streamDurationMS: Int?) -> Bool {
        guard let streamDurationMS, streamDurationMS > 0,
              trackDurationMS > 0,
              trackDurationMS - streamDurationMS > 12_000 else { return false }
        return streamDurationMS < trackDurationMS * 85 / 100
    }

    static func isDurationMismatch(trackDurationMS: Int,
                                   streamDurationMS: Int?) -> Bool {
        guard let streamDurationMS, streamDurationMS > 0,
              trackDurationMS > 0 else { return false }
        return streamDurationMS > trackDurationMS * 160 / 100
            && streamDurationMS - trackDurationMS > 90_000
    }
}
