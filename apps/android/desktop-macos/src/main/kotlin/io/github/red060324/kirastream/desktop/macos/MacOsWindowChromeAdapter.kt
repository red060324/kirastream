package io.github.red060324.kirastream.desktop.macos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.FrameWindowScope
import com.sun.jna.Library
import com.sun.jna.Native
import io.github.red060324.kirastream.desktop.shared.port.DesktopWindowChromePort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.file.Path
import javax.swing.JRootPane
import javax.swing.Timer

internal interface WindowChromeApi : Library {
    fun kira_chrome_start()
    fun kira_chrome_state(): Int
    fun kira_chrome_stop()
}

internal class MacOsWindowChromeAdapter : DesktopWindowChromePort, AutoCloseable {
    private var windowScope: FrameWindowScope? = null
    private var detach: (() -> Unit)? = null
    private var supported by mutableStateOf(false)
    private val fullscreen = MutableStateFlow(false)
    override val isNativeFullscreen = fullscreen.asStateFlow()
    override val titleBarTopInsetDp get() = if (supported && !fullscreen.value) 28f else 0f
    override val captionButtonsLeadingInsetDp get() = if (supported && !fullscreen.value) 80f else 0f

    fun attach(scope: FrameWindowScope, bridge: Path) {
        close()
        val api = runCatching { Native.load(bridge.toString(), WindowChromeApi::class.java) }.getOrNull() ?: return
        windowScope = scope
        install(scope.window.rootPane, api)
    }

    internal fun install(pane: JRootPane, api: WindowChromeApi) {
        val properties = mapOf(
            "apple.awt.fullscreenable" to true,
            "apple.awt.windowTitleVisible" to false,
            "apple.awt.fullWindowContent" to true,
            "apple.awt.transparentTitleBar" to true,
        )
        val previous = properties.mapValues { (name, _) -> pane.getClientProperty(name) }
        var attempts = 0
        // No native-to-JVM callback, and no synchronous call to the AppKit main queue from AWT.
        val timer = Timer(150) {
            val value = runCatching { api.kira_chrome_state() }.getOrDefault(-1)
            if (value > 0) {
                attempts = 0
                observe(value)
            } else if (value < 0 || ++attempts >= 14) {
                close()
            }
        }
        detach = {
            timer.stop()
            runCatching { api.kira_chrome_stop() }
            // Temurin 17 calls value.toString() in the live AWT peer, even on removal.
            // A detached root pane can restore absent keys, a live one needs concrete defaults.
            previous.entries.reversed().forEach { (name, old) ->
                val value = if (old == null && pane.isDisplayable) {
                    name == "apple.awt.windowTitleVisible" || name == "apple.awt.fullscreenable"
                } else old
                pane.putClientProperty(name, value)
            }
        }
        runCatching {
            properties.forEach { (name, value) -> pane.putClientProperty(name, value) }
            api.kira_chrome_start()
            timer.start()
        }.onFailure { close() }
    }

    internal fun observe(value: Int) {
        supported = value == 1 || value == 2
        fullscreen.value = value == 2
    }

    @Composable
    override fun WindowDragArea(modifier: Modifier, content: @Composable () -> Unit) {
        val scope = windowScope
        if (scope != null && supported && !fullscreen.value) {
            scope.WindowDraggableArea(modifier, content)
        } else {
            Box(modifier) { content() }
        }
    }

    override fun close() {
        val cleanup = detach
        detach = null
        cleanup?.invoke()
        windowScope = null
        observe(0)
    }
}
