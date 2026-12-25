package io.github.red060324.kirastream.ui.music

import android.app.Application
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.data.storage.AndroidDomainStorageManager
import io.github.red060324.kirastream.data.storage.DomainStorageBinding
import io.github.red060324.kirastream.data.storage.DomainStoragePaths
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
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
import io.github.red060324.kirastream.music.domain.LyricsLine
import io.github.red060324.kirastream.music.domain.MiniPlayerControlsMode
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicStorageRegistration
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.ui.library.LibraryHubScreen
import io.github.red060324.kirastream.ui.library.LibrarySegment
import io.github.red060324.kirastream.ui.settings.StorageSettingsContent
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicUiAndShellIntegrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    /**
     * V-6.a: MiniPlayerHostOverlay 3-state UI verification:
     * - Expanded(PLAYING_PAUSE): no separate down button, displays title & subtitle
     * - CollapsedHandle: text-free minimal pull-up indicator pill, tap restores
     * - Expanded(PAUSED_PLAY_AND_CLOSE_X): side-by-side play + close X buttons
     * - Hidden: reports measuredHeight == 0.dp immediately
     */
    @Test
    fun progressSupportsAccessibilityZeroAndDiscardsGestureOnReplacement() {
        val state = mutableStateOf(MusicPlaybackUiState(
            instance = 1, positionMs = 20_000, bufferedPositionMs = 35_000, durationMs = 100_000,
        ))
        val seeks = mutableListOf<Pair<Long, Long>>()
        composeRule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, 1.8f),
            ) {
                androidx.compose.foundation.layout.Column {
                    MusicProgress(state.value) { pos, instance ->
                        seeks += pos to instance
                        state.value = state.value.copy(positionMs = pos)
                    }
                }
            }
        }
        val slider = composeRule.onNodeWithTag("music_seek")
        composeRule.onNodeWithText("00:20").assertIsDisplayed()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(.6f) }
        composeRule.onNodeWithText("01:00").assertIsDisplayed()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        composeRule.onNodeWithText("00:00").assertIsDisplayed()
        assertEquals(listOf(60_000L to 1L, 0L to 1L), seeks)
        slider.performTouchInput { down(center); moveTo(centerRight) }
        composeRule.runOnIdle { state.value = MusicPlaybackUiState(instance = 2) }
        slider.assertIsNotEnabled().performTouchInput { up() }
        composeRule.runOnIdle { state.value = state.value.copy(durationMs = 80_000) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        composeRule.waitForIdle()
        assertEquals(listOf(60_000L to 1L, 0L to 1L, 80_000L to 2L), seeks)
    }

    @Test
    fun miniPlayerHostOverlay_threeStates_textFreeCollapsedHandle_andHeightReset() {
        val track = sampleTrack("wy", "1", "青春コンプレックス")
        val visState = mutableStateOf<MiniPlayerVisibilityState>(
            MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PLAYING_PAUSE),
        )
        var lastMeasuredHeight: Dp = (-1).dp
        var restored = false
        var closed = false

        composeRule.setContent {
            KiraStreamTheme {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    contentAlignment = androidx.compose.ui.Alignment.BottomCenter,
                ) {
                    MiniPlayerHostOverlay(
                        visibilityState = visState.value,
                        playbackState = MusicPlaybackUiState(
                            queue = listOf(track),
                            currentIndex = 0,
                            isPlaying = visState.value != MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X),
                        ),
                        showBottomBar = true,
                        bottomBarHeight = 64.dp,
                        onMeasuredHeightChanged = { lastMeasuredHeight = it },
                        onOpenFullPlayer = {},
                        onTogglePlayPause = {},
                        onDismissWhilePlaying = {},
                        onRestoreFromDismissed = { restored = true },
                        onCloseSession = { closed = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("mini_player_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_subtitle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_close_btn").assertDoesNotExist()
        assertTrue("Expanded height should be > 0", lastMeasuredHeight > 0.dp)

        // Switch to CollapsedHandle (text-free pull-up pill)
        android.provider.Settings.Global.putFloat(
            app().contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            0f,
        )
        visState.value = MiniPlayerVisibilityState.CollapsedHandle
        composeRule.waitForIdle()
        val handleNode = composeRule.onNodeWithTag("mini_player_collapsed_handle")
        handleNode.assertIsDisplayed()
        val texts = handleNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
        assertTrue("CollapsedHandle must contain zero text nodes", texts.isNullOrEmpty())
        handleNode.performClick()
        assertTrue(restored)

        // Switch to Paused allowlisted route -> play + rightmost X side by side
        visState.value = MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mini_player_toggle_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_close_btn").assertIsDisplayed().performClick()
        assertTrue(closed)

        // Switch to Hidden -> height resets immediately to 0.dp
        visState.value = MiniPlayerVisibilityState.Hidden
        composeRule.waitForIdle()
        assertEquals(0.dp, lastMeasuredHeight)
    }

    /**
     * V-8.a (updated by 20261225-music-player-lyrics-ux):
     * MusicLyricsView renders bilingual lines; idle tap on lyric line returns to cover (zero accidental seek),
     * while user drag enters NetEase-style scrub mode where tapping a line seeks to exact timeMs.
     */
    @Test
    fun lyricsViewTapSeek_andAddToPlaylistSheetExcludesReadOnly() {
        var seekedMs = -1L
        var backToCoverCount = 0
        val doc = LyricsDocument(
            lines = listOf(
                LyricsLine(12_000L, "Hello world", "你好世界"),
                LyricsLine(25_000L, "Second line", "第二行"),
                LyricsLine(40_000L, "Third line", "第三行"),
            ),
        )
        composeRule.setContent {
            KiraStreamTheme {
                MusicLyricsView(
                    lyrics = doc,
                    isLoading = false,
                    positionMs = 15_000L,
                    onSeekTo = { seekedMs = it },
                    onToggleBackToCover = { backToCoverCount += 1 },
                )
            }
        }
        composeRule.onNodeWithText("你好世界").assertIsDisplayed()
        // Idle tap on lyric line returns to cover without seeking
        composeRule.onNodeWithTag("lyrics_line_1").performClick()
        assertEquals(1, backToCoverCount)
        assertEquals(-1L, seekedMs)

        // Real drag enters NetEase-style scrub mode; tapping line seeks to exact timeMs
        composeRule.onNodeWithTag("lyrics_list").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_line_1").performClick()
        assertEquals(25_000L, seekedMs)
    }

    @Test
    fun addToPlaylistSheet_excludesReadOnly_andSupportsInlineCreate() {
        val playlists = listOf(
            Playlist("system:favorites", "我喜欢的音乐", PlaylistKind.FAVORITES),
            Playlist("custom_1", "自建歌单A", PlaylistKind.CUSTOM),
            Playlist("imp_1", "只读导入歌单B", PlaylistKind.IMPORTED_READONLY, sourceCode = "wy", externalPlaylistId = "123"),
        )
        composeRule.setContent {
            KiraStreamTheme {
                AddToPlaylistSheet(
                    playlists = playlists,
                    onAddToExisting = {},
                    onCreateAndAdd = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithTag("add_playlist_create_inline").assertIsDisplayed()
        composeRule.onNodeWithTag("add_playlist_item_custom_1").assertIsDisplayed()
        composeRule.onNodeWithTag("add_playlist_item_imp_1").assertDoesNotExist()
    }

    /**
     * V-11.a & V-12.a: RelatedOstPreviewSheet handles no-script guidance (zero fake playback)
     * and active-script concurrent candidates + tap play.
     */
    @Test
    fun relatedOstPreviewSheet_noScriptGuidance_andCandidatePlay() {
        val hasScriptState = mutableStateOf(false)
        val candidatesState = mutableStateOf<List<AudioTrack>>(emptyList())
        val candidateTrack = sampleTrack("wy", "ost_99", "勇者")
        var openedSources = false
        var playedTrack: AudioTrack? = null

        composeRule.setContent {
            KiraStreamTheme {
                RelatedOstPreviewContent(
                    rawTitle = "TV动画「葬送的芙莉莲」OP1「勇者」",
                    sanitizedQuery = "勇者",
                    hasActiveScript = hasScriptState.value,
                    isLoading = false,
                    hasError = false,
                    candidates = candidatesState.value,
                    onPlayCandidate = { t -> playedTrack = t },
                    onOpenSources = { openedSources = true },
                    onRetry = {},
                    onOpenSearchWithQuery = {},
                )
            }
        }

        // No script configured -> guidance shown, zero fake playback
        composeRule.onNodeWithTag("ost_no_source_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("ost_go_sources_btn").performClick()
        assertTrue(openedSources)

        // Activate a wy script with empty -> retry/search fallback shown
        hasScriptState.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ost_empty_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("ost_manual_search_btn").assertIsDisplayed()

        // Candidate arrives -> tap plays directly
        candidatesState.value = listOf(candidateTrack)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ost_candidate_wy_ost_99").assertIsDisplayed().performClick()
        assertEquals(candidateTrack.key, playedTrack?.key)
    }

    /**
     * V-14.a & V-17.a & V-18.a:
     * - LibraryHubScreen OFFLINE dual-domain switcher isolates anime vs music items
     * - StorageSettingsContent passes exact DomainId for both anime & music "管理离线"
     *   and shows business-agnostic degradation copy for a 3rd domain without "M2" copy
     */
    @Test
    fun libraryDualDomainOffline_andStorageSettingsDomainRoutingAndGenericFallback() {
        val root = Files.createTempDirectory("kira_ui_storage_").toFile()
        val paths = DomainStoragePaths(File(root, "files").apply { mkdirs() }, File(root, "cache").apply { mkdirs() })
        val kv = SimpleKvStore()
        val thirdDomain = DomainId("podcast")
        val dummyEngine: (DomainId) -> OfflineDownloadEngine = { id ->
            object : OfflineDownloadEngine {
                override val domainId = id
                override suspend fun enqueue(item: OfflineDownloadItem) = true
                override suspend fun pause(id: String) = Unit
                override suspend fun resume(id: String) = Unit
                override suspend fun retry(id: String) = Unit
                override suspend fun remove(id: String) = Unit
            }
        }
        val manager = AndroidDomainStorageManager(
            paths = paths,
            prefs = kv,
            bindings = linkedMapOf(
                AnimeDomainId to DomainStorageBinding(AnimeStorageRegistration, offlineEngine = dummyEngine(AnimeDomainId)),
                MusicDomainId to DomainStorageBinding(MusicStorageRegistration, offlineEngine = dummyEngine(MusicDomainId)),
                thirdDomain to DomainStorageBinding(StorageDomainRegistration(thirdDomain, "播客"), offlineEngine = null, streamCache = null),
            ),
        )

        val clickedDomains = mutableListOf<DomainId>()
        try {
            composeRule.setContent {
                KiraStreamTheme {
                    StorageSettingsContent(
                        storageManager = manager,
                        innerPadding = PaddingValues(),
                        onOpenOfflineDownloads = { clickedDomains += it },
                        onClearMemoryCache = {},
                    )
                }
            }
            // The storage scan runs on IO, outside Compose's idle clock.
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("storage_offline_entry_anime").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("storage_offline_entry_anime").performScrollTo().performClick()
            composeRule.onNodeWithTag("storage_offline_entry_music").performScrollTo().performClick()
            assertEquals(listOf(AnimeDomainId, MusicDomainId), clickedDomains)

            // Generic 3rd domain without engine shows business-agnostic copy without "M2"
            composeRule.onNodeWithTag("storage_domain_podcast").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("暂未启用离线能力", substring = true).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("M2", substring = true).assertDoesNotExist()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryHubOffline_switchesBetweenAnimeAndMusicDomains() {
        val offlineItems = MutableStateFlow(
            listOf(
                OfflineDownloadItem("anime:1:ep1", AnimeDomainId, "1", "测试番", "ep1", "第 1 话", state = DownloadState.COMPLETED),
                OfflineDownloadItem("music:hash1", MusicDomainId, "wy", "网易云", "lx_script:wy:1", "离线神曲", state = DownloadState.COMPLETED),
            ),
        )
        val fakeStore = object : OfflineDownloadStore {
            override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
                offlineItems.map { list -> list.filter { domainId == null || it.domainId == domainId } }
            override fun observeByGroup(domainId: DomainId, groupId: String) = observeAll(domainId)
            override suspend fun findById(id: String) = offlineItems.value.firstOrNull { it.id == id }
            override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String) = null
            override suspend fun upsert(item: OfflineDownloadItem) = Unit
            override suspend fun deleteById(id: String) = Unit
        }

        composeRule.setContent {
            KiraStreamTheme {
                LibraryHubScreen(
                    libraryStore = app().libraryStore,
                    offlineManager = null,
                    initialSegment = LibrarySegment.OFFLINE,
                    segmentSyncNonce = 1,
                    onOpenAnime = {},
                    onLaunchOfflinePlayback = {},
                    offlineStore = fakeStore,
                    initialOfflineDomain = MusicDomainId,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_music_list").assertIsDisplayed()
        composeRule.onNodeWithText("离线神曲").assertIsDisplayed()

        composeRule.onNodeWithTag("offline_domain_tab_anime").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_anime_list").assertIsDisplayed()
        composeRule.onNodeWithText("第 1 话").assertIsDisplayed()
    }

    private fun sampleTrack(source: String, id: String, title: String) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = title,
        artist = "結束バンド",
        album = "結束バンド",
        durationMs = 210_000L,
    )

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
