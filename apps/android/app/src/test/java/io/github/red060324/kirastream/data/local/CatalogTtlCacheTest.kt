package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.repository.PopularPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class CatalogTtlCacheTest {

    private fun sampleAnime(id: Long, title: String) = AnimeSummary(
        bgmId = id,
        title = title,
        titleCn = title,
        coverUrl = "https://lain.bgm.tv/pic/cover/l/00/00/${id}.jpg",
        airWeekday = 4,
        airDate = "2026-01-22",
        rating = 8.4,
        ratingCount = 1000,
    )

    @Test
    fun popularPageCacheRespectsTtlAndStaleFallback() {
        val dir = Files.createTempDirectory("kira_popular_cache").toFile()
        try {
            val cache = CatalogTtlCache(dir)
            val page = PopularPage(
                items = listOf(sampleAnime(604826, "超辉夜姬！")),
                hasMore = true,
            )
            cache.putPopularPage("recent", "百合", page)

            val fresh = cache.getPopularPage("recent", "百合", maxAgeMs = CatalogTtlCache.POPULAR_TTL_MS)
            assertNotNull(fresh)
            assertEquals(1, fresh!!.items.size)
            assertEquals(true, fresh.hasMore)

            val expired = cache.getPopularPage("recent", "百合", maxAgeMs = -1L, allowStale = false)
            assertNull(expired)

            val stale = cache.getPopularPage("recent", "百合", maxAgeMs = -1L, allowStale = true)
            assertNotNull(stale)
            assertEquals(604826L, stale!!.items.first().bgmId)
            cache.prune(System.currentTimeMillis() + 86_400_001L)
            assertNull(cache.getPopularPage("recent", "百合", allowStale = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun seasonCalendarCacheRespectsTtlAndStaleFallback() {
        val dir = Files.createTempDirectory("kira_season_cache").toFile()
        try {
            val cache = CatalogTtlCache(dir)
            val days = listOf(
                CalendarDay(
                    weekday = 4,
                    weekdayCn = "星期四",
                    items = listOf(sampleAnime(604826, "超辉夜姬！")),
                ),
            )
            cache.putSeasonCalendar(2026, 1, days)

            val fresh = cache.getSeasonCalendar(2026, 1, maxAgeMs = CatalogTtlCache.SEASON_CALENDAR_TTL_MS)
            assertNotNull(fresh)
            assertEquals(1, fresh!!.size)

            val expired = cache.getSeasonCalendar(2026, 1, maxAgeMs = -1L, allowStale = false)
            assertNull(expired)

            val stale = cache.getSeasonCalendar(2026, 1, maxAgeMs = -1L, allowStale = true)
            assertNotNull(stale)
            assertEquals(604826L, stale!!.first().items.first().bgmId)
        } finally {
            dir.deleteRecursively()
        }
    }
}
