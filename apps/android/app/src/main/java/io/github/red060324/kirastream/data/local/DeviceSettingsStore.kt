package io.github.red060324.kirastream.data.local

import android.content.Context
import io.github.red060324.kirastream.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class DeviceSettings(
    val profileId: String,
    val apiBaseUrl: String,
    val ruleRepoUrl: String,
    val ruleRepoMirrorEnabled: Boolean,
    val defaultPlaybackSpeed: Float,
    val autoPlayNext: Boolean,
    val textScale: Float = 1f,
    val scrollSpeed: Float = 1f,
    val visibleModes: Int = 7,
    val danmakuEnabled: Boolean,
    val danmakuOpacity: Float,
    val danmakuAreaFraction: Float,
    val spoilerShieldEnabled: Boolean,
    val danmakuSourceBilibili: Boolean,
    val danmakuSourceGamer: Boolean,
    val danmakuSourceDandan: Boolean,
    val danmakuSourceKirastream: Boolean,
    val adBlockerEnabled: Boolean,
    val meteredPrefetchSaverEnabled: Boolean,
    val themeMode: String, // "system" | "light" | "dark"
    val themeSeed: String, // "sky" | "sakura" | "matcha" | "violet" | "teal" | "crimson" | "amber"
    val useDynamicColor: Boolean,
    val pureBlackDarkTheme: Boolean,
    val timelineSortMode: String, // "popularity" | "rating" | "air_date"
    val onboardingCompleted: Boolean,
)

/**
 * Pure JVM-testable validation and generation helpers for device settings.
 */
object SettingsValidator {
    private val profilePattern = Regex("^[a-zA-Z0-9_-]{3,64}$")

    fun generateProfileId(): String {
        val hex = UUID.randomUUID().toString().replace("-", "").take(8)
        return "ks_$hex"
    }

    fun normalizeProfileId(raw: String): String? {
        val trimmed = raw.trim()
        if (!profilePattern.matches(trimmed)) return null
        return trimmed
    }

    fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null
        }
        val withoutScheme = trimmed.substringAfter("://")
        val hostPart = withoutScheme.substringBefore("/").substringBefore(":")
        if (hostPart.isBlank() || hostPart.contains(" ")) {
            return null
        }
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }
}

/**
 * Centralized reactive app configuration store modeled after Kazumi's unified settings storage.
 */
class DeviceSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settingsFlow = MutableStateFlow(snapshot())
    val settingsFlow: StateFlow<DeviceSettings> = _settingsFlow.asStateFlow()

    private fun snapshot(): DeviceSettings = DeviceSettings(
        profileId = getProfileId(),
        apiBaseUrl = getApiBaseUrl(),
        ruleRepoUrl = getRuleRepoUrl(),
        ruleRepoMirrorEnabled = isRuleRepoMirrorEnabled(),
        defaultPlaybackSpeed = getDefaultPlaybackSpeed(),
        autoPlayNext = isAutoPlayNextEnabled(),
        textScale = prefs.getFloat("dm_scale", 1f),
        scrollSpeed = prefs.getFloat("dm_speed", 1f),
        visibleModes = prefs.getInt("dm_modes", 7),
        danmakuEnabled = isDanmakuEnabled(),
        danmakuOpacity = getDanmakuOpacity(),
        danmakuAreaFraction = getDanmakuAreaFraction(),
        spoilerShieldEnabled = isSpoilerShieldEnabled(),
        danmakuSourceBilibili = isDanmakuSourceEnabled(KEY_DM_SRC_BILIBILI),
        danmakuSourceGamer = isDanmakuSourceEnabled(KEY_DM_SRC_GAMER),
        danmakuSourceDandan = isDanmakuSourceEnabled(KEY_DM_SRC_DANDAN),
        danmakuSourceKirastream = isDanmakuSourceEnabled(KEY_DM_SRC_KIRASTREAM),
        adBlockerEnabled = isAdBlockerEnabled(),
        meteredPrefetchSaverEnabled = isMeteredPrefetchSaverEnabled(),
        themeMode = getThemeMode(),
        themeSeed = getThemeSeed(),
        useDynamicColor = isDynamicColorEnabled(),
        pureBlackDarkTheme = isPureBlackDarkTheme(),
        timelineSortMode = getTimelineSortMode(),
        onboardingCompleted = isOnboardingCompleted(),
    )

    private fun emit() {
        _settingsFlow.value = snapshot()
    }

    fun getProfileId(): String {
        val existing = prefs.getString(KEY_PROFILE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = SettingsValidator.generateProfileId()
        prefs.edit().putString(KEY_PROFILE_ID, generated).apply()
        return generated
    }

    fun setProfileId(raw: String): String? {
        val normalized = SettingsValidator.normalizeProfileId(raw) ?: return null
        prefs.edit().putString(KEY_PROFILE_ID, normalized).apply()
        emit()
        return normalized
    }

    fun getApiBaseUrl(): String {
        val saved = prefs.getString(KEY_API_BASE_URL, null)
        if (!saved.isNullOrBlank()) return saved
        return SettingsValidator.normalizeBaseUrl(BuildConfig.API_BASE_URL) ?: "http://10.0.2.2:8080/"
    }

    fun setApiBaseUrl(raw: String): String? {
        val normalized = SettingsValidator.normalizeBaseUrl(raw) ?: return null
        prefs.edit().putString(KEY_API_BASE_URL, normalized).apply()
        emit()
        return normalized
    }

    fun resetApiBaseUrl(): String {
        prefs.edit().remove(KEY_API_BASE_URL).apply()
        val reset = getApiBaseUrl()
        emit()
        return reset
    }

    fun getRuleRepoUrl(): String = prefs.getString(KEY_RULE_REPO_URL, "").orEmpty()

    fun setRuleRepoUrl(raw: String) {
        prefs.edit().putString(KEY_RULE_REPO_URL, raw.trim()).apply()
        emit()
    }

    fun isRuleRepoMirrorEnabled(): Boolean = prefs.getBoolean(KEY_RULE_REPO_MIRROR, true)

    fun setRuleRepoMirrorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RULE_REPO_MIRROR, enabled).apply()
        emit()
    }

    fun getDefaultPlaybackSpeed(): Float =
        prefs.getFloat(KEY_PLAYBACK_SPEED, 1.0f).coerceIn(0.5f, 3.0f)

    fun setDefaultPlaybackSpeed(speed: Float) {
        prefs.edit().putFloat(KEY_PLAYBACK_SPEED, speed.coerceIn(0.5f, 3.0f)).apply()
        emit()
    }

    fun isAutoPlayNextEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true)

    fun setAutoPlayNextEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_PLAY_NEXT, enabled).apply()
        emit()
    }

    fun setAppearance(scale: Float = settingsFlow.value.textScale, speed: Float = settingsFlow.value.scrollSpeed,
                      modes: Int = settingsFlow.value.visibleModes) {
        prefs.edit().putFloat("dm_scale", scale).putFloat("dm_speed", speed).putInt("dm_modes", modes).apply()
        emit()
    }

    fun isDanmakuEnabled(): Boolean = prefs.getBoolean(KEY_DANMAKU_ENABLED, true)

    fun setDanmakuEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DANMAKU_ENABLED, enabled).apply()
        emit()
    }

    fun getDanmakuOpacity(): Float =
        prefs.getFloat(KEY_DANMAKU_OPACITY, 0.9f).coerceIn(0.3f, 1.0f)

    fun setDanmakuOpacity(opacity: Float) {
        prefs.edit().putFloat(KEY_DANMAKU_OPACITY, opacity.coerceIn(0.3f, 1.0f)).apply()
        emit()
    }

    fun getDanmakuAreaFraction(): Float =
        prefs.getFloat(KEY_DANMAKU_AREA, 0.5f).coerceIn(0.25f, 1.0f)

    fun setDanmakuAreaFraction(fraction: Float) {
        prefs.edit().putFloat(KEY_DANMAKU_AREA, fraction.coerceIn(0.25f, 1.0f)).apply()
        emit()
    }

    fun isSpoilerShieldEnabled(): Boolean = prefs.getBoolean(KEY_SPOILER_SHIELD, true)

    fun setSpoilerShieldEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SPOILER_SHIELD, enabled).apply()
        emit()
    }

    fun isAdBlockerEnabled(): Boolean = prefs.getBoolean(KEY_AD_BLOCKER, true)

    fun setAdBlockerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AD_BLOCKER, enabled).apply()
        emit()
    }

    fun getThemeMode(): String = prefs.getString(KEY_THEME_MODE, "system").orEmpty().ifBlank { "system" }

    fun setThemeMode(mode: String) {
        val safe = if (mode in setOf("system", "light", "dark")) mode else "system"
        prefs.edit().putString(KEY_THEME_MODE, safe).apply()
        emit()
    }

    fun getThemeSeed(): String = prefs.getString(KEY_THEME_SEED, "sky").orEmpty().ifBlank { "sky" }

    fun setThemeSeed(seed: String) {
        prefs.edit().putString(KEY_THEME_SEED, seed.trim().ifBlank { "sky" }).apply()
        emit()
    }

    fun isDynamicColorEnabled(): Boolean = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)

    fun setDynamicColorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
        emit()
    }

    fun isPureBlackDarkTheme(): Boolean = prefs.getBoolean(KEY_PURE_BLACK, false)

    fun setPureBlackDarkTheme(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PURE_BLACK, enabled).apply()
        emit()
    }

    fun getTimelineSortMode(): String =
        prefs.getString(KEY_TIMELINE_SORT_MODE, "popularity").orEmpty().ifBlank { "popularity" }

    fun setTimelineSortMode(mode: String) {
        val safe = if (mode in setOf("popularity", "rating", "air_date")) mode else "popularity"
        prefs.edit().putString(KEY_TIMELINE_SORT_MODE, safe).apply()
        emit()
    }

    fun isOnboardingCompleted(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)

    fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
        emit()
    }

    fun isMeteredPrefetchSaverEnabled(): Boolean = prefs.getBoolean(KEY_METERED_PREFETCH_SAVER, false)

    fun setMeteredPrefetchSaverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_METERED_PREFETCH_SAVER, enabled).apply()
        emit()
    }

    fun isDanmakuSourceEnabled(key: String): Boolean = prefs.getBoolean(key, true)

    fun setDanmakuSourceBilibili(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DM_SRC_BILIBILI, enabled).apply()
        emit()
    }

    fun setDanmakuSourceGamer(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DM_SRC_GAMER, enabled).apply()
        emit()
    }

    fun setDanmakuSourceDandan(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DM_SRC_DANDAN, enabled).apply()
        emit()
    }

    fun setDanmakuSourceKirastream(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DM_SRC_KIRASTREAM, enabled).apply()
        emit()
    }

    companion object {
        private const val PREFS_NAME = "kirastream_device_settings"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_API_BASE_URL = "api_base_url"
        private const val KEY_RULE_REPO_URL = "rule_repo_url"
        private const val KEY_RULE_REPO_MIRROR = "rule_repo_mirror_enabled"
        private const val KEY_PLAYBACK_SPEED = "playback_speed"
        private const val KEY_AUTO_PLAY_NEXT = "auto_play_next"
        private const val KEY_DANMAKU_ENABLED = "danmaku_enabled"
        private const val KEY_DANMAKU_OPACITY = "danmaku_opacity"
        private const val KEY_DANMAKU_AREA = "danmaku_area_fraction"
        private const val KEY_SPOILER_SHIELD = "spoiler_shield_enabled"
        private const val KEY_DM_SRC_BILIBILI = "danmaku_source_bilibili"
        private const val KEY_DM_SRC_GAMER = "danmaku_source_gamer"
        private const val KEY_DM_SRC_DANDAN = "danmaku_source_dandan"
        private const val KEY_DM_SRC_KIRASTREAM = "danmaku_source_kirastream"
        private const val KEY_AD_BLOCKER = "ad_blocker_enabled"
        private const val KEY_METERED_PREFETCH_SAVER = "metered_prefetch_saver_enabled"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_THEME_SEED = "theme_seed"
        private const val KEY_DYNAMIC_COLOR = "use_dynamic_color"
        private const val KEY_PURE_BLACK = "pure_black_dark_theme"
        private const val KEY_TIMELINE_SORT_MODE = "timeline_sort_mode"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    }
}
