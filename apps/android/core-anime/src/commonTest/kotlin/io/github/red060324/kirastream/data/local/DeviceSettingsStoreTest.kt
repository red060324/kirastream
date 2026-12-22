package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class InMemoryKeyValueStore(
    initial: Map<String, Any> = emptyMap(),
) : KeyValueStore {
    val data = initial.toMutableMap()

    override fun getString(key: String, default: String?): String? = data[key] as? String ?: default
    override fun putString(key: String, value: String) {
        data[key] = value
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = data[key] as? Boolean ?: default
    override fun putBoolean(key: String, value: Boolean) {
        data[key] = value
    }

    override fun getFloat(key: String, default: Float): Float = data[key] as? Float ?: default
    override fun putFloat(key: String, value: Float) {
        data[key] = value
    }

    override fun getInt(key: String, default: Int): Int = data[key] as? Int ?: default
    override fun putInt(key: String, value: Int) {
        data[key] = value
    }

    override fun remove(key: String) {
        data.remove(key)
    }
}

class DeviceSettingsStoreTest {
    @Test
    fun readsAllLegacyPersistedKeysIncludingInlineDanmakuAppearanceAndPreservesPrefsName() {
        assertEquals("kirastream_device_settings", DeviceSettingsStore.PREFS_NAME)

        // All 25 persisted keys (22 KEY_* constants + 3 inline dm_scale/dm_speed/dm_modes)
        val legacy = InMemoryKeyValueStore(
            mapOf(
                "profile_id" to "ks_legacy01",
                "api_base_url" to "https://custom.kirastream.dev/",
                "rule_repo_url" to "https://rules.example.org/index.json",
                "rule_repo_mirror_enabled" to false,
                "playback_speed" to 1.5f,
                "auto_play_next" to false,
                "dm_scale" to 1.25f,
                "dm_speed" to 0.8f,
                "dm_modes" to 5,
                "danmaku_enabled" to false,
                "danmaku_opacity" to 0.65f,
                "danmaku_area_fraction" to 0.75f,
                "spoiler_shield_enabled" to false,
                "danmaku_source_bilibili" to false,
                "danmaku_source_gamer" to false,
                "danmaku_source_dandan" to false,
                "danmaku_source_kirastream" to false,
                "ad_blocker_enabled" to false,
                "metered_prefetch_saver_enabled" to true,
                "theme_mode" to "dark",
                "theme_seed" to "sakura",
                "use_dynamic_color" to true,
                "pure_black_dark_theme" to true,
                "timeline_sort_mode" to "rating",
                "onboarding_completed" to true,
            ),
        )
        assertEquals(25, legacy.data.size)

        val store = DeviceSettingsStore(legacy, defaultApiBaseUrl = "https://prod.kirastream.dev/")
        val s = store.settingsFlow.value
        assertEquals("ks_legacy01", s.profileId)
        assertEquals("https://custom.kirastream.dev/", s.apiBaseUrl)
        assertEquals("https://rules.example.org/index.json", s.ruleRepoUrl)
        assertFalse(s.ruleRepoMirrorEnabled)
        assertEquals(1.5f, s.defaultPlaybackSpeed)
        assertFalse(s.autoPlayNext)
        assertEquals(1.25f, s.textScale)
        assertEquals(0.8f, s.scrollSpeed)
        assertEquals(5, s.visibleModes)
        assertFalse(s.danmakuEnabled)
        assertEquals(0.65f, s.danmakuOpacity)
        assertEquals(0.75f, s.danmakuAreaFraction)
        assertFalse(s.spoilerShieldEnabled)
        assertFalse(s.danmakuSourceBilibili)
        assertFalse(s.danmakuSourceGamer)
        assertFalse(s.danmakuSourceDandan)
        assertFalse(s.danmakuSourceKirastream)
        assertFalse(s.adBlockerEnabled)
        assertTrue(s.meteredPrefetchSaverEnabled)
        assertEquals("dark", s.themeMode)
        assertEquals("sakura", s.themeSeed)
        assertTrue(s.useDynamicColor)
        assertTrue(s.pureBlackDarkTheme)
        assertEquals("rating", s.timelineSortMode)
        assertTrue(s.onboardingCompleted)

        // Resetting API base URL restores the injected defaultApiBaseUrl
        assertEquals("https://prod.kirastream.dev/", store.resetApiBaseUrl())
        assertEquals("https://prod.kirastream.dev/", store.settingsFlow.value.apiBaseUrl)
    }

    @Test
    fun clampsNumericBoundsAndUsesInjectedDefaultApiBaseUrl() {
        val kv = InMemoryKeyValueStore()
        val store = DeviceSettingsStore(kv, defaultApiBaseUrl = "https://injected.example.com")
        assertEquals("https://injected.example.com/", store.getApiBaseUrl())

        store.setDefaultPlaybackSpeed(9.9f)
        assertEquals(3.0f, store.getDefaultPlaybackSpeed())
        store.setDanmakuOpacity(0.05f)
        assertEquals(0.3f, store.getDanmakuOpacity())
        store.setDanmakuAreaFraction(2.0f)
        assertEquals(1.0f, store.getDanmakuAreaFraction())
        store.setThemeMode("invalid")
        assertEquals("system", store.getThemeMode())
        store.setTimelineSortMode("invalid")
        assertEquals("popularity", store.getTimelineSortMode())

        store.setAppearance(scale = 1.4f, speed = 1.2f, modes = 3)
        assertEquals(1.4f, kv.data["dm_scale"])
        assertEquals(1.2f, kv.data["dm_speed"])
        assertEquals(3, kv.data["dm_modes"])
    }
}
