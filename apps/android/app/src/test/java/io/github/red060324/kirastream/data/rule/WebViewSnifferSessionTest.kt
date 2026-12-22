package io.github.red060324.kirastream.data.rule

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WebViewSnifferSessionTest {
    private fun session() = ActiveSniffSession(File("."), "https://example.invalid/episode", false, "", "test")

    @Test
    fun callbacksCannotMoveFromOldPageToNewSelection() = runBlocking {
        val callbacks = listOf<(KiraSniffJsBridge) -> Unit>(
            { it.onM3u8Found("https://example.invalid/old.m3u8", "GET", null) },
            { it.onVideoFound("https://example.invalid/old.mp4") },
            { it.onIframeFound("https://example.invalid/player?url=https://example.invalid/old.mp4") },
        )
        for (send in callbacks) {
            val a = session()
            val bridge = KiraSniffJsBridge(a)
            a.deferred.cancel()
            val b = session()
            val current = KiraSniffJsBridge(b)
            send(bridge)
            assertFalse(b.deferred.isCompleted)
            current.onVideoFound("https://example.invalid/current.mp4")
            send(bridge)
            assertEquals("https://example.invalid/current.mp4", b.deferred.await().streamUrl)
        }
    }
}
