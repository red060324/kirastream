package io.github.red060324.kirastream.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Pure lifecycle rule: touch-lock auto-clears whenever fullscreen, media, or error eligibility ends. */
internal fun shouldClearTouchLock(
    fullscreen: Boolean,
    inPip: Boolean,
    hasError: Boolean,
    isExiting: Boolean,
): Boolean = !fullscreen || inPip || hasError || isExiting

/**
 * Fullscreen touch-lock overlay:
 * - Intercepts and consumes ALL touches (single/multi-finger, drag, tap, long-press) across the video area.
 * - First tap while the unlock hint is hidden reveals the unlock button on pointer-up so the revealing touch
 *   can never accidentally unlock on the same press/release even when tapping at the button's coordinates.
 * - While the visual hint is faded out, keeps a zero-pointer-input accessibility node ("解锁") so screen
 *   readers can always discover and activate unlock without depending on the transient visual hint.
 * - Consumes system Back once to unlock while staying in fullscreen.
 */
/**
 * Pure pointer-tracking state for [FullscreenTouchLockOverlay].
 * Reveals the unlock button ONLY on clean single-finger pointer-up so the revealing touch
 * can never also click the unlock button even when tapping at the button's coordinates.
 */
internal class TouchLockPointerTracker {
    private var activePointers = 0
    private var hadMultiTouch = false
    private var revealEligible = false

    fun onEvent(
        anyConsumedByChild: Boolean,
        pressedCount: Int,
        isNormalUp: Boolean,
        hintCurrentlyVisible: Boolean,
    ): Boolean {
        if (anyConsumedByChild) {
            activePointers = pressedCount
            if (activePointers == 0) {
                hadMultiTouch = false
                revealEligible = false
            }
            return false
        }
        if (pressedCount > 1) {
            hadMultiTouch = true
            revealEligible = false
        }
        if (activePointers == 0 && pressedCount == 1) {
            hadMultiTouch = false
            revealEligible = !hintCurrentlyVisible
        }
        activePointers = pressedCount
        if (pressedCount == 0) {
            val shouldReveal = isNormalUp && !hadMultiTouch && (revealEligible || hintCurrentlyVisible)
            hadMultiTouch = false
            revealEligible = false
            return shouldReveal
        }
        return false
    }
}

@Composable
internal fun FullscreenTouchLockOverlay(
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showUnlockHint by remember { mutableStateOf(true) }
    var hintRevision by remember { mutableIntStateOf(0) }
    val tracker = remember { TouchLockPointerTracker() }

    LaunchedEffect(showUnlockHint, hintRevision) {
        if (showUnlockHint) {
            delay(3_000L)
            showUnlockHint = false
        }
    }

    BackHandler(enabled = true) { onUnlock() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("touch_lock_overlay")
            // Main pass runs child -> parent, so when the visible unlock button is shown and tapped,
            // it handles its own click first; every other touch (including all touches while the hint
            // is hidden) is consumed here.
            .pointerInput(tracker) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val anyConsumedByUnlock = event.changes.any { it.isConsumed }
                        val isNormalUp = event.changes.any { it.changedToUp() } &&
                            event.changes.none { it.changedToUpIgnoreConsumed() && it.isConsumed }
                        val pressedNow = event.changes.count { it.pressed }
                        event.changes.forEach { it.consume() }
                        val shouldReveal = tracker.onEvent(
                            anyConsumedByChild = anyConsumedByUnlock,
                            pressedCount = pressedNow,
                            isNormalUp = isNormalUp,
                            hintCurrentlyVisible = showUnlockHint,
                        )
                        if (shouldReveal) {
                            // Reveal on pointer-up (never on down) so this touch cannot hit the button.
                            showUnlockHint = true
                            hintRevision++
                        }
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding(),
        ) {
            AnimatedVisibility(
                visible = showUnlockHint,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("touch_lock_status_pill"),
                ) {
                    Text(
                        text = "触摸已锁定",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            if (showUnlockHint) {
                Surface(
                    onClick = onUnlock,
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xD9101929),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 16.dp)
                        .heightIn(min = 48.dp)
                        .testTag("touch_lock_unlock_button")
                        .semantics { contentDescription = "解锁" },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "解锁",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            } else {
                // Zero-pointer-input accessibility node: screen readers can always locate and
                // activate "解锁" even after the visual hint fades out, while sighted pointer taps
                // at these coordinates fall through to the backdrop to reveal the visual button first.
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 16.dp)
                        .size(48.dp)
                        .alpha(0f)
                        .testTag("touch_lock_unlock_a11y")
                        .semantics {
                            contentDescription = "解锁"
                            role = Role.Button
                            onClick(label = "解锁") {
                                onUnlock()
                                true
                            }
                        },
                )
            }
        }
    }
}
