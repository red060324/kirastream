package io.github.red060324.kirastream.ui.music

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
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
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.ui.navigation.musicSearchRoute
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Covers V-1.b, V-2.a (UI), V-3.b, V-4.a (production musicSearchRoute), V-5.a, V-10.a, V-11.a (UI), and V-14.a.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicCatalogAndFallbackUiTest {

    @get:Rule
    val ui = createComposeRule()

    private class MemKv : KeyValueStore {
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

    private class MemScripts : LxScriptStore {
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

    private class MemPlaylists : MusicPlaylistStore {
        val favorites = MutableStateFlow<Set<String>>(emptySet())
        val addedToCustom = mutableListOf<AudioTrackKey>()
        private val playlists = MutableStateFlow(
            listOf(
                Playlist("system:favorites", "我喜欢的音乐", PlaylistKind.FAVORITES),
                Playlist("custom_1", "自建歌单", PlaylistKind.CUSTOM),
            ),
        )
        override fun observePlaylists() = playlists
        override fun observePlaylist(playlistId: String) = playlists.map { it.firstOrNull { p -> p.id == playlistId } }
        override suspend fun ensureSystemFavorites() {}
        override suspend fun getPlaylist(playlistId: String) = playlists.value.firstOrNull { it.id == playlistId }
        override suspend fun createCustomPlaylist(name: String, coverUrl: String) = Playlist("c_$name", name, PlaylistKind.CUSTOM)
        override suspend fun renameCustomPlaylist(playlistId: String, newName: String) {}
        override suspend fun deletePlaylist(playlistId: String) {}
        override suspend fun addTrack(playlistId: String, track: AudioTrack) { addedToCustom += track.key }
        override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) {}
        override suspend fun isFavorite(trackKey: AudioTrackKey) = trackKey.serialized in favorites.value
        override fun observeFavoriteTrackKeys() = favorites
        override suspend fun toggleFavorite(track: AudioTrack): Boolean {
            val next = favorites.value.toMutableSet()
            val added = if (track.key.serialized in next) { next.remove(track.key.serialized); false } else { next.add(track.key.serialized); true }
            favorites.value = next
            return added
        }
        override suspend fun importOrRefreshReadOnly(sourceCode: String, externalPlaylistId: String, externalUrl: String, name: String, coverUrl: String, tracks: List<AudioTrack>, syncedAtEpochMs: Long) = error("unused")
        override suspend fun refreshImportedPlaylist(playlistId: String, name: String, coverUrl: String, tracks: List<AudioTrack>, syncedAtEpochMs: Long) = error("unused")
        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?) = error("unused")
    }

    private class MemOfflineStore : OfflineDownloadStore {
        val items = MutableStateFlow<List<OfflineDownloadItem>>(emptyList())
        val upsertCount = AtomicInteger(0)
        override fun observeAll(domainId: io.github.red060324.kirastream.core.domain.model.DomainId?) =
            items.map { list -> if (domainId == null) list else list.filter { it.domainId == domainId } }
        override fun observeByGroup(domainId: io.github.red060324.kirastream.core.domain.model.DomainId, groupId: String) =
            items.map { list -> list.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String) = items.value.firstOrNull { it.id == id }
        override suspend fun findByItemKey(domainId: io.github.red060324.kirastream.core.domain.model.DomainId, groupId: String, itemKey: String) =
            items.value.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) {
            upsertCount.incrementAndGet()
            items.value = items.value.filterNot { it.id == item.id } + item
        }
        override suspend fun deleteById(id: String) {
            items.value = items.value.filterNot { it.id == id }
        }
    }

    private class NoopFiles : MusicOfflineFilePort {
        override fun ensureTracksDir() {}
        override fun partLength(partFileName: String) = 0L
        override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) {}
        override fun truncatePart(partFileName: String) {}
        override fun deletePart(partFileName: String) {}
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String) = false
        override fun finalExists(finalFileName: String) = false
        override fun finalLength(finalFileName: String) = 0L
        override fun absoluteFinalPath(finalFileName: String) = "/tmp/$finalFileName"
        override fun deleteFinal(finalFileName: String) {}
        override fun listPartFileNames() = emptyList<String>()
    }

    private class SimpleBackend : MusicPlayerBackend {
        var playing = false
        override fun playMedia(track: AudioTrack, uri: String, headers: Map<String, String>, customCacheKey: String?, isOfflineLocalFile: Boolean, startPositionMs: Long) { playing = true }
        override fun setPlayWhenReady(play: Boolean) { playing = play }
        override fun seekTo(positionMs: Long) {}
        override fun stopAndClear() { playing = false }
        override fun currentPositionMs() = 10_000L
        override fun currentDurationMs() = 240_000L
        override fun hasMedia() = playing
        override fun isRunning() = playing
    }

    private fun track(platform: String, id: String, title: String = "晴天", artist: String = "周杰伦") =
        AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, platform, id), title, artist, durationMs = 240_000L)

    @Test
    fun v1b_v2a_discoverHub_threePages_loadMore_refreshWrapOnExact18_andCancelLoadMoreOnSwitch() {
        val wyRequestedPages = mutableListOf<Int>()
        var failWyPage2Once = false
        val loadMoreGate = CompletableDeferred<Unit>()
        var gateWyPage2 = false

        fun pageCards(code: String, page: Int): List<MusicDiscoverPlaylist> =
            (1..18).map { i -> MusicDiscoverPlaylist("${code}_p${page}_$i", code, "$code P$page #$i") }

        val wyAdapter = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun fetchDiscoverPlaylists(limit: Int) = fetchDiscoverPlaylists(limit, 1)
            override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
                wyRequestedPages += page
                if (page == 2 && gateWyPage2) {
                    loadMoreGate.await()
                }
                if (page == 2 && failWyPage2Once) {
                    failWyPage2Once = false
                    error("temp page2 error")
                }
                return if (page in 1..3) pageCards("wy", page) else emptyList()
            }
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }

        // TX has exact 18 items (1 full page, page 2 is empty -> refresh wraps to page 1 cleanly!)
        val txRequestedPages = mutableListOf<Int>()
        val txAdapter = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.TX
            override suspend fun fetchDiscoverPlaylists(limit: Int) = fetchDiscoverPlaylists(limit, 1)
            override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
                txRequestedPages += page
                return if (page == 1) pageCards("tx", 1) else emptyList()
            }
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }

        var opened = ""
        val service = MusicCatalogService(listOf(wyAdapter, txAdapter))
        ui.setContent {
            KiraStreamTheme {
                MusicHubScreen(service, {}, {}, { code, id -> opened = "$code:$id" }, { _, _ -> })
            }
        }

        // 1) WY Page 1 loaded -> scroll bottom triggers Page 2 append -> click refresh loads Page 3 replacing grid!
        ui.onNodeWithTag("music_discover_card_wy_wy_p1_1").assertIsDisplayed()
        ui.onNodeWithTag("music_discover_grid").performScrollToIndex(17)
        ui.waitForIdle()
        // Scroll to middle of page 2 (index 25, not index 35 which would prematurely trigger page 3)
        ui.onNodeWithTag("music_discover_grid").performScrollToIndex(25)
        ui.waitForIdle()
        ui.onNodeWithTag("music_discover_card_wy_wy_p2_8").assertIsDisplayed()

        ui.onNodeWithTag("music_discover_refresh").performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("music_discover_card_wy_wy_p3_1").assertIsDisplayed()
        ui.onNodeWithTag("music_discover_card_wy_wy_p1_1").assertDoesNotExist()
        ui.onNodeWithTag("music_discover_card_wy_wy_p3_1").performClick()
        assertEquals("wy:wy_p3_1", opened)

        // 2) TX exact multiple of 18: refresh tries page 2 (empty) -> auto-wraps to page 1 (NO false empty screen!)
        ui.onNodeWithTag("music_hub_platform_tx").performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("music_discover_card_tx_tx_p1_1").assertIsDisplayed()
        ui.onNodeWithTag("music_discover_refresh").performClick()
        ui.waitForIdle()
        assertTrue("TX refresh must try page 2 then wrap back to page 1", txRequestedPages.containsAll(listOf(1, 2)))
        ui.onNodeWithTag("music_discover_card_tx_tx_p1_1").assertIsDisplayed()
        ui.onNodeWithText("暂无推荐歌单").assertDoesNotExist()

        // 3) Pending load-more on WY cancelled by platform switch -> late result doesn't pollute TX & switching back can load page 2!
        ui.onNodeWithTag("music_hub_platform_wy").performClick()
        ui.waitForIdle()
        gateWyPage2 = true
        ui.onNodeWithTag("music_discover_grid").performScrollToIndex(17)
        ui.waitForIdle()
        // Switch away to TX while WY page 2 is still pending -> cancels loadMoreJob and resets isLoadingMore
        ui.onNodeWithTag("music_hub_platform_tx").performClick()
        ui.waitForIdle()
        gateWyPage2 = false
        loadMoreGate.complete(Unit)
        ui.waitForIdle()
        ui.onNodeWithTag("music_discover_card_tx_tx_p1_1").assertIsDisplayed()
        // Switch back to WY -> can still refresh & fail page 2 -> click retry retries page 2 cleanly!
        ui.onNodeWithTag("music_hub_platform_wy").performClick()
        ui.waitForIdle()
        failWyPage2Once = true
        ui.onNodeWithTag("music_discover_refresh").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("刷新失败，显示上次结果 · 点击重试").assertIsDisplayed().performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("music_discover_card_wy_wy_p2_1").assertIsDisplayed()
    }

    @Test
    fun v3b_v4a_v5a_productionMusicSearchRoute_retainsStateAcrossPlayerNav_andHandlesPaginationConcurrency() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            runBlocking {
                scripts.saveScript(
                    LxScriptRecord("s1", LxScriptMetadata("全能源"), "//s1", listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))), isActive = true),
                    activate = true,
                )
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("s"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.invalid/ok.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(MemOfflineStore(), NoopFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })), { null })
            val controller = MusicPlaybackController(pipeline, lyrics, offlineMgr, prefs, InMemoryMediaFocusCoordinator(), SimpleBackend(), scope)
            val playlists = MemPlaylists()

            val txQueries = mutableListOf<Pair<String, Int>>()
            val wyPage1Calls = AtomicInteger(0)
            val wyPage2Calls = AtomicInteger(0)
            var failTxPage2Once = false

            fun makeAdapter(p: MusicPlatform) = object : MusicCatalogPlatform {
                override val platform = p
                override suspend fun searchTracks(query: String, limit: Int) = searchTracks(query, limit, 1)
                override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
                    if (p == MusicPlatform.WY && page == 1) wyPage1Calls.incrementAndGet()
                    if (p == MusicPlatform.WY && page == 2) wyPage2Calls.incrementAndGet()
                    if (p == MusicPlatform.TX) {
                        txQueries += query to page
                        if (page == 2 && failTxPage2Once) {
                            failTxPage2Once = false
                            throw MusicDomainException(MusicError.NetworkFailure(500, "tx p2 error"))
                        }
                    }
                    if (page > 2) return emptyList()
                    val start = (page - 1) * 20 + 1
                    return (start until start + 20).map { i ->
                        track(p.code, "${p.code}_${query}_$i", "$query-${p.code}-$i", "歌手")
                    }
                }
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }

            val catalogService = MusicCatalogService(MusicPlatform.entries.map(::makeAdapter))
            var prefill by mutableStateOf<String?>("周杰伦")
            lateinit var navRef: androidx.navigation.NavHostController

            ui.setContent {
                KiraStreamTheme {
                    val nav = rememberNavController()
                    navRef = nav
                    NavHost(navController = nav, startDestination = "hub") {
                        composable("hub") {
                            Button(onClick = { nav.navigate("music_search") }) { Text("去搜索") }
                        }
                        musicSearchRoute(
                            catalogService = catalogService,
                            scriptStore = scripts,
                            playlistStore = playlists,
                            offlineManager = offlineMgr,
                            controller = controller,
                            prefillQuery = { prefill },
                            onConsumePrefillQuery = { prefill = null },
                            onOpenSources = {},
                            onBack = { nav.popBackStack() },
                            resolutionPipeline = pipeline,
                        )
                        composable("music_player") {
                            Button(onClick = { nav.popBackStack() }) { Text("从播放页返回") }
                        }
                    }
                }
            }

            // Navigate to production musicSearchRoute with prefillQuery="周杰伦"
            ui.onNodeWithText("去搜索").performClick()
            ui.waitForIdle()
            assertEquals(1, wyPage1Calls.get())

            // Switch to TX, trigger page 2 error -> scroll to footer retry -> loads page 2 (40 items) while WY stays at page 1!
            failTxPage2Once = true
            ui.onNodeWithTag("music_search_platform_tx").performClick()
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_result_list").performScrollToIndex(19)
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_result_list").performScrollToNode(hasTestTag("music_search_load_more_retry"))
            ui.onNodeWithTag("music_search_load_more_retry").assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertEquals("WY must remain untouched at page 1 while TX paginates", 0, wyPage2Calls.get())
            ui.onNodeWithTag("music_search_result_list").performScrollToIndex(30)
            ui.waitForIdle()
            ui.onNodeWithText("周杰伦-tx-31").assertIsDisplayed()

            // Modify input field text WITHOUT submitting, then scroll to end (triggers page 3 empty -> end footer) — must still query committedQuery="周杰伦"!
            ui.onNodeWithTag("music_search_input").performTextClearance()
            ui.onNodeWithTag("music_search_input").performTextInput("林俊杰未提交")
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_result_list").performScrollToIndex(39)
            ui.waitForIdle()
            assertTrue("Pagination must query page 3 using committedQuery", txQueries.any { it == ("周杰伦" to 3) })
            assertTrue("Pagination must strictly use committedQuery, never uncommitted input", txQueries.none { it.first == "林俊杰未提交" })
            ui.onNodeWithTag("music_search_result_list").performScrollToNode(hasTestTag("music_search_end_footer"))
            ui.onNodeWithTag("music_search_end_footer").assertIsDisplayed()

            // V-4.a: Unsupported hint clears automatically when auto-fallback is enabled & notifyConfigChanged() fires!
            prefs.setAutoFallbackEnabled(false)
            pipeline.notifyConfigChanged()
            ui.onNodeWithTag("music_search_result_list").performScrollToIndex(38)
            ui.waitForIdle()
            ui.onNodeWithText("周杰伦-tx-40").performClick()
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_source_hint").assertIsDisplayed()
            prefs.setAutoFallbackEnabled(true)
            pipeline.notifyConfigChanged()
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_source_hint").assertDoesNotExist()

            // Navigate to music_player and popBackStack() -> state & 40 items retained with ZERO re-search!
            ui.runOnUiThread { navRef.navigate("music_player") }
            ui.waitForIdle()
            ui.onNodeWithText("从播放页返回").performClick()
            ui.waitForIdle()
            assertEquals("Returning from music_player must NOT re-trigger initial search", 1, wyPage1Calls.get())
            ui.onNodeWithText("周杰伦-tx-40").assertIsDisplayed()

            // Clicking a track in search triggers single-track insert playback
            ui.onNodeWithText("周杰伦-tx-40").performClick()
            ui.waitUntil(3_000L) { controller.state.value.currentTrack?.key?.trackId == "tx_周杰伦_40" }

            // Pop music_search back to hub and re-enter -> ViewModel cleared, clean initial state!
            ui.runOnUiThread { navRef.popBackStack() }
            ui.waitForIdle()
            ui.onNodeWithText("去搜索").performClick()
            ui.waitForIdle()
            ui.onNodeWithText("输入关键词搜索五平台曲库").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun v5a_stateHolder_outOfOrderSearch_andDuplicatePaginationGuard(): Unit = runBlocking {
        val gateA = CompletableDeferred<List<AudioTrack>>()
        var loadMoreGate = CompletableDeferred<List<AudioTrack>>()
        val page2Calls = AtomicInteger(0)

        val wyAdapter = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = searchTracks(query, limit, 1)
            override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
                if (query == "slowA" && page == 1) return gateA.await()
                if (page == 2) {
                    page2Calls.incrementAndGet()
                    return loadMoreGate.await()
                }
                return (1..20).map { i -> track("wy", "${query}_$i", "$query #$i", "S") }
            }
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val holder = MusicSearchStateHolder(MusicCatalogService(listOf(wyAdapter)), scope)
        // Out-of-order: submit slowA, then fastB, then complete slowA -> fastB must NOT be overwritten!
        holder.submitSearch("slowA")
        holder.submitSearch("fastB")
        gateA.complete((1..20).map { i -> track("wy", "slowA_$i", "slowA #$i", "S") })
        assertEquals("fastB", holder.uiState.value.committedQuery)
        assertEquals("fastB_1", holder.uiState.value.platforms[MusicPlatform.WY]?.tracks?.first()?.key?.trackId)

        // Duplicate concurrent loadNextPage calls emit only 1 request; all-duplicate response sets hasMore=false!
        holder.loadNextPage(MusicPlatform.WY)
        holder.loadNextPage(MusicPlatform.WY)
        assertEquals(1, page2Calls.get())
        loadMoreGate.complete((1..20).map { i -> track("wy", "fastB_$i", "fastB #$i", "S") }) // 100% duplicate
        assertEquals(false, holder.uiState.value.platforms[MusicPlatform.WY]?.hasMore)
        assertEquals(20, holder.uiState.value.platforms[MusicPlatform.WY]?.tracks?.size)

        // New search submitted while loadNextPage for old query is pending -> stale page-2 result discarded!
        loadMoreGate = CompletableDeferred()
        holder.submitSearch("queryC")
        holder.loadNextPage(MusicPlatform.WY)
        holder.submitSearch("queryD")
        loadMoreGate.complete((21..40).map { i -> track("wy", "queryC_$i", "queryC #$i", "S") })
        assertEquals("queryD", holder.uiState.value.committedQuery)
        assertEquals(20, holder.uiState.value.platforms[MusicPlatform.WY]?.tracks?.size)
        assertTrue(holder.uiState.value.platforms[MusicPlatform.WY]?.tracks?.none { it.key.trackId.startsWith("queryC_") } == true)
        scope.cancel()
    }

    @Test
    fun v10a_v14a_sourceConfigDesc_andPlayerCrossPlatformBadge_favAndDownloadGuard() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            runBlocking {
                scripts.saveScript(
                    LxScriptRecord("s1", LxScriptMetadata("星海源"), "//s1", listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K)), LxPlatformCapability("tx", listOf(AudioQuality.Q320K))), isActive = true),
                    activate = true,
                )
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("s"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    if (track.key.sourceCode == "wy") throw MusicDomainException(MusicError.NetworkFailure(403, "wy down"))
                    return ResolvedAudioStream("https://cdn.invalid/tx.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val txAdapter = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int) = listOf(track("tx", "2002", "晴天", "周杰伦"))
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val catalogService = MusicCatalogService(listOf(txAdapter))
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineStore = MemOfflineStore()
            val offlineMgr = MusicOfflineManager(offlineStore, NoopFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })), { null })
            val controller = MusicPlaybackController(pipeline, lyrics, offlineMgr, prefs, InMemoryMediaFocusCoordinator(), SimpleBackend(), scope, catalogService = catalogService)
            val playlists = MemPlaylists()

            val wyOrigin = track("wy", "1001", "晴天", "周杰伦")
            controller.playTrack(wyOrigin)

            var showSources by mutableStateOf(true)
            ui.setContent {
                KiraStreamTheme {
                    if (showSources) {
                        MusicSourceConfigScreen(scripts, provider, catalogService, prefs, onBack = {})
                    } else {
                        MusicPlayerScreen(
                            controller = controller,
                            playlistStore = playlists,
                            scriptStore = scripts,
                            offlineManager = offlineMgr,
                            catalogService = catalogService,
                            onBack = {},
                            onOpenSources = {},
                        )
                    }
                }
            }

            // V-10.a: Auto-fallback description visible in MusicSourceConfigScreen
            ui.onNodeWithTag("music_auto_fallback_desc").assertIsDisplayed()

            // V-14.a: Cross-platform badge visible on MusicPlayerScreen even after transient 2.6s banner clears
            ui.waitUntil(3_000L) { controller.state.value.fallbackPlaybackTrack != null }
            showSources = false
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(3_500L)
            ui.waitForIdle()
            ui.onNodeWithTag("music_player_fallback_badge").assertIsDisplayed()
            ui.onNodeWithText("已切至 QQ音乐 · 星海源").assertIsDisplayed()

            // Clicking ♥ targets originTrack wy:1001
            ui.onNodeWithTag("music_player_fav_btn").performClick()
            ui.waitForIdle()
            assertTrue(wyOrigin.key.serialized in playlists.favorites.value)

            // Clicking ＋ adds originTrack wy:1001 to custom playlist
            ui.onNodeWithTag("music_player_add_playlist_btn").performClick()
            ui.waitForIdle()
            ui.onNodeWithTag("add_playlist_item_custom_1").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitUntil(3_000L) { wyOrigin.key in playlists.addedToCustom }
            assertTrue(wyOrigin.key in playlists.addedToCustom)

            // Clicking ⬇ in cross-platform mode shows guidance & DOES NOT enqueue download!
            ui.onNodeWithTag("music_player_download_btn").performClick()
            ui.waitForIdle()
            assertEquals("Cross-platform download click must NOT enqueue doomed origin download", 0, offlineStore.upsertCount.get())
            ui.onNodeWithText("当前正由跨平台音源替播，离线下载仅支持原平台曲目；如需下载请通过「更多 → 换源」手动切换").assertIsDisplayed()

            // Switching track clears fallbackPlaybackTrack and hides badge
            controller.playTrack(track("tx", "direct_tx", "简单爱", "周杰伦"))
            ui.waitUntil(3_000L) { controller.state.value.fallbackPlaybackTrack == null }
            ui.waitForIdle()
            ui.onNodeWithTag("music_player_fallback_badge").assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun v11a_v15a_searchScreen_autoFallbackOffBlocksUnsupported_autoFallbackOnAdmitsCrossPlatform() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            runBlocking {
                // Only WY script installed; KW is NOT directly supported
                scripts.saveScript(
                    LxScriptRecord("sWy", LxScriptMetadata("网易专源"), "//wy", listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))), isActive = true),
                    activate = true,
                )
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("s"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.invalid/${track.key.sourceCode}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val kwAdapter = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.KW
                override suspend fun searchTracks(query: String, limit: Int) = listOf(track("kw", "kw_99", "晴天", "周杰伦"))
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val wyAdapter = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.WY
                override suspend fun searchTracks(query: String, limit: Int) = listOf(track("wy", "wy_88", "晴天", "周杰伦"))
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val catalogService = MusicCatalogService(listOf(wyAdapter, kwAdapter))
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(MemOfflineStore(), NoopFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })), { null })
            val controller = MusicPlaybackController(pipeline, lyrics, offlineMgr, prefs, InMemoryMediaFocusCoordinator(), SimpleBackend(), scope, catalogService = catalogService)
            val playlists = MemPlaylists()

            prefs.setAutoFallbackEnabled(false)
            ui.setContent {
                KiraStreamTheme {
                    MusicSearchScreen(
                        catalogService = catalogService,
                        scriptStore = scripts,
                        playlistStore = playlists,
                        offlineManager = offlineMgr,
                        controller = controller,
                        prefillQuery = "晴天",
                        onOpenSources = {},
                        onBack = {},
                        resolutionPipeline = pipeline,
                    )
                }
            }

            // Switch to KW (unsupported by sWy) with autoFallback OFF -> blocked with unsupported hint, zero playback!
            ui.onNodeWithTag("music_search_platform_kw").performClick()
            ui.waitForIdle()
            ui.onNodeWithText("周杰伦").performClick()
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_source_hint").assertIsDisplayed()
            assertEquals(null, controller.state.value.currentTrack)

            // Enable autoFallback -> hint clears and clicking KW track admits playback & transparently falls back to WY!
            prefs.setAutoFallbackEnabled(true)
            pipeline.notifyConfigChanged()
            ui.waitForIdle()
            ui.onNodeWithTag("music_search_source_hint").assertDoesNotExist()
            ui.onNodeWithText("周杰伦").performClick()
            ui.waitUntil(3_000L) {
                controller.state.value.currentTrack?.key?.trackId == "kw_99" &&
                    controller.state.value.fallbackPlaybackTrack?.key?.sourceCode == "wy"
            }
        } finally {
            scope.cancel()
        }
    }
}
