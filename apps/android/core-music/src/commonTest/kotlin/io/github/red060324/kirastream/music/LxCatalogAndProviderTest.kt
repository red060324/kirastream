package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.KgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.KwCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptImportKind
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.LxUrlNormalizer
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxHeaderParser
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.MusicSourceCatalogParser
import io.github.red060324.kirastream.music.provider.MusicSourceInstallStatus
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import io.github.red060324.kirastream.music.provider.Sha256
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class LxCatalogAndProviderTest {

    // ---- V-3.a & V-4.a: CatalogJsonSupport UA dedup, MG/KG/KW fixes & cancellation/degradation ----

    @Test
    fun catalogJsonSupport_customUserAgentDeduplicated_forBothGetAndPost(): Unit = runBlocking {
        val capturedGetUas = mutableListOf<List<String>>()
        val capturedPostUas = mutableListOf<List<String>>()
        val engine = MockEngine { req ->
            val uas = req.headers.getAll(HttpHeaders.UserAgent).orEmpty()
            if (req.method.value == "GET") capturedGetUas += uas else capturedPostUas += uas
            respond("""{"ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val client = HttpClient(engine)
        CatalogJsonSupport.getText(client, "https://example.com/g1", mapOf("user-agent" to "CustomMobile/1.0"))
        CatalogJsonSupport.getText(client, "https://example.com/g2", mapOf("User-Agent" to "   "))
        CatalogJsonSupport.postJsonObject(client, "https://example.com/p1", """{}""", mapOf("USER-AGENT" to "CustomPost/2.0"))
        CatalogJsonSupport.postJsonObject(client, "https://example.com/p2", """{}""")

        assertEquals(listOf("CustomMobile/1.0"), capturedGetUas[0])
        assertEquals(1, capturedGetUas[1].size)
        assertTrue(capturedGetUas[1].single().contains("Mozilla/5.0"))
        assertEquals(listOf("CustomPost/2.0"), capturedPostUas[0])
        assertEquals(1, capturedPostUas[1].size)
        assertTrue(capturedPostUas[1].single().contains("Mozilla/5.0"))
    }

    @Test
    fun mgCatalogPlatform_discoverDedup_twoPagePlaylist64_degradation_andLyricsFallback(): Unit = runBlocking {
        var pageReqCount = 0
        val page1Songs = (1..50).joinToString(",") { i ->
            """{"copyrightId":"CP_$i","songName":"Song $i","singerList":[{"name":"Singer $i"}],"album":"Alb $i","img1":"","img2":"//cdn.migu.cn/p$i.jpg","lrcUrl":"//cdn.migu.cn/l$i.lrc","length":"03:20"}"""
        }
        val page2Songs = (51..64).joinToString(",") { i ->
            """{"copyrightId":"CP_$i","songName":"Song $i","singers":[{"name":"Singer $i"}],"album":"Alb $i","img1":"","img2":"","img3":"http://cdn.migu.cn/p$i.jpg","lyricUrl":"//cdn.migu.cn/l$i.lrc","duration":205}"""
        }
        val engine = MockEngine { req ->
            val u = req.url.toString()
            when {
                u.contains("playlist-square-recommend") -> respond(
                    """
                    {
                      "data": {
                        "contents": [
                          {
                            "contents": [
                              {"resType":"1000","resId":"ignore_me","txt":"Banner"},
                              {"resType":"2021","resId":"pl_1","txt":"ACG 精选","img":"//img.migu.cn/1.jpg","txt2":"desc1"},
                              {"resType":"2021","resId":"pl_1","txt":"ACG 重复","img":"//img.migu.cn/1b.jpg"},
                              {"resType":"2021","resId":"pl_2","txt":"摇滚精选","img":"http://img.migu.cn/2.jpg"}
                            ]
                          },
                          {"resType":"2021","resId":"pl_3","txt":"电音精选","img":"https://img.migu.cn/3.jpg"}
                        ]
                      }
                    }
                    """.trimIndent(),
                    HttpStatusCode.OK,
                )
                u.contains("resource/playlist/song/v2.0") && u.contains("playlistId=pl_64") -> {
                    pageReqCount++
                    val pageNo = req.url.parameters["pageNo"]?.toIntOrNull() ?: 1
                    val listJson = if (pageNo == 1) page1Songs else page2Songs
                    respond(
                        """{"data":{"totalCount":64,"songList":[$listJson]}}""",
                        HttpStatusCode.OK,
                    )
                }
                u.contains("resource/playlist/v2.0") && u.contains("playlistId=pl_64") -> respond(
                    """{"data":{"title":"咪咕热歌单","imgItem":{"img":"//img.migu.cn/cover.jpg"},"summary":"精选描述"}}""",
                    HttpStatusCode.OK,
                )
                u.contains("resource/playlist/song/v2.0") && u.contains("playlistId=pl_500") -> {
                    pageReqCount++
                    val pageNo = req.url.parameters["pageNo"]?.toIntOrNull() ?: 1
                    if (pageNo == 2) {
                        respond("server error", HttpStatusCode.InternalServerError)
                    } else {
                        respond("""{"data":{"totalCount":500,"songList":[$page1Songs]}}""", HttpStatusCode.OK)
                    }
                }
                u.contains("resource/playlist/v2.0") && u.contains("playlistId=pl_500") ->
                    respond("meta error", HttpStatusCode.InternalServerError)
                u.contains("resource/playlist/song/v2.0") && u.contains("playlistId=pl_cap") -> {
                    pageReqCount++
                    respond("""{"data":{"totalCount":500,"songList":[$page1Songs]}}""", HttpStatusCode.OK)
                }
                u.contains("resource/playlist/v2.0") && u.contains("playlistId=pl_cap") ->
                    respond("""{"data":{"title":"大歌单"}}""", HttpStatusCode.OK)
                u.contains("resourceinfo.do") -> respond(
                    """{"resource":[{"lrcUrl":"//cdn.migu.cn/fallback_lrc.lrc"}]}""",
                    HttpStatusCode.OK,
                )
                u.contains("cdn.migu.cn/fallback_lrc.lrc") -> respond(
                    "[00:01.00]咪咕歌词回退成功",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val mg = MgCatalogPlatform(HttpClient(engine))

        // Discover: filters non-2021, deduplicates pl_1, respects limit=2
        val discover2 = mg.fetchDiscoverPlaylists(limit = 2)
        assertEquals(listOf("pl_1", "pl_2"), discover2.map { it.id })
        assertEquals("https://img.migu.cn/1.jpg", discover2[0].coverUrl)
        assertEquals("https://img.migu.cn/2.jpg", discover2[1].coverUrl)

        // Two-page 64-track playlist with meta & normalized URLs
        pageReqCount = 0
        val detail64 = mg.fetchPlaylistDetail("pl_64")
        assertEquals(2, pageReqCount)
        assertEquals("咪咕热歌单", detail64.name)
        assertEquals("https://img.migu.cn/cover.jpg", detail64.coverUrl)
        assertEquals(64, detail64.tracks.size)
        assertEquals("Singer 1", detail64.tracks[0].artist)
        assertEquals("https://cdn.migu.cn/p1.jpg", detail64.tracks[0].coverUrl)
        assertEquals("https://cdn.migu.cn/l1.lrc", detail64.tracks[0].extra["lyricUrl"])
        assertEquals("https://cdn.migu.cn/p64.jpg", detail64.tracks[63].coverUrl)

        // Cap at max 2 pages / <= 100 tracks for totalCount=500
        pageReqCount = 0
        val detailCap = mg.fetchPlaylistDetail("pl_cap")
        assertEquals(2, pageReqCount)
        assertTrue(detailCap.tracks.size <= 100)

        // Graceful degradation when meta and page 2 return 500
        pageReqCount = 0
        val detailDeg = mg.fetchPlaylistDetail("pl_500")
        assertEquals(2, pageReqCount)
        assertEquals(50, detailDeg.tracks.size)

        // Lyrics fallback via resourceinfo.do -> protocol-relative lrcUrl
        val trackWithoutLrc = AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "mg", "CP_99"),
            title = "NoLrc",
            artist = "A",
            extra = mapOf("copyrightId" to "CP_99"),
        )
        val lrc = mg.fetchLyrics(trackWithoutLrc)
        assertNotNull(lrc)
        assertEquals("咪咕歌词回退成功", lrc.lines.single().text)
    }

    @Test
    fun kgCatalogPlatform_trailingSlash_mobileUa_unionCover_andMultiQualityHashes(): Unit = runBlocking {
        var playlistUrl = ""
        var playlistUas = emptyList<String>()
        val engine = MockEngine { req ->
            val u = req.url.toString()
            when {
                u.contains("m.kugou.com/plist/list/") -> {
                    playlistUrl = u
                    playlistUas = req.headers.getAll(HttpHeaders.UserAgent).orEmpty()
                    respond(
                        """
                        {
                          "info":{"list":{"specialname":"酷狗热歌","imgurl":"https://img.kg.com/{size}/cover.jpg","intro":"介绍"}},
                          "list":{"list":{"info":[
                            {"hash":"H128","filename":"周杰伦 - 晴天","duration":269,"trans_param":{"union_cover":"http://img.kg.com/{size}/song.jpg"}}
                          ]}}
                        }
                        """.trimIndent(),
                        HttpStatusCode.OK,
                    )
                }
                u.contains("songsearch.kugou.com") -> respond(
                    """
                    {
                      "data":{"lists":[
                        {
                          "FileHash":"HASH128",
                          "HQFileHash":"HASH320",
                          "SQFileHash":"00000000000000000000000000000000",
                          "ResFileHash":"HASH24BIT",
                          "SongName":"Test",
                          "SingerName":"Singer",
                          "AlbumName":"Alb",
                          "AlbumID":"77",
                          "Duration":210
                        }
                      ]}
                    }
                    """.trimIndent(),
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val kg = KgCatalogPlatform(HttpClient(engine))
        val detail = kg.fetchPlaylistDetail("9988")
        assertTrue(playlistUrl.endsWith("/9988/?json=true"), "Expected trailing slash before ?json=true, got $playlistUrl")
        assertEquals(1, playlistUas.size)
        assertTrue(playlistUas.single().contains("Mobile"))
        assertEquals("https://img.kg.com/400/cover.jpg", detail.coverUrl)
        assertEquals("https://img.kg.com/400/song.jpg", detail.tracks.single().coverUrl)

        val searchTrack = kg.searchTracks("Test").single()
        assertEquals("HASH128", searchTrack.extra["hash"])
        assertEquals("HASH320", searchTrack.extra["hqHash"])
        assertNull(searchTrack.extra["sqHash"], "All-zero placeholder hash must be dropped")
        assertEquals("HASH24BIT", searchTrack.extra["resHash"])
    }

    @Test
    fun kwCatalogPlatform_primaryHit_fallbackOnEmptyAnd500_andRethrowsCancellation(): Unit = runBlocking {
        val engine = MockEngine { req ->
            val u = req.url.toString()
            when {
                u.contains("openapi/v1/www/lyric/getlyric") && u.contains("musicId=hit1") -> respond(
                    """{"data":{"lrclist":[{"time":"1.50","lineLyric":"酷我主接口命中"}]}}""",
                    HttpStatusCode.OK,
                )
                u.contains("openapi/v1/www/lyric/getlyric") && u.contains("musicId=empty1") -> respond(
                    """{"data":{"lrclist":[]}}""",
                    HttpStatusCode.OK,
                )
                u.contains("openapi/v1/www/lyric/getlyric") && u.contains("musicId=err500") -> respond(
                    "blocked",
                    HttpStatusCode.InternalServerError,
                )
                u.contains("openapi/v1/www/lyric/getlyric") && u.contains("musicId=cancel1") -> {
                    delay(5_000L)
                    respond("""{"data":{"lrclist":[]}}""", HttpStatusCode.OK)
                }
                u.contains("m.kuwo.cn/newh5/singles/songinfoandlrc") -> respond(
                    """{"data":{"lrclist":[{"time":"2.00","lineLyric":"酷我旧接口回退"}]}}""",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val kw = KwCatalogPlatform(HttpClient(engine))
        fun t(id: String) = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "kw", id), "T", "A", extra = mapOf("songmid" to id))

        assertEquals("酷我主接口命中", kw.fetchLyrics(t("hit1"))?.lines?.single()?.text)
        assertEquals("酷我旧接口回退", kw.fetchLyrics(t("empty1"))?.lines?.single()?.text)
        assertEquals("酷我旧接口回退", kw.fetchLyrics(t("err500"))?.lines?.single()?.text)

        // Cancellation must propagate instead of being swallowed into fallback
        val job = async { kw.fetchLyrics(t("cancel1")) }
        delay(30L)
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
    }

    // ---- V-7.a, V-8.a, V-9.a: URL normalization, dedup, in-place update, concurrent delete & corrupted JSON ----

    @Test
    fun urlNormalizer_andProviderLifecycle_dedup_inPlaceUpdate_concurrentDelete_andCorruptJson(): Unit = runBlocking {
        // URL normalization rules
        assertEquals(
            "https://raw.githubusercontent.com/u/r/main/s.js?token=SECRET",
            LxUrlNormalizer.normalizeScriptHttpsUrl("https://GITHUB.COM/u/r/blob/main/s.js?token=SECRET#L10"),
        )
        assertEquals(
            "raw.githubusercontent.com/u/r/main/s.js",
            LxUrlNormalizer.formatDisplaySource("https://user:pass@raw.githubusercontent.com/u/r/main/s.js?token=SECRET#L10"),
        )
        assertFailsWith<MusicDomainException> {
            LxUrlNormalizer.normalizeScriptHttpsUrl("http://github.com/u/r/blob/main/s.js")
        }
        assertFailsWith<MusicDomainException> {
            LxUrlNormalizer.normalizeScriptHttpsUrl("file:///tmp/s.js")
        }

        val kv = SimpleKvStore()
        // Corrupted JSON degrades safely
        kv.putString("music_script_meta_json", "{bad")
        val prefs = MusicPreferences(kv)
        assertTrue(prefs.getAllScriptMeta().isEmpty())

        val store = InMemoryLxScriptStore()
        val sandbox = RecordingFakeSandbox()
        val updateGate = CompletableDeferred<Unit>()
        val updateEntered = CompletableDeferred<Unit>()
        var failSourceA = false
        var versionA = "1.0.0"

        val engine = MockEngine { req ->
            val u = req.url.toString()
            when {
                u.contains("/a.js") -> {
                    if (failSourceA) {
                        respond("err", HttpStatusCode.InternalServerError)
                    } else {
                        respond("/*! @name 同名源\n * @version $versionA */", HttpStatusCode.OK)
                    }
                }
                u.contains("/b.js") -> respond("/*! @name 同名源\n * @version 1.0.0 */", HttpStatusCode.OK)
                u.contains("/unnamed1.js") -> respond("// no header 1", HttpStatusCode.OK)
                u.contains("/unnamed2.js") -> respond("// no header 2", HttpStatusCode.OK)
                u.contains("/slow_delete.js") -> {
                    updateEntered.complete(Unit)
                    updateGate.await()
                    respond("/*! @name SlowDel\n * @version 2.0.0 */", HttpStatusCode.OK)
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val provider = LxScriptProvider(
            scriptStore = store,
            sandboxProvider = { sandbox },
            preferences = prefs,
            importHttpClientProvider = { HttpClient(engine) },
        )

        // 1. Import via GitHub blob URL
        val recA = provider.importFromHttpsUrl("https://github.com/u/r/blob/main/a.js?token=SECRET#L10", activate = true)
        assertEquals(1, store.all().size)
        assertEquals(LxScriptImportKind.HTTPS_URL, prefs.getScriptMeta(recA.id)?.importKind)
        assertEquals("https://raw.githubusercontent.com/u/r/main/a.js?token=SECRET", prefs.getScriptMeta(recA.id)?.sourceUrl)

        // 2. Equivalent raw URL re-import hits same scriptId, evicts & clears circuit
        versionA = "1.1.0"
        val recA2 = provider.importFromHttpsUrl("https://raw.githubusercontent.com/u/r/main/a.js?token=SECRET", activate = true)
        assertEquals(recA.id, recA2.id)
        assertEquals("1.1.0", recA2.metadata.version)
        assertEquals(1, store.all().size)
        assertTrue(recA.id in sandbox.evictedIds)
        assertTrue(recA.id in sandbox.clearedCircuitIds)

        // 3. Different URL with same @name AND paste/file import never overwrite A
        val recB = provider.importFromHttpsUrl("https://raw.githubusercontent.com/u/r/main/b.js", activate = false)
        assertNotEquals(recA.id, recB.id)
        assertFalse(recB.isActive)
        val recPaste = provider.importFromText("/*! @name 同名源 */", activate = false, importKind = LxScriptImportKind.TEXT_PASTE)
        val recFile = provider.importFromText("/*! @name 同名源 */", activate = false, importKind = LxScriptImportKind.LOCAL_FILE)
        assertEquals(4, setOf(recA.id, recB.id, recPaste.id, recFile.id).size)
        assertEquals(LxScriptImportKind.TEXT_PASTE, prefs.getScriptMeta(recPaste.id)?.importKind)
        assertEquals(LxScriptImportKind.LOCAL_FILE, prefs.getScriptMeta(recFile.id)?.importKind)

        // Unnamed scripts from two distinct URLs do not collide
        val u1 = provider.importFromHttpsUrl("https://raw.githubusercontent.com/u/r/main/unnamed1.js", activate = false)
        val u2 = provider.importFromHttpsUrl("https://raw.githubusercontent.com/u/r/main/unnamed2.js", activate = false)
        assertNotEquals(u1.id, u2.id)

        // 4. In-place update on inactive B preserves isActive == false and does NOT touch active A
        sandbox.evictedIds.clear()
        sandbox.clearedCircuitIds.clear()
        val updatedB = provider.updateScriptInPlace(recB.id)
        assertNotNull(updatedB)
        assertFalse(updatedB.isActive)
        assertEquals(recA.id, store.getActiveScript()?.id)
        assertFalse(recA.id in sandbox.evictedIds)
        assertTrue(recB.id in sandbox.evictedIds)
        assertTrue(recB.id in sandbox.clearedCircuitIds)

        // 5. Failed in-place update keeps old version intact
        failSourceA = true
        assertFailsWith<MusicDomainException> { provider.updateScriptInPlace(recA.id) }
        assertEquals("1.1.0", store.getScriptById(recA.id)?.metadata?.version)
        failSourceA = false

        // 6. Concurrent delete during in-place update prevents zombie resurrection
        val slowRec = provider.importFromText("/*! @name SlowDel\n * @version 1.0.0 */", activate = false)
        prefs.putScriptMeta(
            LxScriptOriginMeta(
                scriptId = slowRec.id,
                importKind = LxScriptImportKind.HTTPS_URL,
                sourceUrl = "https://raw.githubusercontent.com/u/r/main/slow_delete.js",
                updatedAtEpochMs = 1L,
            ),
        )
        val updateJob = async { provider.updateScriptInPlace(slowRec.id) }
        updateEntered.await()
        provider.deleteScript(slowRec.id)
        updateGate.complete(Unit)
        assertNull(updateJob.await())
        assertNull(store.getScriptById(slowRec.id))
        assertNull(prefs.getScriptMeta(slowRec.id))
        assertTrue(slowRec.id in sandbox.evictedIds)
        assertTrue(slowRec.id in sandbox.clearedCircuitIds)
    }

    // ---- V-11.a & V-12.a: Recommended source repository parser, mirror fallback & SHA-256 enforcement ----

    @Test
    fun musicSourceCatalog_parse_statusMatch_mirrorFallback_andStrictSha256Security(): Unit = runBlocking {
        val repoUrl = RecommendedMusicSources.DEFAULT_REPO_URL
        val scriptBytes = "/*! @name RepoSource\n * @version 1.10.0 */\n// body".encodeToByteArray()
        val scriptShaUpper = Sha256.hex(scriptBytes).uppercase()

        val indexJson = """
            [
              {
                "id": "src_rel",
                "name": "RepoSource",
                "version": "1.10.0",
                "url": "sources/foo.js",
                "author": "Community",
                "description": "Relative source",
                "sha256": "$scriptShaUpper",
                "platforms": ["wy", "tx", "unknown"]
              },
              {
                "id": "src_mirror_prefixed",
                "name": "MirroredSource",
                "version": "2.0.0",
                "url": "https://gh-proxy.org/https://raw.githubusercontent.com/u/r/main/bar.js",
                "sha256": "$scriptShaUpper",
                "platforms": ["kw"]
              }
            ]
        """.trimIndent()

        val parsed = MusicSourceCatalogParser.parseIndex(indexJson, repoUrl)
        assertEquals(2, parsed.size)
        assertEquals(
            "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/sources/foo.js",
            parsed[0].url,
        )
        assertEquals(scriptShaUpper.lowercase(), parsed[0].sha256)
        assertEquals(listOf("wy", "tx"), parsed[0].platforms)
        assertEquals("https://raw.githubusercontent.com/u/r/main/bar.js", parsed[1].url)

        // Numeric version comparison: 1.10.0 > 1.2.0
        assertTrue(MusicSourceCatalogParser.compareVersions("v1.10.0", "1.2.0") > 0)
        assertEquals(0, MusicSourceCatalogParser.compareVersions("v2.0.0", "2.0.0"))

        // Strict normalized sourceUrl matching: pasted same-name stays ADD, older URL returns UPDATE
        val pastedSameName = LxScriptRecord("lx_paste", LxScriptMetadata("RepoSource", version = "1.2.0"), "//", isActive = true)
        val oldInstalled = LxScriptRecord("lx_old", LxScriptMetadata("RepoSource", version = "1.2.0"), "//", isActive = false)
        val metaMap = mapOf(
            "lx_paste" to LxScriptOriginMeta("lx_paste", LxScriptImportKind.TEXT_PASTE, null, 1L),
            "lx_old" to LxScriptOriginMeta("lx_old", LxScriptImportKind.HTTPS_URL, parsed[0].url, 1L),
        )
        assertEquals(
            MusicSourceInstallStatus.ADD,
            MusicSourceCatalogParser.computeStatus(parsed[0], listOf(pastedSameName), mapOf("lx_paste" to metaMap["lx_paste"]!!)),
        )
        assertEquals(
            MusicSourceInstallStatus.UPDATE,
            MusicSourceCatalogParser.computeStatus(parsed[0], listOf(pastedSameName, oldInstalled), metaMap),
        )

        // Invalid & malicious catalog entries rejected
        assertFailsWith<MusicDomainException> { MusicSourceCatalogParser.validateAndNormalizeRepoUrl("https://u:p@example.com/index.json") }
        assertFailsWith<MusicDomainException> { MusicSourceCatalogParser.validateAndNormalizeRepoUrl("http://example.com/index.json") }
        assertFailsWith<MusicDomainException> { MusicSourceCatalogParser.validateAndNormalizeRepoUrl("https://github.com/u/r") }
        val badIndexes = listOf(
            """[{"id":"a","name":"x","version":"1","url":"../escape.js"}]""",
            """[{"id":"a","name":"x","version":"1","url":"sources/%2e%2e/escape.js"}]""",
            """[{"id":"a","name":"x","version":"1","url":"//evil.com/x.js"}]""",
            """[{"id":"a","name":"x","version":"1","url":"/abs.js"}]""",
            """[{"id":"a","name":"x","version":"1","url":"http://evil.com/x.js"}]""",
            """[{"id":"a","name":"x","version":"1","url":"sources/a.js","sha256":"not_64_hex"}]""",
            """[{"id":"dup","name":"x","version":"1","url":"sources/a.js"},{"id":"DUP","name":"y","version":"1","url":"sources/b.js"}]""",
        )
        for (bad in badIndexes) {
            assertFailsWith<MusicDomainException>("Expected failure for: $bad") {
                MusicSourceCatalogParser.parseIndex(bad, repoUrl)
            }
        }

        // Provider mirror fallback (gh-proxy.org 502 -> ghfast.top 200) + repo UPDATE preserves inactive state
        val kv = SimpleKvStore()
        val prefs = MusicPreferences(kv)
        val store = InMemoryLxScriptStore()
        val sandbox = RecordingFakeSandbox()
        store.saveScript(pastedSameName, activate = true)
        store.saveScript(oldInstalled, activate = false)
        prefs.putScriptMeta(metaMap["lx_paste"]!!)
        prefs.putScriptMeta(metaMap["lx_old"]!!)

        val requestedUrls = mutableListOf<String>()
        var tamperPrimaryMirror = false
        val engine = MockEngine { req ->
            val u = req.url.toString()
            requestedUrls += u
            when {
                u.startsWith("https://gh-proxy.org/") -> {
                    if (tamperPrimaryMirror) {
                        respond("/*! @name TAMPERED */".encodeToByteArray(), HttpStatusCode.OK)
                    } else {
                        respond("bad gateway", HttpStatusCode.BadGateway)
                    }
                }
                u.startsWith("https://ghfast.top/") -> respond(scriptBytes, HttpStatusCode.OK)
                else -> respond(scriptBytes, HttpStatusCode.OK)
            }
        }
        val provider = LxScriptProvider(
            scriptStore = store,
            sandboxProvider = { sandbox },
            preferences = prefs,
            importHttpClientProvider = { HttpClient(engine) },
        )

        val updated = provider.installFromCatalogItem(parsed[0], repoUrl, useMirror = true, activateForNew = true)
        assertEquals(oldInstalled.id, updated.id)
        assertFalse(updated.isActive, "Repository UPDATE must strictly preserve inactive state")
        assertEquals(pastedSameName.id, store.getActiveScript()?.id)
        assertEquals(parsed[0].url, prefs.getScriptMeta(updated.id)?.sourceUrl, "Must persist raw URL without mirror prefix")
        assertTrue(requestedUrls.any { it.startsWith("https://gh-proxy.org/") })
        assertTrue(requestedUrls.any { it.startsWith("https://ghfast.top/") })

        // Security: mirror=true with missing sha256 -> SecurityViolation
        val noShaCustomItem = MusicSourceCatalogItem(
            id = "nosha",
            name = "NoSha",
            version = "1.0.0",
            url = "https://raw.githubusercontent.com/other/repo/main/s.js",
            sha256 = null,
        )
        val exMirrorNoSha = assertFailsWith<MusicDomainException> {
            provider.installFromCatalogItem(noShaCustomItem, "https://raw.githubusercontent.com/other/repo/main/index.json", useMirror = true)
        }
        assertTrue(exMirrorNoSha.error is MusicError.SecurityViolation)

        // Security: default repo with mirror=false and missing sha256 -> SecurityViolation
        val noShaDefaultItem = noShaCustomItem.copy(
            url = "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/nosha.js",
        )
        val exDefaultNoSha = assertFailsWith<MusicDomainException> {
            provider.installFromCatalogItem(noShaDefaultItem, repoUrl, useMirror = false)
        }
        assertTrue(exDefaultNoSha.error is MusicError.SecurityViolation)

        // Security: primary mirror returns 200 tampered bytes -> SecurityViolation IMMEDIATELY (NEVER falls back to ghfast.top!)
        requestedUrls.clear()
        tamperPrimaryMirror = true
        val exTamper = assertFailsWith<MusicDomainException> {
            provider.installFromCatalogItem(parsed[0], repoUrl, useMirror = true)
        }
        assertTrue(exTamper.error is MusicError.SecurityViolation)
        assertEquals(1, requestedUrls.size, "Must abort immediately on tampered SHA-256 without falling back to secondary mirror")
    }

    // ---- V-14.a: probeScript catalog sampling failure isolation & cancellation propagation ----

    @Test
    fun probeScript_isolatesCatalogSamplingFailure_andPropagatesCancellation(): Unit = runBlocking {
        val kv = SimpleKvStore()
        val prefs = MusicPreferences(kv)
        val store = InMemoryLxScriptStore()
        val sandbox = RecordingFakeSandbox()
        val script = LxScriptRecord(
            id = "lx_probe_1",
            metadata = LxScriptMetadata("ProbeTarget"),
            rawScript = "/* @name ProbeTarget */",
            supportedSources = listOf(
                LxPlatformCapability("wy", listOf(AudioQuality.Q128K)),
                LxPlatformCapability("tx", listOf(AudioQuality.Q128K)),
            ),
            isActive = false,
        )
        store.saveScript(script, activate = false)

        val wyOkPlatform = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts() = listOf(MusicChartSummary("c1", "wy", "Hot"))
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = listOf(
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "100"), "WY Track", "A"),
            )
            override suspend fun fetchPlaylistDetail(playlistId: String) =
                ExternalPlaylistDetail("wy", playlistId, "P", "", emptyList())
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        val txFailingPlatform = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.TX
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = throw IllegalStateException("HTTP 500")
            override suspend fun fetchCharts() = throw IllegalStateException("HTTP 500")
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = throw IllegalStateException("HTTP 500")
            override suspend fun fetchPlaylistDetail(playlistId: String) = throw IllegalStateException("HTTP 500")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }

        val catalogService = MusicCatalogService(listOf(wyOkPlatform, txFailingPlatform))
        val provider = LxScriptProvider(store, { sandbox }, prefs)
        val results = provider.probeScript(script.id, catalogService)
        assertEquals(2, results.size)
        val wyRes = results.first { it.sourceCode == "wy" }
        val txRes = results.first { it.sourceCode == "tx" }
        assertTrue(wyRes.reachable)
        assertFalse(txRes.reachable)
        assertEquals("目录取样失败", txRes.errorSummary)

        // Cancellation during catalog sampling propagates cleanly
        val slowPlatform = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts(): List<MusicChartSummary> {
                delay(5_000L)
                return emptyList()
            }
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) =
                ExternalPlaylistDetail("wy", playlistId, "P", "", emptyList())
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        val slowService = MusicCatalogService(listOf(slowPlatform))
        val job = launch {
            assertFailsWith<CancellationException> {
                provider.probeScript(script.id, slowService)
            }
        }
        delay(30L)
        job.cancel()
        job.join()
    }

    @Test
    fun fivePlatformProbeStreamsFastResultsAndRetriesOnlyExpiredOrFailedSamples(): Unit = runBlocking {
        val store = InMemoryLxScriptStore()
        val provider = LxScriptProvider(store, { RecordingFakeSandbox() }, MusicPreferences(SimpleKvStore()))
        val script = LxScriptRecord(
            "all", LxScriptMetadata("All"), "/* script */",
            MusicPlatform.entries.map { LxPlatformCapability(it.code, listOf(AudioQuality.Q128K)) }, true,
        )
        store.saveScript(script, true)
        val calls = mutableListOf<MusicPlatform>()
        var active = 0
        var peak = 0
        val catalog = MusicCatalogService(MusicPlatform.entries.map { source ->
            object : MusicCatalogPlatform {
                override val platform = source
                override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
                override suspend fun fetchCharts(): List<MusicChartSummary> {
                    calls += source
                    peak = maxOf(peak, ++active)
                    try {
                        if (source == MusicPlatform.WY && calls.size == 1) delay(5_000)
                        delay(5)
                        return listOf(MusicChartSummary("chart", source.code, "Top"))
                    } finally {
                        active--
                    }
                }
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = listOf(
                    AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, source.code, "sample"), "T", "A"),
                )
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("no full playlist")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
        })
        val progress = mutableListOf<LxPlatformProbeResult>()
        val batch = provider.probeScript(script.id, catalog, catalogSampleTimeoutMs = 200) { progress += it }
        assertEquals(3, peak)
        assertEquals(0, active)
        assertEquals(MusicPlatform.entries.map { it.code }, batch.map { it.sourceCode })
        assertEquals(4, progress.take(4).count { it.reachable })
        assertEquals("目录取样超时", progress.last().errorSummary)
        assertTrue(provider.probeScript(script.id, catalog).all { it.reachable })
        assertEquals(6, calls.size)
        assertEquals(MusicPlatform.WY, calls.last())

        val deleted = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts(): List<MusicChartSummary> {
                store.deleteScript(script.id)
                return emptyList()
            }
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("no full playlist")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        progress.clear()
        assertFailsWith<CancellationException> {
            provider.probeScript(script.id, MusicCatalogService(listOf(deleted))) { progress += it }
        }
        assertTrue(progress.isEmpty())
    }

    private class InMemoryLxScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        fun all(): List<LxScriptRecord> = flow.value
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { s -> s.isActive } }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val base = flow.value.filterNot { it.id == record.id }
            val adjusted = if (activate) base.map { it.copy(isActive = false) } else base
            flow.value = adjusted + record.copy(isActive = activate)
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = scriptId != null && it.id == scriptId) }
        }
        override suspend fun deleteScript(id: String) {
            flow.value = flow.value.filterNot { it.id == id }
        }
    }

    private class RecordingFakeSandbox : JsSandboxPort {
        val evictedIds = mutableListOf<String>()
        val clearedCircuitIds = mutableListOf<String>()

        override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
            val meta = LxHeaderParser.parse(rawScript)
            return LxScriptValidationResult(
                metadata = meta,
                supportedSources = listOf(
                    LxPlatformCapability("wy", listOf(AudioQuality.Q128K, AudioQuality.Q320K)),
                    LxPlatformCapability("tx", listOf(AudioQuality.Q128K, AudioQuality.Q320K)),
                ),
            )
        }

        override suspend fun resolveMusicUrl(
            script: LxScriptRecord,
            track: AudioTrack,
            quality: AudioQuality,
        ): ResolvedAudioStream = ResolvedAudioStream("https://cdn.example.com/${track.key.sourceCode}.mp3", quality)

        override suspend fun probeScript(
            script: LxScriptRecord,
            probeTracks: List<Pair<AudioTrack, AudioQuality>>,
            perPlatformTimeoutMs: Long,
        ): List<LxPlatformProbeResult> = probeTracks.map { (track, _) ->
            LxPlatformProbeResult(track.key.sourceCode, reachable = true, latencyMs = 12L)
        }

        override suspend fun evictScript(scriptId: String) {
            evictedIds += scriptId
        }

        override fun clearCircuit(scriptId: String) {
            clearedCircuitIds += scriptId
        }

        override fun close() = Unit
    }

    private class SimpleKvStore : KeyValueStore {
        private val m = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = m[key] as? String ?: default
        override fun putString(key: String, value: String) { m[key] = value }
        override fun getInt(key: String, default: Int): Int = m[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { m[key] = value }
        override fun getFloat(key: String, default: Float): Float = m[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { m[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = m[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
}
