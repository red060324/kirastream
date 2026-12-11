package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.remote.AnimeDetailResponseDto
import io.github.red060324.kirastream.data.remote.AnimeSummaryDto
import io.github.red060324.kirastream.data.remote.CalendarDayDto
import io.github.red060324.kirastream.data.remote.CalendarResponseDto
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.SearchResponseDto
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

private class FakeCatalogApi(
    private val throwNotFound: Boolean = false,
    private val throwNetwork: Boolean = false,
) : CatalogApi {
    override suspend fun getCalendar(): CalendarResponseDto {
        if (throwNetwork) throw IOException("timeout")
        return CalendarResponseDto(
            days = listOf(
                CalendarDayDto(
                    weekday = 1,
                    weekdayCn = "星期一",
                    items = listOf(AnimeSummaryDto(bgmId = 100L, title = "Demo", titleCn = "演示番", rating = 8.9)),
                ),
            ),
        )
    }

    override suspend fun getAnimeDetail(bgmId: Long): AnimeDetailResponseDto {
        if (throwNotFound) {
            throw HttpException(Response.error<Any>(404, "{}".toResponseBody("application/json".toMediaType())))
        }
        return AnimeDetailResponseDto(
            anime = AnimeSummaryDto(bgmId = bgmId, title = "Demo", titleCn = "演示番"),
            summary = "简介",
            demoStreamUrl = "https://example.com/demo.mp4",
        )
    }

    override suspend fun searchAnimes(query: String, limit: Int): SearchResponseDto {
        return SearchResponseDto(
            query = query,
            items = listOf(AnimeSummaryDto(bgmId = 100L, title = query, titleCn = query)),
            total = 1,
        )
    }
}

class CatalogRepositoryTest {
    @Test
    fun searchAnimes_rejectsBlankQueryLocally() = runTest {
        val repo = CatalogRepositoryImpl(FakeCatalogApi())
        val result = repo.searchAnimes("   ")
        assertTrue(result is CatalogResult.Failure)
        assertTrue((result as CatalogResult.Failure).error is CatalogError.InvalidQuery)
    }

    @Test
    fun getAnimeDetail_normalizesHttp404ToNotFound() = runTest {
        val repo = CatalogRepositoryImpl(FakeCatalogApi(throwNotFound = true))
        val result = repo.getAnimeDetail(999L)
        assertTrue(result is CatalogResult.Failure)
        assertTrue((result as CatalogResult.Failure).error is CatalogError.NotFound)
    }

    @Test
    fun getCalendar_normalizesIOExceptionToNetworkUnavailable() = runTest {
        val repo = CatalogRepositoryImpl(FakeCatalogApi(throwNetwork = true))
        val result = repo.getCalendar()
        assertTrue(result is CatalogResult.Failure)
        assertTrue((result as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)
    }

    @Test
    fun getCalendar_mapsDtoToDomainSuccessfully() = runTest {
        val repo = CatalogRepositoryImpl(FakeCatalogApi())
        val result = repo.getCalendar()
        assertTrue(result is CatalogResult.Success)
        val days = (result as CatalogResult.Success).data
        assertEquals(1, days.size)
        assertEquals("演示番", days[0].items[0].displayTitle)
    }
}
