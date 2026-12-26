package io.github.red060324.kirastream.desktop.macos

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellApp
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // Formal read-only production diagnostics mode (zero test-only branches)
    if (args.any { it == "--diagnostics" || it == "--self-check" }) {
        val report = MacOsDiagnostics.run()
        println(MacOsDiagnostics.formatReport(report))
        exitProcess(if (report.allPassed) 0 else 1)
    }

    System.setProperty("apple.laf.useScreenMenuBar", "true")
    System.setProperty("apple.awt.application.name", "KiraStream")

    val appDirs = MacOsAppDirsAdapter()
    val nativeHost = MacOsNativeMediaHost()
    val nowPlaying = runCatching { MacOsNowPlayingAdapter(nativeHost) }.getOrNull()

    val ports = DesktopPlatformPorts(
        appDirs = appDirs,
        nativeMediaHost = nativeHost,
        systemMediaSession = nowPlaying,
        tray = null, // Phase 1 MVP: close window stops playback, releases resources, and exits
        singleInstance = null,
        webViewSniffer = null, // Phase 1 MVP: non-WebView rules & direct URLs
        defaultApiBaseUrl = DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL,
    )

    val container = DesktopAppContainer(ports = ports)
    val exiting = AtomicBoolean(false)

    application {
        val navState = remember { DesktopShellNavigationState() }
        val animeState by container.animeController.uiState.collectAsState()
        val windowState = rememberWindowState(width = 1200.dp, height = 800.dp)

        fun requestShutdownAndExit() {
            if (!exiting.compareAndSet(false, true)) return
            // Always run deterministic 8-step shutdown OFF the AWT Event Dispatch Thread
            Thread(
                {
                    runCatching { container.shutdown() }
                    exitApplication()
                },
                "kira-macos-shutdown",
            ).apply {
                isDaemon = false
                start()
            }
        }

        val menuController = remember(container, navState) {
            MacOsMenuBarController(
                container = container,
                navState = navState,
                onQuitRequested = ::requestShutdownAndExit,
            )
        }

        windowState.placement = if (animeState.isFullscreen) {
            WindowPlacement.Fullscreen
        } else {
            WindowPlacement.Floating
        }

        Window(
            onCloseRequest = ::requestShutdownAndExit,
            title = "KiraStream",
            state = windowState,
        ) {
            MacOsMenuBarShell(controller = menuController)
            DesktopShellApp(container = container, navState = navState)
        }
    }
}
