package io.github.red060324.kirastream.desktop.macos

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.key.Key
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.media.LibMpvAudioPlayer
import io.github.red060324.kirastream.desktop.shared.media.LibMpvLoader
import io.github.red060324.kirastream.desktop.shared.media.LibMpvVideoPlayer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackMetadata
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionState
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState
import io.github.red060324.kirastream.desktop.shared.ui.DesktopTab
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.SourceProviderId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities

class MacOsNativeAndPlaybackTest {

    companion object {
        @JvmField
        @ClassRule
        val mediaFixtures: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

        private val fixtureDir: Path get() = mediaFixtures.root.toPath()
        private lateinit var mp4Bars854: Path
        private lateinit var mp4720p: Path
        private lateinit var mp41080p: Path
        private lateinit var mkvWithAss: Path
        private lateinit var wavSample: Path
        private lateinit var oggSample: Path
        private var hostHasAudioOutput: Boolean = false

        @JvmStatic
        @BeforeClass
        fun setUpFixtures() {
            mp4Bars854 = fixtureDir.resolve("bars_854x480.mp4")
            mp4720p = fixtureDir.resolve("seg_720p.mp4")
            mp41080p = fixtureDir.resolve("bench_1080p_120f.mp4")
            mkvWithAss = fixtureDir.resolve("subbed_ass.mkv")
            wavSample = fixtureDir.resolve("tone.wav")
            oggSample = fixtureDir.resolve("tone.ogg")

            SyntheticMediaFixtures.generateMp4(mp4Bars854, 854, 480, frameCount = 45, fps = 30, pattern = SyntheticMediaFixtures.VideoPattern.RGB_COLOR_BARS)
            SyntheticMediaFixtures.generateMp4(mp4720p, 1280, 720, frameCount = 30, fps = 30, pattern = SyntheticMediaFixtures.VideoPattern.SOLID_BLUE)
            SyntheticMediaFixtures.generateMp4(mp41080p, 1920, 1080, frameCount = 120, fps = 30, pattern = SyntheticMediaFixtures.VideoPattern.MOVING_1080P_BAR)
            SyntheticMediaFixtures.generateMkvWithAssSubtitle(mkvWithAss, 640, 360, frameCount = 24, fps = 12)
            SyntheticMediaFixtures.generateWav(wavSample, durationSec = 2.0)
            SyntheticMediaFixtures.generateOggFlac(oggSample, durationSec = 2.0)

            hostHasAudioOutput = detectCoreAudioOutput()
            println("MACOS_HOST_AUDIO_OUTPUT=$hostHasAudioOutput")
        }

        private fun detectCoreAudioOutput(): Boolean = runCatching {
            val proc = ProcessBuilder("system_profiler", "SPAudioDataType").redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor(5, TimeUnit.SECONDS)
            out.contains("Default Output Device: Yes") || out.contains("Output Channels:")
        }.getOrDefault(false)

        private fun preferredAudioDriver(): String = if (hostHasAudioOutput) "coreaudio" else "null"
    }

    private interface TestPosixLib : Library {
        fun setlocale(category: Int, locale: String?): String?
        fun pthread_create(
            thread: PointerByReference,
            attr: Pointer?,
            startRoutine: PthreadStartRoutine,
            arg: Pointer?,
        ): Int
        fun pthread_join(thread: Pointer?, retval: Pointer?): Int
    }

    private interface PthreadStartRoutine : Callback {
        fun invoke(arg: Pointer?): Pointer?
    }

    private interface SwiftCoreDirectLib : Library {
        fun kira_nowplaying_dispatch_command(handleId: Long, cmdCode: Int, posMs: Long)
    }

    private fun testHost(): MacOsNativeMediaHost = MacOsNativeMediaHost()

    private fun allowPortValidator(port: Int): UpstreamAddressValidator = object : UpstreamAddressValidator {
        override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getLoopbackAddress())
        override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) = Unit
        override fun validateUrl(url: HttpUrl, proxyPort: Int) {
            if (url.port != port) throw IllegalArgumentException("Disallowed port ${url.port}")
        }
    }

    private fun startRangeStubServer(
        files: Map<String, Path>,
        requiredReferer: String? = null,
        requiredUserAgent: String? = null,
        observedRanges: MutableList<String> = CopyOnWriteArrayList(),
        observedHeadersOk: AtomicBoolean = AtomicBoolean(true),
    ): HttpServer {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        for ((route, file) in files) {
            val allBytes = Files.readAllBytes(file)
            server.createContext(route) { ex ->
                if (requiredReferer != null && ex.requestHeaders.getFirst("Referer") != requiredReferer) {
                    observedHeadersOk.set(false)
                    ex.sendResponseHeaders(403, -1)
                    ex.close()
                    return@createContext
                }
                if (requiredUserAgent != null && ex.requestHeaders.getFirst("User-Agent") != requiredUserAgent) {
                    observedHeadersOk.set(false)
                    ex.sendResponseHeaders(403, -1)
                    ex.close()
                    return@createContext
                }
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null) {
                    observedRanges += "$route:$range"
                    val spec = range.removePrefix("bytes=").split("-")
                    val start = spec[0].toLongOrNull() ?: 0L
                    val end = (spec.getOrNull(1)?.toLongOrNull() ?: (allBytes.size - 1L)).coerceAtMost(allBytes.size - 1L)
                    val len = (end - start + 1L).toInt().coerceAtLeast(0)
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/${allBytes.size}")
                    ex.sendResponseHeaders(206, len.toLong())
                    if (ex.requestMethod != "HEAD") {
                        ex.responseBody.use { it.write(allBytes, start.toInt(), len) }
                    } else {
                        ex.responseBody.close()
                    }
                } else {
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.sendResponseHeaders(200, allBytes.size.toLong())
                    if (ex.requestMethod != "HEAD") {
                        ex.responseBody.use { it.write(allBytes) }
                    } else {
                        ex.responseBody.close()
                    }
                }
            }
        }
        server.start()
        return server
    }

    @Test
    fun `audio start resets on reuse and a replaced or stopped generation never produces a second EOF`() {
        val player = LibMpvAudioPlayer(testHost(), "null")
        val uri = wavSample.toUri().toASCIIString()
        val short = fixtureDir.resolve("short.wav")
        SyntheticMediaFixtures.generateWav(short, 0.5)
        try {
            player.load(uri, autoPlay = false, startPositionMs = 1_000)
            assertTrue("seek on load", waitFor(4000) {
                player.state.value.let { it.state == DesktopPlaybackState.PAUSED && it.durationMs == 2000L && it.positionMs >= 800 }
            })
            player.load(uri, autoPlay = false, startPositionMs = 0)
            assertTrue("reset offset", waitFor(4000) {
                player.state.value.let { it.state == DesktopPlaybackState.PAUSED && it.positionMs < 100 }
            })
            player.play()
            assertTrue(waitFor(3000) { player.state.value.positionMs in 100..750 })
            player.stop()
            assertEquals(DesktopPlaybackState.IDLE, player.state.value.state)
            val shortUri = short.toUri().toASCIIString()
            repeat(3) { round ->
                repeat(4) { player.load(shortUri, true) }
                player.load(uri, false, startPositionMs = 1_700)
                val gen = player.state.value.loadGeneration
                val primed = waitFor(3000) {
                    player.state.value.let {
                        it.state == DesktopPlaybackState.PAUSED && it.durationMs == 2000L && it.positionMs >= 1600
                    }
                }
                assertTrue("rapid reload $round failed: ${player.state.value}", primed)
                // Inspect the settled offset too, not just the initial optimistic load value.
                assertFalse("lost paused offset: $round", waitFor(90) {
                    val state = player.state.value
                    state.positionMs !in 1600L..1800L || state.state != DesktopPlaybackState.PAUSED
                })
                player.play()
                val playing = waitFor(250) { player.state.value.state == DesktopPlaybackState.PLAYING }
                assertTrue("resume $round failed: ${player.state.value}", playing)
                player.load(uri, false)
                assertTrue(waitFor(3000) { player.state.value.state == DesktopPlaybackState.PAUSED })
                assertEquals(gen + 1, player.state.value.loadGeneration)
                assertFalse(waitFor(550) { player.state.value.state == DesktopPlaybackState.ENDED })
            }
            val last = player.state.value.loadGeneration
            player.load(shortUri, true)
            assertTrue(waitFor(3000) { player.state.value.state == DesktopPlaybackState.ENDED })
            assertEquals(last + 1, player.state.value.loadGeneration)
        } finally {
            player.release()
        }
    }

    @Test
    fun `the actual libmpv open range is cached once and finite probes never populate the disk`() {
        val ranges = CopyOnWriteArrayList<String>()
        val server = startRangeStubServer(mapOf("/audio.wav" to wavSample), observedRanges = ranges)
        val root = Files.createTempDirectory("kira-206-")
        val paths = DesktopStoragePaths(object : DesktopAppDirsPort {
            override val appDataRoot = root.resolve("data")
            override val cacheRoot = root.resolve("cache")
        })
        val cache = DomainStreamCache(paths)
        val player = LibMpvAudioPlayer(testHost(), "null")
        try {
            DesktopLocalMediaProxy(cache, addressValidator = allowPortValidator(server.address.port)).use { proxy ->
                fun url(key: String) = proxy.registerRemoteStream(
                    MusicDomainId, "http://127.0.0.1:${server.address.port}/audio.wav", cacheKey = key,
                )
                repeat(2) {
                    player.load(url("repeat"), false)
                    assertTrue(waitFor(3000) {
                        player.state.value.state == DesktopPlaybackState.PAUSED && cache.lookup(MusicDomainId, "repeat") != null
                    })
                    player.stop()
                }
                assertEquals(listOf("/audio.wav:bytes=0-"), ranges.toList())
                for (range in listOf("bytes=0-1", "bytes=100-")) {
                    val connection = java.net.URI(url(range)).toURL().openConnection() as java.net.HttpURLConnection
                    connection.setRequestProperty("Range", range)
                    assertEquals(206, connection.responseCode)
                    connection.inputStream.use { it.readBytes() }
                    connection.disconnect()
                    assertEquals(null, cache.lookup(MusicDomainId, range))
                }
            }
        } finally {
            player.release()
            server.stop(0)
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a starved loopback stream enters and leaves cache pause and publishes a buffered end`() {
        val longWav = fixtureDir.resolve("starved.wav")
        SyntheticMediaFixtures.generateWav(longWav, durationSec = 12.0)
        val bytes = Files.readAllBytes(longWav)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val release = java.util.concurrent.CountDownLatch(1)
        server.createContext("/slow.wav") { ex ->
            ex.responseHeaders.add("Content-Type", "audio/wav")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use {
                val part = bytes.size / 4
                it.write(bytes, 0, part)
                it.flush()
                release.await(8, java.util.concurrent.TimeUnit.SECONDS)
                it.write(bytes, part, bytes.size - part)
            }
        }
        server.start()
        val player = LibMpvAudioPlayer(testHost(), "null")
        try {
            player.load("http://127.0.0.1:${server.address.port}/slow.wav", true)
            assertTrue("buffer end ${player.state.value}", waitFor(5000) { player.state.value.bufferedPositionMs > 0 })
            val paused = waitFor(6000) { player.state.value.isBuffering }
            assertTrue("expected a cache pause, got ${player.state.value}", paused)
            release.countDown()
            assertTrue(waitFor(4500) { !player.state.value.isBuffering && player.state.value.positionMs > 3500L })
        } finally {
            release.countDown()
            player.release()
            server.stop(0)
        }
    }

    @Test
    fun `V-5a unified LGPL libmpv dual instance with de_DE locale ASS MKV OGG WAV HTTP 206 and focus coordination`() {
        // 1. Initialize AWT first, then pollute C LC_NUMERIC to de_DE.UTF-8 to verify ensureCLocale() idempotently restores "C"
        SwingUtilities.invokeAndWait { /* initialize AWT */ }
        val host = testHost()
        val libc = Native.load("c", TestPosixLib::class.java)
        libc.setlocale(MacOsNativeMediaHost.MACOS_LC_NUMERIC, "de_DE.UTF-8")
        host.ensureCLocale()
        assertEquals("C", host.currentCLocale())

        // Dual-side LGPL compliance audit
        val audit = LibMpvLoader.auditLgplCompliance(host)
        assertTrue("Expected LGPL compliant libmpv+avcodec, reason=${audit.failureReason}", audit.isCompliant)

        val ranges = CopyOnWriteArrayList<String>()
        val headersOk = AtomicBoolean(true)
        val stub = startRangeStubServer(
            files = mapOf(
                "/bars.mp4" to mp4Bars854,
                "/subbed.mkv" to mkvWithAss,
                "/tone.wav" to wavSample,
                "/tone.ogg" to oggSample,
            ),
            requiredReferer = "https://kira.ref/",
            requiredUserAgent = "KiraTest/1.0",
            observedRanges = ranges,
            observedHeadersOk = headersOk,
        )
        val tempRoot = Files.createTempDirectory("kira-v5a-")
        val dirs = object : DesktopAppDirsPort {
            override val appDataRoot: Path = tempRoot.resolve("Application Support").resolve("KiraStream")
            override val cacheRoot: Path = tempRoot.resolve("Caches").resolve("KiraStream")
        }
        val paths = DesktopStoragePaths(dirs)
        val streamCache = DomainStreamCache(paths)
        val proxy = DesktopLocalMediaProxy(
            streamCache = streamCache,
            allowedLocalRoots = listOf(paths.appDataRoot, paths.cacheRoot),
            addressValidator = allowPortValidator(stub.address.port),
        )
        val nowPlaying = MacOsNowPlayingAdapter(host)
        val audioPlayer = LibMpvAudioPlayer(host, audioOutputDriver = preferredAudioDriver())
        val videoPlayer = LibMpvVideoPlayer(host, audioOutputDriver = preferredAudioDriver())
        try {
            val base = "http://127.0.0.1:${stub.address.port}"
            val reqHeaders = mapOf("Referer" to "https://kira.ref/", "User-Agent" to "KiraTest/1.0")

            // 2. Audio: OGG & WAV playback via HTTP 206 + injected Referer/UA
            val oggUrl = proxy.registerRemoteStream(MusicDomainId, "$base/tone.ogg", headers = reqHeaders)
            audioPlayer.load(oggUrl, autoPlay = true)
            assertTrue("OGG audio failed to become playing/ready: ${audioPlayer.state.value}", waitFor(5_000) {
                audioPlayer.state.value.state == DesktopPlaybackState.PLAYING && audioPlayer.state.value.durationMs > 0L
            })
            val pos0 = audioPlayer.state.value.positionMs
            Thread.sleep(350L)
            assertTrue("Expected OGG position to advance", audioPlayer.state.value.positionMs >= pos0)
            audioPlayer.setVolume(0.45f)
            assertEquals(0.45f, audioPlayer.state.value.volume, 0.01f)

            val wavUrl = proxy.registerRemoteStream(MusicDomainId, "$base/tone.wav", headers = reqHeaders)
            audioPlayer.load(wavUrl, autoPlay = true)
            assertTrue("WAV audio failed to play: ${audioPlayer.state.value}", waitFor(5_000) {
                audioPlayer.state.value.state == DesktopPlaybackState.PLAYING && audioPlayer.state.value.durationMs > 0L
            })

            // Sync Now Playing metadata & playbackState
            nowPlaying.updateMetadata(DesktopPlaybackMetadata("Kira OGG", "Artist", "Album", durationMs = 2_000L))
            nowPlaying.updatePlaybackState(DesktopSystemMediaSessionState.PLAYING, 200L, 2_000L, 1.0f)

            // 3. Video: MP4 + HTTP 206 + 5 playback rates (0.75x..2.0x) + non-zero BGRA pixels
            val mp4Url = proxy.registerRemoteStream(AnimeDomainId, "$base/bars.mp4", headers = reqHeaders)
            videoPlayer.load(mp4Url, autoPlay = true)
            assertTrue("MP4 video failed to produce non-zero frame: ${videoPlayer.state.value}", waitFor(6_000) {
                val f = videoPlayer.currentFrame.value
                f != null && f.width == 854 && f.height == 480
            })
            val frameBmp = videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap()
            assertTrue("Expected non-zero BGRA pixel", frameBmp.getColor(100, 100) != 0)
            for (rate in listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)) {
                videoPlayer.setPlaybackRate(rate)
                assertEquals(rate, videoPlayer.state.value.playbackRate, 0.01f)
            }
            videoPlayer.setVolume(0.5f)
            assertEquals(0.5f, videoPlayer.state.value.volume, 0.01f)

            // 4. Video: MKV with embedded ASS soft subtitle track -> decodes & renders without crash
            val mkvUrl = proxy.registerRemoteStream(AnimeDomainId, "$base/subbed.mkv", headers = reqHeaders)
            videoPlayer.load(mkvUrl, autoPlay = true)
            assertTrue("MKV+ASS video failed to render frame: ${videoPlayer.state.value}", waitFor(6_000) {
                val f = videoPlayer.currentFrame.value
                f != null && f.width == 640 && f.height == 360
            })
            val mkvBmp = videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap()
            assertTrue("Expected non-zero MKV+ASS pixel", mkvBmp.getColor(50, 50) != 0)

            assertTrue("Upstream rejected Referer/User-Agent headers", headersOk.get())
            assertTrue("Expected HTTP 206 Range requests from libmpv, observed=$ranges", ranges.isNotEmpty())
        } finally {
            videoPlayer.release()
            audioPlayer.release()
            nowPlaying.clear(50L)
            nowPlaying.release()
            proxy.close()
            stub.stop(0)
            tempRoot.toFile().deleteRecursively()
        }
        assertEquals(0, LibMpvLoader.activeMpvInstances.get())
        assertEquals(0, LibMpvLoader.activeRenderContexts.get())
        assertEquals(0, LibMpvLoader.activeOffHeapBuffers.get())
    }

    @Test
    fun `V-5c MenuBar shortcuts text input protection and exclusive anime remote command routing`() {
        val tempRoot = Files.createTempDirectory("kira-v5c-")
        val host = testHost()
        val dirs = object : DesktopAppDirsPort {
            override val appDataRoot: Path = tempRoot.resolve("Application Support").resolve("KiraStream")
            override val cacheRoot: Path = tempRoot.resolve("Caches").resolve("KiraStream")
        }
        val audioPlayer = LibMpvAudioPlayer(host, audioOutputDriver = "null")
        val videoPlayer = LibMpvVideoPlayer(host, audioOutputDriver = "null")
        val container = DesktopAppContainer(
            ports = DesktopPlatformPorts(appDirs = dirs, nativeMediaHost = host, audioOutputDriver = "null"),
            audioPlayerOverride = audioPlayer,
            videoPlayerOverride = videoPlayer,
        )
        val nav = DesktopShellNavigationState()
        val quitCalled = AtomicBoolean(false)
        val menuController = MacOsMenuBarController(container, nav) { quitCalled.set(true) }
        try {
            // Load real local wav to audio player so toggle play/pause transitions cleanly
            audioPlayer.load(wavSample.toUri().toASCIIString(), autoPlay = true)
            assertTrue(waitFor(4_000) { audioPlayer.state.value.state == DesktopPlaybackState.PLAYING })

            // Text input focused: Space, Cmd+Left, Cmd+Right MUST NOT trigger playback controls!
            nav.isTextInputFocused = true
            assertFalse(menuController.handleKeyShortcut(Key.Spacebar))
            assertFalse(menuController.handleKeyShortcut(Key.DirectionLeft, meta = true, alt = false))
            assertFalse(menuController.handleKeyShortcut(Key.DirectionRight, meta = true, alt = false))
            assertEquals(DesktopPlaybackState.PLAYING, audioPlayer.state.value.state)

            // IME composing: bare Space MUST NOT trigger playback controls!
            nav.isTextInputFocused = false
            nav.isImeComposing = true
            assertFalse(menuController.handleKeyShortcut(Key.Spacebar))
            assertEquals(DesktopPlaybackState.PLAYING, audioPlayer.state.value.state)

            // Unfocused: bare Space & Cmd+Option+P toggle play/pause; Cmd+F / Cmd+, / Cmd+Q route accurately
            nav.isImeComposing = false
            assertTrue(menuController.handleKeyShortcut(Key.Spacebar))
            assertTrue(waitFor(2_000) { audioPlayer.state.value.state == DesktopPlaybackState.PAUSED })
            assertTrue(menuController.handleKeyShortcut(Key.P, meta = true, alt = true))
            assertTrue(waitFor(2_000) { audioPlayer.state.value.state == DesktopPlaybackState.PLAYING })

            assertTrue(menuController.handleKeyShortcut(Key.F, meta = true))
            assertTrue(nav.searchFocusTick > 0)
            assertTrue(menuController.handleKeyShortcut(Key.Comma, meta = true))
            assertEquals(DesktopTab.SETTINGS, nav.selectedTab)
            assertTrue(menuController.handleKeyShortcut(Key.Q, meta = true))
            assertTrue(quitCalled.get())

            // Enter exclusive anime foreground -> music pauses, bottom mini bar hidden, remote commands route to anime ONLY
            container.focusCoordinator.requestExclusiveForeground("desktop-anime-foreground")
            assertTrue(waitFor(2_000) { audioPlayer.state.value.state == DesktopPlaybackState.PAUSED })
            assertTrue(container.focusCoordinator.isExclusiveForegroundActive.value)

            // Next/Prev/Play during exclusive anime MUST NOT resume background music!
            assertTrue(menuController.handleKeyShortcut(Key.DirectionRight, meta = true, alt = true))
            assertTrue(menuController.handleKeyShortcut(Key.DirectionLeft, meta = true, alt = true))
            container.mediaCommandRouter.dispatch(DesktopRemoteCommand.Play)
            Thread.sleep(150L)
            assertEquals(DesktopPlaybackState.PAUSED, audioPlayer.state.value.state)
            container.focusCoordinator.release("desktop-anime-foreground")
            assertEquals(DesktopPlaybackState.PAUSED, audioPlayer.state.value.state)
        } finally {
            container.shutdown()
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-6b 3 cycles of active libmpv video plus audio plus offline download concurrent shutdown under 3s each`() {
        val host = testHost()
        val stub = startRangeStubServer(
            files = mapOf(
                "/bars.mp4" to mp4Bars854,
                "/tone.wav" to wavSample,
            ),
        )
        try {
            repeat(3) { cycle ->
                val tempRoot = Files.createTempDirectory("kira-v6b-cycle-$cycle-")
                val dirs = object : DesktopAppDirsPort {
                    override val appDataRoot: Path = tempRoot.resolve("Application Support").resolve("KiraStream")
                    override val cacheRoot: Path = tempRoot.resolve("Caches").resolve("KiraStream")
                }
                val nowPlaying = MacOsNowPlayingAdapter(host)
                val stalled = PendingMusicDownload()
                val container = DesktopAppContainer(
                    musicHttpClientOverride = stalled.client,
                    ports = DesktopPlatformPorts(
                        appDirs = dirs,
                        nativeMediaHost = host,
                        systemMediaSession = nowPlaying,
                        audioOutputDriver = "null",
                    ),
                    addressValidatorOverride = allowPortValidator(stub.address.port),
                )
                try {
                    val base = "http://127.0.0.1:${stub.address.port}"
                    stalled.begin(container)
                    val vUrl = container.localMediaProxy.registerRemoteStream(AnimeDomainId, "$base/bars.mp4")
                    val aUrl = container.localMediaProxy.registerRemoteStream(MusicDomainId, "$base/tone.wav")
                    container.videoPlayer.load(vUrl, autoPlay = true)
                    container.audioPlayer.load(aUrl, autoPlay = true)
                    assertTrue("Cycle $cycle video did not emit frame", waitFor(5_000) {
                        container.videoPlayer.currentFrame.value != null
                    })
                    assertTrue("Cycle $cycle audio did not play", waitFor(5_000) {
                        container.audioPlayer.state.value.state == DesktopPlaybackState.PLAYING
                    })

                    assertTrue("Cycle $cycle download was not in progress", stalled.isPending(container))
                    val proxyPort = container.localMediaProxy.port
                    val t0 = System.nanoTime()
                    container.shutdown()
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    assertTrue("Cycle $cycle shutdown took ${elapsedMs}ms (> 3000ms)", elapsedMs <= 3_000L)

                    // Proxy rejects new connections
                    val canConnect = runCatching {
                        Socket(InetAddress.getLoopbackAddress(), proxyPort).use { true }
                    }.getOrDefault(false)
                    assertFalse("Proxy must reject new connections after shutdown", canConnect)

                    assertTrue("Cycle $cycle still has active jobs", container.appScope.coroutineContext[Job]!!.isCompleted)
                    assertTrue(container.database.isClosed())
                    assertEquals(0, LibMpvLoader.activeMpvInstances.get())
                    assertEquals(0, LibMpvLoader.activeRenderContexts.get())
                    assertEquals(0, LibMpvLoader.activeOffHeapBuffers.get())
                    assertEquals(0, nowPlaying.activeNativeHandles())
                } finally {
                    container.shutdown()
                    stalled.close()
                    tempRoot.toFile().deleteRecursively()
                }
            }
        } finally {
            stub.stop(0)
        }
    }

    @Test
    fun `V-7a corrupted media degrades cleanly and Swift JNI bridge survives concurrent EDT unattached exception and recreate cycles`() {
        val host = testHost()
        val tempRoot = Files.createTempDirectory("kira-v7a-")
        val corruptFile = tempRoot.resolve("corrupt.mp4")
        Files.write(corruptFile, ByteArray(128) { 0x5A })

        val audioPlayer = LibMpvAudioPlayer(host, audioOutputDriver = "null")
        val videoPlayer = LibMpvVideoPlayer(host, audioOutputDriver = "null")
        try {
            // 1. Corrupted media degrades gracefully without JVM crash
            audioPlayer.load(corruptFile.toUri().toASCIIString(), autoPlay = true)
            videoPlayer.load(corruptFile.toUri().toASCIIString(), autoPlay = true)
            assertTrue("Expected corrupted audio to enter ERROR/ENDED", waitFor(4_000) {
                audioPlayer.state.value.state in setOf(DesktopPlaybackState.ERROR, DesktopPlaybackState.ENDED)
            })
            assertTrue("Expected corrupted video to enter ERROR/ENDED", waitFor(4_000) {
                videoPlayer.state.value.state in setOf(DesktopPlaybackState.ERROR, DesktopPlaybackState.ENDED)
            })
        } finally {
            audioPlayer.release()
            videoPlayer.release()
            tempRoot.toFile().deleteRecursively()
        }

        // 2. Swift/JNI bridge: 20 concurrent AppKit pings from background threads + AWT EDT -> zero SIGTRAP/deadlock
        val first = MacOsNowPlayingAdapter(host)
        try {
            val pool = Executors.newFixedThreadPool(4)
            val latch = CountDownLatch(20)
            repeat(15) {
                pool.execute {
                    try {
                        first.pingAppKitMainThreadAsync()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            repeat(5) {
                SwingUtilities.invokeLater {
                    try {
                        first.pingAppKitMainThreadAsync()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue("Concurrent AppKit pings deadlocked", latch.await(5, TimeUnit.SECONDS))
            pool.shutdownNow()

            // 3. Attached JVM thread + unattached native POSIX thread + Kotlin exception-throwing callback + concurrent release
            val received = AtomicInteger(0)
            first.setCommandHandler {
                received.incrementAndGet()
                throw RuntimeException("Simulated Kotlin callback failure")
            }
            // (a) Attached JVM thread
            first.dispatchNativeCommandForHandle(cmdCode = 3)
            assertEquals(1, received.get())

            // (b) Genuine unattached POSIX thread via pthread_create -> exercises JNI_EDETACHED + AttachCurrentThreadAsDaemon + DetachCurrentThread!
            val libc = Native.load("c", TestPosixLib::class.java)
            val swiftDirect = Native.load(host.swiftCoreDylibPath.toString(), SwiftCoreDirectLib::class.java)
            val targetHandle = first.currentHandleId()
            val pthreadRef = PointerByReference()
            val routine = object : PthreadStartRoutine {
                override fun invoke(arg: Pointer?): Pointer? {
                    swiftDirect.kira_nowplaying_dispatch_command(targetHandle, 3, 0L)
                    return null
                }
            }
            assertEquals(0, libc.pthread_create(pthreadRef, null, routine, null))
            assertEquals(0, libc.pthread_join(pthreadRef.value, null))
            assertEquals(2, received.get())

            // Concurrent dispatch during release -> zero dangling access / crash
            val raceThread = Thread {
                repeat(10) { first.dispatchNativeCommandForHandle(cmdCode = 1) }
            }.apply { start() }
            first.release()
            raceThread.join(2_000L)
        } finally {
            first.release()
        }

        // 4. Two full create -> destroy -> recreate cycles + old handle destroy never clears new handle
        val h1 = MacOsNowPlayingAdapter(host)
        val h2 = MacOsNowPlayingAdapter(host)
        val h2Hits = AtomicInteger(0)
        h2.setCommandHandler { cmd -> if (cmd is DesktopRemoteCommand.SeekTo && cmd.positionMs == 12_345L) h2Hits.incrementAndGet() }
        h1.release() // Destroying older handle h1 must NOT affect h2!
        h2.dispatchNativeCommandForHandle(cmdCode = 6, posMs = 12_345L)
        assertEquals(1, h2Hits.get())
        h2.release()

        val h3 = MacOsNowPlayingAdapter(host)
        val h3Hits = AtomicInteger(0)
        h3.setCommandHandler { if (it == DesktopRemoteCommand.TogglePlayPause) h3Hits.incrementAndGet() }
        h3.dispatchNativeCommandForHandle(cmdCode = 3)
        assertEquals("Rebuilt handle must fire exactly 1 callback per event", 1, h3Hits.get())
        h3.clear(50L)
        h3.release()
        assertEquals(0, h3.activeNativeHandles())
    }

    @Test
    fun `V-8a macOS Application Support and Caches path mapping with space URI encoding dual clear rewrite and offline bypass`() =
        runBlocking {
            val fakeHome = Files.createTempDirectory("kira-fake-home-")
            try {
                val dirs = MacOsAppDirsAdapter(userHome = fakeHome)
                assertEquals(
                    fakeHome.resolve("Library").resolve("Application Support").resolve("KiraStream").normalize(),
                    dirs.appDataRoot,
                )
                assertEquals(
                    fakeHome.resolve("Library").resolve("Caches").resolve("KiraStream").normalize(),
                    dirs.cacheRoot,
                )
                assertTrue(dirs.appDataRoot.toString().contains("Application Support"))

                    val host = testHost()
                    val audioPlayer = LibMpvAudioPlayer(host, audioOutputDriver = preferredAudioDriver())
                    val videoPlayer = LibMpvVideoPlayer(host, audioOutputDriver = "null")
                    val container = DesktopAppContainer(
                        ports = DesktopPlatformPorts(appDirs = dirs, nativeMediaHost = host, audioOutputDriver = preferredAudioDriver()),
                        audioPlayerOverride = audioPlayer,
                        videoPlayerOverride = videoPlayer,
                    )
                try {
                    // Populate both domains
                    val musicOfflineFile = container.paths.offlineDir(MusicDomainId).resolve("tracks").resolve("offline song.wav")
                    Files.createDirectories(musicOfflineFile.parent)
                    Files.copy(wavSample, musicOfflineFile)
                    val animeOfflineSentinel = container.paths.offlineDir(AnimeDomainId).resolve("ep1.bin")
                    Files.writeString(animeOfflineSentinel, "anime-offline-protected")

                    container.streamCache.putComplete(MusicDomainId, "m-stream", "audio/wav", ByteArray(4096) { 1 })
                    container.streamCache.putComplete(AnimeDomainId, "a-stream", "video/mp4", ByteArray(4096) { 2 })

                    // Clear Music temp caches -> Music cleared & re-writable; Anime & Application Support untouched!
                    container.storageManager.clearAllTemporaryCaches(MusicDomainId)
                    assertEquals(0L, container.streamCache.usageBytes(MusicDomainId))
                    assertTrue(container.streamCache.usageBytes(AnimeDomainId) > 0L)
                    assertTrue(Files.exists(musicOfflineFile))
                    assertTrue(Files.exists(animeOfflineSentinel))
                    assertNotNull(container.streamCache.putComplete(MusicDomainId, "m-stream-rewrite", "audio/wav", ByteArray(2048) { 3 }))

                    // Clear Anime temp caches -> Anime cleared & re-writable; Music & Application Support untouched!
                    container.storageManager.clearAllTemporaryCaches(AnimeDomainId)
                    assertEquals(0L, container.streamCache.usageBytes(AnimeDomainId))
                    assertTrue(container.streamCache.usageBytes(MusicDomainId) > 0L)
                    assertNotNull(container.streamCache.putComplete(AnimeDomainId, "a-stream-rewrite", "video/mp4", ByteArray(2048) { 4 }))

                    // Offline playback from path containing space ("Application Support/.../offline song.wav")
                    val track = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "offwav"), "Space Offline", "Tester")
                    container.database.offlineDownloadStore.upsert(
                        OfflineDownloadItem(
                            id = "music:offwav",
                            domainId = MusicDomainId,
                            groupId = "wy",
                            groupTitle = "网易云",
                            itemKey = track.key.serialized,
                            title = track.title,
                            state = DownloadState.COMPLETED,
                            downloadedBytes = Files.size(musicOfflineFile),
                            totalBytes = Files.size(musicOfflineFile),
                            localRef = Json.encodeToString(
                                MusicOfflinePayload(track, AudioQuality.Q320K, "tracks/offline song.wav"),
                            ),
                            updatedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                    val proxyBefore = container.localMediaProxy.requestCount()
                    val cacheBefore = container.streamCache.usageBytes(MusicDomainId)

                    container.musicController.playFromQueue(listOf(track), 0)
                    val ok = waitFor(10_000) {
                        val snap = audioPlayer.state.value
                        container.musicController.uiState.value.isPlayingOfflineFile &&
                            snap.errorMessage == null &&
                            snap.durationMs >= 1_500L &&
                            snap.state in setOf(DesktopPlaybackState.PLAYING, DesktopPlaybackState.ENDED)
                    }
                    assertTrue(
                        "Offline WAV track failed to play via libmpv: state=${audioPlayer.state.value} ui=${container.musicController.uiState.value}",
                        ok,
                    )
                    assertEquals("Offline playback must bypass local media proxy", proxyBefore, container.localMediaProxy.requestCount())
                    assertEquals("Offline playback must not write STREAM_CACHE", cacheBefore, container.streamCache.usageBytes(MusicDomainId))
                } finally {
                    container.shutdown()
                }
            } finally {
                fakeHome.toFile().deleteRecursively()
            }
        }

    @Test
    fun `V-12a unaligned 854x480 stride color accuracy 720p to 1080p resize and 1080p 120-frame E2E P95 benchmark`() {
        val host = testHost()
        // Warm process-wide shared libraries (libmpv + Skiko + 1080p VideoToolbox decoder pool) once before measuring steady-state RSS delta
        LibMpvVideoPlayer(host, audioOutputDriver = "null").also { warm ->
            warm.load(mp41080p.toUri().toASCIIString(), autoPlay = true)
            waitFor(3_000) { warm.currentFrame.value != null }
            warm.stop()
            warm.release()
        }
        System.gc()
        Thread.sleep(150L)
        val rssBeforeKb = currentProcessRssKb()
        val timingsNanos = Collections.synchronizedList(mutableListOf<Long>())
        // A 30 ms poll can miss a single stale frame immediately after a size change.
        // Sample the first published pixel on the render thread, before either buffer is reused.
        val first720 = AtomicInteger(0)
        val first1080 = AtomicInteger(0)
        lateinit var videoPlayer: LibMpvVideoPlayer
        videoPlayer = LibMpvVideoPlayer(
            host = host,
            audioOutputDriver = "null",
            onFrameTimingNanos = { ns ->
                val frame = videoPlayer.currentFrame.value
                if (frame?.width == 1280 && first720.get() == 0) {
                    first720.set(frame.bitmap.asSkiaBitmap().getColor(640, 360))
                }
                if (frame?.width == 1920 && frame.height == 1080) {
                    if (first1080.get() == 0) first1080.set(frame.bitmap.asSkiaBitmap().getColor(960, 540))
                    timingsNanos += ns
                }
            },
        )
        try {
            // 1. 854x480 unaligned stride (854*4 = 3416 % 64 != 0) vertical alignment & zero RB inversion
            videoPlayer.load(mp4Bars854.toUri().toASCIIString(), autoPlay = true)
            assertTrue("854x480 color bars frame not rendered", waitFor(6_000) {
                val f = videoPlayer.currentFrame.value
                f != null && f.width == 854 && f.height == 480
            })
            val barBmp = videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap()
            val sampleYs = listOf(60, 240, 420)
            for (y in sampleYs) {
                val redPx = barBmp.getColor(120, y)
                val greenPx = barBmp.getColor(427, y)
                val bluePx = barBmp.getColor(730, y)
                val rRed = (redPx ushr 16) and 0xFF
                val bRed = redPx and 0xFF
                val gGreen = (greenPx ushr 8) and 0xFF
                val rBlue = (bluePx ushr 16) and 0xFF
                val bBlue = bluePx and 0xFF
                assertTrue("Row $y left bar must be RED (no RB inversion): r=$rRed b=$bRed", rRed > 160 && bRed < 80)
                assertTrue("Row $y mid bar must be GREEN: g=$gGreen", gGreen > 160)
                assertTrue("Row $y right bar must be BLUE (no RB inversion): r=$rBlue b=$bBlue", bBlue > 160 && rBlue < 80)
            }

            // 2. 720p -> 1080p actual live resolution switch on same LibMpvVideoPlayer instance
            videoPlayer.load(mp4720p.toUri().toASCIIString(), autoPlay = true)
            assertTrue("720p frame not rendered", waitFor(6_000) {
                val f = videoPlayer.currentFrame.value
                f != null && f.width == 1280 && f.height == 720
            })
            assertTrue(videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap().getColor(640, 360) != 0)
            val blue720 = videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap().getColor(640, 360)
            assertTrue("720p solid blue must keep its blue channel", blue720 and 0xff > 170)
            assertTrue("720p solid blue must not become red", (blue720 ushr 16) and 0xff < 80)

            // 3. Switch live to 1080p 120-frame stream & measure end-to-end render + buffer swap + Skia wrap latency
            timingsNanos.clear()
            videoPlayer.load(mp41080p.toUri().toASCIIString(), autoPlay = true)
            assertTrue("1080p frame did not switch to 1920x1080", waitFor(6_000) {
                val f = videoPlayer.currentFrame.value
                f != null && f.width == 1920 && f.height == 1080
            })
            assertTrue(videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap().getColor(960, 540) != 0)
            // The moving bar occupies at most one of these columns. The rest of the
            // synthetic gradient has a constant red channel of 180, regardless of PTS.
            val gradient = videoPlayer.currentFrame.value!!.bitmap.asSkiaBitmap()
            val reds = (0 until 8).map { column -> (gradient.getColor(120 + 240 * column, 540) ushr 16) and 0xff }
            assertTrue("1080p gradient colors lost during conversion: $reds", reds.count { it in 150..210 } >= 6)
            assertTrue("first 720p frame still contains the color bars", first720.get() and 0xff > 170)
            assertTrue("first 720p frame has the wrong red channel", (first720.get() ushr 16) and 0xff < 80)

            // Wait up to 8 seconds to collect 1080p frames (up to 120 frames at 30fps = ~4s)
            waitFor(8_000) { timingsNanos.size >= 110 }
            assertTrue("first 1080p frame still contains the 720p image", (first1080.get() ushr 16) and 0xff >= 150)
            val snapshot = synchronized(timingsNanos) { timingsNanos.toList() }.sorted()
            assertTrue("Expected >= 60 1080p rendered frames for benchmark, got ${snapshot.size}", snapshot.size >= 60)
            val p50Ms = snapshot[snapshot.size / 2] / 1_000_000.0
            val p95Ms = snapshot[(snapshot.size * 95 / 100).coerceAtMost(snapshot.lastIndex)] / 1_000_000.0
            val maxMs = snapshot.last() / 1_000_000.0
            println("BENCH_1080P_SW_BGR0 frames=${snapshot.size} p50_ms=${"%.3f".format(p50Ms)} p95_ms=${"%.3f".format(p95Ms)} max_ms=${"%.3f".format(maxMs)}")
            assertTrue("Expected 1080p SW bgr0 E2E P95 < 16.6ms, actual=${"%.3f".format(p95Ms)}ms", p95Ms < 16.6)
        } finally {
            videoPlayer.stop()
            videoPlayer.release()
        }

        assertEquals(0, LibMpvLoader.activeMpvInstances.get())
        assertEquals(0, LibMpvLoader.activeRenderContexts.get())
        assertEquals(0, LibMpvLoader.activeOffHeapBuffers.get())

        System.gc()
        Thread.sleep(150L)
        val rssAfterKb = currentProcessRssKb()
        val rssDeltaMb = (rssAfterKb - rssBeforeKb) / 1024.0
        println("BENCH_RSS_DELTA_MB=${"%.2f".format(rssDeltaMb)} before_kb=$rssBeforeKb after_kb=$rssAfterKb")
        assertTrue("Expected RSS delta < 32 MB after release, actual=${"%.2f".format(rssDeltaMb)} MB", rssDeltaMb < 32.0)
    }

    @Test
    fun `V-3b desktop-macos and desktop-shared main sources contain zero hardcoded test streams`() {
        val forbiddenHosts = listOf(
            "test-streams.mux.dev",
            "commondatastorage.googleapis.com",
            "BigBuckBunny",
            "samplelib.com",
            "soundhelix.com",
        )
        val roots = listOf(
            Paths.get("src/main").toAbsolutePath().normalize(),
            Paths.get("../desktop-shared/src/main").toAbsolutePath().normalize(),
        )
        val hits = mutableListOf<String>()
        for (root in roots) {
            Files.walk(root).use { s ->
                s.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.forEach { f ->
                    val txt = Files.readString(f)
                    for (needle in forbiddenHosts) {
                        if (txt.contains(needle, ignoreCase = true)) {
                            hits += "${f.fileName}: $needle"
                        }
                    }
                }
            }
        }
        assertTrue("Hardcoded test streams found in production code: $hits", hits.isEmpty())
    }

    private fun waitFor(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(30L)
        }
        return predicate()
    }

    private fun currentProcessRssKb(): Long = runCatching {
        val pid = ProcessHandle.current().pid()
        val proc = ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        proc.waitFor(3, TimeUnit.SECONDS)
        out.toLongOrNull() ?: 0L
    }.getOrDefault(0L)
}
