package io.github.red060324.kirastream.domain.repository

import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogResult

data class PopularPage(
    val items: List<AnimeSummary>,
    val hasMore: Boolean,
)

interface CatalogRepository {
    suspend fun getCalendar(forceRefresh: Boolean = false): CatalogResult<List<CalendarDay>>
    suspend fun getSeasonCalendar(year: Int, season: Int): CatalogResult<List<CalendarDay>> =
        getCalendar(forceRefresh = false)
    suspend fun getPopular(
        sort: String = "heat",
        tag: String = "",
        limit: Int = 24,
        offset: Int = 0,
    ): CatalogResult<PopularPage> = CatalogResult.Success(PopularPage(emptyList(), false))
    suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean = false): CatalogResult<AnimeDetail>
    suspend fun searchAnimes(query: String, limit: Int = 20): CatalogResult<List<AnimeSummary>>
}
