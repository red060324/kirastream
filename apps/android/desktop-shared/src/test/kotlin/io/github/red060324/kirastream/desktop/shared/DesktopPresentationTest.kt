@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.desktop.shared.ui.anime.AnimeVideoPlayerOverlay
import io.github.red060324.kirastream.desktop.shared.ui.anime.containFrame
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Skiko 1.7.3 builds a timeout message in waitUntil but does not throw it.
internal fun ComposeUiTest.awaitUI(description: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    waitUntil(timeoutMillis = 5_000) {
        check(System.nanoTime() < deadline) { "Timed out waiting for $description" }
        predicate()
    }
}

internal fun ComposeUiTest.waitTag(tag: String) {
    awaitUI(tag) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
}

internal fun ComposeUiTest.click(tag: String) { onNodeWithTag(tag).performClick() }
internal fun ComposeUiTest.shortcut(key: Key, meta: Boolean = false) {
    onNodeWithTag("desktop_shell").performKeyInput {
        if (meta) keyDown(Key.MetaLeft)
        pressKey(key)
        if (meta) keyUp(Key.MetaLeft)
    }
}

class DesktopPresentationTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root.toPath()

    @Test
    fun `V-1a all seven seeds render in the app including pure black and persist after close`() {
        val nav = DesktopShellNavigationState(DesktopTab.SETTINGS)
        DesktopTestApp(root).use { fixture ->
            val settings = fixture.app.settingsStore
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(fixture.app, nav) }
                onNodeWithTag("sidebar_brand").assertIsDisplayed()
                for (mode in listOf("light", "dark")) {
                    click("theme_mode_$mode")
                    for (palette in DesktopThemePalette.entries) {
                        click("theme_seed_${palette.key}")
                        waitForIdle()
                        assertEquals(palette.key, settings.getThemeSeed())
                        val expected = if (mode == "light") palette.lightScheme else palette.darkScheme
                        val scheme = desktopColorScheme(settings.settingsFlow.value, false)
                        assertEquals(expected.primary, scheme.primary)
                        val pixels = onNodeWithTag("desktop_shell").captureToImage().toPixelMap()
                        assertEquals(expected.surface.toArgb(), pixels[pixels.width - 2, 4].toArgb())
                        val save = onNodeWithTag("settings_api_save_button").captureToImage().toPixelMap()
                        assertEquals(expected.primary.toArgb(), save[12, save.height / 2].toArgb())
                    }
                }
                click("theme_black")
                waitForIdle()
                val pixels = onNodeWithTag("desktop_shell").captureToImage().toPixelMap()
                assertEquals(Color.Black, pixels[1278, 4])
                onNodeWithTag("settings_manage_offline_anime").assertDoesNotExist()
                onNodeWithTag("settings_manage_offline_music").performScrollTo().performClick()
                onNodeWithTag("library_offline").assertIsSelected()
            }
        }
        DesktopTestApp(root).use {
            val settings = it.app.settingsStore.settingsFlow.value
            assertEquals("amber", settings.themeSeed)
            assertEquals("dark", settings.themeMode)
            assertEquals(Color.Black, desktopColorScheme(settings, false).surface)
        }
    }

    @Test
    fun `V-15a settings apply both stream quotas immediately and clearing music preserves anime`() {
        val nav = DesktopShellNavigationState(DesktopTab.SETTINGS)
        val domains = listOf(AnimeDomainId, MusicDomainId)
        val quota = 128L * 1024 * 1024
        DesktopTestApp(root).use { fixture ->
            val cache = fixture.app.streamCache
            domains.forEach { cache.putComplete(it, "sample", "audio/mp4", ByteArray(2048)) }
            runDesktopComposeUiTest(width = 1040, height = 740) {
                setContent { DesktopShellApp(fixture.app, nav) }
                for (domain in domains) {
                    val option = onNodeWithTag("settings_quota_${domain.value}_128")
                    option.performScrollTo().performClick()
                    awaitUI("${domain.value} quota applied") { cache.getQuotaBytes(domain, -1L) == quota }
                    awaitUI("${domain.value} quota selected") { isSelected().matches(option.fetchSemanticsNode()) }
                }
                onNodeWithTag("settings_clear_cache_music").performScrollTo().performClick()
                waitTag("settings_storage_feedback_music")
                assertEquals(0L, cache.usageBytes(MusicDomainId))
                assertTrue(cache.usageBytes(AnimeDomainId) > 0L)
            }
        }
        DesktopTestApp(root).use { f ->
            domains.forEach { assertEquals(quota, f.app.streamCache.getQuotaBytes(it, -1L)) }
        }
    }

    @Test
    fun `V-2a compact rail keyboard routing text guards and dialog disposal`() {
        val nav = DesktopShellNavigationState()
        DesktopTestApp(root).use { f ->
            val controller = f.app.musicController
            runBlocking {
                f.app.install("fixture", primary = true)
                controller.playFromQueue(listOf(song("guard")), 0)
                until { controller.uiState.value.player.state == DesktopPlaybackState.PLAYING }
            }
            runDesktopComposeUiTest(width = 720, height = 700) {
                setContent { DesktopShellApp(f.app, nav) }
                onNodeWithTag("sidebar_brand").assertDoesNotExist()
                onNodeWithTag("desktop_navigation_rail").assertWidthIsEqualTo(76.dp)
                shortcut(Key.F, meta = true)
                onNodeWithTag("anime_search_input").assertIsFocused()
                shortcut(Key.Spacebar)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                click("nav_tab_music")
                shortcut(Key.F, meta = true)
                onNodeWithTag("music_search_input").assertIsFocused()
                val first = nav.searchFocusTick
                shortcut(Key.F, meta = true)
                assertTrue(nav.searchFocusTick > first)
                shortcut(Key.Spacebar)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                click("nav_tab_settings")
                shortcut(Key.F, meta = true)
                assertEquals(DesktopTab.SETTINGS, nav.selectedTab)
                onNodeWithTag("settings_api_input").performScrollTo().performClick()
                shortcut(Key.Spacebar)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                click("nav_tab_library")
                shortcut(Key.F, meta = true)
                assertEquals(DesktopTab.LIBRARY, nav.selectedTab)
                click("playlist_create")
                onNodeWithTag("playlist_edit_input").performClick().performKeyInput { pressKey(Key.Spacebar) }
                waitForIdle()
                assertTrue(nav.isTextInputFocused)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                onNodeWithText("取消").performClick()
                waitForIdle()
                assertFalse(nav.isTextInputFocused)
                nav.isImeComposing = true
                shortcut(Key.Spacebar)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                onNodeWithTag("playlist_edit_input").assertDoesNotExist()
                nav.isImeComposing = false
                shortcut(Key.Spacebar)
                waitForIdle()
                assertFalse(nav.isTextInputFocused)
                assertEquals(DesktopPlaybackState.PAUSED, f.audio.state.value.state)
                click("mini_bar_cover")
                shortcut(Key.F, meta = true)
                onNodeWithTag("music_fullscreen").assertIsDisplayed()
                onNodeWithTag("player_lyrics").assertDoesNotExist()
                click("player_art")
                onNodeWithTag("player_lyrics").assertIsDisplayed()
                click("toggle_lyrics")
                shortcut(Key.Escape)
                onNodeWithTag("nav_tab_library").assertIsSelected()
                click("mini_bar_close")
                waitForIdle()
                onNodeWithTag("music_mini_control_bar").assertDoesNotExist()
            }
        }
    }

    @Test
    fun `focus loss from an old editor cannot clear a newer IME session`() {
        val nav = DesktopShellNavigationState()
        val a = Any()
        val b = Any()
        nav.focus(a, true, false)
        nav.focus(b, true, true)
        nav.focus(a, false, false)
        assertTrue(nav.isImeComposing)
        assertFalse(nav.canHandleBareSpacePlaybackToggle())
        nav.focus(b, false, false)
        assertTrue(nav.canHandleBareSpacePlaybackToggle())
        nav.selectedTab = DesktopTab.MUSIC
        nav.push(DesktopPage.Preview(MusicPlatform.WY, "12", "测试", "", false))
        nav.navigateToSearch()
        assertEquals(DesktopPage.Search, nav.page)
        assertTrue(nav.back())
        assertTrue(nav.page is DesktopPage.Preview)
    }
}

class DesktopVideoCanvasTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val rule = createComposeRule()

    @Test
    fun `V-5a canvas fits landscape portrait and zero frames without stretching`() {
        val bitmaps = mutableListOf<Bitmap>()
        DesktopTestApp(folder.root.toPath()).use { fixture ->
            var box by mutableStateOf(IntSize(600, 600))
            rule.setContent {
                DesktopKiraTheme(fixture.app.settingsStore.settingsFlow.value) {
                    AnimeVideoPlayerOverlay(fixture.app.animeController, Modifier.requiredSize(box.width.dp, box.height.dp))
                }
            }
            listOf(IntSize(160, 90), IntSize(120, 90), IntSize(90, 160), IntSize.Zero).forEachIndexed { i, src ->
                box = if (i == 0) IntSize(540, 620) else IntSize(850, 660)
                val bitmap = Bitmap().apply {
                    allocN32Pixels(src.width.coerceAtLeast(1), src.height.coerceAtLeast(1))
                    erase(Color.Red.toArgb())
                }
                bitmaps += bitmap
                fixture.video.currentFrame.value = DesktopVideoFrame(src.width, src.height, i.toLong(), bitmap.asComposeImageBitmap())
                rule.waitForIdle()
                val image = rule.onNodeWithTag("anime_video_canvas").captureToImage().toPixelMap()
                val w = image.width
                val h = image.height
                val expected = containFrame(src, IntSize(w, h))
                if (src == IntSize.Zero) {
                    assertEquals(Color.Black, image[w / 2, h / 2])
                } else {
                    assertEquals(Color.Red, image[w / 2, h / 2])
                    assertEquals(Color.Black, image[0, 0])
                    val renderedWidth = (0 until w).count { image[it, h / 2] == Color.Red }
                    val renderedHeight = (0 until h).count { image[w / 2, it] == Color.Red }
                    assertEquals(expected.width, renderedWidth)
                    assertEquals(expected.height, renderedHeight)
                    val scale = minOf(w.toDouble() / src.width, h.toDouble() / src.height)
                    assertTrue(kotlin.math.abs(renderedWidth - src.width * scale) < 1.0)
                    assertTrue(kotlin.math.abs(renderedHeight - src.height * scale) < 1.0)
                }
            }
            fixture.video.currentFrame.value = null
            rule.waitForIdle()
            bitmaps.forEach { it.close() }
        }
    }
}
