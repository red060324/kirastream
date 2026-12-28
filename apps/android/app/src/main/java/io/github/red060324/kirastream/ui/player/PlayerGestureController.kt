package io.github.red060324.kirastream.ui.player

import android.view.ViewConfiguration
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

internal enum class TapZone { LEFT, CENTER, RIGHT }

/**
 * Classifies horizontal tap coordinate into left 1/3, center 1/3, or right 1/3.
 * Exact 1/3 and 2/3 boundaries belong to CENTER per spec.
 */
internal fun classifyTapZone(x: Float, width: Float): TapZone {
    if (width <= 0f) return TapZone.CENTER
    val leftBoundary = width / 3f
    val rightBoundary = width * 2f / 3f
    return when {
        x < leftBoundary -> TapZone.LEFT
        x > rightBoundary -> TapZone.RIGHT
        else -> TapZone.CENTER
    }
}

/**
 * Computes the clamped double-tap seek target at the moment of the second release.
 * Returns null if seeking is unavailable or the clamped target equals current position.
 */
internal fun computeDoubleTapSeekTarget(
    zone: TapZone,
    currentPositionMs: Long,
    durationMs: Long,
    isSeekable: Boolean,
    stepMs: Long = 10_000L,
): Long? {
    if (!isSeekable || durationMs <= 0L) return null
    val delta = when (zone) {
        TapZone.LEFT -> -stepMs
        TapZone.RIGHT -> stepMs
        TapZone.CENTER -> return null
    }
    val clampedCurrent = currentPositionMs.coerceIn(0L, durationMs)
    val target = (clampedCurrent + delta).coerceIn(0L, durationMs)
    return target.takeIf { it != clampedCurrent }
}

internal fun formatDoubleTapFeedback(zone: TapZone, targetMs: Long): String = when (zone) {
    TapZone.LEFT -> "◀ ${playerClock(targetMs)}"
    TapZone.RIGHT -> "${playerClock(targetMs)} ▶"
    TapZone.CENTER -> playerClock(targetMs)
}

internal data class GestureConfig(
    val longPressTimeoutMs: Long,
    val doubleTapTimeoutMs: Long,
    val touchSlopPx: Float,
    val doubleTapSlopPx: Float,
)

internal interface PlayerGestureCallbacks {
    fun onToggleControls()
    fun onDoubleTapSeek(zone: TapZone)
    fun onHoldSpeedStart(pressId: Long, requestSerial: Long): Boolean
    fun onHoldSpeedEnd(pressId: Long)
    fun onHorizontalDragDelta(accumulatedSeekMs: Long)
    fun onHorizontalDragCommit(accumulatedSeekMs: Long, requestSerial: Long)
    fun onHorizontalDragCancel()
    fun onVerticalDrag(isLeftHalf: Boolean, dragDeltaY: Float, viewportHeight: Float)
}

/**
 * Pure, deterministic state machine unifying all blank-video-surface pointer gestures:
 * single-tap toggle, left/right double-tap seek, single-finger hold 2.0x speed,
 * horizontal seek drag, and vertical brightness/volume drag.
 *
 * Guarantees single-winner arbitration, zero double firing, strict multi-touch cancellation,
 * and immediate stale-gesture invalidation on media/lifecycle interrupts.
 */
internal class PlayerGestureStateMachine(
    private val config: GestureConfig,
    private val callbacks: PlayerGestureCallbacks,
) {
    private enum class Mode {
        IDLE,
        PRESSED_FIRST,
        PRESSED_SECOND,
        HOLD_SPEED,
        LONG_PRESS_SUPPRESSED,
        HORIZONTAL_DRAG,
        VERTICAL_DRAG,
        IGNORE_UNTIL_ALL_UP,
    }

    private data class PendingFirstTap(
        val token: Long,
        val zone: TapZone,
        val downPosition: Offset,
        val upTimeMs: Long,
        val requestSerial: Long,
    )

    private var mode: Mode = Mode.IDLE
    private var activePointerId: Long? = null
    private var activePressId: Long = 0L
    private var activeRequestSerial: Long = 0L
    private var activeZone: TapZone = TapZone.CENTER
    private var downPosition: Offset = Offset.Zero
    private var lastPosition: Offset = Offset.Zero
    private var viewportWidth: Float = 0f
    private var viewportHeight: Float = 0f
    private var accumulatedSeekMs: Long = 0L
    private var holdSpeedActivated: Boolean = false
    private var verticalLeftHalf: Boolean = true
    private var pendingFirstTap: PendingFirstTap? = null
    private var tokenSeq: Long = 0L
    private var activeLongPressToken: Long = 0L

    val hasPendingFirstTap: Boolean get() = pendingFirstTap != null
    val activeHoldPressId: Long? get() = if (mode == Mode.HOLD_SPEED && holdSpeedActivated) activePressId else null

    /**
     * Result describing which timer(s) the host should schedule or cancel after handling an event.
     */
    data class TimerAction(
        val armLongPressToken: Long? = null,
        val cancelLongPress: Boolean = false,
        val armDoubleTapToken: Long? = null,
        val cancelDoubleTap: Boolean = false,
    )

    fun onPointerDown(
        pointerId: Long,
        position: Offset,
        timeMs: Long,
        width: Float,
        height: Float,
        requestSerial: Long,
        canDoubleTapSeek: Boolean,
        activePointerCount: Int,
    ): TimerAction {
        if (activePointerCount > 1 || (activePointerId != null && activePointerId != pointerId)) {
            return handleMultiTouchOrCancel()
        }
        if (mode == Mode.IGNORE_UNTIL_ALL_UP) {
            return TimerAction()
        }

        viewportWidth = width
        viewportHeight = height
        val zone = classifyTapZone(position.x, width)
        var cancelDoubleTap = false

        val pending = pendingFirstTap
        if (pending != null) {
            val withinTimeout = (timeMs - pending.upTimeMs) in 0..config.doubleTapTimeoutMs
            val sameRequest = pending.requestSerial == requestSerial
            if (!sameRequest || !withinTimeout || !canDoubleTapSeek) {
                // Stale pending tap from expired window or old media — discard silently if media changed.
                pendingFirstTap = null
                cancelDoubleTap = true
                if (sameRequest && !withinTimeout) {
                    callbacks.onToggleControls()
                }
            } else {
                val dist = hypot(
                    (position.x - pending.downPosition.x).toDouble(),
                    (position.y - pending.downPosition.y).toDouble(),
                ).toFloat()
                if (zone == pending.zone && zone != TapZone.CENTER && dist <= config.doubleTapSlopPx) {
                    // Valid second-tap candidate: cancel pending single-tap so controls never flash.
                    pendingFirstTap = null
                    cancelDoubleTap = true
                    activePointerId = pointerId
                    activePressId = ++tokenSeq
                    activeRequestSerial = requestSerial
                    activeZone = zone
                    downPosition = position
                    lastPosition = position
                    mode = Mode.PRESSED_SECOND
                    activeLongPressToken = ++tokenSeq
                    return TimerAction(
                        armLongPressToken = activeLongPressToken,
                        cancelDoubleTap = true,
                    )
                } else {
                    // Cross-zone or beyond doubleTapSlop: flush first tap immediately as single-tap.
                    pendingFirstTap = null
                    cancelDoubleTap = true
                    callbacks.onToggleControls()
                }
            }
        }

        activePointerId = pointerId
        activePressId = ++tokenSeq
        activeRequestSerial = requestSerial
        activeZone = zone
        downPosition = position
        lastPosition = position
        accumulatedSeekMs = 0L
        holdSpeedActivated = false
        mode = Mode.PRESSED_FIRST
        activeLongPressToken = ++tokenSeq
        return TimerAction(
            armLongPressToken = activeLongPressToken,
            cancelDoubleTap = cancelDoubleTap,
        )
    }

    fun onPointerMove(
        pointerId: Long,
        position: Offset,
        width: Float,
        height: Float,
        activePointerCount: Int,
    ): TimerAction {
        if (activePointerCount > 1) {
            return handleMultiTouchOrCancel()
        }
        if (activePointerId != pointerId) return TimerAction()
        viewportWidth = width
        viewportHeight = height
        val deltaX = position.x - lastPosition.x
        val deltaY = position.y - lastPosition.y
        lastPosition = position

        return when (mode) {
            Mode.PRESSED_FIRST, Mode.PRESSED_SECOND -> {
                val totalDx = position.x - downPosition.x
                val totalDy = position.y - downPosition.y
                val moved = hypot(totalDx.toDouble(), totalDy.toDouble()).toFloat()
                if (moved > config.touchSlopPx) {
                    activeLongPressToken = 0L
                    if (abs(totalDx) >= abs(totalDy)) {
                        mode = Mode.HORIZONTAL_DRAG
                        accumulatedSeekMs = (totalDx * 120f).toLong()
                        callbacks.onHorizontalDragDelta(accumulatedSeekMs)
                    } else {
                        mode = Mode.VERTICAL_DRAG
                        verticalLeftHalf = downPosition.x < viewportWidth / 2f
                        callbacks.onVerticalDrag(verticalLeftHalf, totalDy, viewportHeight)
                    }
                    TimerAction(cancelLongPress = true)
                } else {
                    TimerAction()
                }
            }
            Mode.HOLD_SPEED -> {
                val outOfBounds = position.x < 0f || position.x > width || position.y < 0f || position.y > height
                if (outOfBounds) {
                    finishHoldSpeed()
                    mode = Mode.IGNORE_UNTIL_ALL_UP
                }
                TimerAction()
            }
            Mode.HORIZONTAL_DRAG -> {
                if (deltaX != 0f) {
                    accumulatedSeekMs += (deltaX * 120f).toLong()
                    callbacks.onHorizontalDragDelta(accumulatedSeekMs)
                }
                TimerAction()
            }
            Mode.VERTICAL_DRAG -> {
                if (deltaY != 0f) {
                    callbacks.onVerticalDrag(verticalLeftHalf, deltaY, viewportHeight)
                }
                TimerAction()
            }
            Mode.LONG_PRESS_SUPPRESSED, Mode.IGNORE_UNTIL_ALL_UP, Mode.IDLE -> TimerAction()
        }
    }

    fun onLongPressTimeout(
        token: Long,
        currentRequestSerial: Long,
        canHoldSpeed: Boolean,
    ): TimerAction {
        if (token != activeLongPressToken) return TimerAction()
        activeLongPressToken = 0L
        return when (mode) {
            Mode.PRESSED_FIRST -> {
                if (activeRequestSerial != currentRequestSerial) {
                    mode = Mode.IGNORE_UNTIL_ALL_UP
                    return TimerAction()
                }
                if (canHoldSpeed) {
                    holdSpeedActivated = callbacks.onHoldSpeedStart(activePressId, activeRequestSerial)
                    mode = Mode.HOLD_SPEED
                } else {
                    // Ineligible (paused, buffering, room, >=2.0x, etc.): consume quietly without toggle.
                    mode = Mode.LONG_PRESS_SUPPRESSED
                }
                TimerAction()
            }
            Mode.PRESSED_SECOND -> {
                // Coexistence law: holding the 2nd tap neither seeks nor accelerates.
                mode = Mode.LONG_PRESS_SUPPRESSED
                TimerAction()
            }
            else -> TimerAction()
        }
    }

    fun onPointerUp(
        pointerId: Long,
        timeMs: Long,
        currentRequestSerial: Long,
        canDoubleTapSeek: Boolean,
        remainingPressedCount: Int,
    ): TimerAction {
        if (mode == Mode.IGNORE_UNTIL_ALL_UP) {
            if (remainingPressedCount == 0) {
                resetActivePointer()
            }
            return TimerAction(cancelLongPress = true)
        }
        if (activePointerId != pointerId) {
            if (remainingPressedCount == 0) resetActivePointer()
            return TimerAction()
        }

        val currentMode = mode
        val zone = activeZone
        val reqSerial = activeRequestSerial
        val downPos = downPosition
        val seekDelta = accumulatedSeekMs
        val wasHold = currentMode == Mode.HOLD_SPEED

        if (wasHold) {
            finishHoldSpeed()
        }
        resetActivePointer()

        return when (currentMode) {
            Mode.PRESSED_FIRST -> {
                if (reqSerial != currentRequestSerial) {
                    TimerAction(cancelLongPress = true)
                } else if (zone == TapZone.CENTER || !canDoubleTapSeek) {
                    callbacks.onToggleControls()
                    TimerAction(cancelLongPress = true)
                } else {
                    val doubleTapToken = ++tokenSeq
                    pendingFirstTap = PendingFirstTap(
                        token = doubleTapToken,
                        zone = zone,
                        downPosition = downPos,
                        upTimeMs = timeMs,
                        requestSerial = reqSerial,
                    )
                    TimerAction(cancelLongPress = true, armDoubleTapToken = doubleTapToken)
                }
            }
            Mode.PRESSED_SECOND -> {
                if (reqSerial == currentRequestSerial && canDoubleTapSeek) {
                    callbacks.onDoubleTapSeek(zone)
                }
                TimerAction(cancelLongPress = true, cancelDoubleTap = true)
            }
            Mode.HORIZONTAL_DRAG -> {
                if (reqSerial == currentRequestSerial && abs(seekDelta) >= 1_000L) {
                    callbacks.onHorizontalDragCommit(seekDelta, reqSerial)
                } else {
                    callbacks.onHorizontalDragCancel()
                }
                TimerAction(cancelLongPress = true)
            }
            Mode.VERTICAL_DRAG, Mode.HOLD_SPEED, Mode.LONG_PRESS_SUPPRESSED, Mode.IDLE, Mode.IGNORE_UNTIL_ALL_UP ->
                TimerAction(cancelLongPress = true)
        }
    }

    fun onDoubleTapTimeout(token: Long, currentRequestSerial: Long) {
        val pending = pendingFirstTap ?: return
        if (pending.token != token) return
        pendingFirstTap = null
        if (pending.requestSerial == currentRequestSerial) {
            callbacks.onToggleControls()
        }
    }

    fun onPointerCancel(remainingPressedCount: Int = 0): TimerAction =
        handleMultiTouchOrCancel(remainingPressedCount == 0)

    /**
     * Immediately aborts any in-flight drag, hold-speed, or pending double-tap
     * (e.g. episode change, retry, road switch, PiP, touch-lock, focus loss, room join, exit).
     */
    fun onExternalInterrupt(): TimerAction {
        pendingFirstTap = null
        activeLongPressToken = 0L
        if (mode == Mode.HOLD_SPEED) {
            finishHoldSpeed()
        } else if (mode == Mode.HORIZONTAL_DRAG) {
            accumulatedSeekMs = 0L
            callbacks.onHorizontalDragCancel()
        }
        resetActivePointer()
        return TimerAction(cancelLongPress = true, cancelDoubleTap = true)
    }

    private fun handleMultiTouchOrCancel(allUpNow: Boolean = false): TimerAction {
        pendingFirstTap = null
        activeLongPressToken = 0L
        if (mode == Mode.HOLD_SPEED) {
            finishHoldSpeed()
        } else if (mode == Mode.HORIZONTAL_DRAG) {
            accumulatedSeekMs = 0L
            callbacks.onHorizontalDragCancel()
        }
        if (allUpNow) {
            resetActivePointer()
        } else {
            activePointerId = null
            holdSpeedActivated = false
            accumulatedSeekMs = 0L
            mode = Mode.IGNORE_UNTIL_ALL_UP
        }
        return TimerAction(cancelLongPress = true, cancelDoubleTap = true)
    }

    private fun finishHoldSpeed() {
        if (holdSpeedActivated) {
            holdSpeedActivated = false
            callbacks.onHoldSpeedEnd(activePressId)
        }
    }

    private fun resetActivePointer() {
        activePointerId = null
        activeLongPressToken = 0L
        holdSpeedActivated = false
        accumulatedSeekMs = 0L
        mode = Mode.IDLE
    }
}

/**
 * Unified blank-surface gesture backdrop mounted inside [VideoControls] beneath the buttons and slider.
 * Preserves accessibility `OnClick` ("切换播放控件") and keyboard Enter/Space/DpadCenter activation.
 */
@Composable
internal fun PlayerGestureBackdrop(
    requestSerial: Long,
    canDoubleTapSeek: Boolean,
    canHoldSpeed: Boolean,
    interruptKey: Any,
    callbacks: PlayerGestureCallbacks,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewConfig = LocalViewConfiguration.current
    val doubleTapSlopPx = remember(context) {
        runCatching { ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat() }
            .getOrDefault(viewConfig.touchSlop * 5f)
    }
    val config = remember(viewConfig, doubleTapSlopPx) {
        GestureConfig(
            longPressTimeoutMs = viewConfig.longPressTimeoutMillis,
            doubleTapTimeoutMs = viewConfig.doubleTapTimeoutMillis,
            touchSlopPx = viewConfig.touchSlop,
            doubleTapSlopPx = doubleTapSlopPx,
        )
    }
    val latestCallbacks by rememberUpdatedState(callbacks)
    val latestSerial by rememberUpdatedState(requestSerial)
    val latestCanDoubleTap by rememberUpdatedState(canDoubleTapSeek)
    val latestCanHoldSpeed by rememberUpdatedState(canHoldSpeed)

    val stateMachine = remember(config) {
        PlayerGestureStateMachine(
            config = config,
            callbacks = object : PlayerGestureCallbacks {
                override fun onToggleControls() = latestCallbacks.onToggleControls()
                override fun onDoubleTapSeek(zone: TapZone) = latestCallbacks.onDoubleTapSeek(zone)
                override fun onHoldSpeedStart(pressId: Long, requestSerial: Long) =
                    latestCallbacks.onHoldSpeedStart(pressId, requestSerial)
                override fun onHoldSpeedEnd(pressId: Long) = latestCallbacks.onHoldSpeedEnd(pressId)
                override fun onHorizontalDragDelta(accumulatedSeekMs: Long) =
                    latestCallbacks.onHorizontalDragDelta(accumulatedSeekMs)
                override fun onHorizontalDragCommit(accumulatedSeekMs: Long, requestSerial: Long) =
                    latestCallbacks.onHorizontalDragCommit(accumulatedSeekMs, requestSerial)
                override fun onHorizontalDragCancel() = latestCallbacks.onHorizontalDragCancel()
                override fun onVerticalDrag(isLeftHalf: Boolean, dragDeltaY: Float, viewportHeight: Float) =
                    latestCallbacks.onVerticalDrag(isLeftHalf, dragDeltaY, viewportHeight)
            },
        )
    }

    DisposableEffect(stateMachine, interruptKey, requestSerial) {
        onDispose { stateMachine.onExternalInterrupt() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("player_gesture_backdrop")
            .semantics {
                onClick(label = "切换播放控件") {
                    latestCallbacks.onToggleControls()
                    true
                }
            }
            .focusable()
            .onKeyEvent { event ->
                val isActivate = event.key == Key.Enter ||
                    event.key == Key.NumPadEnter ||
                    event.key == Key.Spacebar ||
                    event.key == Key.DirectionCenter
                if (!isActivate) return@onKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> true
                    KeyEventType.KeyUp -> {
                        latestCallbacks.onToggleControls()
                        true
                    }
                    else -> false
                }
            }
            .pointerInput(stateMachine, config, interruptKey) {
                coroutineScope {
                    var longPressJob: Job? = null
                    var doubleTapJob: Job? = null

                    fun applyTimers(action: PlayerGestureStateMachine.TimerAction) {
                        if (action.cancelLongPress) {
                            longPressJob?.cancel()
                            longPressJob = null
                        }
                        if (action.cancelDoubleTap) {
                            doubleTapJob?.cancel()
                            doubleTapJob = null
                        }
                        action.armLongPressToken?.let { token ->
                            longPressJob?.cancel()
                            longPressJob = launch {
                                delay(config.longPressTimeoutMs)
                                applyTimers(
                                    stateMachine.onLongPressTimeout(
                                        token = token,
                                        currentRequestSerial = latestSerial,
                                        canHoldSpeed = latestCanHoldSpeed,
                                    ),
                                )
                            }
                        }
                        action.armDoubleTapToken?.let { token ->
                            doubleTapJob?.cancel()
                            doubleTapJob = launch {
                                delay(config.doubleTapTimeoutMs)
                                stateMachine.onDoubleTapTimeout(token, latestSerial)
                            }
                        }
                    }

                    try {
                        awaitPointerEventScope {
                            val pressedIds = LinkedHashSet<PointerId>()
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val width = size.width.toFloat()
                                val height = size.height.toFloat()
                                // Compose dispatches ACTION_CANCEL with pre-consumed up changes.
                                val isCancel = event.changes.any {
                                    it.changedToUpIgnoreConsumed() && it.isConsumed
                                }
                                if (isCancel) {
                                    pressedIds.clear()
                                    applyTimers(stateMachine.onPointerCancel(remainingPressedCount = 0))
                                    continue
                                }

                                // Track newly pressed pointers.
                                val downs = event.changes.filter { it.changedToDown() && !it.isConsumed }
                                for (down in downs) {
                                    pressedIds.add(down.id)
                                    down.consume()
                                    val action = stateMachine.onPointerDown(
                                        pointerId = down.id.value,
                                        position = down.position,
                                        timeMs = down.uptimeMillis,
                                        width = width,
                                        height = height,
                                        requestSerial = latestSerial,
                                        canDoubleTapSeek = latestCanDoubleTap,
                                        activePointerCount = pressedIds.size,
                                    )
                                    applyTimers(action)
                                }

                                // Track moves for active pointers.
                                if (event.type == PointerEventType.Move) {
                                    for (change in event.changes) {
                                        if (change.id in pressedIds && change.pressed) {
                                            change.consume()
                                            applyTimers(
                                                stateMachine.onPointerMove(
                                                    pointerId = change.id.value,
                                                    position = change.position,
                                                    width = width,
                                                    height = height,
                                                    activePointerCount = pressedIds.size,
                                                ),
                                            )
                                        }
                                    }
                                }

                                // Track releases / synthetic cancellations.
                                val ups = event.changes.filter { it.changedToUpIgnoreConsumed() }
                                if (ups.isNotEmpty()) {
                                    val isNormalRelease = event.type == PointerEventType.Release &&
                                        ups.any { it.changedToUp() }
                                    for (up in ups) {
                                        val tracked = pressedIds.remove(up.id)
                                        if (!tracked) continue
                                        up.consume()
                                        val action = if (isNormalRelease) {
                                            stateMachine.onPointerUp(
                                                pointerId = up.id.value,
                                                timeMs = up.uptimeMillis,
                                                currentRequestSerial = latestSerial,
                                                canDoubleTapSeek = latestCanDoubleTap,
                                                remainingPressedCount = pressedIds.size,
                                            )
                                        } else {
                                            stateMachine.onPointerCancel(remainingPressedCount = pressedIds.size)
                                        }
                                        applyTimers(action)
                                    }
                                } else if (pressedIds.isNotEmpty() && event.changes.none { it.pressed }) {
                                    pressedIds.clear()
                                    applyTimers(stateMachine.onPointerCancel(remainingPressedCount = 0))
                                }
                            }
                        }
                    } finally {
                        longPressJob?.cancel()
                        doubleTapJob?.cancel()
                        stateMachine.onExternalInterrupt()
                    }
                }
            },
    )
}
