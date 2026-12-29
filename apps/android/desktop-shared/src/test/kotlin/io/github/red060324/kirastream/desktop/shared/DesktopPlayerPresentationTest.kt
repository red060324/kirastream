@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import io.github.red060324.kirastream.desktop.shared.port.*
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.music.domain.*
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class DesktopPlayerPresentationTest {
    @get:Rule val dir = TemporaryFolder()
    private val root get() = dir.root.toPath()
    private val nav = DesktopShellNavigationState(DesktopTab.LIBRARY)
    private val tracks = listOf(song("first"), song("second"), song("third"))

    @Test
    fun `V-3a spinner debounce resolving buffering exclusive focus and closing the queue`() {
        val gate = tracks.associate { it.key to CompletableDeferred<Unit>() }
        val backend = TestScripts("https://93.184.216.34")
        val scripts = object : JsSandboxPort by backend {
            override suspend fun resolveMusicUrl(
                script: LxScriptRecord, track: AudioTrack, quality: AudioQuality,
            ): ResolvedAudioStream {
                gate.getValue(track.key).await()
                return backend.resolveMusicUrl(script, track, quality)
            }
        }
        val clears = AtomicInteger()
        val media = object : DesktopSystemMediaSessionPort {
            override fun updateMetadata(metadata: DesktopPlaybackMetadata) = Unit
            override fun updatePlaybackState(state: DesktopSystemMediaSessionState, positionMs: Long, durationMs: Long, rate: Float) = Unit
            override fun setCommandHandler(handler: ((DesktopRemoteCommand) -> Unit)?) = Unit
            override fun clear(flushTimeoutMs: Long) { clears.incrementAndGet() }
            override fun release() = Unit
        }
        DesktopTestApp(root, scripts = scripts, ports = tempPorts(root).copy(systemMediaSession = media)).use { f ->
            val ctrl = f.app.musicController
            val focus = f.app.focusCoordinator
            runBlocking { f.app.install("fixture", primary = true) }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                waitForIdle()
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
                fun spinner() = onNodeWithTag("mini_bar_spinner", useUnmergedTree = true)
                fun settle() {
                    mainClock.advanceTimeBy(48)
                    waitForIdle()
                }
                mainClock.autoAdvance = false
                for (i in 0..1) {
                    val slow = i == 1
                    if (slow) nav.selectedTab = DesktopTab.ANIME
                    ctrl.playFromQueue(tracks, i)
                    settle()
                    onNodeWithTag("music_mini_control_bar").assertIsDisplayed()
                    mainClock.advanceTimeBy(120)
                    spinner().assertDoesNotExist()
                    if (slow) {
                        mainClock.advanceTimeBy(380)
                        spinner().assertIsDisplayed()
                    }
                    gate.getValue(tracks[i].key).complete(Unit)
                    runBlocking { until { !ctrl.uiState.value.isResolving } }
                    settle()
                    mainClock.advanceTimeBy(360)
                    spinner().assertDoesNotExist()
                    for (buffering in listOf(true, false)) {
                        f.audio.state.value = f.audio.state.value.copy(isBuffering = buffering)
                        runBlocking { until { ctrl.uiState.value.player.isBuffering == buffering } }
                        settle()
                        mainClock.advanceTimeBy(120)
                        spinner().assertDoesNotExist()
                        if (slow || !buffering) mainClock.advanceTimeBy(380)
                        if (slow && buffering) spinner().assertIsDisplayed() else spinner().assertDoesNotExist()
                    }
                }
                mainClock.autoAdvance = true
                click("mini_bar_toggle")
                awaitUI("paused on anime tab") { onAllNodesWithTag("music_mini_control_bar").fetchSemanticsNodes().isEmpty() }
                assertEquals(DesktopPlaybackState.PAUSED, f.audio.state.value.state)
                click("nav_tab_music")
                waitTag("mini_bar_close")
                click("mini_bar_toggle")
                waitTag("mini_bar_cover")
                click("mini_bar_cover")
                waitTag("music_fullscreen")
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
                shortcut(Key.Escape)
                focus.requestExclusiveForeground("video")
                awaitUI("exclusive") { f.audio.state.value.state == DesktopPlaybackState.PAUSED }
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
                focus.release("video")
                waitTag("mini_bar_close")
                val before = clears.get()
                click("mini_bar_close")
                awaitUI("queue cleared") { ctrl.uiState.value.queue.isEmpty() }
                assertTrue(clears.get() > before)
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
            }
        }
    }

    @Test
    fun `V-10a V-11a bilingual lyrics drag seek resume timeout plain and instrumental plus queue drawer`() {
        DesktopTestApp(root).use { f ->
            val app = f.app
            val ctrl = app.musicController
            runBlocking {
                app.install("fixture", primary = true)
                app.lyricsCache.write(tracks[0].key.serialized, LyricsDocument(lines = List(30) {
                    LyricsLine(it * 5_000L, "Line $it", "译文 $it")
                }))
                app.lyricsCache.write(tracks[1].key.serialized, LyricsDocument(plainText = "仅有文本"))
                app.lyricsCache.write(tracks[2].key.serialized, LyricsDocument(isInstrumental = true))
                ctrl.playFromQueue(tracks, 0)
                until { f.audio.state.value.state == DesktopPlaybackState.PLAYING }
            }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(app, nav) }
                waitTag("mini_bar_cover")
                listOf("prev", "next", "mode", "toggle", "seek", "volume", "download", "queue").forEach {
                    onNodeWithTag("mini_bar_$it").assertIsDisplayed()
                }
                click("mini_bar_cover")
                waitTag("lyric_lines")
                onNodeWithText("译文 0").assertIsDisplayed()
                val art = onNodeWithTag("player_art").fetchSemanticsNode().boundsInRoot
                val lyrics = onNodeWithTag("lyric_lines").fetchSemanticsNode().boundsInRoot
                assertTrue(art.right < lyrics.left)
                ctrl.seekTo(50_000)
                waitTag("lyric_10")
                onNodeWithTag("lyrics_target").assertDoesNotExist()
                onNodeWithText("译文 10").assertIsDisplayed()
                assertEquals(lyrics.center.y, onNodeWithTag("lyric_10").fetchSemanticsNode().boundsInRoot.center.y, 3f)
                click("player_toggle")
                awaitUI("paused") { f.audio.state.value.state == DesktopPlaybackState.PAUSED }
                fun drag() = onNodeWithTag("lyric_lines").performMouseInput {
                    moveTo(center)
                    press()
                    for (i in 1..8) moveTo(center.copy(y = center.y - i * 18f), delayMillis = 16)
                    release()
                }
                mainClock.autoAdvance = false
                drag()
                mainClock.advanceTimeBy(144)
                onNodeWithTag("lyrics_target").assertIsDisplayed()
                val text = onNodeWithTag("lyrics_target").fetchSemanticsNode().config[SemanticsProperties.Text].single().text
                val position = (text.substringBefore(':').toLong() * 60 + text.substringAfter(':').toLong()) * 1_000
                assertTrue(position > 50_000)
                click("lyrics_seek")
                mainClock.advanceTimeBy(80)
                assertEquals(position, f.audio.state.value.positionMs)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                onNodeWithTag("lyrics_target").assertDoesNotExist()
                mainClock.autoAdvance = false
                drag()
                mainClock.advanceTimeBy(80)
                onNodeWithTag("lyrics_target").assertIsDisplayed()
                mainClock.advanceTimeBy(2800)
                onNodeWithTag("lyrics_target").assertIsDisplayed()
                mainClock.advanceTimeBy(200)
                onNodeWithTag("lyrics_target").assertDoesNotExist()
                mainClock.autoAdvance = true
                waitForIdle()
                val active = onNodeWithTag("lyric_${position / 5_000}").fetchSemanticsNode().boundsInRoot
                assertEquals(lyrics.center.y, active.center.y, 3f)
                click("player_queue")
                waitTag("queue_drawer")
                click("queue_item_1")
                waitTag("lyrics_plain")
                onNodeWithText("仅有文本").assertExists()
                awaitUI("second stream") { f.audio.loads.size == 2 }
                click("queue_remove_0")
                assertEquals(0, ctrl.uiState.value.currentIndex)
                assertEquals(tracks[1], ctrl.uiState.value.currentTrack)
                assertEquals(2, f.audio.loads.size)
                click("queue_remove_0")
                waitTag("lyrics_instrumental")
                assertEquals(tracks[2], ctrl.uiState.value.currentTrack)
                shortcut(Key.Escape)
                onNodeWithTag("queue_drawer").assertDoesNotExist()
                onNodeWithTag("music_fullscreen").assertIsDisplayed()
                shortcut(Key.Escape)
                onNodeWithTag("library_playlists").assertIsDisplayed()
                click("mini_bar_queue")
                click("queue_clear")
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
                assertTrue(ctrl.uiState.value.queue.isEmpty())
            }
        }
    }

    @Test
    fun `V-5b substitution keeps original favorite and add target and blocks downloads through UI`() {
        val client = HttpClient(MockEngine {
            respond("""{"code":200,"result":{"songs":[{"id":555,"name":"One","ar":[{"name":"Artist"}],"dt":240000}]}}""")
        }) { install(HttpTimeout) }
        DesktopTestApp(root, client).use { f ->
            val app = f.app
            val library = app.database.musicPlaylistStore
            val ctrl = app.musicController
            val original = song("One", "tx")
            runBlocking {
                app.install("a", "wy", true)
                app.musicPreferences.setAutoFallbackEnabled(true)
                ctrl.playFromQueue(listOf(original, tracks[2]), 0)
                until { !ctrl.uiState.value.isResolving }
            }
            val replacement = checkNotNull(ctrl.uiState.value.fallbackPlaybackTrack)
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(app, nav) }
                waitTag("mini_bar_cover")
                click("mini_bar_cover")
                waitTag("fallback_badge")
                click("player_favorite")
                awaitUI("original favorite") { runBlocking { library.isFavorite(original.key) } }
                assertFalse(runBlocking { library.isFavorite(replacement.key) })
                click("player_add")
                onNodeWithTag("add_new_name").performTextReplacement("原曲")
                click("add_new_confirm")
                awaitUI("new list") { onAllNodesWithTag("add_new_name").fetchSemanticsNodes().isEmpty() }
                val list = runBlocking { library.observePlaylists().first().single { it.name == "原曲" } }
                assertEquals(original, list.tracks.single())
                mainClock.autoAdvance = false
                mainClock.advanceTimeBy(320)
                click("player_download")
                mainClock.advanceTimeBy(220)
                onNodeWithText("请切回原平台音源", substring = true).assertIsDisplayed()
                mainClock.autoAdvance = true
                assertTrue(runBlocking { app.database.offlineDownloadStore.observeAll(MusicDomainId).first().isEmpty() })
                onNodeWithTag("fallback_badge").assertIsDisplayed()
                click("player_next")
                awaitUI("next track") { ctrl.uiState.value.currentTrack == tracks[2] }
                onNodeWithTag("fallback_badge").assertDoesNotExist()
            }
        }
    }
}
