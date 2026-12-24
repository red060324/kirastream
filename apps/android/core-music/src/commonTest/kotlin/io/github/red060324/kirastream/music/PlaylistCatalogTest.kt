package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.music.catalog.*
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlaylistCatalogTest {
    private fun song(id: Int) = """{"id":$id,"name":"Song $id"}"""

    @Test
    fun orderedBatchesFailureRetryAndSampling() = runTest {
        val ids = ((1..237).toList() + 1).joinToString { """{"id":$it}""" }
        val initial = (1..10).joinToString { song(it) }
        var fail = true
        var restricted = false
        val batches = mutableListOf<Int>()
        val client = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("/song/detail")) {
                val batch = req.url.parameters["ids"]!!.trim('[', ']').split(',').map(String::toInt)
                batches += batch.size
                if (fail && 111 in batch) return@MockEngine respond("fail", HttpStatusCode.BadGateway)
                val songs = batch.reversed().filterNot { restricted && it == 12 }.joinToString { song(it) }
                respond("""{"songs":[$songs]}""")
            } else {
                respond("""{"playlist":{"trackCount":237,"trackIds":[$ids],"tracks":[$initial]}}""")
            }
        })
        try {
            val service = MusicCatalogService(listOf(WyCatalogPlatform(client)))
            suspend fun load() = service.fetchExternalPlaylist(MusicPlatform.WY, "7")
            val partial = load()
            assertEquals(110, partial.tracks.size)
            assertEquals(PlaylistCompleteness.INCOMPLETE, partial.completeness)
            assertFailsWith<IllegalStateException> { partial.requireComplete() }
            fail = false
            batches.clear()
            assertEquals((1..237).map { it.toString() }, load().requireComplete().tracks.map { it.key.trackId })
            assertEquals(listOf(100, 100, 27), batches)
            batches.clear()
            assertEquals(2, service.fetchChartTracks(MusicPlatform.WY, "7", 2).size)
            assertEquals(1, service.fetchPlaylistSample(MusicPlatform.WY, "7", 1).size)
            assertTrue(batches.isEmpty())
            restricted = true
            val denied = load()
            assertEquals(PlaylistCompleteness.RESTRICTED, denied.completeness)
            assertFailsWith<IllegalStateException> { denied.requireComplete() }
        } finally {
            client.close()
        }
    }

    @Test
    fun countRequiresConsistentPaginationAndExplicitArrays() = runTest {
        var body = ""
        val client = HttpClient(MockEngine { respond(body) })
        try {
            val wy = WyCatalogPlatform(client)
            for (invalid in listOf(
                """{"playlist":{"trackCount":1,"tracks":[${song(1)}],"more":true}}""",
                """{"more":true,"playlist":{"trackCount":1,"tracks":[${song(1)}]}}""",
                """{"playlist":{"trackCount":0,"tracks":[],"more":true}}""",
                """{"playlist":{"trackCount":0}}""",
                """{"playlist":{"trackCount":0,"tracks":null}}""",
                """{"playlist":{"trackCount":0,"tracks":[],"trackIds":{}}}""",
            )) {
                body = invalid
                assertEquals(PlaylistCompleteness.INCOMPLETE, wy.fetchPlaylistDetail("7").completeness, body)
            }
            body = """{"playlist":{"trackCount":0,"tracks":[],"more":false}}"""
            assertTrue(wy.fetchPlaylistDetail("7").requireComplete().tracks.isEmpty())
        } finally {
            client.close()
        }
    }

    @Test
    fun repeatedPageStopsAndCannotReplaceSnapshot() = runTest {
        var count = 0
        val client = HttpClient(MockEngine {
            count++
            respond("""{"playlist":{"trackCount":2,"tracks":[${song(1)}],"more":true}}""")
        })
        try {
            val result = WyCatalogPlatform(client).fetchPlaylistDetail("7")
            assertFailsWith<IllegalStateException> { result.requireComplete() }
            assertEquals(2, count)
        } finally {
            client.close()
        }
    }

    @Test
    fun allPlatformsReplaceRefreshDistinguishMissingAndEmpty() = runTest {
        var body = ""
        val client = HttpClient(MockEngine { respond(body) })
        try {
            val service = MusicCatalogService(listOf(
                WyCatalogPlatform(client), TxCatalogPlatform(client), KgCatalogPlatform(client),
                KwCatalogPlatform(client), MgCatalogPlatform(client),
            ))
            for (platform in MusicPlatform.entries) {
                suspend fun fetch() = service.fetchDiscoverPlaylists(platform)
                fun payload(items: String) = when (platform) {
                    MusicPlatform.WY -> """{"playlists":[$items]}"""
                    MusicPlatform.TX -> """{"playlist":{"data":{"v_playlist":[$items]}}}"""
                    MusicPlatform.KG -> """{"plist":{"list":{"info":[$items]}}}"""
                    MusicPlatform.KW -> """{"data":{"data":[$items]}}"""
                    MusicPlatform.MG -> """{"data":{"contents":[$items]}}"""
                }
                for (revision in 1..2) {
                    val id = "${platform.code}$revision"
                    val card = """{"id":"$id","tid":"$id","specialid":"$id","resType":"2021","resId":"$id",
                        "name":"$id","title":"$id","specialname":"$id","img":"//$id","imgurl":"//$id",
                        "coverImgUrl":"//$id","cover_url_medium":"//$id"}"""
                    body = payload("$card,$card")
                    val result = fetch().single()
                    assertEquals(id, result.id)
                    assertEquals(platform.code, result.sourceCode)
                    assertEquals(id, result.name)
                    assertEquals("https://$id", result.coverUrl)
                }
                body = "{}"
                assertFailsWith<MusicDomainException> { fetch() }
                body = payload("")
                assertTrue(fetch().isEmpty())
            }
        } finally {
            client.close()
        }
    }
}
