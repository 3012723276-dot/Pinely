import ObjectiveC
import SwiftUI

enum AudioQuality: String, CaseIterable, Identifiable {
    // Declaration order is the shared ladder order (selectedTier,
    // offline-cache ranking). The QQ-only tiers sit at their QQ
    // rank: NAC between 标准 and HQ, 臻品音质 / 臻品全景声 above
    // Hi-Res. They are only offered for QQ音乐 (see
    // PlaybackSourceID.qualityTiers); other platforms map them
    // down via `neteaseLevel`.
    case standard
    case nac
    case higher
    case exhigh
    case lossless
    case hires
    case zhenpin
    case atmos

    /// NetEase `level` parameter for this tier: QQ-only tiers map
    /// to the nearest NetEase rung instead of sending a level
    /// NetEase does not know.
    var neteaseLevel: String {
        switch self {
        case .nac: return AudioQuality.standard.rawValue
        case .zhenpin, .atmos: return AudioQuality.hires.rawValue
        default: return rawValue
        }
    }

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .standard: return AppLanguageBundle.localizedString("标准")
        case .nac: return "NAC"
        case .higher: return AppLanguageBundle.localizedString("较高")
        case .exhigh: return AppLanguageBundle.localizedString("极高")
        case .lossless: return AppLanguageBundle.localizedString("无损")
        case .hires: return "Hi-Res"
        case .zhenpin: return AppLanguageBundle.localizedString("臻品音质")
        case .atmos: return AppLanguageBundle.localizedString("臻品全景声")
        }
    }

    var badge: String {
        switch self {
        case .standard: return AppLanguageBundle.localizedString("标准")
        case .nac: return "NAC"
        case .higher: return AppLanguageBundle.localizedString("较高")
        case .exhigh: return AppLanguageBundle.localizedString("极高")
        case .lossless: return AppLanguageBundle.localizedString("无损")
        case .hires: return AppLanguageBundle.localizedString("高解析")
        case .zhenpin: return AppLanguageBundle.localizedString("臻品音质")
        case .atmos: return AppLanguageBundle.localizedString("臻品全景声")
        }
    }
}

enum AppAppearance: String, CaseIterable, Identifiable {
    case auto, light, dark

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .auto: return AppLanguageBundle.localizedString("跟随系统")
        case .light: return AppLanguageBundle.localizedString("浅色")
        case .dark: return AppLanguageBundle.localizedString("深色")
        }
    }

    var colorScheme: ColorScheme? {
        switch self {
        case .auto: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

/// In-app language (beta2). Each option is always shown in its own script —
/// never translated — so 简体中文 stays 简体中文, 繁體中文 stays 繁體中文,
/// and English stays English, whichever UI language is active.
enum AppLanguage: String, CaseIterable, Identifiable {
    case simplifiedChinese = "zh-Hans"
    case traditionalChinese = "zh-Hant"
    case english = "en"
    case japanese = "ja"
    case korean = "ko"

    var id: String { rawValue }

    var nativeName: String {
        switch self {
        case .simplifiedChinese: return "简体中文"
        case .traditionalChinese: return "繁體中文"
        case .english: return "English"
        case .japanese: return "日本語"
        case .korean: return "한국어"
        }
    }

    /// The language the app bundle itself would pick for the system language.
    static var systemDefault: AppLanguage {
        let first = Bundle.main.preferredLocalizations.first ?? ""
        if first.hasPrefix("zh-Hant") { return .traditionalChinese }
        if first.hasPrefix("zh") { return .simplifiedChinese }
        if first.hasPrefix("ja") { return .japanese }
        if first.hasPrefix("ko") { return .korean }
        return .english
    }
}

/// What to show above Japanese lyrics.
enum LyricsAnnotation: String, CaseIterable, Identifiable {
    case off
    case romaji
    case furigana

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .off: return AppLanguageBundle.localizedString("关闭")
        case .romaji: return AppLanguageBundle.localizedString("罗马音")
        case .furigana: return AppLanguageBundle.localizedString("汉字读音")
        }
    }
}

public enum NowPlayingMode: String, CaseIterable, Identifiable {
    case vinyl
    case classic
    case immersive
    case minimal

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .vinyl: return AppLanguageBundle.localizedString("黑胶模式")
        case .classic: return AppLanguageBundle.localizedString("经典模式")
        case .immersive: return AppLanguageBundle.localizedString("沉浸模式")
        case .minimal: return AppLanguageBundle.localizedString("简洁模式")
        }
    }
}

@MainActor
final class SettingsManager: ObservableObject {
    static let shared = SettingsManager()

    /// Internal rather than private: `AudioCache` reads its own limit straight
    /// from `UserDefaults` before any settings object exists, and must spell
    /// the key the same way.
    enum Keys {
        static let quality = "settings.audioQuality"
        static let appearance = "settings.appearance"
        static let nowPlayingMode = "settings.nowPlayingMode"
        static let openAlbumOnArtworkClick = "settings.openAlbumOnArtworkClick"
        static let lockScreenLyrics = "settings.lockScreenLyrics"
        static let showTranslation = "settings.showLyricsTranslation"
        static let showRomaji = "settings.showLyricsRomaji"  // migrated to `annotation`
        static let annotation = "settings.lyricsAnnotation"
        static let verbatimLyrics = "settings.verbatimLyrics"
        static let volume = "settings.volume"
        static let fmMode = "settings.fmMode"
        static let unblock = "settings.enableUnblock"
        static let unblockSources = "settings.enabledUnblockSources"
        static let autoCheckUpdates = "settings.autoCheckUpdates"
        static let desktopLyrics = "settings.showDesktopLyrics"
        #if os(macOS)
        static let automix = "settings.automixEnabled"
        static let automixTransitions = "settings.automixTransitions"
        static let automixOrder = "settings.automixOrder"
        static let automixStems = "settings.automixStems"
        static let loudnessCompensation = "settings.loudnessCompensation"
        static let audioCacheLimit = "settings.audioCacheLimit"
        static let outputDevice = "settings.outputDeviceUID"
        #endif
        static let desktopLyricsCentered = "settings.desktopLyricsCentered"
        static let language = "settings.appLanguage"
        static let mainWindowAmbientBackground = "settings.showMainWindowAmbientBackground"
        static let mainWindowAmbientBackgroundIntensity = "settings.mainWindowAmbientBackgroundIntensity"
        static let hasSeenOnboarding = "settings.hasSeenOnboarding"
        static let fluidNowPlayingBackground = "settings.fluidNowPlayingBackground"
        static let winterSnowfall = "settings.winterSnowfall"
        static let winterSnowfallCoverFlow = "settings.winterSnowfallCoverFlow"
        static let winterSnowfallTilt = "settings.winterSnowfallTilt"
        static let winterSnowfallTiltIntensity = "settings.winterSnowfallTiltIntensity"
        static let winterSnowfallSize = "settings.winterSnowfallSize"
        static let winterSnowfallCount = "settings.winterSnowfallCount"
        static let winterSnowfallSpeed = "settings.winterSnowfallSpeed"
        static let winterSnowfallRebased = "settings.winterSnowfallRebased20261227"
        static let coverFlowEnabled = "settings.coverFlowEnabled"
        static let showMembershipBadge = "settings.showMembershipBadge"
        static let showMembershipBadgeDefaultOn = "settings.showMembershipBadgeDefaultOn20261228"
        static let playbackSourceOrder = "settings.playbackSourceOrder"
        static let commonMusicPlatform = "settings.commonMusicPlatform"
        static let preferredPlaybackSource = "settings.preferredPlaybackSource"
        static let enableAudioCache = "settings.enableAudioCache"
        static let enablePluginAudioSources = "settings.enablePluginAudioSources"
        static let enablePluginAudioSourcesDefaultOn = "settings.enablePluginAudioSourcesDefaultOn20261228"
        static let audioSourceOrder = "settings.audioSourceOrder"
        static let audioCacheSizeMB = "settings.audioCacheSizeMB"
        static let audioCacheAutomatic = "settings.audioCacheAutomatic"
    }

    @Published var audioQuality: AudioQuality {
        didSet { UserDefaults.standard.set(audioQuality.rawValue, forKey: Keys.quality) }
    }

    static let audioCacheSizeRangeMB = 100...10_000
    static let audioCacheSizeStepMB = 100

    /// Use locally stored audio files before resolving a remote source and
    /// retain completed remote playback for future requests.
    @Published var enableAudioCache: Bool {
        didSet { UserDefaults.standard.set(enableAudioCache, forKey: Keys.enableAudioCache) }
    }

    /// Size the song cache from the device's free space instead of
    /// `audioCacheSizeMB`; see `AutomaticCacheLimit`.
    @Published var audioCacheAutomatic: Bool {
        didSet { UserDefaults.standard.set(audioCacheAutomatic, forKey: Keys.audioCacheAutomatic) }
    }

    static func normalizedAudioCacheSizeMB(_ value: Int) -> Int {
        let boundedValue = min(
            max(value, audioCacheSizeRangeMB.lowerBound),
            audioCacheSizeRangeMB.upperBound
        )
        let distanceFromLowerBound = boundedValue - audioCacheSizeRangeMB.lowerBound
        return audioCacheSizeRangeMB.lowerBound
            + Int((Double(distanceFromLowerBound) / Double(audioCacheSizeStepMB)).rounded())
                * audioCacheSizeStepMB
    }

    @Published var audioCacheSizeMB: Int {
        didSet {
            let normalizedValue = Self.normalizedAudioCacheSizeMB(audioCacheSizeMB)
            guard normalizedValue == audioCacheSizeMB else {
                audioCacheSizeMB = normalizedValue
                return
            }
            UserDefaults.standard.set(audioCacheSizeMB, forKey: Keys.audioCacheSizeMB)
        }
    }

    @Published var appearance: AppAppearance {
        didSet { UserDefaults.standard.set(appearance.rawValue, forKey: Keys.appearance) }
    }

    /// Explicit in-app language choice, or nil to follow the system language.
    /// The picker only offers the three languages; there is no "follow system"
    /// row — once a language is picked it stays picked.
    @Published var appLanguage: AppLanguage? {
        didSet {
            if let appLanguage {
                UserDefaults.standard.set(appLanguage.rawValue, forKey: Keys.language)
            } else {
                UserDefaults.standard.removeObject(forKey: Keys.language)
            }
            AppLanguageBundle.install()
        }
    }

    /// The language actually in use: the explicit choice, or the system one.
    var effectiveAppLanguage: AppLanguage { appLanguage ?? .systemDefault }

    /// Picker order: the current language first, then the other two in
    /// canonical order (Simplified, Traditional, English).
    var orderedAppLanguages: [AppLanguage] {
        [effectiveAppLanguage] + AppLanguage.allCases.filter { $0 != effectiveAppLanguage }
    }

    @Published var nowPlayingMode: NowPlayingMode {
        didSet { UserDefaults.standard.set(nowPlayingMode.rawValue, forKey: Keys.nowPlayingMode) }
    }

    @Published var openAlbumOnArtworkClick: Bool {
        didSet { UserDefaults.standard.set(openAlbumOnArtworkClick, forKey: Keys.openAlbumOnArtworkClick) }
    }

    /// Provide lyrics to the system player (lock screen / Control Center)
    /// via MPMediaItemPropertyLyrics (0.1.7). Stored on both platforms;
    /// only surfaced by iOS's player UI.
    @Published var lockScreenLyrics: Bool {
        didSet { UserDefaults.standard.set(lockScreenLyrics, forKey: Keys.lockScreenLyrics) }
    }

    @Published var showLyricsTranslation: Bool {
        didSet { UserDefaults.standard.set(showLyricsTranslation, forKey: Keys.showTranslation) }
    }

    /// Check for updates on launch. When off, no update sheet appears
    /// automatically; the user can still check manually (#42).
    @Published var autoCheckUpdates: Bool {
        didSet {
            UserDefaults.standard.set(autoCheckUpdates, forKey: Keys.autoCheckUpdates)
            #if os(macOS)
            UpdaterManager.shared.setAutomaticChecks(autoCheckUpdates)
            #endif
        }
    }

    /// Reading shown for Japanese lyrics: a romaji line above, furigana over
    /// the kanji, or nothing.
    @Published var lyricsAnnotation: LyricsAnnotation {
        didSet { UserDefaults.standard.set(lyricsAnnotation.rawValue, forKey: Keys.annotation) }
    }

    /// Karaoke-style word-by-word highlighting: NetEase's own timing when the
    /// song has verbatim (yrc) lyrics, else the line's time spread across its
    /// characters.
    @Published var verbatimLyrics: Bool {
        didSet { UserDefaults.standard.set(verbatimLyrics, forKey: Keys.verbatimLyrics) }
    }

    /// Resolve gray tracks from third-party sources (UnblockNeteaseMusic-style).
    @Published var enableUnblock: Bool {
        didSet { UserDefaults.standard.set(enableUnblock, forKey: Keys.unblock) }
    }

    /// Built-in third-party sources eligible for gray-track resolution.
    @Published var enabledAudioSourceIDs: Set<AudioSourceID> {
        didSet {
            UserDefaults.standard.set(
                enabledAudioSourceIDs.map(\.rawValue).sorted(),
                forKey: Keys.unblockSources
            )
        }
    }

    var canResolveUnblockedTracks: Bool {
        enableUnblock && (!enabledAudioSourceIDs.isEmpty
            || (enablePluginAudioSources
                && !PluginManager.shared.enabledAudioSourcePlugins.isEmpty))
    }

    /// Stage 4 (iOS): allow enabled plugins / custom-source scripts to
    /// join gray-track resolution. Default on (2026-12-28); the user
    /// can still switch it off here, and each plugin keeps its own
    /// enabled state.
    @Published var enablePluginAudioSources: Bool {
        didSet {
            UserDefaults.standard.set(
                enablePluginAudioSources, forKey: Keys.enablePluginAudioSources)
        }
    }

    /// Beta31: unified audio-source order for 查看音源 —
    /// built-ins, plugin sources (bundled and
    /// user-imported alike) and the combined 酷狗/酷我
    /// row in one reorderable list. Gray tracks try
    /// enabled sources in exactly this order. Tokens:
    /// "builtin:<id>", "plugin:<id>", "builtin:kugouKuwo".
    /// Beta32: importing a plugin source syncs it into
    /// this list (see `syncAudioSourceOrder(pluginIDs:)`)
    /// so it can be switched and sorted here too.
    @Published var audioSourceOrder: [String] {
        didSet {
            UserDefaults.standard.set(
                audioSourceOrder, forKey: Keys.audioSourceOrder)
        }
    }

    static var defaultAudioSourceOrder: [String] {
        defaultAudioSourceOrder(
            pluginIDs: BundledAudioSources.all.map(\.id))
    }

    /// Default order for a given set of installed plugin
    /// sources: QQ音乐 → 汽水音乐 → 星海音乐源 →
    /// Dialen音源 → pyncmd → user-imported plugins →
    /// 酷狗/酷我 (2027-01-02, matching Android).
    static func defaultAudioSourceOrder(
        pluginIDs: [String]
    ) -> [String] {
        var seen = Set<String>()
        let uniquePluginIDs = pluginIDs.filter {
            seen.insert($0).inserted
        }
        let bundledTokens = [
            "bundled-xinghai-qs", "bundled-dialen",
        ].filter(uniquePluginIDs.contains)
            .map { "plugin:\($0)" }
        let importedTokens = uniquePluginIDs
            .filter {
                $0 != "bundled-xinghai-qs"
                    && $0 != "bundled-dialen"
            }
            .map { "plugin:\($0)" }
        return ["builtin:qqmusic", "builtin:qishui"]
            + bundledTokens
            + ["builtin:pyncmd"]
            + importedTokens
            + ["builtin:kugouKuwo"]
    }

    private static let oldDefaultAudioSourceOrder = [
        "builtin:qqmusic", "builtin:qishui",
        "builtin:pyncmd", "plugin:bundled-dialen",
        "plugin:bundled-xinghai-qs", "builtin:kugouKuwo",
    ]
    private static let newDefaultAudioSourceOrder = [
        "builtin:qqmusic", "builtin:qishui",
        "plugin:bundled-xinghai-qs",
        "plugin:bundled-dialen", "builtin:pyncmd",
        "builtin:kugouKuwo",
    ]

    /// One-time default-order migration: only a saved list
    /// whose bundled rows are exactly the old default, in
    /// relative order, moves to the new default. Imported
    /// plugin rows keep their exact slots; any hand-sorted
    /// bundled order is returned untouched.
    /// Every bundled order that was ever shipped as the untouched
    /// default, newest first. Earlier defaults (星海 missing or
    /// behind pyncmd/Dialen) must migrate too — normalized order
    /// alone would slot a missing 星海 just before 酷狗/酷我.
    private static let knownDefaultAudioSourceOrders: [[String]] = [
        oldDefaultAudioSourceOrder,
        ["builtin:qqmusic", "builtin:qishui", "builtin:pyncmd",
         "plugin:bundled-xinghai-qs", "plugin:bundled-dialen",
         "builtin:kugouKuwo"],
        ["builtin:qqmusic", "builtin:qishui",
         "plugin:bundled-dialen", "plugin:bundled-xinghai-qs",
         "builtin:pyncmd", "builtin:kugouKuwo"],
        ["builtin:qqmusic", "builtin:qishui", "builtin:pyncmd",
         "plugin:bundled-dialen", "builtin:kugouKuwo"],
        ["builtin:qqmusic", "builtin:qishui", "builtin:pyncmd",
         "builtin:kugouKuwo"],
    ]

    static func migratedBundledDefaultAudioSourceOrder(
        _ raw: [String]
    ) -> [String] {
        let bundled = Set(newDefaultAudioSourceOrder)
        let savedBundled = raw.filter(bundled.contains)
        guard knownDefaultAudioSourceOrders.contains(savedBundled),
              savedBundled != newDefaultAudioSourceOrder else {
            return raw
        }
        // New bundled default in place; imported plugin rows keep
        // their relative slots (clamped to the new length).
        var result = newDefaultAudioSourceOrder
        for (index, token) in raw.enumerated()
        where !bundled.contains(token) {
            result.insert(token, at: min(index, result.count))
        }
        return result
    }

    /// Beta32: reconcile the saved order with the plugin
    /// sources actually installed. A newly imported
    /// plugin source appears in 查看音源 (before
    /// 酷狗/酷我） ready to switch and sort; a deleted
    /// plugin's token drops out; the user's existing
    /// order for everything else is untouched.
    /// `PluginManager` calls this on install/remove and
    /// once at launch (for plugins imported before this
    /// sync existed), passing its own plugin list so
    /// nothing here reaches back into `PluginManager`
    /// while it is still initializing.
    func syncAudioSourceOrder(pluginIDs: [String]) {
        let synced = Self.normalizedAudioSourceOrder(
            audioSourceOrder, pluginIDs: pluginIDs)
        if synced != audioSourceOrder {
            audioSourceOrder = synced
        }
    }

    /// Keeps the saved order, drops unknown tokens, and
    /// slots any missing source back at its default place
    /// (new plugin sources land before 酷狗/酷我）.
    /// `pluginIDs` is every installed audio-source
    /// plugin; it defaults to just the bundled ones for
    /// callers that run before `PluginManager` exists.
    /// Those early callers pass
    /// `preserveUnknownPluginTokens` so a user-imported
    /// plugin keeps its sorted place until
    /// `PluginManager` launches and syncs for real
    /// (that sync is what drops deleted plugins).
    static func normalizedAudioSourceOrder(
        _ raw: [String],
        pluginIDs: [String] = BundledAudioSources.all.map(\.id),
        preserveUnknownPluginTokens: Bool = false
    ) -> [String] {
        let defaults = defaultAudioSourceOrder(
            pluginIDs: pluginIDs)
        let known = Set(defaults)
        var order: [String] = []
        for token in raw
        where (known.contains(token)
               || (preserveUnknownPluginTokens
                   && token.hasPrefix("plugin:")))
            && !order.contains(token) {
            order.append(token)
        }
        for token in defaults where !order.contains(token) {
            if token == "builtin:kugouKuwo" {
                order.append(token)
            } else if let index = order.firstIndex(
                of: "builtin:kugouKuwo") {
                order.insert(token, at: index)
            } else {
                order.append(token)
            }
        }
        return order
    }

    /// Floating desktop lyrics window (LyricsX-style).
    @Published var showDesktopLyrics: Bool {
        didSet { UserDefaults.standard.set(showDesktopLyrics, forKey: Keys.desktopLyrics) }
    }
    #if os(macOS)

    /// The AutoMix master switch. Off means no per-track analysis at all, and
    /// every sub-setting below is inert. Opt-in: AutoMix costs CPU (analysis),
    /// sometimes network (the order's candidates) and sometimes GPU (stems),
    /// so it does not turn itself on. macOS-only for now (spec §7).
    @Published var automixEnabled: Bool {
        didSet { UserDefaults.standard.set(automixEnabled, forKey: Keys.automix) }
    }

    /// Beat-matched / crossfaded hand-overs between queue tracks. Off still
    /// gives gapless playback, and off is *only* a statement about the seam:
    /// analysis still runs when another sub-setting below wants it.
    @Published var automixTransitionsEnabled: Bool {
        didSet {
            UserDefaults.standard.set(automixTransitionsEnabled,
                                      forKey: Keys.automixTransitions)
        }
    }

    /// The `.autoMix` queue order — reorder the queue by how well the seams
    /// come out. It scores candidates, which means downloading tracks the
    /// listener has not asked for yet, so it is off by default even under an
    /// AutoMix that is on.
    @Published var automixOrderEnabled: Bool {
        didSet { UserDefaults.standard.set(automixOrderEnabled, forKey: Keys.automixOrder) }
    }

    /// Let a hand-over separate stems on the GPU. Real money in heat and
    /// battery, and it needs a model on disk, so it is opt-in on top of
    /// opt-in; without it every gesture plays its whole-mix form.
    @Published var automixStemsEnabled: Bool {
        didSet { UserDefaults.standard.set(automixStemsEnabled, forKey: Keys.automixStems) }
    }

    /// Even out mastering loudness differences between songs, so the next
    /// track does not arrive several dB louder. Needs AutoMix's per-track
    /// analysis, so it is inert while AutoMix is off.
    @Published var loudnessCompensationEnabled: Bool {
        didSet {
            UserDefaults.standard.set(loudnessCompensationEnabled,
                                      forKey: Keys.loudnessCompensation)
        }
    }

    /// Audio cache LRU limit in bytes; 0 = unlimited. AudioCache reads the
    /// same defaults key at startup and receives changes from here.
    @Published var audioCacheLimit: Int64 {
        didSet {
            UserDefaults.standard.set(audioCacheLimit, forKey: Keys.audioCacheLimit)
            Task { await EngineAudioCache.shared.setLimitBytes(audioCacheLimit) }
        }
    }

    /// CoreAudio UID of the chosen output device; "" follows the system
    /// default. UID rather than the numeric AudioDeviceID, which is not
    /// stable across launches. Written by `AudioOutputController`.
    @Published var outputDeviceUID: String {
        didSet { UserDefaults.standard.set(outputDeviceUID, forKey: Keys.outputDevice) }
    }
    #endif

    /// Lock the desktop-lyrics capsule to the horizontal centre of the screen
    /// instead of the free-drag position (#48).
    @Published var desktopLyricsCentered: Bool {
        didSet { UserDefaults.standard.set(desktopLyricsCentered, forKey: Keys.desktopLyricsCentered) }
    }

    static let mainWindowAmbientBackgroundIntensityRange = 0.5...1.5

    #if os(macOS)
    /// Default song-cache ceiling, shared with `AudioCache` so the two cannot
    /// disagree about what "unset" means.
    nonisolated static let defaultAudioCacheLimit: Int64 = 2_147_483_648  // 2 GB
    #endif

    /// Artwork-tinted overlay on the main app interface.
    @Published var showMainWindowAmbientBackground: Bool {
        didSet {
            UserDefaults.standard.set(
                showMainWindowAmbientBackground,
                forKey: Keys.mainWindowAmbientBackground
            )
        }
    }

    /// Multiplier applied to the main interface's artwork tint.
    @Published var mainWindowAmbientBackgroundIntensity: Double {
        didSet {
            UserDefaults.standard.set(
                mainWindowAmbientBackgroundIntensity,
                forKey: Keys.mainWindowAmbientBackgroundIntensity
            )
        }
    }
    /// Whether the iOS first-launch onboarding has been completed or
    /// skipped. Re-openable from Settings regardless of this flag.
    @Published var hasSeenOnboarding: Bool {
        didSet { UserDefaults.standard.set(hasSeenOnboarding, forKey: Keys.hasSeenOnboarding) }
    }

    /// Stage 3 (iOS): slowly flowing artwork-tinted layer over the
    /// now-playing backdrop. Still pauses itself for Reduce Motion and
    /// Low Power Mode; this switch turns it off entirely.
    @Published var fluidNowPlayingBackground: Bool {
        didSet {
            UserDefaults.standard.set(
                fluidNowPlayingBackground, forKey: Keys.fluidNowPlayingBackground)
        }
    }

    /// 冬季特别版：持续满屏下雪的冬季氛围层，默认开启。
    /// 总开关：关掉时连带关掉横屏封面流下雪，设置里雪栏
    /// 收起只留这一个开关；重新打开时默认同时打开横屏
    /// 封面流下雪、整栏展开，封面流开关仍可再手动关掉
    /// （手动关只影响封面流，不回头关总开关）。
    @Published var winterSnowfall: Bool {
        didSet {
            UserDefaults.standard.set(winterSnowfall, forKey: Keys.winterSnowfall)
            if winterSnowfall {
                if !oldValue, !winterSnowfallCoverFlow {
                    winterSnowfallCoverFlow = true
                }
            } else if winterSnowfallCoverFlow {
                winterSnowfallCoverFlow = false
            }
        }
    }

    /// 横屏封面流状态下是否下雪，默认开启；受冬季下雪总
    /// 开关管辖，总开关关时它也关，总开关重新打开时它
    /// 默认跟着打开，之后可手动关。
    @Published var winterSnowfallCoverFlow: Bool {
        didSet { UserDefaults.standard.set(winterSnowfallCoverFlow, forKey: Keys.winterSnowfallCoverFlow) }
    }

    /// 雪花随手机倾斜飘：手机往左偏雪往左飘、往右偏雪
    /// 往右飘，落在卡片顶边上的积雪也跟着沿顶边滑动。
    /// 默认开启；关掉雪只从上往下落、积雪不动。
    @Published var winterSnowfallTilt: Bool {
        didSet { UserDefaults.standard.set(winterSnowfallTilt, forKey: Keys.winterSnowfallTilt) }
    }

    /// 重力感应强度：倾斜时雪飘/积雪滑动的程度倍率，
    /// 默认 1.0（100%），范围 50%–200%。只在「雪花随
    /// 手机倾斜」打开时显示和生效。
    static let winterSnowfallTiltIntensityRange = 0.5...2.0

    @Published var winterSnowfallTiltIntensity: Double {
        didSet { UserDefaults.standard.set(winterSnowfallTiltIntensity, forKey: Keys.winterSnowfallTiltIntensity) }
    }

    /// 雪花大小/数量/速度默认都是 1.0（100%）。大小和数量
    /// 的基础值已按原 50% 的效果定：现在 100% 就是原来
    /// 50% 的大小和数量，200% 等于原来的 100%。
    static let winterSnowfallSizeRange = 0.5...2.0
    static let winterSnowfallCountRange = 0.5...2.0
    static let winterSnowfallSpeedRange = 0.5...2.0

    @Published var winterSnowfallSize: Double {
        didSet { UserDefaults.standard.set(winterSnowfallSize, forKey: Keys.winterSnowfallSize) }
    }

    @Published var winterSnowfallCount: Double {
        didSet { UserDefaults.standard.set(winterSnowfallCount, forKey: Keys.winterSnowfallCount) }
    }

    @Published var winterSnowfallSpeed: Double {
        didSet { UserDefaults.standard.set(winterSnowfallSpeed, forKey: Keys.winterSnowfallSpeed) }
    }

    /// Stage 3 (iOS): iPhone landscape shows the library playlists as a
    /// Cover Flow instead of the list. Portrait always keeps the list.
    @Published var coverFlowEnabled: Bool {
        didSet { UserDefaults.standard.set(coverFlowEnabled, forKey: Keys.coverFlowEnabled) }
    }

    /// Beta8: show the membership badge （黑胶/绿钻/SVIP level) next
    /// to the account nickname in「我的」and in the account
    /// switcher list. On by default (2026-12-28); the user can turn
    /// it off in Settings → 外观， between 语言 and 点击封面打开专辑.
    @Published var showMembershipBadge: Bool {
        didSet {
            UserDefaults.standard.set(
                showMembershipBadge, forKey: Keys.showMembershipBadge)
        }
    }

    /// Beta33: 常用音乐软件 — display only. It decides which
    /// platform 我喜欢的音乐 opens on and which platform's
    /// section 我的歌单 shows first. It must never influence
    /// playback/source order: gray tracks and cross-platform
    /// fallback follow 设置 → 查看音源 (`audioSourceOrder`).
    /// One of 网易云 / QQ音乐 / 汽水音乐 (never 插件）.
    @Published var commonMusicPlatform: PlaybackSourceID {
        didSet {
            UserDefaults.standard.set(
                commonMusicPlatform.rawValue,
                forKey: Keys.commonMusicPlatform)
        }
    }

    /// Cross-platform playback order, derived from the
    /// 查看音源 list the user sorts (Beta33 replaced the
    /// deleted 播放源顺序 page with this derivation).
    var playbackSourceOrder: [PlaybackSourceID] {
        PlaybackSourceID.fromAudioSourceOrder(audioSourceOrder)
    }

    /// Beta8: source pinned by a manual switch in the player menu.
    /// Sits ahead of the 查看音源-derived order and persists until
    /// the next manual switch.
    @Published var preferredPlaybackSource: PlaybackSourceID? {
        didSet {
            if let preferredPlaybackSource {
                UserDefaults.standard.set(
                    preferredPlaybackSource.rawValue,
                    forKey: Keys.preferredPlaybackSource)
            } else {
                UserDefaults.standard.removeObject(
                    forKey: Keys.preferredPlaybackSource)
            }
        }
    }

    /// The source playback currently aims at: the manual pin when
    /// set, otherwise the head of the order.
    var effectivePlaybackSource: PlaybackSourceID {
        preferredPlaybackSource ?? playbackSourceOrder.first ?? .netease
    }

    /// 静态助手：init 里嵌套函数会报 closure captures
    /// 'self' before all members were initialized，抽出来。
    private static func rebasedSnowfallValue(
        _ defaults: UserDefaults, key: String,
        range: ClosedRange<Double>, rebased: Bool
    ) -> Double {
        guard let stored = defaults.object(forKey: key) as? Double else { return 1.0 }
        let value = rebased ? stored : stored * 2
        return min(max(value, range.lowerBound), range.upperBound)
    }

    private init() {
        let defaults = UserDefaults.standard
        hasSeenOnboarding = defaults.object(forKey: Keys.hasSeenOnboarding) as? Bool ?? false
        fluidNowPlayingBackground = defaults.object(
            forKey: Keys.fluidNowPlayingBackground) as? Bool ?? true
        coverFlowEnabled = defaults.object(forKey: Keys.coverFlowEnabled) as? Bool ?? true
        let storedWinterSnowfall = defaults.object(forKey: Keys.winterSnowfall) as? Bool ?? true
        winterSnowfall = storedWinterSnowfall
        // 总开关关着时封面流开关不许单独开着（旧版本存下
        // 的冬季关/封面流开状态在这里纠正并写回）。
        winterSnowfallCoverFlow = storedWinterSnowfall
            && (defaults.object(forKey: Keys.winterSnowfallCoverFlow) as? Bool ?? true)
        if !storedWinterSnowfall {
            defaults.set(false, forKey: Keys.winterSnowfallCoverFlow)
        }
        winterSnowfallTilt = defaults.object(forKey: Keys.winterSnowfallTilt) as? Bool ?? true
        winterSnowfallTiltIntensity = min(max(defaults.object(forKey: Keys.winterSnowfallTiltIntensity) as? Double ?? 1.0, Self.winterSnowfallTiltIntensityRange.lowerBound), Self.winterSnowfallTiltIntensityRange.upperBound)
        // 大小/数量基础值重定（原 50% 效果 = 现在 100%）：
        // 旧存值一次性乘 2 换算，视觉效果不变（原来调到
        // 50% 的升级后显示 100%、雪还是那么大那么多）；
        // 没存过的新用户直接默认 100%。
        let snowfallRebased = defaults.object(forKey: Keys.winterSnowfallRebased) as? Bool ?? false
        let rebasedWinterSnowfallSize = Self.rebasedSnowfallValue(
            defaults, key: Keys.winterSnowfallSize,
            range: Self.winterSnowfallSizeRange, rebased: snowfallRebased)
        let rebasedWinterSnowfallCount = Self.rebasedSnowfallValue(
            defaults, key: Keys.winterSnowfallCount,
            range: Self.winterSnowfallCountRange, rebased: snowfallRebased)
        winterSnowfallSize = rebasedWinterSnowfallSize
        winterSnowfallCount = rebasedWinterSnowfallCount
        if !snowfallRebased {
            defaults.set(rebasedWinterSnowfallSize, forKey: Keys.winterSnowfallSize)
            defaults.set(rebasedWinterSnowfallCount, forKey: Keys.winterSnowfallCount)
            defaults.set(true, forKey: Keys.winterSnowfallRebased)
        }
        winterSnowfallSpeed = min(max(defaults.object(forKey: Keys.winterSnowfallSpeed) as? Double ?? 1.0, Self.winterSnowfallSpeedRange.lowerBound), Self.winterSnowfallSpeedRange.upperBound)
        // 显示会员标识改默认开启（2026-12-28）：旧版本默认关，
        // 存过 false 的老用户光改兜底值看不到变化，所以一次性
        // 迁移把开关打开并写回；迁移只跑一次，之后用户手动
        // 关掉就保持关，不回弹。新装用户直接默认开。
        let membershipBadgeDefaulted = defaults.object(
            forKey: Keys.showMembershipBadgeDefaultOn) as? Bool ?? false
        if membershipBadgeDefaulted {
            showMembershipBadge = defaults.object(
                forKey: Keys.showMembershipBadge) as? Bool ?? true
        } else {
            showMembershipBadge = true
            defaults.set(true, forKey: Keys.showMembershipBadge)
            defaults.set(true, forKey: Keys.showMembershipBadgeDefaultOn)
        }
        // Beta33 migration: 常用音乐软件 starts from the head
        // music platform of the deleted 播放源顺序， so the
        // 我喜欢 default tab does not jump on upgrade.
        commonMusicPlatform = defaults.string(
            forKey: Keys.commonMusicPlatform)
            .flatMap(PlaybackSourceID.init(rawValue:))
            .flatMap { $0 == .plugin ? nil : $0 }
            ?? PlaybackSourceID.firstMusicPlatform(
                in: PlaybackSourceID.normalizedOrder(
                    defaults.stringArray(
                        forKey: Keys.playbackSourceOrder) ?? []))
        preferredPlaybackSource = defaults.string(
            forKey: Keys.preferredPlaybackSource)
            .flatMap(PlaybackSourceID.init(rawValue:))
        audioQuality = defaults.string(forKey: Keys.quality).flatMap(AudioQuality.init) ?? .exhigh
        enableAudioCache = defaults.object(forKey: Keys.enableAudioCache) as? Bool ?? true
        // A size somebody chose stays chosen; the untouched default becomes automatic.
        // Legacy inference (stored size == old default ⇒ automatic)
        // runs once and is then persisted as an explicit choice, so
        // a later default-size change or a hand-picked size equal to
        // the default can never flip the mode on restart.
        if let storedAutomatic = defaults.object(
            forKey: Keys.audioCacheAutomatic) as? Bool {
            audioCacheAutomatic = storedAutomatic
        } else {
            let inferredAutomatic = (defaults.object(
                forKey: Keys.audioCacheSizeMB) as? Int)
                .map { $0 == AudioCache.defaultMaximumSizeMB } ?? true
            audioCacheAutomatic = inferredAutomatic
            defaults.set(inferredAutomatic,
                         forKey: Keys.audioCacheAutomatic)
        }
        let storedAudioCacheSizeMB = defaults.object(forKey: Keys.audioCacheSizeMB) as? Int
            ?? AudioCache.defaultMaximumSizeMB
        let normalizedAudioCacheSizeMB = Self.normalizedAudioCacheSizeMB(storedAudioCacheSizeMB)
        audioCacheSizeMB = normalizedAudioCacheSizeMB
        defaults.set(normalizedAudioCacheSizeMB, forKey: Keys.audioCacheSizeMB)
        appearance = defaults.string(forKey: Keys.appearance).flatMap(AppAppearance.init) ?? .auto
        appLanguage = defaults.string(forKey: Keys.language).flatMap(AppLanguage.init)
        AppLanguageBundle.install()
        nowPlayingMode = defaults.string(forKey: Keys.nowPlayingMode).flatMap(NowPlayingMode.init) ?? .immersive
        openAlbumOnArtworkClick = defaults.object(forKey: Keys.openAlbumOnArtworkClick) as? Bool ?? true
        lockScreenLyrics = defaults.object(forKey: Keys.lockScreenLyrics) as? Bool ?? true
        showLyricsTranslation = defaults.object(forKey: Keys.showTranslation) as? Bool ?? true
        // Carry over the old on/off romaji toggle for anyone who had it on.
        lyricsAnnotation = defaults.string(forKey: Keys.annotation).flatMap(LyricsAnnotation.init)
            ?? (defaults.bool(forKey: Keys.showRomaji) ? .romaji : .off)
        verbatimLyrics = defaults.object(forKey: Keys.verbatimLyrics) as? Bool ?? true
        enableUnblock = defaults.object(forKey: Keys.unblock) as? Bool ?? true
        // Preserve imported-plugin tokens (and their
        // sorted places) until PluginManager syncs.
        // 2027-01-02: migrate only an untouched old
        // default to QQ → 汽水 → 星海 → Dialen → pyncmd
        // → 酷狗/酷我; a hand-sorted order stays put.
        // The flag is set either way (fresh installs too),
        // so recreating the old order later is never
        // swapped back under the user.
        let savedAudioSourceOrder = defaults.stringArray(
            forKey: Keys.audioSourceOrder)
        var initialAudioSourceOrder =
            savedAudioSourceOrder ?? []
        let audioSourceOrderMigrationKey =
            "settings.audioSourceDefaultOrderXinghaiDialen20270102v2"
        if !defaults.bool(
            forKey: audioSourceOrderMigrationKey) {
            if savedAudioSourceOrder != nil {
                initialAudioSourceOrder = Self
                    .migratedBundledDefaultAudioSourceOrder(
                        initialAudioSourceOrder)
            }
            defaults.set(
                true, forKey: audioSourceOrderMigrationKey)
        }
        let normalizedInitialAudioSourceOrder = Self
            .normalizedAudioSourceOrder(
                initialAudioSourceOrder,
                preserveUnknownPluginTokens: true)
        audioSourceOrder = normalizedInitialAudioSourceOrder
        defaults.set(
            normalizedInitialAudioSourceOrder,
            forKey: Keys.audioSourceOrder)
        // Beta29 fix: compute into locals and assign once. Beta28
        // assigned, then mutated enablePluginAudioSources /
        // enabledAudioSourceIDs before the remaining stored
        // properties were initialized — self access during partial
        // initialization, which Swift rejects (build error ~571).
        var pluginSourcesOn = defaults.object(
            forKey: Keys.enablePluginAudioSources) as? Bool ?? true
        var sourceIDs: Set<AudioSourceID>
        if let rawSourceIDs = defaults.stringArray(forKey: Keys.unblockSources) {
            // Stored set is honoured as-is: QQ/汽水/pyncmd
            // are switchable now, and existing installs
            // have them stored on, so they stay on until
            // the user turns them off.
            sourceIDs = Set(rawSourceIDs.compactMap(AudioSourceID.init))
        } else {
            sourceIDs = Set(AudioSourceID.allCases)
        }
        // Beta28 (user request): plugin sources and 酷狗/酷我音乐
        // default ON, manual off afterwards. One-time flip so
        // existing installs turn on once; later toggles stick.
        if !defaults.bool(
            forKey: "settings.audioSourcesDefaultOnBeta28") {
            pluginSourcesOn = true
            sourceIDs.formUnion([.kugou, .kuwo])
            defaults.set(true,
                         forKey: "settings.audioSourcesDefaultOnBeta28")
        }
        // 启用插件音源改默认开启（2026-12-28）：存过 false
        // 的老用户光改兜底值看不到变化，所以一次性迁移把
        // 开关打开并写回；迁移只跑一次，之后用户手动关掉
        // 就保持关，不回弹。新装用户直接默认开。
        if !defaults.bool(
            forKey: Keys.enablePluginAudioSourcesDefaultOn) {
            pluginSourcesOn = true
            defaults.set(true,
                         forKey: Keys.enablePluginAudioSources)
            defaults.set(true,
                         forKey: Keys.enablePluginAudioSourcesDefaultOn)
        }
        // Persist migration results: didSet does not fire in init,
        // so the Beta28 酷狗/酷我 union (and plugin default-on)
        // previously evaporated on the next launch.
        defaults.set(pluginSourcesOn,
                     forKey: Keys.enablePluginAudioSources)
        defaults.set(sourceIDs.map(\.rawValue).sorted(),
                     forKey: Keys.unblockSources)
        enablePluginAudioSources = pluginSourcesOn
        enabledAudioSourceIDs = sourceIDs
        autoCheckUpdates = defaults.object(forKey: Keys.autoCheckUpdates) as? Bool ?? true
        showDesktopLyrics = defaults.object(forKey: Keys.desktopLyrics) as? Bool ?? false
        #if os(macOS)
        automixEnabled = defaults.object(forKey: Keys.automix) as? Bool ?? false
        automixTransitionsEnabled =
            defaults.object(forKey: Keys.automixTransitions) as? Bool ?? true
        automixOrderEnabled = defaults.object(forKey: Keys.automixOrder) as? Bool ?? false
        automixStemsEnabled = defaults.object(forKey: Keys.automixStems) as? Bool ?? false
        loudnessCompensationEnabled =
            defaults.object(forKey: Keys.loudnessCompensation) as? Bool ?? true
        audioCacheLimit = (defaults.object(forKey: Keys.audioCacheLimit) as? Int64)
            ?? Self.defaultAudioCacheLimit
        outputDeviceUID = defaults.string(forKey: Keys.outputDevice) ?? ""
        #endif
        desktopLyricsCentered = defaults.object(forKey: Keys.desktopLyricsCentered) as? Bool ?? false
        showMainWindowAmbientBackground = defaults.object(
            forKey: Keys.mainWindowAmbientBackground
        ) as? Bool ?? true
        let storedAmbientBackgroundIntensity = defaults.object(
            forKey: Keys.mainWindowAmbientBackgroundIntensity
        ) as? Double ?? 1
        mainWindowAmbientBackgroundIntensity = min(
            max(storedAmbientBackgroundIntensity, Self.mainWindowAmbientBackgroundIntensityRange.lowerBound),
            Self.mainWindowAmbientBackgroundIntensityRange.upperBound
        )
    }
}

/// In-app language override (beta2): redirect Bundle.main string lookups to
/// the chosen language's .lproj so picking a language re-localizes the UI
/// immediately, without restarting the app. When no language is chosen, the
/// stored key is absent and lookups behave exactly as before (system
/// language). The choice is read straight from UserDefaults here so the
/// redirect is safe from any thread; the swizzle itself installs once.
enum AppLanguageBundle {
    /// Installs the redirect exactly once: touching `token` runs its lazy
    /// initializer a single time, thread-safely, and later calls are no-ops.
    static func install() {
        _ = token
    }

    /// Looks a key up in the language the user picked in Settings, not the
    /// system language. This is what the option names (quality, theme,
    /// player mode, lyrics reading, audio source) must use: plain
    /// `String(localized:)` resolves against the system language and ignores
    /// the in-app choice, which is why those values stayed Chinese in the
    /// English UI. When no language is picked, falls back to the system
    /// lookup (which the swizzle above also redirects, if installed).
    static func localizedString(_ key: String) -> String {
        if let code = UserDefaults.standard.string(forKey: "settings.appLanguage"),
           let path = Bundle.main.path(forResource: code, ofType: "lproj"),
           let bundle = Bundle(path: path) {
            return bundle.localizedString(forKey: key, value: key, table: "Localizable")
        }
        return NSLocalizedString(key, tableName: "Localizable", bundle: .main, value: key, comment: "")
    }

    private static let token: Void = {
        guard
            let original = class_getInstanceMethod(
                Bundle.self, #selector(Bundle.localizedString(forKey:value:table:))),
            let swizzled = class_getInstanceMethod(
                Bundle.self, #selector(Bundle.kite_localizedString(forKey:value:table:)))
        else { return }
        method_exchangeImplementations(original, swizzled)
    }()
}

extension Bundle {
    @objc func kite_localizedString(forKey key: String, value: String?, table tableName: String?) -> String {
        // After the exchange, calling kite_localizedString invokes the
        // original implementation — both in the redirect below (the language
        // bundle is not .main) and in the fallthrough.
        if self === Bundle.main,
           // Same key as SettingsManager.Keys.language, spelled out here so
           // this nonisolated method never depends on the @MainActor type.
           let code = UserDefaults.standard.string(forKey: "settings.appLanguage"),
           let path = Bundle.main.path(forResource: code, ofType: "lproj"),
           let languageBundle = Bundle(path: path) {
            return languageBundle.kite_localizedString(forKey: key, value: value, table: tableName)
        }
        return self.kite_localizedString(forKey: key, value: value, table: tableName)
    }
}
