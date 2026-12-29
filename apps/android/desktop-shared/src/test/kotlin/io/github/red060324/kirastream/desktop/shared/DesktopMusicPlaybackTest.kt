package io.github.red060324.kirastream.desktop.shared

import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicPlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class DesktopMusicPlaybackTest {
    @get:Rule val dir = TemporaryFolder()
    private val audio = ControlledAudio()
    private val tracks = listOf(song("One"), song("Two"), song("Three"))
    private val ports get() = tempPorts(dir.root.toPath())

    @Test
    fun `queue edits preserve playback and play-next order even under shuffle and repeat`() = runBlocking {
        DesktopAppContainer(ports, audioPlayerOverride = audio, jsSandboxOverride = TestScripts("https://93.184.216.34")).use { app ->
            app.install("a", primary = true)
            val ctrl = app.musicController
            val state = ctrl.uiState
            ctrl.insertAndPlay(tracks[0])
            until { audio.loads.size == 1 }
            ctrl.playFromQueue(tracks, 1)
            until { audio.loads.size == 2 }
            ctrl.seekTo(42_000)
            ctrl.insertAndPlay(tracks[1])
            assertEquals(2, audio.loads.size)
            assertEquals(42_000, audio.state.value.positionMs)
            ctrl.insertAndPlay(tracks.first())
            until { audio.loads.size == 3 }
            assertEquals(listOf("Two", "One", "Three"), state.value.queue.map { it.title })
            ctrl.removeAt(0)
            assertEquals(0, state.value.currentIndex)
            assertEquals(3, audio.loads.size)
            ctrl.setPlayMode(PlayMode.SHUFFLE)
            ctrl.playNext(song("Four"))
            ctrl.playNext(song("Five"))
            ctrl.playNext(song("Four"))
            assertEquals(listOf("One", "Four", "Five", "Three"), state.value.queue.map { it.title })
            assertEquals(2, state.value.pendingPlayNextCount)
            ctrl.removeAt(2)
            assertEquals(1, state.value.pendingPlayNextCount)
            audio.event(DesktopPlaybackState.ENDED)
            until { audio.loads.size == 4 }
            assertEquals("Four", state.value.currentTrack?.title)
            assertEquals(0, state.value.pendingPlayNextCount)
            ctrl.setPlayMode(PlayMode.REPEAT_ONE)
            audio.event(DesktopPlaybackState.ENDED)
            until { audio.loads.size == 5 }
            assertEquals(audio.loads[3], audio.loads[4])
            ctrl.setSleepTimer(SleepTimerPreset.END_OF_TRACK)
            audio.event(DesktopPlaybackState.ENDED)
            until { !state.value.sleepTimer.isActive }
            assertEquals(5, audio.loads.size)
            assertEquals(DesktopPlaybackState.PAUSED, state.value.player.state)
            ctrl.setPlayMode(PlayMode.SEQUENTIAL)
            ctrl.removeAt(1)
            until { audio.loads.size == 6 }
            assertEquals("Three", state.value.currentTrack?.title)
            audio.event(DesktopPlaybackState.ENDED)
            until { audio.loads.size == 7 }
            assertEquals("One", state.value.currentTrack?.title)
            ctrl.clearSession()
            assertTrue(state.value.queue.isEmpty())
        }
    }

    @Test
    fun `deadline pauses playback at the configured fifteen minutes`() = runBlocking {
        DesktopAppContainer(ports, jsSandboxOverride = TestScripts("https://93.184.216.34")).use { app ->
            app.install("a", primary = true)
            val clock = AtomicLong(10)
            val ctrl = DesktopMusicPlaybackController(
                audio, app.localMediaProxy, app.lxScriptProvider, app.database.offlineDownloadStore,
                app.paths.offlineRoot, app.focusCoordinator, null, app.appScope, now = clock::get,
            )
            ctrl.playFromQueue(tracks, 0)
            until { audio.loads.size == 1 }
            ctrl.setSleepTimer(SleepTimerPreset.MIN_15)
            assertEquals(900010L, ctrl.uiState.value.sleepTimer.endAtEpochMs)
            clock.addAndGet(900000)
            until { audio.state.value.state == DesktopPlaybackState.PAUSED }
            assertFalse(ctrl.uiState.value.sleepTimer.isActive)
        }
    }

    @Test
    fun `V-5b manual source changes never reuse the previous script's cached audio at the same quality`() = runBlocking {
        val served = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val source = exchange.requestURI.path
            served += source
            val content = source.toByteArray()
            exchange.responseHeaders.add("Content-Type", "audio/mpeg")
            exchange.responseHeaders.add("Content-Range", "bytes 0-${content.lastIndex}/${content.size}")
            exchange.sendResponseHeaders(206, content.size.toLong())
            exchange.responseBody.use { it.write(content) }
        }
        server.start()
        val scripts = TestScripts("http://127.0.0.1:${server.address.port}")
        try {
            DesktopAppContainer(
                ports, audioPlayerOverride = audio, jsSandboxOverride = scripts,
                addressValidatorOverride = localOnly(server.address.port),
            ).use { app ->
                app.install("a", primary = true)
                app.install("b")
                val ctrl = app.musicController
                suspend fun readSource(id: String, load: Int) {
                    until { audio.loads.size == load && ctrl.uiState.value.activeScriptId == id }
                    val connection = URI(audio.loads.last().first).toURL().openConnection() as HttpURLConnection
                    try {
                        connection.setRequestProperty("Range", "bytes=0-")
                        connection.connectTimeout = 3_000
                        connection.readTimeout = 3_000
                        assertEquals(206, connection.responseCode)
                        assertEquals("/$id.mp3", connection.inputStream.bufferedReader().use { it.readText() })
                    } finally {
                        connection.disconnect()
                    }
                }
                ctrl.playFromQueue(tracks, 0)
                readSource("a", 1)
                until { app.streamCache.usageBytes(MusicDomainId) > 0 }
                readSource("a", 1)
                assertEquals(listOf("/a.mp3"), served)
                ctrl.seekTo(42_000)
                ctrl.switchCurrentTrackScript("b")
                readSource("b", 2)
                assertEquals(42_000L, audio.loads.last().second)
                ctrl.switchCurrentTrackScript("a")
                readSource("a", 3)
                assertEquals(listOf("/a.mp3", "/b.mp3"), served)
                val store = app.database.lxScriptStore
                val primary = checkNotNull(store.getActiveScript())
                assertEquals("a", primary.id)
                store.saveScript(primary.copy(rawScript = "valid a v2"), activate = true)
                ctrl.switchCurrentTrackScript("a")
                readSource("a", 4)
                assertEquals(listOf("/a.mp3", "/b.mp3", "/a.mp3"), served)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `proxy rejects a fake success and consumes its failure once while local errors never change scripts`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { e ->
            val bad = e.requestURI.path == "/a.mp3"
            e.responseHeaders.add("Content-Type", if (bad) "text/html" else "audio/mpeg")
            e.sendResponseHeaders(if (e.requestURI.path == "/c.mp3") 403 else 200, 8)
            e.responseBody.use { it.write(ByteArray(8)) }
        }
        server.start()
        val scripts = TestScripts("http://127.0.0.1:${server.address.port}")
        val client = noNetworkClient()
        try {
            DesktopAppContainer(
                ports, musicHttpClientOverride = client, audioPlayerOverride = audio, jsSandboxOverride = scripts,
                addressValidatorOverride = localOnly(server.address.port),
            ).use { app ->
                app.install("a", primary = true)
                app.install("b")
                app.install("c")
                app.musicPreferences.setScriptPriorityOrder(listOf("a", "b", "c"))
                app.musicPreferences.setAutoFallbackEnabled(true)
                val ctrl = app.musicController
                val state = ctrl.uiState
                fun request(): Int {
                    val conn = URI(audio.loads.last().first).toURL().openConnection() as HttpURLConnection
                    return try { conn.responseCode } finally { conn.disconnect() }
                }
                ctrl.playFromQueue(tracks, 0)
                until { audio.loads.size == 1 }
                assertEquals(502, request())
                val id = audio.loads.last().first.substringAfterLast('/').substringBefore('.')
                audio.event(DesktopPlaybackState.ERROR)
                until { audio.loads.size == 2 }
                assertEquals("b", state.value.activeScriptId)
                assertEquals(200, request())
                assertNull(app.localMediaProxy.consumeFailure(id))
                ctrl.seekTo(42_000)
                ctrl.switchQuality(AudioQuality.Q128K)
                until { audio.loads.size == 3 }
                assertEquals(42000L, audio.loads.last().second)
                scripts.failing = setOf("b")
                ctrl.switchQuality(AudioQuality.Q320K)
                until { state.value.statusNotice != null }
                assertEquals(3, audio.loads.size)
                assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
                scripts.failing = emptySet()
                audio.event(DesktopPlaybackState.ERROR)
                until { state.value.errorMessage != null }
                assertFalse(state.value.sourceError)
                assertEquals(3, audio.loads.size)
                ctrl.switchCurrentTrackScript("c")
                until { audio.loads.size == 4 }
                assertEquals("a", app.database.lxScriptStore.getActiveScript()?.id)
                assertEquals(403, request())
                audio.event(DesktopPlaybackState.ERROR)
                until { audio.loads.size == 5 }
                assertEquals("c", state.value.activeScriptId)
                assertEquals(403, request())
                audio.event(DesktopPlaybackState.ERROR)
                until { state.value.sourceError }
                assertEquals(5, audio.loads.size)

                app.musicPreferences.setAutoFallbackEnabled(false)
                val calls = scripts.attempts.size
                ctrl.playFromQueue(listOf(song("Only", "tx")), 0)
                until { !state.value.isResolving }
                assertEquals(calls, scripts.attempts.size)
                assertTrue(state.value.errorMessage.orEmpty().contains("不支持"))
            }
        } finally {
            server.stop(0)
            client.close()
        }
    }

    @Test
    fun `substitution keeps the original identity and quality targets the effective song`() = runBlocking {
        val music = HttpClient(MockEngine {
            respond("""{"code":200,"result":{"songs":[{"id":555,"name":"One","ar":[{"name":"Artist"}],"dt":240000}]}}""")
        }) { install(HttpTimeout) }
        val scripts = TestScripts("https://93.184.216.34")
        try {
            DesktopAppContainer(ports, musicHttpClientOverride = music, audioPlayerOverride = audio, jsSandboxOverride = scripts).use { app ->
                app.install("a", "wy", true)
                app.musicPreferences.setAutoFallbackEnabled(true)
                val origin = song("One", "tx")
                val ctrl = app.musicController
                ctrl.playFromQueue(listOf(origin, tracks[2]), 0)
                until { !ctrl.uiState.value.isResolving }
                assertEquals(origin, ctrl.uiState.value.currentTrack)
                val actual = ctrl.uiState.value.fallbackPlaybackTrack
                assertEquals("wy", actual?.key?.sourceCode)
                ctrl.switchQuality(AudioQuality.Q128K)
                until { audio.loads.size == 2 }
                assertEquals("wy:a:128k", scripts.attempts.last())
                ctrl.next()
                until { audio.loads.size == 3 }
                assertNull(ctrl.uiState.value.fallbackPlaybackTrack)
                ctrl.switchCurrentTrackCandidate(actual!!)
                until { audio.loads.size == 4 }
                assertEquals(actual, ctrl.uiState.value.queue[1])
                assertEquals(origin, ctrl.uiState.value.queue[0])
            }
        } finally {
            music.close()
        }
    }

    @Test
    fun `nonempty truncation never falls back to online resolution`() = runBlocking {
        val scripts = TestScripts("https://93.184.216.34")
        DesktopAppContainer(ports, audioPlayerOverride = audio, jsSandboxOverride = scripts).use { app ->
            app.install("a", primary = true)
            // Direct fixture writes bypass enqueue, which normally creates tracks/ during reconciliation.
            app.musicOfflineManager.ensureReconciled()
            val item = app.musicOfflineManager.buildDownloadItem(tracks[0], AudioQuality.Q320K)
                .copy(state = DownloadState.COMPLETED, downloadedBytes = 2048, totalBytes = 2048)
            val file = app.paths.offlineDir(item.domainId).resolve(app.musicOfflineManager.decodePayload(item.localRef)!!.localFilePath)
            Files.write(file, ByteArray(1024))
            app.database.offlineDownloadStore.upsert(item)
            app.musicController.playFromQueue(tracks, 0)
            until { app.musicController.uiState.value.offlineCorruptedItemId == item.id }
            assertTrue(audio.loads.isEmpty())
            assertTrue(scripts.attempts.isEmpty())
        }
    }
}
