package io.github.red060324.kirastream.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceOrderTest {
    @Test fun measuredThenUntimedThenPendingThenEmptyThenError() {
        assertEquals(listOf(0,1,2,3,4,5,6,7), listOf(
            sourceGroup(SourceSearchStatus.SUCCESS, 0),
            sourceGroup(SourceSearchStatus.SUCCESS, null),
            sourceGroup(SourceSearchStatus.CANDIDATE, 10),
            sourceGroup(SourceSearchStatus.CANDIDATE, null),
            sourceGroup(null, null),
            sourceGroup(SourceSearchStatus.CHALLENGE, null),
            sourceGroup(SourceSearchStatus.NO_RESULT, null),
            sourceGroup(SourceSearchStatus.ERROR, null)
        ))
    }
}
