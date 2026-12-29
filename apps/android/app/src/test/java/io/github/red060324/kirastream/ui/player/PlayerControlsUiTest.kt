package io.github.red060324.kirastream.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h480dp")
class PlayerControlsUiTest {

    @get:Rule
    val ui = createComposeRule()

    private class FakePlayerState(
        var durationMs: Long = 1_440_000L,
        var positionMs: Long = 420_000L,
        var playWhenReady: Boolean = true,
        var playbackState: Int = Player.STATE_READY,
        var seekable: Boolean = true,
    ) {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()

        val proxy: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getDuration" -> durationMs
                "getCurrentPosition" -> positionMs
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "isCurrentMediaItemSeekable" -> seekable
                "isPlaying" -> playWhenReady && playbackState == Player.STATE_READY
                "seekTo" -> {
                    val pos = (args?.lastOrNull() as? Long) ?: 0L
                    seeks += pos
                    positionMs = pos
                    Unit
                }
                "setPlaybackSpeed" -> {
                    speeds += (args?.firstOrNull() as? Float) ?: 1f
                    Unit
                }
                "play" -> { playWhenReady = true; Unit }
                "pause" -> { playWhenReady = false; Unit }
                "addListener", "removeListener" -> Unit
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            }
        } as Player
    }

    @Test
    fun holdSpeedExactThresholdMinus1Plus1AndPersistsBeyond1500ms() {
        val fake = FakePlayerState()
        val coordinator = RoadPlaybackCoordinator(initialUserSpeed = 1.25f)
        var longPressMs = 400L
        var holdVisible by mutableStateOf(false)
        val speedCalls = mutableListOf<Float>()

        ui.mainClock.autoAdvance = false
        ui.setContent {
            longPressMs = LocalViewConfiguration.current.longPressTimeoutMillis
            KiraStreamTheme {
                Box(Modifier.size(480.dp, 270.dp)) {
                    VideoControls(
                        player = fake.proxy,
                        title = "Test",
                        fullscreen = true,
                        busy = false,
                        speed = coordinator.userSpeed,
                        danmaku = true,
                        canDoubleTapSeek = true,
                        canHoldSpeed = true,
                        visibleOverride = false,
                        onSpeed = {},
                        onDanmaku = {},
                        onSettings = {},
                        onSend = {},
                        onPrevious = null,
                        onNext = null,
                        onFullscreen = {},
                        onPip = {},
                        onSkip = {},
                        onRetry = {},
                        onHoldSpeedStart = { pressId, serial ->
                            val applied = coordinator.beginHoldSpeed(pressId, serial, eligible = true)
                            if (applied != null) {
                                holdVisible = true
                                speedCalls += applied
                                true
                            } else false
                        },
                        onHoldSpeedEnd = { pressId ->
                            val restored = coordinator.endHoldSpeed(pressId)
                            holdVisible = coordinator.isHoldSpeedActive
                            if (restored != null) speedCalls += restored
                        },
                    )
                }
            }
        }
        ui.mainClock.advanceTimeByFrame()

        // Press and advance to longPressTimeout - 1ms (exact ms, without frame-rounding) -> MUST NOT accelerate yet.
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput {
            down(center)
        }
        ui.mainClock.advanceTimeBy(longPressMs - 1L, ignoreFrameDuration = true)
        assertTrue("Must not accelerate 1ms before system threshold (longPressMs=$longPressMs)", speedCalls.isEmpty())
        assertFalse(holdVisible)

        // Advance +1ms -> activates 2.0x ONCE.
        ui.mainClock.advanceTimeBy(1L, ignoreFrameDuration = true)
        assertEquals(listOf(2.0f), speedCalls)
        assertTrue(holdVisible)

        // Keep holding for 2,500ms (> 1,500ms normal HUD toast) -> speed and hint remain active.
        ui.mainClock.advanceTimeBy(2_500L, ignoreFrameDuration = true)
        assertEquals(listOf(2.0f), speedCalls)
        assertTrue(holdVisible)

        // Lift finger -> immediately restores 1.25x and clears hint.
        ui.onNodeWithTag("player_gesture_backdrop").performTouchInput { up() }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(listOf(2.0f, 1.25f), speedCalls)
        assertFalse(holdVisible)
    }

    @Test
    fun doubleTapKeyboardAndAccessibilityToggleControlsOnceEach() {
        val fake = FakePlayerState()
        var visible by mutableStateOf(false)
        var toggles = 0
        ui.setContent {
            KiraStreamTheme {
                Box(Modifier.size(480.dp, 270.dp)) {
                    VideoControls(
                        player = fake.proxy,
                        title = "Test",
                        fullscreen = true,
                        busy = false,
                        speed = 1.0f,
                        danmaku = true,
                        visibleOverride = visible,
                        onVisibleChanged = { visible = it; toggles++ },
                        onSpeed = {},
                        onDanmaku = {},
                        onSettings = {},
                        onSend = {},
                        onPrevious = null,
                        onNext = null,
                        onFullscreen = {},
                        onPip = {},
                        onSkip = {},
                        onRetry = {},
                    )
                }
            }
        }
        // Screen-reader semantic click toggles once.
        ui.onNodeWithTag("player_gesture_backdrop").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertEquals(1, toggles)
        assertTrue(visible)

        // Keyboard Enter toggles once.
        ui.onNodeWithTag("player_gesture_backdrop").requestFocus()
        ui.onNodeWithTag("player_gesture_backdrop").performKeyInput { pressKey(Key.Enter) }
        ui.waitForIdle()
        assertEquals(2, toggles)
        assertFalse(visible)
    }

    @Test
    fun touchLockFirstTapAtUnlockCoordsOnlyRevealsAndA11yUnlockWorksWhenFadedOut() {
        var unlocked = 0
        ui.mainClock.autoAdvance = false
        ui.setContent {
            KiraStreamTheme {
                Box(Modifier.size(640.dp, 360.dp)) {
                    FullscreenTouchLockOverlay(onUnlock = { unlocked++ })
                }
            }
        }
        ui.mainClock.advanceTimeByFrame()
        ui.onNodeWithText("触摸已锁定").assertIsDisplayed()
        val unlockCenter = ui.onNodeWithTag("touch_lock_unlock_button").getUnclippedBoundsInRoot()

        // Let the 3s visual hint fade out completely.
        ui.mainClock.advanceTimeBy(3_500L)
        assertTrue(ui.onAllNodesWithTag("touch_lock_unlock_button").fetchSemanticsNodes().isEmpty())

        // V-1.a: Sighted tap at the exact coordinates where the unlock button appears MUST only reveal, NOT unlock!
        val density = ui.density
        val tapPoint = with(density) {
            Offset(
                ((unlockCenter.left + unlockCenter.right) / 2).toPx(),
                ((unlockCenter.top + unlockCenter.bottom) / 2).toPx(),
            )
        }
        ui.onNodeWithTag("touch_lock_overlay").performTouchInput {
            down(tapPoint)
            advanceEventTime(50L)
            up()
        }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeByFrame()
        assertEquals(0, unlocked)
        ui.onNodeWithTag("touch_lock_unlock_button").assertIsDisplayed()

        // Let hint fade out again -> V-2.b: TalkBack / accessibility still discovers "解锁" and can activate it!
        ui.mainClock.advanceTimeBy(3_500L)
        assertTrue(ui.onAllNodesWithTag("touch_lock_unlock_button").fetchSemanticsNodes().isEmpty())
        ui.onNodeWithContentDescription("解锁").performSemanticsAction(SemanticsActions.OnClick)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeByFrame()
        assertEquals(1, unlocked)
    }

    @Test
    fun sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks() {
        val fake = FakePlayerState(durationMs = 1_440_000L, positionMs = 0L)
        val seeks = mutableListOf<Long>()
        var requestSerial by mutableLongStateOf(1L)

        ui.mainClock.autoAdvance = false
        ui.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                KiraStreamTheme {
                    Box(Modifier.size(320.dp, 200.dp)) {
                        VideoControls(
                            player = fake.proxy,
                            title = "Test",
                            fullscreen = false,
                            busy = false,
                            speed = 1.0f,
                            danmaku = true,
                            requestSerial = requestSerial,
                            visibleOverride = true,
                            onSpeed = {},
                            onDanmaku = {},
                            onSettings = {},
                            onSend = {},
                            onPrevious = null,
                            onNext = null,
                            onFullscreen = {},
                            onPip = {},
                            onSkip = {},
                            onRetry = {},
                            onSeek = { seeks += it },
                        )
                    }
                }
            }
        }
        ui.mainClock.advanceTimeByFrame()

        // Drag to 50% and hold > 3500ms -> preview badge visible, strictly above slider, zero seeks yet.
        val sliderNode = ui.onNodeWithTag("player_seek_slider")
        sliderNode.performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.50f, centerY))
        }
        ui.mainClock.advanceTimeBy(4_000L)
        assertTrue("Dragging must not seek before release", seeks.isEmpty())
        val badgeBounds = ui.onNodeWithTag("seek_preview_badge").getUnclippedBoundsInRoot()
        val sliderBounds = sliderNode.getUnclippedBoundsInRoot()
        val leftClockBounds = ui.onNodeWithTag("slider_current_time").getUnclippedBoundsInRoot()
        val rightClockBounds = ui.onNodeWithTag("slider_total_time").getUnclippedBoundsInRoot()
        assertTrue("Preview badge must sit above slider", badgeBounds.bottom <= sliderBounds.top)
        assertTrue("Preview badge must not overlap left clock", badgeBounds.bottom <= leftClockBounds.top)
        assertTrue("Preview badge must not overlap right clock", badgeBounds.bottom <= rightClockBounds.top)
        assertTrue("Preview badge must stay within 320dp width", badgeBounds.left >= 0.dp && badgeBounds.right <= 320.dp)

        // Cancel drag -> preview clears, ZERO seek committed!
        sliderNode.performTouchInput { cancel() }
        ui.mainClock.advanceTimeByFrame()
        assertTrue("Cancelled drag must commit zero seeks", seeks.isEmpty())
        assertTrue(ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isEmpty())

        // Normal drag to 75% and release -> commits ONCE, matching badge & left clock!
        sliderNode.performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.75f, centerY))
        }
        ui.mainClock.advanceTimeByFrame()
        val badgeText = ui.onNodeWithTag("seek_preview_badge")
            .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
        val leftText = ui.onNodeWithTag("slider_current_time")
            .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
        sliderNode.performTouchInput { up() }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(1, seeks.size)
        assertEquals(playerClock(seeks.single()), leftText)
        assertEquals("${playerClock(seeks.single())} / 24:00", badgeText)
        assertTrue(ui.onAllNodesWithTag("seek_preview_badge").fetchSemanticsNodes().isEmpty())

        // Accessibility SetProgress commits once without pointer touch.
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { it(0.35f) }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(2, seeks.size)
        assertEquals(sliderPreviewPositionMs(0.35f, 1_440_000L), seeks.last())
    }

    @Test
    fun fullscreenEpisodeDrawerOpensOnRightShowingEpisode108WithoutScrollingAndSingleRoadHidesSwitcher() {
        val episodes = (1..120).map { RuleEpisode("EP$it", "https://example.invalid/$it") }
        val payload = PlaybackLaunchPayload(
            bgmId = 42,
            episodeId = 42108,
            initialEpisodeIndex = 107, // EP108
            rule = KazumiRule(name = "local", baseURL = "https://example.invalid/"),
            roads = listOf(RuleChapterRoad("R1", episodes)),
            catalogEpisodes = (1..120).map { EpisodeItem(it.toLong(), it.toDouble(), "Ep $it", "", "", "") },
        )
        var dismissed = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            val selection = androidx.compose.runtime.remember { PlayerSelection(payload, scope) }
            KiraStreamTheme {
                Box(Modifier.size(800.dp, 400.dp)) {
                    FullscreenEpisodeDrawer(
                        sessionToken = 1L,
                        origin = selection.request,
                        roads = payload.roads,
                        selection = selection,
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        ui.waitForIdle()
        // Panel is anchored on the right side of the 800dp screen.
        val panelBounds = ui.onNodeWithTag("episode_drawer_panel").getUnclippedBoundsInRoot()
        assertTrue("Drawer must be on right side", panelBounds.left >= 400.dp)
        assertTrue("Drawer right edge reaches screen edge", panelBounds.right >= 799.dp)

        // EP108 (index 107) is immediately displayed and marked selected without scrolling!
        val ep108 = ui.onNodeWithTag("episode_drawer_item_107")
        ep108.assertIsDisplayed()
        assertEquals(true, ep108.fetchSemanticsNode().config[SemanticsProperties.Selected])

        // Single road has no clickable road switcher button.
        assertTrue(ui.onAllNodesWithTag("episode_drawer_road_button").fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText("线路 1").fetchSemanticsNodes().isNotEmpty())
    }
}
