package io.github.red060324.kirastream.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailTopBarCollapsePolicyTest {

    @Test
    fun fullDetail_atTop_isFullyTransparentAndHidesTopBarTitle() {
        val state = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarCollapsePolicy.modeFor(hasDetailData = true, hasSeed = false),
            scrollPx = 0,
            titleSpanPx = 120,
        )
        assertEquals(0f, state.backgroundAlpha, 0.0001f)
        assertEquals(0f, state.titleAlpha, 0.0001f)
        assertFalse(state.showTopBarTitle)
    }

    @Test
    fun fullDetail_afterScrollingPastTitleSpan_blendsBackgroundAndShowsTitle_andRevertsAtTop() {
        val collapsed = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 120,
            titleSpanPx = 120,
        )
        assertEquals(1f, collapsed.backgroundAlpha, 0.0001f)
        assertEquals(1f, collapsed.titleAlpha, 0.0001f)
        assertTrue(collapsed.showTopBarTitle)

        val deep = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 420,
            titleSpanPx = 120,
        )
        assertEquals(1f, deep.backgroundAlpha, 0.0001f)
        assertEquals(1f, deep.titleAlpha, 0.0001f)

        val reverted = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 0,
            titleSpanPx = 120,
        )
        assertEquals(0f, reverted.backgroundAlpha, 0.0001f)
        assertEquals(0f, reverted.titleAlpha, 0.0001f)
        assertFalse(reverted.showTopBarTitle)
    }

    @Test
    fun fullDetail_measuredTitleHeightAdaptsForTwoLineLargeFont() {
        // V-3.a: Same scrollPx = 80 behaves differently for single-line (72px) vs large two-line (180px).
        val singleLineAt80 = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 80,
            titleSpanPx = 72,
        )
        assertTrue(singleLineAt80.titleAlpha > 0f)
        assertEquals(1f, singleLineAt80.titleAlpha, 0.0001f)
        assertTrue(singleLineAt80.showTopBarTitle)

        val largeTwoLineAt80 = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 80,
            titleSpanPx = 180,
        )
        assertEquals(0f, largeTwoLineAt80.titleAlpha, 0.0001f)
        assertFalse(largeTwoLineAt80.showTopBarTitle)

        // V-3.b: Once scrolled past full measured two-line span (180px), both reach 1f cleanly.
        val largeTwoLineAt180 = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = 180,
            titleSpanPx = 180,
        )
        assertEquals(1f, largeTwoLineAt180.titleAlpha, 0.0001f)
        assertEquals(1f, largeTwoLineAt180.backgroundAlpha, 0.0001f)
        assertTrue(largeTwoLineAt180.showTopBarTitle)
    }

    @Test
    fun nonDetailModes_seedPreviewHidesTitle_andFallbackShowsTitle() {
        val seedMode = DetailTopBarCollapsePolicy.modeFor(hasDetailData = false, hasSeed = true)
        assertEquals(DetailTopBarMode.SEED_PREVIEW, seedMode)
        val seedState = DetailTopBarCollapsePolicy.resolve(seedMode, scrollPx = 0, titleSpanPx = 120)
        assertEquals(0f, seedState.backgroundAlpha, 0.0001f)
        assertEquals(0f, seedState.titleAlpha, 0.0001f)
        assertFalse(seedState.showTopBarTitle)

        val fallbackMode = DetailTopBarCollapsePolicy.modeFor(hasDetailData = false, hasSeed = false)
        assertEquals(DetailTopBarMode.FALLBACK_NO_INLINE_TITLE, fallbackMode)
        val fallbackState = DetailTopBarCollapsePolicy.resolve(fallbackMode, scrollPx = 0, titleSpanPx = 120)
        assertEquals(0f, fallbackState.backgroundAlpha, 0.0001f)
        assertEquals(1f, fallbackState.titleAlpha, 0.0001f)
        assertTrue(fallbackState.showTopBarTitle)
    }

    @Test
    fun negativeScrollOrZeroSpan_neverProducesNaNOrOutOfBounds() {
        val state = DetailTopBarCollapsePolicy.resolve(
            mode = DetailTopBarMode.FULL_DETAIL,
            scrollPx = -10,
            titleSpanPx = 0,
        )
        assertEquals(0f, state.backgroundAlpha, 0.0001f)
        assertEquals(0f, state.titleAlpha, 0.0001f)
        assertFalse(state.showTopBarTitle)
    }
}
