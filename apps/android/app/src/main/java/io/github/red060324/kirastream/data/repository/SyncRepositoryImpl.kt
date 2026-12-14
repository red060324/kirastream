package io.github.red060324.kirastream.data.repository

import android.os.Build
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.remote.UpsertProgressRequestDto
import io.github.red060324.kirastream.data.remote.WatchProgressDto
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.WatchProgress

class SyncRepositoryImpl(
    private val api: SyncApi,
) : SyncRepository {

    override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgress? {
        return runCatching {
            api.getProgress(episodeId, profileId).toDomain()
        }.getOrNull()
    }

    override suspend fun saveProgress(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String,
    ): WatchProgress? {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" }
        return runCatching {
            api.upsertProgress(
                episodeId = episodeId,
                body = UpsertProgressRequestDto(
                    profileId = profileId,
                    positionMs = positionMs.coerceAtLeast(0L),
                    durationMs = durationMs.coerceAtLeast(0L),
                    deviceName = device,
                    expectedVersion = expectedVersion,
                ),
            ).toDomain()
        }.getOrNull()
    }

    override suspend fun getHistory(profileId: String, limit: Int): List<WatchProgress> {
        return runCatching {
            api.getHistory(profileId = profileId, limit = limit).items.map { it.toDomain() }
        }.getOrDefault(emptyList())
    }

    private fun WatchProgressDto.toDomain() = WatchProgress(
        profileId = profileId,
        episodeId = episodeId,
        positionMs = positionMs,
        durationMs = durationMs,
        deviceName = deviceName,
        version = version,
    )
}
