package io.github.red060324.kirastream.ui.player

import androidx.compose.ui.test.assertIsDisplayed
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.red060324.kirastream.core.metrics.OperationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class PlayerRoadRaceTest : PlayerRoadHarness() {
    // Stall the first A lookup AND the B result after runForeground has released its lock.
    // Neither old job may stop, replace or save the newest A when it finally returns.
    private fun lateResults(fail: Boolean) {
        val release = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val returned = mutableListOf<String>()
        suspend fun block(stage: String) = withContext(NonCancellable) {
            release.await()
            returned += stage
            if (fail) error("late $stage")
        }
        fixture.beforeLookup = { if (fixture.lookups.size == 1) block("lookup") }
        fixture.afterResolve = {
            if (it == "1/5") {
                waiting.complete(Unit)
                block("sniff")
            }
        }
        try {
            show()
            switchTo()
            await("result outside mutex") { waiting.isCompleted }
            assertFalse(app.sniffPriorityCoordinator.isForegroundActive())
            switchTo(0, 7)
            ready("0/4")
            val changes = mutableListOf<String>()
            val current = main {
                player.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { changes += "item" }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_IDLE) changes += "stop"
                    }
                })
                player.currentMediaItem
            }
            main { release.complete(Unit) }
            await("both returned") { main { returned.size == 2 } }
            ui.waitForIdle()
            assertFalse(hasText("重试"))
            assertEquals(OperationResult.INTERRUPTED, timings.snapshot().single().result)
            assertTrue(history.historyFlow.value.isEmpty())
            assertTrue(fixture.saved.isEmpty())
            assertEquals(listOf("1/5", "0/4"), fixture.resolves)
            assertTrue(fixture.requests.none { it.startsWith("/1/5/") })
            assertSame(current, main { player.currentMediaItem })
            assertTrue(main { changes.isEmpty() && player.isPlaying })
            ui.mainClock.advanceTimeBy(10_100)
            await("newest only") { fixture.saved.isNotEmpty() }
            assertEquals(0, history.historyFlow.value.first().roadIndex)
            assertEquals(4, history.historyFlow.value.first().episodeIndex)
            assertTrue(fixture.saved.all { it.episodeId == 4205L && it.positionMs > 0L })
        } finally {
            main { release.complete(Unit) }
        }
    }

    @Test fun staleLookupAndSniffSuccess() = lateResults(fail = false)
    @Test fun staleLookupAndSniffExceptions() = lateResults(fail = true)

    @Test fun switchingAwayCancelsAnInFlightForegroundSniffAndReleasesTheSharedLock() {
        val coordinator = app.sniffPriorityCoordinator
        val acquired = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        fixture.beforeResolve = { id ->
            if (id == "1/5") {
                coordinator.runForeground {
                    acquired.complete(Unit)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
            }
        }
        show()
        ready("0/4")
        switchTo()
        await("B holds foreground mutex") { acquired.isCompleted && coordinator.isForegroundActive() }
        switchTo(0, 7)
        ready("0/4")
        assertTrue(cancelled.isCompleted)
        assertFalse(coordinator.isForegroundActive())
        assertEquals(listOf("0/4", "1/5", "0/4"), fixture.resolves)
        assertTrue(fixture.requests.none { it.startsWith("/1/5/") })
        assertFalse(hasText("重试"))
    }

    @Test fun realForbiddenStreamExhaustsFallbackThenSwitchesToCorrectRoad() {
        fixture.forbidden += "/0/4/5.mp4"
        show(fixture.launch(listOf(fixture.a, emptyList(), fixture.b, fixture.a)))
        await("Media3 HTTP error", 25_000) { hasText("切换下一线路") }
        assertEquals(OperationResult.FAILURE, timings.snapshot().single().result)
        assertEquals(listOf("0/4"), fixture.resolves)
        assertTrue(fixture.requests.count { it == "/0/4/5.mp4" } >= 2)
        capture("new-error")
        tap("切换下一线路")
        ready("2/5")
        text("EP5 · 本地测试").assertIsDisplayed()
        capture("new-error-matched")
        assertEquals(listOf("0/4", "2/5"), fixture.resolves)
        assertEquals(OperationResult.FAILURE, timings.snapshot().single().result)
    }

    @Test fun onlyTheLatestMediaCanShowAnErrorAndRetry() {
        show()
        ready("0/4")
        await("verified first frame") { timings.snapshot().isNotEmpty() }
        assertEquals(OperationResult.SUCCESS, timings.snapshot().single().result)
        switchTo()
        ready("1/5")
        fixture.forbidden += "/0/4/5.mp4"
        switchTo(0, 7)
        await("current error", 25_000) { hasText("重试") }
        fixture.forbidden.clear()
        tap("重试")
        ready("0/4")
        assertEquals(listOf("0/4", "1/5", "0/4", "0/4"), fixture.resolves)
        assertEquals(OperationResult.SUCCESS, timings.snapshot().single().result)
    }
}
