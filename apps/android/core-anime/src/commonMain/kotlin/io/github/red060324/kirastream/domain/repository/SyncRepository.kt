package io.github.red060324.kirastream.domain.repository

data class WatchProgress(
    val profileId: String,
    val episodeId: Long,
    val positionMs: Long,
    val durationMs: Long,
    val deviceName: String,
    val version: Long,
)

interface SyncRepository {
    suspend fun getProgress(episodeId: Long, profileId: String = "default"): WatchProgress?
    suspend fun saveProgress(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String = "default",
    ): WatchProgress?
    suspend fun getHistory(profileId: String = "default", limit: Int = 30): List<WatchProgress>
}
