package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.port.MusicSearchSource
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.Md5
import io.github.red060324.kirastream.music.provider.bilibili.BilibiliAudioProvider
import io.github.red060324.kirastream.music.provider.bilibili.BilibiliWbiSigner
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class M3BilibiliAndMultiProviderTest {

    private class TrackingKv : KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        var writeCount: Int = 0
        override fun getString(key: String, default: String?): String? = map[key] as? String ?: default
        override fun putString(key: String, value: String) { writeCount++; map[key] = value }
        override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { writeCount++; map[key] = value }
        override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { writeCount++; map[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { writeCount++; map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class MemoryScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { r -> r.isActive } }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val list = flow.value.map { if (activate) it.copy(isActive = false) else it }.toMutableList()
            val idx = list.indexOfFirst { it.id == record.id }
            val saved = record.copy(isActive = activate)
            if (idx >= 0) list[idx] = saved else list += saved
            flow.value = list
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }
        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class MemoryOfflineStore : OfflineDownloadStore {
        private val items = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> = items.map { m ->
            m.values.filter { domainId == null || it.domainId == domainId }
        }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> = items.map { m ->
            m.values.filter { it.domainId == domainId && it.groupId == groupId }
        }
        override suspend fun findById(id: String): OfflineDownloadItem? = items.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            items.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { items.value = items.value + (item.id to item) }
        override suspend fun deleteById(id: String) { items.value = items.value - id }
    }

    private class MemoryFilePort : MusicOfflineFilePort {
        val parts = mutableMapOf<String, ByteArray>()
        val finals = mutableMapOf<String, ByteArray>()
        var truncateCount: Int = 0
        override fun ensureTracksDir() = Unit
        override fun partLength(partFileName: String): Long = parts[partFileName]?.size?.toLong() ?: 0L
        override fun finalLength(finalFileName: String): Long = finals[finalFileName]?.size?.toLong() ?: 0L
        override fun finalExists(finalFileName: String): Boolean = finalFileName in finals
        override fun absoluteFinalPath(finalFileName: String): String = "/mem/$finalFileName"
        override fun appendPart(partFileName: String, buffer: ByteArray, length: Int) {
            val existing = parts[partFileName] ?: ByteArray(0)
            parts[partFileName] = existing + buffer.copyOf(length)
        }
        override fun truncatePart(partFileName: String) {
            truncateCount++
            parts[partFileName] = ByteArray(0)
        }
        override fun deletePart(partFileName: String) { parts.remove(partFileName) }
        override fun deleteFinal(finalFileName: String) { finals.remove(finalFileName) }
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
            val bytes = parts.remove(partFileName) ?: return false
            finals[finalFileName] = bytes
            return true
        }
        override fun listPartFileNames(): List<String> = parts.keys.toList()
    }

    private class StubSandbox(
        private val resolver: suspend (LxScriptRecord, AudioTrack, AudioQuality) -> ResolvedAudioStream = { _, _, _ ->
            error("Unexpected sandbox call")
        },
    ) : JsSandboxPort {
        var calls = 0
        override suspend fun validateScript(rawScript: String) =
            LxScriptValidationResult(LxScriptMetadata("test"), emptyList())
        override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
            calls++
            return resolver(script, track, quality)
        }
        override suspend fun evictScript(scriptId: String) = Unit
        override fun close() = Unit
    }

    private class StubPlatform(
        override val platform: MusicPlatform,
        private val searchHandler: suspend (String, Int) -> List<AudioTrack> = { _, _ -> emptyList() },
    ) : MusicCatalogPlatform {
        override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> = searchHandler(query, limit)
        override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> = emptyList()
        override suspend fun fetchCharts(): List<MusicChartSummary> = emptyList()
        override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> = emptyList()
        override suspend fun fetchPlaylistDetail(playlistId: String) =
            ExternalPlaylistDetail(platform.code, playlistId, "", "", emptyList())
        override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? = null
    }

    private val imgKey = "7cd084941338484aae1ad9425b84077c"
    private val subKey = "4932caff0ff746eab6f01bf08b70ac45"
    private val expectedMixinKey = BilibiliWbiSigner.deriveMixinKey(imgKey, subKey)

    private fun biliTrack(bvid: String = "BV1xx411c7mD", extra: Map<String, String> = mapOf("bvid" to bvid)) =
        AudioTrack(
            key = AudioTrackKey(SourceProviderId.BILIBILI, "bili", bvid),
            title = "Idol",
            artist = "YOASOBI",
            coverUrl = "https://i1.hdslb.com/a.jpg",
            durationMs = 213_000L,
            extra = extra,
        )

    private fun wyTrack(id: String = "1001") = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", id),
        title = "晴天",
        artist = "周杰伦",
    )

    private fun spiJson(b3: String = "BUVID3-DEMO", b4: String = "BUVID4-DEMO") =
        """{"code":0,"data":{"b_3":"$b3","b_4":"$b4"}}"""

    private fun navJson(img: String = imgKey, sub: String = subKey) =
        """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/$img.png","sub_url":"https://i0.hdslb.com/bfs/wbi/$sub.png"}}}"""

    private fun playUrlJson(
        url320: String = "https://upos-sz-mirrorhw.bilivideo.com/a30280.m4s?deadline=1700003600",
        url128: String = "https://upos-sz-mirrorhw.bilivideo.com/a30232.m4s?deadline=1700003600",
        url64: String = "https://upos-sz-mirrorhw.bilivideo.com/a30216.m4s?deadline=1700003600",
        backup320: List<String> = emptyList(),
    ): String {
        val backups = backup320.joinToString(",") { "\"$it\"" }
        return """
            {
              "code": 0,
              "data": {
                "dash": {
                  "audio": [
                    {"id": 30216, "bandwidth": 66000, "codecs": "mp4a.40.2", "mimeType": "audio/mp4", "baseUrl": "$url64"},
                    {"id": 30232, "bandwidth": 132000, "codecs": "mp4a.40.2", "mimeType": "audio/mp4", "baseUrl": "$url128"},
                    {"id": 30280, "bandwidth": 192000, "codecs": "mp4a.40.2", "mimeType": "audio/mp4", "baseUrl": "$url320", "backupUrl": [$backups]}
                  ]
                }
              }
            }
        """.trimIndent()
    }

    @Test
    fun `V-1a open multi provider routing and search SPI with synthetic custom_demo and duplicate rejection`() = runBlocking {
        val kv = TrackingKv()
        val prefs = MusicPreferences(kv)
        val scripts = MemoryScriptStore()
        val sandbox = StubSandbox()
        val lxProvider = LxScriptProvider(scripts, { sandbox }, prefs)

        val biliClient = HttpClient(MockEngine { req ->
            when {
                req.url.encodedPath.endsWith("/spi") -> respond(spiJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                req.url.encodedPath.endsWith("/nav") -> respond(navJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                req.url.encodedPath.endsWith("/search/type") -> respond(
                    """{"code":0,"data":{"result":[{"bvid":"BV1demo","title":"BiliSong","author":"UP","pic":"//i1.hdslb.com/1.jpg","duration":"03:20"}]}}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                req.url.encodedPath.endsWith("/view") -> respond(
                    """{"code":0,"data":{"cid":111,"pages":[{"cid":111,"page":1}]}}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                req.url.encodedPath.endsWith("/playurl") -> respond(playUrlJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })
        val biliProvider = BilibiliAudioProvider(biliClient, now = { 1_700_000_000_000L })

        val customId = SourceProviderId("custom_demo")
        val customTrack = AudioTrack(AudioTrackKey(customId, "custom", "c1"), "Custom Track", "Demo Artist")
        val customProvider = object : AudioSourceProvider, MusicSearchSource {
            override val providerId: SourceProviderId = customId
            override val sourceCode: String = "custom"
            override val displayName: String = "Custom Demo"
            override fun sourceDisplayName(sourceCode: String): String =
                if (sourceCode == "custom") displayName else super.sourceDisplayName(sourceCode)
            override suspend fun supportedPlatforms(): Set<String> = setOf("custom")
            override suspend fun supportedQualities(sourceCode: String): List<AudioQuality> = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
                ResolvedAudioStream("https://cdn.custom.example/c1.mp3", AudioQuality.Q320K)
            override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> = listOf(customTrack)
        }

        val pipeline = DefaultAudioResolutionPipeline(
            scriptStore = scripts,
            scriptProvider = lxProvider,
            preferences = prefs,
            additionalProviders = listOf(biliProvider, customProvider),
        )

        // 0 LX scripts: both non-LX providers playable and included in effectiveSupportedPlatforms
        assertTrue(pipeline.canPlayTrack(biliTrack("BV1demo")))
        assertTrue(pipeline.canPlayTrack(customTrack))
        assertFalse(pipeline.canPlayTrack(wyTrack()))
        val supported = pipeline.effectiveSupportedPlatforms()
        assertTrue("bili" in supported && "custom" in supported)

        // Stable virtual candidates & verifyScriptUnchanged & resolveCandidate
        val biliCand = pipeline.planCandidates(biliTrack("BV1demo"), AudioQuality.FLAC).single()
        assertEquals("provider:bilibili", biliCand.scriptId)
        assertEquals("builtin:v1", biliCand.scriptVersion)
        assertEquals(AudioQuality.Q320K, biliCand.quality)
        assertTrue(pipeline.verifyScriptUnchanged(biliCand.scriptId, biliCand.scriptVersion))
        assertFalse(pipeline.verifyScriptUnchanged(biliCand.scriptId, "builtin:v2"))
        val biliPinned = pipeline.selectPinnedCandidate(biliTrack("BV1demo"), AudioQuality.Q128K, biliCand.scriptId, biliCand.scriptVersion)
        assertEquals(AudioQuality.Q128K, biliPinned.quality)
        val biliStream = pipeline.resolveCandidate(biliTrack("BV1demo"), biliCand)
        assertEquals(AudioQuality.Q320K, biliStream.quality)

        val customCand = pipeline.planCandidates(customTrack, AudioQuality.Q320K).single()
        assertEquals("provider:custom_demo", customCand.scriptId)
        assertEquals("builtin:v1", customCand.scriptVersion)
        assertTrue(pipeline.verifyScriptUnchanged(customCand.scriptId, customCand.scriptVersion))
        assertEquals("https://cdn.custom.example/c1.mp3", pipeline.resolveCandidate(customTrack, customCand).url)

        // Non-LX must never be pre-resolved or written to track bindings
        assertNull(pipeline.peekPrimaryCandidate(biliTrack("BV1demo"), AudioQuality.Q320K))
        assertNull(pipeline.preResolveForNext(biliTrack("BV1demo"), AudioQuality.Q320K))
        pipeline.recordTrackBinding(biliTrack("BV1demo").key, biliCand.scriptId, biliCand.scriptVersion)
        assertTrue(prefs.getAllTrackSourceBindings().isEmpty())

        // Duplicate/LX_SCRIPT additionalProviders rejected
        assertFailsWith<IllegalArgumentException> {
            DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(lxProvider))
        }
        assertFailsWith<IllegalArgumentException> {
            DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider, biliProvider))
        }

        // MusicCatalogService open search SPI: concurrent, error isolation, cancellation propagation, duplicate rejection
        val failingPlatform = StubPlatform(MusicPlatform.TX) { _, _ -> error("boom") }
        val okWy = StubPlatform(MusicPlatform.WY) { _, _ -> listOf(wyTrack()) }
        val catalog = MusicCatalogService(
            platforms = listOf(
                okWy,
                failingPlatform,
                StubPlatform(MusicPlatform.KW),
                StubPlatform(MusicPlatform.KG),
                StubPlatform(MusicPlatform.MG),
            ),
            extraSearchSources = listOf(biliProvider, customProvider),
        )
        assertEquals(5, MusicPlatform.entries.size)
        assertEquals(7, catalog.availableSearchSources().size)

        val searchResults = catalog.searchAllSources("test", limitPerSource = 10)
        assertEquals(7, searchResults.size)
        assertEquals(1, searchResults.first { it.sourceCode == "wy" }.tracks.size)
        assertNotNull(searchResults.first { it.sourceCode == "tx" }.error)
        assertEquals(1, searchResults.first { it.sourceCode == "bili" }.tracks.size)
        assertEquals(1, searchResults.first { it.sourceCode == "custom" }.tracks.size)

        // Duplicate sourceCode against MusicPlatform or another extra source rejected
        val conflictingSource = object : MusicSearchSource {
            override val providerId = SourceProviderId("dup")
            override val sourceCode = "wy"
            override val displayName = "Dup"
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
        }
        assertFailsWith<IllegalArgumentException> {
            MusicCatalogService(listOf(okWy), extraSearchSources = listOf(conflictingSource))
        }
        assertFailsWith<IllegalArgumentException> {
            MusicCatalogService(listOf(okWy), extraSearchSources = listOf(customProvider, customProvider))
        }

        // CancellationException propagates cleanly
        val cancellingSource = object : MusicSearchSource {
            override val providerId = SourceProviderId("cancel_src")
            override val sourceCode = "cancel_src"
            override val displayName = "Cancel"
            override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
                throw CancellationException("user cancelled")
            }
        }
        val cancelCatalog = MusicCatalogService(listOf(okWy), extraSearchSources = listOf(cancellingSource))
        assertFailsWith<CancellationException> {
            cancelCatalog.searchAllSources("test")
        }

        // Exact quality rejection for FLAC / FLAC_24BIT
        assertFailsWith<MusicDomainException> {
            biliProvider.resolveStreamExactQuality(biliTrack("BV1demo"), AudioQuality.FLAC)
        }.also { assertTrue(it.error is MusicError.UnsupportedQuality) }
        assertFailsWith<MusicDomainException> {
            biliProvider.resolveStreamExactQuality(biliTrack("BV1demo"), AudioQuality.FLAC_24BIT)
        }.also { assertTrue(it.error is MusicError.UnsupportedQuality) }

        // Unknown provider throws UnsupportedPlatform with "当前音源不可用"
        assertFailsWith<MusicDomainException> {
            pipeline.planCandidates(
                AudioTrack(AudioTrackKey(SourceProviderId("unknown_provider"), "unk", "1"), "X", "Y"),
                AudioQuality.Q320K,
            )
        }.also {
            assertTrue(it.error is MusicError.UnsupportedPlatform)
            assertEquals("当前音源不可用", it.error.userMessage)
        }
        assertEquals(0, sandbox.calls)
    }

    @Test
    fun `V-4a pure Kotlin Md5 and WBI golden vector, concurrency, TTL, HTML clean, cid cache and zero cookie leak`() = runBlocking {
        // RFC 1321 MD5 test vectors
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", Md5.hex("".encodeToByteArray()))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Md5.hex("abc".encodeToByteArray()))
        assertEquals("f96b697d7cb7938d525a2f31aaf161d0", Md5.hex("message digest".encodeToByteArray()))

        // WBI golden signature vector with space, Chinese, and filtered chars !'()*&
        val rawKeyword = "周杰伦 晴天 & (Live)!"
        val wts = 1700000000L
        val signed = BilibiliWbiSigner.signQuery(
            params = mapOf(
                "search_type" to "video",
                "keyword" to rawKeyword,
                "page" to "1",
                "page_size" to "20",
            ),
            mixinKey = expectedMixinKey,
            wtsSeconds = wts,
        )
        // Expected filtered keyword: "周杰伦 晴天 & Live" -> spaces are %20 (never +), & is %26, uppercase hex
        val expectedEncodedKeyword = "%E5%91%A8%E6%9D%B0%E4%BC%A6%20%E6%99%B4%E5%A4%A9%20%26%20Live"
        val expectedBaseQuery = "keyword=$expectedEncodedKeyword&page=1&page_size=20&search_type=video&wts=$wts"
        val expectedRid = Md5.hex((expectedBaseQuery + expectedMixinKey).encodeToByteArray())
        assertEquals("$expectedBaseQuery&w_rid=$expectedRid", signed)
        assertFalse('+' in signed)

        // HTML sanitization decodes &amp; last (no double-unescape)
        assertEquals("YOASOBI & <Idol>", BilibiliWbiSigner.cleanTitle("<em class=\"keyword\">YOASOBI</em> &amp; &lt;Idol&gt;"))
        assertEquals("&lt;script&gt;", BilibiliWbiSigner.cleanTitle("&amp;lt;script&amp;gt;"))

        var nowMs = 1_700_000_000_000L
        var spiCalls = 0
        var navCalls = 0
        var viewCalls = 0
        var lastSearchRawQuery = ""
        val kv = TrackingKv()

        val client = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            when {
                path.endsWith("/x/frontend/finger/spi") -> {
                    spiCalls++
                    delay(30)
                    respond(spiJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                path.endsWith("/x/web-interface/nav") -> {
                    navCalls++
                    delay(30)
                    respond(navJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                path.endsWith("/x/web-interface/wbi/search/type") -> {
                    lastSearchRawQuery = req.url.encodedQuery
                    assertTrue(req.headers[HttpHeaders.Cookie]?.contains("buvid3=BUVID3-DEMO") == true)
                    respond(
                        """
                        {
                          "code": 0,
                          "data": {
                            "result": [
                              {
                                "bvid": "BV1idol",
                                "title": "<em class=\"keyword\">YOASOBI</em> &amp; &lt;Idol&gt;",
                                "author": "Official",
                                "pic": "//i1.hdslb.com/a.jpg?q=1#frag",
                                "duration": "03:33"
                              },
                              {
                                "bvid": "BV1noauthor",
                                "title": "Untitled",
                                "author": "   ",
                                "pic": "http://i1.hdslb.com/b.jpg?w=200",
                                "duration": "01:02:03"
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                path.endsWith("/x/web-interface/view") -> {
                    viewCalls++
                    // 56-part video: must pick P1 cid = 10001
                    val pages = (1..56).joinToString(",") { p -> """{"cid":${10000 + p},"page":$p}""" }
                    respond("""{"code":0,"data":{"cid":10001,"pages":[$pages]}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                path.endsWith("/x/player/wbi/playurl") -> {
                    if (req.url.parameters["bvid"] == "BV1single") {
                        respond(
                            """{"code":0,"data":{"dash":{"audio":[{"id":30216,"bandwidth":66000,"codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"https://upos.bilivideo.com/single64.m4s?deadline=1700003600"}]}}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond(playUrlJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })

        val provider = BilibiliAudioProvider(client, now = { nowMs })

        // Concurrent resolve triggers only 1 spi + 1 nav, and reuses cid cache
        val t1 = biliTrack("BV1idol")
        val (s1, s2) = listOf(
            async { provider.resolveStream(t1, AudioQuality.Q320K) },
            async { provider.resolveStream(t1, AudioQuality.Q320K) },
        ).awaitAll()
        assertEquals(1, spiCalls)
        assertEquals(1, navCalls)
        assertEquals(AudioQuality.Q320K, s1.quality)
        assertTrue(s1.url.contains("a30280.m4s"))
        assertEquals(setOf("Referer", "User-Agent"), s1.headers.keys)
        assertFalse(s1.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        // Conservative expiry: min(1700003600000 - 300000, 1700000000000 + 1800000) = 1700001800000
        assertEquals(1_700_001_800_000L, s1.expiresAtEpochMs)
        assertEquals(s1.url, s2.url)

        // Search verifies exact encoded query, title cleaning, fallback author, cover normalization, duration
        val found = provider.searchTracks(rawKeyword, limit = 20)
        assertEquals(signed, lastSearchRawQuery)
        assertEquals(2, found.size)
        assertEquals("YOASOBI & <Idol>", found[0].title)
        assertEquals("Official", found[0].artist)
        assertEquals("https://i1.hdslb.com/a.jpg", found[0].coverUrl)
        assertEquals(213_000L, found[0].durationMs)
        assertEquals("Bilibili", found[1].artist)
        assertEquals("https://i1.hdslb.com/b.jpg", found[1].coverUrl)
        assertEquals(3_723_000L, found[1].durationMs)

        // Q128K picks 30232; existing/cached cid skips /view
        val viewBefore = viewCalls
        val s128 = provider.resolveStream(t1, AudioQuality.Q128K)
        assertEquals(viewBefore, viewCalls)
        assertEquals(AudioQuality.Q128K, s128.quality)
        assertTrue(s128.url.contains("a30232.m4s"))

        // Explicit extra["cid"] skips /view
        val singleTrack = biliTrack("BV1single", extra = mapOf("bvid" to "BV1single", "cid" to "99999"))
        val singleStream = provider.resolveStream(singleTrack, AudioQuality.Q320K)
        assertEquals(viewBefore, viewCalls)
        assertEquals(AudioQuality.Q320K, singleStream.quality) // matches candidate quality even when only 30216 exists
        assertTrue(singleStream.url.contains("single64.m4s"))

        // Advance clock by 30 minutes -> session refreshes cleanly
        nowMs += 30L * 60L * 1_000L + 1L
        provider.resolveStream(singleTrack, AudioQuality.Q128K)
        assertEquals(2, spiCalls)
        assertEquals(2, navCalls)
        assertEquals(0, kv.writeCount)

        // Open-source pagination (page >= 2) propagates page=2 through WBI query and MusicCatalogService.searchSourcePage
        val page2Found = provider.searchTracks("Idol", limit = 20, page = 2)
        assertEquals(2, page2Found.size)
        assertTrue(lastSearchRawQuery.contains("page=2"))
        val pagedCatalog = MusicCatalogService(
            platforms = listOf(StubPlatform(MusicPlatform.WY)),
            extraSearchSources = listOf(provider),
        )
        val page2Result = pagedCatalog.searchSourcePage("bili", "Idol", page = 2, limit = 20)
        assertNull(page2Result.error)
        assertEquals(2, page2Result.tracks.size)
        assertTrue(lastSearchRawQuery.contains("page=2"))
    }

    @Test
    fun `V-5a WBI -403 concurrent compare-and-refresh, -352 risk control, non-mp4a filter, and strict https backupUrl fallback`() = runBlocking {
        var navCalls = 0
        var playAttempts = 0
        var searchAttempts = 0

        val client = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            when {
                path.endsWith("/spi") -> respond(spiJson("SECRET_BUVID3", "SECRET_BUVID4"), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                path.endsWith("/nav") -> {
                    navCalls++
                    delay(20)
                    val freshImg = if (navCalls == 1) imgKey else "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                    respond(navJson(img = freshImg, sub = subKey), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                path.endsWith("/search/type") -> {
                    searchAttempts++
                    val kw = req.url.parameters["keyword"].orEmpty()
                    when {
                        kw == "retry403" && req.url.parameters["w_rid"] != null && navCalls == 1 ->
                            respond("""{"code":-403,"message":"access denied"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        kw == "risk352" ->
                            respond("""{"code":-352,"message":"risk SECRET_BUVID3"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        else ->
                            respond("""{"code":0,"data":{"result":[{"bvid":"BV1ok","title":"OK","author":"A","pic":"","duration":"01:00"}]}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
                path.endsWith("/playurl") -> {
                    playAttempts++
                    when (req.url.parameters["bvid"]) {
                        "BV1retry" -> if (navCalls == 1) {
                            respond("""{"code":-403,"message":"stale wbi"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        } else {
                            respond(playUrlJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                        "BV1risk412" -> respond("""{"code":-412,"message":"blocked"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        "BV1nonmp4a" -> respond(
                            """{"code":0,"data":{"dash":{"audio":[{"id":30251,"bandwidth":900000,"codecs":"fLaC","mimeType":"audio/mp4","baseUrl":"https://upos.bilivideo.com/flac.m4s"},{"id":30250,"bandwidth":400000,"codecs":"opus","mimeType":"audio/webm","baseUrl":"https://upos.bilivideo.com/opus.webm"}]}}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "BV1http" -> respond(
                            playUrlJson(
                                url320 = "http://insecure.bilivideo.com/a.m4s",
                                backup320 = listOf("https://safe-backup.bilivideo.com/a.m4s?deadline=1700003600"),
                            ),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "BV1userinfo" -> respond(
                            playUrlJson(
                                url320 = "https://user:pass@evil.bilivideo.com/a.m4s",
                                backup320 = listOf("https://safe-backup2.bilivideo.com/a.m4s?deadline=1700003600"),
                            ),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "BV1empty" -> respond(
                            playUrlJson(
                                url320 = "",
                                backup320 = listOf("https://safe-backup3.bilivideo.com/a.m4s?deadline=1700003600"),
                            ),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "BV1allbad" -> respond(
                            """{"code":0,"data":{"dash":{"audio":[{"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"http://bad.example/1.m4s","backupUrl":["https://u:p@bad.example/2.m4s",""]}]}}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        else -> respond(playUrlJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })

        val provider = BilibiliAudioProvider(client, now = { 1_700_000_000_000L })

        // Concurrent -403 on search + playurl triggers only 1 extra nav refresh (total navCalls == 2)
        val retryTrack = biliTrack("BV1retry", extra = mapOf("bvid" to "BV1retry", "cid" to "1001"))
        val searchJob = async { provider.searchTracks("retry403") }
        val playJob = async { provider.resolveStream(retryTrack, AudioQuality.Q320K) }
        assertEquals(1, searchJob.await().size)
        assertTrue(playJob.await().url.startsWith("https://"))
        assertEquals(2, navCalls)

        // Risk control -352 / -412 normalized without leaking buvid
        val riskErr = assertFailsWith<MusicDomainException> { provider.searchTracks("risk352") }
        assertTrue(riskErr.error is MusicError.NetworkFailure)
        assertFalse(riskErr.error.userMessage.contains("SECRET_BUVID"))

        val err412 = assertFailsWith<MusicDomainException> {
            provider.resolveStream(biliTrack("BV1risk412", mapOf("bvid" to "BV1risk412", "cid" to "2")), AudioQuality.Q320K)
        }
        assertTrue(err412.error is MusicError.NetworkFailure)

        // Non-mp4a streams filtered out -> NetworkFailure
        val errCodec = assertFailsWith<MusicDomainException> {
            provider.resolveStream(biliTrack("BV1nonmp4a", mapOf("bvid" to "BV1nonmp4a", "cid" to "3")), AudioQuality.Q320K)
        }
        assertTrue(errCodec.error is MusicError.NetworkFailure)

        // http://, userinfo, and blank baseUrl rejected -> falls back to valid https backupUrl
        assertEquals(
            "https://safe-backup.bilivideo.com/a.m4s?deadline=1700003600",
            provider.resolveStream(biliTrack("BV1http", mapOf("bvid" to "BV1http", "cid" to "4")), AudioQuality.Q320K).url,
        )
        assertEquals(
            "https://safe-backup2.bilivideo.com/a.m4s?deadline=1700003600",
            provider.resolveStream(biliTrack("BV1userinfo", mapOf("bvid" to "BV1userinfo", "cid" to "5")), AudioQuality.Q320K).url,
        )
        assertEquals(
            "https://safe-backup3.bilivideo.com/a.m4s?deadline=1700003600",
            provider.resolveStream(biliTrack("BV1empty", mapOf("bvid" to "BV1empty", "cid" to "6")), AudioQuality.Q320K).url,
        )

        // All invalid URLs -> NetworkFailure
        val errAllBad = assertFailsWith<MusicDomainException> {
            provider.resolveStream(biliTrack("BV1allbad", mapOf("bvid" to "BV1allbad", "cid" to "7")), AudioQuality.Q320K)
        }
        assertTrue(errAllBad.error is MusicError.NetworkFailure)
    }

    @Test
    fun `V-7a Ktor offline cross-host HTTPS 302 sticky allowlist, FLAC to Q320K normalization, and 64B part 206 resume`() = runBlocking {
        val kv = TrackingKv()
        val prefs = MusicPreferences(kv)
        val scripts = MemoryScriptStore()
        val lxProvider = LxScriptProvider(scripts, { StubSandbox() }, prefs)
        val store = MemoryOfflineStore()
        val files = MemoryFilePort()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val partPrefix = ByteArray(64) { (0x10 + it).toByte() }
        val tailBytes = ByteArray(128) { (0x60 + (it % 40)).toByte() }
        val totalLen = partPrefix.size + tailBytes.size

        val recordedHops = mutableListOf<Pair<String, Map<String, String>>>()

        val dlClient = HttpClient(MockEngine { req ->
            val urlStr = req.url.toString()
            val hdrs = req.headers.entries().associate { (k, v) -> k.lowercase() to v.joinToString(", ") }
            recordedHops += urlStr to hdrs
            when {
                urlStr.startsWith("https://upos.bilivideo.com/start") -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "https://edge.yirujs.com/hop2"),
                )
                urlStr.startsWith("https://edge.yirujs.com/hop2") -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "https://upos.bilivideo.com/final"),
                )
                urlStr.startsWith("https://upos.bilivideo.com/final") -> {
                    // Edge requires Referer + UA, forbids Authorization/Cookie/X-Token even after hopping back to A!
                    if (hdrs["referer"] != "https://www.bilibili.com/" || hdrs["user-agent"].isNullOrBlank()) {
                        respond("forbidden", HttpStatusCode.Forbidden)
                    } else if (hdrs["range"] == "bytes=64-") {
                        respond(
                            content = tailBytes,
                            status = HttpStatusCode.PartialContent,
                            headers = headersOf(
                                HttpHeaders.ContentType to listOf("video/mp4"),
                                HttpHeaders.ContentRange to listOf("bytes 64-${totalLen - 1}/$totalLen"),
                                HttpHeaders.ContentLength to listOf(tailBytes.size.toString()),
                            ),
                        )
                    } else {
                        respond("missing range", HttpStatusCode.BadRequest)
                    }
                }
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        }) { followRedirects = false }

        // Custom BilibiliAudioProvider stub that returns headers with sensitive extras to test sticky stripping
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override fun sourceDisplayName(sourceCode: String) = "Bilibili"
            override fun preferredFileExtension(quality: AudioQuality) = "m4a"
            override fun preferredMimeType(quality: AudioQuality) = "audio/mp4"
            override fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality) = AudioQuality.Q320K
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q128K, AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
                ResolvedAudioStream(
                    url = "https://upos.bilivideo.com/start",
                    quality = AudioQuality.Q320K,
                    headers = mapOf(
                        "ReFeReR" to "https://www.bilibili.com/",
                        "uSeR-AgEnT" to "Mozilla/5.0",
                        "Authorization" to "Bearer secret",
                        "Cookie" to "buvid3=secret",
                        "X-Token" to "tok",
                    ),
                )
        }

        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val manager = MusicOfflineManager(
            store = store,
            filePort = files,
            sourceProvider = lxProvider,
            httpClient = dlClient,
            scope = scope,
            resolutionPipeline = pipeline,
        )

        val track = biliTrack("BV1offline")
        // Enqueue with global AudioQuality.FLAC -> must normalize to Q320K, .m4a, audio/mp4, groupTitle="Bilibili"
        val item = manager.buildDownloadItem(track, AudioQuality.FLAC)
        val initialPayload = manager.decodePayload(item.localRef)
        assertNotNull(initialPayload)
        assertEquals(AudioQuality.Q320K, initialPayload.quality)
        assertTrue(initialPayload.localFilePath.endsWith(".m4a"))
        assertEquals("audio/mp4", initialPayload.mimeType)
        assertEquals("Bilibili", item.groupTitle)

        // Pre-populate 64B .part file (as a resumed PAUSED download) before enqueueing to verify true 206 resume across 302
        manager.ensureReconciled()
        val partName = initialPayload.localFilePath.substringAfterLast('/') + ".part"
        files.parts[partName] = partPrefix.copyOf()

        assertTrue(manager.enqueue(item))
        withTimeout(5_000L) {
            while (store.findById(item.id)?.state !in setOf(DownloadState.COMPLETED, DownloadState.FAILED)) {
                delay(15)
            }
        }

        val done = store.findById(item.id)!!
        assertEquals(DownloadState.COMPLETED, done.state)
        assertEquals("Bilibili", done.groupTitle)
        assertEquals(0, files.truncateCount)
        val donePayload = manager.decodePayload(done.localRef)!!
        assertEquals(AudioQuality.Q320K, donePayload.quality)
        assertEquals("audio/mp4", donePayload.mimeType)
        val finalName = donePayload.localFilePath.substringAfterLast('/')
        assertContentEquals(partPrefix + tailBytes, files.finals[finalName])

        // Verify sticky header stripping across A -> B -> A
        assertEquals(3, recordedHops.size)
        val hop2Headers = recordedHops[1].second
        assertEquals("https://www.bilibili.com/", hop2Headers["referer"])
        assertEquals("Mozilla/5.0", hop2Headers["user-agent"])
        assertNull(hop2Headers["authorization"])
        assertNull(hop2Headers["cookie"])
        assertNull(hop2Headers["x-token"])
        assertEquals("bytes=64-", hop2Headers["range"])

        val hop3BackToAHeaders = recordedHops[2].second
        assertEquals("https://www.bilibili.com/", hop3BackToAHeaders["referer"])
        assertEquals("Mozilla/5.0", hop3BackToAHeaders["user-agent"])
        assertNull(hop3BackToAHeaders["authorization"])
        assertNull(hop3BackToAHeaders["cookie"])
        assertNull(hop3BackToAHeaders["x-token"])
        assertEquals("bytes=64-", hop3BackToAHeaders["range"])

        scope.cancel()
    }

    @Test
    fun `V-8a Ktor offline rejects downgrade, 6-hop loop, file scheme, userinfo, missing Location, http-to-http headers, and post-302 BOM fake 200`() = runBlocking {
        suspend fun runOfflineCase(
            initialUrl: String,
            engine: MockEngine,
            prePartBytes: ByteArray? = null,
        ): Pair<OfflineDownloadItem, MemoryFilePort> {
            val kv = TrackingKv()
            val prefs = MusicPreferences(kv)
            val scripts = MemoryScriptStore()
            val lxProvider = LxScriptProvider(scripts, { StubSandbox() }, prefs)
            val store = MemoryOfflineStore()
            val files = MemoryFilePort()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

            val biliProvider = object : AudioSourceProvider {
                override val providerId = SourceProviderId.BILIBILI
                override val displayName = "Bilibili"
                override fun preferredFileExtension(quality: AudioQuality) = "m4a"
                override fun preferredMimeType(quality: AudioQuality) = "audio/mp4"
                override fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality) = AudioQuality.Q320K
                override suspend fun supportedPlatforms() = setOf("bili")
                override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
                override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
                    ResolvedAudioStream(
                        url = initialUrl,
                        quality = AudioQuality.Q320K,
                        headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to "UA", "Cookie" to "a=b"),
                    )
            }
            val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
            val manager = MusicOfflineManager(store, files, lxProvider, HttpClient(engine) { followRedirects = false }, scope, resolutionPipeline = pipeline)
            val track = biliTrack("BV1edge")
            val item = manager.buildDownloadItem(track, AudioQuality.Q320K)
            manager.ensureReconciled()
            if (prePartBytes != null) {
                val partName = manager.decodePayload(item.localRef)!!.localFilePath.substringAfterLast('/') + ".part"
                files.parts[partName] = prePartBytes.copyOf()
            }
            manager.enqueue(item)
            withTimeout(5_000L) {
                while (store.findById(item.id)?.state !in setOf(DownloadState.FAILED, DownloadState.COMPLETED)) {
                    delay(15)
                }
            }
            val finalItem = store.findById(item.id)!!
            scope.cancel()
            return finalItem to files
        }

        // 1. https -> http downgrade
        val (downgrade, _) = runOfflineCase(
            "https://a.example/s",
            MockEngine { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://b.example/s")) },
        )
        assertEquals(DownloadState.FAILED, downgrade.state)

        // 2. 6-hop redirect loop
        var hopCount = 0
        val (loop, _) = runOfflineCase(
            "https://a.example/0",
            MockEngine {
                hopCount++
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://a.example/$hopCount"))
            },
        )
        assertEquals(DownloadState.FAILED, loop.state)

        // 3. file:// redirect
        val (fileScheme, _) = runOfflineCase(
            "https://a.example/s",
            MockEngine { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "file:///etc/passwd")) },
        )
        assertEquals(DownloadState.FAILED, fileScheme.state)

        // 4. userinfo in redirect Location
        val (userinfo, _) = runOfflineCase(
            "https://a.example/s",
            MockEngine { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://user:pass@b.example/s")) },
        )
        assertEquals(DownloadState.FAILED, userinfo.state)

        // 5. missing Location
        val (missingLoc, _) = runOfflineCase(
            "https://a.example/s",
            MockEngine { respond("", HttpStatusCode.Found) },
        )
        assertEquals(DownloadState.FAILED, missingLoc.state)

        // 6. http -> http cross-origin strips ALL headers (including Referer & User-Agent)
        var httpHop2Headers: Map<String, String> = emptyMap()
        val (httpCross, _) = runOfflineCase(
            "http://a.example/s",
            MockEngine { req ->
                if (req.url.host == "a.example") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://b.example/s"))
                } else {
                    httpHop2Headers = req.headers.entries().associate { (k, v) -> k.lowercase() to v.joinToString(", ") }
                    respond(ByteArray(128) { 0x42 }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "audio/mp4"))
                }
            },
        )
        assertEquals(DownloadState.COMPLETED, httpCross.state)
        assertNull(httpHop2Headers["referer"])
        assertNull(httpHop2Headers["user-agent"])
        assertNull(httpHop2Headers["cookie"])

        // 7. Post-302 fragmented BOM <!doctype html> octet-stream with pre-existing .part:
        //    truncateCount == 0, terminal state clears .part and downloadedBytes == 0
        val (bomFail, bomFiles) = runOfflineCase(
            "https://a.example/s",
            MockEngine { req ->
                if (req.url.host == "a.example") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://b.example/s"))
                } else {
                    val ch = ByteChannel(autoFlush = true)
                    val scope = CoroutineScope(Dispatchers.Default)
                    scope.launch {
                        ch.writeFully(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                        delay(5)
                        ch.writeFully("<!doctype html><html>blocked</html>".encodeToByteArray())
                        ch.close()
                    }
                    respond(ch, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                }
            },
            prePartBytes = ByteArray(32) { 0x11 },
        )
        assertEquals(DownloadState.FAILED, bomFail.state)
        assertEquals(0L, bomFail.downloadedBytes)
        assertEquals(0, bomFiles.truncateCount)
        assertTrue(bomFiles.parts.isEmpty())
        assertTrue(bomFiles.finals.isEmpty())
    }

    @Test
    fun `V-3a and V-11a LX coexistence never crosses to Bilibili and Bilibili lyrics fall back to LrclibClient`() = runBlocking {
        // 1. LX coexistence: LX fallback succeeds on backup, and when all LX fail Bilibili is called 0 times
        val kv = TrackingKv()
        val prefs = MusicPreferences(kv)
        val scripts = MemoryScriptStore()
        val recA = LxScriptRecord(
            id = "sA",
            metadata = LxScriptMetadata("SourceA"),
            rawScript = "/*A*/",
            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            isActive = true,
        )
        val recB = LxScriptRecord(
            id = "sB",
            metadata = LxScriptMetadata("SourceB"),
            rawScript = "/*B*/",
            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            isActive = false,
        )
        scripts.saveScript(recA, activate = true)
        scripts.saveScript(recB, activate = false)

        val sandbox = StubSandbox { script, _, _ ->
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${script.id} failed"))
        }
        val lxProvider = LxScriptProvider(scripts, { sandbox }, prefs)
        var biliCalls = 0
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                biliCalls++
                error("must never be called for LX track")
            }
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val wyCandidates = pipeline.planCandidates(wyTrack(), AudioQuality.Q320K)
        assertEquals(listOf("sA", "sB"), wyCandidates.map { it.scriptId })
        for (c in wyCandidates) {
            assertFailsWith<MusicDomainException> { pipeline.resolveCandidate(wyTrack(), c) }
        }
        assertEquals(0, biliCalls)

        // 1b. Coexistence offline fake-200 fallback: sA returns fake 200 HTML -> falls back to sB cleanly, Bilibili calls == 0
        val offlineSandbox = StubSandbox { script, _, quality ->
            if (script.id == "sA") {
                ResolvedAudioStream("https://cdn.lx.example/fake200.mp3", quality)
            } else {
                ResolvedAudioStream("https://cdn.lx.example/real_b.mp3", quality)
            }
        }
        val offlineLxProvider = LxScriptProvider(scripts, { offlineSandbox }, prefs)
        val offlinePipeline = DefaultAudioResolutionPipeline(scripts, offlineLxProvider, prefs, additionalProviders = listOf(biliProvider))
        val offStore = MemoryOfflineStore()
        val offFiles = MemoryFilePort()
        val offScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val audioBytes = ByteArray(128) { 0x55 }
        val offClient = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("fake200.mp3")) {
                respond("<html>blocked</html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html"))
            } else {
                respond(audioBytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "audio/mpeg"))
            }
        }) { followRedirects = false }
        val offMgr = MusicOfflineManager(offStore, offFiles, offlineLxProvider, offClient, offScope, resolutionPipeline = offlinePipeline)
        val offTrack = wyTrack("w_coexist_off")
        offMgr.enqueueTrack(offTrack, AudioQuality.Q320K)
        withTimeout(5_000L) {
            while (offStore.findById(MusicOfflineManager.itemIdFor(offTrack.key))?.state != DownloadState.COMPLETED) delay(15)
        }
        assertEquals(DownloadState.COMPLETED, offStore.findById(MusicOfflineManager.itemIdFor(offTrack.key))?.state)
        assertEquals(0, biliCalls)
        offScope.cancel()

        // 2. Bilibili track lyrics naturally fall back to LrclibClient
        var lrclibCalls = 0
        val lrclibHttp = HttpClient(MockEngine { req ->
            lrclibCalls++
            assertTrue(req.url.host.contains("lrclib.net"))
            respond(
                """{"id":1,"trackName":"Idol","artistName":"YOASOBI","syncedLyrics":"[00:01.00]Muteki no egao"}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val catalog = MusicCatalogService(listOf(StubPlatform(MusicPlatform.WY)))
        val lyricsRepo = MusicLyricsRepository(
            lrclibClient = LrclibClient(lrclibHttp, appVersion = "1.8.0"),
            platformLyricsLookup = { track -> catalog.fetchPlatformLyrics(track) },
            diskCache = null,
        )
        val doc = lyricsRepo.loadLyrics(biliTrack("BV1lyrics"))
        assertNotNull(doc)
        assertEquals(1, lrclibCalls)
        assertTrue(doc.lines.any { it.text.contains("Muteki") })

        // 3. MusicPreferences remains strictly 9 keys
        assertEquals(9, MusicPreferences.ALL_KEYS.size)
    }
}
