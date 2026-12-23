package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.port.AppPreferences
import io.github.red060324.kirastream.core.randomUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
 * Cross-platform validation and generation helpers for device settings.
 */
object SettingsValidator {
    private val profilePattern = Regex("^[a-zA-Z0-9_-]{3,64}$")

    fun generateProfileId(): String {
        val hex = randomUuid().replace("-", "").take(8)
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
 * Centralized reactive app configuration store backed by a platform [KeyValueStore].
 * Preserves all 25 persisted keys (including inline `dm_scale`, `dm_speed`, `dm_modes`)
 * and accepts [defaultApiBaseUrl] explicitly from the platform shell.
 */
class DeviceSettingsStore(
    private val prefs: KeyValueStore,
    private val defaultApiBaseUrl: String = FALLBACK_API_BASE_URL,
) : AppPreferences {
    private val _settingsFlow = MutableStateFlow(snapshot())
    val settingsFlow: StateFlow<DeviceSettings> = _settingsFlow.asStateFlow()

    private fun snapshot(): DeviceSettings = DeviceSettings(
        profileId = getProfileId(),
        apiBaseUrl = getApiBaseUrl(),
        ruleRepoUrl = getRuleRepoUrl(),
        ruleRepoMirrorEnabled = isRuleRepoMirrorEnabled(),
        defaultPlaybackSpeed = getDefaultPlaybackSpeed(),
        autoPlayNext = isAutoPlayNextEnabled(),
        textScale = prefs.getFloat(KEY_DM_SCALE, 1f),
        scrollSpeed = prefs.getFloat(KEY_DM_SPEED, 1f),
        visibleModes = prefs.getInt(KEY_DM_MODES, 7),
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

    override fun getProfileId(): String {
        val existing = prefs.getString(KEY_PROFILE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = SettingsValidator.generateProfileId()
        prefs.putString(KEY_PROFILE_ID, generated)
        return generated
    }

    override fun setProfileId(raw: String): String? {
        val normalized = SettingsValidator.normalizeProfileId(raw) ?: return null
        prefs.putString(KEY_PROFILE_ID, normalized)
        emit()
        return normalized
    }

    override fun getApiBaseUrl(): String {
        val saved = prefs.getString(KEY_API_BASE_URL, null)
        if (!saved.isNullOrBlank()) return saved
        return SettingsValidator.normalizeBaseUrl(defaultApiBaseUrl) ?: FALLBACK_API_BASE_URL
    }

    override fun setApiBaseUrl(raw: String): String? {
        val normalized = SettingsValidator.normalizeBaseUrl(raw) ?: return null
        prefs.putString(KEY_API_BASE_URL, normalized)
        emit()
        return normalized
    }

    override fun resetApiBaseUrl(): String {
        prefs.remove(KEY_API_BASE_URL)
        val reset = getApiBaseUrl()
        emit()
        return reset
    }

    fun getRuleRepoUrl(): String = prefs.getString(KEY_RULE_REPO_URL, "").orEmpty()

    fun setRuleRepoUrl(raw: String) {
        prefs.putString(KEY_RULE_REPO_URL, raw.trim())
        emit()
    }

    fun isRuleRepoMirrorEnabled(): Boolean = prefs.getBoolean(KEY_RULE_REPO_MIRROR, true)

    fun setRuleRepoMirrorEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_RULE_REPO_MIRROR, enabled)
        emit()
    }

    fun getDefaultPlaybackSpeed(): Float =
        prefs.getFloat(KEY_PLAYBACK_SPEED, 1.0f).coerceIn(0.5f, 3.0f)

    fun setDefaultPlaybackSpeed(speed: Float) {
        prefs.putFloat(KEY_PLAYBACK_SPEED, speed.coerceIn(0.5f, 3.0f))
        emit()
    }

    fun isAutoPlayNextEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true)

    fun setAutoPlayNextEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_AUTO_PLAY_NEXT, enabled)
        emit()
    }

    fun setAppearance(
        scale: Float = settingsFlow.value.textScale,
        speed: Float = settingsFlow.value.scrollSpeed,
        modes: Int = settingsFlow.value.visibleModes,
    ) {
        prefs.putFloat(KEY_DM_SCALE, scale)
        prefs.putFloat(KEY_DM_SPEED, speed)
        prefs.putInt(KEY_DM_MODES, modes)
        emit()
    }

    fun isDanmakuEnabled(): Boolean = prefs.getBoolean(KEY_DANMAKU_ENABLED, true)

    fun setDanmakuEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_DANMAKU_ENABLED, enabled)
        emit()
    }

    fun getDanmakuOpacity(): Float =
        prefs.getFloat(KEY_DANMAKU_OPACITY, 0.9f).coerceIn(0.3f, 1.0f)

    fun setDanmakuOpacity(opacity: Float) {
        prefs.putFloat(KEY_DANMAKU_OPACITY, opacity.coerceIn(0.3f, 1.0f))
        emit()
    }

    fun getDanmakuAreaFraction(): Float =
        prefs.getFloat(KEY_DANMAKU_AREA, 0.5f).coerceIn(0.25f, 1.0f)

    fun setDanmakuAreaFraction(fraction: Float) {
        prefs.putFloat(KEY_DANMAKU_AREA, fraction.coerceIn(0.25f, 1.0f))
        emit()
    }

    fun isSpoilerShieldEnabled(): Boolean = prefs.getBoolean(KEY_SPOILER_SHIELD, true)

    fun setSpoilerShieldEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_SPOILER_SHIELD, enabled)
        emit()
    }

    fun isAdBlockerEnabled(): Boolean = prefs.getBoolean(KEY_AD_BLOCKER, true)

    fun setAdBlockerEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_AD_BLOCKER, enabled)
        emit()
    }

    override fun getThemeMode(): String = prefs.getString(KEY_THEME_MODE, "system").orEmpty().ifBlank { "system" }

    override fun setThemeMode(mode: String) {
        val safe = if (mode in setOf("system", "light", "dark")) mode else "system"
        prefs.putString(KEY_THEME_MODE, safe)
        emit()
    }

    override fun getThemeSeed(): String = prefs.getString(KEY_THEME_SEED, "sky").orEmpty().ifBlank { "sky" }

    override fun setThemeSeed(seed: String) {
        prefs.putString(KEY_THEME_SEED, seed.trim().ifBlank { "sky" })
        emit()
    }

    override fun isDynamicColorEnabled(): Boolean = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)

    override fun setDynamicColorEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_DYNAMIC_COLOR, enabled)
        emit()
    }

    override fun isPureBlackDarkTheme(): Boolean = prefs.getBoolean(KEY_PURE_BLACK, false)

    override fun setPureBlackDarkTheme(enabled: Boolean) {
        prefs.putBoolean(KEY_PURE_BLACK, enabled)
        emit()
    }

    fun getTimelineSortMode(): String =
        prefs.getString(KEY_TIMELINE_SORT_MODE, "popularity").orEmpty().ifBlank { "popularity" }

    fun setTimelineSortMode(mode: String) {
        val safe = if (mode in setOf("popularity", "rating", "air_date")) mode else "popularity"
        prefs.putString(KEY_TIMELINE_SORT_MODE, safe)
        emit()
    }

    override fun isOnboardingCompleted(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)

    override fun setOnboardingCompleted(completed: Boolean) {
        prefs.putBoolean(KEY_ONBOARDING_COMPLETED, completed)
        emit()
    }

    fun isMeteredPrefetchSaverEnabled(): Boolean = prefs.getBoolean(KEY_METERED_PREFETCH_SAVER, false)

    fun setMeteredPrefetchSaverEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_METERED_PREFETCH_SAVER, enabled)
        emit()
    }

    fun isDanmakuSourceEnabled(key: String): Boolean = prefs.getBoolean(key, true)

    fun setDanmakuSourceBilibili(enabled: Boolean) {
        prefs.putBoolean(KEY_DM_SRC_BILIBILI, enabled)
        emit()
    }

    fun setDanmakuSourceGamer(enabled: Boolean) {
        prefs.putBoolean(KEY_DM_SRC_GAMER, enabled)
        emit()
    }

    fun setDanmakuSourceDandan(enabled: Boolean) {
        prefs.putBoolean(KEY_DM_SRC_DANDAN, enabled)
        emit()
    }

    fun setDanmakuSourceKirastream(enabled: Boolean) {
        prefs.putBoolean(KEY_DM_SRC_KIRASTREAM, enabled)
        emit()
    }

    companion object {
        const val PREFS_NAME = "kirastream_device_settings"
        const val FALLBACK_API_BASE_URL = "http://10.0.2.2:8080/"
        const val KEY_PROFILE_ID = "profile_id"
        const val KEY_API_BASE_URL = "api_base_url"
        const val KEY_RULE_REPO_URL = "rule_repo_url"
        const val KEY_RULE_REPO_MIRROR = "rule_repo_mirror_enabled"
        const val KEY_PLAYBACK_SPEED = "playback_speed"
        const val KEY_AUTO_PLAY_NEXT = "auto_play_next"
        const val KEY_DM_SCALE = "dm_scale"
        const val KEY_DM_SPEED = "dm_speed"
        const val KEY_DM_MODES = "dm_modes"
        const val KEY_DANMAKU_ENABLED = "danmaku_enabled"
        const val KEY_DANMAKU_OPACITY = "danmaku_opacity"
        const val KEY_DANMAKU_AREA = "danmaku_area_fraction"
        const val KEY_SPOILER_SHIELD = "spoiler_shield_enabled"
        const val KEY_DM_SRC_BILIBILI = "danmaku_source_bilibili"
        const val KEY_DM_SRC_GAMER = "danmaku_source_gamer"
        const val KEY_DM_SRC_DANDAN = "danmaku_source_dandan"
        const val KEY_DM_SRC_KIRASTREAM = "danmaku_source_kirastream"
        const val KEY_AD_BLOCKER = "ad_blocker_enabled"
        const val KEY_METERED_PREFETCH_SAVER = "metered_prefetch_saver_enabled"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_THEME_SEED = "theme_seed"
        const val KEY_DYNAMIC_COLOR = "use_dynamic_color"
        const val KEY_PURE_BLACK = "pure_black_dark_theme"
        const val KEY_TIMELINE_SORT_MODE = "timeline_sort_mode"
        const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    }
}
