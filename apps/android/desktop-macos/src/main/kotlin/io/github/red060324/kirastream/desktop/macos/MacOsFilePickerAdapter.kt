package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.desktop.shared.port.DesktopFilePickerPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.coroutines.resume

internal class MacOsFilePickerAdapter(
    private val createDialog: (String) -> FileDialog = { FileDialog(null as Frame?, it, FileDialog.LOAD) },
) : DesktopFilePickerPort {
    private val showing = AtomicBoolean()

    override suspend fun pickFile(title: String, allowedExtensions: List<String>): Path? {
        if (!showing.compareAndSet(false, true)) return null
        try {
            // The native modal call waits for dismissal. Never hold the Compose/AWT thread here.
            return withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { continuation ->
                    val picker = createDialog(title)
                    try {
                        picker.setFilenameFilter { _, name ->
                            allowedExtensions.isEmpty() || allowedExtensions.any {
                                name.endsWith(".${it.trimStart('.')}", ignoreCase = true)
                            }
                        }
                        continuation.invokeOnCancellation { SwingUtilities.invokeLater { picker.dispose() } }
                        if (continuation.isActive) picker.isVisible = true
                        if (continuation.isActive) continuation.resume(picker.files.firstOrNull()?.toPath())
                    } finally {
                        picker.dispose()
                    }
                }
            }
        } finally {
            showing.set(false)
        }
    }
}
