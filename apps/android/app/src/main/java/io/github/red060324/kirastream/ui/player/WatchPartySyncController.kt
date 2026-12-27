package io.github.red060324.kirastream.ui.player

import kotlin.math.abs

/**
 * Pure state machine governing Watch Party playback synchronization:
 * 1. Suppresses local echo broadcasts while a remote seek is still buffering (until STATE_READY + settle window,
 *    with an 8s safety timeout so slow/broken streams never lock out user controls).
 * 2. Distinguishes explicit user playback intent (play/pause/replay/seek) from transient buffering,
 *    programmatic media switches, background pause, and screen exit.
 * 3. Tracks the room's reference clock and detects large playback drift (> 2.5s) on periodic 20s checks
 *    without using aggressive playback-rate pitching.
 */
class WatchPartySyncController(
    private val defaultSuppressWindowMs: Long = 900L,
    private val readySettleWindowMs: Long = 400L,
    private val maxAwaitingSeekReadyMs: Long = 8_000L,
    private val driftThresholdMs: Long = 2_500L,
) {
    private var hasReference: Boolean = false
    private var refPositionMs: Long = 0L
    private var refWallClockMs: Long = 0L
    private var refIsPlaying: Boolean = false

    private var suppressUntilMs: Long = 0L
    private var awaitingRemoteSeekReady: Boolean = false
    private var awaitingSeekDeadlineMs: Long = 0L
    private var exiting: Boolean = false
    private var programmaticDepth: Int = 0

    fun onRemoteSyncApplied(
        nowMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
        didSeek: Boolean,
        suppressWindowMs: Long = defaultSuppressWindowMs,
    ) {
        hasReference = true
        refPositionMs = positionMs.coerceAtLeast(0L)
        refWallClockMs = nowMs
        refIsPlaying = isPlaying
        suppressUntilMs = maxOf(suppressUntilMs, nowMs + suppressWindowMs)
        if (didSeek) {
            awaitingRemoteSeekReady = true
            awaitingSeekDeadlineMs = nowMs + maxAwaitingSeekReadyMs
        }
    }

    fun onLocalPauseForBackground(nowMs: Long, suppressWindowMs: Long = 1_000L) {
        suppressUntilMs = maxOf(suppressUntilMs, nowMs + suppressWindowMs)
    }

    fun onLocalExit() {
        exiting = true
    }

    fun <T> runProgrammatic(block: () -> T): T {
        programmaticDepth++
        return try {
            block()
        } finally {
            programmaticDepth = (programmaticDepth - 1).coerceAtLeast(0)
        }
    }

    fun onLocalUserEvent(nowMs: Long, isPlaying: Boolean, positionMs: Long) {
        hasReference = true
        refPositionMs = positionMs.coerceAtLeast(0L)
        refWallClockMs = nowMs
        refIsPlaying = isPlaying
    }

    fun onLocalPlayWhenReadyChanged(
        nowMs: Long,
        playWhenReady: Boolean,
        reasonIsUserRequest: Boolean,
        positionMs: Long,
    ): String? {
        if (!reasonIsUserRequest || !shouldBroadcastLocalEvent(nowMs)) return null
        onLocalUserEvent(nowMs, playWhenReady, positionMs)
        return if (playWhenReady) "play" else "pause"
    }

    fun onLocalReplayFromEnded(
        nowMs: Long,
        positionMs: Long = 0L,
    ): String? {
        if (!shouldBroadcastLocalEvent(nowMs)) return null
        onLocalUserEvent(nowMs, true, positionMs)
        return "play"
    }

    fun onLocalSeek(
        nowMs: Long,
        wantsPlay: Boolean,
        targetMs: Long,
    ): String? {
        if (!shouldBroadcastLocalEvent(nowMs)) return null
        onLocalUserEvent(nowMs, wantsPlay, targetMs)
        return "seek"
    }

    fun onPlaybackReady(nowMs: Long) {
        if (awaitingRemoteSeekReady) {
            awaitingRemoteSeekReady = false
            awaitingSeekDeadlineMs = 0L
            suppressUntilMs = maxOf(suppressUntilMs, nowMs + readySettleWindowMs)
        }
    }

    fun shouldBroadcastLocalEvent(nowMs: Long): Boolean {
        if (exiting || programmaticDepth > 0) return false
        if (awaitingRemoteSeekReady) {
            if (nowMs <= awaitingSeekDeadlineMs) {
                return false
            }
            // Safety self-heal if stream hung in buffering past deadline
            awaitingRemoteSeekReady = false
            awaitingSeekDeadlineMs = 0L
        }
        return nowMs >= suppressUntilMs
    }

    /**
     * Evaluates whether local playback has drifted beyond [driftThresholdMs] from the room's reference clock.
     * Returns the target position in milliseconds if calibration is needed, or null if within tolerance / skipped.
     */
    fun evaluateDrift(
        nowMs: Long,
        localPositionMs: Long,
        localIsPlaying: Boolean,
        localIsBuffering: Boolean,
    ): Long? {
        if (!hasReference || !refIsPlaying || !localIsPlaying || localIsBuffering) return null
        if (awaitingRemoteSeekReady && nowMs <= awaitingSeekDeadlineMs) return null
        if (nowMs < suppressUntilMs) return null

        val elapsedMs = (nowMs - refWallClockMs).coerceAtLeast(0L)
        val expectedPosMs = refPositionMs + elapsedMs
        return if (abs(localPositionMs - expectedPosMs) > driftThresholdMs) {
            expectedPosMs
        } else {
            null
        }
    }

    fun reset() {
        hasReference = false
        refPositionMs = 0L
        refWallClockMs = 0L
        refIsPlaying = false
        suppressUntilMs = 0L
        awaitingRemoteSeekReady = false
        awaitingSeekDeadlineMs = 0L
        exiting = false
        programmaticDepth = 0
    }
}
