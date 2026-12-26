package io.github.red060324.kirastream.desktop.windows

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.offline.DesktopAnimeOfflineManager
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellApp
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState
import java.awt.Frame
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val printVersionOnly = args.any { it == "--print-version" } && args.none { it == "--smoke-check" }
    if (printVersionOnly) {
        println(WindowsSmokeCheck.currentAppVersion())
        exitProcess(0)
    }

    if (args.any { it == "--smoke-check" }) {
        val skipNative = args.any { it == "--skip-native" }
        val smokeOutArg = args.firstOrNull { it.startsWith("--smoke-out=") }?.substringAfter("--smoke-out=")
        val report = WindowsSmokeCheck.run(verifyNativeBinaries = !skipNative && WindowsAppDirsAdapter.isWindowsOs())
        val formatted = buildString {
            if (args.any { it == "--print-version" }) {
                appendLine(report.appVersion)
            }
            append(WindowsSmokeCheck.formatReport(report))
        }
        if (!smokeOutArg.isNullOrBlank()) {
            val outPath = java.nio.file.Paths.get(smokeOutArg).toAbsolutePath().normalize()
            outPath.parent?.let { java.nio.file.Files.createDirectories(it) }
            java.nio.file.Files.writeString(outPath, formatted, Charsets.UTF_8)
        }
        print(formatted)
        System.out.flush()
        exitProcess(if (report.allPassed) 0 else 1)
    }

    val appDirs = WindowsAppDirsAdapter()
    val nativeHost = WindowsNativeMediaHost()
    val singleInstance = WindowsSingleInstanceGuard(appDirs.lockFile, appDirs.wakeFile)

    var wakeCallback: (() -> Unit)? = null
    if (!singleInstance.tryAcquire(onWakeUp = { wakeCallback?.invoke() })) {
        // Existing instance has been signalled to restore & focus its window
        exitProcess(0)
    }

    val paths = DesktopStoragePaths(appDirs)
    val sharedCookieStore = DesktopCookieStore(paths.appDataRoot.resolve("cookies.json"))
    val webViewSniffer = WindowsWebView2SnifferAdapter(
        snifferExecutablePath = nativeHost.webView2SnifferPath,
        cacheRoot = paths.cacheRoot,
        cookieStore = sharedCookieStore,
    )

    var toggleWindowAction: (() -> Unit)? = null
    var exitCompletelyAction: (() -> Unit)? = null
    var mediaCommandAction: ((io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand) -> Unit)? = null

    val trayAdapter = WindowsTrayAdapter(
        onToggleWindowVisibility = { toggleWindowAction?.invoke() },
        onMediaCommand = { cmd -> mediaCommandAction?.invoke(cmd) },
        onExitCompletely = { exitCompletelyAction?.invoke() },
    )

    val ports = DesktopPlatformPorts(
        appDirs = appDirs,
        nativeMediaHost = nativeHost,
        systemMediaSession = null, // Phase 1 confirmed (U-5): window shortcuts + tray controls only; SMTC deferred
        tray = trayAdapter,
        singleInstance = singleInstance,
        webViewSniffer = webViewSniffer,
        animeOfflineFactory = DesktopAnimeOfflineManager.Factory,
        defaultApiBaseUrl = DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL,
    )

    val container = DesktopAppContainer(ports = ports)
    mediaCommandAction = { cmd -> container.mediaCommandRouter.dispatch(cmd) }
    val exiting = AtomicBoolean(false)

    application {
        val navState = remember { DesktopShellNavigationState() }
        val animeState by container.animeController.uiState.collectAsState()
        val musicState by container.musicController.uiState.collectAsState()
        val windowState = rememberWindowState(width = 1280.dp, height = 820.dp)
        var windowVisible by remember { mutableStateOf(true) }
        var awtWindowRef by remember { mutableStateOf<java.awt.Window?>(null) }

        fun restoreAndFrontWindow() {
            windowVisible = true
            SwingUtilities.invokeLater {
                awtWindowRef?.let { w ->
                    if (w is Frame && (w.extendedState and Frame.ICONIFIED) != 0) {
                        w.extendedState = w.extendedState and Frame.ICONIFIED.inv()
                    }
                    w.isVisible = true
                    w.toFront()
                    w.requestFocus()
                }
            }
        }

        fun requestFullShutdownAndExit() {
            if (!exiting.compareAndSet(false, true)) return
            // Deterministic 8-step shutdown OFF AWT Event Dispatch Thread
            Thread(
                {
                    runCatching { container.shutdown() }
                    exitApplication()
                },
                "kira-windows-shutdown",
            ).apply {
                isDaemon = false
                start()
            }
        }

        wakeCallback = { restoreAndFrontWindow() }
        toggleWindowAction = {
            if (windowVisible) {
                windowVisible = false
            } else {
                restoreAndFrontWindow()
            }
        }
        exitCompletelyAction = { requestFullShutdownAndExit() }

        LaunchedEffect(musicState.currentTrack, musicState.player.state) {
            val track = musicState.currentTrack
            val tooltip = if (track != null) {
                "KiraStream - ${track.title} (${musicState.player.state.name})"
            } else {
                "KiraStream"
            }
            trayAdapter.updateTooltip(tooltip)
        }

        val keyBindings = remember(container, navState) {
            WindowsKeyBindings(
                container = container,
                navState = navState,
                onQuitRequested = ::requestFullShutdownAndExit,
            )
        }

        windowState.placement = if (animeState.isFullscreen) {
            WindowPlacement.Fullscreen
        } else {
            WindowPlacement.Floating
        }

        Window(
            onCloseRequest = {
                when (trayAdapter.resolveWindowCloseAction()) {
                    WindowCloseAction.MINIMIZE_TO_TRAY -> windowVisible = false
                    WindowCloseAction.EXIT_COMPLETELY -> requestFullShutdownAndExit()
                }
            },
            visible = windowVisible,
            title = "KiraStream",
            state = windowState,
            onPreviewKeyEvent = { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    keyBindings.handleKeyDown(
                        key = ev.key,
                        ctrl = ev.isCtrlPressed,
                        alt = ev.isAltPressed,
                    )
                } else {
                    false
                }
            },
        ) {
            awtWindowRef = window
            DesktopShellApp(container = container, navState = navState)
        }
    }
}
