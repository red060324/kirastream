package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class CachedStreamEntry(
    val file: Path,
    val contentType: String,
    val totalLength: Long,
)

/**
 * Per-domain Range-aware disk stream cache coordinator.
 *
 * Guarantees:
 * - Physical per-domain directories (`<cacheRoot>/stream/<domainId>/`); LRU eviction in one domain
 *   never touches another domain's cache.
 * - Never poisons full-file cache with tiny probe slices (e.g. `Range: bytes=0-1`).
 * - Atomic `.tmp -> rename` writes.
 * - Tracks actively pinned cache entries so `clearDomain()` returns [ClearCacheResult.PartialFailure]
 *   with accurate `freedBytes`, `remainingBytes`, and `reason` when files are active or locked.
 */
class DomainStreamCache(
    private val paths: DesktopStoragePaths,
    defaultQuotaBytes: Map<DomainId, Long> = emptyMap(),
) {
    private val lock = ReentrantLock()
    private val quotas: MutableMap<DomainId, Long> = defaultQuotaBytes.toMutableMap()
    private val activePins: MutableMap<Path, Int> = mutableMapOf()

    fun setQuotaBytes(domainId: DomainId, maxBytes: Long) = lock.withLock {
        quotas[domainId] = maxBytes.coerceAtLeast(1024L)
        evictIfNeededLocked(domainId)
    }

    fun getQuotaBytes(domainId: DomainId, fallback: Long): Long = lock.withLock {
        quotas[domainId] ?: fallback
    }

    fun usageBytes(domainId: DomainId): Long = lock.withLock {
        directoryBytes(paths.streamCacheDir(domainId))
    }

    /**
     * Pins a cached file as actively read (e.g. during active streaming) so concurrent cache clear
     * treats it as occupied rather than unlinking under a live reader or failing silently.
     */
    fun pinActiveFile(file: Path): AutoCloseable {
        val norm = file.toAbsolutePath().normalize()
        lock.withLock {
            activePins[norm] = (activePins[norm] ?: 0) + 1
        }
        return AutoCloseable {
            lock.withLock {
                val cur = activePins[norm] ?: 0
                if (cur <= 1) activePins.remove(norm) else activePins[norm] = cur - 1
            }
        }
    }

    /**
     * Looks up a complete cached entry by domain + stable cache key and touches mtime for LRU order.
     */
    fun lookup(domainId: DomainId, cacheKey: String): CachedStreamEntry? = lock.withLock {
        val dataFile = dataFileFor(domainId, cacheKey)
        val metaFile = metaFileFor(domainId, cacheKey)
        if (!Files.isRegularFile(dataFile) || !Files.isRegularFile(metaFile)) return@withLock null
        val metaLines = runCatching { Files.readAllLines(metaFile) }.getOrNull() ?: return@withLock null
        val expectedLength = metaLines.getOrNull(0)?.toLongOrNull() ?: return@withLock null
        val contentType = metaLines.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val actualLength = runCatching { Files.size(dataFile) }.getOrDefault(-1L)
        if (actualLength <= 0L || actualLength != expectedLength) {
            return@withLock null
        }
        runCatching { dataFile.toFile().setLastModified(System.currentTimeMillis()) }
        CachedStreamEntry(file = dataFile, contentType = contentType, totalLength = actualLength)
    }

    /**
     * Stores a complete upstream resource atomically into [domainId]'s stream cache and applies per-domain LRU.
     * Callers MUST NOT store partial `Range: bytes=0-1` probe slices here.
     */
    fun putComplete(
        domainId: DomainId,
        cacheKey: String,
        contentType: String,
        bytes: ByteArray,
    ): CachedStreamEntry? {
        if (bytes.isEmpty()) return null
        return lock.withLock {
            val dir = paths.streamCacheDir(domainId)
            Files.createDirectories(dir)
            val quota = quotas[domainId] ?: DEFAULT_QUOTA_BYTES
            if (bytes.size.toLong() > quota) {
                return@withLock null
            }
            val dataFile = dataFileFor(domainId, cacheKey)
            val metaFile = metaFileFor(domainId, cacheKey)
            val tmpData = dir.resolve("${dataFile.fileName}.tmp.${System.nanoTime()}")
            val tmpMeta = dir.resolve("${metaFile.fileName}.tmp.${System.nanoTime()}")
            try {
                Files.write(tmpData, bytes)
                Files.writeString(tmpMeta, "${bytes.size}\n${contentType.ifBlank { "application/octet-stream" }}\n")
                moveAtomically(tmpData, dataFile)
                moveAtomically(tmpMeta, metaFile)
                dataFile.toFile().setLastModified(System.currentTimeMillis())
                evictIfNeededLocked(domainId)
                if (Files.isRegularFile(dataFile)) {
                    CachedStreamEntry(dataFile, contentType, bytes.size.toLong())
                } else {
                    null
                }
            } finally {
                runCatching { Files.deleteIfExists(tmpData) }
                runCatching { Files.deleteIfExists(tmpMeta) }
            }
        }
    }

    /**
     * Atomically clears [domainId]'s stream cache directory via this coordinator.
     * Active pinned entries or un-deletable files (e.g. locked on Windows or read-only dir)
     * produce [ClearCacheResult.PartialFailure] while still deleting all unlocked entries.
     */
    fun clearDomain(domainId: DomainId): ClearCacheResult = lock.withLock {
        val dir = paths.streamCacheDir(domainId)
        if (!Files.exists(dir)) return@withLock ClearCacheResult.Cleared(0L)
        var freed = 0L
        var remaining = 0L
        var blockedCount = 0

        val files = dir.toFile().listFiles().orEmpty()
        for (file in files) {
            val path = file.toPath().toAbsolutePath().normalize()
            val size = if (file.isFile) file.length().coerceAtLeast(0L) else directoryBytes(path)
            val isPinned = (activePins[path] ?: 0) > 0 ||
                (file.name.endsWith(".meta") && (activePins[path.resolveSibling(file.name.removeSuffix(".meta") + ".bin")] ?: 0) > 0)
            if (isPinned) {
                remaining += size
                blockedCount++
                continue
            }
            val deleted = deleteRecursively(file)
            if (deleted) {
                freed += size
            } else {
                remaining += if (file.exists()) {
                    if (file.isFile) file.length().coerceAtLeast(0L) else directoryBytes(path)
                } else {
                    0L
                }
                blockedCount++
            }
        }
        return@withLock if (blockedCount > 0 || remaining > 0L) {
            ClearCacheResult.PartialFailure(
                freedBytes = freed,
                remainingBytes = remaining,
                reason = "有 $blockedCount 个活跃或受占用的在线流缓存文件暂无法删除",
            )
        } else {
            ClearCacheResult.Cleared(freedBytes = freed)
        }
    }

    private fun evictIfNeededLocked(domainId: DomainId) {
        val dir = paths.streamCacheDir(domainId)
        if (!Files.isDirectory(dir)) return
        val maxBytes = quotas[domainId] ?: DEFAULT_QUOTA_BYTES
        val bins = dir.toFile().listFiles { f -> f.isFile && f.name.endsWith(".bin") }
            .orEmpty()
            .sortedBy { it.lastModified() }
            .toMutableList()
        var total = directoryBytes(dir)
        val iter = bins.iterator()
        while (total > maxBytes && iter.hasNext()) {
            val victim = iter.next()
            val victimPath = victim.toPath().toAbsolutePath().normalize()
            if ((activePins[victimPath] ?: 0) > 0) continue
            val meta = File(victim.parentFile, victim.name.removeSuffix(".bin") + ".meta")
            val sz = victim.length() + if (meta.isFile) meta.length() else 0L
            val ok1 = victim.delete()
            val ok2 = !meta.exists() || meta.delete()
            if (ok1 && ok2) {
                total = (total - sz).coerceAtLeast(0L)
            }
        }
    }

    private fun dataFileFor(domainId: DomainId, cacheKey: String): Path =
        paths.streamCacheDir(domainId).resolve("${sha256Hex(cacheKey)}.bin")

    private fun metaFileFor(domainId: DomainId, cacheKey: String): Path =
        paths.streamCacheDir(domainId).resolve("${sha256Hex(cacheKey)}.meta")

    private fun moveAtomically(src: Path, dst: Path) {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun deleteRecursively(file: File): Boolean {
        if (file.isDirectory) {
            var allOk = true
            for (child in file.listFiles().orEmpty()) {
                if (!deleteRecursively(child)) allOk = false
            }
            return allOk && file.delete()
        }
        return file.delete()
    }

    companion object {
        private const val DEFAULT_QUOTA_BYTES: Long = 256L * 1024L * 1024L

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun directoryBytes(dir: Path): Long {
            val file = dir.toFile()
            if (!file.exists()) return 0L
            if (file.isFile) return file.length().coerceAtLeast(0L)
            var sum = 0L
            for (child in file.listFiles().orEmpty()) {
                sum += directoryBytes(child.toPath())
            }
            return sum
        }
    }
}
