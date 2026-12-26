package io.github.red060324.kirastream.desktop.windows

import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.desktop.shared.playback.DesktopAnimePlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopSnifferResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WindowsWebView2SnifferTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun allowPortValidator(port: Int): UpstreamAddressValidator = object : UpstreamAddressValidator {
        override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getLoopbackAddress())
        override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) = Unit
        override fun validateUrl(url: HttpUrl, proxyPort: Int) {
            if (url.port != port) throw IllegalArgumentException("Disallowed port ${url.port}")
        }
    }

    @Test
    fun `V-13a POST Blob m3u8 rewritten via M3u8LocalRewriter served through real DesktopLocalMediaProxy with headers and same-origin cookies`() =
        runBlocking {
            val tmp = Files.createTempDirectory("kira-wv2-v13-")
            val dirs = WindowsAppDirsAdapter(baseRootOverride = tmp)
            val paths = DesktopStoragePaths(dirs).apply { ensureDomainDirectories(AnimeDomainId) }
            val cookieStore = DesktopCookieStore(paths.appDataRoot.resolve("cookies.json"))
            val segPayload = ByteArray(4096) { i -> ((i * 13) and 0xFF).toByte() }
            val observedSegHeaders = CopyOnWriteArrayList<Map<String, String>>()

            val upstream = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            upstream.createContext("/seg1.ts") { ex ->
                val ref = ex.requestHeaders.getFirst("Referer").orEmpty()
                val ua = ex.requestHeaders.getFirst("User-Agent").orEmpty()
                val ck = ex.requestHeaders.getFirst("Cookie").orEmpty()
                observedSegHeaders += mapOf("Referer" to ref, "User-Agent" to ua, "Cookie" to ck)
                if (ref != "https://anime.ref/" || ua != "KiraWinUA/1.0" || !ck.contains("kira_token=ok")) {
                    ex.sendResponseHeaders(403, -1)
                    ex.close()
                    return@createContext
                }
                ex.responseHeaders.add("Content-Type", "video/mp2t")
                ex.sendResponseHeaders(200, segPayload.size.toLong())
                ex.responseBody.use { it.write(segPayload) }
            }
            upstream.start()

            val base = "http://127.0.0.1:${upstream.address.port}"
            val receivedRequests = CopyOnWriteArrayList<WebView2SniffRequestPayload>()
            val runner = object : WebView2ProcessRunner {
                override fun start(executablePath: Path, args: List<String>): ManagedWebView2Process {
                    val stdinCapture = ByteArrayOutputStream()
                    val stdoutPipeIn = PipedInputStream(64 * 1024)
                    val stdoutPipeOut = PipedOutputStream(stdoutPipeIn)
                    return object : ManagedWebView2Process {
                        override val stdin: OutputStream = object : OutputStream() {
                            override fun write(b: Int) {
                                stdinCapture.write(b)
                                if (b == '\n'.code) respond()
                            }
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                stdinCapture.write(b, off, len)
                                if (String(b, off, len, Charsets.UTF_8).contains('\n')) respond()
                            }
                            private fun respond() {
                                val req = json.decodeFromString<WebView2SniffRequestPayload>(
                                    stdinCapture.toString(Charsets.UTF_8).trim(),
                                )
                                receivedRequests += req
                                val resp = WebView2SniffResponsePayload(
                                    sessionId = req.sessionId,
                                    status = "found",
                                    streamUrl = "blob:$base/player",
                                    method = "POST",
                                    m3u8Body = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\nseg1.ts\n#EXT-X-ENDLIST\n",
                                    isHls = true,
                                    cookieHeader = "kira_token=ok",
                                    cookieTargetUrl = "$base/ep1",
                                )
                                stdoutPipeOut.write((json.encodeToString(resp) + "\n").toByteArray(Charsets.UTF_8))
                                stdoutPipeOut.flush()
                                stdoutPipeOut.close()
                            }
                        }
                        override val stdout: InputStream = stdoutPipeIn
                        override val stderr: InputStream? = null
                        override fun isAlive(): Boolean = false
                        override fun waitForExit(timeoutMs: Long): Boolean = true
                        override fun exitCode(): Int = 0
                        override fun destroyTreeForcibly() {
                            runCatching { stdoutPipeOut.close() }
                        }
                    }
                }
            }

            val sniffer = WindowsWebView2SnifferAdapter(
                snifferExecutablePath = tmp.resolve("kira-webview2-sniffer.exe"),
                cacheRoot = paths.cacheRoot,
                cookieStore = cookieStore,
                processRunner = runner,
            )
            val streamCache = DomainStreamCache(paths)
            val proxy = DesktopLocalMediaProxy(
                streamCache = streamCache,
                allowedLocalRoots = listOf(paths.offlineRoot, paths.cacheRoot),
                addressValidator = allowPortValidator(upstream.address.port),
            )
            val focus = InMemoryMediaFocusCoordinator()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val loadedUrls = CopyOnWriteArrayList<String>()
            val fakeVideo = object : DesktopVideoPlayerPort {
                override val state = MutableStateFlow(DesktopPlayerSnapshot())
                override val currentFrame: StateFlow<DesktopVideoFrame?> = MutableStateFlow(null)
                override fun load(url: String, autoPlay: Boolean) {
                    loadedUrls += url
                    state.value = state.value.copy(state = DesktopPlaybackState.PLAYING)
                }
                override fun play() = Unit
                override fun pause() = Unit
                override fun seekTo(positionMs: Long) = Unit
                override fun setVolume(volume: Float) = Unit
                override fun setPlaybackRate(rate: Float) = Unit
                override fun stop() = Unit
                override fun release() = Unit
            }
            val controller = DesktopAnimePlaybackController(
                videoPlayer = fakeVideo,
                proxy = proxy,
                ruleEngine = KazumiRuleEngine(cookieStore = cookieStore),
                webViewSniffer = sniffer,
                focusCoordinator = focus,
                mediaSession = null,
                scope = scope,
                cookieStore = cookieStore,
            )
            try {
                // Inject CRLF in Referer to verify sanitization
                val rule = KazumiRule(
                    name = "WvCommunity",
                    baseURL = base,
                    useWebview = true,
                    referer = "https://anime.ref/\r\nX-Injected: evil",
                    userAgent = "KiraWinUA/1.0\r\n",
                )
                controller.playWithRule("Anime", "EP1", rule, "$base/ep1")
                repeat(60) {
                    if (loadedUrls.isNotEmpty()) return@repeat
                    delay(50L)
                }
                assertEquals("Expected sniffed POST/Blob .m3u8 to load through proxy", 1, loadedUrls.size)
                assertTrue("Exclusive focus must be claimed on sniffed playback", focus.isExclusiveForegroundActive.value)

                // Verify CRLF stripped from Referer/UA passed to helper
                assertEquals(1, receivedRequests.size)
                assertFalse(receivedRequests[0].referer.contains("\r"))
                assertFalse(receivedRequests[0].referer.contains("\n"))
                assertEquals("KiraWinUA/1.0", receivedRequests[0].userAgent)

                // Verify same-origin cookie persisted AND zero cross-origin leakage
                assertEquals("kira_token=ok", cookieStore.loadCookieHeader("$base/seg1.ts"))
                assertNull(cookieStore.loadCookieHeader("https://unrelated.example.test/seg1.ts"))

                // Fetch rewritten local .m3u8 from REAL DesktopLocalMediaProxy and follow derived segment URL!
                val proxyM3u8Url = loadedUrls.first()
                val conn = URL(proxyM3u8Url).openConnection() as HttpURLConnection
                assertEquals(200, conn.responseCode)
                val rewrittenPlaylist = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                conn.disconnect()

                val segmentProxyUrl = rewrittenPlaylist.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("http://127.0.0.1:${proxy.port}/stream/") }
                assertNotNull("Expected local .m3u8 segment rewritten to proxy URL:\n$rewrittenPlaylist", segmentProxyUrl)

                val segConn = URL(segmentProxyUrl).openConnection() as HttpURLConnection
                assertEquals("Segment fetch via proxy must succeed with injected headers (no 403)", 200, segConn.responseCode)
                val downloadedSeg = segConn.inputStream.readBytes()
                segConn.disconnect()
                assertTrue(downloadedSeg.contentEquals(segPayload))
                assertEquals(1, observedSegHeaders.size)

                // Session directory under <cacheRoot>/webview2/sessions/ must be cleaned after session exits
                val sessionDir = Paths.get(receivedRequests[0].userDataDir)
                assertTrue(sessionDir.startsWith(sniffer.sessionsRoot))
                assertFalse("Session dir must be cleaned after completion", Files.exists(sessionDir))
            } finally {
                controller.exitPlayback()
                scope.cancel()
                proxy.close()
                sniffer.close()
                upstream.stop(0)
                tmp.toFile().deleteRecursively()
            }
        }

    @Test
    fun `V-14a rapid episode switch preempts slow session under 2s discards stale sessionId and sweeps crash dirs`() =
        runBlocking {
            val tmp = Files.createTempDirectory("kira-wv2-v14-")
            val dirs = WindowsAppDirsAdapter(baseRootOverride = tmp)
            val paths = DesktopStoragePaths(dirs)
            val staleCrashDir = paths.cacheRoot.resolve("webview2/sessions/stale-crash")
            Files.createDirectories(staleCrashDir)
            Files.writeString(staleCrashDir.resolve("Lockfile"), "stale")

            val firstStarted = CountDownLatch(1)
            val firstDestroyed = AtomicBoolean(false)
            val callIndex = AtomicInteger(0)

            val runner = object : WebView2ProcessRunner {
                override fun start(executablePath: Path, args: List<String>): ManagedWebView2Process {
                    val idx = callIndex.incrementAndGet()
                    val stdinCapture = ByteArrayOutputStream()
                    val stdoutPipeIn = PipedInputStream(16 * 1024)
                    val stdoutPipeOut = PipedOutputStream(stdoutPipeIn)
                    return object : ManagedWebView2Process {
                        override val stdin: OutputStream = object : OutputStream() {
                            override fun write(b: Int) {
                                stdinCapture.write(b)
                                if (b == '\n'.code) onLine()
                            }
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                stdinCapture.write(b, off, len)
                                if (String(b, off, len, Charsets.UTF_8).contains('\n')) onLine()
                            }
                            private fun onLine() {
                                val req = json.decodeFromString<WebView2SniffRequestPayload>(
                                    stdinCapture.toString(Charsets.UTF_8).trim(),
                                )
                                if (idx == 1) {
                                    firstStarted.countDown()
                                    // Slow episode 1 (would block 10s if not preemptively killed!)
                                } else {
                                    val resp = WebView2SniffResponsePayload(
                                        sessionId = req.sessionId,
                                        status = "found",
                                        streamUrl = "https://cdn.example.test/ep2.m3u8",
                                        isHls = true,
                                    )
                                    stdoutPipeOut.write((json.encodeToString(resp) + "\n").toByteArray(Charsets.UTF_8))
                                    stdoutPipeOut.flush()
                                    stdoutPipeOut.close()
                                }
                            }
                        }
                        override val stdout: InputStream = stdoutPipeIn
                        override val stderr: InputStream? = null
                        override fun isAlive(): Boolean = idx == 1 && !firstDestroyed.get()
                        override fun waitForExit(timeoutMs: Long): Boolean = true
                        override fun exitCode(): Int = if (idx == 1) 1 else 0
                        override fun destroyTreeForcibly() {
                            if (idx == 1) firstDestroyed.set(true)
                            runCatching { stdoutPipeOut.close() }
                        }
                    }
                }
            }

            val sniffer = WindowsWebView2SnifferAdapter(
                snifferExecutablePath = tmp.resolve("kira-webview2-sniffer.exe"),
                cacheRoot = paths.cacheRoot,
                processRunner = runner,
            )
            try {
                // Startup sweep must remove pre-existing stale crash directory
                assertFalse("Stale crash dir must be swept on init", Files.exists(staleCrashDir))

                val job1 = async(Dispatchers.IO) {
                    sniffer.sniff("https://site.example.test/ep1", timeoutMs = 10_000L)
                }
                assertTrue("Episode 1 did not start", firstStarted.await(3, TimeUnit.SECONDS))

                val t0 = System.nanoTime()
                val res2 = sniffer.sniff("https://site.example.test/ep2", timeoutMs = 10_000L)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                val res1 = job1.await()

                assertTrue("Episode 1 process must be preemptively terminated", firstDestroyed.get())
                assertTrue("Episode 2 must complete in < 2000ms (no 10s head-of-line blocking), actual=${elapsedMs}ms", elapsedMs < 2_000L)
                val found2 = (res2 as? DesktopSnifferResult.Candidate)?.result as? CandidateResult.Found
                assertNotNull("Expected Episode 2 to succeed, got $res2", found2)
                assertEquals("https://cdn.example.test/ep2.m3u8", found2?.media?.streamUrl)
                assertTrue("Episode 1 must NOT return Found", (res1 as? DesktopSnifferResult.Candidate)?.result !is CandidateResult.Found)
            } finally {
                sniffer.close()
                tmp.toFile().deleteRecursively()
            }
        }

    @Test
    fun `V-15a RuntimeMissing live retry IOException stderr 128KB anti-deadlock and illegal URI rejection`() =
        runBlocking {
            val tmp = Files.createTempDirectory("kira-wv2-v15-")
            val dirs = WindowsAppDirsAdapter(baseRootOverride = tmp)
            val paths = DesktopStoragePaths(dirs)
            val mode = AtomicInteger(0)

            val runner = object : WebView2ProcessRunner {
                override fun start(executablePath: Path, args: List<String>): ManagedWebView2Process {
                    when (mode.get()) {
                        0 -> return singleResponseProc { req ->
                            json.encodeToString(
                                WebView2SniffResponsePayload(sessionId = req.sessionId, status = "runtime_missing"),
                            )
                        }
                        1 -> return singleResponseProc(stderrBurstBytes = 140 * 1024) { req ->
                            json.encodeToString(
                                WebView2SniffResponsePayload(
                                    sessionId = req.sessionId,
                                    status = "found",
                                    streamUrl = "https://cdn.example.test/recovered.m3u8",
                                    isHls = true,
                                ),
                            )
                        }
                        2 -> throw IOException("AV quarantined kira-webview2-sniffer.exe")
                        3 -> return singleResponseProc { _ -> "{truncated json..." }
                        4 -> return singleResponseProc { req ->
                            json.encodeToString(
                                WebView2SniffResponsePayload(
                                    sessionId = req.sessionId,
                                    status = "found",
                                    streamUrl = "file:///C:/Windows/win.ini",
                                ),
                            )
                        }
                        5 -> return singleResponseProc { req ->
                            json.encodeToString(
                                WebView2SniffResponsePayload(
                                    sessionId = req.sessionId,
                                    status = "found",
                                    streamUrl = "blob:https://site.example.test/empty",
                                    m3u8Body = "not-an-m3u8",
                                ),
                            )
                        }
                        else -> return singleResponseProc { req ->
                            json.encodeToString(
                                WebView2SniffResponsePayload(
                                    sessionId = req.sessionId,
                                    status = "found",
                                    streamUrl = "https://cdn.example.test/huge.m3u8",
                                    m3u8Body = "#EXTM3U\n" + "A".repeat(WindowsWebView2SnifferAdapter.MAX_M3U8_BODY_BYTES + 128),
                                ),
                            )
                        }
                    }
                }
            }

            val sniffer = WindowsWebView2SnifferAdapter(
                snifferExecutablePath = tmp.resolve("kira-webview2-sniffer.exe"),
                cacheRoot = paths.cacheRoot,
                processRunner = runner,
            )
            try {
                // 1. RuntimeMissing -> official download URL, NOT cached; switching to mode 1 immediately recovers on retry!
                mode.set(0)
                val rMissing = sniffer.sniff("https://site.example.test/ep1")
                assertTrue("Expected RuntimeMissing, got $rMissing", rMissing is DesktopSnifferResult.RuntimeMissing)
                assertEquals(
                    WindowsWebView2SnifferAdapter.EVERGREEN_DOWNLOAD_URL,
                    (rMissing as DesktopSnifferResult.RuntimeMissing).downloadUrl,
                )

                // 2. Live retry after runtime installed + 140KB stderr burst anti-deadlock check!
                mode.set(1)
                val rRecovered = sniffer.sniff("https://site.example.test/ep1")
                val found = (rRecovered as? DesktopSnifferResult.Candidate)?.result as? CandidateResult.Found
                assertNotNull("Retry after runtime install must recover without restart, got $rRecovered", found)
                assertEquals("https://cdn.example.test/recovered.m3u8", found?.media?.streamUrl)

                // 3. Missing/quarantined executable IOException -> HelperFailure (zero crash)
                mode.set(2)
                assertTrue(sniffer.sniff("https://site.example.test/ep1") is DesktopSnifferResult.HelperFailure)

                // 4. Truncated JSON -> HelperFailure (zero crash)
                mode.set(3)
                assertTrue(sniffer.sniff("https://site.example.test/ep1") is DesktopSnifferResult.HelperFailure)

                // 5. Illegal file:// URI ignored (not delivered to player)
                mode.set(4)
                val rFile = sniffer.sniff("https://site.example.test/ep1")
                assertTrue((rFile as? DesktopSnifferResult.Candidate)?.result is CandidateResult.Missing)

                // 6. Empty/non-#EXTM3U blob: URI ignored
                mode.set(5)
                val rBlob = sniffer.sniff("https://site.example.test/ep1")
                assertTrue((rBlob as? DesktopSnifferResult.Candidate)?.result is CandidateResult.Missing)

                // 7. Oversized > 2 MB m3u8Body rejected
                mode.set(6)
                assertTrue(sniffer.sniff("https://site.example.test/ep1") is DesktopSnifferResult.HelperFailure)

                // 8. Illegal target URL (file://) rejected before spawning helper
                val rBadTarget = sniffer.sniff("file:///C:/Windows/win.ini")
                assertTrue((rBadTarget as? DesktopSnifferResult.Candidate)?.result is CandidateResult.PageFailure)
            } finally {
                sniffer.close()
                tmp.toFile().deleteRecursively()
            }
        }

    private fun singleResponseProc(
        stderrBurstBytes: Int = 0,
        responseBuilder: (WebView2SniffRequestPayload) -> String,
    ): ManagedWebView2Process {
        val stdinBuf = ByteArrayOutputStream()
        val stdoutIn = PipedInputStream(3 * 1024 * 1024)
        val stdoutOut = PipedOutputStream(stdoutIn)
        val stderrIn = if (stderrBurstBytes > 0) PipedInputStream(4096) else null
        val stderrOut = if (stderrIn != null) PipedOutputStream(stderrIn) else null

        return object : ManagedWebView2Process {
            override val stdin: OutputStream = object : OutputStream() {
                override fun write(b: Int) {
                    stdinBuf.write(b)
                    if (b == '\n'.code) trigger()
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    stdinBuf.write(b, off, len)
                    if (String(b, off, len, Charsets.UTF_8).contains('\n')) trigger()
                }
                private fun trigger() {
                    val req = json.decodeFromString<WebView2SniffRequestPayload>(stdinBuf.toString(Charsets.UTF_8).trim())
                    Thread {
                        try {
                            if (stderrOut != null && stderrBurstBytes > 0) {
                                val chunk = ByteArray(4096) { 'E'.code.toByte() }
                                var remaining = stderrBurstBytes
                                while (remaining > 0) {
                                    val n = minOf(chunk.size, remaining)
                                    stderrOut.write(chunk, 0, n)
                                    remaining -= n
                                }
                                stderrOut.flush()
                                stderrOut.close()
                            }
                            val line = responseBuilder(req) + "\n"
                            stdoutOut.write(line.toByteArray(Charsets.UTF_8))
                            stdoutOut.flush()
                            stdoutOut.close()
                        } catch (_: Throwable) {
                            runCatching { stdoutOut.close() }
                            runCatching { stderrOut?.close() }
                        }
                    }.start()
                }
            }
            override val stdout: InputStream = stdoutIn
            override val stderr: InputStream? = stderrIn
            override fun isAlive(): Boolean = false
            override fun waitForExit(timeoutMs: Long): Boolean = true
            override fun exitCode(): Int = 0
            override fun destroyTreeForcibly() {
                runCatching { stdoutOut.close() }
                runCatching { stderrOut?.close() }
            }
        }
    }
}
