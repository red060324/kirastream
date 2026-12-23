package io.github.red060324.kirastream.data.storage

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import java.io.File

/**
 * Symmetric, physically isolated per-domain storage path layout derived from open [DomainId].
 * - Persistent offline media: `filesDir/offline/{domainId}/` (manifests in `manifests/`)
 * - Online stream cache: `cacheDir/stream/{domainId}/`
 * - Metadata & cover cache: `cacheDir/meta_cover/{domainId}/{catalog_ttl,covers}`
 */
class DomainStoragePaths(
    val filesDir: File,
    val cacheDir: File,
) {
    fun offlineDir(domainId: DomainId): File =
        File(File(filesDir, "offline"), domainId.value)

    fun offlineManifestsDir(domainId: DomainId): File =
        File(offlineDir(domainId), "manifests")

    fun streamCacheDir(domainId: DomainId): File =
        File(File(cacheDir, "stream"), domainId.value)

    fun metaCoverDir(domainId: DomainId): File =
        File(File(cacheDir, "meta_cover"), domainId.value)

    fun catalogTtlDir(domainId: DomainId): File =
        File(metaCoverDir(domainId), "catalog_ttl")

    fun coversCacheDir(domainId: DomainId): File =
        File(metaCoverDir(domainId), "covers")

    fun subCacheDir(domainId: DomainId, name: String): File =
        File(metaCoverDir(domainId), name)
}

/**
 * Strictly whitelisted one-time cleanup of the three legacy flat temporary cache directories
 * inside `cacheDir`. Never touches `filesDir`, `SharedPreferences`, or new per-domain directories.
 * Only marks cleanup complete once every whitelisted target is removed (partial failures retry on next launch).
 */
object LegacyCacheCleaner {
    const val KEY_CLEANED_FLAG = "legacy_cache_dirs_cleaned_v1"

    val WHITELISTED_LEGACY_CACHE_DIRS: List<String> = listOf(
        "kira_exo_media_cache",
        "kirastream_catalog_ttl",
        "kira_image_cache",
    )

    fun cleanOnceIfNeeded(
        cacheDir: File,
        prefs: KeyValueStore,
        deleter: (File) -> Boolean = { target -> target.deleteRecursively() },
    ): Boolean {
        if (prefs.getBoolean(KEY_CLEANED_FLAG, false)) {
            return true
        }
        var allRemoved = true
        for (dirName in WHITELISTED_LEGACY_CACHE_DIRS) {
            val target = File(cacheDir, dirName)
            if (!target.exists()) continue
            val deleted = runCatching { deleter(target) }.getOrDefault(false)
            if (!deleted || target.exists()) {
                allRemoved = false
            }
        }
        if (allRemoved) {
            prefs.putBoolean(KEY_CLEANED_FLAG, true)
        }
        return allRemoved
    }
}
