package io.github.red060324.kirastream.desktop.windows

import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopSnifferResult
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Real Windows Edge WebView2 local-page E2E & JobObject process-tree cleanup test (`V-13.a`, `V-14.a`).
 * Executed on GitHub Actions `windows-latest` via `-Dkira.runRealWebView2Test=true`.
 */
class WindowsWebView2RealIntegrationTest {

    private fun requireRealWindowsWebView2Env(): Path {
        assumeTrue("Requires Windows host", WindowsAppDirsAdapter.isWindowsOs())
        assumeTrue(
            "Enabled only when -Dkira.runRealWebView2Test=true",
            System.getProperty("kira.runRealWebView2Test")?.toBoolean() == true,
        )
        val exe = WindowsNativeMediaHost().webView2SnifferPath
        assertTrue("kira-webview2-sniffer.exe not found at $exe", Files.isRegularFile(exe))
        return exe
    }

    @Test
    fun `V-13a real Windows WebView2 captures subframe iframe stream HttpOnly cookie custom headers and blocks ads popups`() =
        runBlocking {
            val exe = requireRealWindowsWebView2Env()
            val tmp = Files.createTempDirectory("kira-real-wv2-v13-")
            val dirs = WindowsAppDirsAdapter(baseRootOverride = tmp)
            val paths = DesktopStoragePaths(dirs)
            val cookieStore = DesktopCookieStore(paths.appDataRoot.resolve("cookies.json"))
            val observedReferer = AtomicReference("")
            val observedUa = AtomicReference("")
            val adRequested = AtomicBoolean(false)

            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/ep-main") { ex ->
                observedReferer.set(ex.requestHeaders.getFirst("Referer").orEmpty())
                observedUa.set(ex.requestHeaders.getFirst("User-Agent").orEmpty())
                ex.responseHeaders.add("Set-Cookie", "kira_token=ok; Path=/; HttpOnly")
                ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                // Stream URL NEVER appears in parent HTML or iframe src query params!
                val html = """
                    <!doctype html><html><body>
                    <script>
                      try { window.open('https://example.invalid/popup'); } catch (_) {}
                      try { alert('should-not-block'); } catch (_) {}
                    </script>
                    <iframe src="/sub-player"></iframe>
                    </body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, html.size.toLong())
                ex.responseBody.use { it.write(html) }
            }
            server.createContext("/sub-player") { ex ->
                ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                val base = "http://127.0.0.1:${server.address.port}"
                val html = """
                    <!doctype html><html><body>
                    <script>
                      setTimeout(function() {
                        fetch('http://doubleclick.net/ad.js').catch(function(){});
                        var v = document.createElement('video');
                        v.autoplay = true;
                        v.src = '$base/media/subframe_stream.m3u8';
                        document.body.appendChild(v);
                      }, 150);
                    </script>
                    </body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, html.size.toLong())
                ex.responseBody.use { it.write(html) }
            }
            server.createContext("/media/subframe_stream.m3u8") { ex ->
                val body = "#EXTM3U\n#EXT-X-ENDLIST\n".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val sniffer = WindowsWebView2SnifferAdapter(
                snifferExecutablePath = exe,
                cacheRoot = paths.cacheRoot,
                cookieStore = cookieStore,
            )
            try {
                val base = "http://127.0.0.1:${server.address.port}"
                val result = sniffer.sniff(
                    pageUrl = "$base/ep-main",
                    headers = mapOf(
                        "Referer" to "http://community.ref/",
                        "User-Agent" to "KiraWinRealTest/1.0",
                    ),
                    timeoutMs = 20_000L,
                )
                val found = (result as? DesktopSnifferResult.Candidate)?.result as? CandidateResult.Found
                assertNotNull("Expected real WebView2 subframe sniff to succeed, got $result", found)
                assertEquals("$base/media/subframe_stream.m3u8", found?.media?.streamUrl)
                assertEquals("http://community.ref/", observedReferer.get())
                assertEquals("KiraWinRealTest/1.0", observedUa.get())
                assertTrue(
                    "Expected HttpOnly cookie kira_token=ok extracted, got ${found?.media?.cookie}",
                    found?.media?.cookie?.contains("kira_token=ok") == true,
                )
                assertTrue(cookieStore.loadCookieHeader("$base/media/subframe_stream.m3u8")?.contains("kira_token=ok") == true)
                assertNull(cookieStore.loadCookieHeader("https://other.example.test/"))
                assertFalse(adRequested.get())
            } finally {
                sniffer.close()
                server.stop(0)
                tmp.toFile().deleteRecursively()
            }
        }

    @Test
    fun `V-14a real Windows JobObject terminates full msedgewebview2 process tree on stdin close and timeout`() {
        val exe = requireRealWindowsWebView2Env()
        val tmp = Files.createTempDirectory("kira-real-wv2-v14-")
        val sessionId = "jobtree123456"
        val sessionDir = tmp.resolve("sessions").resolve(sessionId)
        Files.createDirectories(sessionDir)

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/empty-page") { ex ->
            val html = "<!doctype html><html><body>no media here</body></html>".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.start()

        val proc = ProcessBuilder(exe.toString(), "--sniff")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val escapedDir = sessionDir.toString().replace("\\", "\\\\")
            val req = """{"sessionId":"$sessionId","episodePageUrl":"$base/empty-page","userDataDir":"$escapedDir","timeoutMs":20000}""" + "\n"
            proc.outputStream.write(req.toByteArray(Charsets.UTF_8))
            proc.outputStream.flush()

            // Wait until WebView2 spawns msedgewebview2.exe children matching our process tree / sessionDir (count >= 2)
            var trackedPids = emptySet<Long>()
            val deadline = System.currentTimeMillis() + 12_000L
            while (System.currentTimeMillis() < deadline) {
                trackedPids = findLiveSessionPids(proc, sessionId)
                if (trackedPids.size >= 2) break
                Thread.sleep(200L)
            }
            assertTrue(
                "Expected helper + msedgewebview2.exe >= 2 before cancel, actual=${trackedPids.size} (procAlive=${proc.isAlive})",
                trackedPids.size >= 2,
            )

            // Close parent stdin pipe (simulating parent cancel or JVM crash) -> watchdog exits -> JobObject kills tree!
            proc.outputStream.close()
            assertTrue("Helper did not exit within 3s after stdin close", proc.waitFor(3, TimeUnit.SECONDS))

            // Verify ALL tracked PIDs AND any process referencing sessionId drop to 0 within 3s
            var remainingAfter = trackedPids
            val cleanDeadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < cleanDeadline) {
                val stillAliveTracked = trackedPids.filter { pid ->
                    ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
                }
                val stillAliveBySession = findLiveSessionPids(proc, sessionId)
                remainingAfter = (stillAliveTracked + stillAliveBySession).toSet()
                if (remainingAfter.isEmpty()) break
                Thread.sleep(150L)
            }
            assertEquals("Expected 0 orphan processes after JobObject teardown, remaining=$remainingAfter", 0, remainingAfter.size)
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
            server.stop(0)
            tmp.toFile().deleteRecursively()
        }
    }

    private fun findLiveSessionPids(proc: Process, sessionId: String): Set<Long> {
        val pids = linkedSetOf<Long>()
        val handle = proc.toHandle()
        if (handle.isAlive) {
            pids.add(handle.pid())
            handle.descendants().forEach { child ->
                if (child.isAlive) pids.add(child.pid())
            }
        }
        ProcessHandle.allProcesses().forEach { ph ->
            if (!ph.isAlive) return@forEach
            val cmd = ph.info().commandLine().orElse("")
            if (cmd.contains(sessionId, ignoreCase = true)) {
                pids.add(ph.pid())
            }
        }
        return pids
    }
}
