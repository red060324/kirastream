package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import org.junit.Assert.assertEquals
import org.junit.Test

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
        assertEquals("8.8", CatalogFormatters.formatRating(8.76))
        assertEquals("N/A", CatalogFormatters.formatRating(0.0))
        assertEquals("12", CatalogFormatters.formatEpisodeNumber(12.0))
        assertEquals("12.5", CatalogFormatters.formatEpisodeNumber(12.5))
    }
}
