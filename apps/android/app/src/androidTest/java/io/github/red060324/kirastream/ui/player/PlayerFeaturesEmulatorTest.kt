package io.github.red060324.kirastream.ui.player

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/**
 * End-to-end Android emulator instrumentation suite verifying all six approved player specs
 * against real Media3 ExoPlayer, Compose pointer dispatch, Activity lifecycle, and Watch Party WS.
 */
class PlayerFeaturesEmulatorTest : PlayerRoadHarness() {

    // ---- P0-1: 20261227-player-road-resume ----

    @Test
    fun roadResumePreservesPausedAndPlayingPositionsWithZeroTransientAutoplay() {
        show()
        ready("0/4")
        main { player.seekTo(120_000L) }
        await("seeked to 120s") { main { player.currentPosition in 118_000L..126_000L && player.isPlaying } }
        main { player.pause() }
        await("paused at 120s") { main { !player.playWhenReady && !player.isPlaying } }
        val pausedBeforeSwitch = main { player.currentPosition }

        val playWhenReadyEvents = mutableListOf<Boolean>()
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playWhenReadyEvents += playWhenReady
            }
        }
        main { player.addListener(listener) }
        try {
            switchTo()
            await("B loaded paused near target") {
                fixture.resolves.lastOrNull() == "1/5" && main {
                    player.playbackState == Player.STATE_READY &&
                        player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/1/5/") == true &&
                        abs(player.currentPosition - pausedBeforeSwitch) <= 3_000L
                }
            }
            SystemClock.sleep(300)
            assertTrue("Paused road switch must never transiently set playWhenReady=true: $playWhenReadyEvents", playWhenReadyEvents.none { it })
            assertFalse(main { player.playWhenReady })
            assertFalse(main { player.isPlaying })
            assertTrue(abs(main { player.currentPosition } - pausedBeforeSwitch) <= 3_000L)
        } finally {
            main { player.removeListener(listener) }
        }

        // Now resume playing and switch back to road A -> carries over live playing position and keeps playing.
        main { player.play() }
        await("playing on B") { main { player.isPlaying } }
        val playingBeforeSwitch = main { player.currentPosition }
        switchTo(target = 0, size = fixture.a.size)
        await("A resumed playing") {
            fixture.resolves.lastOrNull() == "0/4" && main {
                player.playbackState == Player.STATE_READY &&
                    player.isPlaying &&
                    player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/0/4/") == true &&
                    player.currentPosition >= playingBeforeSwitch - 2_000L
            }
        }
    }

    @Test
    fun roadResumeShort2sPositionNotDroppedByStartupThresholdAndBackgroundPauseOverridesPlay() {
        show()
        ready("0/4")
        main { player.seekTo(2_000L) }
        await("near 2s") { main { player.currentPosition in 1_800L..4_500L && player.isPlaying } }
        main { player.pause() }
        await("paused near 2s") { main { !player.isPlaying && !player.playWhenReady } }
        val pos2s = main { player.currentPosition }
        assertTrue("Position should be <= 5s to prove 3s startup filter is bypassed", pos2s < 5_000L)
        switchTo()
        await("B restored short pos paused") {
            fixture.resolves.lastOrNull() == "1/5" && main {
                player.playbackState == Player.STATE_READY &&
                    player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/1/5/") == true &&
                    abs(player.currentPosition - pos2s) <= 2_000L &&
                    !player.playWhenReady
            }
        }

        // Non-PiP background pause while switching road prevents late-arriving prepare from autoplaying.
        val resolveGate = CompletableDeferred<Unit>()
        fixture.beforeResolve = { id -> if (id == "0/4") resolveGate.await() }
        main { player.play() }
        await("playing B") { main { player.isPlaying } }
        switchTo(target = 0, size = fixture.a.size)
        await("resolving A blocked") { fixture.resolves.lastOrNull() == "0/4" }

        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            main { resolveGate.complete(Unit) }
            SystemClock.sleep(500)
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        await("A prepared paused after background") {
            main {
                player.playbackState == Player.STATE_READY &&
                    player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/0/4/") == true
            }
        }
        SystemClock.sleep(300)
        assertFalse("Returning from background must not auto-start playback", main { player.playWhenReady })
    }

    @Test
    fun roadResumeDeferredRoomSyncBeyondEightSecondsAppliesWithoutEchoAndAllowsLaterLocalSeek() {
        show()
        ready("0/4")
        val monitor = instrumentation.addMonitor(
            IntentFilter(Intent.ACTION_CHOOSER),
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null),
            true,
        )
        try {
            tap("一起看")
            tap("创建房间并分享邀请链接")
            await("host connected") { fixture.room.size == 1 }
            tap("选集")
            joinPeer()
            await("two playing") {
                fixture.room.size == 2 && main { players.size == 2 && players.all { it.isPlaying } }
            }
            val remote = main { players.last() }

            // Block Road B resolve for > 8s (9s) while peer pauses and seeks to 61s.
            val gate = CompletableDeferred<Unit>()
            fixture.beforeResolve = { id -> if (id == "1/5") gate.await() }
            switchTo()
            await("B resolve started") { fixture.resolves.lastOrNull() == "1/5" }

            main { remote.pause() }
            await("peer pause sent") { "pause" in fixture.commands }
            main { remote.seekTo(61_000L) }
            await("peer seek sent") { "seek" in fixture.commands }
            val commandsBeforeRelease = fixture.commands.toList()

            // Hold blocked past the 8s WatchPartySyncController deadline.
            SystemClock.sleep(9_100L)
            main { gate.complete(Unit) }

            await("host applied deferred room pause & 61s seek") {
                main {
                    player.playbackState == Player.STATE_READY &&
                        player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/1/5/") == true &&
                        !player.playWhenReady &&
                        abs(player.currentPosition - 61_000L) <= 2_500L
                }
            }
            SystemClock.sleep(600)
            assertEquals("Deferred remote apply must not echo commands back", commandsBeforeRelease, fixture.commands.toList())

            // Wait past settle window, then local manual seek broadcasts ONCE.
            SystemClock.sleep(1_200)
            main { player.seekTo(75_000L) }
            await("local seek broadcast once") { fixture.commands.size == commandsBeforeRelease.size + 1 }
            assertEquals("seek", fixture.commands.last())
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    // ---- P0-2: 20261227-player-episode-drawer ----

    @Test
    fun fullscreenEpisodeDrawerShowsEp108OnRightSelectsEp22AndHandlesRoadSwitchAndLayeredBack() {
        val longTitles = (1..120).map { "EP$it" }
        val dupRoad = listOf("EP5", "第5集", "EP6")
        val longCatalog = (1..120).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") }
        val basePayload = fixture.launch(listOf(longTitles, dupRoad), initial = 107).copy(
            episodeId = 42108,
            catalogEpisodes = longCatalog,
        )
        show(basePayload)
        ready("0/107")
        full()
        controls()
        ui.onNodeWithTag("controls_episodes_button").performClick()
        await("drawer opened") { ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isNotEmpty() }

        // V-1.a: Panel on right side; EP108 (index 107) immediately displayed & selected without scrolling.
        val panelBounds = ui.onNodeWithTag("episode_drawer_panel").getUnclippedBoundsInRoot()
        assertTrue("Drawer must be anchored on the right side", panelBounds.left.value > 200f)
        ui.onNodeWithTag("episode_drawer_item_107").assertIsDisplayed()
        assertEquals(true, ui.onNodeWithTag("episode_drawer_item_107").fetchSemanticsNode().config[SemanticsProperties.Selected])

        // Scroll to index 21 (EP22) and select -> closes drawer, loads 0/21 once, stays fullscreen!
        ui.onNodeWithTag("episode_drawer_grid").performScrollToIndex(21)
        ui.onNodeWithTag("episode_drawer_item_21").performClick()
        ready("0/21")
        assertTrue("Must remain in fullscreen after selecting episode from drawer", landscape())
        assertTrue(ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isEmpty())

        // V-3.a: Layered Back with duplicate road -> Back closes RoadPicker only, returning to drawer!
        controls()
        ui.onNodeWithTag("controls_episodes_button").performClick()
        await("drawer reopened") { ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("episode_drawer_road_button").performClick()
        tap("线路 2 · 3 集")
        await("picker opened over drawer") { hasText("切换到线路 2") }
        back()
        await("picker closed, drawer still open") {
            !hasText("切换到线路 2") && ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("0/21", fixture.resolves.last())

        // Choose second duplicate item -> closes BOTH picker and drawer, stays fullscreen!
        ui.onNodeWithTag("episode_drawer_road_button").performClick()
        tap("线路 2 · 3 集")
        await("picker reopened") { hasText("切换到线路 2") }
        ui.onNode(androidx.compose.ui.test.hasText("第5集") and hasAnyAncestor(isDialog())).performClick()
        ready("1/1")
        assertTrue(landscape())
        assertTrue(ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isEmpty())
        assertFalse(hasText("切换到线路 2"))
    }

    // ---- P1-3: 20261227-player-hold-speed ----

    @Test
    fun holdSpeedAcceleratesTo2xPersistsPast1500msAndRestores125xOnRelease() {
        show()
        ready("0/4")
        controls()
        tap("1.0×")
        tap("1.25×")
        assertEquals(1.25f, main { player.playbackParameters.speed })
        // Hide controls before testing blank-area long-press
        ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()

        // Press and hold blank area -> activates 2.0x and shows persistent "2× 加速中" pill > 1.8s.
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            down(center)
        }
        await("hold speed activated") {
            main { player.playbackParameters.speed == 2.0f } &&
                ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isNotEmpty()
        }
        val mediaBefore = main { player.currentPosition }
        val wallBefore = SystemClock.elapsedRealtime()
        SystemClock.sleep(1_900L) // > 1.5s standard HUD toast timeout
        val wallElapsed = SystemClock.elapsedRealtime() - wallBefore
        val mediaElapsed = main { player.currentPosition } - mediaBefore
        assertEquals(2.0f, main { player.playbackParameters.speed })
        assertTrue("Hold pill must still be visible past 1.5s", ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            "Media clock should advance near 2x wall clock (media=$mediaElapsed, wall=$wallElapsed)",
            mediaElapsed > (wallElapsed * 1.45).toLong(),
        )

        // Release -> immediately restores 1.25x and clears pill.
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { up() }
        await("speed restored") {
            main { player.playbackParameters.speed == 1.25f } &&
                ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isEmpty()
        }
    }

    // ---- P1-4: 20261227-player-double-seek ----

    @Test
    fun doubleTapLeftAndRightSeeks10sPreservesPausedIntentAndIgnores0sLeft() {
        show()
        ready("0/4")
        main {
            player.seekTo(120_000L)
            player.pause()
        }
        await("paused at 120s") { main { !player.playWhenReady && abs(player.currentPosition - 120_000L) <= 2_000L } }
        // Hide controls
        if (hasIcon("下一集")) {
            ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitForIdle()
        }

        // Right 1/3 double-tap -> +10s (130s), stays paused, controls stay hidden!
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            val pt = Offset(width * 0.85f, centerY)
            down(pt); advanceEventTime(40); up()
            advanceEventTime(90)
            down(pt); advanceEventTime(40); up()
        }
        await("seeked +10s") { main { abs(player.currentPosition - 130_000L) <= 2_500L } }
        assertFalse("Paused state must remain paused after double-tap seek", main { player.playWhenReady })
        assertFalse("Controls must not flash on valid double-tap", hasIcon("下一集"))

        // Left 1/3 double-tap -> -10s (120s), stays paused!
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            val pt = Offset(width * 0.15f, centerY)
            down(pt); advanceEventTime(40); up()
            advanceEventTime(90)
            down(pt); advanceEventTime(40); up()
        }
        await("seeked -10s") { main { abs(player.currentPosition - 120_000L) <= 2_500L } }
        assertFalse(main { player.playWhenReady })

        // At 0s, left double-tap does ZERO seek and shows NO feedback pill.
        main { player.seekTo(0L) }
        await("at exact 0s and old hint cleared") {
            main { player.currentPosition == 0L } &&
                ui.onAllNodesWithTag("double_tap_seek_pill").fetchSemanticsNodes().isEmpty()
        }
        val seeksAtZero = mutableListOf<Long>()
        val zeroListener = object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) seeksAtZero += newPosition.positionMs
            }
        }
        main { player.addListener(zeroListener) }
        try {
            ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
                val pt = Offset(width * 0.15f, centerY)
                down(pt); advanceEventTime(40); up()
                advanceEventTime(90)
                down(pt); advanceEventTime(40); up()
            }
            ui.waitForIdle()
            assertTrue("At 0s, left double-tap must perform zero seeks: $seeksAtZero", seeksAtZero.isEmpty())
            assertTrue(ui.onAllNodesWithTag("double_tap_seek_pill").fetchSemanticsNodes().isEmpty())
        } finally {
            main { player.removeListener(zeroListener) }
        }
    }

    // ---- P1-5: 20261227-player-touch-lock ----

    @Test
    fun fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen() {
        show()
        ready("0/4")
        // Portrait must NOT expose lock button.
        controls()
        assertTrue(ui.onAllNodesWithTag("controls_lock_button").fetchSemanticsNodes().isEmpty())

        full()
        controls()
        ui.onNodeWithTag("controls_lock_button").performClick()
        await("locked") { ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty() }
        assertFalse("Normal controls must be hidden while locked", hasIcon("下一集"))

        // Swiping horizontally and vertically across locked screen causes ZERO seek or brightness change.
        val posBefore = main { player.currentPosition }
        val brightnessBefore = main { activity.window.attributes.screenBrightness }
        ui.onNodeWithTag("touch_lock_overlay").performTouchInput {
            swipeRight(startX = width * 0.2f, endX = width * 0.8f)
            swipeUp(startY = height * 0.8f, endY = height * 0.2f)
        }
        ui.waitForIdle()
        assertTrue("Seek drag must be blocked while locked", abs(main { player.currentPosition } - posBefore) < 3_000L)
        assertEquals(brightnessBefore, main { activity.window.attributes.screenBrightness })
        assertTrue("Overlay must remain locked after swipes", ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty())

        // V-2.d: System hardware volume key still works while locked (restore afterwards!).
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val originalVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        try {
            val key = if (originalVol < maxVol) KeyEvent.KEYCODE_VOLUME_UP else KeyEvent.KEYCODE_VOLUME_DOWN
            instrumentation.sendKeyDownUpSync(key)
            SystemClock.sleep(250)
            assertTrue("Hardware volume key must keep lock intact", ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty())
        } finally {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, originalVol, 0)
        }

        // V-4.b: 1st Back unlocks and stays in fullscreen; 2nd Back exits fullscreen to portrait!
        back()
        await("unlocked in fullscreen") { ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isEmpty() }
        assertTrue("1st Back must keep fullscreen", landscape())
        back()
        await("exited fullscreen") { !landscape() }
    }

    // ---- P2-6: 20261227-player-seek-preview ----

    @Test
    fun sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek() {
        show()
        ready("0/4")
        main { player.pause() }
        await("paused") { main { !player.playWhenReady } }
        controls()

        val seeks = mutableListOf<Long>()
        val seekListener = object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) seeks += newPosition.positionMs
            }
        }
        main { player.addListener(seekListener) }
        try {
            val slider = ui.onNodeWithTag("player_seek_slider")
            // Drag and cancel -> ZERO seeks!
            slider.performTouchInput {
                down(Offset(width * 0.25f, centerY))
                moveTo(Offset(width * 0.50f, centerY))
            }
            await("preview badge visible") { ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isNotEmpty() }
            assertTrue("Dragging slider must not seek before release", seeks.isEmpty())
            slider.performTouchInput { cancel() }
            await("preview cleared on cancel") { ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isEmpty() }
            SystemClock.sleep(200)
            assertTrue("Cancelled drag must commit zero seeks", seeks.isEmpty())

            // Drag to 50% and release -> commits ONCE matching preview badge!
            slider.performTouchInput {
                down(Offset(width * 0.25f, centerY))
                moveTo(Offset(width * 0.50f, centerY))
            }
            await("preview badge shown again") { ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isNotEmpty() }
            val badgeBounds = ui.onNodeWithTag("seek_preview_badge").getUnclippedBoundsInRoot()
            val sliderBounds = slider.getUnclippedBoundsInRoot()
            assertTrue("Preview badge must render above slider", badgeBounds.bottom <= sliderBounds.top)
            val leftClock = ui.onNodeWithTag("slider_current_time")
                .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
            slider.performTouchInput { up() }
            await("single seek committed") { seeks.size == 1 }
            assertEquals(playerClock(seeks.single()), leftClock)
            assertFalse("Paused state must remain paused after slider seek", main { player.playWhenReady })

            // V-4.b: Accessibility SetProgress commits once cleanly without lingering badge.
            slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
            await("a11y seek committed once") { seeks.size == 2 }
            assertTrue(ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isEmpty())
        } finally {
            main { player.removeListener(seekListener) }
        }
    }

    @Test
    fun drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer() {
        show()
        ready("0/4")
        full()
        controls()
        ui.onNodeWithTag("controls_episodes_button").performClick()
        await("drawer open") { ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isNotEmpty() }

        // V-1.b: Tap current episode retries once and stays fullscreen.
        val resolvesBeforeRetry = fixture.resolves.size
        ui.onNodeWithTag("episode_drawer_item_4").performClick()
        await("same ep retried") { fixture.resolves.size == resolvesBeforeRetry + 1 }
        ready("0/4")
        assertTrue(landscape())

        // V-2.a: Switch from A EP5 to SP-prefixed B -> loads 1/5, closes drawer, keeps fullscreen, Next -> 1/6.
        controls()
        ui.onNodeWithTag("controls_episodes_button").performClick()
        await("drawer open for road switch") { ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("episode_drawer_road_button").performClick()
        tap("线路 2 · 8 集")
        ready("1/5")
        assertTrue(landscape())
        assertTrue(ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isEmpty())
        controls()
        icon("下一集").performClick()
        ready("1/6")

        // V-5.a/b: Opening Danmaku panel excludes drawer; Back closes Danmaku and keeps fullscreen.
        controls()
        icon("弹幕设置").performClick()
        await("danmaku panel open") { hasIcon("关闭设置") || hasText("弹幕设置") }
        assertTrue(ui.onAllNodesWithTag("episode_drawer_panel").fetchSemanticsNodes().isEmpty())
        back()
        ui.waitForIdle()
        assertTrue(landscape())

        // V-3.b: Direct stream without rule exposes NO drawer button in fullscreen.
        unmount()
        show(
            io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload(
                bgmId = 42, episodeId = 4205, title = "直链", streamUrl = "${fixture.url}direct/5.mp4",
            ),
        )
        await("direct ready") { main { player.playbackState == Player.STATE_READY } }
        // Direct streams have no next-episode button, and portrait controls start visible.
        if (!hasIcon("全屏")) {
            ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitForIdle()
        }
        icon("全屏").performClick()
        await("direct landscape") { landscape() }
        if (!hasIcon("退出全屏")) {
            ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitForIdle()
        }
        assertTrue(ui.onAllNodesWithTag("controls_episodes_button").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun holdSpeedBlockedWhenPausedOrAt2xAndInterruptedBySecondFinger() {
        show()
        ready("0/4")
        // At 2.0x, long-press produces zero pill and stays 2.0x.
        controls()
        tap("1.0×")
        tap("2.0×")
        assertEquals(2.0f, main { player.playbackParameters.speed })
        ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { down(center) }
        SystemClock.sleep(600)
        assertTrue(ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isEmpty())
        assertEquals(2.0f, main { player.playbackParameters.speed })
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { up() }

        // Back to 1.0x: second finger joining while holding interrupts hold-speed immediately.
        controls()
        tap("2.0×")
        tap("1.0×")
        ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { down(0, center) }
        await("hold active") {
            main { player.playbackParameters.speed == 2.0f } &&
                ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            down(1, Offset(center.x + 80f, center.y))
        }
        await("interrupted by 2nd finger") {
            main { player.playbackParameters.speed == 1.0f } &&
                ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            up(1)
            up(0)
        }

        // When paused, holding does not start playback or show pill.
        main { player.pause() }
        await("paused") { main { !player.playWhenReady } }
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { down(center) }
        SystemClock.sleep(600)
        assertFalse(main { player.playWhenReady })
        assertTrue(ui.onAllNodesWithTag("hold_speed_pill").fetchSemanticsNodes().isEmpty())
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { up() }
    }

    @Test
    fun doubleTapInWatchPartyBroadcastsSingleSeekAndTouchLockPreservesRemotePause() {
        show()
        ready("0/4")
        val monitor = instrumentation.addMonitor(
            IntentFilter(Intent.ACTION_CHOOSER),
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null),
            true,
        )
        try {
            tap("一起看")
            tap("创建房间并分享邀请链接")
            await("host") { fixture.room.size == 1 }
            tap("选集")
            joinPeer()
            await("two active") {
                fixture.room.size == 2 && main { players.size == 2 && players.all { it.isPlaying } }
            }
            val remote = main { players.last() }
            SystemClock.sleep(1_300) // past initial room suppress window
            val cmdsBefore = fixture.commands.toList()

            // Hide controls and double-tap right -> broadcasts exactly ONE "seek", zero extra play/pause.
            if (hasIcon("下一集")) {
                ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
                ui.waitForIdle()
            }
            ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
                val pt = Offset(width * 0.85f, centerY)
                down(pt); advanceEventTime(40); up()
                advanceEventTime(90)
                down(pt); advanceEventTime(40); up()
            }
            await("seek broadcast once") { fixture.commands.size == cmdsBefore.size + 1 }
            SystemClock.sleep(350)
            assertEquals(cmdsBefore + "seek", fixture.commands.toList())

            // Enter fullscreen + lock -> remote pauses & seeks 61s -> stays locked -> unlock keeps remote pause!
            full()
            controls()
            ui.onNodeWithTag("controls_lock_button").performClick()
            await("locked in room") { ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty() }
            main { remote.pause() }
            await("host received remote pause while locked") { main { !player.playWhenReady } }
            main { remote.seekTo(61_000L) }
            await("host received remote 61s seek while locked") { main { abs(player.currentPosition - 61_000L) <= 2_500L } }
            assertTrue("Must remain locked on remote room commands", ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty())
            val cmdsLocked = fixture.commands.toList()
            back() // unlock via Back
            await("unlocked") { ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isEmpty() }
            SystemClock.sleep(300)
            assertFalse("Unlocking must preserve remote pause intent", main { player.playWhenReady })
            assertTrue(abs(main { player.currentPosition } - 61_000L) <= 2_500L)
            assertEquals("Unlocking must not echo commands", cmdsLocked, fixture.commands.toList())
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun touchLockClearsAutomaticallyWhenEnteringSystemPip() {
        show()
        ready("0/4")
        full()
        controls()
        ui.onNodeWithTag("controls_lock_button").performClick()
        await("locked") { ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isNotEmpty() }
        val host = activity
        assertTrue(main { host.enterPlayerPip(player) })
        await("in system PiP") { main { host.isInPictureInPictureMode } }
        repeat(6) {
            main { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            SystemClock.sleep(100)
        }
        main { host.startActivity(Intent(host.intent).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        await("left system PiP") { main { !host.isInPictureInPictureMode } }
        ui.waitForIdle()
        assertTrue("Touch lock must auto-clear on PiP", ui.onAllNodesWithTag("touch_lock_overlay").fetchSemanticsNodes().isEmpty())
    }
}
