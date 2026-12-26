package io.github.red060324.kirastream.desktop.windows

import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.port.DesktopTrayPort
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicBoolean

enum class WindowCloseAction {
    MINIMIZE_TO_TRAY,
    EXIT_COMPLETELY,
}

/**
 * Windows system tray adapter powered by JDK 17 `java.awt.SystemTray`.
 *
 * Confirmed Phase 1 behavior (`U-5`):
 * - When the OS supports system tray: clicking main window `X` defaults to minimizing to tray
 *   so background music keeps playing; right-click menu offers Play/Pause, Previous, Next,
 *   Show/Hide Main Window, and Complete Exit.
 * - When system tray is NOT supported (headless/restricted environment): clicking `X` forces
 *   complete shutdown & exit so the window can NEVER become unreachable.
 */
class WindowsTrayAdapter(
    private val onToggleWindowVisibility: () -> Unit,
    private val onMediaCommand: (DesktopRemoteCommand) -> Unit,
    private val onExitCompletely: () -> Unit,
    traySupportedOverride: Boolean? = null,
) : DesktopTrayPort {

    private val released = AtomicBoolean(false)
    private var trayIcon: TrayIcon? = null

    val isTrayAttached: Boolean
        get() = trayIcon != null

    override val closeToTrayEnabled: Boolean

    init {
        val supported = traySupportedOverride ?: (!GraphicsEnvironment.isHeadless() && runCatching {
            SystemTray.isSupported()
        }.getOrDefault(false))

        if (supported && traySupportedOverride == null) {
            val attached = runCatching { attachNativeTrayIcon() }.getOrDefault(false)
            closeToTrayEnabled = attached
        } else {
            closeToTrayEnabled = supported
        }
    }

    fun resolveWindowCloseAction(): WindowCloseAction =
        if (closeToTrayEnabled && !released.get()) {
            WindowCloseAction.MINIMIZE_TO_TRAY
        } else {
            WindowCloseAction.EXIT_COMPLETELY
        }

    override fun updateTooltip(text: String) {
        if (released.get()) return
        runCatching {
            trayIcon?.toolTip = text.take(120)
        }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        val icon = trayIcon
        trayIcon = null
        if (icon != null) {
            runCatching { SystemTray.getSystemTray().remove(icon) }
        }
    }

    private fun attachNativeTrayIcon(): Boolean {
        val tray = SystemTray.getSystemTray()
        val popup = PopupMenu().apply {
            add(MenuItem("显示 / 隐藏主窗口").apply { addActionListener { onToggleWindowVisibility() } })
            addSeparator()
            add(MenuItem("播放 / 暂停").apply { addActionListener { onMediaCommand(DesktopRemoteCommand.TogglePlayPause) } })
            add(MenuItem("上一首").apply { addActionListener { onMediaCommand(DesktopRemoteCommand.PreviousTrack) } })
            add(MenuItem("下一首").apply { addActionListener { onMediaCommand(DesktopRemoteCommand.NextTrack) } })
            addSeparator()
            add(MenuItem("彻底退出").apply { addActionListener { onExitCompletely() } })
        }
        val icon = TrayIcon(createTrayImage(), "KiraStream", popup).apply {
            isImageAutoSize = true
            addActionListener { onToggleWindowVisibility() }
        }
        tray.add(icon)
        trayIcon = icon
        return true
    }

    companion object {
        fun createTrayImage(): Image {
            val img = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.color = Color(0x5B, 0x6C, 0xF9)
                g.fillRoundRect(2, 2, 28, 28, 8, 8)
                g.color = Color.WHITE
                val xs = intArrayOf(12, 12, 24)
                val ys = intArrayOf(9, 23, 16)
                g.fillPolygon(xs, ys, 3)
            } finally {
                g.dispose()
            }
            return img
        }
    }
}
