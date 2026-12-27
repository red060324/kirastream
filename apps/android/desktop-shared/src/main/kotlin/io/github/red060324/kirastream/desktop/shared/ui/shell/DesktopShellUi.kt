package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.ui.anime.AnimeDesktopTab
import io.github.red060324.kirastream.desktop.shared.ui.anime.AnimeVideoPlayerOverlay
import io.github.red060324.kirastream.desktop.shared.ui.music.*
import io.github.red060324.kirastream.desktop.shared.ui.settings.LibraryDesktopTab
import io.github.red060324.kirastream.desktop.shared.ui.settings.SettingsDesktopTab
import io.github.red060324.kirastream.desktop.shared.ui.shell.DesktopMiniPlayBar
import io.github.red060324.kirastream.desktop.shared.ui.shell.DesktopSidebar
import io.github.red060324.kirastream.desktop.shared.ui.theme.*

@Composable
fun DesktopShellApp(
    container: DesktopAppContainer,
    navState: DesktopShellNavigationState = remember { DesktopShellNavigationState() },
    modifier: Modifier = Modifier,
) {
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val anime by container.animeController.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    val actions = remember(container) { MusicActions(container, scope, snackbars) }
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val browse = remember(container) { MusicBrowseState(container.musicCatalogService) }
    val extractor = remember(container) { DesktopCoverColorExtractor(container.musicImageLoader) }
    val playingVideo = anime.isActive && (navState.selectedTab == DesktopTab.ANIME || anime.isFullscreen)
    DesktopKiraTheme(settings) {
        CompositionLocalProvider(LocalNavigation provides navState, LocalMusicActions provides actions) {
            Surface(modifier.fillMaxSize().onPreviewKeyEvent { event ->
                val bareSpace = event.key == Key.Spacebar && !event.isAltPressed && !event.isCtrlPressed &&
                    !event.isMetaPressed && !event.isShiftPressed
                if (bareSpace && !navState.isTextInputFocused) {
                    // Consume both edges. A focused button can otherwise activate on the orphan key-up.
                    if (event.type == KeyEventType.KeyDown && navState.canHandleBareSpacePlaybackToggle()) {
                        container.mediaCommandRouter.dispatch(DesktopRemoteCommand.TogglePlayPause)
                    }
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown || navState.isImeComposing) return@onPreviewKeyEvent false
                when {
                    event.key == Key.Escape -> when {
                        playingVideo && anime.isFullscreen -> { container.animeController.setFullscreen(false); true }
                        playingVideo -> { container.animeController.exitPlayback(); true }
                        else -> navState.back()
                    }
                    event.key == Key.F && (event.isMetaPressed || event.isCtrlPressed) &&
                        !event.isAltPressed && !event.isShiftPressed -> {
                        if (!playingVideo) navState.navigateToSearch()
                        true
                    }
                    else -> false
                }
            }.focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus }.focusable().testTag("desktop_shell")) {
                // A dismissed popup may leave the root without any key event target.
                LaunchedEffect(hasFocus, navState.isTextInputFocused) {
                    if (!hasFocus && !navState.isTextInputFocused) focus.requestFocus()
                }
                LaunchedEffect(playingVideo) {
                    if (playingVideo) focus.requestFocus()
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val compact = maxWidth < 840.dp
                    Column(Modifier.fillMaxSize()) {
                        if (!navState.playerOpen || playingVideo) DesktopTitleBar(container)
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (navState.playerOpen && !playingVideo) {
                                MusicFullscreenPlayerScreen(container, extractor, compact)
                            } else {
                                Row(Modifier.fillMaxSize()) {
                                    if (!anime.isFullscreen) DesktopSidebar(compact)
                                    Box(Modifier.weight(1f).fillMaxHeight()) {
                                        val padding = if (compact) 18.dp else 26.dp
                                        Box(Modifier.fillMaxSize().padding(horizontal = padding).padding(top = 16.dp)) {
                                            ShellPage(container, navState, browse)
                                        }
                                        if (playingVideo) Surface(Modifier.fillMaxSize()) {
                                            AnimeVideoPlayerOverlay(container.animeController, Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }
                        }
                        if (!playingVideo) DesktopMiniPlayBar(container)
                    }
                    MusicQueueDrawer(container)
                    SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).padding(16.dp))
                    MusicActionDialogs(actions)
                }
            }
        }
    }
}

@Composable
private fun ShellPage(app: DesktopAppContainer, nav: DesktopShellNavigationState, browse: MusicBrowseState) {
    when (val page = nav.page) {
        DesktopPage.Search -> MusicSearchDesktopScreen(app, browse)
        DesktopPage.Sources -> MusicSourceConfigDesktopScreen(app)
        is DesktopPage.Preview -> MusicCollectionPreviewScreen(app, page)
        is DesktopPage.LocalPlaylist -> MusicLocalPlaylistDetailScreen(app, page.id)
        DesktopPage.Player -> Unit
        null -> when (nav.selectedTab) {
            DesktopTab.ANIME -> AnimeDesktopTab(app)
            DesktopTab.MUSIC -> MusicHubDesktopScreen(app, browse)
            DesktopTab.LIBRARY -> LibraryDesktopTab(app)
            DesktopTab.SETTINGS -> SettingsDesktopTab(app)
        }
    }
}

@Composable
internal fun DesktopTitleBar(container: DesktopAppContainer) {
    val chrome = container.ports.windowChrome ?: return
    val full by chrome.isNativeFullscreen.collectAsState()
    if (full || chrome.titleBarTopInsetDp <= 0f) return
    Row(Modifier.fillMaxWidth().height(chrome.titleBarTopInsetDp.dp).testTag("desktop_titlebar")) {
        Spacer(Modifier.width(chrome.captionButtonsLeadingInsetDp.dp))
        chrome.WindowDragArea(Modifier.weight(1f).fillMaxHeight()) {}
    }
}
