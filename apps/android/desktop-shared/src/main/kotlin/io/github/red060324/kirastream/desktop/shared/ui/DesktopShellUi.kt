package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import kotlinx.coroutines.launch

enum class DesktopTab(
    val label: String,
    val icon: ImageVector,
    val tag: String,
) {
    ANIME("番剧", Icons.Filled.LiveTv, "nav_tab_anime"),
    MUSIC("音乐", Icons.Filled.MusicNote, "nav_tab_music"),
    LIBRARY("收藏", Icons.Filled.Bookmark, "nav_tab_library"),
    SETTINGS("设置", Icons.Filled.Settings, "nav_tab_settings"),
}

class DesktopShellNavigationState(
    initialTab: DesktopTab = DesktopTab.ANIME,
) {
    var selectedTab by mutableStateOf(initialTab)
    var searchFocusTick by mutableIntStateOf(0)
    var isTextInputFocused by mutableStateOf(false)
    var isImeComposing by mutableStateOf(false)

    fun navigateToSearch() {
        if (selectedTab != DesktopTab.ANIME && selectedTab != DesktopTab.MUSIC) {
            selectedTab = DesktopTab.ANIME
        }
        searchFocusTick++
    }

    fun navigateToSettings() {
        selectedTab = DesktopTab.SETTINGS
    }

    /**
     * Bare Space playback toggle is strictly guarded: ONLY allowed when NO text input is focused
     * and NO IME composition is active (protecting search/settings/direct-URL inputs & Chinese IME).
     */
    fun canHandleBareSpacePlaybackToggle(): Boolean = !isTextInputFocused && !isImeComposing
}

@Composable
fun DesktopShellApp(
    container: DesktopAppContainer,
    navState: DesktopShellNavigationState = remember { DesktopShellNavigationState() },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val animeState by container.animeController.uiState.collectAsState()

    MaterialTheme {
        Row(
            modifier = modifier
                .fillMaxSize()
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown &&
                        keyEvent.key == Key.Spacebar &&
                        navState.canHandleBareSpacePlaybackToggle()
                    ) {
                        container.mediaCommandRouter.dispatch(DesktopRemoteCommand.TogglePlayPause)
                        true
                    } else {
                        false
                    }
                },
        ) {
            // Wide-screen 4-Tab NavigationRail (hidden only in fullscreen anime mode)
            if (!animeState.isFullscreen) {
                NavigationRail(modifier = Modifier.fillMaxHeight().testTag("desktop_navigation_rail")) {
                    DesktopTab.entries.forEach { tab ->
                        NavigationRailItem(
                            selected = navState.selectedTab == tab,
                            onClick = { navState.selectedTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.tag),
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Box(modifier = Modifier.weight(1f)) {
                    when (navState.selectedTab) {
                        DesktopTab.ANIME -> AnimeDesktopTab(
                            container = container,
                            searchFocusTick = navState.searchFocusTick,
                            onTextInputFocusChanged = { navState.isTextInputFocused = it },
                        )
                        DesktopTab.MUSIC -> MusicDesktopTab(
                            container = container,
                            onTextInputFocusChanged = { navState.isTextInputFocused = it },
                        )
                        DesktopTab.LIBRARY -> OfflineMusicDesktopTab(
                            container = container,
                        )
                        DesktopTab.SETTINGS -> SettingsDesktopTab(
                            container = container,
                            onTextInputFocusChanged = { navState.isTextInputFocused = it },
                        )
                    }
                }

                // Bottom minimal music control bar: strictly hidden during exclusive anime foreground playback
                if (!animeState.isActive) {
                    MusicMiniControlBar(
                        controller = container.musicController,
                        onDownloadCurrent = { track ->
                            scope.launch {
                                container.musicOfflineManager.enqueueTrack(
                                    track = track,
                                    quality = container.musicPreferences.getPreferredQuality(),
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}
