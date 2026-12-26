package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.LyricsLine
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
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic Compose/Robolectric UI tests covering:
 * - V-5.a: Classic vs Full-Screen Cover dual-mode persistence, remount recovery, empty cover fallback, cover<->lyrics tap
 * - V-6.a & V-7.a: 5-platform tabbed ManualSourceSwitchSheet, deterministic default Tab priority,
 *   album/duration formatting, currentTrack.key-only disabling (fallback track clickable), error retry, cache reuse & cancel
 * - V-8.a & V-8.b: AnimatedContent frame-0 snap, smooth LyricScale interpolation & settled zoom, real touch taps on side margins & gaps
 * - V-9.a: Deterministic two-stage scrub bar (hold-drag hairline vs settled slim pill vs re-drag) & paused seek+resume via both buttons
 * - V-10.a: Scrub-mode blank tap dismiss-only (zero cover toggle / zero seek), 320dp + 1.3x fontScale geometric bounds check
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h740dp")
class MusicPlayerUxAndSwitchSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleLyrics(count: Int = 30, prefix: String = "Line"): LyricsDocument =
        LyricsDocument(
            lines = (0 until count).map { i ->
                LyricsLine(
                    timeMs = i * 5_000L,
                    text = "$prefix #$i",
                    translation = "翻译 #$i",
                )
            },
        )

    private fun track(
        platform: String,
        id: String,
        title: String,
        artist: String,
        album: String = "改变自己",
        durationMs: Long = 313_000L,
        coverUrl: String = "https://example.com/cover.jpg",
    ) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform, id),
        title = title,
        artist = artist,
        album = album,
        coverUrl = coverUrl,
        durationMs = durationMs,
    )

    private fun script(id: String, name: String, platforms: List<String>, active: Boolean = false) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name),
        rawScript = "/* @name $name */",
        supportedSources = platforms.map { LxPlatformCapability(it, listOf(AudioQuality.Q320K)) },
        isActive = active,
    )

    // ---- V-5.a: Dual cover mode (Classic default / Full-Screen persisted + real remount + empty cover fallback) ----

    @Test
    fun v5a_fullScreenCover_persistsAcrossRemount_togglesLyrics_andHandlesEmptyCover() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val prefs = MusicPreferences(MemKv())
            val backend = FakePlayerBackend()
            val scripts = MemScripts()
            val playlists = EmptyPlaylists()
            val catalogService = MusicCatalogService(emptyList())
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { NoOpSandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(EmptyOfflineStore(), NoOpFilePort, provider, http, scope, resolutionPipeline = pipeline)
            val lyricsRepo = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val controller = MusicPlaybackController(
                pipeline, lyricsRepo, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, pollIntervalMs = 5_000L,
            )
            val trackWithCover = track("wy", "1001", "落叶归根", "王力宏", coverUrl = "https://example.com/cover.jpg")
            val trackEmptyCover = track("wy", "1002", "无封面曲", "王力宏", coverUrl = "")
            controller.injectStateForTest(trackWithCover, sampleLyrics(20), positionMs = 31_000L, isPlaying = false)

            var remountKey by mutableIntStateOf(0)

            composeRule.setContent {
                KiraStreamTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                        key(remountKey) {
                            MusicPlayerScreen(
                                controller = controller,
                                playlistStore = playlists,
                                scriptStore = scripts,
                                offlineManager = offline,
                                catalogService = catalogService,
                                onBack = {},
                                onOpenSources = {},
                                preferences = prefs,
                            )
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            // 1) Default is Classic Card Cover
            assertFalse(prefs.isFullScreenCoverEnabled())
            val classicBounds = composeRule.onNodeWithTag("music_player_classic_cover", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Classic cover must have positive bounds, got $classicBounds", classicBounds.width > 0f && classicBounds.height > 0f)
            composeRule.onNodeWithTag("music_player_classic_cover", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_fullscreen_cover", useUnmergedTree = true).assertDoesNotExist()
            composeRule.onNodeWithTag("music_player_fullscreen_scrim", useUnmergedTree = true).assertDoesNotExist()

            // 2) Switch to Full-Screen Cover via More menu
            composeRule.onNodeWithTag("music_player_more").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_cover_mode_toggle").performClick()
            composeRule.waitForIdle()

            assertTrue(prefs.isFullScreenCoverEnabled())
            composeRule.onNodeWithTag("music_player_fullscreen_cover", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_fullscreen_scrim", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_classic_cover", useUnmergedTree = true).assertDoesNotExist()

            // 3) Full destroy & remount restores Full-Screen Cover on frame 0
            remountKey++
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_fullscreen_cover", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_fullscreen_scrim", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_classic_cover", useUnmergedTree = true).assertDoesNotExist()

            // 4) Tap full-screen cover stage -> enters lyrics -> tap back -> returns to cover; controls remain usable
            composeRule.onNodeWithTag("music_player_cover_stage").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_lyrics_view").assertIsDisplayed()
            composeRule.onNodeWithTag("lyrics_line_6").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_cover_stage").assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_back").assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_play_pause").assertIsDisplayed()

            // 5) Empty cover URL does NOT mount fullscreen cover (falls back smoothly to dynamic gradient)
            controller.injectStateForTest(trackEmptyCover, sampleLyrics(10), positionMs = 0L, isPlaying = false)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_fullscreen_cover", useUnmergedTree = true).assertDoesNotExist()
            composeRule.onNodeWithTag("music_player_fullscreen_scrim", useUnmergedTree = true).assertIsDisplayed()

            // Switch back to Classic Cover
            composeRule.onNodeWithTag("music_player_more").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_cover_mode_toggle").performClick()
            composeRule.waitForIdle()
            assertFalse(prefs.isFullScreenCoverEnabled())
            composeRule.onNodeWithTag("music_player_classic_cover", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("music_player_fullscreen_scrim", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    // ---- V-6.a & V-7.a: 5-Platform Tabbed ManualSourceSwitchSheet ----

    @Test
    fun v6a_v7a_resolveInitialSwitchPlatform_priorityMatrix() {
        // 1) Cross-platform fallback active & supported -> pre-select fallback platform
        assertEquals(
            MusicPlatform.TX,
            resolveInitialSwitchPlatform(
                originPlatform = MusicPlatform.WY,
                fallbackPlatform = MusicPlatform.TX,
                supportedPlatforms = setOf(MusicPlatform.WY, MusicPlatform.TX),
                hasPlaybackError = false,
            ),
        )
        // 2a) Origin failed -> pre-select first supported non-origin platform
        assertEquals(
            MusicPlatform.TX,
            resolveInitialSwitchPlatform(
                originPlatform = MusicPlatform.WY,
                fallbackPlatform = null,
                supportedPlatforms = setOf(MusicPlatform.WY, MusicPlatform.TX, MusicPlatform.KW),
                hasPlaybackError = true,
            ),
        )
        // 2b) Origin unsupported (normal state) -> pre-select first supported non-origin platform
        assertEquals(
            MusicPlatform.TX,
            resolveInitialSwitchPlatform(
                originPlatform = MusicPlatform.WY,
                fallbackPlatform = null,
                supportedPlatforms = setOf(MusicPlatform.TX),
                hasPlaybackError = false,
            ),
        )
        // 3a) Origin normal & supported -> pre-select origin platform
        assertEquals(
            MusicPlatform.WY,
            resolveInitialSwitchPlatform(
                originPlatform = MusicPlatform.WY,
                fallbackPlatform = null,
                supportedPlatforms = setOf(MusicPlatform.WY, MusicPlatform.TX),
                hasPlaybackError = false,
            ),
        )
        // 3b) Origin failed but NO other platform supported -> safely stay on origin
        assertEquals(
            MusicPlatform.WY,
            resolveInitialSwitchPlatform(
                originPlatform = MusicPlatform.WY,
                fallbackPlatform = null,
                supportedPlatforms = setOf(MusicPlatform.WY),
                hasPlaybackError = true,
            ),
        )
    }

    @Test
    fun v6a_v7a_manualSourceSwitchSheet_tabs_albumDuration_fallbackClickable_retryAndCache() {
        val wyOrigin = track("wy", "25642946", "落叶归根", "王力宏", album = "改变自己", durationMs = 313_900L)
        val wyLive = track("wy", "25642234", "落叶归根 (Live)", "王力宏", album = "演唱会", durationMs = 328_000L)
        val txOriginal = track("tx", "003qRkRB0VMFkU", "落叶归根", "王力宏", album = "改变自己", durationMs = 313_000L)
        val mgOriginal = track("mg", "6005970TAYX", "落叶归根", "王力宏", album = "改变自己", durationMs = 0L)
        val kwOriginal = track("kw", "271353", "落叶归根", "王力宏", album = "改变自己", durationMs = 313_000L)

        val txCalls = AtomicInteger(0)
        var failKwOnce = true
        val kgGate = CompletableDeferred<List<AudioTrack>>()

        fun adapter(p: MusicPlatform, loader: suspend () -> List<AudioTrack>) = object : MusicCatalogPlatform {
            override val platform = p
            override suspend fun searchTracks(query: String, limit: Int) = loader()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun fetchCharts() = emptyList<MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }

        val catalogService = MusicCatalogService(
            listOf(
                adapter(MusicPlatform.WY) { listOf(wyOrigin, wyLive) },
                adapter(MusicPlatform.TX) { txCalls.incrementAndGet(); listOf(txOriginal) },
                adapter(MusicPlatform.KW) {
                    if (failKwOnce) {
                        failKwOnce = false
                        throw RuntimeException("网络波动")
                    }
                    listOf(kwOriginal)
                },
                adapter(MusicPlatform.KG) { kgGate.await() },
                adapter(MusicPlatform.MG) { listOf(mgOriginal) },
            ),
        )

        val installed = listOf(
            script("s1", "聚合S1", listOf("wy", "tx", "kw"), active = true),
            script("s2", "网易S2", listOf("wy"), active = false),
        )

        var pickedScript by mutableStateOf<String?>(null)
        var pickedCandidate by mutableStateOf<AudioTrack?>(null)
        var showSheet by mutableStateOf(true)
        var fallbackTrack by mutableStateOf<AudioTrack?>(null)
        var hasError by mutableStateOf(true)
        var manualOverride by mutableStateOf<String?>(null)

        composeRule.setContent {
            KiraStreamTheme {
                if (showSheet) {
                    ManualSourceSwitchSheet(
                        currentTrack = wyOrigin,
                        installedScripts = installed,
                        catalogService = catalogService,
                        onPickScript = { pickedScript = it },
                        onPickCandidate = { pickedCandidate = it },
                        onDismiss = { showSheet = false },
                        activeScriptId = "s1",
                        manualOverrideScriptId = manualOverride,
                        fallbackPlaybackTrack = fallbackTrack,
                        hasPlaybackError = hasError,
                    )
                }
            }
        }
        composeRule.waitUntil(3_000L) { txCalls.get() >= 1 }
        composeRule.waitForIdle()

        // V-6.a: Error on WY -> default pre-selected Tab is TX, shows album + duration 05:13
        composeRule.onNodeWithText("王力宏 · 改变自己").assertIsDisplayed()
        composeRule.onNodeWithText("05:13").assertIsDisplayed()
        assertEquals(1, txCalls.get())

        // Switch to WY tab -> origin wy:25642946 is disabled ("当前曲目"), wyLive is clickable
        composeRule.onNodeWithTag("switch_platform_tab_wy").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(3_000L) {
            runCatching { composeRule.onNodeWithText("当前曲目").assertIsDisplayed(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithText("当前曲目").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_candidate_${wyOrigin.key.serialized}").performClick()
        assertEquals(null, pickedCandidate)

        // Switch back to TX -> uses cache (txCalls stays 1!)
        composeRule.onNodeWithTag("switch_platform_tab_tx").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, txCalls.get())

        // Switch to MG (unsupported) -> scroll tab strip first, shows unsupported hint & "--:--" duration
        composeRule.onNodeWithTag("switch_platform_tabs").performScrollToNode(hasTestTag("switch_platform_tab_mg"))
        composeRule.onNodeWithTag("switch_platform_tab_mg").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(3_000L) {
            runCatching { composeRule.onNodeWithText("--:--").assertIsDisplayed(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("switch_platform_unsupported_hint").assertIsDisplayed()
        composeRule.onNodeWithText("--:--").assertIsDisplayed()

        // Switch to KW -> first load fails -> retry button succeeds without cache lock
        composeRule.onNodeWithTag("switch_platform_tabs").performScrollToNode(hasTestTag("switch_platform_tab_kw"))
        composeRule.onNodeWithTag("switch_platform_tab_kw").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(3_000L) {
            runCatching { composeRule.onNodeWithTag("switch_platform_error_kw").assertIsDisplayed(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("switch_platform_error_kw").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_platform_retry_kw").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(3_000L) {
            runCatching { composeRule.onNodeWithTag("switch_candidate_${kwOriginal.key.serialized}").assertIsDisplayed(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("switch_candidate_${kwOriginal.key.serialized}").assertIsDisplayed()

        // Click top same-platform script S2 -> invokes onPickScript("s2")
        composeRule.onNodeWithTag("switch_script_s2").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("s2", pickedScript)

        // V-7.a: Cross-platform fallback mode (currentTrack=wyOrigin, fallbackPlaybackTrack=txOriginal)
        // Reopen sheet in cross-platform fallback mode -> TX pre-selected, txOriginal clickable, top S1 NOT mis-labeled "当前生效"
        showSheet = false
        composeRule.waitForIdle()
        fallbackTrack = txOriginal
        hasError = false
        manualOverride = "s2"
        showSheet = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("手动锁定").assertIsDisplayed()
        composeRule.onNodeWithText("当前生效").assertDoesNotExist()
        composeRule.onNodeWithTag("switch_candidate_${txOriginal.key.serialized}").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(txOriginal.key, pickedCandidate?.key)

        // Switch to KG (pending deferred) then dismiss sheet -> cancels cleanly without crash
        composeRule.onNodeWithTag("switch_platform_tab_kg").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        showSheet = false
        composeRule.waitForIdle()
        kgGate.complete(emptyList())
        composeRule.waitForIdle()
    }

    // ---- V-8.a & V-8.b: AnimatedContent frame-0 snap, smooth LyricScale interpolation & real side-margin taps ----

    @Test
    fun v8a_v8b_smoothActiveScale_animatedContentFrame0Snap_andRealSideMarginTaps() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val prefs = MusicPreferences(MemKv())
            val backend = FakePlayerBackend()
            val scripts = MemScripts()
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { NoOpSandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(EmptyOfflineStore(), NoOpFilePort, provider, http, scope, resolutionPipeline = pipeline)
            val lyricsRepo = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val controller = MusicPlaybackController(
                pipeline, lyricsRepo, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, pollIntervalMs = 5_000L,
            )
            val song = track("wy", "1001", "直到日落时", "Humbert Humbert", durationMs = 296_000L)
            controller.injectStateForTest(song, sampleLyrics(30), positionMs = 91_000L, isPlaying = true)

            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                KiraStreamTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                        MusicPlayerScreen(
                            controller = controller,
                            playlistStore = EmptyPlaylists(),
                            scriptStore = scripts,
                            offlineManager = offline,
                            catalogService = MusicCatalogService(emptyList()),
                            onBack = {},
                            onOpenSources = {},
                            preferences = prefs,
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(16L)

            // V-8.a part 1: Enter lyrics via MusicPlayerScreen AnimatedContent -> frame 0 (+32ms) directly shows line 18 without line 0
            composeRule.onNodeWithTag("music_player_cover_stage").performClick()
            composeRule.mainClock.advanceTimeBy(32L)
            composeRule.onNodeWithTag("lyrics_line_18").assertIsDisplayed()
            composeRule.onNodeWithTag("lyrics_line_0").assertDoesNotExist()
            composeRule.mainClock.advanceTimeBy(300L)

            // V-8.a part 2: Advance to line 19 -> mid-animation (+64ms) shows intermediate scale (1.0 < scale < 1.12), settled shows >= 1.10 & line 18 <= 1.02
            controller.injectStateForTest(song, sampleLyrics(30), positionMs = 96_000L, isPlaying = true)
            composeRule.mainClock.advanceTimeBy(64L)
            val midScale = composeRule.onNodeWithTag("lyrics_line_19").fetchSemanticsNode().config[LyricScaleSemanticsKey]
            assertTrue("Expected smooth intermediate scale in (1.0, 1.12), got $midScale", midScale > 1.0f && midScale < 1.12f)

            composeRule.mainClock.advanceTimeBy(400L)
            val settledActiveScale = composeRule.onNodeWithTag("lyrics_line_19").fetchSemanticsNode().config[LyricScaleSemanticsKey]
            val settledPrevScale = composeRule.onNodeWithTag("lyrics_line_18").fetchSemanticsNode().config[LyricScaleSemanticsKey]
            assertTrue("Active line settled scale must be >= 1.10, got $settledActiveScale", settledActiveScale >= 1.10f)
            assertTrue("Previous line settled scale must return <= 1.02, got $settledPrevScale", settledPrevScale <= 1.02f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun v8b_realTouchTapsOnLeftRightMarginsAndLineGap_returnToCoverWithZeroSeek() {
        var backClicks = 0
        var seekCalls = 0
        val doc = sampleLyrics(12)

        composeRule.setContent {
            KiraStreamTheme {
                Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                    MusicLyricsView(
                        lyrics = doc,
                        isLoading = false,
                        positionMs = 11_000L,
                        onSeekTo = { seekCalls++ },
                        onToggleBackToCover = { backClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1) Tap real left 56dp side margin of LazyColumn
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            click(Offset(12f, height * 0.5f))
        }
        composeRule.waitForIdle()
        assertEquals(1, backClicks)

        // 2) Tap real right 56dp side margin of LazyColumn
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            click(Offset(width - 12f, height * 0.5f))
        }
        composeRule.waitForIdle()
        assertEquals(2, backClicks)

        // 3) Tap real inter-line gap between lyrics_line_2 and lyrics_line_3
        val listBounds = composeRule.onNodeWithTag("lyrics_list").fetchSemanticsNode().boundsInRoot
        val line2Bounds = composeRule.onNodeWithTag("lyrics_line_2").fetchSemanticsNode().boundsInRoot
        val line3Bounds = composeRule.onNodeWithTag("lyrics_line_3").fetchSemanticsNode().boundsInRoot
        val gapCenterY = ((line2Bounds.bottom + line3Bounds.top) / 2f) - listBounds.top
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            click(Offset(width * 0.5f, gapCenterY))
        }
        composeRule.waitForIdle()
        assertEquals(3, backClicks)
        assertEquals(0, seekCalls)
    }

    // ---- V-9.a & V-10.a: Deterministic two-stage scrub bar, paused double-button resume, scrub blank dismiss & 320dp/1.3x bounds ----

    @Test
    fun v9a_v10a_twoStageScrubBar_holdDragHairline_settledPill_blankDismiss_andNarrowLargeFontBounds() {
        var backClicks = 0
        val seeks = mutableListOf<Long>()
        val longBilingualDoc = LyricsDocument(
            lines = (0 until 25).map { i ->
                LyricsLine(
                    timeMs = i * 5_000L,
                    text = "这是一句在窄屏大字号下需要折行且不能被裁切的长歌词 #$i",
                    translation = "A long bilingual translation line that must stay inside viewport #$i",
                )
            },
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                KiraStreamTheme {
                    Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                        MusicLyricsView(
                            lyrics = longBilingualDoc,
                            isLoading = false,
                            positionMs = 50_000L, // line 10
                            onSeekTo = { seeks += it },
                            onToggleBackToCover = { backClicks++ },
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(400L)

        // V-10.a geometric check: 320dp narrow screen + 1.3x fontScale at 1.12x active scale stays within list bounds
        val listBounds = composeRule.onNodeWithTag("lyrics_list").fetchSemanticsNode().boundsInRoot
        val activeBounds = composeRule.onNodeWithTag("lyrics_line_10").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Scaled active line left (${activeBounds.left}) must be >= list left (${listBounds.left})",
            activeBounds.left >= listBounds.left,
        )
        assertTrue(
            "Scaled active line right (${activeBounds.right}) must be <= list right (${listBounds.right})",
            activeBounds.right <= listBounds.right,
        )

        // V-9.a Stage 1: Hold finger down and drag (do NOT lift finger yet!) -> hairline ONLY, NO settled pill
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -180f))
        }
        composeRule.mainClock.advanceTimeBy(48L)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_hairline").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_time_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_play_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_settled_pill").assertDoesNotExist()

        // V-9.a Stage 2: Lift finger and settle -> hairline gone, slim settled pill fades in
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            up()
        }
        composeRule.mainClock.advanceTimeBy(700L)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_settled_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_hairline").assertDoesNotExist()

        // Re-drag from settled pill -> immediately returns to Stage 1 hairline (no pill)
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -90f))
        }
        composeRule.mainClock.advanceTimeBy(48L)
        composeRule.onNodeWithTag("lyrics_scrub_hairline").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_settled_pill").assertDoesNotExist()

        composeRule.onNodeWithTag("lyrics_list").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(700L)
        composeRule.onNodeWithTag("lyrics_scrub_settled_pill").assertIsDisplayed()

        // V-10.a: Tapping left side margin during settled scrub ONLY dismisses scrub bar (0 cover back, 0 seek)
        // Keep autoAdvance = false and assert elapsed clock time < 500ms so the 3000ms auto-dismiss timer CANNOT have fired.
        composeRule.onNodeWithTag("lyrics_scrub_settled_pill").assertIsDisplayed()
        val timeBeforeBlankTap = composeRule.mainClock.currentTime
        composeRule.onNodeWithTag("lyrics_list").performTouchInput {
            down(Offset(12f, height * 0.25f))
            advanceEventTime(16L)
            up()
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(64L)
        composeRule.waitForIdle()
        assertTrue(
            "Scrub dismiss must happen via blank tap, not 3000ms auto-dismiss timer",
            composeRule.mainClock.currentTime - timeBeforeBlankTap < 500L,
        )
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()
        assertEquals(0, backClicks)
        assertEquals(0, seeks.size)
    }

    @Test
    fun v9a_pausedPlayerScreen_bothLeftTimeAndRightPlayButtons_seekAndResume() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val prefs = MusicPreferences(MemKv())
            val backend = FakePlayerBackend()
            val scripts = MemScripts()
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { NoOpSandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(EmptyOfflineStore(), NoOpFilePort, provider, http, scope, resolutionPipeline = pipeline)
            val lyricsRepo = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val controller = MusicPlaybackController(
                pipeline, lyricsRepo, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, pollIntervalMs = 5_000L,
            )
            val song = track("wy", "1001", "我怀念的", "孙燕姿", durationMs = 289_000L)
            controller.injectStateForTest(song, sampleLyrics(20), positionMs = 15_000L, isPlaying = false)

            composeRule.setContent {
                KiraStreamTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                        MusicPlayerScreen(
                            controller = controller,
                            playlistStore = EmptyPlaylists(),
                            scriptStore = scripts,
                            offlineManager = offline,
                            catalogService = MusicCatalogService(emptyList()),
                            onBack = {},
                            onOpenSources = {},
                            preferences = prefs,
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_cover_stage").performClick()
            composeRule.waitForIdle()

            // 1) Drag & click LEFT timestamp button while paused -> seeks & resumes
            composeRule.onNodeWithTag("lyrics_list").performTouchInput {
                down(center)
                moveBy(Offset(0f, -180f))
                up()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyrics_scrub_time_btn").performClick()
            composeRule.waitForIdle()
            assertTrue("Left timestamp button must seek", backend.lastSeekMs >= 0L)
            assertTrue("Left timestamp button while paused must resume", backend.playWhenReadyCalls.contains(true))
            composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

            // Pause again, drag & click RIGHT play button -> seeks & resumes
            backend.playWhenReadyCalls.clear()
            controller.injectStateForTest(song, sampleLyrics(20), positionMs = 15_000L, isPlaying = false)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyrics_list").performTouchInput {
                down(center)
                moveBy(Offset(0f, -180f))
                up()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyrics_scrub_play_btn").performClick()
            composeRule.waitForIdle()
            assertTrue("Right play button while paused must resume", backend.playWhenReadyCalls.contains(true))
            composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    private fun MusicPlaybackController.injectStateForTest(
        track: AudioTrack,
        lyrics: LyricsDocument,
        positionMs: Long,
        isPlaying: Boolean,
    ) {
        val stateField = MusicPlaybackController::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(this) as MutableStateFlow<MusicPlaybackUiState>
        val preparedField = MusicPlaybackController::class.java.getDeclaredField("prepared")
        preparedField.isAccessible = true
        preparedField.setBoolean(this, true)
        flow.value = flow.value.copy(
            queue = listOf(track),
            currentIndex = 0,
            isPlaying = isPlaying,
            isResolving = false,
            isBuffering = false,
            positionMs = positionMs,
            durationMs = track.durationMs,
            lyrics = lyrics,
            isLyricsLoading = false,
        )
    }

    private class FakePlayerBackend : MusicPlayerBackend {
        val playWhenReadyCalls = mutableListOf<Boolean>()
        var lastSeekMs: Long = -1L
        var running = false
        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            running = true
        }
        override fun setPlayWhenReady(play: Boolean) {
            playWhenReadyCalls += play
            running = play
        }
        override fun seekTo(positionMs: Long) { lastSeekMs = positionMs }
        override fun stopAndClear() { running = false }
        override fun currentPositionMs(): Long = lastSeekMs.coerceAtLeast(0L)
        override fun currentDurationMs(): Long = 296_000L
        override fun isRunning(): Boolean = running
        override fun hasMedia(): Boolean = true
    }

    private class MemKv : KeyValueStore {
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
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { null }
        override suspend fun getScripts(): List<LxScriptRecord> = emptyList()
        override suspend fun getActiveScript(): LxScriptRecord? = null
        override suspend fun getScriptById(id: String): LxScriptRecord? = null
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {}
        override suspend fun setActiveScript(scriptId: String?) {}
        override suspend fun deleteScript(scriptId: String) {}
    }

    private class EmptyPlaylists : MusicPlaylistStore {
        override fun observePlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observePlaylist(playlistId: String): Flow<Playlist?> = MutableStateFlow(null)
        override suspend fun ensureSystemFavorites() = Unit
        override suspend fun getPlaylist(playlistId: String): Playlist? = null
        override suspend fun createCustomPlaylist(name: String, coverUrl: String) = Playlist("c1", name, PlaylistKind.CUSTOM)
        override suspend fun renameCustomPlaylist(playlistId: String, newName: String) = Unit
        override suspend fun deletePlaylist(playlistId: String) = Unit
        override suspend fun addTrack(playlistId: String, track: AudioTrack) = Unit
        override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) = Unit
        override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean = false
        override fun observeFavoriteTrackKeys(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override suspend fun toggleFavorite(track: AudioTrack): Boolean = true
        override suspend fun importOrRefreshReadOnly(
            sourceCode: String,
            externalPlaylistId: String,
            externalUrl: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ) = Playlist("imp", name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun refreshImportedPlaylist(
            playlistId: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ) = Playlist(playlistId, name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?) =
            Playlist("fork", customName ?: "Fork", PlaylistKind.CUSTOM)
    }

    private class EmptyOfflineStore : OfflineDownloadStore {
        override fun observeAll(domainId: DomainId?) = MutableStateFlow(emptyList<OfflineDownloadItem>())
        override fun observeByGroup(domainId: DomainId, groupId: String) = MutableStateFlow(emptyList<OfflineDownloadItem>())
        override suspend fun findById(id: String) = null
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String) = null
        override suspend fun upsert(item: OfflineDownloadItem) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private object NoOpSandbox : JsSandboxPort {
        override suspend fun validateScript(rawScript: String) = error("unused")
        override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
            ResolvedAudioStream("https://cdn.example.com/${track.key.trackId}.mp3", quality)
        override suspend fun evictScript(scriptId: String) = Unit
        override fun close() = Unit
    }

    private object NoOpFilePort : MusicOfflineFilePort {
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
    }
}
