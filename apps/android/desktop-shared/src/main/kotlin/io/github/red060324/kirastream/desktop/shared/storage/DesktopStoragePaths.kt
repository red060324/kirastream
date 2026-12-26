package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import java.nio.file.Files
import java.nio.file.Path

/**
 * Canonical desktop storage layout derived strictly from the 2-root [DesktopAppDirsPort].
 * Keeps protected persistent tiers (`USER_LIBRARY`, `OFFLINE_MEDIA`) under [appDataRoot]
 * and disposable temporary tiers (`STREAM_CACHE`, `META_COVER_CACHE`, `sqlite-native`) under [cacheRoot].
 */
class DesktopStoragePaths(
    dirs: DesktopAppDirsPort,
) {
    val appDataRoot: Path = dirs.appDataRoot.toAbsolutePath().normalize()
    val cacheRoot: Path = dirs.cacheRoot.toAbsolutePath().normalize()

    init {
        require(!appDataRoot.startsWith(cacheRoot) && !cacheRoot.startsWith(appDataRoot)) {
            "appDataRoot ($appDataRoot) and cacheRoot ($cacheRoot) must be strictly disjoint"
        }
    }

    // Protected USER_LIBRARY files under appDataRoot
    val databaseFile: Path = appDataRoot.resolve("kira_local.db")
    val settingsFile: Path = appDataRoot.resolve("settings.json")
    val librarySnapshotFile: Path = appDataRoot.resolve("kirastream_library_v1.json")

    // Protected OFFLINE_MEDIA root under appDataRoot
    val offlineRoot: Path = appDataRoot.resolve("offline")

    // Temporary cache roots under cacheRoot
    val sqliteNativeDir: Path = cacheRoot.resolve("sqlite-native")
    val streamCacheRoot: Path = cacheRoot.resolve("stream")
    val metaCoverRoot: Path = cacheRoot.resolve("meta_cover")

    fun offlineDir(domainId: DomainId): Path = offlineRoot.resolve(safeSegment(domainId))

    fun streamCacheDir(domainId: DomainId): Path = streamCacheRoot.resolve(safeSegment(domainId))

    fun metaCoverDir(domainId: DomainId): Path = metaCoverRoot.resolve(safeSegment(domainId))

    fun catalogTtlDir(domainId: DomainId): Path = metaCoverDir(domainId).resolve("catalog_ttl")

    fun coversCacheDir(domainId: DomainId): Path = metaCoverDir(domainId).resolve("covers")

    fun lyricsCacheDir(domainId: DomainId): Path = metaCoverDir(domainId).resolve("lyrics")

    fun ensureBaseDirectories() {
        Files.createDirectories(appDataRoot)
        Files.createDirectories(offlineRoot)
        Files.createDirectories(cacheRoot)
        Files.createDirectories(sqliteNativeDir)
        Files.createDirectories(streamCacheRoot)
        Files.createDirectories(metaCoverRoot)
    }

    fun ensureDomainDirectories(domainId: DomainId) {
        ensureBaseDirectories()
        Files.createDirectories(offlineDir(domainId))
        Files.createDirectories(streamCacheDir(domainId))
        Files.createDirectories(catalogTtlDir(domainId))
        Files.createDirectories(coversCacheDir(domainId))
        Files.createDirectories(lyricsCacheDir(domainId))
    }

    companion object {
        private val SAFE_SEGMENT = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

        fun safeSegment(domainId: DomainId): String {
            val raw = domainId.value.trim().lowercase()
            require(SAFE_SEGMENT.matches(raw)) { "Invalid domainId segment: ${domainId.value}" }
            return raw
        }
    }
}
