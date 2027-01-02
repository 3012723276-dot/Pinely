import Combine
import Foundation

/// Stage 4: installed-plugin registry.
///
/// Scripts live as `<id>.js` under `KitePaths.applicationSupport/Plugins`
/// with an `index.json` describing them. The directory is injectable so
/// tests can use a temporary folder, mirroring `RunLogStore` /
/// `LocalMusicStore`. Plugins are account-independent (they are code the
/// user chose to install, not account data) and start disabled.
@MainActor
final class PluginManager: ObservableObject {
    static let shared = PluginManager()

    /// Hard cap on script size; anything bigger is not a music plugin.
    nonisolated static let maximumScriptBytes = 2 * 1024 * 1024

    enum PluginError: LocalizedError {
        case scriptTooLarge
        case unreadableScript
        case missingManifest
        case unknownPlugin

        var errorDescription: String? {
            switch self {
            case .scriptTooLarge:
                return String(localized: "脚本文件过大，无法导入")
            case .unreadableScript:
                return String(localized: "无法读取脚本文件")
            case .missingManifest:
                return String(localized: "脚本缺少插件声明（kite-plugin 清单或 @name 头）")
            case .unknownPlugin:
                return String(localized: "插件不存在")
            }
        }
    }

    @Published private(set) var plugins: [InstalledPlugin] = []

    private let directory: URL
    /// Tests inject a temp directory; only the real
    /// registry syncs 查看音源 order into Settings.
    private let isDefaultDirectory: Bool
    private var indexURL: URL { directory.appendingPathComponent("index.json") }

    init(directory: URL? = nil) {
        let isDefaultDirectory = directory == nil
        let directory = directory
            ?? KitePaths.applicationSupport.appendingPathComponent("Plugins", isDirectory: true)
        self.directory = directory
        self.isDefaultDirectory = isDefaultDirectory
        var seenIDs = Set<String>()
        self.plugins = Self.loadIndex(
            from: directory.appendingPathComponent("index.json"))
            .compactMap { plugin -> InstalledPlugin? in
                guard seenIDs.insert(plugin.id).inserted else { return nil }
                var repaired = plugin
                repaired.fileName = "\(plugin.id).js"
                return repaired
            }
            .filter { FileManager.default.fileExists(
                atPath: directory.appendingPathComponent($0.fileName).path) }
        // Beta26: seed the bundled lx sources once (default
        // directory only, so tests with a temp directory stay clean).
        if isDefaultDirectory {
            removeRetiredBundledAudioSources()
            seedBundledAudioSourcesIfNeeded()
            enableBundledAudioSourcesOnce()
            // Beta32: plugins imported before the
            // 查看音源 sync existed join the list now.
            syncAudioSourceOrder()
        }
    }

    /// Beta32 (user request): every installed plugin
    /// source — bundled or user-imported — shows up in
    /// 设置 → 查看音源 with its own switch and a place
    /// in the sort order. Called after install/remove
    /// and once at launch; passes this manager's own
    /// list so Settings never reaches back into a
    /// half-initialized `PluginManager.shared`.
    private func syncAudioSourceOrder() {
        guard isDefaultDirectory else { return }
        SettingsManager.shared.syncAudioSourceOrder(
            pluginIDs: plugins
                .filter {
                    $0.manifest.capabilities
                        .contains(.audioSource)
                }
                .map(\.id))
    }

    /// Beta32 (user request): 洛雪独家音源 / 独家音源V5 threw
    /// TypeError on load, so they are deleted, not just unseeded.
    /// Existing installs already have them on disk and enabled;
    /// purge those copies (script file + index entry) on launch.
    /// Their audio-source-order tokens are unknown to
    /// SettingsManager's normalization now and drop out there.
    /// 2026-12-27 (user request): the original six bundled
    /// sources are retired the same way. 2026-12-28 (user
    /// request): 1010 / 七零喵星海聚合 are retired too, so
    /// existing installs purge the seeded 1010 / 七零喵 copies
    /// (script + index entry) and their 查看音源 rows drop out
    /// in normalization. The 星海音乐源 added back later that
    /// day uses the new id `bundled-xinghai-qs`, so this purge
    /// of the old-six `bundled-xinghai` never touches it.
    private func removeRetiredBundledAudioSources() {
        for id in ["bundled-luoxue-dujia", "bundled-dujia-v5",
                   "bundled-quandouyao", "bundled-xinglan",
                   "bundled-xinghai", "bundled-nianxin",
                   "bundled-molan", "bundled-changqing",
                   "bundled-1010", "bundled-qlm"] {
            remove(pluginID: id)
        }
    }

    private func seedBundledAudioSourcesIfNeeded() {
        // Dialen is governed by the 2026-12-27 key, 星海 by
        // its own 2026-12-28 key (see git history): bumping a
        // shared key would resurrect a source the user
        // manually removed.
        reconcileBundledAudioSource(
            id: "bundled-dialen",
            seededKey: "settings.bundledAudioSourcesSeeded20261227")
        reconcileBundledAudioSource(
            id: "bundled-xinghai-qs",
            seededKey: "settings.bundledXinghaiSeeded20261228")
    }

    /// Seeds one bundled source once, then keeps it current:
    /// if the app update ships a newer bundled script, the
    /// installed copy is replaced (enabled state preserved)
    /// instead of running the first-seeded script forever.
    /// The seeded marker is written only after a verified
    /// install, so a failed seed retries next launch instead
    /// of being marked done. A manually removed source is
    /// not resurrected once its marker is set.
    private func reconcileBundledAudioSource(id: String, seededKey: String) {
        guard let entry = BundledAudioSources.all.first(where: { $0.id == id }),
              let script = entry.script else { return }
        if let existing = plugin(id: id) {
            if scriptSource(for: existing) != script
                || existing.manifest.name != entry.name {
                _ = try? install(script: script, idOverride: entry.id,
                                 nameOverride: entry.name)
            }
            // Present and current (or just updated): the
            // seed has demonstrably happened.
            if let current = plugin(id: id),
               scriptSource(for: current) == script {
                UserDefaults.standard.set(true, forKey: seededKey)
            }
            return
        }
        guard !UserDefaults.standard.bool(forKey: seededKey) else { return }
        guard (try? install(script: script, idOverride: entry.id,
                            nameOverride: entry.name)) != nil,
              let installed = plugin(id: id),
              scriptSource(for: installed) == script else { return }
        UserDefaults.standard.set(true, forKey: seededKey)
    }

    /// Beta28 (user request): bundled plugin sources default
    /// ON, manual off afterwards. One-time migration so an
    /// existing install (seeded disabled in Beta26/27) flips
    /// on once and later manual toggles stick. New key for
    /// the 2026-12-27 three-source set so the replacements
    /// also default ON once on existing installs.
    private func enableBundledAudioSourcesOnce() {
        let key = "settings.bundledAudioSourcesDefaultOn20261227"
        if !UserDefaults.standard.bool(forKey: key),
           plugin(id: "bundled-dialen") != nil {
            setEnabled(true, pluginID: "bundled-dialen")
            UserDefaults.standard.set(true, forKey: key)
        }
        // 2026-12-28: 星海 defaults ON once on existing
        // installs too, under its own key so a Dialen the
        // user manually switched off stays off; later manual
        // toggles of 星海 stick the same way.
        let xinghaiKey =
            "settings.bundledXinghaiDefaultOn20261228"
        guard !UserDefaults.standard.bool(forKey: xinghaiKey),
              plugin(id: "bundled-xinghai-qs") != nil else { return }
        setEnabled(true, pluginID: "bundled-xinghai-qs")
        UserDefaults.standard.set(true, forKey: xinghaiKey)
    }

    /// Plugins shown on the 插件 page. Bundled built-in sources
    /// (Dialen / 星海) are excluded unless specially marked in
    /// `BundledAudioSources` — they belong to 查看音源, not to
    /// the user's installed plugins. Playback, seeding and the
    /// 查看音源 sync keep using the full `plugins` list.
    var visiblePlugins: [InstalledPlugin] {
        plugins.filter {
            !BundledAudioSources.isHiddenFromPluginsPage(id: $0.id)
        }
    }

    var enabledPlugins: [InstalledPlugin] {
        plugins.filter(\.isEnabled)
    }

    /// Enabled plugins that declare the audio-source capability, in
    /// install order. This is the plugin leg of the resolution chain.
    var enabledAudioSourcePlugins: [InstalledPlugin] {
        enabledPlugins.filter { $0.manifest.capabilities.contains(.audioSource) }
    }

    func plugin(id: String) -> InstalledPlugin? {
        plugins.first { $0.id == id }
    }

    /// Installs (or replaces) a plugin from script text. The manifest is
    /// parsed from the script header; the script itself is stored verbatim
    /// and only ever executed inside `PluginRuntime`'s sandbox.
    /// Reinstalling keeps the previous enabled state.
    @discardableResult
    func install(script: String, idOverride: String? = nil,
                 nameOverride: String? = nil) throws -> InstalledPlugin {
        guard script.utf8.count <= Self.maximumScriptBytes else {
            throw PluginError.scriptTooLarge
        }
        guard let (parsed, origin) = PluginManifest.parse(script: script) else {
            throw PluginError.missingManifest
        }
        var manifest = parsed
        if let idOverride {
            manifest.id = idOverride
        } else if BundledAudioSources.isReservedID(manifest.id) {
            // A user import claiming a bundled id would
            // overwrite the seeded built-in and vanish from
            // the 插件 page. Rename it to a visible import;
            // reinstalling the same import replaces itself.
            manifest.id = PluginManifest.sanitizedID(
                "\(manifest.id)-imported", fallbackName: manifest.name)
        }
        if let nameOverride { manifest.name = nameOverride }
        let fileName = "\(manifest.id).js"
        let scriptURL = directory.appendingPathComponent(fileName)
        let previousScriptData = try? Data(contentsOf: scriptURL)
        do {
            try FileManager.default.createDirectory(
                at: directory, withIntermediateDirectories: true)
            try Data(script.utf8).write(to: scriptURL, options: .atomic)
        } catch {
            throw PluginError.unreadableScript
        }
        let previous = plugin(id: manifest.id)
        let installed = InstalledPlugin(
            manifest: manifest,
            origin: origin,
            fileName: fileName,
            isEnabled: previous?.isEnabled ?? false,
            installedAt: previous?.installedAt ?? Date()
        )
        let previousPlugins = plugins
        if let index = plugins.firstIndex(where: { $0.id == manifest.id }) {
            plugins[index] = installed
        } else {
            plugins.append(installed)
        }
        guard persistIndex() else {
            // Index did not reach disk: roll back so callers
            // (bundled seeding especially) do not record a
            // success that vanishes next launch.
            plugins = previousPlugins
            if let previousScriptData {
                try? previousScriptData.write(to: scriptURL, options: .atomic)
            } else {
                try? FileManager.default.removeItem(at: scriptURL)
            }
            throw PluginError.unreadableScript
        }
        syncAudioSourceOrder()
        PluginRuntime.shared.invalidate(pluginID: manifest.id)
        RunLogStore.shared.log(
            "插件已安装：\(manifest.name) \(manifest.version)（\(origin.displayName)）",
            category: "plugin")
        return installed
    }

    /// Installs from a user-picked file URL (security-scoped when needed).
    @discardableResult
    func install(fileAt url: URL) throws -> InstalledPlugin {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let data: Data
        do {
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            data = try handle.read(
                upToCount: Self.maximumScriptBytes + 1) ?? Data()
        } catch {
            throw PluginError.unreadableScript
        }
        guard data.count <= Self.maximumScriptBytes else {
            throw PluginError.scriptTooLarge
        }
        guard let script = String(data: data, encoding: .utf8) else {
            throw PluginError.unreadableScript
        }
        return try install(script: script)
    }

    func setEnabled(_ enabled: Bool, pluginID: String) {
        guard let index = plugins.firstIndex(where: { $0.id == pluginID }) else { return }
        let previous = plugins[index].isEnabled
        plugins[index].isEnabled = enabled
        guard persistIndex() else {
            // The toggle did not reach disk; roll back so the
            // UI does not show a state that vanishes (or a
            // disabled plugin that returns) next launch.
            plugins[index].isEnabled = previous
            return
        }
        if !enabled {
            PluginRuntime.shared.invalidate(pluginID: pluginID)
        }
        RunLogStore.shared.log(
            "插件\(enabled ? "已启用" : "已停用")：\(plugins[index].manifest.name)",
            category: "plugin")
    }

    func remove(pluginID: String) {
        guard let plugin = plugin(id: pluginID) else { return }
        let previousPlugins = plugins
        plugins.removeAll { $0.id == pluginID }
        guard persistIndex() else {
            plugins = previousPlugins
            return
        }
        try? FileManager.default.removeItem(
            at: directory.appendingPathComponent("\(plugin.id).js"))
        syncAudioSourceOrder()
        PluginRuntime.shared.invalidate(pluginID: pluginID)
        RunLogStore.shared.log("插件已删除：\(plugin.manifest.name)", category: "plugin")
    }

    /// Offsets are into `visiblePlugins` (what the 插件 page
    /// lists), not the full registry with hidden built-ins.
    func remove(atOffsets offsets: IndexSet) {
        let visible = visiblePlugins
        let ids = offsets.compactMap {
            visible.indices.contains($0) ? visible[$0].id : nil
        }
        ids.forEach { remove(pluginID: $0) }
    }

    /// The stored script text, or nil when the file vanished.
    func scriptSource(for plugin: InstalledPlugin) -> String? {
        let url = directory.appendingPathComponent("\(plugin.id).js")
        guard let data = try? Data(contentsOf: url),
              data.count <= Self.maximumScriptBytes else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func loadIndex(from url: URL) -> [InstalledPlugin] {
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode([InstalledPlugin].self, from: data)
        else { return [] }
        return decoded
    }

    @discardableResult
    private func persistIndex() -> Bool {
        do {
            try FileManager.default.createDirectory(
                at: directory, withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(plugins)
            try data.write(to: indexURL, options: .atomic)
            return true
        } catch {
            RunLogStore.shared.log(
                "插件索引保存失败：\(error.localizedDescription)",
                level: .warning, category: "plugin")
            return false
        }
    }
}
