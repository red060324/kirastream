package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.remote.UpsertProgressRequestDto
import io.github.red060324.kirastream.data.remote.WatchProgressDto
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.WatchProgress
import kotlinx.coroutines.CancellationException

class SyncRepositoryImpl(
    private val api: SyncApi,
    private val deviceName: String = "KiraStream",
) : SyncRepository {

    override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgress? {
        return try {
            api.getProgress(episodeId, profileId).toDomain()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun saveProgress(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String,
    ): WatchProgress? {
        val device = deviceName.trim().ifBlank { "KiraStream" }
        return try {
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun getHistory(profileId: String, limit: Int): List<WatchProgress> {
        return try {
            api.getHistory(profileId = profileId, limit = limit).items.map { it.toDomain() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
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
