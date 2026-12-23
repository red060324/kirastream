package io.github.red060324.kirastream.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.coroutines.CancellationException

interface CatalogApi {
    suspend fun getCalendar(
        year: Int? = null,
        season: Int? = null,
    ): CalendarResponseDto

    suspend fun getPopular(
        sort: String = "heat",
        tag: String = "",
        limit: Int = 24,
        offset: Int = 0,
    ): PopularResponseDto

    suspend fun getAnimeDetail(bgmId: Long): AnimeDetailResponseDto

    suspend fun getAnimeRelations(bgmId: Long): RelationsResponseDto

    suspend fun getAnimeCharacters(bgmId: Long): CharactersResponseDto

    suspend fun searchAnimes(
        query: String,
        limit: Int = 20,
        tag: String = "",
    ): SearchResponseDto

    companion object {
        fun create(baseUrl: String, client: HttpClient = createSharedApiHttpClient()): CatalogApi {
            val normalizedBase = baseUrl.trimEnd('/')
            return KtorCatalogApi(normalizedBase, client)
        }
    }
}

internal class KtorCatalogApi(
    private val baseUrl: String,
    private val client: HttpClient,
) : CatalogApi {
    private suspend inline fun <reified T> timedGet(
        path: String,
        crossinline configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {},
    ): T {
        val start = LoadTimings.now()
        try {
            val resp = client.get("$baseUrl/$path") {
                timeout {
                    connectTimeoutMillis = 10_000L
                    socketTimeoutMillis = 10_000L
                    requestTimeoutMillis = 10_000L
                }
                configure()
            }
            val body = resp.decodeBodyOrThrow<T>()
            LoadTimings.add("目录 请求完成 ${LoadTimings.now() - start}ms")
            return body
        } catch (e: CancellationException) {
            LoadTimings.add("目录 已取消")
            throw e
        } catch (e: Throwable) {
            LoadTimings.add("目录 请求失败")
            throw e
        }
    }

    override suspend fun getCalendar(year: Int?, season: Int?): CalendarResponseDto =
        timedGet("api/v1/catalog/calendar") {
            if (year != null) parameter("year", year)
            if (season != null) parameter("season", season)
        }

    override suspend fun getPopular(
        sort: String,
        tag: String,
        limit: Int,
        offset: Int,
    ): PopularResponseDto = timedGet("api/v1/catalog/popular") {
        parameter("sort", sort)
        parameter("tag", tag)
        parameter("limit", limit)
        parameter("offset", offset)
    }

    override suspend fun getAnimeDetail(bgmId: Long): AnimeDetailResponseDto =
        timedGet("api/v1/catalog/animes/$bgmId")

    override suspend fun getAnimeRelations(bgmId: Long): RelationsResponseDto =
        timedGet("api/v1/catalog/animes/$bgmId/relations")

    override suspend fun getAnimeCharacters(bgmId: Long): CharactersResponseDto =
        timedGet("api/v1/catalog/animes/$bgmId/characters")

    override suspend fun searchAnimes(query: String, limit: Int, tag: String): SearchResponseDto =
        timedGet("api/v1/catalog/search") {
            if (query.isNotBlank()) parameter("q", query)
            if (tag.isNotBlank()) parameter("tag", tag)
            parameter("limit", limit)
        }
}
