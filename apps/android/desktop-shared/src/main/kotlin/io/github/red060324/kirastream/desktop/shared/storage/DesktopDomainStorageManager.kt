package io.github.red060324.kirastream.desktop.shared.storage

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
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
import io.github.red060324.kirastream.desktop.shared.port.DesktopWebViewSnifferPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import kotlin.math.min

data class DesktopDomainStorageBinding(
    val registration: StorageDomainRegistration,
    val catalogTtlCache: CatalogTtlCache? = null,
    val imageLoader: ImageLoader? = null,
    val offlineEngine: OfflineDownloadEngine? = null,
    val webViewSniffer: DesktopWebViewSnifferPort? = null,
)

/**
 * Shared desktop [DomainStoragePort] implementation.
 *
 * Guarantees:
 * - Hard-rejects [StorageTier.USER_LIBRARY] and [StorageTier.OFFLINE_MEDIA] before any I/O.
 * - Routes [StorageTier.STREAM_CACHE] cleanup through [DomainStreamCache] coordinator, returning
 *   [ClearCacheResult.PartialFailure] if active/locked files cannot be deleted.
 * - Routes [StorageTier.META_COVER_CACHE] cleanup through `imageLoader.diskCache?.clear()` while
 *   skipping raw deletion of `covers/` to preserve Coil Okio `journal` integrity.
 * - Shares a single Coil 3 [MemoryCache] capped at `min(25% maxHeap, 256 MB)` across domains.
 */
class DesktopDomainStorageManager(
    val paths: DesktopStoragePaths,
    private val prefs: KeyValueStore,
    private val streamCache: DomainStreamCache,
    private val offlineStore: OfflineDownloadStore? = null,
    private val bindings: Map<DomainId, DesktopDomainStorageBinding> = emptyMap(),
) : DomainStoragePort {

    fun registrations(): List<StorageDomainRegistration> =
        bindings.values.map { it.registration }

    fun bindingFor(domainId: DomainId): DesktopDomainStorageBinding? = bindings[domainId]

    fun hasOfflineEngine(domainId: DomainId): Boolean = bindings[domainId]?.offlineEngine != null

    fun imageLoaderFor(domainId: DomainId): ImageLoader? = bindings[domainId]?.imageLoader

    override suspend fun inspectUsage(domainId: DomainId): DomainStorageUsage = withContext(Dispatchers.IO) {
        val offlineBytes = DomainStreamCache.directoryBytes(paths.offlineDir(domainId))
        val streamBytes = streamCache.usageBytes(domainId)
        val metaCoverBytes = DomainStreamCache.directoryBytes(paths.metaCoverDir(domainId))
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
        requireTemporaryStorageTier(tier)
        return withContext(Dispatchers.IO) {
            val binding = bindings[domainId]
            when (tier) {
                StorageTier.STREAM_CACHE -> streamCache.clearDomain(domainId)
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
        withContext(Dispatchers.IO) {
            streamCache.setQuotaBytes(domainId, clamped)
        }
    }

    fun shutdownImageLoaders() {
        val closedLoaders = linkedSetOf<ImageLoader>()
        for (binding in bindings.values) {
            val loader = binding.imageLoader ?: continue
            if (closedLoaders.add(loader)) {
                runCatching { loader.shutdown() }
            }
        }
    }

    private suspend fun clearMetaCoverCache(
        domainId: DomainId,
        binding: DesktopDomainStorageBinding?,
    ): ClearCacheResult {
        val root = paths.metaCoverDir(domainId).toFile()
        val coversDir = paths.coversCacheDir(domainId).toFile()
        val hasManagedImageLoader = binding?.imageLoader?.diskCache != null
        val before = directoryBytes(root)

        binding?.catalogTtlCache?.clear()
        runCatching { binding?.imageLoader?.diskCache?.clear() }

        val failed = deleteChildrenSafely(
            dir = root,
            skipDir = if (hasManagedImageLoader) coversDir else null,
        )

        var snifferFreed = 0L
        var snifferRemaining = 0L
        var snifferSkipped = 0
        binding?.webViewSniffer?.let { sniffer ->
            val res = runCatching { sniffer.clearIdleTransientCache() }.getOrNull()
            if (res != null) {
                snifferFreed = res.freedBytes
                snifferRemaining = res.remainingBytes
                snifferSkipped = res.skippedFiles
            }
        }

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
        val freed = (before - after).coerceAtLeast(0L) + snifferFreed
        val totalRemaining = after + snifferRemaining

        return if (failed > 0 || snifferSkipped > 0 || totalRemaining > 0L) {
            ClearCacheResult.PartialFailure(
                freedBytes = freed,
                remainingBytes = totalRemaining,
                reason = "部分封面、目录或临时缓存文件正被占用",
            )
        } else {
            ClearCacheResult.Cleared(freedBytes = freed)
        }
    }

    private fun deleteChildrenSafely(dir: File, skipDir: File?): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        var failures = 0
        for (child in dir.listFiles().orEmpty()) {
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

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length().coerceAtLeast(0L)
        var total = 0L
        for (child in dir.listFiles().orEmpty()) {
            total += directoryBytes(child)
        }
        return total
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
        const val MAX_SHARED_IMAGE_MEMORY_CACHE_BYTES: Long = 256L * 1024L * 1024L

        fun computeSharedMemoryCacheMaxBytes(
            maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        ): Long {
            val quarterHeap = (maxHeapBytes / 4L).coerceAtLeast(16L * 1024L * 1024L)
            return min(quarterHeap, MAX_SHARED_IMAGE_MEMORY_CACHE_BYTES)
        }

        fun createSharedMemoryCache(
            maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        ): MemoryCache = MemoryCache.Builder()
            .maxSizeBytes(computeSharedMemoryCacheMaxBytes(maxHeapBytes))
            .build()

        fun createDomainImageLoader(
            paths: DesktopStoragePaths,
            domainId: DomainId,
            sharedMemoryCache: MemoryCache,
            okHttpClient: OkHttpClient,
            diskCacheMaxBytes: Long = StorageDomainRegistration.DEFAULT_COVER_LIMIT_BYTES,
        ): ImageLoader {
            val coversDir = paths.coversCacheDir(domainId)
            coversDir.toFile().mkdirs()
            val diskCache = DiskCache.Builder()
                .directory(coversDir.toOkioPath())
                .maxSizeBytes(diskCacheMaxBytes)
                .build()
            return ImageLoader.Builder(PlatformContext.INSTANCE)
                .memoryCache { sharedMemoryCache }
                .diskCache { diskCache }
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                }
                .build()
        }
    }
}
