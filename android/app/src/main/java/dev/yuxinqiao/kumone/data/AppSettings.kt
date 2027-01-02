package dev.yuxinqiao.kumone.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Android mirror of iOS SettingsManager (Sources/Kite/Core/Storage/
 * SettingsManager.swift). Same keys, same defaults, same option ladders so
 * the settings page can be a one-to-one replica. Every property persists
 * immediately; consumers read the live value (Compose state) or the prefs
 * directly for non-UI paths.
 *
 * macOS-only iOS items (AutoMix, desktop lyrics window, shortcuts, output
 * device) are intentionally absent on Android; the settings report lists
 * them as not applicable instead of faking switches.
 */
enum class AudioQuality(val displayName: String, val badge: String) {
    STANDARD("标准", "标准"),
    NAC("NAC", "NAC"),
    HIGHER("较高", "较高"),
    EXHIGH("极高", "极高"),
    LOSSLESS("无损", "无损"),
    HIRES("Hi-Res", "高解析"),
    ZHENPIN("臻品音质", "臻品音质"),
    ATMOS("臻品全景声", "臻品全景声"),
    ;

    /** NetEase `level` parameter; QQ-only tiers map to the nearest rung. */
    val neteaseLevel: String
        get() = when (this) {
            NAC -> "standard"
            ZHENPIN, ATMOS -> "hires"
            else -> name.lowercase()
        }

    companion object {
        fun fromRaw(raw: String?): AudioQuality =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: EXHIGH
    }
}

enum class AppAppearance(val displayName: String) {
    AUTO("跟随系统"), LIGHT("浅色"), DARK("深色"),
    ;

    companion object {
        fun fromRaw(raw: String?): AppAppearance =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

/** Option names are always shown in their own script, never translated. */
enum class AppLanguage(val code: String, val nativeName: String) {
    SIMPLIFIED_CHINESE("zh-Hans", "简体中文"),
    TRADITIONAL_CHINESE("zh-Hant", "繁體中文"),
    ENGLISH("en", "English"),
    JAPANESE("ja", "日本語"),
    KOREAN("ko", "한국어"),
    ;

    companion object {
        fun fromCode(code: String?): AppLanguage? =
            entries.firstOrNull { it.code == code }
    }
}

enum class LyricsAnnotation(val displayName: String) {
    OFF("关闭"), ROMAJI("罗马音"), FURIGANA("汉字读音"),
    ;

    companion object {
        fun fromRaw(raw: String?): LyricsAnnotation =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
    }
}

enum class NowPlayingMode(val displayName: String) {
    VINYL("黑胶模式"), CLASSIC("经典模式"), IMMERSIVE("沉浸模式"), MINIMAL("简洁模式"),
    ;

    companion object {
        fun fromRaw(raw: String?): NowPlayingMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: IMMERSIVE
    }
}


class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // 类型不一致安全读: 备份恢复/旧版本写错类型时 getString/
    // getBoolean 等直接抛 ClassCastException, 设置一构造就崩
    // 整个 App。按 prefs.all 的实际类型取, 对不上回默认值
    // (下一次 update 会把该键写回正确类型)。
    private fun safeString(key: String, default: String?): String? =
        prefs.all[key] as? String ?: default

    private fun safeBoolean(key: String, default: Boolean): Boolean =
        prefs.all[key] as? Boolean ?: default

    private fun safeFloat(key: String, default: Float): Float =
        (prefs.all[key] as? Number)?.toFloat()
            ?.takeIf { it.isFinite() } ?: default

    private fun safeInt(key: String, default: Int): Int =
        (prefs.all[key] as? Number)?.toInt() ?: default

    var audioQuality: AudioQuality by mutableStateOf(
        AudioQuality.fromRaw(safeString(KEY_QUALITY, null)),
    )
        private set

    fun updateAudioQuality(value: AudioQuality) {
        audioQuality = value
        prefs.edit().putString(KEY_QUALITY, value.name.lowercase()).apply()
    }

    var appearance: AppAppearance by mutableStateOf(
        AppAppearance.fromRaw(safeString(KEY_APPEARANCE, null)),
    )
        private set

    fun updateAppearance(value: AppAppearance) {
        appearance = value
        prefs.edit().putString(KEY_APPEARANCE, value.name.lowercase()).apply()
    }

    /** Explicit in-app language, or null to follow the system (iOS semantics). */
    var appLanguage: AppLanguage? by mutableStateOf(
        AppLanguage.fromCode(safeString(KEY_LANGUAGE, null)),
    )
        private set

    fun updateAppLanguage(value: AppLanguage?) {
        appLanguage = value
        val editor = prefs.edit()
        if (value == null) editor.remove(KEY_LANGUAGE) else editor.putString(KEY_LANGUAGE, value.code)
        editor.apply()
    }

    var nowPlayingMode: NowPlayingMode by mutableStateOf(
        NowPlayingMode.fromRaw(safeString(KEY_NOW_PLAYING_MODE, null)),
    )
        private set

    fun updateNowPlayingMode(value: NowPlayingMode) {
        nowPlayingMode = value
        prefs.edit().putString(KEY_NOW_PLAYING_MODE, value.name.lowercase()).apply()
    }

    var lyricsAnnotation: LyricsAnnotation by mutableStateOf(
        LyricsAnnotation.fromRaw(safeString(KEY_ANNOTATION, null)),
    )
        private set

    fun updateLyricsAnnotation(value: LyricsAnnotation) {
        lyricsAnnotation = value
        prefs.edit().putString(KEY_ANNOTATION, value.name.lowercase()).apply()
    }


    // Boolean switches, defaults copied from iOS SettingsManager.init.
    var enableUnblock: Boolean by boolState(KEY_UNBLOCK, true); private set
    var enablePluginAudioSources: Boolean by mutableStateOf(migratedEnablePluginAudioSources()); private set
    var openAlbumOnArtworkClick: Boolean by boolState(KEY_OPEN_ALBUM, true); private set
    var lockScreenLyrics: Boolean by boolState(KEY_LOCK_SCREEN_LYRICS, true); private set
    var showLyricsTranslation: Boolean by boolState(KEY_SHOW_TRANSLATION, true); private set
    var verbatimLyrics: Boolean by boolState(KEY_VERBATIM, true); private set
    var autoCheckUpdates: Boolean by boolState(KEY_AUTO_UPDATE, true); private set
    var fluidNowPlayingBackground: Boolean by boolState(KEY_FLUID_BG, true); private set
    var coverFlowEnabled: Boolean by boolState(KEY_COVER_FLOW, true); private set
    var showMembershipBadge: Boolean by mutableStateOf(migratedShowMembershipBadge()); private set
    var showMainWindowAmbientBackground: Boolean by boolState(KEY_AMBIENT_BG, true); private set
    var hasSeenOnboarding: Boolean by boolState(KEY_ONBOARDING, false); private set
    var enableAudioCache: Boolean by boolState(KEY_AUDIO_CACHE, true); private set
    var audioCacheAutomatic: Boolean by boolState(KEY_AUDIO_CACHE_AUTO, true); private set

    // 冬季特别版 (iOS SettingsManager winterSnowfall*, verbatim
    // semantics): master switch default ON; turning it off also turns
    // the cover-flow switch off and collapses the settings section to
    // just the master switch; turning it back on re-enables the
    // cover-flow switch by default (still manually switchable after).
    var winterSnowfall: Boolean by mutableStateOf(
        safeBoolean(KEY_WINTER_SNOWFALL, true),
    ); private set
    var winterSnowfallCoverFlow: Boolean by mutableStateOf(
        safeBoolean(KEY_WINTER_SNOWFALL, true) &&
            safeBoolean(KEY_WINTER_SNOWFALL_COVER_FLOW, true),
    ); private set
    var winterSnowfallTilt: Boolean by boolState(KEY_WINTER_SNOWFALL_TILT, true); private set
    var winterSnowfallTiltIntensity: Float by mutableStateOf(
        normalizedSnowfallValue(
            safeFloat(KEY_WINTER_SNOWFALL_TILT_INTENSITY, 1f),
        ),
    ); private set
    var winterSnowfallSize: Float by mutableStateOf(
        rebasedSnowfallValue(KEY_WINTER_SNOWFALL_SIZE),
    ); private set
    var winterSnowfallCount: Float by mutableStateOf(
        rebasedSnowfallValue(KEY_WINTER_SNOWFALL_COUNT),
    ); private set
    var winterSnowfallSpeed: Float by mutableStateOf(
        normalizedSnowfallValue(safeFloat(KEY_WINTER_SNOWFALL_SPEED, 1f)),
    ); private set

    init {
        // Master off must not leave cover-flow snow stored on (iOS
        // init correction, written back).
        if (!winterSnowfall &&
            safeBoolean(KEY_WINTER_SNOWFALL_COVER_FLOW, true)
        ) {
            putBool(KEY_WINTER_SNOWFALL_COVER_FLOW, false)
        }
        // Size/count base rebased (old 50% effect = new 100%): one-time
        // x2 conversion of any stored value, then mark rebased (iOS
        // settings.winterSnowfallRebased20261227, same key/logic).
        if (!safeBoolean(KEY_WINTER_SNOWFALL_REBASED, false)) {
            prefs.edit()
                .putFloat(KEY_WINTER_SNOWFALL_SIZE, winterSnowfallSize)
                .putFloat(KEY_WINTER_SNOWFALL_COUNT, winterSnowfallCount)
                .putBoolean(KEY_WINTER_SNOWFALL_REBASED, true)
                .apply()
        }
    }

    fun updateWinterSnowfall(value: Boolean) {
        val wasOn = winterSnowfall
        winterSnowfall = value
        putBool(KEY_WINTER_SNOWFALL, value)
        if (value) {
            if (!wasOn && !winterSnowfallCoverFlow) {
                winterSnowfallCoverFlow = true
                putBool(KEY_WINTER_SNOWFALL_COVER_FLOW, true)
            }
        } else if (winterSnowfallCoverFlow) {
            winterSnowfallCoverFlow = false
            putBool(KEY_WINTER_SNOWFALL_COVER_FLOW, false)
        }
    }

    fun updateWinterSnowfallCoverFlow(value: Boolean) {
        winterSnowfallCoverFlow = value
        putBool(KEY_WINTER_SNOWFALL_COVER_FLOW, value)
    }

    fun updateWinterSnowfallTilt(value: Boolean) {
        winterSnowfallTilt = value
        putBool(KEY_WINTER_SNOWFALL_TILT, value)
    }

    fun updateWinterSnowfallTiltIntensity(value: Float) {
        val bounded = normalizedSnowfallValue(value)
        winterSnowfallTiltIntensity = bounded
        prefs.edit().putFloat(KEY_WINTER_SNOWFALL_TILT_INTENSITY, bounded).apply()
    }

    fun updateWinterSnowfallSize(value: Float) {
        val bounded = normalizedSnowfallValue(value)
        winterSnowfallSize = bounded
        prefs.edit().putFloat(KEY_WINTER_SNOWFALL_SIZE, bounded).apply()
    }

    fun updateWinterSnowfallCount(value: Float) {
        val bounded = normalizedSnowfallValue(value)
        winterSnowfallCount = bounded
        prefs.edit().putFloat(KEY_WINTER_SNOWFALL_COUNT, bounded).apply()
    }

    fun updateWinterSnowfallSpeed(value: Float) {
        val bounded = normalizedSnowfallValue(value)
        winterSnowfallSpeed = bounded
        prefs.edit().putFloat(KEY_WINTER_SNOWFALL_SPEED, bounded).apply()
    }

    /** Stored size/count before the rebase marker exists counts double
     *  (iOS rebasedSnowfallValue); no stored value = default 100%. */
    private fun rebasedSnowfallValue(key: String): Float {
        if (!prefs.contains(key)) return 1f
        val stored = safeFloat(key, 1f)
        val rebased = safeBoolean(KEY_WINTER_SNOWFALL_REBASED, false)
        return normalizedSnowfallValue(if (rebased) stored else stored * 2f)
    }

    fun updateEnableUnblock(value: Boolean) { enableUnblock = value; putBool(KEY_UNBLOCK, value) }
    fun updateEnablePluginAudioSources(value: Boolean) {
        enablePluginAudioSources = value; putBool(KEY_PLUGIN_SOURCES, value)
    }
    fun updateOpenAlbumOnArtworkClick(value: Boolean) {
        openAlbumOnArtworkClick = value; putBool(KEY_OPEN_ALBUM, value)
    }
    fun updateLockScreenLyrics(value: Boolean) {
        lockScreenLyrics = value; putBool(KEY_LOCK_SCREEN_LYRICS, value)
    }
    fun updateShowLyricsTranslation(value: Boolean) {
        showLyricsTranslation = value; putBool(KEY_SHOW_TRANSLATION, value)
    }
    fun updateVerbatimLyrics(value: Boolean) { verbatimLyrics = value; putBool(KEY_VERBATIM, value) }
    fun updateAutoCheckUpdates(value: Boolean) {
        autoCheckUpdates = value; putBool(KEY_AUTO_UPDATE, value)
    }
    fun updateFluidNowPlayingBackground(value: Boolean) {
        fluidNowPlayingBackground = value; putBool(KEY_FLUID_BG, value)
    }
    fun updateCoverFlowEnabled(value: Boolean) {
        coverFlowEnabled = value; putBool(KEY_COVER_FLOW, value)
    }
    fun updateShowMembershipBadge(value: Boolean) {
        showMembershipBadge = value; putBool(KEY_MEMBERSHIP_BADGE, value)
    }
    fun updateShowMainWindowAmbientBackground(value: Boolean) {
        showMainWindowAmbientBackground = value; putBool(KEY_AMBIENT_BG, value)
    }
    fun updateHasSeenOnboarding(value: Boolean) {
        hasSeenOnboarding = value; putBool(KEY_ONBOARDING, value)
    }
    fun updateEnableAudioCache(value: Boolean) {
        enableAudioCache = value; putBool(KEY_AUDIO_CACHE, value)
    }
    fun updateAudioCacheAutomatic(value: Boolean) {
        audioCacheAutomatic = value; putBool(KEY_AUDIO_CACHE_AUTO, value)
    }

    var mainWindowAmbientBackgroundIntensity: Float by mutableStateOf(
        normalizedAmbientIntensity(safeFloat(KEY_AMBIENT_INTENSITY, 1f)),
    )
        private set

    fun updateMainWindowAmbientBackgroundIntensity(value: Float) {
        val bounded = normalizedAmbientIntensity(value)
        mainWindowAmbientBackgroundIntensity = bounded
        prefs.edit().putFloat(KEY_AMBIENT_INTENSITY, bounded).apply()
    }

    /**
     * Android-only (no iOS counterpart): overall UI scale, applied globally
     * via LocalDensity in PinelyTheme. 0.5–2.0 in 5% steps, default 1.
     */
    var uiScale: Float by mutableStateOf(
        normalizedUiScale(safeFloat(KEY_UI_SCALE, 1f)),
    )
        private set

    fun updateUiScale(value: Float) {
        val normalized = normalizedUiScale(value)
        uiScale = normalized
        prefs.edit().putFloat(KEY_UI_SCALE, normalized).apply()
    }

    /**
     * Android-only (user-requested): extra lift of the floating bottom
     * menu + mini player above their original position, 0–15dp in 1dp
     * steps, default 8dp.
     */
    var bottomBarLiftDp: Int by mutableStateOf(
        safeInt(KEY_BOTTOM_BAR_LIFT, DEFAULT_BOTTOM_BAR_LIFT_DP)
            .coerceIn(BOTTOM_BAR_LIFT_MIN_DP, BOTTOM_BAR_LIFT_MAX_DP),
    )
        private set

    fun updateBottomBarLiftDp(value: Int) {
        val bounded = value.coerceIn(BOTTOM_BAR_LIFT_MIN_DP, BOTTOM_BAR_LIFT_MAX_DP)
        bottomBarLiftDp = bounded
        prefs.edit().putInt(KEY_BOTTOM_BAR_LIFT, bounded).apply()
    }

    /**
     * Android-only (user-requested, no iOS counterpart): custom background
     * image, absolute path of the copy kept in filesDir/custom-background,
     * or null for the default background. The file copy (not the picker
     * URI) is what persists, so revoking gallery access cannot break it.
     */
    var customBackgroundPath: String? by mutableStateOf(
        safeString(KEY_CUSTOM_BACKGROUND, null),
    )
        private set

    fun updateCustomBackgroundPath(path: String?) {
        customBackgroundPath = path
        val editor = prefs.edit()
        if (path == null) {
            editor.remove(KEY_CUSTOM_BACKGROUND)
        } else {
            editor.putString(KEY_CUSTOM_BACKGROUND, path)
        }
        editor.apply()
    }

    var audioCacheSizeMB: Int by mutableStateOf(
        normalizedAudioCacheSizeMB(safeInt(KEY_AUDIO_CACHE_SIZE, DEFAULT_CACHE_MB)),
    )
        private set

    fun updateAudioCacheSizeMB(value: Int) {
        val normalized = normalizedAudioCacheSizeMB(value)
        audioCacheSizeMB = normalized
        prefs.edit().putInt(KEY_AUDIO_CACHE_SIZE, normalized).apply()
    }

    /**
     * 「显示会员标识」默认打开 (mirrors iOS v0.1.9): first run after the
     * change forces it on once — including upgraders who had it stored off —
     * and records the migration; afterwards the stored value wins, so a
     * manual off never bounces back.
     */
    private fun migratedShowMembershipBadge(): Boolean {
        if (safeBoolean(KEY_MEMBERSHIP_BADGE_DEFAULT_ON, false)) {
            return safeBoolean(KEY_MEMBERSHIP_BADGE, true)
        }
        prefs.edit()
            .putBoolean(KEY_MEMBERSHIP_BADGE, true)
            .putBoolean(KEY_MEMBERSHIP_BADGE_DEFAULT_ON, true)
            .apply()
        return true
    }

    /** 「启用插件音源」默认开启 (iOS v0.1.9): one-time force-on for
     *  upgraders who had it stored off; manual off afterwards stays off. */
    private fun migratedEnablePluginAudioSources(): Boolean {
        if (safeBoolean(KEY_PLUGIN_SOURCES_DEFAULT_ON, false)) {
            return safeBoolean(KEY_PLUGIN_SOURCES, true)
        }
        prefs.edit()
            .putBoolean(KEY_PLUGIN_SOURCES, true)
            .putBoolean(KEY_PLUGIN_SOURCES_DEFAULT_ON, true)
            .apply()
        return true
    }

    private fun boolState(key: String, default: Boolean) =
        mutableStateOf(safeBoolean(key, default))

    private fun putBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    companion object {
        const val PREFS_NAME = "pinely-settings"
        const val DEFAULT_CACHE_MB = 1024
        const val CACHE_MIN_MB = 100
        const val CACHE_MAX_MB = 10_000
        const val CACHE_STEP_MB = 100

        // Keys identical to iOS SettingsManager.Keys.
        const val KEY_QUALITY = "settings.audioQuality"
        const val KEY_APPEARANCE = "settings.appearance"
        const val KEY_NOW_PLAYING_MODE = "settings.nowPlayingMode"
        const val KEY_OPEN_ALBUM = "settings.openAlbumOnArtworkClick"
        const val KEY_LOCK_SCREEN_LYRICS = "settings.lockScreenLyrics"
        const val KEY_SHOW_TRANSLATION = "settings.showLyricsTranslation"
        const val KEY_ANNOTATION = "settings.lyricsAnnotation"
        const val KEY_VERBATIM = "settings.verbatimLyrics"
        const val KEY_UNBLOCK = "settings.enableUnblock"
        const val KEY_AUTO_UPDATE = "settings.autoCheckUpdates"
        const val KEY_LANGUAGE = "settings.appLanguage"
        const val KEY_AMBIENT_BG = "settings.showMainWindowAmbientBackground"
        const val KEY_AMBIENT_INTENSITY = "settings.mainWindowAmbientBackgroundIntensity"
        const val KEY_ONBOARDING = "settings.hasSeenOnboarding"
        const val KEY_FLUID_BG = "settings.fluidNowPlayingBackground"
        const val KEY_COVER_FLOW = "settings.coverFlowEnabled"
        const val KEY_MEMBERSHIP_BADGE = "settings.showMembershipBadge"
        // One-time default-on migration marker, same key as iOS.
        const val KEY_MEMBERSHIP_BADGE_DEFAULT_ON =
            "settings.showMembershipBadgeDefaultOn20261228"
        const val KEY_AUDIO_CACHE = "settings.enableAudioCache"
        const val KEY_PLUGIN_SOURCES = "settings.enablePluginAudioSources"
        const val KEY_PLUGIN_SOURCES_DEFAULT_ON =
            "settings.enablePluginAudioSourcesDefaultOn20261228"
        const val KEY_AUDIO_CACHE_SIZE = "settings.audioCacheSizeMB"
        const val KEY_AUDIO_CACHE_AUTO = "settings.audioCacheAutomatic"
        // Android-only key (iOS has no UI-scale setting).
        const val KEY_UI_SCALE = "settings.uiScale"
        // Android-only key (iOS has no bottom-bar lift setting).
        const val KEY_BOTTOM_BAR_LIFT = "settings.bottomBarLiftDp"
        const val BOTTOM_BAR_LIFT_MIN_DP = 0
        const val BOTTOM_BAR_LIFT_MAX_DP = 15
        const val DEFAULT_BOTTOM_BAR_LIFT_DP = 8
        // Android-only key (iOS has no custom-background setting).
        const val KEY_CUSTOM_BACKGROUND = "settings.customBackgroundPath"
        // 冬季下雪 keys identical to iOS SettingsManager.Keys.
        const val KEY_WINTER_SNOWFALL = "settings.winterSnowfall"
        const val KEY_WINTER_SNOWFALL_COVER_FLOW =
            "settings.winterSnowfallCoverFlow"
        const val KEY_WINTER_SNOWFALL_TILT = "settings.winterSnowfallTilt"
        const val KEY_WINTER_SNOWFALL_TILT_INTENSITY =
            "settings.winterSnowfallTiltIntensity"
        const val KEY_WINTER_SNOWFALL_SIZE = "settings.winterSnowfallSize"
        const val KEY_WINTER_SNOWFALL_COUNT = "settings.winterSnowfallCount"
        const val KEY_WINTER_SNOWFALL_SPEED = "settings.winterSnowfallSpeed"
        const val KEY_WINTER_SNOWFALL_REBASED =
            "settings.winterSnowfallRebased20261227"

        // iOS winterSnowfall*Range: all four sliders 50%–200%.
        const val SNOWFALL_MIN = 0.5f
        const val SNOWFALL_MAX = 2f

        /** 背景强度 50%–150%; NaN/无穷回默认 100% (coerceIn
         *  钳不住 NaN, NaN 进 alpha/滑杆直接崩)。 */
        fun normalizedAmbientIntensity(value: Float): Float =
            if (value.isFinite()) value.coerceIn(0.5f, 1.5f) else 1f

        /** Clamp to 50%–200% and snap to the 1% ladder (iOS step 0.01).
         *  NaN/无穷回默认 100%, 不许把 NaN 存回去。 */
        fun normalizedSnowfallValue(value: Float): Float {
            if (!value.isFinite()) return 1f
            return (Math.round(value.coerceIn(SNOWFALL_MIN, SNOWFALL_MAX) * 100f) / 100f)
                .coerceIn(SNOWFALL_MIN, SNOWFALL_MAX)
        }

        const val UI_SCALE_MIN = 0.5f
        const val UI_SCALE_MAX = 2f

        /** Snap to the 5% ladder (0.50, 0.55, …, 2.00). NaN 回 1。 */
        fun normalizedUiScale(value: Float): Float {
            if (!value.isFinite()) return 1f
            return (Math.round(value.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX) * 20f) / 20f)
                .coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
        }

        fun normalizedAudioCacheSizeMB(value: Int): Int {
            val bounded = value.coerceIn(CACHE_MIN_MB, CACHE_MAX_MB)
            val steps = Math.round((bounded - CACHE_MIN_MB).toDouble() / CACHE_STEP_MB)
            return CACHE_MIN_MB + steps.toInt() * CACHE_STEP_MB
        }
    }
}
