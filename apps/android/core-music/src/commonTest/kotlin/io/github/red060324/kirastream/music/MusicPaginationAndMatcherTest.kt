package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.music.catalog.KgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.KwCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.catalog.TxCatalogPlatform
import io.github.red060324.kirastream.music.catalog.WyCatalogPlatform
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.CrossPlatformTrackMatcher
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.scriptVersionHash
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covers V-1.a, V-2.a (MG tail/dirty), V-3.a, V-7.a, and V-11.a (pipeline part).
 */
class MusicPaginationAndMatcherTest {

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun track(
        platform: String,
        id: String,
        title: String,
        artist: String,
        durationMs: Long = 240_000L,
    ) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform, id),
        title = title,
        artist = artist,
        durationMs = durationMs,
    )

    @Test
    fun v1a_v2a_allFivePlatformsDiscoverPagination_mgSlice_clampAndLegacyStub() = runBlocking {
        val seenUrls = mutableListOf<String>()
        val seenBodies = mutableListOf<String>()

        fun mgItemsJson(count: Int): String = (1..count).joinToString(",") { i ->
            """{"resType":"2021","resId":"mg_$i","txt":"咪咕歌单$i","img":"https://img.example.com/$i.jpg"}"""
        }

        val client = HttpClient(
            MockEngine { req ->
                val url = req.url.toString()
                val body = (req.body as? TextContent)?.text.orEmpty()
                seenUrls += url
                seenBodies += body
                when {
                    url.contains("music.163.com/api/playlist/list") -> {
                        val offset = req.url.parameters["offset"]?.toIntOrNull() ?: 0
                        respond(
                            """{"code":200,"playlists":[{"id":${offset + 1},"name":"WY-$offset","coverImgUrl":"https://p.example.com/1.jpg"}]}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("u.y.qq.com/cgi-bin/musicu.fcg") -> {
                        val sin = Regex(""""sin":(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        respond(
                            """{"code":0,"playlist":{"code":0,"data":{"v_playlist":[{"tid":"${sin + 100}","title":"TX-$sin","cover_url_medium":"https://p.example.com/2.jpg"}]}}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList") -> {
                        val pn = req.url.parameters["pn"]?.toIntOrNull() ?: 1
                        respond(
                            """{"code":200,"data":{"data":[{"id":"kw_$pn","name":"KW-$pn","img":"https://p.example.com/3.jpg"}]}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("m.kugou.com/plist/index") -> {
                        val page = req.url.parameters["page"]?.toIntOrNull() ?: 1
                        respond(
                            """{"status":1,"plist":{"list":{"info":[{"specialid":"kg_$page","specialname":"KG-$page","imgurl":"https://p.example.com/{size}.jpg"}]}}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("playlist-square-recommend") -> {
                        respond(
                            """{"code":"000000","data":{"contents":[{"contents":[${mgItemsJson(40)}]}]}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders())
                }
            },
        )

        val wy = WyCatalogPlatform(client)
        val tx = TxCatalogPlatform(client)
        val kw = KwCatalogPlatform(client)
        val kg = KgCatalogPlatform(client)
        val mg = MgCatalogPlatform(client)

        // WY offset=0 vs offset=18, plus page<=0 clamped to 1
        assertEquals("WY-0", wy.fetchDiscoverPlaylists(18, 0).single().name)
        assertEquals("WY-18", wy.fetchDiscoverPlaylists(18, 2).single().name)
        assertTrue(seenUrls.any { it.contains("offset=18") })

        // TX sin=0 vs sin=18
        assertEquals("TX-0", tx.fetchDiscoverPlaylists(18, 1).single().name)
        assertEquals("TX-18", tx.fetchDiscoverPlaylists(18, 2).single().name)
        assertTrue(seenBodies.any { it.contains("\"sin\":18") })

        // KW pn=1 vs pn=2
        assertEquals("KW-1", kw.fetchDiscoverPlaylists(18, 1).single().name)
        assertEquals("KW-2", kw.fetchDiscoverPlaylists(18, 2).single().name)
        assertTrue(seenUrls.any { it.contains("pn=2") })

        // KG page=1 vs page=2
        assertEquals("KG-1", kg.fetchDiscoverPlaylists(18, 1).single().name)
        assertEquals("KG-2", kg.fetchDiscoverPlaylists(18, 2).single().name)
        assertTrue(seenUrls.any { it.contains("page=2") })

        // MG single-response 40-item pool sliced into 18 + 18 + 4 + empty(page=4) with zero overlap
        val mgP1 = mg.fetchDiscoverPlaylists(18, 1)
        val mgP2 = mg.fetchDiscoverPlaylists(18, 2)
        val mgP3 = mg.fetchDiscoverPlaylists(18, 3)
        val mgP4 = mg.fetchDiscoverPlaylists(18, 4)
        assertEquals(18, mgP1.size)
        assertEquals(18, mgP2.size)
        assertEquals(4, mgP3.size)
        assertTrue(mgP4.isEmpty(), "Out-of-bounds MG slice must return emptyList without throwing")
        assertTrue((mgP1.map { it.id }.toSet() intersect mgP2.map { it.id }.toSet()).isEmpty())
        assertEquals("mg_1", mgP1.first().id)
        assertEquals("mg_19", mgP2.first().id)

        // MG dirty non-empty topContents with 0 resType=2021 items must throw even on page=2
        val dirtyMgClient = HttpClient(
            MockEngine {
                respond(
                    """{"code":"000000","data":{"contents":[{"resType":"9999","resId":"x","txt":"banner"}]}}""",
                    HttpStatusCode.OK,
                    jsonHeaders(),
                )
            },
        )
        assertFailsWith<MusicDomainException> {
            MgCatalogPlatform(dirtyMgClient).fetchDiscoverPlaylists(18, 2)
        }

        // Legacy 2-param MusicCatalogPlatform stub compiles and delegates page=1 & page=2 cleanly
        var legacyCalls = 0
        val legacyStub = object : MusicCatalogPlatform {
            override val platform: MusicPlatform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
                listOf(track("wy", "legacy_1", query, "Singer"))
            override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> {
                legacyCalls++
                return listOf(MusicDiscoverPlaylist("leg_$legacyCalls", "wy", "Legacy $legacyCalls"))
            }
            override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        assertEquals("leg_1", legacyStub.fetchDiscoverPlaylists(18, 1).single().id)
        assertEquals("leg_2", legacyStub.fetchDiscoverPlaylists(18, 2).single().id)
        assertEquals(1, legacyStub.searchTracks("q", 20, 1).size)
        assertTrue(legacyStub.searchTracks("q", 20, 2).isEmpty())
    }

    @Test
    fun v3a_allFivePlatformsSearchPagination_dedupAndPageClamp() = runBlocking {
        val seenUrls = mutableListOf<String>()
        val seenBodies = mutableListOf<String>()

        val client = HttpClient(
            MockEngine { req ->
                val url = req.url.toString()
                val body = (req.body as? TextContent)?.text.orEmpty()
                seenUrls += url
                seenBodies += body
                when {
                    url.contains("cloudsearch/pc") -> {
                        val offset = Regex("""offset=(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        // Include duplicate ID on page 1 to verify service-level dedup
                        respond(
                            """{"result":{"songs":[{"id":${offset + 1},"name":"WY-$offset","ar":[{"name":"周杰伦"}],"al":{"name":"A","picUrl":""},"dt":200000},{"id":${offset + 1},"name":"WY-$offset-DUP","ar":[{"name":"周杰伦"}],"al":{"name":"A","picUrl":""},"dt":200000}]}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("musicu.fcg") -> {
                        val page = Regex(""""page_num":(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                        respond(
                            """{"req":{"data":{"body":{"song":{"list":[{"mid":"tx_$page","name":"TX-$page","singer":[{"name":"周杰伦"}],"album":{"name":"A","mid":"am"},"interval":200}]}}}}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("search.kuwo.cn") -> {
                        val pn = req.url.parameters["pn"]?.toIntOrNull() ?: 0
                        respond(
                            """{"abslist":[{"MUSICRID":"MUSIC_kw_$pn","SONGNAME":"KW-$pn","ARTIST":"周杰伦","ALBUM":"A","DURATION":"200"}]}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("song_search_v2") -> {
                        val page = req.url.parameters["page"]?.toIntOrNull() ?: 1
                        respond(
                            """{"data":{"lists":[{"FileHash":"HASH000000000000000000000000000$page","SongName":"KG-$page","SingerName":"周杰伦","AlbumName":"A","Duration":200}]}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    url.contains("search_all.do") -> {
                        val pageNo = req.url.parameters["pageNo"]?.toIntOrNull() ?: 1
                        respond(
                            """{"songResultData":{"result":[{"copyrightId":"mg_$pageNo","name":"MG-$pageNo","singers":[{"name":"周杰伦"}],"albums":[{"name":"A"}],"duration":200}]}}""",
                            HttpStatusCode.OK,
                            jsonHeaders(),
                        )
                    }
                    else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders())
                }
            },
        )

        val service = MusicCatalogService(
            listOf(
                WyCatalogPlatform(client),
                TxCatalogPlatform(client),
                KwCatalogPlatform(client),
                KgCatalogPlatform(client),
                MgCatalogPlatform(client),
            ),
        )

        // Page 1 across platforms deduplicates WY's duplicate track ID
        val p1 = service.searchAcrossPlatforms("周杰伦", limitPerPlatform = 20).associateBy { it.platform }
        assertEquals(1, p1[MusicPlatform.WY]?.tracks?.size)
        assertEquals("WY-0", p1[MusicPlatform.WY]?.tracks?.single()?.title)

        // Page 2 per-platform encoding checks + page<=0 clamp
        assertEquals("WY-0", service.searchPlatformPage(MusicPlatform.WY, "周杰伦", page = -2, limit = 20).tracks.single().title)
        assertEquals("WY-20", service.searchPlatformPage(MusicPlatform.WY, "周杰伦", page = 2, limit = 20).tracks.single().title)
        assertEquals("TX-2", service.searchPlatformPage(MusicPlatform.TX, "周杰伦", page = 2, limit = 20).tracks.single().title)
        assertEquals("KW-1", service.searchPlatformPage(MusicPlatform.KW, "周杰伦", page = 2, limit = 20).tracks.single().title)
        assertEquals("KG-2", service.searchPlatformPage(MusicPlatform.KG, "周杰伦", page = 2, limit = 20).tracks.single().title)
        assertEquals("MG-2", service.searchPlatformPage(MusicPlatform.MG, "周杰伦", page = 2, limit = 20).tracks.single().title)

        assertTrue(seenBodies.any { it.contains("offset=20") })
        assertTrue(seenBodies.any { it.contains("\"page_num\":2") })
        assertTrue(seenUrls.any { it.contains("pn=1") })
        assertTrue(seenUrls.any { it.contains("page=2") })
        assertTrue(seenUrls.any { it.contains("pageNo=2") })
    }

    @Test
    fun v7a_crossPlatformTrackMatcher_differentialFilters_wordBoundaries_multiArtist_andDuration() {
        val origin = track("wy", "1001", "晴天", "周杰伦", durationMs = 269_000L)

        // Exact match, variant rejections, duration boundary (15000 allowed vs 15001 rejected), single-side 0 allowed, same-platform excluded
        val candidates = listOf(
            track("wy", "1002", "晴天", "周杰伦", 269_000L), // same platform -> excluded
            track("tx", "accompaniment", "晴天 (伴奏)", "周杰伦", 269_000L), // rejected
            track("tx", "instrumental", "晴天 (Instrumental)", "周杰伦", 269_000L), // rejected
            track("tx", "cover", "晴天 (翻唱)", "周杰伦", 269_000L), // rejected
            track("tx", "cover_en", "晴天 Cover", "周杰伦", 269_000L), // rejected
            track("tx", "dj", "晴天 (DJ版)", "周杰伦", 269_000L), // rejected
            track("tx", "remix", "晴天 Remix", "周杰伦", 269_000L), // rejected
            track("tx", "live", "晴天 (Live)", "周杰伦", 269_000L), // rejected because origin is not Live
            track("tx", "wrong_artist", "晴天", "林俊杰", 269_000L), // rejected: 0 artist overlap
            track("tx", "too_short", "晴天", "周杰伦", 253_999L), // diff = 15_001 -> rejected
            track("kw", "exact_15s", "晴天", "周杰伦", 254_000L), // diff = 15_000 -> allowed
            track("kg", "zero_dur", "晴天", "周杰伦", 0L), // single-side 0 -> allowed
            track("tx", "best", "晴天", "周杰伦", 269_000L), // exact -> #1
            track("mg", "extra_4th", "晴天", "周杰伦", 268_500L), // valid #2, forces cap <= 3
        )
        val ranked = CrossPlatformTrackMatcher.rankCandidates(origin, candidates)
        assertEquals(3, ranked.size, "Candidates must be bounded to <= 3")
        assertEquals("tx:best", "${ranked[0].key.sourceCode}:${ranked[0].key.trackId}")
        assertTrue(ranked.none { it.key.sourceCode == "wy" })
        assertTrue(ranked.none { it.key.trackId in setOf("accompaniment", "instrumental", "cover", "cover_en", "dj", "remix", "live", "wrong_artist", "too_short") })

        // Origin WITH Live allows Live candidate across full-width / half-width / case & 现场
        val liveOrigin = track("wy", "live_1", "晴天（Live）", "周杰伦", 280_000L)
        val liveRanked = CrossPlatformTrackMatcher.rankCandidates(
            liveOrigin,
            listOf(
                track("tx", "live_en", "晴天 (live)", "周杰伦", 281_000L),
                track("kw", "live_zh", "晴天 (现场)", "周杰伦", 282_000L),
                track("kg", "live_dj", "晴天 (Live DJ)", "周杰伦", 281_000L), // extra DJ tag still rejected!
            ),
        )
        assertEquals(listOf("live_en", "live_zh"), liveRanked.map { it.key.trackId })

        // Normal English words containing live/cover/dj substrings MUST NOT be falsely rejected!
        for (word in listOf("Alive", "Olive", "Discovery", "Undercover")) {
            val enOrigin = track("wy", "en_$word", word, "Artist A", 200_000L)
            val enMatched = CrossPlatformTrackMatcher.rankCandidates(
                enOrigin,
                listOf(track("tx", "tx_$word", word, "Artist A", 200_000L)),
            )
            assertEquals(1, enMatched.size, "Normal English title '$word' must NOT be falsely filtered")
        }

        // Multi-artist separator normalization (Kugou/Migu `、` vs WY/TX `/`)
        val duetOrigin = track("wy", "duet_1", "千里之外", "周杰伦 / 费玉清", 256_000L)
        val duetMatched = CrossPlatformTrackMatcher.rankCandidates(
            duetOrigin,
            listOf(
                track("kg", "duet_kg", "千里之外", "周杰伦、费玉清", 256_000L),
                track("mg", "duet_mg", "千里之外", "周杰伦,费玉清", 256_000L),
                track("kw", "duet_kw", "千里之外", "周杰伦&费玉清", 256_000L),
            ),
        )
        assertEquals(3, duetMatched.size)
    }

    @Test
    fun v2b_crossPlatformTrackMatcher_deprioritizesZeroDuration_withoutWrongSongInversion() {
        // Sample A: 15s boundary verified match (durationBonus = 0) MUST outrank unverified 0L Migu candidate
        val origin = track("wy", "25642946", "落叶归根", "王力宏", durationMs = 313_000L)
        val rankedA = CrossPlatformTrackMatcher.rankCandidates(
            origin,
            listOf(
                track("mg", "6005970TAYX", "落叶归根", "王力宏", durationMs = 0L),
                track("kw", "271353", "落叶归根", "王力宏", durationMs = 298_000L), // 15s boundary, bonus = 0
            ),
        )
        assertEquals(listOf("kw:271353", "mg:6005970TAYX"), rankedA.map { "${it.key.sourceCode}:${it.key.trackId}" })

        // Sample B: Exact Migu 0L match MUST NOT be outranked by a substring wrong song with verified duration
        val sunnyOrigin = track("wy", "186016", "晴天", "周杰伦", durationMs = 269_000L)
        val rankedB = CrossPlatformTrackMatcher.rankCandidates(
            sunnyOrigin,
            listOf(
                track("tx", "wrong_sub", "晴天娃娃", "周杰伦 / 某人", durationMs = 255_000L),
                track("mg", "exact_mg", "晴天", "周杰伦", durationMs = 0L),
            ),
        )
        assertEquals(listOf("mg:exact_mg", "tx:wrong_sub"), rankedB.map { "${it.key.sourceCode}:${it.key.trackId}" })

        // Sample C: Unverified 0L candidate is retained behind verified candidate when under cap
        val rankedC = CrossPlatformTrackMatcher.rankCandidates(
            origin,
            listOf(
                track("mg", "6005970TAYX", "落叶归根", "王力宏", durationMs = 0L),
                track("tx", "003qRkRB0VMFkU", "落叶归根", "王力宏", durationMs = 313_000L),
            ),
        )
        assertEquals(2, rankedC.size)
        assertEquals(listOf("tx:003qRkRB0VMFkU", "mg:6005970TAYX"), rankedC.map { "${it.key.sourceCode}:${it.key.trackId}" })
    }

    @Test
    fun v11a_canPlayTrack_dualModeGating_andEmptyPlatformScriptGuard() = runBlocking {
        val kv = object : KeyValueStore {
            private val map = mutableMapOf<String, Any>()
            override fun getString(key: String, default: String?) = (map[key] as? String) ?: default
            override fun putString(key: String, value: String) { map[key] = value }
            override fun getBoolean(key: String, default: Boolean) = (map[key] as? Boolean) ?: default
            override fun putBoolean(key: String, value: Boolean) { map[key] = value }
            override fun getInt(key: String, default: Int) = (map[key] as? Int) ?: default
            override fun putInt(key: String, value: Int) { map[key] = value }
            override fun getFloat(key: String, default: Float) = (map[key] as? Float) ?: default
            override fun putFloat(key: String, value: Float) { map[key] = value }
            override fun remove(key: String) { map.remove(key) }
        }
        val prefs = MusicPreferences(kv)
        val store = object : LxScriptStore {
            private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
            override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
            override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { s -> s.isActive } }
            override suspend fun getScripts() = flow.value
            override suspend fun getActiveScript() = flow.value.firstOrNull { it.isActive }
            override suspend fun getScriptById(id: String) = flow.value.firstOrNull { it.id == id }
            override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
                val next = flow.value.filterNot { it.id == record.id }.map { if (activate) it.copy(isActive = false) else it }
                flow.value = next + record.copy(isActive = activate || record.isActive)
            }
            override suspend fun setActiveScript(scriptId: String?) {
                flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
            }
            override suspend fun deleteScript(scriptId: String) {
                flow.value = flow.value.filterNot { it.id == scriptId }
            }
        }
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("s"), emptyList())
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                ResolvedAudioStream("https://cdn.example.com/a.mp3", quality)
            override suspend fun evictScript(scriptId: String) {}
            override fun close() {}
        }
        val provider = LxScriptProvider(store, { sandbox }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(store, provider, prefs)

        val kwTrack = track("kw", "k1", "稻香", "周杰伦")
        val txTrack = track("tx", "t1", "夜曲", "周杰伦")

        // Only empty-platform script installed + autoFallback=true -> MUST return false!
        prefs.setAutoFallbackEnabled(true)
        store.saveScript(
            LxScriptRecord("empty", LxScriptMetadata("空脚本"), "//empty", supportedSources = emptyList(), isActive = true),
            activate = true,
        )
        assertFalse(pipeline.canPlayTrack(kwTrack), "Empty-platform script must NOT pass canPlayTrack even when autoFallback is ON")

        // Install A(wy primary) + B(tx): autoFallback=true allows kwTrack to enter playback for cross-platform fallback!
        store.deleteScript("empty")
        val sA = LxScriptRecord("sA", LxScriptMetadata("源A"), "//A", listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))), isActive = true)
        val sB = LxScriptRecord("sB", LxScriptMetadata("源B"), "//B", listOf(LxPlatformCapability("tx", listOf(AudioQuality.Q320K))), isActive = false)
        store.saveScript(sA, activate = true)
        store.saveScript(sB, activate = false)
        assertTrue(pipeline.canPlayTrack(kwTrack), "AutoFallback ON with valid installed scripts must admit kwTrack")

        // AutoFallback=false: kwTrack blocked; bound txTrack still allowed!
        prefs.setAutoFallbackEnabled(false)
        assertFalse(pipeline.canPlayTrack(kwTrack))
        assertFalse(pipeline.canPlayTrack(txTrack))
        pipeline.recordTrackBinding(txTrack.key, "sB", scriptVersionHash("//B"))
        assertTrue(pipeline.canPlayTrack(txTrack))
    }
}
