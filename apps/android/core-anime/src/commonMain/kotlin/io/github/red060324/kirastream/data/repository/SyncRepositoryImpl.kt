package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.remote.SyncProgressFetchResult
import io.github.red060324.kirastream.data.remote.SyncUpsertRawResult
import io.github.red060324.kirastream.data.remote.UpsertProgressRequestDto
import io.github.red060324.kirastream.data.remote.WatchProgressDto
import io.github.red060324.kirastream.data.remote.WatchProgressSnapshotDto
import io.github.red060324.kirastream.domain.repository.SyncLoadResult
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.SyncSaveResult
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

    override suspend fun loadProgress(episodeId: Long, profileId: String): SyncLoadResult {
        val normalizedProfile = normalizeRequestProfile(profileId)
        return try {
            when (val res = api.getProgressResult(episodeId, normalizedProfile)) {
                is SyncProgressFetchResult.Found -> {
                    val validated = res.progress.toValidatedDomain(episodeId, normalizedProfile)
                    if (validated != null) SyncLoadResult.Found(validated) else SyncLoadResult.Failed
                }
                SyncProgressFetchResult.NotFound -> SyncLoadResult.NotFound
                SyncProgressFetchResult.Failure -> SyncLoadResult.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            SyncLoadResult.Failed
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

    override suspend fun saveProgressWithConflict(
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
        expectedVersion: Long,
        profileId: String,
    ): SyncSaveResult {
        val normalizedProfile = normalizeRequestProfile(profileId)
        val device = deviceName.trim().ifBlank { "KiraStream" }
        return try {
            val raw = api.upsertProgressResult(
                episodeId = episodeId,
                body = UpsertProgressRequestDto(
                    profileId = normalizedProfile,
                    positionMs = positionMs.coerceAtLeast(0L),
                    durationMs = durationMs.coerceAtLeast(0L),
                    deviceName = device,
                    expectedVersion = expectedVersion,
                ),
            )
            when (raw) {
                is SyncUpsertRawResult.Saved -> {
                    val validated = raw.progress.toValidatedDomain(episodeId, normalizedProfile)
                    if (validated != null) SyncSaveResult.Saved(validated) else SyncSaveResult.Failed
                }
                is SyncUpsertRawResult.Conflict -> {
                    val validated = raw.latest?.toValidatedDomain(episodeId, normalizedProfile)
                    when {
                        validated != null -> SyncSaveResult.Conflict(
                            latest = validated,
                            missingRowCandidate = false,
                        )
                        raw.code == VERSION_CONFLICT_CODE &&
                            expectedVersion > 0L &&
                            raw.latest != null &&
                            raw.latest.isExactServerZeroSnapshot() -> SyncSaveResult.Conflict(
                            latest = null,
                            missingRowCandidate = true,
                        )
                        else -> SyncSaveResult.Conflict(
                            latest = null,
                            missingRowCandidate = false,
                        )
                    }
                }
                SyncUpsertRawResult.Failure -> SyncSaveResult.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            SyncSaveResult.Failed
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

    private fun normalizeRequestProfile(raw: String): String =
        raw.trim().ifEmpty { "default" }

    private fun WatchProgressSnapshotDto.toValidatedDomain(
        expectedEpisodeId: Long,
        normalizedRequestProfile: String,
    ): WatchProgress? {
        val rawProfile = profileId?.trim() ?: return null
        if (rawProfile.isEmpty() || rawProfile != normalizedRequestProfile) return null
        val ep = episodeId ?: return null
        if (ep != expectedEpisodeId) return null
        val ver = version ?: return null
        if (ver <= 0L) return null
        val pos = positionMs ?: return null
        val dur = durationMs ?: return null
        if (pos < 0L || dur < 0L) return null
        return WatchProgress(
            profileId = rawProfile,
            episodeId = ep,
            positionMs = pos,
            durationMs = dur,
            deviceName = deviceName.orEmpty(),
            version = ver,
        )
    }

    private fun WatchProgressSnapshotDto.isExactServerZeroSnapshot(): Boolean =
        profileId == "" &&
            episodeId == 0L &&
            positionMs == 0L &&
            durationMs == 0L &&
            deviceName == "" &&
            version == 0L

    private fun WatchProgressDto.toDomain() = WatchProgress(
        profileId = profileId,
        episodeId = episodeId,
        positionMs = positionMs,
        durationMs = durationMs,
        deviceName = deviceName,
        version = version,
    )

    private companion object {
        const val VERSION_CONFLICT_CODE = "VERSION_CONFLICT"
    }
}
