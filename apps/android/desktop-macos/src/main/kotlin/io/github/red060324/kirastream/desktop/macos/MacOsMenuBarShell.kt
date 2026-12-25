package io.github.red060324.kirastream.desktop.macos

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState

/**
 * Pure descriptor + action hub for macOS top-level system [MenuBar].
 *
 * Shortcut invariants:
 * - Play/Pause: `Cmd+Option+P`
 * - Previous Track: `Cmd+Option+Left` (NEVER `Cmd+Left`, preserving macOS text line-start navigation)
 * - Next Track: `Cmd+Option+Right` (NEVER `Cmd+Right`, preserving macOS text line-end navigation)
 * - Search: `Cmd+F`, Settings: `Cmd+,`, Quit: `Cmd+Q`
 * - NEVER binds bare `Space` globally (protecting text inputs & Chinese IME composition).
 */
class MacOsMenuBarController(
    private val container: DesktopAppContainer,
    private val navState: DesktopShellNavigationState,
    private val onQuitRequested: () -> Unit,
) {
    val shortcuts: List<MenuShortcutSpec> = listOf(
        MenuShortcutSpec("播放/暂停", Key.P, meta = true, alt = true, action = ::onTogglePlayPause),
        MenuShortcutSpec("上一首", Key.DirectionLeft, meta = true, alt = true, action = ::onPreviousTrack),
        MenuShortcutSpec("下一首", Key.DirectionRight, meta = true, alt = true, action = ::onNextTrack),
        MenuShortcutSpec("搜索", Key.F, meta = true, action = ::onSearch),
        MenuShortcutSpec("设置", Key.Comma, meta = true, action = ::onSettings),
        MenuShortcutSpec("退出", Key.Q, meta = true, action = ::onQuit),
    )

    fun onTogglePlayPause() {
        container.mediaCommandRouter.dispatch(DesktopRemoteCommand.TogglePlayPause)
    }

    fun onPreviousTrack() {
        container.mediaCommandRouter.dispatch(DesktopRemoteCommand.PreviousTrack)
    }

    fun onNextTrack() {
        container.mediaCommandRouter.dispatch(DesktopRemoteCommand.NextTrack)
    }

    fun onSearch() {
        navState.navigateToSearch()
    }

    fun onSettings() {
        navState.navigateToSettings()
    }

    fun onQuit() {
        onQuitRequested()
    }

    /**
     * Handles raw key-down events from window/test harnesses to verify shortcut isolation:
     * - Bare `Space` only toggles when `!navState.isTextInputFocused && !navState.isImeComposing`.
     * - `Cmd+Left` / `Cmd+Right` (without `alt`) NEVER trigger playback controls.
     */
    fun handleKeyShortcut(
        key: Key,
        meta: Boolean = false,
        alt: Boolean = false,
    ): Boolean {
        if (key == Key.Spacebar && !meta && !alt) {
            return if (navState.canHandleBareSpacePlaybackToggle()) {
                onTogglePlayPause()
                true
            } else {
                false
            }
        }
        val matched = shortcuts.firstOrNull { spec ->
            spec.key == key &&
                spec.meta == meta &&
                spec.alt == alt
        } ?: return false
        matched.action()
        return true
    }
}

data class MenuShortcutSpec(
    val label: String,
    val key: Key,
    val meta: Boolean = false,
    val alt: Boolean = false,
    val action: () -> Unit,
) {
    val shortcut: KeyShortcut
        get() = KeyShortcut(key, meta = meta, alt = alt)
}

@Composable
fun FrameWindowScope.MacOsMenuBarShell(
    controller: MacOsMenuBarController,
) {
    MenuBar {
        Menu("播放") {
            Item(
                text = "播放/暂停",
                shortcut = KeyShortcut(Key.P, meta = true, alt = true),
                onClick = controller::onTogglePlayPause,
            )
            Item(
                text = "上一首",
                shortcut = KeyShortcut(Key.DirectionLeft, meta = true, alt = true),
                onClick = controller::onPreviousTrack,
            )
            Item(
                text = "下一首",
                shortcut = KeyShortcut(Key.DirectionRight, meta = true, alt = true),
                onClick = controller::onNextTrack,
            )
        }
        Menu("导航") {
            Item(
                text = "搜索",
                shortcut = KeyShortcut(Key.F, meta = true),
                onClick = controller::onSearch,
            )
            Item(
                text = "设置",
                shortcut = KeyShortcut(Key.Comma, meta = true),
                onClick = controller::onSettings,
            )
        }
        Menu("应用") {
            Item(
                text = "退出 KiraStream",
                shortcut = KeyShortcut(Key.Q, meta = true),
                onClick = controller::onQuit,
            )
        }
    }
}
