package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.core.KeyValueStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe, atomic-write JSON file [KeyValueStore] backed by `<appDataRoot>/settings.json`.
 * Uses a single [ReentrantLock] and `.tmp -> atomic rename` to avoid partial/truncated files.
 */
class DesktopKeyValueStore(
    private val file: Path,
) : KeyValueStore {
    private val lock = ReentrantLock()
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val entries: MutableMap<String, String> = linkedMapOf()

    init {
        loadFromDiskLocked()
    }

    override fun getString(key: String, default: String?): String? = lock.withLock {
        entries[key] ?: default
    }

    override fun putString(key: String, value: String) = lock.withLock {
        entries[key] = value
        persistLocked()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = lock.withLock {
        entries[key]?.toBooleanStrictOrNull() ?: default
    }

    override fun putBoolean(key: String, value: Boolean) = lock.withLock {
        entries[key] = value.toString()
        persistLocked()
    }

    override fun getFloat(key: String, default: Float): Float = lock.withLock {
        entries[key]?.toFloatOrNull() ?: default
    }

    override fun putFloat(key: String, value: Float) = lock.withLock {
        entries[key] = value.toString()
        persistLocked()
    }

    override fun getInt(key: String, default: Int): Int = lock.withLock {
        entries[key]?.toIntOrNull() ?: default
    }

    override fun putInt(key: String, value: Int) = lock.withLock {
        entries[key] = value.toString()
        persistLocked()
    }

    override fun remove(key: String) = lock.withLock {
        if (entries.remove(key) != null) {
            persistLocked()
        }
    }

    private fun loadFromDiskLocked() {
        if (!Files.isRegularFile(file)) return
        val raw = runCatching { Files.readString(file) }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        val decoded = runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull() ?: return
        entries.clear()
        entries.putAll(decoded)
    }

    private fun persistLocked() {
        file.parent?.let { Files.createDirectories(it) }
        val payload = json.encodeToString(entries.toMap())
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(tmp, payload)
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
