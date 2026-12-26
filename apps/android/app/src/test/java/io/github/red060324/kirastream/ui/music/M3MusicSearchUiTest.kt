package io.github.red060324.kirastream.ui.music

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.core.metrics.OperationSample
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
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
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.port.MusicSearchSource
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.bilibili.BilibiliAudioProvider
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class M3MusicSearchUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class Kv : KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = map[key] as? String ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { map[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class MemScripts(initial: List<LxScriptRecord> = emptyList()) : LxScriptStore {
        val flow = MutableStateFlow(initial)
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

    private class EmptyPlaylists : MusicPlaylistStore {
        override fun observePlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observePlaylist(playlistId: String): Flow<Playlist?> = MutableStateFlow(null)
        override suspend fun ensureSystemFavorites() = Unit
        override suspend fun getPlaylist(playlistId: String): Playlist? = null
        override suspend fun createCustomPlaylist(name: String, coverUrl: String) = Playlist("c", name, PlaylistKind.CUSTOM)
        override suspend fun renameCustomPlaylist(playlistId: String, newName: String) = Unit
        override suspend fun deletePlaylist(playlistId: String) = Unit
        override suspend fun addTrack(playlistId: String, track: AudioTrack) = Unit
        override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) = Unit
        override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean = false
        override fun observeFavoriteTrackKeys(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override suspend fun toggleFavorite(track: AudioTrack): Boolean = true
        override suspend fun importOrRefreshReadOnly(
            sourceCode: String, externalPlaylistId: String, externalUrl: String,
            name: String, coverUrl: String, tracks: List<AudioTrack>, syncedAtEpochMs: Long,
        ) = Playlist("i", name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun refreshImportedPlaylist(
            playlistId: String, name: String, coverUrl: String, tracks: List<AudioTrack>, syncedAtEpochMs: Long,
        ) = Playlist(playlistId, name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?) = Playlist("f", customName ?: "F", PlaylistKind.CUSTOM)
    }

    private class EmptyOfflineStore : OfflineDownloadStore {
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> = MutableStateFlow(emptyList())
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> = MutableStateFlow(emptyList())
        override suspend fun findById(id: String): OfflineDownloadItem? = null
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? = null
        override suspend fun upsert(item: OfflineDownloadItem) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class NoopFilePort : MusicOfflineFilePort {
        override fun ensureTracksDir() = Unit
        override fun partLength(partFileName: String): Long = 0L
        override fun finalLength(finalFileName: String): Long = 0L
        override fun finalExists(finalFileName: String): Boolean = false
        override fun absoluteFinalPath(finalFileName: String): String = "/tmp/$finalFileName"
        override fun appendPart(partFileName: String, buffer: ByteArray, length: Int) = Unit
        override fun truncatePart(partFileName: String) = Unit
        override fun deletePart(partFileName: String) = Unit
        override fun deleteFinal(finalFileName: String) = Unit
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean = false
        override fun listPartFileNames(): List<String> = emptyList()
    }

    private class FakeBackend : MusicPlayerBackend {
        var running = false
        var loaded = false
        override fun playMedia(track: AudioTrack, uri: String, headers: Map<String, String>, customCacheKey: String?, isOfflineLocalFile: Boolean, startPositionMs: Long) {
            loaded = true
            running = true
        }
        override fun setPlayWhenReady(play: Boolean) { running = play }
        override fun seekTo(positionMs: Long) = Unit
        override fun stopAndClear() { running = false; loaded = false }
        override fun currentPositionMs(): Long = 0L
        override fun currentDurationMs(): Long = 180_000L
        override fun hasMedia(): Boolean = loaded
        override fun isRunning(): Boolean = running
    }

    private class StubPlatform(
        override val platform: MusicPlatform,
        private val tracks: List<AudioTrack> = emptyList(),
    ) : MusicCatalogPlatform {
        override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> = tracks
        override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> = emptyList()
        override suspend fun fetchCharts(): List<MusicChartSummary> = emptyList()
        override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> = emptyList()
        override suspend fun fetchPlaylistDetail(playlistId: String) = ExternalPlaylistDetail(platform.code, playlistId, "", "", emptyList())
        override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? = null
    }

    private fun stubSandbox(): JsSandboxPort = object : JsSandboxPort {
        override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("LX"), emptyList())
        override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
            ResolvedAudioStream("https://lx.example/${track.key.trackId}.mp3", quality)
        override suspend fun evictScript(scriptId: String) = Unit
        override fun close() = Unit
    }

    private fun createBiliProvider(apiCounter: AtomicInteger, failSearch: () -> Boolean = { false }): BilibiliAudioProvider {
        val client = HttpClient(MockEngine { req ->
            apiCounter.incrementAndGet()
            val path = req.url.encodedPath
            when {
                path.endsWith("/spi") -> respond("""{"code":0,"data":{"b_3":"B3","b_4":"B4"}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                path.endsWith("/nav") -> respond(
                    """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                path.endsWith("/search/type") -> {
                    if (failSearch()) {
                        respond("""{"code":-352,"message":"risk"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    } else {
                        respond(
                            """{"code":0,"data":{"result":[{"bvid":"BV1first","title":"Bili Track 1","author":"UP1","pic":"//i1.hdslb.com/1.jpg","duration":"03:00"},{"bvid":"BV1second","title":"Bili Track 2","author":"UP2","pic":"//i1.hdslb.com/2.jpg","duration":"03:10"}]}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                path.endsWith("/view") -> respond("""{"code":0,"data":{"cid":101,"pages":[{"cid":101,"page":1}]}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                path.endsWith("/playurl") -> respond(
                    """{"code":0,"data":{"dash":{"audio":[{"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"https://upos.bilivideo.com/b1.m4s?deadline=2999999999"}]}}}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })
        return BilibiliAudioProvider(client)
    }

    @Test
    @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h850dp")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun firstVisibleSourceDeterminesOneTimedResultEvenAfterPaging() {
        var now = 0L
        val timings = FeatureTimings { now }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = object : MusicSearchSource {
            override val providerId = SourceProviderId.LX_SCRIPT
            override val sourceCode = "local"
            override val displayName = "测试曲库"
            override suspend fun searchTracks(query: String, limit: Int) = searchTracks(query, limit, 1)
            override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
                gate.await()
                if (query == "fail") error("private")
                return List(limit) {
                    AudioTrack(AudioTrackKey(providerId, sourceCode, "$page-$it"), "Title $it", "Artist")
                }
            }
        }
        val catalog = MusicCatalogService(listOf(StubPlatform(MusicPlatform.WY)), listOf(source))
        val model = MusicSearchViewModel(catalog, timings)
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val provider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val offline = MusicOfflineManager(EmptyOfflineStore(), NoopFilePort(), provider, client, scope, resolutionPipeline = pipeline)
        val controller = MusicPlaybackController(
            pipeline, MusicLyricsRepository(LrclibClient(client), { null }), offline, prefs,
            InMemoryMediaFocusCoordinator(), FakeBackend(), scope,
        )
        val visible = mutableStateOf(false)
        lateinit var host: android.view.View
        fun draw() {
            composeRule.runOnIdle {
                now += 50
                visible.value = true
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                try { host.draw(Canvas(bitmap)) } finally { bitmap.recycle() }
            }
        }
        try {
            composeRule.setContent {
                host = LocalView.current
                KiraStreamTheme {
                    Box(Modifier.drawWithContent { if (visible.value) drawContent() }) {
                        MusicSearchScreen(
                            catalog, scripts, EmptyPlaylists(), offline, controller, onOpenSources = {},
                            onBack = {}, viewModel = model,
                        )
                    }
                }
            }
            composeRule.runOnIdle {
                model.submitSearch("   ")
                model.submitSearch("local fixture")
                model.selectSource(source.sourceCode)
            }
            composeRule.waitForIdle()
            assertTrue(model.uiState.value.isInitialSearching)
            now += 100
            gate.complete(Unit)
            composeRule.waitForIdle()
            assertEquals(20, model.uiState.value.sources[source.sourceCode]?.tracks?.size)
            assertTrue(timings.snapshot().isEmpty())
            draw()
            assertEquals(OperationSample(Feature.SONG_SEARCH, OperationResult.SUCCESS, 150L), timings.snapshot().single())
            composeRule.runOnIdle { model.loadNextPage(source.sourceCode) }
            draw()
            assertEquals(40, model.uiState.value.sources[source.sourceCode]?.tracks?.size)
            composeRule.runOnIdle { model.selectSource("wy") }
            draw()
            assertEquals(1, timings.snapshot().size)
            composeRule.runOnIdle {
                visible.value = false
                model.selectSource(source.sourceCode)
                model.submitSearch("fail")
            }
            composeRule.waitForIdle()
            assertEquals(1, timings.snapshot().size)
            draw()
            composeRule.onNodeWithText("测试曲库搜索失败").assertIsDisplayed()
            assertEquals(OperationSample(Feature.SONG_SEARCH, OperationResult.FAILURE, 50L), timings.snapshot().first())
            assertEquals(2, timings.snapshot().size)
        } finally {
            controller.clearSession()
            scope.cancel()
            client.close()
        }
    }

    @Test
    fun `V-6a zero LX scripts search screen idle zero network, neutral empty state, Bilibili chip hides bar, plays and playNext works, error isolated`() {
        val biliApiCalls = AtomicInteger(0)
        var failBiliSearch = false
        val biliProvider = createBiliProvider(biliApiCalls, failSearch = { failBiliSearch })
        val wyTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "w1"), "NetEase Song", "Artist")
        val catalog = MusicCatalogService(
            platforms = listOf(
                StubPlatform(MusicPlatform.WY, listOf(wyTrack)),
                StubPlatform(MusicPlatform.TX),
                StubPlatform(MusicPlatform.KW),
                StubPlatform(MusicPlatform.KG),
                StubPlatform(MusicPlatform.MG),
            ),
            extraSearchSources = listOf(biliProvider),
        )
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val offline = MusicOfflineManager(EmptyOfflineStore(), NoopFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), scope, resolutionPipeline = pipeline)
        val lyrics = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), "1.8.0"), { null }, null)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = lyrics,
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = FakeBackend(),
            scope = scope,
        )

        composeRule.setContent {
            KiraStreamTheme {
                MusicSearchScreen(
                    catalogService = catalog,
                    scriptStore = scripts,
                    playlistStore = EmptyPlaylists(),
                    offlineManager = offline,
                    controller = controller,
                    onOpenSources = {},
                    onBack = {},
                    resolutionPipeline = pipeline,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Idle entry: zero Bilibili network, neutral empty text, 6 chips incl. bili, empty LX bar visible on wy
        assertEquals(0, biliApiCalls.get())
        composeRule.onNodeWithText("输入关键词搜索曲库").assertIsDisplayed()
        composeRule.onNodeWithTag("music_search_platform_wy").assertIsDisplayed()
        composeRule.onNodeWithTag("music_search_platform_bili").assertIsDisplayed()
        composeRule.onNodeWithTag("music_search_empty_source_bar").assertIsDisplayed()

        // 2. Search -> on wy chip, clicking NetEase track shows "尚未配置音源脚本"
        composeRule.onNodeWithTag("music_search_input").performTextInput("Idol")
        composeRule.onNodeWithTag("music_search_input").performImeAction()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("music_track_wy_w1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("music_track_wy_w1").performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("music_search_source_hint").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("尚未配置音源脚本").assertIsDisplayed()

        // 3. Switch to Bilibili chip -> empty LX bar disappears & old playHint cleared
        composeRule.onNodeWithTag("music_search_platform_bili").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("music_search_empty_source_bar").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("music_search_source_hint").fetchSemanticsNodes().size)

        // 4. Switch back to wy -> empty LX bar restored, then back to bili
        composeRule.onNodeWithTag("music_search_platform_wy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("music_search_empty_source_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("music_search_platform_bili").performClick()
        composeRule.waitForIdle()

        // 5. Click Bilibili track 1 -> plays with isPlaying == true && error == null (0 LX scripts!)
        composeRule.onNodeWithTag("music_track_bili_BV1first").performClick()
        composeRule.waitUntil(3_000L) { controller.state.value.isPlaying }
        assertTrue(controller.state.value.isPlaying)
        assertNull(controller.state.value.error)
        assertEquals("BV1first", controller.state.value.currentTrack?.key?.trackId)

        // 6. Click "下一首播放" on Bilibili track 2 -> inserts at currentIndex + 1
        composeRule.onNodeWithTag("music_track_play_next_bili_BV1second").performClick()
        composeRule.waitForIdle()
        val st = controller.state.value
        assertEquals(2, st.queue.size)
        assertEquals("BV1second", st.queue[st.currentIndex + 1].key.trackId)

        // 7. Bilibili search failure is isolated to Bilibili tab (wy results still intact)
        failBiliSearch = true
        composeRule.onNodeWithTag("music_search_input").performImeAction()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithText("Bilibili搜索失败").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Bilibili搜索失败").assertIsDisplayed()
        composeRule.onNodeWithTag("music_search_platform_wy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("music_track_wy_w1").assertIsDisplayed()

        scope.cancel()
    }

    @Test
    fun `V-6a single wy-only LX script clicking tx track still displays exact unsupported platform message`() {
        val biliProvider = createBiliProvider(AtomicInteger(0))
        val txTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "tx", "t1"), "QQ Song", "Artist")
        val catalog = MusicCatalogService(
            platforms = listOf(
                StubPlatform(MusicPlatform.WY),
                StubPlatform(MusicPlatform.TX, listOf(txTrack)),
                StubPlatform(MusicPlatform.KW),
                StubPlatform(MusicPlatform.KG),
                StubPlatform(MusicPlatform.MG),
            ),
            extraSearchSources = listOf(biliProvider),
        )
        val prefs = MusicPreferences(Kv()).apply { setAutoFallbackEnabled(false) }
        val wyOnlyScript = LxScriptRecord(
            id = "wy_only",
            metadata = LxScriptMetadata("WyOnly"),
            rawScript = "/*wy*/",
            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            isActive = true,
        )
        val scripts = MemScripts(listOf(wyOnlyScript))
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val offline = MusicOfflineManager(EmptyOfflineStore(), NoopFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), scope, resolutionPipeline = pipeline)
        val lyrics = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), "1.8.0"), { null }, null)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = lyrics,
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = FakeBackend(),
            scope = scope,
        )

        composeRule.setContent {
            KiraStreamTheme {
                MusicSearchScreen(
                    catalogService = catalog,
                    scriptStore = scripts,
                    playlistStore = EmptyPlaylists(),
                    offlineManager = offline,
                    controller = controller,
                    onOpenSources = {},
                    onBack = {},
                    resolutionPipeline = pipeline,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("music_search_input").performTextInput("QQ")
        composeRule.onNodeWithTag("music_search_input").performImeAction()
        composeRule.onNodeWithTag("music_search_platform_tx").performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("music_track_tx_t1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("music_track_tx_t1").performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("music_search_source_hint").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("当前可用音源不支持QQ音乐").assertIsDisplayed()

        scope.cancel()
    }
}
