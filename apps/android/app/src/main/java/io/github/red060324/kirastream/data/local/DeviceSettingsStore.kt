package io.github.red060324.kirastream.data.local

import android.content.Context
import io.github.red060324.kirastream.BuildConfig
import java.util.UUID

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

class DeviceSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
        return normalized
    }

    fun resetApiBaseUrl(): String {
        prefs.edit().remove(KEY_API_BASE_URL).apply()
        return getApiBaseUrl()
    }

    companion object {
        private const val PREFS_NAME = "kirastream_device_settings"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_API_BASE_URL = "api_base_url"
    }
}
