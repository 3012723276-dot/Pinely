package dev.yuxinqiao.kumone.data.plugins

import dev.yuxinqiao.kumone.data.AudioSourceItem
import dev.yuxinqiao.kumone.data.AudioSources

/**
 * 设置 → 查看音源 linkage for plugin sources, mirroring iOS Beta32:
 * every installed plugin with the audio-source capability shows up in
 * the 查看音源 list with its own switch and a place in the sort order;
 * importing a plugin adds its row automatically, deleting the plugin
 * removes the row.
 *
 * Token shape matches `data/Models.kt`: `plugin:<id>` next to the
 * `builtin:qqmusic / builtin:qishui / builtin:pyncmd /
 * builtin:kugouKuwo` rows.
 *
 * Two switches exist on purpose (iOS parity): the plugin's own enabled
 * flag in [PluginManager] and the row's enabled flag in 查看音源.
 * [AudioSourceScheduler] only tries a plugin when both are on.
 *
 * Coordinator wiring:
 * ```
 * val pluginManager = PluginManager(
 *     context,
 *     onPluginsChanged = { plugins ->
 *         PluginAudioSources.sync(localStoreAdapter, plugins)
 *     },
 *     onInvalidate = runtime::invalidate,
 * )
 * ```
 * where `localStoreAdapter` wraps `LocalStore.audioSources()` /
 * `saveAudioSources()` (same signatures as [AudioSourceStore]; adding
 * `: AudioSourceStore` to LocalStore also works).
 *
 * Default order (user decision 2027-01-02, Android-specific):
 * QQ音乐 / 汽水音乐 / 星海 / Dialen / pyncmd / 酷狗·酷我 — so a
 * newly appearing bundled row slots in before `builtin:pyncmd` in
 * [BundledAudioSources] order （星海 above Dialen), while a newly
 * imported plugin row still slots in before `builtin:kugouKuwo`,
 * never after it. Rows the user already sorted are never moved;
 * the one-time saved-order migration for an untouched old-default
 * list lives in `LocalStore.audioSources()`.
 */
object PluginAudioSources {

    const val TOKEN_PREFIX = "plugin:"

    /** The combined 酷狗/酷我 row; last in the default order, with
     *  plugin sources ahead of it. */
    const val KUGOU_KUWO_TOKEN = AudioSources.KUGOU_KUWO_ID

    /** Bundled rows slot in ahead of pyncmd in the default order. */
    const val PYNCMD_TOKEN = "builtin:pyncmd"

    fun token(pluginID: String): String = TOKEN_PREFIX + pluginID

    fun pluginIDFromToken(token: String): String? =
        token.removePrefix(TOKEN_PREFIX).takeIf { token.startsWith(TOKEN_PREFIX) && it.isNotEmpty() }

    fun isPluginToken(token: String): Boolean = pluginIDFromToken(token) != null

    /** The 查看音源 row for one plugin. New rows mirror the plugin's
     *  enabled state (bundled: on; fresh import: off). */
    fun rowFor(plugin: InstalledPlugin): AudioSourceItem = AudioSourceItem(
        id = token(plugin.id),
        name = plugin.manifest.name,
        locked = false,
        enabled = plugin.isEnabled,
        note = "插件音源",
    )

    /**
     * Reconciles the saved 查看音源 list with the installed plugins:
     * existing rows keep their order, switch state and note (a renamed
     * plugin updates its row name); rows for deleted plugins drop out.
     * Newly appearing bundled rows slot in before pyncmd in
     * [BundledAudioSources] order （星海 above Dialen, regardless of
     * the install order an older build seeded them in); newly
     * imported plugin rows slot in before 酷狗/酷我 in install order.
     * Builtin rows pass through untouched, so a saved user order —
     * including pyncmd dragged to the top — is never reset.
     */
    fun reconcile(
        current: List<AudioSourceItem>,
        plugins: List<InstalledPlugin>,
    ): List<AudioSourceItem> {
        val audioPlugins = plugins.filter {
            PluginCapability.AUDIO_SOURCE in it.manifest.capabilities
        }
        val byToken = audioPlugins.associateBy { token(it.id) }
        val kept = current.mapNotNull { row ->
            if (!isPluginToken(row.id)) {
                row
            } else {
                val plugin = byToken[row.id] ?: return@mapNotNull null
                row.copy(name = plugin.manifest.name)
            }
        }
        val known = kept.map { it.id }.toSet()
        val addedPlugins = audioPlugins.filter { token(it.id) !in known }
        if (addedPlugins.isEmpty()) return kept
        // Bundled rows take their default slot before pyncmd, in
        // BundledAudioSources order — not install order, so an older
        // build that seeded Dialen first cannot resurrect the old
        // default when a row reappears. Imported rows keep the old
        // behaviour: before 酷狗/酷我, in install order.
        val bundledOrder = BundledAudioSources.all.map { it.id }
        val addedBundled = addedPlugins
            .filter { it.id in bundledOrder }
            .sortedBy { bundledOrder.indexOf(it.id) }
            .map { rowFor(it) }
        val addedImported = addedPlugins
            .filter { it.id !in bundledOrder }
            .map { rowFor(it) }
        var result = kept
        if (addedBundled.isNotEmpty()) {
            val anchor = result.indexOfFirst { it.id == PYNCMD_TOKEN }
                .takeIf { it >= 0 }
                ?: result.indexOfFirst { it.id == KUGOU_KUWO_TOKEN }
            result = if (anchor >= 0) {
                result.subList(0, anchor) + addedBundled +
                    result.subList(anchor, result.size)
            } else {
                result + addedBundled
            }
        }
        if (addedImported.isNotEmpty()) {
            val kugouIndex = result.indexOfFirst { it.id == KUGOU_KUWO_TOKEN }
            result = if (kugouIndex >= 0) {
                result.subList(0, kugouIndex) + addedImported +
                    result.subList(kugouIndex, result.size)
            } else {
                result + addedImported
            }
        }
        return result
    }

    /** Reads, reconciles and saves in one step; returns the saved list. */
    fun sync(
        store: AudioSourceStore,
        plugins: List<InstalledPlugin>,
    ): List<AudioSourceItem> {
        val reconciled = reconcile(store.audioSources(), plugins)
        store.saveAudioSources(reconciled)
        return reconciled
    }
}

/**
 * The slice of `LocalStore` this layer needs. `LocalStore` already has
 * both methods with identical signatures; the coordinator either adds
 * this interface to it or passes a two-lambda adapter.
 */
interface AudioSourceStore {
    fun audioSources(): List<AudioSourceItem>
    fun saveAudioSources(items: List<AudioSourceItem>)
}
