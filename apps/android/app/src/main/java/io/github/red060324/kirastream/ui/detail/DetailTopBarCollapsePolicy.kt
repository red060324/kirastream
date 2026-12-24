package io.github.red060324.kirastream.ui.detail

enum class DetailTopBarMode {
    FULL_DETAIL,
    SEED_PREVIEW,
    FALLBACK_NO_INLINE_TITLE,
}

data class DetailTopBarVisualState(
    val backgroundAlpha: Float,
    val titleAlpha: Float,
) {
    val showTopBarTitle: Boolean
        get() = titleAlpha > TITLE_VISIBILITY_EPSILON

    companion object {
        internal const val TITLE_VISIBILITY_EPSILON = 0.01f
    }
}

/**
 * Pure Kazumi-style scroll collapse policy for the anime detail TopAppBar:
 * - Full detail at top (scrollPx == 0): fully transparent background (0f) & hidden title (0f) so
 *   only DetailHeader's large title is shown over KiraBackdropHeader without any duplicate title.
 * - While scrolling across the measured hero title block: smoothly blends containerColor into the
 *   pure page background color (no elevated grey slab), masking exiting header text behind the
 *   navigation icon; once the hero title clears most of its span, fades in the single-line title.
 * - Seed preview (inline seed.title visible): hides TopAppBar title to prevent duplication.
 * - Loading/error fallback without inline title: shows fallback title immediately on transparent bar.
 */
object DetailTopBarCollapsePolicy {
    private const val TITLE_FADE_START_FRACTION = 0.65f
    private const val MIN_SPAN_PX = 1

    fun modeFor(hasDetailData: Boolean, hasSeed: Boolean): DetailTopBarMode = when {
        hasDetailData -> DetailTopBarMode.FULL_DETAIL
        hasSeed -> DetailTopBarMode.SEED_PREVIEW
        else -> DetailTopBarMode.FALLBACK_NO_INLINE_TITLE
    }

    fun resolve(
        mode: DetailTopBarMode,
        scrollPx: Int,
        titleSpanPx: Int,
    ): DetailTopBarVisualState {
        return when (mode) {
            DetailTopBarMode.FALLBACK_NO_INLINE_TITLE -> DetailTopBarVisualState(
                backgroundAlpha = 0f,
                titleAlpha = 1f,
            )
            DetailTopBarMode.SEED_PREVIEW -> DetailTopBarVisualState(
                backgroundAlpha = 0f,
                titleAlpha = 0f,
            )
            DetailTopBarMode.FULL_DETAIL -> {
                val safeScroll = scrollPx.coerceAtLeast(0)
                val safeSpan = titleSpanPx.coerceAtLeast(MIN_SPAN_PX).toFloat()
                val backgroundAlpha = (safeScroll / safeSpan).coerceIn(0f, 1f)
                val fadeStartPx = safeSpan * TITLE_FADE_START_FRACTION
                val fadeRangePx = (safeSpan - fadeStartPx).coerceAtLeast(1f)
                val titleAlpha = ((safeScroll - fadeStartPx) / fadeRangePx).coerceIn(0f, 1f)
                DetailTopBarVisualState(
                    backgroundAlpha = backgroundAlpha,
                    titleAlpha = titleAlpha,
                )
            }
        }
    }
}
