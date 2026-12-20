package io.github.red060324.kirastream.ui.player

import org.junit.Assert.*
import org.junit.Test

class SpeedPickerTest {
    @Test fun directChoiceOrDismiss() {
        assertEquals(listOf(0.75f, 1f, 1.25f, 1.5f, 2f), PLAYER_SPEEDS)
        for (current in PLAYER_SPEEDS) {
            assertNull(selectedSpeed(current, null))
            assertNull(selectedSpeed(current, current))
            for (other in PLAYER_SPEEDS - current) assertEquals(other, selectedSpeed(current, other))
        }
    }
}
