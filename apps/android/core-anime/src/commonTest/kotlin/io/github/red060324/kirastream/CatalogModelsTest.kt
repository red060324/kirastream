package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogModelsTest {
    @Test
    fun pickDayItems_sortsDescendingByRating() {
        val days = listOf(
            CalendarDay(
                weekday = 5,
                weekdayCn = "星期五",
                items = listOf(
                    AnimeSummary(1L, "A", "A", "", 5, "", 7.4, 100),
                    AnimeSummary(2L, "B", "B", "", 5, "", 9.2, 5000),
                ),
            ),
        )
        val sorted = CatalogFormatters.pickDayItems(days, 5)
        assertEquals(listOf(2L, 1L), sorted.map { it.bgmId })
        assertEquals(emptyList<AnimeSummary>(), CatalogFormatters.pickDayItems(days, 1))
    }

    @Test
    fun formatters_handleEdgeValues() {
        assertEquals("8.0", CatalogFormatters.formatRating(8.0))
        assertEquals("8.0", CatalogFormatters.formatRating(7.96))
        assertEquals("8.8", CatalogFormatters.formatRating(8.75))
        assertEquals("8.8", CatalogFormatters.formatRating(8.76))
        assertEquals("9.0", CatalogFormatters.formatRating(8.95))
        assertEquals("10.0", CatalogFormatters.formatRating(9.99))
        assertEquals("N/A", CatalogFormatters.formatRating(0.0))
        assertEquals("N/A", CatalogFormatters.formatRating(-1.0))
        assertEquals("N/A", CatalogFormatters.formatRating(Double.NaN))
        assertEquals("12", CatalogFormatters.formatEpisodeNumber(12.0))
        assertEquals("12.5", CatalogFormatters.formatEpisodeNumber(12.5))
    }
}
