package io.github.red060324.kirastream.core.domain.policy

import io.github.red060324.kirastream.core.domain.model.DownloadState

/**
 * Functional-core state transition policy for offline downloads.
 */
object DownloadStatePolicy {
    private val allowedTransitions: Map<DownloadState, Set<DownloadState>> = mapOf(
        DownloadState.QUEUED to setOf(
            DownloadState.RESOLVING,
            DownloadState.PAUSED,
            DownloadState.FAILED,
        ),
        DownloadState.RESOLVING to setOf(
            DownloadState.DOWNLOADING,
            DownloadState.QUEUED,
            DownloadState.PAUSED,
            DownloadState.FAILED,
        ),
        DownloadState.DOWNLOADING to setOf(
            DownloadState.PAUSED,
            DownloadState.COMPLETED,
            DownloadState.FAILED,
        ),
        DownloadState.PAUSED to setOf(
            DownloadState.QUEUED,
            DownloadState.RESOLVING,
            DownloadState.DOWNLOADING,
            DownloadState.FAILED,
        ),
        DownloadState.FAILED to setOf(
            DownloadState.QUEUED,
        ),
        DownloadState.COMPLETED to emptySet(),
    )

    fun canTransition(from: DownloadState, to: DownloadState): Boolean {
        if (from == to) return false
        return to in (allowedTransitions[from] ?: emptySet())
    }

    fun requireTransition(from: DownloadState, to: DownloadState) {
        require(canTransition(from, to)) {
            "Illegal download state transition: $from -> $to"
        }
    }

    fun isActiveOrFinishedForDedup(state: DownloadState): Boolean = when (state) {
        DownloadState.QUEUED,
        DownloadState.RESOLVING,
        DownloadState.DOWNLOADING,
        DownloadState.COMPLETED,
        -> true
        DownloadState.PAUSED,
        DownloadState.FAILED,
        -> false
    }
}
