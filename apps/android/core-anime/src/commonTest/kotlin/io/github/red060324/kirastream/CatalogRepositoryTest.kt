package io.github.red060324.kirastream

import io.github.red060324.kirastream.core.RemoteHttpException
import io.github.red060324.kirastream.data.remote.AiApi
import io.github.red060324.kirastream.data.remote.AnimeCharacterDto
import io.github.red060324.kirastream.data.remote.AnimeDetailResponseDto
import io.github.red060324.kirastream.data.remote.AnimeSummaryDto
import io.github.red060324.kirastream.data.remote.CalendarDayDto
import io.github.red060324.kirastream.data.remote.CalendarResponseDto
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.CharactersResponseDto
import io.github.red060324.kirastream.data.remote.DanmakuApi
import io.github.red060324.kirastream.data.remote.LoadTimings
import io.github.red060324.kirastream.data.remote.PopularResponseDto
import io.github.red060324.kirastream.data.remote.RelatedSubjectDto
import io.github.red060324.kirastream.data.remote.RelationsResponseDto
import io.github.red060324.kirastream.data.remote.SearchResponseDto
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.repository.AiRepositoryImpl
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.data.repository.DanmakuRepositoryImpl
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.RelatedSubjectKind
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeCatalogApi(
    private val throwNotFound: Boolean = false,
    private val throwNetwork: Boolean = false,
) : CatalogApi {
    override suspend fun getCalendar(year: Int?, season: Int?): CalendarResponseDto {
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

    override suspend fun getPopular(sort: String, tag: String, limit: Int, offset: Int): PopularResponseDto {
        if (throwNetwork) throw IOException("timeout")
        return PopularResponseDto(
            sort = sort,
            tag = tag,
            items = listOf(AnimeSummaryDto(bgmId = 328609L, title = "Bocchi", titleCn = "孤独摇滚！", rating = 8.4, ratingCount = 41976)),
            limit = limit,
            offset = offset,
            hasMore = true,
        )
    }

    override suspend fun getAnimeDetail(bgmId: Long): AnimeDetailResponseDto {
        if (throwNotFound) {
            throw RemoteHttpException(statusCode = 404, message = "HTTP 404")
        }
        return AnimeDetailResponseDto(
            anime = AnimeSummaryDto(bgmId = bgmId, title = "Demo", titleCn = "演示番"),
            summary = "简介",
            demoStreamUrl = "https://example.com/demo.mp4",
        )
    }

    override suspend fun getAnimeRelations(bgmId: Long): RelationsResponseDto =
        RelationsResponseDto(
            bgmId = bgmId,
            items = listOf(RelatedSubjectDto(bgmId = 200L, kind = "music", relation = "原声集", title = "OST")),
        )

    override suspend fun getAnimeCharacters(bgmId: Long): CharactersResponseDto =
        CharactersResponseDto(
            bgmId = bgmId,
            items = listOf(AnimeCharacterDto(id = 1L, name = "芙莉莲", relation = "主角", cvName = "种崎敦美")),
        )

    override suspend fun searchAnimes(query: String, limit: Int, tag: String): SearchResponseDto {
        return SearchResponseDto(
            query = query,
            tag = tag,
            items = listOf(AnimeSummaryDto(bgmId = 100L, title = query, titleCn = query.ifBlank { tag }, rank = 12)),
            total = 1,
        )
    }
}

class CatalogRepositoryTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun mockClient(
        handler: suspend MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ): HttpClient = HttpClient(MockEngine) {
        install(HttpTimeout)
        engine {
            addHandler { request -> handler(request) }
        }
    }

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

    @Test
    fun getPopular_and_getSeasonCalendar_mapSuccessfully() = runTest {
        val repo = CatalogRepositoryImpl(FakeCatalogApi())
        val pop = repo.getPopular(sort = "heat", tag = "日常", limit = 24, offset = 0)
        assertTrue(pop is CatalogResult.Success)
        val page = (pop as CatalogResult.Success).data
        assertTrue(page.hasMore)
        assertEquals("孤独摇滚！", page.items[0].displayTitle)

        val season = repo.getSeasonCalendar(year = 2026, season = 3)
        assertTrue(season is CatalogResult.Success)
        assertEquals(1, (season as CatalogResult.Success).data.size)
    }

    @Test
    fun ktorCatalogApi_verifiesPathsNullableParamsErrorNormalizationCancellationAndLoadTimings() = runTest {
        val seenUrls = mutableListOf<String>()
        var mode = "ok"
        val client = mockClient { req ->
            seenUrls += req.url.toString()
            when (mode) {
                "400" -> respond("{}", HttpStatusCode.BadRequest, jsonHeaders)
                "404" -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                "500" -> respond("{}", HttpStatusCode.InternalServerError, jsonHeaders)
                "io" -> throw IOException("network down")
                "cancel" -> throw CancellationException("cancelled")
                else -> when {
                    req.url.encodedPath.endsWith("/api/v1/catalog/calendar") ->
                        respond("""{"days":[{"weekday":1,"weekdayCn":"星期一","items":[{"bgmId":1,"title":"A","titleCn":"甲"}]}]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath.endsWith("/api/v1/catalog/popular") ->
                        respond("""{"sort":"heat","tag":"日常","items":[{"bgmId":2,"title":"B","titleCn":"乙"}],"limit":24,"offset":0,"hasMore":false}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath.endsWith("/api/v1/catalog/animes/42") ->
                        respond("""{"anime":{"bgmId":42,"title":"D","titleCn":"丁","rank":15},"summary":"s"}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath.endsWith("/api/v1/catalog/animes/42/relations") ->
                        respond("""{"bgmId":42,"items":[{"bgmId":99,"kind":"anime","relation":"续集","title":"S2","titleCn":"第二季"},{"bgmId":100,"kind":"music","relation":"原声集","title":"OST","titleCn":"原声带"},{"bgmId":101,"kind":"other","relation":"杂项","title":"Skip"}]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath.endsWith("/api/v1/catalog/animes/42/characters") ->
                        respond("""{"bgmId":42,"items":[{"id":7,"name":"芙莉莲","relation":"主角","avatarUrl":"https://lain.bgm.tv/pic/c.jpg","cvName":"种崎敦美"}]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath.endsWith("/api/v1/catalog/search") ->
                        respond("""{"query":"frieren","tag":"科幻","items":[{"bgmId":42,"title":"Frieren","titleCn":"芙莉莲","rank":3}],"total":1}""", HttpStatusCode.OK, jsonHeaders)
                    else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
        }
        val repo = CatalogRepositoryImpl(CatalogApi.create("https://api.example.com/", client))

        val cal = repo.getCalendar()
        assertTrue(cal is CatalogResult.Success)
        assertFalse(seenUrls.last().contains("year="))
        assertFalse(seenUrls.last().contains("season="))
        assertFalse(seenUrls.last().contains("null"))
        assertTrue(LoadTimings.lines.value.any { it.contains("目录") && it.contains("请求完成") })

        val season = repo.getSeasonCalendar(2026, 4)
        assertTrue(season is CatalogResult.Success)
        assertTrue(seenUrls.last().contains("year=2026") && seenUrls.last().contains("season=4"))

        assertTrue(repo.getPopular("heat", "日常", 24, 0) is CatalogResult.Success)
        val det = repo.getAnimeDetail(42L)
        assertTrue(det is CatalogResult.Success && det.data.anime.rank == 15)
        val rels = repo.getAnimeRelations(42L)
        assertTrue(rels is CatalogResult.Success)
        assertEquals(2, (rels as CatalogResult.Success).data.size)
        assertEquals(RelatedSubjectKind.ANIME, rels.data[0].kind)
        assertEquals(RelatedSubjectKind.MUSIC, rels.data[1].kind)
        val chars = repo.getAnimeCharacters(42L)
        assertTrue(chars is CatalogResult.Success && chars.data.first().cvName == "种崎敦美")
        val tagRes = repo.searchAnimes(query = "", limit = 20, tag = "科幻")
        assertTrue(tagRes is CatalogResult.Success && tagRes.data.first().rank == 3)
        assertTrue(seenUrls.last().contains("tag="))
        assertFalse(seenUrls.last().contains("q="))
        assertTrue(repo.searchAnimes("frieren", 20) is CatalogResult.Success)

        mode = "400"
        assertTrue((repo.getAnimeDetail(42L) as CatalogResult.Failure).error is CatalogError.InvalidQuery)
        assertTrue(LoadTimings.lines.value.any { it.contains("目录") && it.contains("请求失败") })

        mode = "404"
        assertTrue((repo.getAnimeDetail(42L) as CatalogResult.Failure).error is CatalogError.NotFound)

        mode = "500"
        assertTrue((repo.getAnimeDetail(42L) as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        mode = "io"
        assertTrue((repo.getAnimeDetail(42L) as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        mode = "cancel"
        assertFailsWith<CancellationException> { repo.getCalendar() }
        assertTrue(LoadTimings.lines.value.any { it.contains("目录") && it.contains("已取消") })
        client.close()
    }

    @Test
    fun ktorDanmakuSyncAndAiApis_verifyMethodsHeadersNullableParamsDeviceNameErrorsAndCancellation() = runTest {
        var mode = "ok"
        var lastMethod: HttpMethod? = null
        var lastContentType: ContentType? = null
        var lastBody: String = ""
        var lastUrl: String = ""

        val client = mockClient { req ->
            lastMethod = req.method
            lastContentType = req.body.contentType
            lastBody = (req.body as? TextContent)?.text.orEmpty()
            lastUrl = req.url.toString()
            when (mode) {
                "400" -> respond("{}", HttpStatusCode.BadRequest, jsonHeaders)
                "404" -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                "500" -> respond("{}", HttpStatusCode.InternalServerError, jsonHeaders)
                "io" -> throw IOException("offline")
                "cancel" -> throw CancellationException("cancelled")
                else -> when {
                    req.url.encodedPath == "/api/v1/danmaku/7" && req.method == HttpMethod.Get ->
                        respond("""{"episodeId":7,"bucket":0,"items":[]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/danmaku/7" && req.method == HttpMethod.Post ->
                        respond("""{"id":9,"episodeId":7,"senderName":"u","content":"hi","timeMs":1500,"mode":1,"color":"#FFFFFF"}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/danmaku/7/heatmap" ->
                        respond("""{"episodeId":7,"bucketSec":10,"totalCount":1,"buckets":[]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/danmaku-sources/search" ->
                        respond("""{"query":"k","items":[]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/sync/progress/7" ->
                        respond("""{"profileId":"p1","episodeId":7,"positionMs":1200,"durationMs":2400,"deviceName":"Pixel","version":2}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/sync/history" ->
                        respond("""{"profileId":"p1","items":[]}""", HttpStatusCode.OK, jsonHeaders)
                    req.url.encodedPath == "/api/v1/ai/recommend" ->
                        respond("""{"query":"治愈","mode":"hybrid","items":[]}""", HttpStatusCode.OK, jsonHeaders)
                    else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
        }

        val dmRepo = DanmakuRepositoryImpl(DanmakuApi.create("https://api.example.com/", client))
        val syncRepo = SyncRepositoryImpl(SyncApi.create("https://api.example.com/", client), deviceName = "KiraDesktop")
        val aiRepo = AiRepositoryImpl(AiApi.create("https://api.example.com/", client))

        // Danmaku GET (null dandanEpisodeId omitted, never "null")
        assertTrue(dmRepo.getBucket(7L, 0, null) is CatalogResult.Success)
        assertFalse(lastUrl.contains("dandanEpisodeId"))
        assertFalse(lastUrl.contains("null"))

        // Danmaku POST JSON
        assertTrue(dmRepo.sendDanmaku(7L, 1500L, "hi", DanmakuMode.SCROLL, "#FFFFFF", "u") is CatalogResult.Success)
        assertEquals(HttpMethod.Post, lastMethod)
        assertEquals(ContentType.Application.Json, lastContentType)
        assertTrue(lastBody.contains("\"content\":\"hi\""))

        // Sync PUT JSON with injected deviceName
        val up = syncRepo.saveProgress(7L, 1200L, 2400L, 1L, profileId = "p1")
        assertEquals("Pixel", up?.deviceName)
        assertEquals(HttpMethod.Put, lastMethod)
        assertEquals(ContentType.Application.Json, lastContentType)
        assertTrue(lastBody.contains("\"deviceName\":\"KiraDesktop\""))

        // AI POST JSON
        assertTrue(aiRepo.recommend("治愈", 5) is CatalogResult.Success)
        assertEquals(HttpMethod.Post, lastMethod)
        assertEquals(ContentType.Application.Json, lastContentType)

        // Error normalization across all 3 repositories
        mode = "400"
        assertTrue((dmRepo.getHeatmap(7L, 100) as CatalogResult.Failure).error is CatalogError.InvalidQuery)
        assertEquals(emptyList(), syncRepo.getHistory("p1"))
        assertTrue((aiRepo.recommend("治愈") as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        mode = "404"
        assertTrue((dmRepo.getAllEpisodeDanmakus(7L) as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)
        assertEquals(null, syncRepo.getProgress(7L, "p1"))
        assertTrue((aiRepo.recommend("治愈") as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        mode = "500"
        assertTrue((dmRepo.searchExternalAnimes("k") as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)
        assertEquals(emptyList(), syncRepo.getHistory("p1"))
        assertTrue((aiRepo.recommend("治愈") as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        mode = "io"
        assertTrue((dmRepo.getBucket(7L, 0) as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)
        assertEquals(null, syncRepo.getProgress(7L, "p1"))
        assertTrue((aiRepo.recommend("治愈") as CatalogResult.Failure).error is CatalogError.NetworkUnavailable)

        // CancellationException must never be swallowed
        mode = "cancel"
        assertFailsWith<CancellationException> { dmRepo.getBucket(7L, 0) }
        assertFailsWith<CancellationException> { syncRepo.getProgress(7L, "p1") }
        assertFailsWith<CancellationException> { aiRepo.recommend("治愈") }
        client.close()
    }
}
