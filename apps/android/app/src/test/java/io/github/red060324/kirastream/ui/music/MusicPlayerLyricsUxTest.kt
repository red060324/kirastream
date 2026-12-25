package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.LyricsLine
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MusicPlayerLyricsUxTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleLyrics(count: Int = 30, prefix: String = "Line"): LyricsDocument {
        val lines = (0 until count).map { i ->
            LyricsLine(
                timeMs = i * 5_000L,
                text = "$prefix #$i",
                translation = "翻译 #$i",
            )
        }
        return LyricsDocument(lines = lines)
    }

    /**
     * V-2.a & V-2.b: Switching to lyrics when mid-song positions directly at active line on frame 0
     * (no scroll animation from top), follows subsequent active line advances, and resets cleanly on new track.
     */
    @Test
    fun lyricsView_entersDirectlyAtCurrentProgress_followsAdvance_andResetsOnTrackChange() {
        var showLyrics by mutableStateOf(false)
        var positionMs by mutableLongStateOf(91_000L) // line 18 (90_000L)
        var doc by mutableStateOf(sampleLyrics(30, prefix = "SongA"))

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            KiraStreamTheme {
                Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                    if (showLyrics) {
                        MusicLyricsView(
                            lyrics = doc,
                            isLoading = false,
                            positionMs = positionMs,
                            onSeekTo = {},
                            onToggleBackToCover = { showLyrics = false },
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(width = 320.dp, height = 460.dp)
                                .clickable { showLyrics = true }
                                .testTag("test_cover_toggle"),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(16L)

        // Switch from cover to lyrics while at line 18 (91s) via real tap
        composeRule.onNodeWithTag("test_cover_toggle").performClick()
        composeRule.mainClock.advanceTimeBy(16L)
        composeRule.mainClock.advanceTimeBy(16L)

        // V-2.a: Line 18 is immediately displayed on initial frame without scrolling down from line 0
        composeRule.onNodeWithTag("lyrics_line_18").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_line_0").assertDoesNotExist()
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

        // V-2.b: Advance to line 19 (96s) -> auto-follows without showing scrub bar
        composeRule.runOnUiThread { positionMs = 96_000L }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.onNodeWithTag("lyrics_line_19").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

        // Switch to a new track at 0s -> immediately positioned at new track line 0
        composeRule.runOnUiThread {
            positionMs = 0L
            doc = sampleLyrics(20, prefix = "SongB")
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(32L)
        composeRule.onNodeWithText("SongB #0").assertIsDisplayed()
    }

    /**
     * V-3.a: Idle tap on lyric text or blank lyrics area returns to cover with zero accidental seek.
     */
    @Test
    fun lyricsView_idleTapOnTextOrBlankArea_returnsToCoverWithoutSeeking() {
        var backClicks = 0
        var seekCalls = 0
        val doc = sampleLyrics(10)

        composeRule.setContent {
            KiraStreamTheme {
                Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                    MusicLyricsView(
                        lyrics = doc,
                        isLoading = false,
                        positionMs = 11_000L, // line 2
                        onSeekTo = { seekCalls += 1 },
                        onToggleBackToCover = { backClicks += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Tap directly on lyric text row -> returns to cover
        composeRule.onNodeWithTag("lyrics_line_2").performClick()
        assertEquals(1, backClicks)
        assertEquals(0, seekCalls)

        // Tap near top blank padding area -> also returns to cover
        composeRule.onNodeWithTag("lyrics_blank_tap_area").performTouchInput {
            click(Offset(width * 0.5f, 12f))
        }
        composeRule.waitForIdle()
        assertEquals(2, backClicks)
        assertEquals(0, seekCalls)
    }

    /**
     * V-4.a, V-4.b & V-5.a: Real user drag opens NetEase-style centered scrub bar with left mm:ss & right play,
     * tapping left timestamp / right play / lyric line seeks and dismisses scrub bar,
     * programmatic auto-scroll never shows scrub bar, and 3s idle auto-dismisses scrub bar.
     */
    @Test
    fun lyricsView_userDragOpensNetEaseScrubBar_tapsSeek_andIdleAutoDismissesAt3s() {
        val seekHistory = mutableListOf<Long>()
        var positionMs by mutableLongStateOf(50_000L) // line 10
        val doc = sampleLyrics(30)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            KiraStreamTheme {
                Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                    MusicLyricsView(
                        lyrics = doc,
                        isLoading = false,
                        positionMs = positionMs,
                        onSeekTo = { seekHistory += it },
                        onToggleBackToCover = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(100L)

        // V-5.a part 1: Programmatic positionMs advance never triggers scrub bar
        positionMs = 56_000L // line 11
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

        // V-4.a: Real swipeUp triggers scrub bar with left timestamp and right play button
        composeRule.onNodeWithTag("lyrics_list").performTouchInput { swipeUp() }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_time_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_play_btn").assertIsDisplayed()

        // V-4.b (left timestamp button): tapping left timestamp seeks and exits scrub mode
        composeRule.onNodeWithTag("lyrics_scrub_time_btn").performClick()
        composeRule.mainClock.advanceTimeBy(100L)
        assertEquals(1, seekHistory.size)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

        // V-4.b (right play button): swipe again then tap right play button
        composeRule.onNodeWithTag("lyrics_list").performTouchInput { swipeDown() }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_scrub_play_btn").performClick()
        composeRule.mainClock.advanceTimeBy(100L)
        assertEquals(2, seekHistory.size)
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()

        // V-5.a part 2: Drag to enter scrub mode, release and wait without tapping -> still visible <3s, gone after 3s
        composeRule.onNodeWithTag("lyrics_list").performTouchInput { swipeUp() }
        composeRule.mainClock.advanceTimeBy(800L) // let fling settle
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(2_200L) // < 3000ms since settle
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(1_500L) // past 3000ms idle threshold
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()
    }

    /**
     * V-5.b: Non-synced states (loading, empty, instrumental, plain-text) still return to cover on tap
     * and never display the scrub bar.
     */
    @Test
    fun lyricsView_nonSyncedStates_returnToCoverOnTapWithoutScrubBar() {
        var backCount = 0
        var isLoading by mutableStateOf(true)
        var doc by mutableStateOf<LyricsDocument?>(null)

        composeRule.setContent {
            KiraStreamTheme {
                Box(modifier = Modifier.size(width = 320.dp, height = 460.dp)) {
                    MusicLyricsView(
                        lyrics = doc,
                        isLoading = isLoading,
                        positionMs = 0L,
                        onSeekTo = {},
                        onToggleBackToCover = { backCount += 1 },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("music_lyrics_view").performClick()
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()
        assertEquals(1, backCount)

        // Empty
        isLoading = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText("暂无歌词").assertIsDisplayed()
        composeRule.onNodeWithTag("music_lyrics_view").performClick()
        assertEquals(2, backCount)

        // Instrumental
        doc = LyricsDocument(isInstrumental = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("纯音乐，请欣赏").assertIsDisplayed()
        composeRule.onNodeWithTag("music_lyrics_view").performClick()
        assertEquals(3, backCount)

        // Plain text
        doc = LyricsDocument(plainText = "Plain lyric line 1\nPlain lyric line 2")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("music_lyrics_view").performClick()
        composeRule.onNodeWithTag("lyrics_scrub_bar").assertDoesNotExist()
        assertEquals(4, backCount)
    }

    /**
     * V-1.a, V-1.b & V-4.b (paused resume integration):
     * Full MusicPlayerScreen:
     * - Tapping the outer blank margin of the upper cover stage switches to lyrics.
     * - Tapping top/bottom buttons works without accidentally toggling to lyrics.
     * - In lyrics scrub mode while paused, tapping right play button seeks AND resumes playback.
     */
    @Test
    fun musicPlayerScreen_coverStageOuterMarginTogglesLyrics_andScrubResumesPausedPlayback() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val backend = FakePlayerBackend()
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            val playlistStore = EmptyPlaylists()
            val catalogService = MusicCatalogService(emptyList())
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { NoOpSandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineManager = MusicOfflineManager(
                store = EmptyOfflineStore(),
                filePort = NoOpFilePort,
                sourceProvider = provider,
                httpClient = http,
                scope = scope,
                resolutionPipeline = pipeline,
            )
            val lyricsRepo = MusicLyricsRepository(
                lrclibClient = LrclibClient(http),
                platformLyricsLookup = { null },
            )
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineManager,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
            )
            val track = AudioTrack(
                key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1001"),
                title = "直到日落时",
                artist = "Humbert Humbert",
                durationMs = 296_000L,
            )
            controller.injectStateForTest(
                track = track,
                lyrics = sampleLyrics(20),
                positionMs = 31_000L,
                isPlaying = false,
            )
            var backTriggered = 0

            composeRule.setContent {
                KiraStreamTheme {
                    Box(modifier = Modifier.size(width = 320.dp, height = 470.dp)) {
                        MusicPlayerScreen(
                            controller = controller,
                            playlistStore = playlistStore,
                            scriptStore = scripts,
                            offlineManager = offlineManager,
                            catalogService = catalogService,
                            onBack = { backTriggered += 1 },
                            onOpenSources = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // V-1.b: Top bar back button works without toggling to lyrics
            composeRule.onNodeWithTag("music_player_back").performClick()
            assertEquals(1, backTriggered)
            composeRule.onNodeWithTag("music_lyrics_view").assertDoesNotExist()

            // V-1.a: Tap far-left outer blank margin of the upper cover stage (outside the 82% artwork square)
            composeRule.onNodeWithTag("music_player_cover_stage").performTouchInput {
                click(Offset(6f, 8f))
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_lyrics_view").assertIsDisplayed()

            // Idle tap on lyrics returns to cover
            composeRule.onNodeWithTag("lyrics_line_6").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_player_cover_stage").assertIsDisplayed()

            // Enter lyrics again via bottom-right outer stage margin, drag to scrub, tap right play button while paused
            composeRule.onNodeWithTag("music_player_cover_stage").performTouchInput {
                click(Offset(width - 6f, height - 8f))
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyrics_list").performTouchInput { swipeUp() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyrics_scrub_play_btn").performClick()
            composeRule.waitForIdle()
            assertTrue("Scrub play button while paused must resume playback", backend.playWhenReadyCalls.contains(true))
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
