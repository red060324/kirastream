package io.github.red060324.kirastream.desktop.macos

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities

class MacOsFilePickerAdapterTest {
    @Test
    fun `ownerless picker keeps the EDT free, rejects double clicks and disposes on cancellation`() = runBlocking {
        Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        val calls = AtomicInteger()
        val opened = CompletableDeferred<Unit>()
        val dismissed = CountDownLatch(1)
        val picker = MacOsFilePickerAdapter { title ->
            assertFalse(SwingUtilities.isEventDispatchThread())
            val first = calls.incrementAndGet() == 1
            object : FileDialog(null as Frame?, title, LOAD) {
                override fun setVisible(value: Boolean) {
                    if (!value) return
                    assertNull(owner)
                    assertFalse(SwingUtilities.isEventDispatchThread())
                    assertTrue(filenameFilter.accept(File("."), "example.JS"))
                    assertFalse(filenameFilter.accept(File("."), "example.mp3"))
                    if (first) {
                        opened.complete(Unit)
                        assertTrue(dismissed.await(4, TimeUnit.SECONDS))
                    }
                }

                override fun dispose() {
                    if (SwingUtilities.isEventDispatchThread()) dismissed.countDown()
                    super.dispose()
                }
            }
        }
        val first = launch { picker.pickFile("选择音源", listOf("js")) }
        withTimeout(3_000) { opened.await() }
        assertNull(picker.pickFile("重复", listOf("js")))
        assertEquals(1, calls.get())
        withTimeout(3_000) { first.cancelAndJoin() }
        assertEquals(0L, dismissed.count)
        assertNull(picker.pickFile("重试", listOf("js")))
        assertEquals(2, calls.get())
    }
}
