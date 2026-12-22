package io.github.red060324.kirastream.data.local

import android.content.Context
import io.github.red060324.kirastream.core.KeyValueStore
import okio.Path.Companion.toOkioPath
import java.io.File

class SharedPreferencesKeyValueStore(
    context: Context,
    prefsName: String = DeviceSettingsStore.PREFS_NAME,
) : KeyValueStore {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)

    override fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    override fun getFloat(key: String, default: Float): Float = prefs.getFloat(key, default)

    override fun putFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

fun createAndroidLocalLibraryStore(context: Context): LocalLibraryStore =
    LocalLibraryStore(File(context.filesDir, LocalLibraryStore.FILE_NAME).toOkioPath())

fun createAndroidCatalogTtlCache(context: Context): CatalogTtlCache =
    CatalogTtlCache(File(context.cacheDir, CatalogTtlCache.DIR_NAME).toOkioPath())
