package io.github.red060324.kirastream.domain.sync

import io.github.red060324.kirastream.domain.repository.SyncLoadResult
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.SyncSaveResult
import io.github.red060324.kirastream.domain.repository.WatchProgress
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

sealed interface CloudSyncTurnResult {
    data class Saved(val progress: WatchProgress) : CloudSyncTurnResult
    data class SkippedBehindRemote(val version: Long, val remoteFloorPositionMs: Long) : CloudSyncTurnResult
    data class ConflictRemoteAhead(val version: Long, val remoteFloorPositionMs: Long) : CloudSyncTurnResult
    data class ConflictDeferred(val version: Long, val remoteFloorPositionMs: Long) : CloudSyncTurnResult
    data object IgnoredUntrustedConflict : CloudSyncTurnResult
    data object Failed : CloudSyncTurnResult
}

/**
 * Pure per-(episodeId, profileId) cloud progress synchronization coordinator.
 *
 * - Serializes periodic writes and conflict resolution via [mutex].
 * - Runs [loadInitial] network I/O outside [mutex] and merges using [syncEpoch] so a slow initial
 *   GET never rolls back a saved version or revives a version cleared by a verified 404 reset.
 * - On verified HTTP 409 conflicts, adopts the server's authoritative current version (including
 *   lower positive versions after server row recreation) and raises [conflictRemoteFloorMs] so
 *   neither this tick nor subsequent ticks overwrite farther remote progress. Once local playback
 *   catches up and writes cleanly, [conflictRemoteFloorMs] clears back to 0L.
 * - On exact Go zero-value missing-row 409 responses, verifies with GET and resets to version 0
 *   only on an explicit HTTP 404 ([SyncLoadResult.NotFound]).
 */
class CloudProgressSyncCoordinator(
    val episodeId: Long,
    val profileId: String,
    private val repository: SyncRepository,
    initialVersion: Long = 0L,
) {
    private val mutex = Mutex()

    @Volatile
    private var version: Long = initialVersion.coerceAtLeast(0L)

    @Volatile
    private var conflictRemoteFloorMs: Long = 0L

    @Volatile
    private var syncEpoch: Long = 0L

    val currentVersion: Long
        get() = version

    val currentConflictRemoteFloorMs: Long
        get() = conflictRemoteFloorMs

    suspend fun loadInitial() {
        val startEpoch = mutex.withLock { syncEpoch }
        val loaded = repository.loadProgress(episodeId, profileId)
        if (loaded is SyncLoadResult.Found) {
            mutex.withLock {
                if (syncEpoch == startEpoch && loaded.progress.version > version) {
                    version = loaded.progress.version
                }
            }
        }
    }

    suspend fun syncProgress(positionMs: Long, durationMs: Long): CloudSyncTurnResult {
        val normalizedPos = positionMs.coerceAtLeast(0L)
        val normalizedDur = durationMs.coerceAtLeast(0L)
        if (normalizedPos <= 0L) return CloudSyncTurnResult.Failed

        return mutex.withLock {
            if (normalizedPos < conflictRemoteFloorMs) {
                return@withLock CloudSyncTurnResult.SkippedBehindRemote(
                    version = version,
                    remoteFloorPositionMs = conflictRemoteFloorMs,
                )
            }
            val attemptVersion = version
            when (
                val first = repository.saveProgressWithConflict(
                    episodeId = episodeId,
                    positionMs = normalizedPos,
                    durationMs = normalizedDur,
                    expectedVersion = attemptVersion,
                    profileId = profileId,
                )
            ) {
                is SyncSaveResult.Saved -> {
                    version = first.progress.version
                    conflictRemoteFloorMs = 0L
                    syncEpoch++
                    CloudSyncTurnResult.Saved(first.progress)
                }

                is SyncSaveResult.Conflict -> handleConflictLocked(
                    conflict = first,
                    attemptVersion = attemptVersion,
                    positionMs = normalizedPos,
                    durationMs = normalizedDur,
                )

                SyncSaveResult.Failed -> CloudSyncTurnResult.Failed
            }
        }
    }

    private suspend fun handleConflictLocked(
        conflict: SyncSaveResult.Conflict,
        attemptVersion: Long,
        positionMs: Long,
        durationMs: Long,
    ): CloudSyncTurnResult {
        val remote = conflict.latest
        if (remote != null) {
            if (remote.version == attemptVersion) {
                return CloudSyncTurnResult.IgnoredUntrustedConflict
            }
            version = remote.version
            conflictRemoteFloorMs = maxOf(conflictRemoteFloorMs, remote.positionMs)
            syncEpoch++
            return if (positionMs < conflictRemoteFloorMs) {
                CloudSyncTurnResult.ConflictRemoteAhead(version, conflictRemoteFloorMs)
            } else {
                boundedSingleRetryLocked(positionMs, durationMs)
            }
        }

        if (!conflict.missingRowCandidate) {
            return CloudSyncTurnResult.IgnoredUntrustedConflict
        }

        return when (val verified = repository.loadProgress(episodeId, profileId)) {
            SyncLoadResult.NotFound -> {
                version = 0L
                conflictRemoteFloorMs = 0L
                syncEpoch++
                boundedSingleRetryLocked(positionMs, durationMs)
            }

            is SyncLoadResult.Found -> {
                val found = verified.progress
                val changed = found.version != attemptVersion
                version = found.version
                conflictRemoteFloorMs = maxOf(conflictRemoteFloorMs, found.positionMs)
                syncEpoch++
                when {
                    positionMs < conflictRemoteFloorMs ->
                        CloudSyncTurnResult.ConflictRemoteAhead(version, conflictRemoteFloorMs)
                    changed -> boundedSingleRetryLocked(positionMs, durationMs)
                    else -> CloudSyncTurnResult.ConflictDeferred(version, conflictRemoteFloorMs)
                }
            }

            SyncLoadResult.Failed -> CloudSyncTurnResult.Failed
        }
    }

    private suspend fun boundedSingleRetryLocked(
        positionMs: Long,
        durationMs: Long,
    ): CloudSyncTurnResult {
        val retryVersion = version
        return when (
            val retry = repository.saveProgressWithConflict(
                episodeId = episodeId,
                positionMs = positionMs,
                durationMs = durationMs,
                expectedVersion = retryVersion,
                profileId = profileId,
            )
        ) {
            is SyncSaveResult.Saved -> {
                version = retry.progress.version
                conflictRemoteFloorMs = 0L
                syncEpoch++
                CloudSyncTurnResult.Saved(retry.progress)
            }

            is SyncSaveResult.Conflict -> {
                val remote2 = retry.latest
                if (remote2 != null && remote2.version != retryVersion) {
                    version = remote2.version
                    conflictRemoteFloorMs = maxOf(conflictRemoteFloorMs, remote2.positionMs)
                    syncEpoch++
                    CloudSyncTurnResult.ConflictDeferred(version, conflictRemoteFloorMs)
                } else {
                    CloudSyncTurnResult.ConflictDeferred(version, conflictRemoteFloorMs)
                }
            }

            SyncSaveResult.Failed -> CloudSyncTurnResult.Failed
        }
    }
}
