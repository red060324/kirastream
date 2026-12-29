package io.github.red060324.kirastream.ui.player

/**
 * Single authoritative millisecond calculation shared by the floating preview badge,
 * left clock label, and final `player.seekTo(...)` commit so they never diverge at
 * rounding boundaries (e.g. 1,440,000ms * 0.35f).
 */
internal fun sliderPreviewPositionMs(fraction: Float, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    return (durationMs.toDouble() * fraction.coerceIn(0f, 1f).toDouble())
        .toLong()
        .coerceIn(0L, durationMs)
}

/**
 * Pure session state machine isolating a single slider scrub/tap/accessibility adjustment:
 * - Tracks an active session generation (`sessionId`) so media changes, retries, rotation,
 *   PiP, or control disposal invalidate any late completion callback.
 * - Requires positive evidence of a normal pointer release for pointer-driven scrubs, so
 *   `ACTION_CANCEL` cannot commit a seek even if Material3 Slider fires `onValueChangeFinished`
 *   before the cancel event is observed.
 * - Allows non-pointer accessibility `SetProgress` actions (where `pointerActive == false`)
 *   to commit once normally.
 */
internal class SliderPreviewSession {
    var sessionId: Long = 1L
        private set

    var previewFraction: Float? = null
        private set

    var previewTargetMs: Long? = null
        private set

    var pointerActive: Boolean = false
        private set

    private var normalPointerUpSeen: Boolean = false
    private var pointerCancelled: Boolean = false
    private var awaitingPointerOutcome: Boolean = false

    val isPreviewVisible: Boolean
        get() = previewTargetMs != null

    /** Called on PointerEventPass.Initial when a pointer presses down on the slider. */
    fun onPointerDown(activeSessionId: Long = sessionId) {
        if (activeSessionId != sessionId) return
        pointerActive = true
        normalPointerUpSeen = false
        pointerCancelled = false
        awaitingPointerOutcome = false
    }

    /** Called by Material3 Slider `onValueChange` (drag, tap, or accessibility SetProgress). */
    fun onValueChange(fraction: Float, durationMs: Long, activeSessionId: Long = sessionId): Long? {
        if (activeSessionId != sessionId || durationMs <= 0L || pointerCancelled) return null
        val clamped = fraction.coerceIn(0f, 1f)
        val target = sliderPreviewPositionMs(clamped, durationMs)
        previewFraction = clamped
        previewTargetMs = target
        return target
    }

    /**
     * Called on PointerEventPass.Initial when all pointers lift cleanly (`PointerEventType.Release`,
     * not `ACTION_CANCEL`). If `onValueChangeFinished` already arrived earlier for this pointer
     * gesture, commits and returns the target position once now.
     */
    fun onPointerNormalUp(activeSessionId: Long = sessionId): Long? {
        if (activeSessionId != sessionId) return null
        pointerActive = false
        normalPointerUpSeen = true
        if (awaitingPointerOutcome && !pointerCancelled) {
            val target = previewTargetMs
            clearInteraction()
            return target
        }
        return null
    }

    /**
     * Called on `ACTION_CANCEL` or synthetic pointer cancellation. Clears preview and ensures
     * any preceding or subsequent `onValueChangeFinished` commits nothing.
     */
    fun onPointerCancel(activeSessionId: Long = sessionId) {
        if (activeSessionId != sessionId) return
        pointerCancelled = true
        pointerActive = false
        normalPointerUpSeen = false
        awaitingPointerOutcome = false
        previewFraction = null
        previewTargetMs = null
    }

    /**
     * Called by Material3 Slider `onValueChangeFinished`.
     * Returns the single authoritative target in milliseconds to seek to, or `null` if cancelled,
     * stale, or still awaiting positive proof of a normal pointer release.
     */
    fun onValueChangeFinished(activeSessionId: Long = sessionId): Long? {
        if (activeSessionId != sessionId) return null
        if (pointerCancelled) {
            clearInteraction()
            return null
        }
        val target = previewTargetMs ?: run {
            clearInteraction()
            return null
        }
        if (pointerActive && !normalPointerUpSeen) {
            // Slider notified finished while pointer has not yet shown a normal release
            // (e.g. ACTION_CANCEL arriving after onValueChangeFinished). Wait for positive proof.
            awaitingPointerOutcome = true
            return null
        }
        clearInteraction()
        return target
    }

    /** Invalidates the active session on media/road/retry/rotation/PiP/disposal transitions. */
    fun invalidate() {
        sessionId++
        clearInteraction()
    }

    private fun clearInteraction() {
        previewFraction = null
        previewTargetMs = null
        pointerActive = false
        normalPointerUpSeen = false
        pointerCancelled = false
        awaitingPointerOutcome = false
    }
}
