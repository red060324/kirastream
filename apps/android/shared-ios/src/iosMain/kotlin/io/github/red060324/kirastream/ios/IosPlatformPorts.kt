package io.github.red060324.kirastream.ios

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.data.rule.RuleSnapshot
import io.github.red060324.kirastream.data.rule.RuleSnapshotStorage
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.port.LyricsDiskCache
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.encodeToString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSUserDefaults
import platform.posix.rename

/**
 * `NSUserDefaults`-backed [KeyValueStore] for iOS (`suiteName = null` uses `standardUserDefaults`).
 * Kept in `:shared-ios` so Swift avoids Obj-C keyword escaping on `default` parameters.
 */
class IosUserDefaultsKeyValueStore(
    suiteName: String? = null,
) : KeyValueStore {
    private val defaults: NSUserDefaults =
        if (suiteName.isNullOrBlank()) NSUserDefaults.standardUserDefaults
        else NSUserDefaults(suiteName = suiteName) ?: NSUserDefaults.standardUserDefaults

    override fun getString(key: String, default: String?): String? =
        defaults.stringForKey(key) ?: default

    override fun putString(key: String, value: String) {
        defaults.setObject(value, forKey = key)
    }

    override fun getInt(key: String, default: Int): Int {
        if (defaults.objectForKey(key) == null) return default
        return defaults.integerForKey(key).toInt()
    }

    override fun putInt(key: String, value: Int) {
        defaults.setInteger(value.toLong(), forKey = key)
    }

    override fun getFloat(key: String, default: Float): Float {
        if (defaults.objectForKey(key) == null) return default
        return defaults.floatForKey(key)
    }

    override fun putFloat(key: String, value: Float) {
        defaults.setFloat(value, forKey = key)
    }

    override fun getBoolean(key: String, default: Boolean): Boolean {
        if (defaults.objectForKey(key) == null) return default
        return defaults.boolForKey(key)
    }

    override fun putBoolean(key: String, value: Boolean) {
        defaults.setBool(value, forKey = key)
    }

    override fun remove(key: String) {
        defaults.removeObjectForKey(key)
    }
}

/**
 * Atomic JSON file-backed [RuleSnapshotStorage] using temp file + POSIX `rename(2)`.
 */
@OptIn(ExperimentalForeignApi::class)
class IosAtomicRuleSnapshotStorage(
    filePath: String,
) : RuleSnapshotStorage {
    private val lock = PlatformLock()
    private val fs = FileSystem.SYSTEM
    private val targetPath: Path = filePath.toPath()

    override fun load(): RuleSnapshot = lock.withLock {
        if (!fs.exists(targetPath)) return@withLock RuleSnapshot()
        val raw = fs.read(targetPath) { readUtf8() }
        if (raw.isBlank()) return@withLock RuleSnapshot()
        IosBridgeJson.decodeFromString<RuleSnapshot>(raw)
    }

    override fun loadFallbackSnapshot(): RuleSnapshot = RuleSnapshot()

    override fun persist(snapshot: RuleSnapshot) = lock.withLock {
        targetPath.parent?.let { fs.createDirectories(it) }
        val tmpPath = "${targetPath}.tmp".toPath()
        val encoded = IosBridgeJson.encodeToString(snapshot)
        fs.write(tmpPath) { writeUtf8(encoded) }
        if (rename(tmpPath.toString(), targetPath.toString()) != 0) {
            fs.atomicMove(tmpPath, targetPath)
        }
    }
}

/**
 * Disk-backed [LyricsDiskCache] storing parsed [LyricsDocument] JSON under `Caches/meta_cover/music/lyrics`.
 */
@OptIn(ExperimentalForeignApi::class)
class IosLyricsDiskCache(
    cacheDirPath: String,
) : LyricsDiskCache {
    private val lock = PlatformLock()
    private val fs = FileSystem.SYSTEM
    private val dir: Path = cacheDirPath.toPath()

    private fun safeFile(cacheKey: String): Path {
        val clean = buildString {
            for (ch in cacheKey) {
                if (ch.isLetterOrDigit() || ch == '_' || ch == '-') append(ch) else append('_')
            }
        }.take(96).ifBlank { "lrc" }
        return dir / "${clean}_${cacheKey.hashCode().toUInt().toString(16)}.json"
    }

    override suspend fun read(cacheKey: String): LyricsDocument? = lock.withLock {
        val file = safeFile(cacheKey)
        if (!fs.exists(file)) return@withLock null
        runCatching {
            IosBridgeJson.decodeFromString<LyricsDocument>(fs.read(file) { readUtf8() })
        }.getOrNull()
    }

    override suspend fun write(cacheKey: String, document: LyricsDocument) {
        lock.withLock {
            runCatching {
                fs.createDirectories(dir)
                val file = safeFile(cacheKey)
                val tmp = "${file}.tmp".toPath()
                fs.write(tmp) { writeUtf8(IosBridgeJson.encodeToString(document)) }
                if (rename(tmp.toString(), file.toString()) != 0) {
                    fs.atomicMove(tmp, file)
                }
            }
        }
    }
}
