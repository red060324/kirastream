package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Measurement
import kotlin.math.abs

/** Main-thread state for a single playback launch, including retries and episode changes. */
internal class PlaybackProgress(
    private val initialEpisode: Long,
    initialPositionMs: Long,
    private val start: Measurement? = null,
) {
    private var resumeMs = initialPositionMs.takeIf { it > 3_000L }
    private var requested = false
    private var media: Any? = null
    private var operation = Operation(null)
    private var rendered = false
    private var canSave = false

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

    fun invalidate(selectedEpisode: Long = initialEpisode) {
        if (selectedEpisode != initialEpisode) {
            start?.interrupt()
            resumeMs = null
        }
        media = null
        requested = false
        rendered = false
        canSave = false
    }

    fun open(episode: Long, tag: Any): Operation {
        invalidate(episode)
        media = tag
        return Operation(null).also { operation = it }
    }

    fun isCurrent(tag: Any?) = tag != null && tag === media

    fun requestResume(): Long? {
        if (media == null || requested || !operationIsOpening) return null
        return resumeMs?.also { requested = true }
    }

    fun onSeek(previousPositionMs: Long, positionMs: Long, roomSync: Boolean = false): Operation {
        if (!requested && !roomSync) start?.interrupt()
        // Media3 can acknowledge an unchanged seek without rendering another first frame.
        if (canSave && previousPositionMs == positionMs) return operation
        if (!requested) resumeMs = null
        requested = false
        rendered = false
        canSave = false
        return Operation(resumeMs ?: positionMs).also { operation = it }
    }

    fun onRenderedFrame(tag: Any?, renderTimeMs: Long, eventPositionMs: Long) {
        if (isCurrent(tag) && operation.wasRendered(renderTimeMs) && operation.matches(eventPositionMs)) {
            rendered = true
        }
    }

    /** Returns true exactly once when the pending resume has a ready timeline and matching frame. */
    fun confirm(positionMs: Long, ready: Boolean): Boolean {
        if (!ready || canSave || requested || !rendered || !operation.matches(positionMs)) return false
        val resumed = resumeMs != null
        if (resumed && operationIsOpening) return false
        resumeMs = null
        canSave = true
        start?.finish(OperationResult.SUCCESS)
        return resumed
    }

    /** An end before the target frame is a failed resume, even if Media3 reported no error. */
    fun onPlaybackEnded(): String? {
        start?.finish(if (resumeMs != null) OperationResult.FAILURE else OperationResult.UNCONFIRMED)
        if (resumeMs == null) return null
        invalidate()
        return rangeError()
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
