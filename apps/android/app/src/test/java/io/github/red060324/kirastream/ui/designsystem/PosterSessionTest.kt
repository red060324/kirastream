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

    @Test fun eachNavigationKeepsItsOwnSeedBeforeEitherScreenComposes() {
        val session = PosterSession()
        val first = PosterSeed(1L, "one", "image1", 0.0, "first")
        val second = PosterSeed(2L, "two", "image2", 0.0, "second")
        session.last = first
        val firstEntry = session.take(first.id)
        session.last = second
        val secondEntry = session.take(second.id)
        assertEquals(second, secondEntry)
        assertEquals(first, firstEntry)
        assertNull(session.take(second.id))
    }
}
