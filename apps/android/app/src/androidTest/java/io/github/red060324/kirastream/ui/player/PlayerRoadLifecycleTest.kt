package io.github.red060324.kirastream.ui.player

import android.content.Intent
import android.os.SystemClock
import androidx.core.view.descendants
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class PlayerRoadLifecycleTest : PlayerRoadHarness() {
    private fun enterAndReturn(withPicker: Boolean) {
        val host = activity
        val tag = main { player.currentMediaItem }
        var lateClick: (() -> Boolean)? = null
        if (withPicker) {
            switchTo(size = 3)
            await("open picker") { hasText("切换到线路 2") }
            lateClick = ui.onNode(androidx.compose.ui.test.hasText("第1集") and hasAnyAncestor(isDialog()))
                .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
            assertTrue(main { host.enterPlayerPip(player) })
        } else icon("画中画").performClick()
        await("system PiP") { main { host.isInPictureInPictureMode } }
        val video = main { (host.window.decorView as android.view.ViewGroup).let { root ->
            root.descendants.filterIsInstance<androidx.media3.ui.PlayerView>().first()
        } }
        // A PiP Activity is PAUSED. The test rule doesn't pump its Compose roots.
        repeat(10) {
            main { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            ui.mainClock.advanceTimeBy(64)
            SystemClock.sleep(100)
        }
        capture(if (withPicker) "pip-picker" else "pip-button")
        val fillsWindow = main { video.height == host.window.decorView.height && video.width == host.window.decorView.width }
        main {
            host.startActivity(Intent(host.intent).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        await("leave PiP") { main { !host.isInPictureInPictureMode } }
        ui.waitForIdle()
        assertFalse(hasText("切换到线路 2"))
        lateClick?.let { action ->
            main { action() }
            ui.waitForIdle()
            assertFalse(hasText("切换到线路 2"))
        }
        assertEquals(listOf(4205L), fixture.lookups)
        assertSame(tag, main { player.currentMediaItem })
        assertTrue("PiP must show only the video", fillsWindow)
        assertEquals(listOf("0/4"), fixture.resolves)
    }

    @Test fun realPipDismissesPickerAndNormalButtonStillWorks() {
        show(fixture.launch(listOf(fixture.a, fixture.a.take(3))))
        ready("0/4")
        enterAndReturn(withPicker = true)
        enterAndReturn(withPicker = false)
    }

    @Test fun autoplayDismissesPickerAndExitClosesStream() {
        show(fixture.launch(listOf(fixture.a, fixture.a.take(3))))
        ready("0/4")
        switchTo(size = 3)
        await("picker") { hasText("切换到线路 2") }
        val oldClick = ui.onNode(androidx.compose.ui.test.hasText("第1集") and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        main { player.seekTo(player.duration - 550) }
        ready("0/5")
        assertFalse(hasText("切换到线路 2"))
        main { oldClick() }
        ui.waitForIdle()
        assertEquals(listOf("0/4", "0/5"), fixture.resolves)
        switchTo(size = 3)
        await("picker") { hasText("切换到线路 2") }
        val late = ui.onNode(androidx.compose.ui.test.hasText("第2集") and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        val previous = main { player }
        unmount()
        main { late() }
        await("socket teardown") { fixture.connections.isEmpty() }
        assertEquals(Player.STATE_IDLE, main { previous.playbackState })
        assertEquals(listOf("0/4", "0/5"), fixture.resolves)
    }

    @Test fun aLateLookupCannotInterruptANewerChoice() {
        val latch = CompletableDeferred<Unit>()
        fixture.beforeLookup = {
            if (fixture.lookups.size == 1) withContext(NonCancellable) { latch.await() }
        }
        show()
        switchTo()
        ready("1/5")
        switchTo(0, 7)
        ready("0/4")
        val active = main { player.currentMediaItem }
        main { latch.complete(Unit) }
        ui.waitForIdle()
        assertTrue(main { player.isPlaying })
        assertSame(active, main { player.currentMediaItem })
        assertEquals(listOf("1/5", "0/4"), fixture.resolves)
        assertFalse(hasText("重试"))
    }

    @Test fun missingInitialSourceThenSameEpisodeRestoresVerifiedTarget() {
        fixture.failed += "0/4"
        show(fixture.launch().copy(initialPositionMs = 420_000))
        await("failed A") { hasText("重试") }
        assertTrue(history.historyFlow.value.isEmpty())
        assertTrue(fixture.saved.isEmpty())
        tap("切换下一线路")
        ready("1/5")
        await("target frame") { main { player.currentPosition in 420_000..432_000 && player.isPlaying } }
        await("confirmed once") { hasText("已为你续播至上次进度") }
        capture("resume")
        await("cloud after frame", 15_000) { fixture.saved.isNotEmpty() }
        assertTrue(fixture.saved.all { it.episodeId == 4205L && it.positionMs >= 420_000 })
        assertTrue(history.historyFlow.value.single().positionMs >= 420_000)
    }

    private fun seedPendingResume() {
        history.recordWatchProgress(
            bgmId = 42, title = "星空漫游", coverUrl = "", episodeIndex = 4, episodeTitle = "第5集",
            positionMs = 420_000, durationMs = 485_000, ruleName = "本地测试", detailUrl = "", roadIndex = 0,
        )
        fixture.failed += "0/4"
    }

    private fun leaveAndCheckNoWrites() {
        val original = history.historyFlow.value.single()
        assertEquals(420_000L, original.positionMs)
        assertEquals(0, original.roadIndex)
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            assertEquals(Lifecycle.State.CREATED, scenario.state)
            assertEquals(original, history.historyFlow.value.single())
            assertTrue(fixture.saved.isEmpty())
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        ui.waitForIdle()
        assertFalse(hasText("已为你续播至上次进度"))
        assertEquals(original, history.historyFlow.value.single())
        assertTrue(fixture.saved.isEmpty())
        assertEquals(listOf("0/4", "1/5"), fixture.resolves)
    }

    @Test fun shortHlsEndsBeforeResumeFrameWithoutSavingOrAutoplayEvenWhenStopped() {
        seedPendingResume()
        show(fixture.launch(hls = true).copy(initialPositionMs = 420_000))
        await("failed A") { hasText("重试") }
        tap("切换下一线路")
        await("B shorter than resume position") { hasText("当前线路无法恢复上次进度，请重试或切换线路") }
        assertTrue(main { !player.isPlaying && !player.playWhenReady })
        assertTrue(fixture.requests.any { it.endsWith("/5.ts") })
        ui.mainClock.advanceTimeBy(10_100)
        leaveAndCheckNoWrites()
    }

    @Test fun failedSameEpisodeThenRetryTargetsOriginalPositionAcrossRealActivityStop() {
        seedPendingResume()
        fixture.failed += "1/5"
        show(fixture.launch().copy(initialPositionMs = 420_000))
        await("failed A") { hasText("重试") }
        tap("切换下一线路")
        await("failed B") { fixture.resolves.last() == "1/5" && hasText("重试") }
        ui.mainClock.advanceTimeBy(10_100)
        leaveAndCheckNoWrites()
        fixture.failed.clear()
        tap("重试")
        ready("1/5")
        await("target frame after B retry") { main { player.currentPosition in 420_000..432_000 && player.isPlaying } }
        await("resume notification") { hasText("已为你续播至上次进度") }
        ui.mainClock.advanceTimeBy(10_100)
        await("new progress") { fixture.saved.isNotEmpty() }
        val latest = history.historyFlow.value.single()
        assertEquals(1, latest.roadIndex)
        assertEquals(5, latest.episodeIndex)
        assertTrue(latest.positionMs >= 420_000)
        assertTrue(fixture.saved.all { it.episodeId == 4205L && it.positionMs >= 420_000 })
        assertEquals(listOf("0/4", "1/5", "1/5"), fixture.resolves)
    }

    @Test fun explicitDuplicateDoesNotInheritStartupTarget() {
        fixture.failed += "0/4"
        val duplicates = listOf("EP5", "第5集", "EP6")
        show(fixture.launch(listOf(fixture.a, duplicates)).copy(initialPositionMs = 420_000))
        await("failed A") { hasText("重试") }
        tap("切换下一线路")
        await("manual") { hasText("切换到线路 2") }
        ui.onNode(androidx.compose.ui.test.hasText("第5集") and hasAnyAncestor(isDialog())).performClick()
        ready("1/1")
        assertEquals(listOf("0/4", "1/1"), fixture.resolves)
        assertTrue(main { player.currentPosition < 20_000 })
        assertFalse(hasText("已为你续播至上次进度"))
    }
}
