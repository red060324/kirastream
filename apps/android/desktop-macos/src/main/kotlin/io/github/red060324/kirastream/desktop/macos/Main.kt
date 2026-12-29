package io.github.red060324.kirastream.desktop.macos

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
    System.setProperty("apple.awt.application.appearance", "system")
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

    val chrome = MacOsWindowChromeAdapter()
    val ports = DesktopPlatformPorts(
        appDirs = appDirs,
        nativeMediaHost = nativeHost,
        systemMediaSession = nowPlaying,
        tray = null, // Phase 1 MVP: close window stops playback, releases resources, and exits
        singleInstance = null,
        webViewSniffer = null, // Phase 1 MVP: non-WebView rules & direct URLs
        defaultApiBaseUrl = DesktopBuildConfig.apiBaseUrl(),
        windowChrome = chrome,
        filePicker = MacOsFilePickerAdapter(),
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

        LaunchedEffect(animeState.isFullscreen) {
            if (animeState.isFullscreen && windowState.placement != WindowPlacement.Fullscreen &&
                !chrome.isNativeFullscreen.value
            ) {
                val previous = windowState.placement
                windowState.placement = WindowPlacement.Fullscreen
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    if (windowState.placement == WindowPlacement.Fullscreen) windowState.placement = previous
                }
            }
        }

        Window(
            onCloseRequest = ::requestShutdownAndExit,
            title = "KiraStream",
            state = windowState,
        ) {
            DisposableEffect(window) {
                window.minimumSize = java.awt.Dimension(660, 580)
                chrome.attach(this@Window, nativeHost.swiftCoreDylibPath)
                onDispose { chrome.close() }
            }
            MacOsMenuBarShell(controller = menuController)
            DesktopShellApp(container = container, navState = navState)
        }
    }
}
