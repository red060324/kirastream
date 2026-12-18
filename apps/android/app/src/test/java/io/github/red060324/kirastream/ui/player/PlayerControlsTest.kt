package io.github.red060324.kirastream.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerControlsTest {
    @Test
    fun unknownDurationDoesNotRenderNegativeTime() {
        assertEquals("00:00", playerClock(Long.MIN_VALUE))
    }

    @Test
    fun displaysHoursOnlyForLongVideos() {
        assertEquals("00:09", playerClock(9_999))
        assertEquals("59:59", playerClock(3_599_999))
        assertEquals("1:00:00", playerClock(3_600_000))
        assertEquals("2:05:03", playerClock(7_503_000))
    }
}
