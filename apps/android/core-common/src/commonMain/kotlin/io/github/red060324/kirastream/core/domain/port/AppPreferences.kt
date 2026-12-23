package io.github.red060324.kirastream.core.domain.port

/**
 * Narrow business-agnostic global preferences interface.
 * Platform shells back this with the existing key-value store while preserving all legacy keys.
 */
interface AppPreferences {
    fun getProfileId(): String
    fun setProfileId(raw: String): String?
    fun getApiBaseUrl(): String
    fun setApiBaseUrl(raw: String): String?
    fun resetApiBaseUrl(): String
    fun getThemeMode(): String
    fun setThemeMode(mode: String)
    fun getThemeSeed(): String
    fun setThemeSeed(seed: String)
    fun isDynamicColorEnabled(): Boolean
    fun setDynamicColorEnabled(enabled: Boolean)
    fun isPureBlackDarkTheme(): Boolean
    fun setPureBlackDarkTheme(enabled: Boolean)
    fun isOnboardingCompleted(): Boolean
    fun setOnboardingCompleted(completed: Boolean)
}
