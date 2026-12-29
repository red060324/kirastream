package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.red060324.kirastream.music.domain.MusicPlatform

enum class DesktopTab(val label: String, val icon: ImageVector, val tag: String) {
    ANIME("番剧", Icons.Rounded.LiveTv, "nav_tab_anime"),
    MUSIC("音乐", Icons.Rounded.MusicNote, "nav_tab_music"),
    LIBRARY("收藏", Icons.Rounded.Bookmarks, "nav_tab_library"),
    SETTINGS("设置", Icons.Rounded.Settings, "nav_tab_settings"),
}

internal sealed interface DesktopPage {
    data object Search : DesktopPage
    data object Sources : DesktopPage
    data object Player : DesktopPage
    data class LocalPlaylist(val id: String) : DesktopPage
    data class Preview(
        val platform: MusicPlatform,
        val id: String,
        val title: String,
        val cover: String,
        val isChart: Boolean,
    ) : DesktopPage
}

internal val LocalNavigation = staticCompositionLocalOf<DesktopShellNavigationState> {
    error("A desktop text field requires the shell navigation owner")
}

/** The public tab and shortcut hooks are also used by the Windows shell and the macOS menu. */
@Stable
class DesktopShellNavigationState(initialTab: DesktopTab = DesktopTab.ANIME) {
    private var tab by mutableStateOf(initialTab)
    private val stack = mutableStateListOf<DesktopPage>()
    private val focused = mutableStateMapOf<Any, Boolean>()
    private var nativeInput by mutableStateOf(false)
    private var nativeIme by mutableStateOf(false)
    var selectedTab: DesktopTab
        get() = tab
        set(value) {
            queueVisible = false
            stack.clear()
            tab = value
        }
    var searchFocusTick by mutableIntStateOf(0)
        private set
    var isTextInputFocused: Boolean
        get() = nativeInput || focused.isNotEmpty()
        set(value) { nativeInput = value }
    var isImeComposing: Boolean
        get() = nativeIme || focused.values.any { it }
        set(value) { nativeIme = value }

    internal var queueVisible by mutableStateOf(false)
    internal var offlineSection by mutableStateOf(false)
    internal var bannerDismissed by mutableStateOf(false)
    internal val page get() = stack.lastOrNull()
    internal val playerOpen get() = page == DesktopPage.Player
    internal val route get() = when (val current = page) {
        DesktopPage.Search -> "music_search"
        DesktopPage.Sources -> "music_sources"
        DesktopPage.Player -> "music_player"
        is DesktopPage.LocalPlaylist -> "music_playlist/${current.id}"
        is DesktopPage.Preview -> if (current.isChart) "music_chart/${current.id}" else "music_discover_list/${current.id}"
        null -> selectedTab.name.lowercase()
    }

    internal fun focus(token: Any, active: Boolean, composing: Boolean) {
        if (active) focused[token] = composing else focused.remove(token)
    }

    internal fun push(destination: DesktopPage) {
        queueVisible = false
        if (page != destination) stack.add(destination)
    }

    internal fun back(): Boolean {
        if (queueVisible) queueVisible = false
        else if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        else return false
        return true
    }

    internal fun openOffline() {
        selectedTab = DesktopTab.LIBRARY
        offlineSection = true
    }

    fun navigateToSearch() {
        if (queueVisible || playerOpen) return
        when (selectedTab) {
            DesktopTab.ANIME -> if (page != null) return
            DesktopTab.MUSIC -> {
                if (page != null && page !is DesktopPage.Preview && page != DesktopPage.Search) return
                push(DesktopPage.Search)
            }
            else -> return
        }
        searchFocusTick++
    }

    fun navigateToSettings() { selectedTab = DesktopTab.SETTINGS }
    fun canHandleBareSpacePlaybackToggle(): Boolean = !isTextInputFocused && !isImeComposing
}
