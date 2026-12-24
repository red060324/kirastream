package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.model.RelatedSubjectKind
import io.github.red060324.kirastream.domain.repository.PopularPage
import okio.FileSystem
import okio.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogTtlCacheTest {

    private fun tempDir(prefix: String): Path {
        val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "${prefix}_${randomUuid()}"
        FileSystem.SYSTEM.createDirectories(dir)
        return dir
    }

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
        val dir = tempDir("kira_popular_cache")
        try {
            val cache = CatalogTtlCache(dir)
            val page = PopularPage(
                items = listOf(sampleAnime(604826, "超辉夜姬！")),
                hasMore = true,
            )
            cache.putPopularPage("recent", "百合", page)
            // Consecutive second overwrite exercises atomicMove overwrite path
            cache.putPopularPage("recent", "百合", page)

            assertEquals(2L * 3600L * 1000L, CatalogTtlCache.POPULAR_TTL_MS)
            val fresh = cache.getPopularPage("recent", "百合", maxAgeMs = CatalogTtlCache.POPULAR_TTL_MS)
            assertNotNull(fresh)
            assertEquals(1, fresh.items.size)
            assertEquals(true, fresh.hasMore)

            val expired = cache.getPopularPage("recent", "百合", maxAgeMs = -1L, allowStale = false)
            assertNull(expired)

            val stale = cache.getPopularPage("recent", "百合", maxAgeMs = -1L, allowStale = true)
            assertNotNull(stale)
            assertEquals(604826L, stale.items.first().bgmId)
            cache.prune(currentTimeMillis() + 86_400_001L)
            assertNull(cache.getPopularPage("recent", "百合", allowStale = true))
        } finally {
            FileSystem.SYSTEM.deleteRecursively(dir)
        }
    }

    @Test
    fun seasonCalendarCacheRespectsTtlAndStaleFallback() {
        val dir = tempDir("kira_season_cache")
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
            assertEquals(1, fresh.size)

            val expired = cache.getSeasonCalendar(2026, 1, maxAgeMs = -1L, allowStale = false)
            assertNull(expired)

            val stale = cache.getSeasonCalendar(2026, 1, maxAgeMs = -1L, allowStale = true)
            assertNotNull(stale)
            assertEquals(604826L, stale.first().items.first().bgmId)
        } finally {
            FileSystem.SYSTEM.deleteRecursively(dir)
        }
    }

    @Test
    fun loadsV1514GoldenCacheFilesAndNormalizesWsrvCoverUrls() {
        val dir = tempDir("kira_golden_cache")
        try {
            val cacheRoot = dir / "kirastream_catalog_ttl"
            FileSystem.SYSTEM.createDirectories(cacheRoot)
            val now = currentTimeMillis()

            // Exact v1.5.14 encoded filename for ("recent", "百合")
            val popularGolden = cacheRoot / "popular_726563656e745fe799bee59088.json"
            FileSystem.SYSTEM.write(popularGolden) {
                writeUtf8(
                    """
                    {
                      "savedAtMs": $now,
                      "hasMore": true,
                      "items": [
                        {
                          "bgmId": 604826,
                          "title": "超辉夜姬！",
                          "titleCn": "超辉夜姬！",
                          "coverUrl": "https://wsrv.nl/?url=https%3A%2F%2Flain.bgm.tv%2Fpic%2Fcover%2Fl%2F00%2F00%2F604826.jpg",
                          "airWeekday": 4,
                          "airDate": "2026-01-22",
                          "rating": 8.4,
                          "ratingCount": 1000
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            }

            // Exact v1.5.14 detail cache filename
            val detailGolden = cacheRoot / "detail_400602.json"
            FileSystem.SYSTEM.write(detailGolden) {
                writeUtf8(
                    """
                    {
                      "savedAtMs": $now,
                      "anime": {
                        "bgmId": 400602,
                        "title": "Frieren",
                        "titleCn": "葬送的芙莉莲",
                        "coverUrl": "http://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg",
                        "airWeekday": 5,
                        "airDate": "2023-09-29",
                        "rating": 8.6,
                        "ratingCount": 25000
                      },
                      "summary": "旅途",
                      "tags": ["奇幻"],
                      "aliases": ["芙莉莲"],
                      "episodes": []
                    }
                    """.trimIndent(),
                )
            }

            val cache = CatalogTtlCache(cacheRoot)
            val pop = cache.getPopularPage("recent", "百合")
            assertNotNull(pop)
            assertEquals(1, pop.items.size)
            assertEquals("https://proxy.redverse.top/img/pic/cover/l/00/00/604826.jpg", pop.items.first().coverUrl)

            val detail = cache.getDetail(400602L)
            assertNotNull(detail)
            assertEquals("葬送的芙莉莲", detail.anime.titleCn)
            assertEquals(0, detail.anime.rank)
            assertEquals("https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg", detail.anime.coverUrl)

            // Verify CoverUrlNormalizer directly on wsrv.nl encoded URL and plain lain.bgm.tv
            assertEquals(
                "https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg",
                CoverUrlNormalizer.normalize("https://wsrv.nl/?url=https%3A%2F%2Flain.bgm.tv%2Fpic%2Fcover%2Fl%2F13%2Fc5%2F400602.jpg"),
            )
            assertTrue(CoverUrlNormalizer.normalize("https://example.org/a.jpg") == "https://example.org/a.jpg")
        } finally {
            FileSystem.SYSTEM.deleteRecursively(dir)
        }
    }

    @Test
    fun relationsAndCharactersCacheRespectsSevenDayRetentionAndClear() {
        val dir = tempDir("kira_rel_char_cache")
        try {
            val cache = CatalogTtlCache(dir)
            val now = currentTimeMillis()
            val rels = listOf(
                RelatedSubject(
                    bgmId = 2001L,
                    kind = RelatedSubjectKind.MUSIC,
                    relation = "原声集",
                    title = "OST",
                    titleCn = "原声集",
                    coverUrl = "https://lain.bgm.tv/pic/ost.jpg",
                ),
            )
            val chars = listOf(
                AnimeCharacter(
                    id = 7L,
                    name = "芙莉莲",
                    relation = "主角",
                    avatarUrl = "https://lain.bgm.tv/pic/c.jpg",
                    cvName = "种崎敦美",
                ),
            )

            cache.putRelations(400602L, rels, nowMs = now)
            cache.putCharacters(400602L, chars, nowMs = now)

            // Survives 2-day prune (7-day retention)
            cache.prune(now + 2L * 86_400_000L)
            val hitRels = cache.getRelations(400602L, nowMs = now + 2L * 86_400_000L)
            val hitChars = cache.getCharacters(400602L, nowMs = now + 2L * 86_400_000L)
            assertNotNull(hitRels)
            assertNotNull(hitChars)
            assertEquals("https://proxy.redverse.top/img/pic/ost.jpg", hitRels.first().coverUrl)
            assertEquals("种崎敦美", hitChars.first().cvName)

            // Expires after 7 days
            assertNull(cache.getRelations(400602L, nowMs = now + 8L * 86_400_000L, allowStale = false))
            assertNull(cache.getCharacters(400602L, nowMs = now + 8L * 86_400_000L, allowStale = true))

            cache.clear()
            assertNull(cache.getRelations(400602L, nowMs = now))
            assertNull(cache.getCharacters(400602L, nowMs = now))
        } finally {
            FileSystem.SYSTEM.deleteRecursively(dir)
        }
    }
}
