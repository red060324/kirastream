package io.github.red060324.kirastream.ui.music

import kotlin.math.abs

internal data class LyricItemSpan(
    val index: Int,
    val offset: Int,
    val size: Int,
)

/**
 * Pure geometry and state helpers for NetEase-style centered lyrics scrubbing.
 */
internal object LyricsScrubPolicy {
    const val SCRUB_AUTO_DISMISS_MS: Long = 3_000L
    private const val HALF_LINE_ESTIMATE_DP: Float = 28f
    private const val MIN_VERTICAL_PADDING_DP: Float = 48f

    fun verticalCenterPaddingDp(viewportHeightDp: Float): Float {
        if (viewportHeightDp <= 0f) return MIN_VERTICAL_PADDING_DP
        return (viewportHeightDp / 2f - HALF_LINE_ESTIMATE_DP).coerceAtLeast(MIN_VERTICAL_PADDING_DP)
    }

    fun initialLineIndex(activeIndex: Int, lineCount: Int): Int {
        if (lineCount <= 0) return 0
        return activeIndex.coerceIn(0, lineCount - 1)
    }

    fun findCenteredLineIndex(
        viewportStartOffset: Int,
        viewportEndOffset: Int,
        visibleItems: List<LyricItemSpan>,
        lineCount: Int,
    ): Int {
        if (lineCount <= 0 || visibleItems.isEmpty()) return -1
        val viewportCenter = (viewportStartOffset + viewportEndOffset) / 2f
        var bestIndex = -1
        var bestDistance = Float.MAX_VALUE
        for (item in visibleItems) {
            if (item.index !in 0 until lineCount) continue
            val itemCenter = item.offset + item.size / 2f
            val distance = abs(itemCenter - viewportCenter)
            if (distance < bestDistance || (distance == bestDistance && (bestIndex < 0 || item.index < bestIndex))) {
                bestDistance = distance
                bestIndex = item.index
            }
        }
        return bestIndex
    }
}
