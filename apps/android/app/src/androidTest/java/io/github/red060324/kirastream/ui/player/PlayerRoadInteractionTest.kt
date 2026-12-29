package io.github.red060324.kirastream.ui.player

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.test.*
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test

class PlayerRoadInteractionTest : PlayerRoadHarness() {
    private val short = listOf("EP1", "EP2", "EP3")
    private fun openShort() {
        switchTo(size = short.size)
        await("picker") { hasText("切换到线路 2") }
    }

    @Test fun dismissalDoesNotSeekPausePlayOrRequestTheTarget() {
        show(fixture.launch(listOf(fixture.a, short)))
        ready("0/4")
        val tag = main { player.currentMediaItem }
        val discontinuities = mutableListOf<Int>()
        main {
            player.addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                ) { discontinuities.add(reason) }
            })
        }
        for (play in listOf(true, false)) {
            main { player.playWhenReady = play }
            if (!play) {
                await("paused") { main { !player.isPlaying } }
                SystemClock.sleep(250) // Let the playback thread acknowledge pause before sampling its clock.
            }
            for (way in 0..2) {
                val before = main { player.currentPosition }
                openShort()
                SystemClock.sleep(250)
                when (way) {
                    0 -> tap("取消")
                    1 -> {
                        val now = SystemClock.uptimeMillis()
                        for (type in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), type, 6f, 150f, 0)
                            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                        }
                    }
                    2 -> back()
                }
                await("dismiss") { !hasText("切换到线路 2") }
                main {
                    assertSame(tag, player.currentMediaItem)
                    assertEquals(play, player.playWhenReady)
                    if (play) assertTrue(player.currentPosition > before)
                    else assertEquals(before, player.currentPosition)
                }
                assertFalse(landscape())
            }
        }
        assertTrue(discontinuities.isEmpty())
        assertEquals(listOf("0/4"), fixture.resolves)
    }

    @Test fun choosingAndDismissingDoesNotCommitProgressEarly() {
        show(fixture.launch(listOf(fixture.a, short)))
        ready("0/4")
        assertTrue(history.historyFlow.value.isEmpty())
        openShort()
        assertTrue(history.historyFlow.value.isEmpty())
        tap("取消")
        ui.waitForIdle()
        assertTrue(history.historyFlow.value.isEmpty())
        assertTrue(fixture.saved.isEmpty())
        openShort()
        ui.mainClock.advanceTimeBy(10_100)
        await("original periodic snapshot") { fixture.saved.isNotEmpty() }
        assertEquals(0, history.historyFlow.value.first().roadIndex)
        assertTrue(fixture.saved.all { it.episodeId == 4205L })
        assertEquals(listOf("0/4"), fixture.resolves)
        tap("取消")
    }

    @Test fun explicitChoiceSkipsAnEarlierRoadWithTheSameEpisode() {
        show(fixture.launch(listOf(fixture.a, emptyList(), fixture.b, fixture.a)))
        ready("0/4")
        switchTo(target = 3, size = 7)
        ready("3/4")
        assertEquals(listOf("0/4", "3/4"), fixture.resolves)
        assertTrue(fixture.requests.none { it.startsWith("/2/") })
    }

    @Test fun portraitErrorAndExplicitTargetsHandleEmptyAndMissingRoads() {
        fixture.failed += "0/4"
        val missing = fixture.a.take(4) + "EP6"
        show(fixture.launch(listOf(fixture.a, emptyList(), missing, fixture.b)))
        await("portrait error") { hasText("切换下一线路") }
        icon("切换线路").performClick()
        text("线路 2 · 0 集").assertIsNotEnabled()
        tap("线路 1 · 7 集")
        assertEquals(listOf("0/4"), fixture.resolves)
        tap("切换下一线路")
        await("skips empty") { hasText("切换到线路 3") }
        assertEquals(listOf("0/4"), fixture.resolves)
        tap("取消")
        fixture.failed.clear()
        tap("第5集")
        ready("0/4")
        switchTo(3)
        ready("3/5")
        assertEquals(listOf("0/4", "0/4", "3/5"), fixture.resolves)
    }

    @Test fun errorCardWrapsPastLastEmptyRoadAndIgnoresLaunchStream() {
        fixture.failed += "1/4"
        val payload = fixture.launch(listOf(fixture.b, fixture.a, emptyList())).copy(
            initialRoadIndex = 1,
            streamUrl = "${fixture.url}wrong-launch/1.mp4",
        )
        show(payload)
        await("wrap") { hasText("切换下一线路") }
        tap("切换下一线路")
        ready("0/5")
        assertEquals(listOf("1/4", "0/5"), fixture.resolves)
        assertFalse(fixture.requests.any { "wrong-launch" in it })
    }

    @Test fun singleRoadHasNoAlternative() {
        fixture.failed += "0/4"
        show(fixture.launch(listOf(fixture.a)))
        await("single") { hasText("重试") }
        assertFalse(hasIcon("切换线路"))
        assertFalse(hasText("切换下一线路"))
        fixture.failed.clear()
        tap("重试")
        ready("0/4")
        assertEquals(listOf("0/4", "0/4"), fixture.resolves)
    }

    @Test fun noPlayableAlternativeStillAllowsRetry() {
        fixture.failed += "0/4"
        show(fixture.launch(listOf(fixture.a, emptyList())))
        await("retry") { hasText("重试") }
        text("切换下一线路").assertDoesNotExist()
        fixture.failed.clear()
        tap("重试")
        ready("0/4")
        assertEquals(listOf("0/4", "0/4"), fixture.resolves)
    }

    @Test fun targetFailureRetriesThatRowAndNotItsNeighbour() {
        fixture.failed.addAll(listOf("0/4", "1/5"))
        show()
        await("error") { hasText("切换下一线路") }
        tap("切换下一线路")
        await("target error") { fixture.resolves.last() == "1/5" && hasText("重试") }
        text("EP5 · 本地测试").assertIsDisplayed()
        fixture.failed.clear()
        tap("重试")
        ready("1/5")
        assertFalse(landscape())
        assertEquals(listOf("0/4", "1/5", "1/5"), fixture.resolves)
    }

    @Test fun errorBackClosesJustThePickerThenAllowsFullscreenRetry() {
        val gate = CompletableDeferred<Unit>()
        fixture.beforeResolve = { if (it == "0/4") gate.await() }
        fixture.failed += "0/4"
        show(fixture.launch(listOf(fixture.a, short)))
        full()
        main { gate.complete(Unit) }
        await("error") { hasText("切换下一线路") }
        tap("切换下一线路")
        await("picker") { hasText("切换到线路 2") }
        back()
        await("retry") { !hasText("切换到线路 2") }
        assertTrue(landscape())
        fixture.failed.clear()
        tap("重试")
        ready("0/4")
        assertEquals(listOf("0/4", "0/4"), fixture.resolves)
        assertTrue(landscape())
    }

    private fun longList(fullscreen: Boolean, last: Boolean) {
        val labels = (1..120).map { "候选剧集 ${it + 10}" }
        val gate = CompletableDeferred<Unit>()
        if (fullscreen) {
            fixture.beforeResolve = { if (it == "0/4") gate.await() }
            fixture.failed += "0/4"
        }
        show(fixture.launch(listOf(fixture.a, labels)))
        if (fullscreen) {
            full()
            main { gate.complete(Unit) }
            await("error") { hasText("切换下一线路") }
            tap("切换下一线路")
        } else {
            ready("0/4")
            switchTo(size = labels.size)
        }
        await("long picker") { hasText("切换到线路 2") }
        text("取消").assertIsDisplayed()
        val orientation = if (fullscreen) "landscape" else "portrait"
        if (!last) capture("long-$orientation")
        val row = if (last) labels.lastIndex else 0
        val list = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
        if (!last) list.performScrollToIndex(labels.size)
        list.performScrollToIndex(row + 1)
        text(labels[row]).assertIsDisplayed()
        text("取消").assertIsDisplayed()
        if (last) capture(if (fullscreen) "long-landscape-end" else "long-end")
        tap(labels[row])
        ready("1/$row")
        assertEquals(fullscreen, landscape())
        assertEquals(listOf("0/4", "1/$row"), fixture.resolves)
    }

    @Test fun longPortraitFirst() = longList(fullscreen = false, last = false)
    @Test fun longPortraitLast() = longList(fullscreen = false, last = true)
    @Test fun longLandscapeFirst() = longList(fullscreen = true, last = false)
    @Test fun longLandscapeLast() = longList(fullscreen = true, last = true)

    @Test fun controlsAndAutomaticNextUseTheNewRoadAndStopAtItsEnd() {
        show()
        ready("0/4")
        switchTo()
        ready("1/5")
        for (fullscreen in listOf(false, true)) {
            if (fullscreen) full()
            for ((direction, row) in listOf("上一集" to 4, "下一集" to 6)) {
                controls()
                icon(direction).performClick()
                ready("1/$row")
                controls()
                icon(if (row == 4) "下一集" else "上一集").performClick()
                ready("1/5")
                assertEquals(fullscreen, landscape())
            }
        }
        controls()
        icon("关闭弹幕").performClick()
        icon("打开弹幕").assertIsDisplayed()
        tap("1.0×")
        PLAYER_SPEEDS.forEach { speed -> ui.onAllNodesWithText("$speed×").onLast().assertIsDisplayed() }
        tap("1.5×")
        assertEquals(1.5f, main { player.playbackParameters.speed })
        main { player.seekTo(player.duration - 300) }
        ready("1/6")
        main { player.seekTo(player.duration - 300) }
        ready("1/7")
        main { player.seekTo(player.duration - 300) }
        await("end") { main { player.playbackState == Player.STATE_ENDED } }
        controls()
        icon("下一集").assertIsNotEnabled()
        assertEquals("1/7", fixture.resolves.last())
        back()
        await("portrait") { !landscape() }
        tap("SP1")
        ready("1/0")
        controls()
        icon("上一集").assertIsNotEnabled()
        back()
        await("exit") { !hasIcon("切换线路") }
    }

    @Test fun disabledAutoplayStopsOnTheSelectedRow() {
        show(auto = false)
        ready("0/4")
        switchTo()
        ready("1/5")
        main { player.seekTo(player.duration - 300) }
        await("no autoplay") { main { player.playbackState == Player.STATE_ENDED } }
        assertEquals(listOf("0/4", "1/5"), fixture.resolves)
    }
}
