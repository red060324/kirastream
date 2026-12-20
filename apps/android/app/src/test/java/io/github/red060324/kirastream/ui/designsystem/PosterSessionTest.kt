package io.github.red060324.kirastream.ui.designsystem

import org.junit.Assert.*
import org.junit.Test

class PosterSessionTest {
    @Test fun keysDistinguishDifferentEntriesForTheSameAnime() {
        val first = posterKey(11, "calendar-card")
        assertNotEquals(first, posterKey(11, "popular-card"))
        assertNotEquals(first, posterKey(12, "calendar-card"))
        assertEquals(first, posterKey(11, "calendar-card"))
    }

    @Test fun onlyTheClickedCardCanSupplyTheNextDetail() {
        val session = PosterSession()
        val clicked = PosterSeed(11L, "sample", "image", 0.0, "second")
        assertNull(session.take(11L))
        session.last = clicked
        assertSame(clicked, session.take(11L))
        assertNull(session.take(11L))
        session.last = clicked
        assertNull(session.take(12L))
        assertNull(session.take(11L))
    }
}
