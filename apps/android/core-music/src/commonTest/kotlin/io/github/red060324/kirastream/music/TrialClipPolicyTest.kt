package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.music.provider.TrialClipPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrialClipPolicyTest {

    @Test
    fun v2a_trialClipPolicy_boundaryMatrix_exemptsLegitimateTracks_andFlagsSevereTruncation() {
        // Legitimate short tracks, unknown catalog/actual durations, normal version differences, and offline files are exempt
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 45_000L, actualDurationMs = 45_000L, isOffline = false))
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 0L, actualDurationMs = 60_000L, isOffline = false))
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 240_000L, actualDurationMs = 200_000L, isOffline = false))
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = 0L, isOffline = false))
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = -1L, isOffline = false))
        assertFalse(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = 50_000L, isOffline = true))

        // 30s / 60s VIP trial clips and severe <45% (>=60s missing) truncations are flagged
        assertTrue(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = 30_000L, isOffline = false))
        assertTrue(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = 60_000L, isOffline = false))
        assertTrue(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 120_000L, actualDurationMs = 60_000L, isOffline = false))
        assertTrue(TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs = 300_000L, actualDurationMs = 120_000L, isOffline = false))
    }

    @Test
    fun v2a_expectedDurationMs_prefersPositiveEffectiveTrack_andFallsBackToOrigin() {
        assertEquals(313_000L, TrialClipPolicy.expectedDurationMs(originDurationMs = 313_000L, effectiveDurationMs = 0L))
        assertEquals(298_000L, TrialClipPolicy.expectedDurationMs(originDurationMs = 313_000L, effectiveDurationMs = 298_000L))
        assertEquals(0L, TrialClipPolicy.expectedDurationMs(originDurationMs = -10L, effectiveDurationMs = 0L))
    }
}
