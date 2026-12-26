package io.github.red060324.kirastream.desktop.windows

import androidx.compose.ui.input.key.Key
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState
import io.github.red060324.kirastream.desktop.shared.ui.DesktopTab
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Helper entry point spawned via `ProcessBuilder` in [WindowsAdaptersAndSingleInstanceTest]
 * to verify real cross-process OS `FileChannel.tryLock()`, authenticated loopback wake-up,
 * and self-healing lock recovery after `destroyForcibly()`.
 */
object SingleInstanceTestChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val lockFile = Paths.get(args[0])
        val wakeFile = Paths.get(args[1])
        val guard = WindowsSingleInstanceGuard(lockFile, wakeFile)
        val acquired = guard.tryAcquire(onWakeUp = {
            println("CHILD_WOKE_UP")
            System.out.flush()
        })
        if (!acquired) {
            println("CHILD_LOCK_BUSY")
            System.out.flush()
            return
        }
        println("CHILD_LOCK_ACQUIRED")
        System.out.flush()
        // Keep process alive until parent sends line or forcibly kills it
        BufferedReader(InputStreamReader(System.`in`)).readLine()
        guard.release()
    }
}

class WindowsAdaptersAndSingleInstanceTest {

    @Test
    fun `V-8a WindowsAppDirsAdapter uses KnownFolders or LOCALAPPDATA never roaming APPDATA`() {
        val tmp = Files.createTempDirectory("kira-win-paths-")
        try {
            val localDir = tmp.resolve("LocalAppData").toString()
            val roamingDir = tmp.resolve("RoamingAppData").toString()

            val fromKnownFolder = WindowsAppDirsAdapter(
                isWindowsHost = true,
                knownFolderResolver = { localDir },
                envLookup = { if (it == "APPDATA") roamingDir else null },
            )
            assertEquals(Paths.get(localDir, "KiraStream", "data").normalize(), fromKnownFolder.appDataRoot)
            assertEquals(Paths.get(localDir, "KiraStream", "cache").normalize(), fromKnownFolder.cacheRoot)
            assertFalse(fromKnownFolder.appDataRoot.toString().contains("RoamingAppData"))

            val fromEnvFallback = WindowsAppDirsAdapter(
                isWindowsHost = true,
                knownFolderResolver = { null },
                envLookup = {
                    when (it) {
                        "LOCALAPPDATA" -> localDir
                        "APPDATA" -> roamingDir
                        else -> null
                    }
                },
            )
            assertEquals(Paths.get(localDir, "KiraStream", "data").normalize(), fromEnvFallback.appDataRoot)
            assertFalse(fromEnvFallback.appDataRoot.startsWith(fromEnvFallback.cacheRoot))
            assertFalse(fromEnvFallback.cacheRoot.startsWith(fromEnvFallback.appDataRoot))
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-8a cross-process OS single-instance lock authenticated wake-up rogue rejection and forcible-kill self-heal`() {
        val tmp = Files.createTempDirectory("kira-win-lock-")
        val lockFile = tmp.resolve("app.lock")
        val wakeFile = tmp.resolve("app.lock.wake")
        val javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        val classpath = System.getProperty("java.class.path")

        val child = ProcessBuilder(
            javaBin,
            "-cp",
            classpath,
            SingleInstanceTestChild::class.java.name,
            lockFile.toString(),
            wakeFile.toString(),
        ).redirectErrorStream(true).start()

        try {
            val reader = BufferedReader(InputStreamReader(child.inputStream, Charsets.UTF_8))
            val firstLine = reader.readLine()
            assertEquals("CHILD_LOCK_ACQUIRED", firstLine)
            assertTrue("Expected app.lock.wake file to be written", Files.isRegularFile(wakeFile))

            // 1. Rogue unauthenticated wake probe must be DENIED
            val wakeRaw = Files.readString(wakeFile, Charsets.UTF_8).trim()
            val wakePort = wakeRaw.substringBefore(':').toInt()
            Socket(InetAddress.getLoopbackAddress(), wakePort).use { sock ->
                sock.soTimeout = 2_000
                val w = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                w.write("WAKE wrong-token-0000\n")
                w.flush()
                val reply = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()
                assertEquals("DENIED", reply)
            }

            // 2. Second instance fails OS tryLock() and triggers authenticated wake-up in primary child
            val second = WindowsSingleInstanceGuard(lockFile, wakeFile)
            assertFalse("Second instance must NOT acquire lock while primary holds it", second.tryAcquire {})
            val wakeLine = reader.readLine()
            assertEquals("CHILD_WOKE_UP", wakeLine)

            // 3. Hard crash primary child via destroyForcibly() leaving app.lock on disk -> OS releases lock!
            child.destroyForcibly()
            assertTrue("Child did not terminate after destroyForcibly", child.waitFor(5, TimeUnit.SECONDS))
            assertTrue("app.lock file remains on disk after crash", Files.exists(lockFile))

            val recovered = WindowsSingleInstanceGuard(lockFile, wakeFile)
            try {
                assertTrue(
                    "New instance must self-heal and re-acquire OS lock after primary crash",
                    recovered.tryAcquire {},
                )
                assertTrue(recovered.isHoldingLock())
            } finally {
                recovered.release()
            }
        } finally {
            if (child.isAlive) child.destroyForcibly()
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-8a WindowsTrayAdapter honors default minimize-to-tray when supported and forces exit when unsupported`() {
        val supportedTray = WindowsTrayAdapter(
            onToggleWindowVisibility = {},
            onMediaCommand = {},
            onExitCompletely = {},
            traySupportedOverride = true,
        )
        assertTrue(supportedTray.closeToTrayEnabled)
        assertEquals(WindowCloseAction.MINIMIZE_TO_TRAY, supportedTray.resolveWindowCloseAction())
        supportedTray.release()
        assertEquals(WindowCloseAction.EXIT_COMPLETELY, supportedTray.resolveWindowCloseAction())

        val unsupportedTray = WindowsTrayAdapter(
            onToggleWindowVisibility = {},
            onMediaCommand = {},
            onExitCompletely = {},
            traySupportedOverride = false,
        )
        assertFalse(unsupportedTray.closeToTrayEnabled)
        assertEquals(WindowCloseAction.EXIT_COMPLETELY, unsupportedTray.resolveWindowCloseAction())
        unsupportedTray.release()
    }

    @Test
    fun `V-8a WindowsKeyBindings guards text input and IME and routes shortcuts without global hooks`() {
        val tmp = Files.createTempDirectory("kira-win-keys-")
        val dirs = WindowsAppDirsAdapter(baseRootOverride = tmp)
        val audio = StubAudioPlayer()
        val video = StubVideoPlayer()
        val container = DesktopAppContainer(
            ports = DesktopPlatformPorts(
                appDirs = dirs,
                nativeMediaHost = WindowsNativeMediaHost(libmpvOverride = tmp.resolve("missing.dll")),
                systemMediaSession = null,
            ),
            audioPlayerOverride = audio,
            videoPlayerOverride = video,
        )
        val nav = DesktopShellNavigationState()
        val quitCalled = AtomicBoolean(false)
        val keys = WindowsKeyBindings(container, nav) { quitCalled.set(true) }
        try {
            audio.load("file:///dummy.mp3", autoPlay = true)
            assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)

            // Guarded while text input or IME is active
            nav.isTextInputFocused = true
            assertFalse(keys.handleKeyDown(Key.Spacebar))
            assertFalse(keys.handleKeyDown(Key.DirectionRight, ctrl = true))
            assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)

            nav.isTextInputFocused = false
            nav.isImeComposing = true
            assertFalse(keys.handleKeyDown(Key.Spacebar))

            // Active when unfocused
            nav.isImeComposing = false
            assertTrue(keys.handleKeyDown(Key.Spacebar))
            assertEquals(DesktopPlaybackState.PAUSED, audio.state.value.state)

            assertTrue(keys.handleKeyDown(Key.DirectionRight))
            assertTrue(audio.state.value.positionMs >= 5_000L)

            val prevVol = audio.state.value.volume
            assertTrue(keys.handleKeyDown(Key.DirectionDown))
            assertTrue(audio.state.value.volume < prevVol)

            assertTrue(keys.handleKeyDown(Key.F, ctrl = true))
            assertTrue(nav.searchFocusTick > 0)
            assertTrue(keys.handleKeyDown(Key.Comma, ctrl = true))
            assertEquals(DesktopTab.SETTINGS, nav.selectedTab)
            assertTrue(keys.handleKeyDown(Key.Q, ctrl = true))
            assertTrue(quitCalled.get())

            // reloadContainer preserves single-lock DB / proxy references
            val dbBefore = container.database
            val proxyBefore = container.localMediaProxy
            assertTrue(container.reloadContainer("http://127.0.0.1:9095/").isSuccess)
            assertEquals(dbBefore, container.database)
            assertEquals(proxyBefore, container.localMediaProxy)
        } finally {
            container.shutdown()
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-9a WindowsSmokeCheck passes UTF-8 GB18030 serialization ECDSA TLS proxy SQLite and QuickJS`() {
        val report = WindowsSmokeCheck.run(verifyNativeBinaries = false)
        assertTrue("Smoke check failed:\n${WindowsSmokeCheck.formatReport(report)}", report.allPassed)
        assertTrue(report.defaultCharsetUtf8)
        assertTrue(report.gb18030Available)
        assertTrue(report.serializationRoundTripOk)
        assertTrue(report.ecdsaTlsHandshakeOk)
        assertTrue(report.nioProxyRangeOk)
        assertTrue(report.sqliteWalFkOk)
        assertTrue(report.quickJsOk)
    }

    @Test
    fun `V-10a java --limit-modules omitting jdk_charsets or jdk_crypto_ec fails smoke check deterministically`() {
        val javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        val classpath = System.getProperty("java.class.path")

        // Strip jdk.charsets + jdk.crypto.ec + java.sql by limiting modules to java.base only
        val proc = ProcessBuilder(
            javaBin,
            "--limit-modules",
            "java.base",
            "-Dfile.encoding=UTF-8",
            "-cp",
            classpath,
            "io.github.red060324.kirastream.desktop.windows.MainKt",
            "--smoke-check",
            "--skip-native",
        ).redirectErrorStream(true).start()

        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue("Limited-module smoke check timed out", proc.waitFor(15, TimeUnit.SECONDS))
        assertNotEquals(
            "Expected --limit-modules java.base to fail non-zero, output:\n$output",
            0,
            proc.exitValue(),
        )
    }

    private class StubAudioPlayer : DesktopAudioPlayerPort {
        override val state = MutableStateFlow(DesktopPlayerSnapshot())
        override fun load(url: String, autoPlay: Boolean) {
            state.value = state.value.copy(
                state = if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED,
                durationMs = 120_000L,
            )
        }
        override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
        override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
        override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
        override fun stop() { state.value = DesktopPlayerSnapshot() }
        override fun release() = stop()
    }

    private class StubVideoPlayer : DesktopVideoPlayerPort {
        override val state = MutableStateFlow(DesktopPlayerSnapshot())
        override val currentFrame: StateFlow<DesktopVideoFrame?> = MutableStateFlow(null)
        override fun load(url: String, autoPlay: Boolean) {
            state.value = state.value.copy(state = if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED)
        }
        override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
        override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
        override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
        override fun setPlaybackRate(rate: Float) { state.value = state.value.copy(playbackRate = rate) }
        override fun stop() { state.value = DesktopPlayerSnapshot() }
        override fun release() = stop()
    }
}
