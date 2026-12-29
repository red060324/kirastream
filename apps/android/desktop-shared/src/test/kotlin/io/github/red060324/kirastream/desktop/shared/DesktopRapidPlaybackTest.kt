@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.music.domain.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class DesktopRapidPlaybackTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun `V-11a latest artwork palette and synchronized lyrics survive two out of order responses`() {
        val colors = mapOf("A" to 0x00FF00, "B" to 0x0000FF, "C" to 0xFF0000)
        val workers = Executors.newFixedThreadPool(6)
        val requested = ConcurrentHashMap.newKeySet<String>()
        val delivered = ConcurrentHashMap.newKeySet<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = workers
        server.createContext("/") { call ->
            call.use {
                val key = it.requestURI.path.removePrefix("/").substringBefore('.')
                requested += "image-$key"
                val png = samplePng(colors.getValue(key), 256)
                Thread.sleep(if (key == "C") 20L else 300L)
                delivered += "image-$key"
                runCatching {
                    it.responseHeaders.add("Content-Type", "image/png")
                    it.sendResponseHeaders(200, png.size.toLong())
                    it.responseBody.write(png)
                }
            }
        }
        server.start()
        val client = HttpClient(MockEngine {
            val id = checkNotNull(it.url.parameters["id"])
            requested += "lyrics-$id"
            withContext(NonCancellable) {
                delay(if (id == "C") 20L else 300L)
                delivered += "lyrics-$id"
            }
            respond("""{"lrc":{"lyric":"[00:00.00]Line-$id"}}""")
        }) { install(HttpTimeout) }
        try {
            val tracks = colors.keys.map { song(it).copy(coverUrl = "http://127.0.0.1:${server.address.port}/$it.png") }
            DesktopTestApp(dir.root.toPath(), client).use { f ->
                val ctrl = f.app.musicController
                val nav = DesktopShellNavigationState(DesktopTab.LIBRARY)
                runBlocking {
                    f.app.install("a", primary = true)
                    ctrl.playFromQueue(tracks, 0)
                    until { f.audio.state.value.state == DesktopPlaybackState.PLAYING }
                }
                runDesktopComposeUiTest(width = 1280, height = 800) {
                    setContent { DesktopShellApp(f.app, nav) }
                    click("mini_bar_cover")
                    for ((i, name) in colors.keys.withIndex()) {
                        if (i > 0) ctrl.next()
                        awaitUI(name) { requested.containsAll(listOf("lyrics-$name", "image-$name")) }
                    }
                    awaitUI("all responses") { delivered.size == 6 }
                    waitTag("lyric_lines")
                    onNodeWithText("Line-C").assertIsDisplayed()
                    onNodeWithText("Line-A").assertDoesNotExist()
                    onNodeWithText("Line-B").assertDoesNotExist()
                    mainClock.advanceTimeBy(900)
                    val art = onNodeWithTag("player_art").captureToImage().toPixelMap()
                    val imageColor = art[art.width / 2, art.height / 2]
                    assertTrue(imageColor.red > .9f && imageColor.blue < .1f && imageColor.green < .1f)
                    val seed = onNodeWithTag("music_fullscreen").captureToImage().toPixelMap()[4, 4]
                    assertTrue("Expected red-derived palette but got $seed", seed.red > seed.green && seed.red > seed.blue)
                }
            }
        } finally {
            client.close()
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test
    fun `V-5b transport updates actual playback quality timer and manual script without changing primary`() {
        DesktopTestApp(dir.root.toPath()).use { f ->
            val ctrl = f.app.musicController
            val state = ctrl.uiState
            val nav = DesktopShellNavigationState(DesktopTab.LIBRARY)
            val tracks = listOf(song("a"), song("b"))
            runBlocking {
                f.app.install("primary", primary = true)
                f.app.install("alternate")
                ctrl.playFromQueue(tracks, 0)
                until { state.value.player.state == DesktopPlaybackState.PLAYING }
            }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                click("mini_bar_next")
                awaitUI("next song") { f.audio.loads.size == 2 }
                click("mini_bar_prev")
                awaitUI("previous song") { state.value.currentTrack == tracks.first() && !state.value.isResolving }
                click("mini_bar_mode")
                assertNotEquals(PlayMode.SEQUENTIAL, state.value.playMode)
                onNodeWithTag("mini_bar_volume").performMouseInput { click(center) }
                assertTrue(f.audio.state.value.volume in 0.45f..0.55f)
                onNodeWithTag("mini_bar_seek").performMouseInput { click(center) }
                awaitUI("seek to middle") { f.audio.state.value.positionMs in 119_000L..121_000L }
                ctrl.seekTo(42_000L)
                click("mini_bar_cover")
                click("player_quality")
                waitTag("player_quality_128k")
                click("player_quality_128k")
                awaitUI("quality") { state.value.currentQuality == AudioQuality.Q128K && !state.value.isResolving }
                assertEquals(42_000L, f.audio.loads.last().second)
                click("player_sleep")
                waitTag("sleep_END_OF_TRACK")
                click("sleep_END_OF_TRACK")
                assertTrue(state.value.sleepTimer.isActive)
                click("player_switch")
                waitTag("switch_alternate")
                click("switch_alternate")
                awaitUI("switch") { state.value.activeScriptId == "alternate" }
                assertEquals(42_000L, f.audio.loads.last().second)
                assertEquals("primary", runBlocking { f.app.database.lxScriptStore.getActiveScript()?.id })
                assertEquals(tracks, state.value.queue)
                ctrl.jumpTo(1)
                awaitUI("last item") { !state.value.isResolving }
                ctrl.removeAt(1)
                assertEquals(listOf(tracks[0]), state.value.queue)
                assertEquals(DesktopPlaybackState.PAUSED, state.value.player.state)
            }
        }
    }
}
