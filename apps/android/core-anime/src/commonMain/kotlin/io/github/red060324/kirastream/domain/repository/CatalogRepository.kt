package io.github.red060324.kirastream.domain.repository

import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.RelatedSubject

data class PopularPage(
    val items: List<AnimeSummary>,
    val hasMore: Boolean,
)

interface CatalogRepository {
    suspend fun previewPopular(sort: String, tag: String): PopularPage? = null
    suspend fun previewCalendar(year: Int?, season: Int?): List<CalendarDay>? = null
    suspend fun previewDetail(id: Long): AnimeDetail? = null
    suspend fun getCalendar(forceRefresh: Boolean = false): CatalogResult<List<CalendarDay>>
    suspend fun getSeasonCalendar(
        year: Int,
        season: Int,
        forceRefresh: Boolean = false,
    ): CatalogResult<List<CalendarDay>> = getCalendar(forceRefresh = forceRefresh)
    suspend fun getPopular(
        sort: String = "heat",
        tag: String = "",
        limit: Int = 24,
        offset: Int = 0,
        forceRefresh: Boolean = false,
    ): CatalogResult<PopularPage> = CatalogResult.Success(PopularPage(emptyList(), false))
    suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean = false): CatalogResult<AnimeDetail>
    suspend fun getAnimeRelations(
        bgmId: Long,
        forceRefresh: Boolean = false,
    ): CatalogResult<List<RelatedSubject>> = CatalogResult.Success(emptyList())
    suspend fun getAnimeCharacters(
        bgmId: Long,
        forceRefresh: Boolean = false,
    ): CatalogResult<List<AnimeCharacter>> = CatalogResult.Success(emptyList())
    suspend fun searchAnimes(
        query: String,
        limit: Int = 20,
        tag: String = "",
    ): CatalogResult<List<AnimeSummary>>
}
