package io.github.red060324.kirastream.domain.repository

data class WatchProgress(
    val profileId: String,
    val episodeId: Long,
    val positionMs: Long,
    val durationMs: Long,
    val deviceName: String,
    val version: Long,
)

sealed interface SyncLoadResult {
    data class Found(val progress: WatchProgress) : SyncLoadResult
    data object NotFound : SyncLoadResult
    data object Failed : SyncLoadResult
}

sealed interface SyncSaveResult {
    data class Saved(val progress: WatchProgress) : SyncSaveResult
    data class Conflict(
        val latest: WatchProgress?,
        val missingRowCandidate: Boolean = false,
    ) : SyncSaveResult
    data object Failed : SyncSaveResult
}

interface SyncRepository {
    suspend fun getProgress(episodeId: Long, profileId: String = "default"): WatchProgress?
    suspend fun loadProgress(episodeId: Long, profileId: String = "default"): SyncLoadResult =
        getProgress(episodeId, profileId)?.let { SyncLoadResult.Found(it) } ?: SyncLoadResult.Failed

    suspend fun saveProgress(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String = "default",
    ): WatchProgress?

    suspend fun saveProgressWithConflict(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String = "default",
    ): SyncSaveResult =
        saveProgress(
            episodeId = episodeId,
            positionMs = positionMs,
            durationMs = durationMs,
            expectedVersion = expectedVersion,
            profileId = profileId,
        )?.let { SyncSaveResult.Saved(it) } ?: SyncSaveResult.Failed

    suspend fun getHistory(profileId: String = "default", limit: Int = 30): List<WatchProgress>
}
