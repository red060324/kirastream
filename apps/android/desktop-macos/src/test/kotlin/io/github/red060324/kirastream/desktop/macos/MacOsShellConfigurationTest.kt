package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopKeyValueStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JRootPane
import javax.swing.SwingUtilities

class MacOsShellConfigurationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `API resource accepts only HTTP bases with a host and prefers a persisted override until reset`() {
        val local = "http://127.0.0.1:8080/"
        assertEquals(local, DesktopBuildConfig.apiBaseUrl(null))
        for (raw in listOf("", " ", "not-a-url", "file:///tmp", "http://:123", "https://example.test:70000",
            "https://u:p@example.test", "http://example.test?token=private", "https://invalid\\nline", "\\u123q")) {
            val value = DesktopBuildConfig.apiBaseUrl("apiBaseUrl=$raw".byteInputStream())
            assertEquals(local, value)
            assertNotEquals("http://10.0.2.2:8080/", value)
        }
        assertEquals(local, DesktopBuildConfig.apiBaseUrl("corrupt".byteInputStream()))
        val builtIn = DesktopBuildConfig.apiBaseUrl("apiBaseUrl=https://catalog.example.test/v2".byteInputStream())
        assertEquals("https://catalog.example.test/v2/", builtIn)
        val file = temp.root.toPath().resolve("settings.json")
        DesktopKeyValueStore(file).use {
            val settings = DeviceSettingsStore(it, builtIn)
            assertEquals(builtIn, settings.getApiBaseUrl())
            settings.setApiBaseUrl("http://127.0.0.1:9999")
        }
        DesktopKeyValueStore(file).use {
            val settings = DeviceSettingsStore(it, builtIn)
            assertEquals("http://127.0.0.1:9999/", settings.getApiBaseUrl())
            assertEquals(builtIn, settings.resetApiBaseUrl())
        }
        DesktopKeyValueStore(file).use { assertEquals(local, DeviceSettingsStore(it, local).getApiBaseUrl()) }
    }

    @Test
    fun `native chrome is reversible with zero insets when unsupported or in fullscreen`() {
        SwingUtilities.invokeAndWait {
            val pane = JRootPane()
            pane.putClientProperty("apple.awt.windowTitleVisible", true)
            val chrome = MacOsWindowChromeAdapter()
            var supported = true
            var running = false
            val bridge = object : WindowChromeApi {
                override fun kira_chrome_start() {
                    check(supported)
                    running = true
                }
                override fun kira_chrome_state() = if (running) 1 else 0
                override fun kira_chrome_stop() { running = false }
            }
            chrome.install(pane, bridge)
            try {
                assertTrue(running)
                assertEquals(true, pane.getClientProperty("apple.awt.fullWindowContent"))
                assertEquals(true, pane.getClientProperty("apple.awt.fullscreenable"))
                assertEquals(false, pane.getClientProperty("apple.awt.windowTitleVisible"))
                assertEquals(true, pane.getClientProperty("apple.awt.transparentTitleBar"))
                assertNull(pane.getClientProperty("apple.awt.application.appearance"))
                chrome.observe(1)
                assertTrue(chrome.titleBarTopInsetDp > 0 && chrome.captionButtonsLeadingInsetDp >= 76)
                chrome.observe(2)
                assertTrue(chrome.isNativeFullscreen.value)
                assertEquals(0f, chrome.titleBarTopInsetDp)
                assertEquals(0f, chrome.captionButtonsLeadingInsetDp)
                chrome.observe(1)
                assertFalse(chrome.isNativeFullscreen.value)
                assertTrue(chrome.titleBarTopInsetDp > 0)
            } finally {
                chrome.close()
            }
            assertFalse(running)
            assertEquals(true, pane.getClientProperty("apple.awt.windowTitleVisible"))
            assertNull(pane.getClientProperty("apple.awt.fullWindowContent"))
            supported = false
            chrome.install(pane, bridge)
            assertEquals(0f, chrome.titleBarTopInsetDp)
            assertEquals(0f, chrome.captionButtonsLeadingInsetDp)
            assertNull(pane.getClientProperty("apple.awt.transparentTitleBar"))
        }
        val main = Files.readString(Path.of("src/main/kotlin/io/github/red060324/kirastream/desktop/macos/Main.kt"))
        assertTrue(main.indexOf("LaunchedEffect(animeState.isFullscreen)") in 1 until main.indexOf("windowState.placement = "))
        assertFalse(main.substringAfter("        Window(").contains("windowState.placement ="))
        assertFalse(main.contains("com.apple.eawt"))
    }
    @Test
    fun `real AWT window restores standard chrome before peer disposal without null native properties`() {
        org.junit.Assume.assumeFalse(java.awt.GraphicsEnvironment.isHeadless())
        SwingUtilities.invokeAndWait {
            val frame = javax.swing.JFrame("KiraStream window test")
            val chrome = MacOsWindowChromeAdapter()
            var stopped = false
            val bridge = object : WindowChromeApi {
                override fun kira_chrome_start() = Unit
                override fun kira_chrome_state() = 1
                override fun kira_chrome_stop() { stopped = true }
            }
            try {
                frame.pack()
                assertTrue(frame.isDisplayable)
                val pane = frame.rootPane
                chrome.install(pane, bridge)
                chrome.observe(1)
                chrome.close()
                chrome.close()
                assertTrue(stopped)
                assertEquals(0f, chrome.titleBarTopInsetDp)
                assertEquals(false, pane.getClientProperty("apple.awt.fullWindowContent"))
                assertEquals(true, pane.getClientProperty("apple.awt.windowTitleVisible"))
                assertEquals(false, pane.getClientProperty("apple.awt.transparentTitleBar"))
            } finally {
                frame.dispose()
            }
        }
    }
}
