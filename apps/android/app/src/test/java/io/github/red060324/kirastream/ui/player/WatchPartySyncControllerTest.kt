package io.github.red060324.kirastream.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPartySyncControllerTest {

    @Test
    fun remoteSeekSuppressesBroadcastUntilReadyPlusSettleWindow() {
        val controller = WatchPartySyncController()

        controller.onRemoteSyncApplied(
            nowMs = 1_000L,
            isPlaying = true,
            positionMs = 60_000L,
            didSeek = true,
        )

        // Still buffering past old 1200ms timer -> must still suppress echo
        assertFalse(controller.shouldBroadcastLocalEvent(3_500L))

        // Player finishes buffering (STATE_READY) at 3500ms -> 400ms settle window
        controller.onPlaybackReady(3_500L)
        assertFalse(controller.shouldBroadcastLocalEvent(3_800L))

        // After settle window -> user actions broadcast normally
        assertTrue(controller.shouldBroadcastLocalEvent(4_000L))
    }

    @Test
    fun remoteSeekSelfHealsAfterSafetyDeadline() {
        val controller = WatchPartySyncController()

        controller.onRemoteSyncApplied(
            nowMs = 1_000L,
            isPlaying = true,
            positionMs = 60_000L,
            didSeek = true,
        )

        assertFalse(controller.shouldBroadcastLocalEvent(8_500L))
        // Past 8_000ms deadline (1_000 + 8_001 = 9_001) -> self-heals
        assertTrue(controller.shouldBroadcastLocalEvent(9_001L))
    }

    @Test
    fun driftEvaluationRespectsThresholdAndBufferingAndPauseStates() {
        val controller = WatchPartySyncController()
        controller.onRemoteSyncApplied(
            nowMs = 0L,
            isPlaying = true,
            positionMs = 10_000L,
            didSeek = false,
        )

        // At t=20_000ms, expected position = 30_000ms
        // 2_000ms drift <= 2_500ms threshold -> no calibration
        assertNull(
            controller.evaluateDrift(
                nowMs = 20_000L,
                localPositionMs = 28_000L,
                localIsPlaying = true,
                localIsBuffering = false,
            ),
        )

        // 4_000ms drift > 2_500ms threshold -> calibrate to 30_000ms
        assertEquals(
            30_000L,
            controller.evaluateDrift(
                nowMs = 20_000L,
                localPositionMs = 26_000L,
                localIsPlaying = true,
                localIsBuffering = false,
            ),
        )

        // Buffering -> skip calibration
        assertNull(
            controller.evaluateDrift(
                nowMs = 20_000L,
                localPositionMs = 20_000L,
                localIsPlaying = true,
                localIsBuffering = true,
            ),
        )

        // Room paused -> skip calibration
        controller.onRemoteSyncApplied(
            nowMs = 21_000L,
            isPlaying = false,
            positionMs = 31_000L,
            didSeek = false,
        )
        assertNull(
            controller.evaluateDrift(
                nowMs = 45_000L,
                localPositionMs = 20_000L,
                localIsPlaying = true,
                localIsBuffering = false,
            ),
        )

        // Reset clears reference clock
        controller.reset()
        assertNull(
            controller.evaluateDrift(
                nowMs = 60_000L,
                localPositionMs = 0L,
                localIsPlaying = true,
                localIsBuffering = false,
            ),
        )
    }
}
