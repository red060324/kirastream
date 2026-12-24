package io.github.red060324.kirastream.data.storage

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import coil3.ImageLoader
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.core.domain.port.DomainStoragePort
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.core.domain.port.requireTemporaryStorageTier
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(UnstableApi::class)
data class DomainStorageBinding(
    val registration: StorageDomainRegistration,
    val streamCache: Cache? = null,
    val streamEvictor: DynamicLruCacheEvictor? = null,
    val catalogTtlCache: CatalogTtlCache? = null,
    val imageLoader: ImageLoader? = null,
    val offlineEngine: OfflineDownloadEngine? = null,
    val beforeClearStream: (() -> Unit)? = null,
)

@OptIn(UnstableApi::class)
class AndroidDomainStorageManager(
    val paths: DomainStoragePaths,
    private val prefs: KeyValueStore,
    private val offlineStore: OfflineDownloadStore? = null,
    private val bindings: Map<DomainId, DomainStorageBinding> = emptyMap(),
) : DomainStoragePort {

    fun registrations(): List<StorageDomainRegistration> =
        bindings.values.map { it.registration }

    fun bindingFor(domainId: DomainId): DomainStorageBinding? = bindings[domainId]

    fun hasOfflineEngine(domainId: DomainId): Boolean = bindings[domainId]?.offlineEngine != null

    fun hasStreamCache(domainId: DomainId): Boolean = bindings[domainId]?.streamCache != null

    override suspend fun inspectUsage(domainId: DomainId): DomainStorageUsage = withContext(Dispatchers.IO) {
        val offlineBytes = directoryBytes(paths.offlineDir(domainId))
        val binding = bindings[domainId]
        val streamBytes = binding?.streamCache?.cacheSpace ?: directoryBytes(paths.streamCacheDir(domainId))
        val metaCoverBytes = directoryBytes(paths.metaCoverDir(domainId))
        val offlineCount = runCatching {
            offlineStore?.observeAll(domainId)?.first()?.size ?: 0
        }.getOrDefault(0)

        DomainStorageUsage(
            domainId = domainId,
            offlineBytes = offlineBytes,
            streamCacheBytes = streamBytes.coerceAtLeast(0L),
            metaCoverBytes = metaCoverBytes,
            offlineItemCount = offlineCount,
        )
    }

    override suspend fun clearTemporaryCache(
        domainId: DomainId,
        tier: StorageTier,
    ): ClearCacheResult {
        // Hard guard: always reject USER_LIBRARY and OFFLINE_MEDIA before any I/O.
        requireTemporaryStorageTier(tier)
        return withContext(Dispatchers.IO) {
            val binding = bindings[domainId]
            when (tier) {
                StorageTier.STREAM_CACHE -> clearStreamCache(domainId, binding)
                StorageTier.META_COVER_CACHE -> clearMetaCoverCache(domainId, binding)
                StorageTier.USER_LIBRARY,
                StorageTier.OFFLINE_MEDIA,
                -> throw IllegalStateException("Unreachable protected tier $tier")
            }
        }
    }

    suspend fun clearAllTemporaryCaches(domainId: DomainId): ClearCacheResult {
        val streamRes = clearTemporaryCache(domainId, StorageTier.STREAM_CACHE)
        val metaRes = clearTemporaryCache(domainId, StorageTier.META_COVER_CACHE)
        val freed = resultFreed(streamRes) + resultFreed(metaRes)
        val remaining = resultRemaining(streamRes) + resultRemaining(metaRes)
        return if (streamRes is ClearCacheResult.PartialFailure || metaRes is ClearCacheResult.PartialFailure) {
            val reasons = listOfNotNull(
                (streamRes as? ClearCacheResult.PartialFailure)?.reason,
                (metaRes as? ClearCacheResult.PartialFailure)?.reason,
            ).joinToString("；")
            ClearCacheResult.PartialFailure(
                freedBytes = freed,
                remainingBytes = remaining,
                reason = reasons.ifBlank { "部分缓存文件正被占用，请稍后重试" },
            )
        } else {
            ClearCacheResult.Cleared(freedBytes = freed)
        }
    }

    override suspend fun getStreamQuotaBytes(domainId: DomainId): Long {
        val key = StreamCacheQuotaPresets.preferenceKey(domainId)
        val defaultBytes = bindings[domainId]?.registration?.defaultStreamLimitBytes
            ?: StreamCacheQuotaPresets.DEFAULT_BYTES
        val storedMb = prefs.getInt(key, (defaultBytes / MB_BYTES).toInt())
        return StreamCacheQuotaPresets.clampToValidBytes(storedMb.toLong() * MB_BYTES)
    }

    override suspend fun updateStreamQuotaBytes(domainId: DomainId, maxBytes: Long) {
        val clamped = StreamCacheQuotaPresets.clampToValidBytes(maxBytes)
        val key = StreamCacheQuotaPresets.preferenceKey(domainId)
        prefs.putInt(key, (clamped / MB_BYTES).toInt())
        val binding = bindings[domainId]
        val cache = binding?.streamCache
        val evictor = binding?.streamEvictor
        if (cache != null && evictor != null) {
            withContext(Dispatchers.IO) {
                evictor.updateMaxBytes(cache, clamped)
            }
        }
    }

    private fun clearStreamCache(
        domainId: DomainId,
        binding: DomainStorageBinding?,
    ): ClearCacheResult {
        binding?.beforeClearStream?.invoke()
        val cache = binding?.streamCache
        val evictor = binding?.streamEvictor
        if (cache != null && evictor != null) {
            val before = cache.cacheSpace.coerceAtLeast(0L)
            evictor.clearAll(cache)
            val after = cache.cacheSpace.coerceAtLeast(0L)
            val freed = (before - after).coerceAtLeast(0L)
            return if (after > 0L) {
                ClearCacheResult.PartialFailure(
                    freedBytes = freed,
                    remainingBytes = after,
                    reason = "在线流缓存有正在播放的分片未释放",
                )
            } else {
                ClearCacheResult.Cleared(freedBytes = freed)
            }
        }
        return clearDirectoryContents(paths.streamCacheDir(domainId))
    }

    private fun clearMetaCoverCache(
        domainId: DomainId,
        binding: DomainStorageBinding?,
    ): ClearCacheResult {
        val root = paths.metaCoverDir(domainId)
        val coversDir = paths.coversCacheDir(domainId)
        val hasManagedImageLoader = binding?.imageLoader?.diskCache != null
        val before = directoryBytes(root)
        binding?.catalogTtlCache?.clear()
        runCatching { binding?.imageLoader?.diskCache?.clear() }
        val failed = deleteChildrenSafely(
            dir = root,
            skipDir = if (hasManagedImageLoader) coversDir else null,
        )
        val remainingNonCoil = directoryBytesExcluding(
            dir = root,
            skipDir = if (hasManagedImageLoader) coversDir else null,
        )
        val remainingCoil = if (hasManagedImageLoader) {
            runCatching { binding?.imageLoader?.diskCache?.size ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        val after = (remainingNonCoil + remainingCoil).coerceAtLeast(0L)
        val freed = (before - after).coerceAtLeast(0L)
        return if (failed > 0 || after > 0L) {
            ClearCacheResult.PartialFailure(
                freedBytes = freed,
                remainingBytes = after,
                reason = "部分封面或目录缓存文件正在被占用",
            )
        } else {
            ClearCacheResult.Cleared(freedBytes = freed)
        }
    }

    private fun clearDirectoryContents(dir: File): ClearCacheResult {
        val before = directoryBytes(dir)
        val failed = deleteChildrenSafely(dir)
        val after = directoryBytes(dir)
        val freed = (before - after).coerceAtLeast(0L)
        return if (failed > 0 || after > 0L) {
            ClearCacheResult.PartialFailure(
                freedBytes = freed,
                remainingBytes = after,
                reason = "部分临时缓存文件无法删除",
            )
        } else {
            ClearCacheResult.Cleared(freedBytes = freed)
        }
    }

    private fun deleteChildrenSafely(dir: File, skipDir: File? = null): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        var failures = 0
        val children = dir.listFiles().orEmpty()
        for (child in children) {
            if (skipDir != null && child.absolutePath == skipDir.absolutePath) {
                continue
            }
            if (child.isDirectory) {
                failures += deleteChildrenSafely(child, skipDir)
                if (child.listFiles().isNullOrEmpty() && !child.delete()) {
                    failures++
                }
            } else if (!child.delete()) {
                failures++
            }
        }
        return failures
    }

    private fun directoryBytesExcluding(dir: File, skipDir: File?): Long {
        if (!dir.exists()) return 0L
        if (skipDir != null && dir.absolutePath == skipDir.absolutePath) return 0L
        if (dir.isFile) return dir.length().coerceAtLeast(0L)
        var total = 0L
        for (child in dir.listFiles().orEmpty()) {
            total += directoryBytesExcluding(child, skipDir)
        }
        return total
    }

    private fun resultFreed(res: ClearCacheResult): Long = when (res) {
        is ClearCacheResult.Cleared -> res.freedBytes
        is ClearCacheResult.PartialFailure -> res.freedBytes
    }

    private fun resultRemaining(res: ClearCacheResult): Long = when (res) {
        is ClearCacheResult.Cleared -> 0L
        is ClearCacheResult.PartialFailure -> res.remainingBytes
    }

    companion object {
        private const val MB_BYTES = 1024L * 1024L

        fun directoryBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length().coerceAtLeast(0L)
            var total = 0L
            val children = dir.listFiles().orEmpty()
            for (child in children) {
                total += directoryBytes(child)
            }
            return total
        }
    }
}
