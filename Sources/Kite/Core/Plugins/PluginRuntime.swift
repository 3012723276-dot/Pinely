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
/// One-shot continuation gate: result, timeout and task
/// cancellation race to finish a plugin call; exactly one wins.
/// Cancellation may land before the continuation exists, so the
/// gate remembers it and `install` resumes with
/// `CancellationError` instead of leaking a hung call.
private final class PluginContinuationGate<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<T, Error>?
    private var finished = false
    private var cancelRequested = false
    private var finishedEarly = false

    var didFinishEarly: Bool {
        lock.lock()
        defer { lock.unlock() }
        return finishedEarly
    }

    func install(_ continuation: CheckedContinuation<T, Error>) {
        lock.lock()
        if cancelRequested {
            finished = true
            lock.unlock()
            continuation.resume(throwing: CancellationError())
            return
        }
        self.continuation = continuation
        lock.unlock()
    }

    /// Claims the single resume slot. Returns the continuation
    /// to resume (nil when cancellation beat `install`, in
    /// which case install resumes it), or nil with
    /// `claimed == false` when somebody already finished.
    func claim(early: Bool = false)
        -> (claimed: Bool, continuation: CheckedContinuation<T, Error>?) {
        lock.lock()
        defer { lock.unlock() }
        if finished { return (false, nil) }
        finished = true
        if early { finishedEarly = true }
        let continuation = self.continuation
        self.continuation = nil
        return (true, continuation)
    }

    @discardableResult
    func resume(returning value: T) -> Bool {
        let (claimed, continuation) = claim()
        continuation?.resume(returning: value)
        return claimed
    }

    @discardableResult
    func resume(throwing error: Error) -> Bool {
        let (claimed, continuation) = claim()
        continuation?.resume(throwing: error)
        return claimed
    }

    /// Marks cancellation and claims the slot; the caller runs
    /// its cleanup only when `claimed` is true, so cancelling
    /// an already-finished call never kills the next call's work.
    func cancel() -> (claimed: Bool, continuation: CheckedContinuation<T, Error>?) {
        lock.lock()
        cancelRequested = true
        if finished {
            lock.unlock()
            return (false, nil)
        }
        finished = true
        finishedEarly = true
        let continuation = self.continuation
        self.continuation = nil
        lock.unlock()
        return (true, continuation)
    }
}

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
        /// Hash of the exact script this session loaded; a
        /// wedged session quarantines this hash so the same
        /// script is never reloaded into a fresh spinning
        /// thread, while an updated script may try again.
        let scriptHash: String
        let queue = DispatchQueue(label: "kite.plugin.session")
        var context: JSContext?
        var nativeHandlers: [String: JSValue] = [:]
        var lxRequestHandler: JSValue?
        var lxSources: [String: LXSourceDeclaration] = [:]
        var loadError: String?
        /// Last synchronous script exception, queue-confined.
        /// A handler that throws used to leave its gate
        /// unresolved until the 30 s watchdog; callers check
        /// this right after invoking the handler and fail
        /// immediately instead.
        var lastScriptException: String?
        var loaded = false
        var isLoading = false

        // Everything below is guarded by `stateLock`, not the
        // session queue: invalidation, timeout and task
        // cancellation must be able to cancel timers/fetches
        // even when the queue is wedged in a script loop.
        private let stateLock = NSLock()
        private var timers: [Int: DispatchWorkItem] = [:]
        private var timersDuringCall: Set<Int> = []
        private var nextTimerID = 1
        private var activeCalls = 0
        private var deadCalls = 0
        private var fetchGeneration = 0
        private struct FetchAdmission {
            var generation: Int
            var duringCall: Bool
            var taskID: Int?
        }
        private var fetches: [UUID: FetchAdmission] = [:]
        private var fetchTimestamps: [Date] = []
        private var logTimestamps: [Date] = []
        /// nil = load not finished; .some(nil) = loaded;
        /// .some(message) = load error. Guarded by stateLock
        /// so callers never queue behind a wedged script
        /// just to learn the load already finished.
        private var loadOutcome: String??

        init(plugin: InstalledPlugin, scriptHash: String) {
            self.plugin = plugin
            self.scriptHash = scriptHash
        }

        func markLoadFinished(error: String?) {
            stateLock.lock()
            loadOutcome = .some(error)
            stateLock.unlock()
        }

        var finishedLoadOutcome: String?? {
            stateLock.lock()
            defer { stateLock.unlock() }
            return loadOutcome
        }

        var currentFetchGeneration: Int {
            stateLock.lock()
            defer { stateLock.unlock() }
            return fetchGeneration
        }

        func beginCall() {
            stateLock.lock()
            activeCalls += 1
            stateLock.unlock()
        }

        func endCall(dead: Bool) {
            stateLock.lock()
            activeCalls = max(0, activeCalls - 1)
            if dead { deadCalls = max(0, deadCalls - 1) }
            stateLock.unlock()
        }

        /// Records one call ending early (cancel/timeout).
        /// True when no live call remains, so the dead
        /// call's fetches/timers may be cancelled without
        /// starving a concurrent call. Counting dead calls
        /// (instead of only checking activeCalls) closes
        /// the race where two calls cancel back to back
        /// and neither sees itself as the last one.
        func noteCallDead() -> Bool {
            stateLock.lock()
            defer { stateLock.unlock() }
            deadCalls += 1
            return activeCalls - deadCalls <= 0
        }

        /// Admits one host fetch under the concurrency and
        /// rate quotas. Returns the admission token plus the
        /// generation it must still match when it completes.
        func admitFetch()
            -> (token: UUID, generation: Int, duringCall: Bool)? {
            stateLock.lock()
            defer { stateLock.unlock() }
            let now = Date()
            fetchTimestamps.removeAll { now.timeIntervalSince($0) > 60 }
            guard fetches.count < 16, fetchTimestamps.count < 180 else {
                return nil
            }
            fetchTimestamps.append(now)
            let token = UUID()
            fetches[token] = FetchAdmission(
                generation: fetchGeneration,
                duringCall: activeCalls > 0, taskID: nil)
            return (token, fetchGeneration, activeCalls > 0)
        }

        func attachFetchTask(_ taskID: Int, token: UUID) -> Bool {
            stateLock.lock()
            defer { stateLock.unlock() }
            guard fetches[token] != nil else { return false }
            fetches[token]?.taskID = taskID
            return true
        }

        func finishFetch(token: UUID) {
            stateLock.lock()
            fetches[token] = nil
            stateLock.unlock()
        }

        func admitLog() -> Bool {
            stateLock.lock()
            defer { stateLock.unlock() }
            let now = Date()
            logTimestamps.removeAll { now.timeIntervalSince($0) > 60 }
            guard logTimestamps.count < 60 else { return false }
            logTimestamps.append(now)
            return true
        }

        /// Allocates a timer id under the live-timer quota;
        /// nil when the script already holds too many.
        func allocateTimerID() -> Int? {
            stateLock.lock()
            defer { stateLock.unlock() }
            guard timers.count < 64 else { return nil }
            var candidate = nextTimerID
            while timers[candidate] != nil {
                candidate = candidate == Int.max ? 1 : candidate + 1
            }
            nextTimerID = candidate == Int.max ? 1 : candidate + 1
            // Reserve the slot so concurrent allocation and
            // the quota count see it before `arm` stores the
            // real work item.
            timers[candidate] = DispatchWorkItem {}
            if activeCalls > 0 { timersDuringCall.insert(candidate) }
            return candidate
        }

        func storeTimer(_ item: DispatchWorkItem, id: Int) {
            stateLock.lock()
            if timers[id] != nil { timers[id] = item }
            stateLock.unlock()
        }

        func timerExists(_ id: Int) -> Bool {
            stateLock.lock()
            defer { stateLock.unlock() }
            return timers[id] != nil
        }

        func removeTimer(_ id: Int) {
            stateLock.lock()
            let item = timers[id]
            timers[id] = nil
            timersDuringCall.remove(id)
            stateLock.unlock()
            item?.cancel()
        }

        /// Cancels work a cancelled/timed-out call started:
        /// its in-flight fetches and timers. Load-time work
        /// (token fetch, refresh interval) is left alone so
        /// the next call does not inherit a dead promise.
        /// Returns fetch task ids for the caller to cancel.
        func cancelCallWork() -> [Int] {
            stateLock.lock()
            fetchGeneration += 1
            var taskIDs: [Int] = []
            for (token, admission) in fetches where admission.duringCall {
                if let taskID = admission.taskID { taskIDs.append(taskID) }
                fetches[token] = nil
            }
            var items: [DispatchWorkItem] = []
            for id in timersDuringCall {
                if let item = timers[id] { items.append(item) }
                timers[id] = nil
            }
            timersDuringCall.removeAll()
            stateLock.unlock()
            items.forEach { $0.cancel() }
            return taskIDs
        }

        /// Cancels everything (invalidate/abandon). Returns
        /// fetch task ids for the caller to cancel.
        func cancelAllWork() -> [Int] {
            stateLock.lock()
            fetchGeneration += 1
            let taskIDs = fetches.values.compactMap(\.taskID)
            fetches.removeAll()
            let items = Array(timers.values)
            timers.removeAll()
            timersDuringCall.removeAll()
            stateLock.unlock()
            items.forEach { $0.cancel() }
            return taskIDs
        }
    }

    private let lock = NSLock()
    private var sessions: [String: Session] = [:]
    /// pluginID -> script hash that wedged (top-level or
    /// handler loop). The same script is refused without
    /// spawning another spinning thread; an updated script
    /// (different hash) or an explicit user action through
    /// `invalidate` (install/remove/disable) clears it.
    /// JavaScriptCore has no public interrupt, so a wedged
    /// thread itself cannot be killed — quarantine is what
    /// stops retries from accumulating spinning threads.
    private var quarantinedScriptHashes: [String: String] = [:]
    /// lx scripts walk several fallback lines and verify each
    /// link before answering; 15 s killed healthy slow chains
    /// (and dropped the context), so the watchdog is 30 s.
    private let callTimeout: TimeInterval = 30
    /// Top-level script evaluation budget. A script still
    /// loading after this is abandoned and quarantined so
    /// grey-track resolution moves to the next source.
    private let loadTimeout: TimeInterval = 8
    private let fetchTimeout: TimeInterval = 10
    private let maximumFetchBytes = 2 * 1024 * 1024
    private let maximumScriptBytes = 2 * 1024 * 1024

    private init() {}

    /// Drops a plugin's context (install/update/disable/delete).
    /// This is the explicit-action path, so it also clears any
    /// quarantine: the user changed something and a retry is
    /// their call. Internal timeout abandonment uses
    /// `abandon(session:quarantine:)` instead and never clears it.
    func invalidate(pluginID: String) {
        lock.lock()
        let session = sessions[pluginID]
        sessions[pluginID] = nil
        quarantinedScriptHashes[pluginID] = nil
        lock.unlock()
        if let session {
            session.cancelAllWork().forEach { FetchSession.shared.cancel(taskID: $0) }
        }
    }

    /// Drops a session without touching quarantine state
    /// unless asked. Timers/fetches are cancelled directly,
    /// never via the session queue, which may be wedged.
    private func abandon(session: Session, quarantine: Bool) {
        lock.lock()
        if sessions[session.plugin.id] === session {
            sessions[session.plugin.id] = nil
        }
        if quarantine {
            quarantinedScriptHashes[session.plugin.id] = session.scriptHash
        }
        lock.unlock()
        session.cancelAllWork().forEach { FetchSession.shared.cancel(taskID: $0) }
    }

    /// True while `session` is still the live session for its
    /// plugin. A result produced after disable/delete/update
    /// (which invalidate the session) fails this check and is
    /// discarded instead of played.
    private func isCurrent(_ session: Session) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return sessions[session.plugin.id] === session
    }

    /// Cancels the fetches/timers cancelled/timed-out calls
    /// started, once no live call on the session needs them.
    /// Called exactly once per early-finished call (the gate
    /// guarantees it).
    private func cancelDeadCallWork(session: Session) {
        guard session.noteCallDead() else { return }
        session.cancelCallWork().forEach { FetchSession.shared.cancel(taskID: $0) }
    }

    // MARK: - Public entry points

    /// Resolves a playable URL for `track` through one plugin, or nil when
    /// the plugin cannot serve it. Never throws: failures are logged and
    /// the caller falls through to the next source.
    func resolveAudioSource(plugin: InstalledPlugin, track: Track,
                            quality: AudioQuality,
                            timeout: TimeInterval = 30) async -> PluginResolvedSource? {
        await resolveAudioSource(plugin: plugin, track: track, quality: quality,
                                 script: nil, timeout: timeout)
    }

    /// Script-injecting variant used by tests; production passes nil and
    /// the script is read from `PluginManager`.
    func resolveAudioSource(plugin: InstalledPlugin, track: Track,
                            quality: AudioQuality,
                            script scriptOverride: String?,
                            timeout: TimeInterval = 30) async -> PluginResolvedSource? {
        do {
            let session = try await loadedSession(for: plugin, scriptOverride: scriptOverride)
            try Task.checkCancellation()
            let urlString: String
            var resultMeta: [String: Any]?
            if session.plugin.origin == .lxCustomSource {
                let resolved = try await lxMusicURL(session: session, track: track,
                                                    quality: quality, timeout: timeout)
                urlString = resolved.url
                resultMeta = resolved.meta
            } else {
                let payload: [String: Any] = [
                    "track": Self.trackPayload(track),
                    "quality": quality.rawValue,
                ]
                let data = try await callNativeHandler(
                    session: session, name: "resolveAudioSource", payload: payload,
                    timeout: timeout)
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
            // Bare-string lx results carry no metadata, so
            // the URL itself (markers plus any duration it
            // encodes) is checked against the track here.
            if PluginPreviewDetector.isPreviewURL(
                url, trackDurationMS: track.durationMS) {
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
            // Disabled/deleted/updated mid-flight invalidates
            // the session; its result must not be played.
            guard isCurrent(session) else {
                throw RuntimeError.scriptUnavailable
            }
            try Task.checkCancellation()
            return PluginResolvedSource(
                pluginID: session.plugin.id,
                displayName: session.plugin.manifest.name, url: url)
        } catch {
            if error is CancellationError { return nil }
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
        let data = try await callNativeHandler(
            session: session, name: capability.rawValue, payload: payload)
        guard isCurrent(session) else {
            throw RuntimeError.scriptUnavailable
        }
        try Task.checkCancellation()
        return data
    }

    /// Declared lx sources for a custom-source script, after loading it.
    /// Used by the plugins UI to show what a script claims to support.
    func lxDeclarations(plugin: InstalledPlugin) async -> [String: LXSourceDeclaration] {
        guard let session = try? await loadedSession(
            for: plugin, requireEnabled: false) else { return [:] }
        let gate = PluginContinuationGate<[String: LXSourceDeclaration]>()
        let timeout = DispatchWorkItem { [weak self] in
            let (claimed, continuation) = gate.claim()
            guard claimed else { return }
            // Queue never answered: the script is wedged.
            self?.abandon(session: session, quarantine: true)
            continuation?.resume(throwing: RuntimeError.timedOut)
        }
        DispatchQueue.global(qos: .utility)
            .asyncAfter(deadline: .now() + loadTimeout, execute: timeout)
        defer { timeout.cancel() }
        do {
            return try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { continuation in
                    gate.install(continuation)
                    session.queue.async {
                        gate.resume(returning: session.lxSources)
                    }
                }
            } onCancel: {
                let (claimed, continuation) = gate.cancel()
                if claimed {
                    continuation?.resume(throwing: CancellationError())
                }
            }
        } catch {
            return [:]
        }
    }

    // MARK: - Session loading

    private func loadedSession(for plugin: InstalledPlugin,
                               scriptOverride: String? = nil,
                               requireEnabled: Bool = true) async throws -> Session {
        try Task.checkCancellation()
        let currentPlugin: InstalledPlugin
        let script: String
        if let scriptOverride {
            currentPlugin = plugin
            script = scriptOverride
        } else {
            // Re-read the registry: the caller's snapshot may
            // predate a disable/delete/update, and a stale
            // snapshot must not resurrect the old script.
            let resolved = await MainActor.run {
                () -> (InstalledPlugin, String)? in
                guard let current = PluginManager.shared.plugin(id: plugin.id),
                      !requireEnabled || current.isEnabled,
                      let script = PluginManager.shared.scriptSource(for: current)
                else { return nil }
                return (current, script)
            }
            guard let resolved else { throw RuntimeError.scriptUnavailable }
            currentPlugin = resolved.0
            script = resolved.1
        }
        guard script.utf8.count <= maximumScriptBytes else {
            throw RuntimeError.scriptUnavailable
        }
        let scriptHash = SHA256.hash(data: Data(script.utf8))
            .map { String(format: "%02x", $0) }.joined()

        lock.lock()
        if quarantinedScriptHashes[plugin.id] == scriptHash {
            lock.unlock()
            throw RuntimeError.timedOut
        }
        if quarantinedScriptHashes[plugin.id] != nil {
            // Script changed since it wedged; let it try again.
            quarantinedScriptHashes[plugin.id] = nil
        }
        let session: Session
        var stale: Session?
        if let existing = sessions[plugin.id],
           existing.scriptHash == scriptHash {
            session = existing
        } else {
            stale = sessions[plugin.id]
            session = Session(plugin: currentPlugin, scriptHash: scriptHash)
            sessions[plugin.id] = session
        }
        lock.unlock()
        if let stale {
            stale.cancelAllWork().forEach {
                FetchSession.shared.cancel(taskID: $0)
            }
        }

        // Already loaded: answer without queueing behind
        // whatever the script is doing now.
        if let outcome = session.finishedLoadOutcome {
            if let loadError = outcome {
                throw RuntimeError.scriptError(loadError)
            }
            guard isCurrent(session) else {
                throw RuntimeError.scriptUnavailable
            }
            return session
        }

        let gate = PluginContinuationGate<Session>()
        let timeout = DispatchWorkItem { [weak self] in
            let (claimed, continuation) = gate.claim()
            guard claimed else { return }
            // Top-level evaluation never finished (dead loop
            // or pathological parse): abandon and quarantine
            // this exact script so the chain moves on and
            // retries do not spawn more spinning threads.
            self?.abandon(session: session, quarantine: true)
            continuation?.resume(throwing: RuntimeError.timedOut)
        }
        DispatchQueue.global(qos: .utility)
            .asyncAfter(deadline: .now() + loadTimeout, execute: timeout)
        defer { timeout.cancel() }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                gate.install(continuation)
                session.queue.async {
                    if !session.loaded {
                        self.load(session: session, script: script)
                    }
                    guard self.isCurrent(session) else {
                        gate.resume(throwing: RuntimeError.scriptUnavailable)
                        return
                    }
                    if let loadError = session.loadError {
                        gate.resume(throwing: RuntimeError.scriptError(loadError))
                    } else {
                        gate.resume(returning: session)
                    }
                }
            }
        } onCancel: {
            // Caller gave up (track skipped): resume it now.
            // The session stays — a merely slow load can still
            // finish for the next call, and a wedged load is
            // quarantined by the next call's load timeout.
            let (claimed, continuation) = gate.cancel()
            if claimed {
                continuation?.resume(throwing: CancellationError())
            }
        }
    }

    /// Runs on the session queue.
    private func load(session: Session, script: String) {
        session.loaded = true
        session.isLoading = true
        defer {
            session.isLoading = false
            session.markLoadFinished(error: session.loadError)
        }
        guard let context = JSContext(virtualMachine: JSVirtualMachine()) else {
            session.loadError = "JavaScriptCore unavailable"
            return
        }
        session.context = context
        let pluginName = session.plugin.manifest.name
        context.exceptionHandler = { [weak self, weak session] _, exception in
            let message = String(
                (exception?.toString() ?? "unknown script error").prefix(500))
            if session?.isLoading == true {
                session?.loadError = session?.loadError ?? message
            }
            session?.lastScriptException = message
            if session?.admitLog() == true {
                Task { await self?.log("插件脚本异常（\(pluginName)）：\(message)", level: .error) }
            }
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

        let logBlock: @convention(block) (String, String) -> Void =
            { [weak self, weak session] level, message in
                guard let session, session.admitLog() else { return }
                let runLevel: RunLogStore.Level = level == "error" ? .error
                    : level == "warning" ? .warning : .info
                let text = String(message.prefix(500))
                Task {
                    await self?.log("插件（\(pluginName)）：\(text)", level: runLevel)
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
                // Cap and dedupe declarations: a script
                // declaring the same quality twice used to
                // trap Dictionary(uniqueKeysWithValues:) when
                // musicInfo was built, and unbounded arrays
                // are a memory lever.
                func capped(_ raw: [String]?, limit: Int) -> [String] {
                    var seen = Set<String>()
                    return (raw ?? []).filter {
                        $0.count <= 32 && seen.insert($0).inserted
                    }.prefix(limit).map { $0 }
                }
                for (key, value) in sources.prefix(32) {
                    guard key.count <= 16,
                          let declaration = value as? [String: Any] else { continue }
                    session.lxSources[key] = LXSourceDeclaration(
                        actions: capped(declaration["actions"] as? [String], limit: 16),
                        qualitys: capped(declaration["qualitys"] as? [String], limit: 32))
                }
            }
        let md5Block: @convention(block) (String) -> String = { input in
            guard input.utf8.count <= 1_048_576 else { return "" }
            return Insecure.MD5.hash(data: Data(input.utf8))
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
                session?.removeTimer(timerID)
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
        guard isCurrent(session),
              let timerID = session.allocateTimerID() else { return 0 }
        let clampedMS = min(
            max(delayMS.isFinite ? delayMS : 0, repeats ? 50 : 0), 120_000)
        var fires = 0
        func arm() {
            let item = DispatchWorkItem { [weak session] in
                guard let session, session.timerExists(timerID) else { return }
                if repeats {
                    fires += 1
                    // An interval may not run forever: cap
                    // total fires so a forgotten interval
                    // cannot keep the context (and its fetch
                    // loop) alive indefinitely.
                    guard fires <= 10_000 else {
                        session.removeTimer(timerID)
                        return
                    }
                    _ = callback.call(withArguments: [])
                    // The callback may have cleared itself.
                    if session.timerExists(timerID) { arm() }
                } else {
                    session.removeTimer(timerID)
                    _ = callback.call(withArguments: [])
                }
            }
            session.storeTimer(item, id: timerID)
            session.queue.asyncAfter(deadline: .now() + clampedMS / 1000, execute: item)
        }
        arm()
        return timerID
    }

    /// JS prelude: console forwarding, lx constants and the small
    /// `lx.utils.buffer` surface custom-source scripts commonly use.
    private static let prelude = """
    globalThis.console = {
      log: (...a) => kite.log('info', a.slice(0, 8).map(x => String(x).slice(0, 200)).join(' ')),
      warn: (...a) => kite.log('warning', a.slice(0, 8).map(x => String(x).slice(0, 200)).join(' ')),
      error: (...a) => kite.log('error', a.slice(0, 8).map(x => String(x).slice(0, 200)).join(' ')),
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
        let binary = '';
        for (let i = 0; i < bytes.length; i += 8192) {
          binary += String.fromCharCode.apply(null, bytes.slice(i, i + 8192));
        }
        return decodeURIComponent(escape(binary));
      }
      function makeBuffer(bytes) {
        return {
          __kiteBytes: bytes,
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
      globalThis.atob = (text) => {
        const bytes = base64ToBytes(text);
        let out = '';
        for (let i = 0; i < bytes.length; i += 8192) {
          out += String.fromCharCode.apply(null, bytes.slice(i, i + 8192));
        }
        return out;
      };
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
    /// Literal private/loopback/link-local hosts, localhost and
    /// single-label names are rejected too, so a script cannot
    /// reach the LAN through host fetch or a returned URL.
    /// (A public name that *resolves* to a private address is
    /// not detectable here without pinning resolution; that
    /// residual is documented for the audit report.)
    /// Shared with the caching resource loader's redirect
    /// delegate: same public-https validation for stream
    /// redirect hops as for plugin fetch.
    static func validatedPublicHTTPSURL(from raw: String) -> URL? {
        upgradedHTTPSURL(from: raw)
    }

    private static func upgradedHTTPSURL(from raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 16_384 else { return nil }
        var components = URLComponents(string: trimmed)
        if components?.scheme?.lowercased() == "http" {
            components?.scheme = "https"
            // An explicit :80 would point TLS at the plain-http port.
            if components?.port == 80 { components?.port = nil }
        }
        guard let components,
              components.scheme?.lowercased() == "https",
              components.user == nil, components.password == nil,
              let host = components.host, isPublicHost(host) else {
            return nil
        }
        if let port = components.port,
           port > 65_535 || (port != 443 && port < 1024) {
            return nil
        }
        return components.url
    }

    private static func isPublicHost(_ rawHost: String) -> Bool {
        var host = rawHost.lowercased()
        if host.hasSuffix(".") { host.removeLast() }
        guard !host.isEmpty, host.count <= 253,
              !host.contains("%") else { return false }
        if host.contains(":") { return isPublicIPv6(host) }
        let blockedSuffixes = [
            ".localhost", ".local", ".lan", ".internal",
            ".intranet", ".corp", ".home", ".home.arpa",
        ]
        if host == "localhost"
            || blockedSuffixes.contains(where: { host.hasSuffix($0) }) {
            return false
        }
        // Single-label names and integer-form IPs (2130706433)
        // only ever mean something on the local network.
        guard host.contains("."), !host.hasPrefix("0x") else { return false }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.allSatisfy({ !$0.isEmpty && $0.count <= 63 }) else {
            return false
        }
        let allNumeric = labels.allSatisfy { $0.allSatisfy(\.isNumber) }
        if allNumeric {
            guard labels.count == 4 else { return false }
            var octets: [Int] = []
            for label in labels {
                // Leading zeros are octal in some resolvers
                // (0177.0.0.1 == 127.0.0.1); refuse ambiguity.
                if label.count > 1, label.hasPrefix("0") { return false }
                guard let value = Int(String(label)), value <= 255 else { return false }
                octets.append(value)
            }
            return isPublicIPv4(octets)
        }
        // A numeric final label is IP-shaped ambiguity.
        if let last = labels.last, last.allSatisfy(\.isNumber) {
            return false
        }
        return true
    }

    private static func isPublicIPv4(_ octets: [Int]) -> Bool {
        guard octets.count == 4 else { return false }
        switch octets[0] {
        case 0, 10, 127: return false
        case 100: return !(64...127).contains(octets[1]) // CGNAT
        case 169: return octets[1] != 254 // link-local
        case 172: return !(16...31).contains(octets[1])
        case 192:
            if octets[1] == 168 { return false }
            if octets[1] == 0 { return false } // 192.0.0/24, TEST-NET-1
            return true
        case 198:
            if (18...19).contains(octets[1]) { return false } // benchmarking
            if octets[1] == 51 { return false } // TEST-NET-2
            return true
        case 203: return !(octets[1] == 0 && octets[2] == 113)
        case 224...255: return false // multicast / reserved
        default: return true
        }
    }

    private static func isPublicIPv6(_ host: String) -> Bool {
        if host == "::" || host == "::1" { return false }
        // IPv4-mapped / NAT64 forms embedding a v4 address:
        // only a public mapped address is acceptable, and
        // translation prefixes are refused outright.
        if host.contains(".") {
            guard host.hasPrefix("::ffff:") else { return false }
            let tail = host.dropFirst("::ffff:".count)
            let parts = tail.split(separator: ".")
            guard parts.count == 4 else { return false }
            var octets: [Int] = []
            for part in parts {
                guard let value = Int(String(part)), value <= 255 else { return false }
                octets.append(value)
            }
            return isPublicIPv4(octets)
        }
        let groups = host.split(separator: ":", omittingEmptySubsequences: false)
        // Leading "::" with anything but the mapped form
        // above is loopback/unspecified territory.
        if host.hasPrefix("::") { return false }
        guard let first = groups.first, let head = UInt16(String(first), radix: 16)
        else { return false }
        if (0xfe80...0xfebf).contains(head) { return false } // link-local
        if (0xfc00...0xfdff).contains(head) { return false } // unique-local
        if head >= 0xff00 { return false } // multicast
        if head == 0x0064 { return false } // NAT64 64:ff9b::/96
        if head == 0x2001, groups.count > 1,
           let second = UInt16(String(groups[1]), radix: 16),
           second == 0x0db8 || second == 0x0000 {
            return false // documentation / Teredo
        }
        return true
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
            weak var task: URLSessionTask?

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

        @discardableResult
        func fetch(_ request: URLRequest, timeout: TimeInterval,
                   maximumBytes: Int, partialLimit: Int?,
                   completion: @escaping (Data?, HTTPURLResponse?, Error?) -> Void) -> Int {
            let task = session.dataTask(with: request)
            let state = State(maximumBytes: maximumBytes,
                              partialLimit: partialLimit,
                              completion: completion)
            state.task = task
            // Deadline is armed before the state is visible,
            // so finish() can never observe a half-built
            // state (deadline nil) from another thread.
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
            lock.lock()
            states[task.taskIdentifier] = state
            lock.unlock()
            // Total deadline, not just URLRequest's idle timeout:
            // a trickling whole-song download used to hold a
            // fetch (and the plugin chain behind it) far past
            // the timeout the script asked for.
            DispatchQueue.global(qos: .utility)
                .asyncAfter(deadline: .now() + timeout, execute: deadline)
            task.resume()
            return task.taskIdentifier
        }

        /// Cancels one in-flight fetch (track skipped, call
        /// timed out, plugin disabled/deleted/updated). The
        /// completion still fires once; the caller drops it
        /// by generation check.
        func cancel(taskID: Int) {
            lock.lock()
            let state = states[taskID]
            lock.unlock()
            state?.task?.cancel()
            finish(taskID: taskID, data: nil,
                   error: NSError(
                    domain: NSURLErrorDomain,
                    code: NSURLErrorCancelled,
                    userInfo: [NSLocalizedDescriptionKey: "已取消"]))
        }

        private func finish(taskID: Int, data: Data?, error: Error?) {
            // Claim + snapshot under the lock: cancel and the
            // deadline fire from arbitrary threads while the
            // delegate queue mutates response/data.
            lock.lock()
            guard let state = states[taskID], !state.finished else {
                lock.unlock()
                return
            }
            state.finished = true
            states[taskID] = nil
            let response = state.response
            let deadline = state.deadline
            lock.unlock()
            deadline?.cancel()
            state.completion(data, response, error)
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
            if let url = response.url,
               PluginRuntime.upgradedHTTPSURL(from: url.absoluteString) == nil {
                completionHandler(.cancel)
                finish(taskID: dataTask.taskIdentifier, data: nil,
                       error: NSError(
                        domain: "PluginRuntime", code: 2,
                        userInfo: [NSLocalizedDescriptionKey: "Blocked response URL"]))
                return
            }
            lock.lock()
            states[dataTask.taskIdentifier]?.response =
                response as? HTTPURLResponse
            lock.unlock()
            completionHandler(.allow)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                        didReceive data: Data) {
            lock.lock()
            guard let state = states[dataTask.taskIdentifier],
                  !state.finished else {
                lock.unlock()
                return
            }
            state.data.append(data)
            var partial: Data?
            var tooLarge = false
            if let partialLimit = state.partialLimit,
               state.data.count >= partialLimit {
                partial = Data(state.data.prefix(partialLimit))
            } else if state.data.count > state.maximumBytes {
                tooLarge = true
            }
            lock.unlock()
            if let partial {
                finish(taskID: dataTask.taskIdentifier,
                       data: partial, error: nil)
                dataTask.cancel()
            } else if tooLarge {
                finish(taskID: dataTask.taskIdentifier, data: nil,
                       error: NSError(
                        domain: "PluginRuntime", code: 1,
                        userInfo: [NSLocalizedDescriptionKey: "Response too large"]))
                dataTask.cancel()
            }
        }

        func urlSession(_ session: URLSession, task: URLSessionTask,
                        didCompleteWithError error: Error?) {
            lock.lock()
            let data = states[task.taskIdentifier]?.data
            lock.unlock()
            guard data != nil else { return }
            if let error {
                finish(taskID: task.taskIdentifier, data: nil, error: error)
            } else {
                finish(taskID: task.taskIdentifier,
                       data: data, error: nil)
            }
        }
    }

    /// Runs the host fetch (http upgraded to https, private
    /// hosts refused, see `upgradedHTTPSURL`); the JS callback
    /// fires back on the session queue. `lxStyle` answers in
    /// the lx shape `{statusCode, headers, body}` with JSON
    /// bodies pre-parsed and `Set-Cookie` stripped.
    private func performFetch(session: Session, urlString: String,
                              options: JSValue, callback: JSValue, lxStyle: Bool) {
        // A dropped session (disabled/deleted/updated/
        // quarantined) starts no new network work, even if
        // its script is still executing somewhere.
        guard isCurrent(session) else { return }
        func fail(_ message: String) {
            guard isCurrent(session) else { return }
            session.queue.async {
                guard self.isCurrent(session) else { return }
                // lx scripts expect an Error (`err.message`); a bare
                // string made every failure log "undefined" (星海's
                // httpFetch rejects with err, then reads e.message).
                let error = JSValue(newErrorFromMessage: message,
                                    in: callback.context)!
                _ = callback.call(withArguments: [error, NSNull()])
            }
        }
        guard urlString.count <= 8_192,
              let url = Self.upgradedHTTPSURL(from: urlString) else {
            fail("Only public http/https URLs are allowed")
            return
        }
        let optionsObject = options.isObject ? options.toObject() as? [String: Any] : nil
        // lx scripts pass `timeout` (ms) per request; honour it
        // within sane bounds instead of always cutting at 10 s.
        let requestedTimeout = (optionsObject?["timeout"] as? NSNumber)?.doubleValue
            ?? (optionsObject?["timeout"] as? String).flatMap(Double.init)
        let effectiveTimeout = requestedTimeout.flatMap { value -> TimeInterval? in
            guard value.isFinite, value > 0 else { return nil }
            return min(max(value > 100 ? value / 1000 : value, 1), 30)
        } ?? fetchTimeout
        var request = URLRequest(url: url, timeoutInterval: effectiveTimeout)
        let method = (optionsObject?["method"] as? String)?.uppercased() ?? "GET"
        guard ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"]
            .contains(method) else {
            fail("Unsupported method")
            return
        }
        request.httpMethod = method
        if let headers = optionsObject?["headers"] as? [String: Any] {
            let blocked: Set<String> = [
                "cookie", "authorization", "proxy-authorization",
                "host", "content-length", "connection",
            ]
            for key in headers.keys.sorted().prefix(32) {
                let lower = key.lowercased()
                // Never forward credential-shaped or
                // framing headers from a script.
                guard !blocked.contains(lower), key.count <= 128,
                      let value = headers[key] else { continue }
                let text = String(describing: value)
                guard text.count <= 4_096 else { continue }
                request.setValue(text, forHTTPHeaderField: key)
            }
        }
        if let rawBody = optionsObject?["body"], !(rawBody is NSNull) {
            // String, Buffer-shaped ({__kiteBytes:[…]} from the
            // prelude, or Node-style {type:"Buffer",data:[…]}),
            // byte array, and plain objects (JSON) are all
            // real bodies scripts send. Anything else fails
            // loudly instead of being silently dropped, which
            // used to turn signed POSTs into empty ones.
            let bodyData: Data?
            var jsonBody = false
            if let body = rawBody as? String {
                bodyData = Data(body.utf8)
            } else if let object = rawBody as? [String: Any],
                      let bytes = (object["__kiteBytes"] as? [Any])
                        ?? (object["data"] as? [Any]) {
                bodyData = Self.byteData(from: bytes)
            } else if let bytes = rawBody as? [Any] {
                bodyData = Self.byteData(from: bytes)
            } else if let object = rawBody as? [String: Any],
                      JSONSerialization.isValidJSONObject(object) {
                bodyData = try? JSONSerialization.data(withJSONObject: object)
                jsonBody = bodyData != nil
            } else if let number = rawBody as? NSNumber {
                bodyData = Data(number.stringValue.utf8)
            } else {
                bodyData = nil
            }
            guard let bodyData else {
                fail("Unsupported request body type")
                return
            }
            guard bodyData.count <= 1_048_576 else {
                fail("Request body too large")
                return
            }
            request.httpBody = bodyData
            if jsonBody,
               request.value(forHTTPHeaderField: "Content-Type") == nil {
                request.setValue("application/json",
                                 forHTTPHeaderField: "Content-Type")
            }
        } else if let body = optionsObject?["form"] as? [String: Any] {
            guard body.count <= 64 else {
                fail("Request body too large")
                return
            }
            let encoded = Self.formEncoded(body)
            guard encoded.utf8.count <= 1_048_576 else {
                fail("Request body too large")
                return
            }
            request.httpBody = Data(encoded.utf8)
            if request.value(forHTTPHeaderField: "Content-Type") == nil {
                request.setValue("application/x-www-form-urlencoded",
                                 forHTTPHeaderField: "Content-Type")
            }
        }

        // Range requests (lx precheck/probe) only need the
        // status and headers; if the server ignores Range and
        // streams the whole song, deliver early instead of
        // downloading it all (see FetchSession). Bounds are
        // parsed as Int64 and clamped before any arithmetic:
        // `bytes=0-9223372036854775807` used to overflow
        // `end - start + 1` and trap the app.
        var partialLimit: Int?
        if let range = request.value(forHTTPHeaderField: "Range") {
            partialLimit = 256 * 1024
            let trimmed = range.trimmingCharacters(in: .whitespaces)
                .lowercased()
            if trimmed.count <= 128, trimmed.hasPrefix("bytes=") {
                let spec = trimmed.dropFirst("bytes=".count)
                    .split(separator: ",", maxSplits: 1).first ?? ""
                let parts = spec.split(
                    separator: "-", maxSplits: 1,
                    omittingEmptySubsequences: false)
                if parts.count == 2,
                   let start = Int64(parts[0].trimmingCharacters(
                    in: .whitespaces)),
                   start >= 0,
                   let end = Int64(parts[1].trimmingCharacters(
                    in: .whitespaces)),
                   end >= start {
                    if end - start >= Int64(maximumFetchBytes) {
                        guard start <= Int64.max - Int64(maximumFetchBytes)
                        else {
                            fail("Invalid Range")
                            return
                        }
                        request.setValue(
                            "bytes=\(start)-\(start + Int64(maximumFetchBytes) - 1)",
                            forHTTPHeaderField: "Range")
                        partialLimit = maximumFetchBytes
                    } else {
                        partialLimit = min(
                            maximumFetchBytes,
                            max(256 * 1024, Int(end - start + 1)))
                    }
                }
            }
        }

        // Concurrency + rate quota, and the generation this
        // fetch belongs to. Cancellation/timeout/disable
        // bumps the generation, so a late completion is
        // dropped instead of feeding a dead call.
        guard let admission = session.admitFetch() else {
            fail("插件请求过于频繁")
            return
        }
        let token = admission.token
        let generation = admission.generation
        let duringCall = admission.duringCall
        let taskID = FetchSession.shared.fetch(
            request, timeout: effectiveTimeout,
            maximumBytes: maximumFetchBytes,
            partialLimit: partialLimit
        ) { [weak self] data, response, error in
            session.finishFetch(token: token)
            // Fetches a dead call started are dropped by
            // generation; load-time fetches (token refresh)
            // survive a track skip.
            guard let self, self.isCurrent(session),
                  !duringCall
                    || session.currentFetchGeneration == generation else {
                return
            }
            if let error {
                fail(error.localizedDescription)
                return
            }
            guard let http = response, let finalURL = http.url,
                  Self.upgradedHTTPSURL(from: finalURL.absoluteString) != nil
            else {
                fail("Invalid response")
                return
            }
            let bodyData = data ?? Data()
            let bodyText = String(data: bodyData, encoding: .utf8) ?? ""
            session.queue.async {
                guard self.isCurrent(session),
                      !duringCall
                        || session.currentFetchGeneration == generation else {
                    return
                }
                if lxStyle {
                    var body: Any = bodyText
                    if let parsed = try? JSONSerialization.jsonObject(with: bodyData) {
                        body = parsed
                    }
                    // Strip Set-Cookie: scripts must not
                    // harvest session cookies from responses
                    // (the fetch session itself keeps none).
                    var headers: [String: Any] = [:]
                    for (key, value) in http.allHeaderFields
                        .sorted(by: { String(describing: $0.key)
                            < String(describing: $1.key) })
                        .prefix(64) {
                        let name = String(describing: key)
                        guard name.lowercased() != "set-cookie" else { continue }
                        headers[name] = String(
                            String(describing: value).prefix(4_096))
                    }
                    let result: [String: Any] = [
                        "statusCode": http.statusCode,
                        "headers": headers,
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
        if !session.attachFetchTask(taskID, token: token) {
            FetchSession.shared.cancel(taskID: taskID)
        }
    }

    private static func byteData(from values: [Any]) -> Data? {
        guard values.count <= 1_048_576 else { return nil }
        var data = Data(capacity: values.count)
        for value in values {
            guard let number = value as? NSNumber,
                  (0...255).contains(number.intValue),
                  Double(number.intValue) == number.doubleValue
            else { return nil }
            data.append(UInt8(number.intValue))
        }
        return data
    }

    private static func formEncoded(_ fields: [String: Any]) -> String {
        var pairs: [String] = []
        for key in fields.keys.sorted().prefix(64) {
            let encodedKey = key.addingPercentEncoding(
                withAllowedCharacters: .alphanumerics) ?? key
            let values: [Any] = (fields[key] as? [Any])
                ?? [fields[key] ?? ""]
            for value in values.prefix(64) {
                let text = (value as? NSNumber)?.stringValue
                    ?? String(describing: value)
                let encodedValue = text.addingPercentEncoding(
                    withAllowedCharacters: .alphanumerics) ?? ""
                pairs.append("\(encodedKey)=\(encodedValue)")
            }
        }
        return pairs.joined(separator: "&")
    }

    // MARK: - Handler invocation

    private func callNativeHandler(session: Session, name: String,
                                   payload: [String: Any],
                                   timeout: TimeInterval? = nil) async throws -> Data {
        session.beginCall()
        let gate = PluginContinuationGate<Data>()
        defer { session.endCall(dead: gate.didFinishEarly) }
        scheduleTimeout(session: session, gate: gate,
                        timeout: timeout ?? callTimeout)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                gate.install(continuation)
                session.queue.async {
                    guard self.isCurrent(session) else {
                        gate.resume(throwing: RuntimeError.scriptUnavailable)
                        return
                    }
                    guard let handler = session.nativeHandlers[name] else {
                        gate.resume(throwing: RuntimeError.noHandler(name))
                        return
                    }
                    let callback: @convention(block) (JSValue, JSValue) -> Void = { error, result in
                        if !error.isNull, !error.isUndefined {
                            gate.resume(throwing: RuntimeError.scriptError(
                                String((error.toString() ?? "plugin error").prefix(500))))
                        } else if let data = Self.jsonData(from: result) {
                            gate.resume(returning: data)
                        } else {
                            gate.resume(throwing: RuntimeError.invalidResult)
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
                    session.lastScriptException = nil
                    let returned = handler.call(withArguments: [request, callback])
                    if let message = session.lastScriptException {
                        session.lastScriptException = nil
                        gate.resume(throwing: RuntimeError.scriptError(message))
                        return
                    }
                    self.settle(returned: returned, gate: gate)
                }
            }
        } onCancel: {
            // Track skipped: answer now and stop the work
            // this call started (fetches/timers), instead of
            // letting the old chain keep hitting the network.
            let (claimed, continuation) = gate.cancel()
            guard claimed else { return }
            self.cancelDeadCallWork(session: session)
            continuation?.resume(throwing: CancellationError())
        }
    }

    /// Handles handlers that return a value or a Promise instead of (or in
    /// addition to) using the callback. Runs on the session queue.
    private func settle(returned: JSValue?,
                        gate: PluginContinuationGate<Data>) {
        guard let returned, !returned.isUndefined, !returned.isNull else { return }
        if let then = returned.objectForKeyedSubscript("then"), then.isObject || !then.isUndefined,
           returned.isObject {
            let onFulfilled: @convention(block) (JSValue) -> Void = { value in
                if let data = Self.jsonData(from: value) {
                    gate.resume(returning: data)
                } else {
                    gate.resume(throwing: RuntimeError.invalidResult)
                }
            }
            let onRejected: @convention(block) (JSValue) -> Void = { error in
                gate.resume(throwing: RuntimeError.scriptError(
                    String((error.toString() ?? "plugin error").prefix(500))))
            }
            _ = returned.invokeMethod("then", withArguments: [onFulfilled, onRejected])
        } else if let data = Self.jsonData(from: returned) {
            gate.resume(returning: data)
        }
    }

    private func lxMusicURL(session: Session, track: Track,
                            quality: AudioQuality,
                            timeout: TimeInterval = 30) async throws
        -> (url: String, meta: [String: Any]?) {
        // Ask the script for the track's own platform first
        // (wy 网易云 / tx QQ / qs 汽水 / kw 酷我 / kg 酷狗 /
        // mg 咪咕), then walk the other declared sources
        // offering musicUrl when one fails: asking a single
        // source meant one dead line failed the whole plugin
        // even though the script declared five more. All
        // attempts share the caller's deadline.
        let deadline = Date().addingTimeInterval(
            min(max(timeout, 0.1), callTimeout))
        let declared = await withCheckedContinuation { continuation in
            session.queue.async {
                continuation.resume(returning: session.lxSources)
            }
        }
        let preferred = Self.lxSourceKey(for: track)
        var order: [String] = []
        for key in [preferred, "wy", "tx", "qs", "kw", "kg", "mg"]
        where declared[key]?.actions.contains("musicUrl") == true
            && !order.contains(key) {
            order.append(key)
        }
        for key in declared.keys.sorted()
        where declared[key]?.actions.contains("musicUrl") == true
            && !order.contains(key) {
            order.append(key)
        }
        if order.isEmpty {
            // No declared musicUrl source: one attempt on the
            // preferred key, as before, so scripts that never
            // sent `inited` still get asked.
            order = [preferred]
        }
        var lastError: Error = RuntimeError.invalidResult
        for sourceKey in order {
            try Task.checkCancellation()
            let remaining = deadline.timeIntervalSinceNow
            guard remaining > 0.1 else { throw RuntimeError.timedOut }
            do {
                return try await lxMusicURLAttempt(
                    session: session, track: track, quality: quality,
                    sourceKey: sourceKey,
                    declaredQualitys: declared[sourceKey]?.qualitys ?? [],
                    timeout: remaining)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
                continue
            }
        }
        throw lastError
    }

    private func lxMusicURLAttempt(session: Session, track: Track,
                                   quality: AudioQuality,
                                   sourceKey: String,
                                   declaredQualitys: [String],
                                   timeout: TimeInterval) async throws
        -> (url: String, meta: [String: Any]?) {
        session.beginCall()
        let gate = PluginContinuationGate<(url: String, meta: [String: Any]?)>()
        defer { session.endCall(dead: gate.didFinishEarly) }
        scheduleTimeout(session: session, gate: gate, timeout: timeout)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                gate.install(continuation)
                session.queue.async {
                    guard self.isCurrent(session) else {
                        gate.resume(throwing: RuntimeError.scriptUnavailable)
                        return
                    }
                    guard let handler = session.lxRequestHandler else {
                        gate.resume(throwing: RuntimeError.noHandler("lx request"))
                        return
                    }
                    let lxQuality = LXQuality.bestMatch(
                        for: quality, declared: declaredQualitys)
                    let request: [String: Any] = [
                        "action": "musicUrl",
                        "source": sourceKey,
                        "info": [
                            "type": lxQuality,
                            "musicInfo": Self.lxMusicInfo(
                                track, source: sourceKey,
                                qualitys: declaredQualitys),
                        ],
                    ]
                    session.lastScriptException = nil
                    let returned = handler.call(withArguments: [request])
                    if let message = session.lastScriptException {
                        session.lastScriptException = nil
                        gate.resume(throwing: RuntimeError.scriptError(message))
                        return
                    }
                    guard let returned, !returned.isUndefined, !returned.isNull else {
                        gate.resume(throwing: RuntimeError.invalidResult)
                        return
                    }
                    if returned.isString {
                        if let url = returned.toString(), url.count <= 16_384 {
                            gate.resume(returning: (url, nil))
                        } else {
                            gate.resume(throwing: RuntimeError.invalidResult)
                        }
                        return
                    }
                    let onFulfilled: @convention(block) (JSValue) -> Void = { value in
                        if value.isString, let url = value.toString(),
                           url.count <= 16_384 {
                            gate.resume(returning: (url, nil))
                        } else if let object = value.toObject() as? [String: Any],
                                  object.count <= 256,
                                  let url = (object["url"] as? String)
                                    ?? ((object["data"] as? [String: Any])?["url"] as? String),
                                  url.count <= 16_384 {
                            gate.resume(returning: (url, object))
                        } else {
                            gate.resume(throwing: RuntimeError.invalidResult)
                        }
                    }
                    let onRejected: @convention(block) (JSValue) -> Void = { error in
                        let message = error.isObject
                            ? (error.objectForKeyedSubscript("message")?.toString() ?? "lx source error")
                            : (error.toString() ?? "lx source error")
                        gate.resume(throwing: RuntimeError.scriptError(
                            String(message.prefix(500))))
                    }
                    _ = returned.invokeMethod("then", withArguments: [onFulfilled, onRejected])
                    if let message = session.lastScriptException {
                        session.lastScriptException = nil
                        gate.resume(throwing: RuntimeError.scriptError(message))
                    }
                }
            }
        } onCancel: {
            let (claimed, continuation) = gate.cancel()
            guard claimed else { return }
            self.cancelDeadCallWork(session: session)
            continuation?.resume(throwing: CancellationError())
        }
    }

    private func scheduleTimeout<T>(session: Session,
                                    gate: PluginContinuationGate<T>,
                                    timeout: TimeInterval? = nil) {
        let budget = min(max(timeout ?? callTimeout, 0.1), callTimeout)
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + budget) {
            [weak self] in
            let (claimed, continuation) = gate.claim(early: true)
            guard claimed else { return }
            // Probe the session queue: if it no longer runs
            // work, the script is wedged in a loop. Abandon
            // and quarantine this exact script so retries do
            // not accumulate spinning threads (JavaScriptCore
            // offers no interrupt for the wedged thread
            // itself). A merely slow async chain keeps its
            // context for the next track, but its fetches and
            // timers are cancelled so the dead call stops
            // using the network.
            let probe = DispatchSemaphore(value: 0)
            session.queue.async { probe.signal() }
            if probe.wait(timeout: .now() + 0.5) == .timedOut {
                self?.abandon(session: session, quarantine: true)
            } else {
                self?.cancelDeadCallWork(session: session)
            }
            continuation?.resume(throwing: RuntimeError.timedOut)
        }
    }

    private static func jsonData(from value: JSValue) -> Data? {
        if value.isString, let string = value.toString() {
            guard string.count <= 16_384 else { return nil }
            // A bare string is treated as a playback URL for convenience.
            return try? JSONSerialization.data(withJSONObject: ["url": string])
        }
        guard let object = value.toObject(),
              JSONSerialization.isValidJSONObject(object),
              let data = try? JSONSerialization.data(withJSONObject: object),
              data.count <= 2 * 1024 * 1024 else { return nil }
        return data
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
        let durationMS = min(max(track.durationMS, 0), 86_400_000)
        var payload: [String: Any] = [
            "id": track.platformRef?.trackID ?? String(track.id),
            "name": track.name,
            "artist": track.artistNames,
            "artists": track.artists.prefix(32).map(\.name),
            "album": track.album.name,
            "albumId": track.platformRef?.extra?["albumID"] ?? String(track.album.id),
            "durationMS": durationMS,
            "duration": durationMS / 1000,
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
        let durationMS = min(max(track.durationMS, 0), 86_400_000)
        let seconds = durationMS / 1000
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
            "durationMS": durationMS,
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
        // Dedupe before building dictionaries: a script
        // declaring one quality twice must not trap here.
        var seenQualitys = Set<String>()
        let uniqueQualitys = qualitys.filter {
            $0.count <= 32 && seenQualitys.insert($0).inserted
        }.prefix(32).map { $0 }
        if !uniqueQualitys.isEmpty {
            info["types"] = uniqueQualitys.map { ["type": $0] }
            // Per-quality entries carry the hash: 酷狗 lines read
            // `_types[quality].hash` (星海 kg sends it as `hash`
            // alongside `mainHash`) and an empty dict dropped it.
            info["_types"] = Dictionary(
                uniqueQualitys.map { ($0, ["hash": hash]) },
                uniquingKeysWith: { first, _ in first })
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
        // Unknown declared tiers are not picked arbitrarily
        // (declared[0] could be master for a standard
        // request); ask for the wanted tier and let the
        // script decide.
        guard !candidates.isEmpty else { return wanted }
        let atOrBelow = candidates.filter {
            (ordered.firstIndex(of: $0) ?? 0) <= wantedRank
        }
        if let best = atOrBelow.max(by: {
            (ordered.firstIndex(of: $0) ?? 0) < (ordered.firstIndex(of: $1) ?? 0)
        }) {
            return best
        }
        // Everything declared is above the chosen quality:
        // do not silently exceed it (data/bitrate); ask for
        // the wanted tier instead.
        return wanted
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

    /// Declared durations are clamped to a day: a plugin
    /// returning 1e30 (or Infinity) used to trap on
    /// `Int(number)` conversion. The clamped sentinel still
    /// trips the mismatch check against any real track.
    private static let maximumDurationMS = 86_400_000

    private static func clampedDurationMS(_ value: Double,
                                          isMilliseconds: Bool) -> Int? {
        if value.isNaN || value <= 0 { return nil }
        if value.isInfinite { return maximumDurationMS }
        let milliseconds = isMilliseconds || value >= 10_000
            ? value : value * 1000
        return Int(min(milliseconds, Double(maximumDurationMS)))
    }

    /// "0:30" / "1:02:03" clock strings scripts use for interval.
    private static func clockDurationMS(_ text: String) -> Int? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard (2...3).contains(parts.count) else { return nil }
        var seconds = 0.0
        for part in parts {
            guard let value = Double(String(part)), value.isFinite,
                  value >= 0, value <= 86_400 else { return nil }
            seconds = seconds * 60 + value
        }
        return clampedDurationMS(seconds, isMilliseconds: false)
    }

    /// Bare-string lx results have no metadata object, so the
    /// URL itself is screened: path/fragment/host markers,
    /// trial query keys, and any duration the URL encodes
    /// checked against the track's real duration.
    static func isPreviewURL(_ url: URL, trackDurationMS: Int = 0) -> Bool {
        let path = url.path.lowercased()
        let decodedPath = path.removingPercentEncoding ?? path
        if pathMarkers.contains(where: {
            path.contains($0) || decodedPath.contains($0)
        }) { return true }
        if let fragment = url.fragment?.lowercased(),
           pathMarkers.contains(where: { fragment.contains($0) }) {
            return true
        }
        if let host = url.host?.lowercased(),
           host.split(separator: ".").contains(where: {
               ["preview", "trial", "audition", "sample"].contains(String($0))
           }) { return true }
        let durationKeys: Set<String> = [
            "duration", "durationms", "streamduration",
            "playduration", "length", "endtime", "playtime",
        ]
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        for item in (components?.queryItems ?? []).prefix(64) {
            let key = normalized(item.name)
            let value = (item.value ?? "").lowercased()
            if queryMarkerKeys.contains(key), truthyValues.contains(value) {
                return true
            }
            if ["type", "playtype", "listentype"].contains(key),
               ["preview", "trial", "audition", "try"].contains(value) {
                return true
            }
            let declaredMS = clockDurationMS(value)
                ?? Double(value).flatMap {
                    clampedDurationMS($0, isMilliseconds: key.hasSuffix("ms"))
                }
            if key.contains("preview") || key.contains("trial"),
               let declaredMS, declaredMS > 0 {
                return true
            }
            if durationKeys.contains(key), let declaredMS,
               isPreviewDuration(trackDurationMS: trackDurationMS,
                                 streamDurationMS: declaredMS)
                || isDurationMismatch(trackDurationMS: trackDurationMS,
                                      streamDurationMS: declaredMS) {
                return true
            }
        }
        return false
    }

    static func hasPreviewMarker(_ object: [String: Any], depth: Int = 0) -> Bool {
        for (key, value) in object.prefix(512) {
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
                   array.prefix(32).contains(where: {
                       hasPreviewMarker($0, depth: depth + 1)
                   }) {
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
        for (key, value) in object.prefix(512) {
            let normalizedKey = normalized(key)
            switch normalizedKey {
            case "durationms", "streamdurationms", "playdurationms",
                 "duration", "streamduration", "playduration", "interval":
                if let text = value as? String, let clock = clockDurationMS(text) {
                    return clock
                }
                let number = (value as? NSNumber)?.doubleValue
                    ?? (value as? String).flatMap(Double.init)
                if let number,
                   let clamped = clampedDurationMS(
                    number, isMilliseconds: normalizedKey.hasSuffix("ms")) {
                    return clamped
                }
            default:
                break
            }
            if nested == nil,
               ["data", "result", "info", "meta"].contains(normalizedKey),
               let dict = value as? [String: Any] {
                nested = dict
            }
        }
        if depth < 2, let nested {
            return declaredDurationMS(nested, depth: depth + 1)
        }
        return nil
    }

    // Comparisons in Double: trackDurationMS comes from
    // platform data and `trackDurationMS * 85` overflowed
    // (trapped) for absurd values.
    static func isPreviewDuration(trackDurationMS: Int,
                                  streamDurationMS: Int?) -> Bool {
        guard let streamDurationMS, streamDurationMS > 0,
              trackDurationMS > 0 else { return false }
        let track = Double(trackDurationMS)
        let stream = Double(streamDurationMS)
        return track - stream > 12_000 && stream < track * 0.85
    }

    static func isDurationMismatch(trackDurationMS: Int,
                                   streamDurationMS: Int?) -> Bool {
        guard let streamDurationMS, streamDurationMS > 0,
              trackDurationMS > 0 else { return false }
        let track = Double(trackDurationMS)
        let stream = Double(streamDurationMS)
        return stream > track * 1.6 && stream - track > 90_000
    }
}
