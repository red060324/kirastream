package io.github.red060324.kirastream.ui.music

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsScrubPolicyTest {

    @Test
    fun findCenteredLineIndex_picksClosestLineToViewportCenterIncludingFirstAndLast() {
        val spans = listOf(
            LyricItemSpan(index = 0, offset = 40, size = 60),   // center 70
            LyricItemSpan(index = 1, offset = 120, size = 60),  // center 150
            LyricItemSpan(index = 2, offset = 200, size = 60),  // center 230
        )
        // Viewport [0..300], center = 150 -> picks index 1
        assertEquals(1, LyricsScrubPolicy.findCenteredLineIndex(0, 300, spans, lineCount = 3))

        // First line scrolled to center: viewport [0..140], center = 70 -> picks index 0
        assertEquals(0, LyricsScrubPolicy.findCenteredLineIndex(0, 140, spans, lineCount = 3))

        // Last line scrolled to center: viewport [160..300], center = 230 -> picks index 2
        assertEquals(2, LyricsScrubPolicy.findCenteredLineIndex(160, 300, spans, lineCount = 3))
    }

    @Test
    fun findCenteredLineIndex_emptyOrOutOfRange_returnsMinusOne() {
        assertEquals(-1, LyricsScrubPolicy.findCenteredLineIndex(0, 300, emptyList(), lineCount = 5))
        assertEquals(-1, LyricsScrubPolicy.findCenteredLineIndex(0, 300, listOf(LyricItemSpan(0, 10, 40)), lineCount = 0))
        assertEquals(-1, LyricsScrubPolicy.findCenteredLineIndex(0, 300, listOf(LyricItemSpan(5, 10, 40)), lineCount = 3))
    }

    @Test
    fun initialLineIndex_andVerticalCenterPadding_clampSafely() {
        assertEquals(0, LyricsScrubPolicy.initialLineIndex(activeIndex = -1, lineCount = 20))
        assertEquals(18, LyricsScrubPolicy.initialLineIndex(activeIndex = 18, lineCount = 30))
        assertEquals(19, LyricsScrubPolicy.initialLineIndex(activeIndex = 99, lineCount = 20))
        assertEquals(0, LyricsScrubPolicy.initialLineIndex(activeIndex = 5, lineCount = 0))

        // 400dp viewport -> 400/2 - 28 = 172dp
        assertEquals(172f, LyricsScrubPolicy.verticalCenterPaddingDp(400f), 0.01f)
        // Tiny viewport clamps to minimum 48dp
        assertEquals(48f, LyricsScrubPolicy.verticalCenterPaddingDp(80f), 0.01f)
        assertEquals(48f, LyricsScrubPolicy.verticalCenterPaddingDp(0f), 0.01f)
    }

    @Test
    fun v9a_scrubStage_truthTable_separatesScrollingHairline_fromSettledPill() {
        // Not scrubbing -> always HIDDEN regardless of scroll state (programmatic auto-scroll never shows overlay)
        assertEquals(LyricScrubStage.HIDDEN, LyricsScrubPolicy.scrubStage(isScrubbing = false, isDragging = false, isScrollInProgress = false))
        assertEquals(LyricScrubStage.HIDDEN, LyricsScrubPolicy.scrubStage(isScrubbing = false, isDragging = false, isScrollInProgress = true))
        assertEquals(LyricScrubStage.HIDDEN, LyricsScrubPolicy.scrubStage(isScrubbing = false, isDragging = true, isScrollInProgress = true))

        // Scrubbing while dragging or flinging -> Stage 1 SCROLLING_HAIRLINE (no shaded pill)
        assertEquals(LyricScrubStage.SCROLLING_HAIRLINE, LyricsScrubPolicy.scrubStage(isScrubbing = true, isDragging = true, isScrollInProgress = true))
        assertEquals(LyricScrubStage.SCROLLING_HAIRLINE, LyricsScrubPolicy.scrubStage(isScrubbing = true, isDragging = true, isScrollInProgress = false))
        assertEquals(LyricScrubStage.SCROLLING_HAIRLINE, LyricsScrubPolicy.scrubStage(isScrubbing = true, isDragging = false, isScrollInProgress = true))

        // Scrubbing settled -> Stage 2 SETTLED_PILL
        assertEquals(LyricScrubStage.SETTLED_PILL, LyricsScrubPolicy.scrubStage(isScrubbing = true, isDragging = false, isScrollInProgress = false))
    }
}
