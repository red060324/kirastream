package io.github.red060324.kirastream.ui.music

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MiniPlayerControlsMode
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityPolicy
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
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
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.music.provider.Sha256
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class M25MusicUiAndDebounceTest {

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

    private class MemScripts : LxScriptStore {
        val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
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
        override suspend fun createCustomPlaylist(name: String, coverUrl: String) =
            Playlist("c1", name, PlaylistKind.CUSTOM)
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
        ) = Playlist("imp", name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun refreshImportedPlaylist(
            playlistId: String, name: String, coverUrl: String, tracks: List<AudioTrack>, syncedAtEpochMs: Long,
        ) = Playlist(playlistId, name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?) =
            Playlist("fork", customName ?: "Fork", PlaylistKind.CUSTOM)
    }

    private class StubPlatform(
        override val platform: MusicPlatform,
        private val tracks: List<AudioTrack> = emptyList(),
    ) : MusicCatalogPlatform {
        override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> = emptyList()
        override suspend fun fetchCharts(): List<MusicChartSummary> = emptyList()
        override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> = tracks
        override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> = tracks
        override suspend fun fetchPlaylistDetail(playlistId: String) = ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = "DupList",
            coverUrl = "",
            tracks = tracks,
        )
        override suspend fun fetchLyrics(track: AudioTrack): io.github.red060324.kirastream.music.domain.LyricsDocument? = null
    }

    private fun track(id: String, source: String = "wy") = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = "Track $id",
        artist = "Artist",
        durationMs = 180_000L,
    )

    /** V-10.a / V-11.a: Real MiniPlayerVisibilityPolicy + 300 ms debounce on MiniPlayerBar with mainClock.autoAdvance = false. */
    @Test
    fun miniPlayerLoadingIntent_and300msDebounce_withRealVisibilityPolicyAndInstanceReset() {
        composeRule.mainClock.autoAdvance = false
        val t1 = track("1")
        val t2 = track("2")
        var state by mutableStateOf(
            MusicPlaybackUiState(
                queue = listOf(t1, t2),
                currentIndex = 0,
                isPlaying = false,
                isResolving = true,
                instance = 1L,
            ),
        )
        var route by mutableStateOf("detail/1")
        var pauseClicked = 0

        composeRule.setContent {
            KiraStreamTheme {
                val visibility = MiniPlayerVisibilityPolicy.evaluate(
                    route = route,
                    hasActiveTrack = state.hasActiveTrack,
                    isPlaying = state.isPlaybackActiveOrLoading,
                    dismissedWhilePlaying = state.dismissedWhilePlaying,
                    isExclusiveForegroundActive = false,
                )
                MiniPlayerHostOverlay(
                    visibilityState = visibility,
                    playbackState = state,
                    showBottomBar = false,
                    bottomBarHeight = 0.dp,
                    onMeasuredHeightChanged = {},
                    onOpenFullPlayer = {},
                    onTogglePlayPause = {
                        pauseClicked++
                        state = state.copy(isPlaying = false, isResolving = false, isBuffering = false)
                    },
                    onDismissWhilePlaying = {},
                    onRestoreFromDismissed = {},
                    onCloseSession = {},
                )
            }
        }

        // Loading on anime detail route stays Expanded(PLAYING_PAUSE), NOT Hidden and NOT PAUSED_PLAY_AND_CLOSE_X
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("mini_player_expanded").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("暂停").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Fast load (~132 ms) -> never flashes spinner
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Still under 300 ms (~288 ms) -> no spinner yet, Pause icon visible
        composeRule.mainClock.advanceTimeBy(140L)
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithContentDescription("暂停").assertIsDisplayed()

        // Crosses 300 ms (~334 ms) -> spinner appears!
        composeRule.mainClock.advanceTimeBy(30L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("mini_player_play_spinner", useUnmergedTree = true).assertIsDisplayed()

        // Track switch A->B (instance 1->2) resets debounce timer immediately!
        state = state.copy(currentIndex = 1, instance = 2L, isResolving = true, isPlaying = false)
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.mainClock.advanceTimeBy(150L)
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Clicking Pause mid-load (at 150 ms) cancels immediately and flips to real paused state
        route = "music"
        composeRule.onNodeWithTag("mini_player_toggle_btn").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(1, pauseClicked)
        assertTrue(composeRule.onAllNodesWithTag("mini_player_play_spinner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("mini_player_close_btn").assertIsDisplayed()

        // Verify MiniPlayerVisibilityPolicy directly for paused vs loading on anime detail
        assertEquals(
            MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PLAYING_PAUSE),
            MiniPlayerVisibilityPolicy.evaluate("detail/1", true, true, false, false),
        )
        assertEquals(
            MiniPlayerVisibilityState.Hidden,
            MiniPlayerVisibilityPolicy.evaluate("detail/1", true, false, false, false),
        )
    }

    /** V-10.a / V-11.a: rememberDebouncedLoading exact 300ms boundary & instance reset (used by MusicPlayerScreen + MiniPlayerBar). */
    @Test
    fun rememberDebouncedLoading_exact300msBoundary_andResetOnReadyOrInstanceChange() {
        composeRule.mainClock.autoAdvance = false
        var busy by mutableStateOf(true)
        var instance by mutableStateOf(1L)

        composeRule.setContent {
            val show = rememberDebouncedLoading(isBusy = busy, key = instance)
            Text(
                text = if (show) "SPINNER" else "PAUSE",
                modifier = Modifier.testTag("debounce_state"),
            )
        }

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("PAUSE")
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("PAUSE")
        composeRule.mainClock.advanceTimeBy(60L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("SPINNER")

        // Track switch (instance changes) immediately resets debounce on frame 0
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { instance = 2L }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("PAUSE")
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("PAUSE")
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("SPINNER")

        // Playback ready/paused immediately clears
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { busy = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounce_state").assertTextEquals("PAUSE")
    }

    /** V-7.a / V-8.a / V-9.a: 0-source zero-auto-network on Hub/OST + session dismiss + one-click enable + re-entry lock. */
    @Test
    fun zeroSourceEmptyBar_zeroAutoNetwork_dismissInSession_andOneClickEnable() {
        val script1 = "/*! @name RecOne\n * @version 1.0.0 */"
        val sha1 = Sha256.hex(script1)
        val repoCalls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val store = MemScripts()
        val prefs = MusicPreferences(Kv())
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(
                LxScriptMetadata("RecOne", version = "1.0.0"),
                listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            )
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) = error("unused")
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val provider = LxScriptProvider(store, { sandbox }, prefs) {
            HttpClient(
                MockEngine { req ->
                    repoCalls.incrementAndGet()
                    gate.await()
                    if (req.url.toString().endsWith("index.json")) {
                        respond(
                            """[{"id":"rec1","name":"RecOne","version":"1.0.0","url":"rec1.js","sha256":"$sha1"}]""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond(script1, HttpStatusCode.OK)
                    }
                },
            )
        }
        val useCase = OneClickRecommendedSourceUseCase(store, provider, prefs)
        val catalog = MusicCatalogService(listOf(StubPlatform(MusicPlatform.WY)))

        composeRule.setContent {
            KiraStreamTheme {
                MusicHubScreen(
                    catalogService = catalog,
                    scriptStore = store,
                    oneClickUseCase = useCase,
                    onOpenSearch = {},
                    onOpenSources = {},
                    onOpenDiscoverPlaylist = { _, _ -> },
                    onOpenChart = { _, _ -> },
                )
            }
        }

        // Entering MusicHubScreen with 0 scripts makes ZERO source repository network calls!
        composeRule.waitForIdle()
        assertEquals(0, repoCalls.get())
        composeRule.onNodeWithTag("music_hub_empty_source_bar").assertIsDisplayed()

        // Clicking one-click enable locks button against re-entry, then installs & hides banner (zero banner when >=1 script)
        composeRule.onNodeWithTag("music_hub_one_click_enable_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("music_hub_one_click_enable_btn").assertIsNotEnabled()
        gate.complete(Unit)
        composeRule.waitUntil(5_000L) { store.flow.value.size == 1 }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("music_hub_empty_source_bar").fetchSemanticsNodes().isEmpty()
        }
        assertTrue(composeRule.onAllNodesWithTag("music_hub_empty_source_bar").fetchSemanticsNodes().isEmpty())
    }

    /** V-9.a / V-12.a: OST sheet zero-source dismiss keeps fallback button, and Play Next keeps sheet open! */
    @Test
    fun ostSheet_dismissKeepsFallbackButton_andPlayNextKeepsSheetOpen() {
        val ostTrack = track("ost1", "wy")
        var playNextCount = 0
        var dismissed = false
        var quickBarDismissed by mutableStateOf(false)
        var hasScript by mutableStateOf(false)

        composeRule.setContent {
            KiraStreamTheme {
                RelatedOstPreviewContent(
                    rawTitle = "OP Theme",
                    sanitizedQuery = "OP Theme",
                    hasActiveScript = hasScript,
                    isLoading = false,
                    hasError = false,
                    candidates = listOf(ostTrack),
                    onPlayCandidate = { dismissed = true },
                    onPlayNextCandidate = { playNextCount++ },
                    onOpenSources = {},
                    onRetry = {},
                    onOpenSearchWithQuery = {},
                    showQuickEnableBar = !hasScript && !quickBarDismissed,
                    onDismissQuickEnable = { quickBarDismissed = true },
                )
            }
        }

        // Dismiss quick enable bar -> still retains ost_go_sources_btn fallback
        composeRule.onNodeWithTag("ost_dismiss_empty_source_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("ost_empty_source_bar").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("ost_go_sources_btn").assertIsDisplayed()

        // With candidates visible -> clicking Play Next keeps sheet open (dismissed == false)
        hasScript = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ost_play_next_wy_ost1").performClick()
        composeRule.waitForIdle()
        assertEquals(1, playNextCount)
        assertFalse(dismissed)
    }

    /** V-13.a: Online collection preview with duplicate tracks renders with ZERO LazyColumn crash and clicks exact row 2. */
    @Test
    fun onlineCollectionPreview_duplicateTracks_noCrashAndSelectsExactRow() {
        val tA = track("A"); val tB = track("B")
        val dupTracks = listOf(tA, tB, tA)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(Kv())
            val scripts = MemScripts()
            scripts.flow.value = listOf(
                LxScriptRecord(
                    "s1", LxScriptMetadata("S1"), "//1",
                    listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))), true,
                ),
            )
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(
                store = object : OfflineDownloadStore {
                    override fun observeAll(domainId: DomainId?) = MutableStateFlow(emptyList<OfflineDownloadItem>())
                    override fun observeByGroup(domainId: DomainId, groupId: String) = MutableStateFlow(emptyList<OfflineDownloadItem>())
                    override suspend fun findById(id: String) = null
                    override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String) = null
                    override suspend fun upsert(item: OfflineDownloadItem) = Unit
                    override suspend fun deleteById(id: String) = Unit
                },
                filePort = object : MusicOfflineFilePort {
                    override fun ensureTracksDir() = Unit
                    override fun partLength(partFileName: String) = 0L
                    override fun truncatePart(partFileName: String) = Unit
                    override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) = Unit
                    override fun deletePart(partFileName: String) = Unit
                    override fun atomicMovePartToFinal(partFileName: String, finalFileName: String) = false
                    override fun finalExists(finalFileName: String) = false
                    override fun finalLength(finalFileName: String) = 0L
                    override fun deleteFinal(finalFileName: String) = Unit
                    override fun absoluteFinalPath(finalFileName: String) = ""
                    override fun listPartFileNames() = emptyList<String>()
                },
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                scope = scope,
                resolutionPipeline = pipeline,
            )
            val lyrics = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { null },
            )
            val backend = object : MusicPlayerBackend {
                override fun playMedia(track: AudioTrack, uri: String, headers: Map<String, String>, customCacheKey: String?, isOfflineLocalFile: Boolean, startPositionMs: Long) = Unit
                override fun setPlayWhenReady(play: Boolean) = Unit
                override fun seekTo(positionMs: Long) = Unit
                override fun stopAndClear() = Unit
                override fun currentPositionMs() = 0L
                override fun currentDurationMs() = 180_000L
                override fun hasMedia() = true
                override fun isRunning() = true
            }
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
            )
            val catalog = MusicCatalogService(listOf(StubPlatform(MusicPlatform.WY, dupTracks)))

            composeRule.setContent {
                KiraStreamTheme {
                    MusicCollectionPreviewScreen(
                        sourceCode = "wy",
                        collectionId = "dup1",
                        isChart = false,
                        catalogService = catalog,
                        playlistStore = EmptyPlaylists(),
                        offlineManager = offlineMgr,
                        controller = controller,
                        onBack = {},
                    )
                }
            }

            composeRule.waitUntil(5_000L) {
                composeRule.onAllNodesWithTag("online_track_2_wy_A").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("online_track_0_wy_A").performClick()
            composeRule.waitUntil(5_000L) { controller.state.value.currentIndex == 0 }
            composeRule.onNodeWithTag("online_track_2_wy_A").performClick()
            composeRule.waitUntil(5_000L) { controller.state.value.currentIndex == 2 }
            assertEquals("online:wy:dup1", controller.state.value.queueContextId)
        } finally {
            scope.cancel()
        }
    }
}
