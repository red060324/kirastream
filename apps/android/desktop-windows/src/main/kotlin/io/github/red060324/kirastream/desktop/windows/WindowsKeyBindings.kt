package io.github.red060324.kirastream.desktop.windows

import androidx.compose.ui.input.key.Key
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState

/**
 * Window-focused Windows keyboard shortcuts handler.
 *
 * Phase 1 boundary (`U-5` / `I-4`):
 * - Strictly window-focused shortcuts only; NEVER registers global OS hotkey/keyboard hooks
 *   and NEVER hijacks media keys from other background players.
 * - Guards bare Space & arrow keys when text fields are focused or IME composition is active.
 */
class WindowsKeyBindings(
    private val container: DesktopAppContainer,
    private val navState: DesktopShellNavigationState,
    private val onQuitRequested: () -> Unit,
) {
    fun handleKeyDown(
        key: Key,
        ctrl: Boolean = false,
        alt: Boolean = false,
    ): Boolean {
        if (ctrl && !alt) {
            return when (key) {
                Key.F -> {
                    navState.navigateToSearch()
                    true
                }
                Key.Comma -> {
                    navState.navigateToSettings()
                    true
                }
                Key.Q -> {
                    onQuitRequested()
                    true
                }
                Key.DirectionRight -> {
                    if (navState.isTextInputFocused) return false
                    container.mediaCommandRouter.dispatch(DesktopRemoteCommand.NextTrack)
                    true
                }
                Key.DirectionLeft -> {
                    if (navState.isTextInputFocused) return false
                    container.mediaCommandRouter.dispatch(DesktopRemoteCommand.PreviousTrack)
                    true
                }
                else -> false
            }
        }

        if (!ctrl && !alt && navState.canHandleBareSpacePlaybackToggle()) {
            return when (key) {
                Key.Spacebar -> {
                    container.mediaCommandRouter.dispatch(DesktopRemoteCommand.TogglePlayPause)
                    true
                }
                Key.DirectionRight -> {
                    seekRelative(5_000L)
                    true
                }
                Key.DirectionLeft -> {
                    seekRelative(-5_000L)
                    true
                }
                Key.DirectionUp -> {
                    adjustVolume(+0.05f)
                    true
                }
                Key.DirectionDown -> {
                    adjustVolume(-0.05f)
                    true
                }
                else -> false
            }
        }
        return false
    }

    private fun seekRelative(deltaMs: Long) {
        if (container.focusCoordinator.isExclusiveForegroundActive.value) {
            val cur = container.animeController.uiState.value.player.positionMs
            container.animeController.seekTo((cur + deltaMs).coerceAtLeast(0L))
        } else {
            val cur = container.musicController.uiState.value.player.positionMs
            container.musicController.seekTo((cur + deltaMs).coerceAtLeast(0L))
        }
    }

    private fun adjustVolume(delta: Float) {
        if (container.focusCoordinator.isExclusiveForegroundActive.value) {
            val cur = container.animeController.uiState.value.player.volume
            container.animeController.setVolume((cur + delta).coerceIn(0f, 1f))
        } else {
            val cur = container.musicController.uiState.value.player.volume
            container.musicController.setVolume((cur + delta).coerceIn(0f, 1f))
        }
    }
}
