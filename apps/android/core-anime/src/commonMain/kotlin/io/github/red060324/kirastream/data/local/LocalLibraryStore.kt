package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

@Serializable
enum class FavoriteStatus(val label: String) {
    WATCHING("在看"),
    WISH("想看"),
    COMPLETED("看过"),
}

@Serializable
data class LocalWatchRecord(
    val bgmId: Long,
    val title: String,
    val coverUrl: String = "",
    val episodeIndex: Int = 0,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val ruleName: String = "",
    val detailUrl: String = "",
    val roadIndex: Int = 0,
    val updatedAtEpochMs: Long = 0L,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

@Serializable
data class LocalFavoriteItem(
    val bgmId: Long,
    val title: String,
    val originalTitle: String = "",
    val coverUrl: String = "",
    val rating: Double = 0.0,
    val status: FavoriteStatus = FavoriteStatus.WATCHING,
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
private data class LibraryEnvelope(
    val history: List<LocalWatchRecord> = emptyList(),
    val favorites: List<LocalFavoriteItem> = emptyList(),
    val watchedEpisodeKeys: Set<String> = emptySet(),
)

data class WatchFootprintStats(
    val watchedBangumiCount: Int,
    val watchedEpisodeCount: Int,
    val favoriteCount: Int,
)

/**
 * Persistent local user library stored in the application's persistent files directory
 * (`kirastream_library_v1.json`) using Okio so clearing caches or installing OTA updates
 * never erases watch history, preferred source bindings, or anime favorites.
 */
class LocalLibraryStore(
    private val storagePath: Path,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = PlatformLock()
    private var envelope: LibraryEnvelope = loadFromDisk()

    private val _historyFlow = MutableStateFlow(envelope.history)
    val historyFlow: StateFlow<List<LocalWatchRecord>> = _historyFlow.asStateFlow()

    private val _favoritesFlow = MutableStateFlow(envelope.favorites)
    val favoritesFlow: StateFlow<List<LocalFavoriteItem>> = _favoritesFlow.asStateFlow()

    private val _statsFlow = MutableStateFlow(computeStats(envelope))
    val statsFlow: StateFlow<WatchFootprintStats> = _statsFlow.asStateFlow()

    fun recordWatchProgress(
        bgmId: Long,
        title: String,
        coverUrl: String,
        episodeIndex: Int,
        episodeTitle: String,
        positionMs: Long,
        durationMs: Long,
        ruleName: String,
        detailUrl: String,
        roadIndex: Int,
    ) {
        if (bgmId <= 0L && title.isBlank()) return
        val keyId = if (bgmId > 0L) bgmId else title.hashCode().toLong() and 0x7FFFFFFFL
        val now = currentTimeMillis()
        lock.withLock {
            val prev = envelope.history.firstOrNull { it.bgmId == keyId }
            val record = LocalWatchRecord(
                bgmId = keyId,
                title = title.ifBlank { prev?.title.orEmpty() },
                coverUrl = CoverUrlNormalizer.normalize(coverUrl.ifBlank { prev?.coverUrl.orEmpty() }),
                episodeIndex = episodeIndex.coerceAtLeast(0),
                episodeTitle = episodeTitle.ifBlank { "第 ${episodeIndex + 1} 话" },
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                ruleName = ruleName.ifBlank { prev?.ruleName.orEmpty() },
                detailUrl = detailUrl.ifBlank { prev?.detailUrl.orEmpty() },
                roadIndex = roadIndex.coerceAtLeast(0),
                updatedAtEpochMs = now,
            )
            val updatedHistory = (listOf(record) + envelope.history.filterNot { it.bgmId == keyId }).take(200)
            val updatedEpKeys = envelope.watchedEpisodeKeys + "$keyId:$episodeIndex"
            updateAndPersistLocked(
                envelope.copy(
                    history = updatedHistory,
                    watchedEpisodeKeys = updatedEpKeys,
                ),
            )
        }
    }

    fun getRecordForAnime(bgmId: Long): LocalWatchRecord? =
        _historyFlow.value.firstOrNull { it.bgmId == bgmId }

    fun removeHistory(bgmId: Long) {
        lock.withLock {
            updateAndPersistLocked(
                envelope.copy(history = envelope.history.filterNot { it.bgmId == bgmId }),
            )
        }
    }

    fun clearAllHistory() {
        lock.withLock {
            updateAndPersistLocked(
                envelope.copy(history = emptyList(), watchedEpisodeKeys = emptySet()),
            )
        }
    }

    fun setFavoriteStatus(
        bgmId: Long,
        title: String,
        originalTitle: String,
        coverUrl: String,
        rating: Double,
        status: FavoriteStatus?,
    ) {
        if (bgmId <= 0L) return
        val now = currentTimeMillis()
        lock.withLock {
            val filtered = envelope.favorites.filterNot { it.bgmId == bgmId }
            val next = if (status == null) {
                filtered
            } else {
                listOf(
                    LocalFavoriteItem(
                        bgmId = bgmId,
                        title = title,
                        originalTitle = originalTitle,
                        coverUrl = CoverUrlNormalizer.normalize(coverUrl),
                        rating = rating,
                        status = status,
                        updatedAtEpochMs = now,
                    ),
                ) + filtered
            }
            updateAndPersistLocked(envelope.copy(favorites = next))
        }
    }

    fun getFavoriteStatus(bgmId: Long): FavoriteStatus? =
        _favoritesFlow.value.firstOrNull { it.bgmId == bgmId }?.status

    private fun computeStats(env: LibraryEnvelope): WatchFootprintStats = WatchFootprintStats(
        watchedBangumiCount = env.history.size,
        watchedEpisodeCount = env.watchedEpisodeKeys.size.coerceAtLeast(env.history.size),
        favoriteCount = env.favorites.size,
    )

    private fun updateAndPersistLocked(next: LibraryEnvelope) {
        envelope = next
        _historyFlow.value = next.history
        _favoritesFlow.value = next.favorites
        _statsFlow.value = computeStats(next)
        runCatching {
            val encoded = json.encodeToString(next)
            val parent = storagePath.parent
            if (parent != null) {
                fileSystem.createDirectories(parent)
            }
            val tmp = parent?.div("${storagePath.name}.tmp") ?: "${storagePath.name}.tmp".toPath()
            fileSystem.write(tmp) { writeUtf8(encoded) }
            try {
                fileSystem.atomicMove(tmp, storagePath)
            } catch (_: IOException) {
                fileSystem.write(storagePath) { writeUtf8(encoded) }
                runCatching { fileSystem.delete(tmp, mustExist = false) }
            }
        }
    }

    private fun loadFromDisk(): LibraryEnvelope {
        if (!fileSystem.exists(storagePath)) return LibraryEnvelope()
        return runCatching {
            val raw = fileSystem.read(storagePath) { readUtf8() }
            json.decodeFromString<LibraryEnvelope>(raw)
        }.getOrElse { LibraryEnvelope() }
    }

    companion object {
        const val FILE_NAME = "kirastream_library_v1.json"
    }
}
