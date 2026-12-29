package io.github.red060324.kirastream.ui.player

import androidx.compose.ui.geometry.Offset
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerInteractionPoliciesTest {

    // ---- 1. Fullscreen Episode Drawer policies & session ownership ----

    @Test
    fun drawerAvailabilityAndRoadSwitchEligibility() {
        val ep = RuleEpisode("EP1", "https://example.invalid/1")
        val singleRoad = listOf(RuleChapterRoad("R1", listOf(ep)))
        val withEmptyRoad = listOf(RuleChapterRoad("R1", listOf(ep)), RuleChapterRoad("R2", emptyList()))
        val twoRoads = listOf(RuleChapterRoad("R1", listOf(ep)), RuleChapterRoad("R2", listOf(ep)))

        assertTrue(canOpenEpisodeDrawer(hasRule = true, isOfflinePlayback = false, roads = singleRoad, activeRoadIndex = 0))
        assertFalse(canSwitchRoadInDrawer(canSwitch = false, roads = singleRoad))
        assertTrue(canOpenEpisodeDrawer(hasRule = true, isOfflinePlayback = false, roads = withEmptyRoad, activeRoadIndex = 0))
        assertFalse(canSwitchRoadInDrawer(canSwitch = true, roads = withEmptyRoad))
        assertTrue(canSwitchRoadInDrawer(canSwitch = true, roads = twoRoads))
        assertFalse(canOpenEpisodeDrawer(hasRule = false, isOfflinePlayback = false, roads = twoRoads, activeRoadIndex = 0))
        assertFalse(canOpenEpisodeDrawer(hasRule = true, isOfflinePlayback = true, roads = twoRoads, activeRoadIndex = 0))
        assertFalse(canOpenEpisodeDrawer(hasRule = true, isOfflinePlayback = false, roads = emptyList(), activeRoadIndex = 0))
    }

    @Test
    fun drawerClosingMidFlightCancelsOnlyItsOwnPendingMatchAndReopenIgnoresStaleResult() = runTest {
        val queue = ArrayDeque<Runnable>()
        val pausedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queue.addLast(block)
            }
        }
        val a = (1..7).map { "第${it}集" }
        val b = listOf("SP1", "EP1", "EP2", "EP3", "EP4", "EP5", "EP7", "EP6")
        val payload = PlaybackLaunchPayload(
            bgmId = 42,
            episodeId = 4205,
            initialEpisodeIndex = 4,
            rule = KazumiRule(name = "local", baseURL = "https://example.invalid/"),
            roads = listOf(a, b).mapIndexed { r, labels ->
                RuleChapterRoad("R$r", labels.mapIndexed { i, t -> RuleEpisode(t, "$r/$i") })
            },
            catalogEpisodes = (1..8).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") },
        )
        val selection = PlayerSelection(payload, this, pausedDispatcher)
        val origin = selection.request
        val session1 = 1L
        val session2 = 2L

        selection.switch(origin, 1, ownerTag = session1)
        runCurrent()
        assertNotNull(selection.choice)
        assertEquals(session1, selection.choice?.ownerTag)

        // Drawer closes before match completes -> cancels session1 choice.
        selection.cancelChoicesForOwner(session1)
        assertNull(selection.choice)

        // Even if queued worker runs afterwards, it cannot commit or open a picker.
        while (queue.isNotEmpty()) queue.removeFirst().run()
        advanceUntilIdle()
        assertSame(origin, selection.request)
        assertNull(selection.choice)

        // Reopened drawer with session2 starts cleanly and commits when released.
        selection.switch(origin, 1, ownerTag = session2)
        runCurrent()
        while (queue.isNotEmpty()) queue.removeFirst().run()
        advanceUntilIdle()
        assertEquals("1/5", selection.request.episode?.url)
    }

    // ---- 2. Hold Temporary Speed (2.0x) ----

    @Test
    fun holdSpeedAllFiveTiersPlusHighDefault3xAndStaleReleaseProtection() {
        // 0.75, 1.0, 1.25, 1.5 accelerate to 2.0 and restore exact original speed.
        for (tier in listOf(0.75f, 1.0f, 1.25f, 1.5f)) {
            val coord = RoadPlaybackCoordinator(initialUserSpeed = tier)
            assertEquals(2.0f, coord.beginHoldSpeed(pressId = 1L, requestSerial = 0L, eligible = true))
            assertTrue(coord.isHoldSpeedActive)
            assertEquals(tier, coord.userSpeed)
            assertEquals(tier, coord.endHoldSpeed(pressId = 1L))
            assertFalse(coord.isHoldSpeedActive)
        }

        // 2.0x and 3.0x (high saved default): zero speed writes, zero hint.
        for (high in listOf(2.0f, 3.0f)) {
            val coord = RoadPlaybackCoordinator(initialUserSpeed = high)
            assertNull(coord.beginHoldSpeed(pressId = 1L, requestSerial = 0L, eligible = true))
            assertFalse(coord.isHoldSpeedActive)
            assertEquals(high, coord.effectiveSpeed)
        }

        // Counterexample V-3.b: 1.25x hold -> cancel -> user selects 1.5x -> stale press-1 release ignored!
        val coord = RoadPlaybackCoordinator(initialUserSpeed = 1.25f)
        assertEquals(2.0f, coord.beginHoldSpeed(pressId = 10L, requestSerial = 0L, eligible = true))
        assertEquals(1.25f, coord.cancelHoldSpeed())
        assertEquals(1.5f, coord.selectUserSpeed(1.5f))
        assertNull(coord.endHoldSpeed(pressId = 10L))
        assertEquals(1.5f, coord.userSpeed)
        assertEquals(1.5f, coord.effectiveSpeed)
    }

    // ---- 3. Unified Gesture State Machine (Double-Tap Seek + Hold Speed + Drag + Lock Interrupt) ----

    private class RecordingCallbacks(
        private val coordinator: RoadPlaybackCoordinator = RoadPlaybackCoordinator(1.25f),
    ) : PlayerGestureCallbacks {
        var toggles = 0
        val doubleTaps = mutableListOf<TapZone>()
        val holdStarts = mutableListOf<Long>()
        val holdEnds = mutableListOf<Long>()
        val horizontalCommits = mutableListOf<Long>()
        var horizontalCancels = 0
        val verticalDrags = mutableListOf<Boolean>()

        override fun onToggleControls() { toggles++ }
        override fun onDoubleTapSeek(zone: TapZone) { doubleTaps += zone }
        override fun onHoldSpeedStart(pressId: Long, requestSerial: Long): Boolean {
            val applied = coordinator.beginHoldSpeed(pressId, requestSerial, eligible = true)
            if (applied != null) holdStarts += pressId
            return applied != null
        }
        override fun onHoldSpeedEnd(pressId: Long) {
            if (coordinator.endHoldSpeed(pressId) != null) holdEnds += pressId
        }
        override fun onHorizontalDragDelta(accumulatedSeekMs: Long) {}
        override fun onHorizontalDragCommit(accumulatedSeekMs: Long, requestSerial: Long) {
            horizontalCommits += accumulatedSeekMs
        }
        override fun onHorizontalDragCancel() { horizontalCancels++ }
        override fun onVerticalDrag(isLeftHalf: Boolean, dragDeltaY: Float, viewportHeight: Float) {
            verticalDrags += isLeftHalf
        }
    }

    private val defaultConfig = GestureConfig(
        longPressTimeoutMs = 400L,
        doubleTapTimeoutMs = 300L,
        touchSlopPx = 16f,
        doubleTapSlopPx = 100f,
    )

    @Test
    fun doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation() {
        // Exact 1/3 and 2/3 boundaries belong to CENTER.
        assertEquals(TapZone.LEFT, classifyTapZone(299.9f, 900f))
        assertEquals(TapZone.CENTER, classifyTapZone(300f, 900f))
        assertEquals(TapZone.CENTER, classifyTapZone(600f, 900f))
        assertEquals(TapZone.RIGHT, classifyTapZone(600.1f, 900f))

        // Endpoints and invalid media rules.
        assertEquals(0L, computeDoubleTapSeekTarget(TapZone.LEFT, 4_000L, 120_000L, true))
        assertEquals("◀ 00:00", formatDoubleTapFeedback(TapZone.LEFT, 0L))
        assertEquals(120_000L, computeDoubleTapSeekTarget(TapZone.RIGHT, 116_000L, 120_000L, true))
        assertEquals("02:00 ▶", formatDoubleTapFeedback(TapZone.RIGHT, 120_000L))
        assertNull(computeDoubleTapSeekTarget(TapZone.LEFT, 0L, 120_000L, true))
        assertNull(computeDoubleTapSeekTarget(TapZone.RIGHT, 120_000L, 120_000L, true))
        assertNull(computeDoubleTapSeekTarget(TapZone.RIGHT, 50_000L, 0L, true))
        assertNull(computeDoubleTapSeekTarget(TapZone.RIGHT, 50_000L, 120_000L, false))

        // Valid pair + 3rd tap must wait and trigger single toggle (no accumulation).
        val cb = RecordingCallbacks()
        val sm = PlayerGestureStateMachine(defaultConfig, cb)
        sm.onPointerDown(1, Offset(100f, 200f), 0, 900f, 500f, 1, true, 1)
        val up1 = sm.onPointerUp(1, 50, 1, true, 0)
        assertNotNull(up1.armDoubleTapToken)
        sm.onPointerDown(2, Offset(120f, 210f), 150, 900f, 500f, 1, true, 1)
        sm.onPointerUp(2, 200, 1, true, 0)
        assertEquals(listOf(TapZone.LEFT), cb.doubleTaps)
        assertEquals(0, cb.toggles)

        // 3rd tap immediately after pair starts fresh -> waits timeout -> single toggle.
        sm.onPointerDown(3, Offset(120f, 210f), 250, 900f, 500f, 1, true, 1)
        val up3 = sm.onPointerUp(3, 280, 1, true, 0)
        assertNotNull(up3.armDoubleTapToken)
        assertEquals(listOf(TapZone.LEFT), cb.doubleTaps)
        sm.onDoubleTapTimeout(up3.armDoubleTapToken!!, 1)
        assertEquals(1, cb.toggles)

        // Beyond doubleTapSlop on same side -> zero seek, two independent single-taps.
        val cbSlop = RecordingCallbacks()
        val smSlop = PlayerGestureStateMachine(defaultConfig, cbSlop)
        smSlop.onPointerDown(1, Offset(50f, 50f), 0, 900f, 500f, 1, true, 1)
        smSlop.onPointerUp(1, 40, 1, true, 0)
        smSlop.onPointerDown(2, Offset(50f, 250f), 120, 900f, 500f, 1, true, 1) // 200px > 100px
        val upSlop2 = smSlop.onPointerUp(2, 160, 1, true, 0)
        assertEquals(1, cbSlop.toggles) // Tap 1 flushed immediately
        smSlop.onDoubleTapTimeout(upSlop2.armDoubleTapToken!!, 1)
        assertEquals(2, cbSlop.toggles)
        assertTrue(cbSlop.doubleTaps.isEmpty())

        // Exact 1/3 boundary -> immediate center toggles, zero seeks.
        val cbBoundary = RecordingCallbacks()
        val smBoundary = PlayerGestureStateMachine(defaultConfig, cbBoundary)
        smBoundary.onPointerDown(1, Offset(300f, 200f), 0, 900f, 500f, 1, true, 1)
        val boundaryUp = smBoundary.onPointerUp(1, 30, 1, true, 0)
        assertNull(boundaryUp.armDoubleTapToken)
        assertEquals(1, cbBoundary.toggles)
        assertTrue(cbBoundary.doubleTaps.isEmpty())
    }

    @Test
    fun gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag() {
        // Second tap held past long-press timeout -> neither seek nor hold-speed.
        val cb = RecordingCallbacks()
        val sm = PlayerGestureStateMachine(defaultConfig, cb)
        sm.onPointerDown(1, Offset(800f, 200f), 0, 900f, 500f, 1, true, 1)
        sm.onPointerUp(1, 40, 1, true, 0)
        val down2 = sm.onPointerDown(2, Offset(805f, 200f), 120, 900f, 500f, 1, true, 1)
        sm.onLongPressTimeout(down2.armLongPressToken!!, 1, canHoldSpeed = true)
        sm.onPointerUp(2, 600, 1, true, 0)
        assertTrue(cb.doubleTaps.isEmpty())
        assertTrue(cb.holdStarts.isEmpty())
        assertEquals(0, cb.toggles)

        // Hold-speed moving out of bounds terminates immediately; moving inside bounds does NOT start drag.
        val cbHold = RecordingCallbacks()
        val smHold = PlayerGestureStateMachine(defaultConfig, cbHold)
        val d = smHold.onPointerDown(1, Offset(450f, 250f), 0, 900f, 500f, 0, true, 1)
        smHold.onLongPressTimeout(d.armLongPressToken!!, 0, canHoldSpeed = true)
        assertEquals(1, cbHold.holdStarts.size)
        smHold.onPointerMove(1, Offset(550f, 250f), 900f, 500f, 1)
        assertTrue(cbHold.horizontalCommits.isEmpty())
        assertTrue(cbHold.holdEnds.isEmpty())
        smHold.onPointerMove(1, Offset(-5f, 250f), 900f, 500f, 1) // left bounds
        assertEquals(1, cbHold.holdEnds.size)

        // Multi-touch / touch-lock external interrupt aborts in-flight horizontal drag with zero seek.
        val cbDrag = RecordingCallbacks()
        val smDrag = PlayerGestureStateMachine(defaultConfig, cbDrag)
        smDrag.onPointerDown(1, Offset(200f, 250f), 0, 900f, 500f, 1, true, 1)
        smDrag.onPointerMove(1, Offset(350f, 250f), 900f, 500f, 1)
        smDrag.onExternalInterrupt()
        smDrag.onPointerUp(1, 200, 1, true, 0)
        assertTrue(cbDrag.horizontalCommits.isEmpty())
        assertEquals(1, cbDrag.horizontalCancels)

        // Request serial change between taps drops pending tap cleanly.
        val cbChange = RecordingCallbacks()
        val smChange = PlayerGestureStateMachine(defaultConfig, cbChange)
        smChange.onPointerDown(1, Offset(100f, 200f), 0, 900f, 500f, 1, true, 1)
        val pendingUp = smChange.onPointerUp(1, 40, 1, true, 0)
        smChange.onDoubleTapTimeout(pendingUp.armDoubleTapToken!!, currentRequestSerial = 2)
        assertEquals(0, cbChange.toggles)
    }

    // ---- 4. Touch Lock Lifecycle ----

    @Test
    fun touchLockAutoClearsOnlyWhenLeavingFullscreenOrErrorOrPipOrExit() {
        assertFalse(shouldClearTouchLock(fullscreen = true, inPip = false, hasError = false, isExiting = false))
        assertTrue(shouldClearTouchLock(fullscreen = false, inPip = false, hasError = false, isExiting = false))
        assertTrue(shouldClearTouchLock(fullscreen = true, inPip = true, hasError = false, isExiting = false))
        assertTrue(shouldClearTouchLock(fullscreen = true, inPip = false, hasError = true, isExiting = false))
        assertTrue(shouldClearTouchLock(fullscreen = true, inPip = false, hasError = false, isExiting = true))
    }

    // ---- 5. Slider Time Preview Session ----

    @Test
    fun sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility() {
        // V-1.c: Single ms target for 1,440,000ms * 0.35f so badge, left clock, and seek match identically.
        val target35 = sliderPreviewPositionMs(0.35f, 1_440_000L)
        assertEquals(playerClock(target35), playerClock(target35))
        assertTrue(target35 in 503_999L..504_000L)

        // V-1.a: Drag 25% -> 50% -> 75% -> normal release commits once.
        val session = SliderPreviewSession()
        val id1 = session.sessionId
        session.onPointerDown(id1)
        assertEquals(360_000L, session.onValueChange(0.25f, 1_440_000L, id1))
        assertEquals(720_000L, session.onValueChange(0.50f, 1_440_000L, id1))
        assertEquals(1_080_000L, session.onValueChange(0.75f, 1_440_000L, id1))
        assertTrue(session.isPreviewVisible)
        assertNull(session.onPointerNormalUp(id1))
        assertEquals(1_080_000L, session.onValueChangeFinished(id1))
        assertFalse(session.isPreviewVisible)

        // V-3.b: onValueChangeFinished arrives BEFORE ACTION_CANCEL -> ZERO commit!
        val id2 = session.sessionId
        session.onPointerDown(id2)
        session.onValueChange(0.60f, 1_440_000L, id2)
        assertNull(session.onValueChangeFinished(id2)) // Held awaiting proof of normal release
        session.onPointerCancel(id2)
        assertFalse(session.isPreviewVisible)
        assertNull(session.onValueChangeFinished(id2))

        // Contrast V-3.b: onValueChangeFinished arrives BEFORE normal release -> commits once on normal up!
        session.onPointerDown(id2)
        session.onValueChange(0.50f, 1_440_000L, id2)
        assertNull(session.onValueChangeFinished(id2))
        assertEquals(720_000L, session.onPointerNormalUp(id2))
        assertNull(session.onValueChangeFinished(id2))

        // V-3.a: invalidate() rejects late finished callback from old media/session.
        session.onPointerDown(id2)
        session.onValueChange(0.40f, 1_440_000L, id2)
        session.invalidate()
        assertFalse(session.isPreviewVisible)
        assertNull(session.onValueChangeFinished(id2))

        // V-4.b: Non-pointer accessibility SetProgress commits once without onPointerDown.
        val id3 = session.sessionId
        assertEquals(3_900_000L, session.onValueChange(0.50f, 7_800_000L, id3)) // 65 min of 130 min
        assertEquals("1:05:00", playerClock(3_900_000L))
        assertEquals("2:10:00", playerClock(7_800_000L))
        assertEquals(3_900_000L, session.onValueChangeFinished(id3))

        // V-2.a: Zero or unknown duration produces null/0.
        assertEquals(0L, sliderPreviewPositionMs(0.5f, 0L))
        assertNull(session.onValueChange(0.5f, 0L, id3))
    }
}
