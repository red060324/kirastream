package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Measurement
import kotlin.math.abs

/** Main-thread state for a single playback launch, including retries, episode changes, and road switches. */
internal class PlaybackProgress(
    private val initialEpisode: Long,
    initialPositionMs: Long,
    private val start: Measurement? = null,
) {
    private var resumeEpisode: Long? = initialPositionMs.takeIf { it > 3_000L }?.let { initialEpisode }
    private var resumeMs: Long? = initialPositionMs.takeIf { it > 3_000L }
    private var pendingManualSeekMs: Long? = null
    private var requested = false
    private var media: Any? = null
    private var operation = Operation(null)
    private var rendered = false
    private var canSave = false

    sealed interface ResumeReadyDecision {
        data object None : ResumeReadyDecision
        data class Seek(val targetMs: Long) : ResumeReadyDecision
        data class Unrecoverable(val message: String) : ResumeReadyDecision
    }

    // A fresh listener is queued on the playback thread for each source and seek. A late
    // callback can only update its own operation, even on a retry to the same timestamp.
    class Operation(val targetMs: Long?) {
        @Volatile private var frameTimeMs: Long? = null

        fun matches(positionMs: Long) = targetMs == null || abs(positionMs - targetMs) <= 1_000L

        fun onFrameMetadata(positionMs: Long, elapsedMs: Long) {
            if (frameTimeMs == null && matches(positionMs)) frameTimeMs = elapsedMs
        }

        fun wasRendered(renderTimeMs: Long) = frameTimeMs?.let { renderTimeMs >= it } == true
    }

    val hasPendingNonZeroResume: Boolean
        get() = (resumeMs ?: 0L) > 0L

    val hasPendingResume: Boolean
        get() = resumeMs != null

    val pendingResumeTargetMs: Long?
        get() = resumeMs

    /**
     * Captures the authoritative position for a trusted solo same-episode road switch
     * right before the old selection is invalidated:
     * 1. Most recent unconfirmed manual seek target (if active on current media).
     * 2. Existing unconfirmed resume target (even if original media only rendered 0s or errored).
     * 3. Confirmed saveable live position of the active media (0ms and short positions are valid).
     * 4. Null when media is errored or unconfirmed with no trusted target.
     */
    fun captureCarryOver(tag: Any?, currentPositionMs: Long, mediaActive: Boolean): Long? {
        if (mediaActive && isCurrent(tag)) {
            pendingManualSeekMs?.let { return it }
        }
        resumeMs?.let { return it }
        if (mediaActive) {
            positionForSave(tag, currentPositionMs)?.let { return it }
        }
        return null
    }

    /**
     * Installs a solo same-episode carry-over target scoped to [episode] (works for startup
     * and non-startup episodes alike). `0L` is a valid target requiring a verified origin frame.
     */
    fun carryOver(episode: Long, targetMs: Long?) {
        pendingManualSeekMs = null
        media = null
        requested = false
        rendered = false
        canSave = false
        if (targetMs != null) {
            resumeEpisode = episode
            resumeMs = targetMs.coerceAtLeast(0L)
        } else {
            resumeEpisode = null
            resumeMs = null
        }
    }

    /** Discards solo resume / manual carry-over targets when connecting or entering a Watch Party room. */
    fun clearPendingTargetsForRoom() {
        resumeEpisode = null
        resumeMs = null
        pendingManualSeekMs = null
        requested = false
    }

    /**
     * Fails the current media attempt (invalidating its tag so late READY / frame / ENDED callbacks
     * are dropped) while keeping any pending resume target so the user can retry or switch roads.
     */
    fun failCurrentAttempt() {
        pendingManualSeekMs = null
        media = null
        requested = false
        rendered = false
        canSave = false
    }

    fun invalidate(selectedEpisode: Long = resumeEpisode ?: initialEpisode, keepResume: Boolean = true) {
        if (!keepResume || selectedEpisode != initialEpisode) {
            start?.interrupt()
        }
        if (!keepResume || (resumeEpisode != null && selectedEpisode != resumeEpisode)) {
            resumeEpisode = null
            resumeMs = null
        }
        pendingManualSeekMs = null
        media = null
        requested = false
        rendered = false
        canSave = false
    }

    fun open(episode: Long, tag: Any): Operation {
        invalidate(episode)
        media = tag
        // A 0ms carry-over target needs a verified origin frame belonging to this request,
        // without issuing a redundant seekTo(0).
        val initialTarget = if (resumeMs == 0L && resumeEpisode == episode) 0L else null
        return Operation(initialTarget).also { operation = it }
    }

    fun isCurrent(tag: Any?) = tag != null && tag === media

    fun requestResume(): Long? {
        if (media == null || requested || !operationIsOpening) return null
        return resumeMs?.takeIf { it > 0L }?.also { requested = true }
    }

    /**
     * Evaluates a pending non-zero resume target once Media3 enters STATE_READY.
     * Rejects unseekable streams, unknown/zero durations, or targets >= duration immediately
     * so error playback never starts from 0s or auto-advances.
     */
    fun evaluateReadyForResume(durationMs: Long, isSeekable: Boolean): ResumeReadyDecision {
        if (media == null || requested || !operationIsOpening) return ResumeReadyDecision.None
        val target = resumeMs?.takeIf { it > 0L } ?: return ResumeReadyDecision.None
        if (!isSeekable || durationMs <= 0L || target >= durationMs) {
            start?.finish(OperationResult.FAILURE)
            val error = rangeError()
            failCurrentAttempt()
            return ResumeReadyDecision.Unrecoverable(error)
        }
        requested = true
        return ResumeReadyDecision.Seek(target)
    }

    fun onSeek(previousPositionMs: Long, positionMs: Long, roomSync: Boolean = false): Operation {
        if (!requested && !roomSync) start?.interrupt()
        // Media3 can acknowledge an unchanged seek without rendering another first frame.
        if (canSave && previousPositionMs == positionMs) return operation
        val wasResumeSeek = requested
        if (!wasResumeSeek) {
            resumeEpisode = null
            resumeMs = null
            pendingManualSeekMs = if (roomSync) null else positionMs.coerceAtLeast(0L)
        }
        requested = false
        rendered = false
        canSave = false
        return Operation(resumeMs ?: positionMs.coerceAtLeast(0L)).also { operation = it }
    }

    fun onRenderedFrame(tag: Any?, renderTimeMs: Long, eventPositionMs: Long) {
        if (isCurrent(tag) && operation.wasRendered(renderTimeMs) && operation.matches(eventPositionMs)) {
            rendered = true
        }
    }

    /** Returns true exactly once when a non-zero pending resume has a ready timeline and matching frame. */
    fun confirm(positionMs: Long, ready: Boolean): Boolean {
        if (!ready || canSave || requested || !rendered || !operation.matches(positionMs)) return false
        val pending = resumeMs
        val isZeroTarget = pending == 0L
        val resumedNonZero = pending != null && pending > 0L
        if (resumedNonZero && operationIsOpening) return false
        if (isZeroTarget && operation.targetMs != 0L) return false
        resumeEpisode = null
        resumeMs = null
        pendingManualSeekMs = null
        canSave = true
        start?.finish(OperationResult.SUCCESS)
        return resumedNonZero
    }

    /** An end before the target frame is a failed resume, even if Media3 reported no error. */
    fun onPlaybackEnded(): String? {
        start?.finish(if (resumeMs != null) OperationResult.FAILURE else OperationResult.UNCONFIRMED)
        if (resumeMs == null) return null
        val error = rangeError()
        failCurrentAttempt()
        return error
    }

    private val operationIsOpening get() = operation.targetMs == null

    fun positionForSave(tag: Any?, positionMs: Long): Long? =
        if (isCurrent(tag) && canSave) positionMs.coerceAtLeast(0L) else null

    fun rangeError() = when {
        resumeMs != null -> "当前线路无法恢复上次进度，请重试或切换线路"
        !operationIsOpening && !canSave -> "当前线路无法准确跳到该位置，请重试或切换线路"
        else -> "当前线路视频读取失败，请重试或切换线路"
    }
}
