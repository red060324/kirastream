package io.github.red060324.kirastream.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.red060324.kirastream.data.rule.DiagnosticEvent
import io.github.red060324.kirastream.data.rule.DiagnosticOperation
import io.github.red060324.kirastream.data.rule.DiagnosticTimeline

/** Bound to one player. Never attribute a late callback to its new media item. */
@OptIn(UnstableApi::class)
internal class PlaybackDiagnostics(private val timeline: DiagnosticTimeline) : AnalyticsListener {
    private var source = ""
    private var operation: DiagnosticOperation? = null
    private var sequence = 0L
    private var currentId: String? = null
    private var rendered = false

    fun select(rule: String, selected: DiagnosticOperation?) {
        source = rule
        operation = selected
        currentId = null
    }

    fun loading(): String {
        rendered = false
        timeline.record(source, DiagnosticEvent.Loading, operation)
        val id = "media-${++sequence}"
        currentId = id
        return id
    }

    private fun AnalyticsListener.EventTime.mediaId(): String? {
        if (windowIndex !in 0 until timeline.windowCount) return null
        return timeline.getWindow(windowIndex, Timeline.Window()).mediaItem.mediaId
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        frame(eventTime.mediaId())
    }

    internal fun frame(id: String?) {
        if (id == null || id != currentId || rendered) return
        rendered = true
        timeline.record(source, DiagnosticEvent.FirstFrame, operation)
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        failure(eventTime.mediaId(), error.errorCode, error.cause)
    }

    internal fun failure(id: String?, code: Int, cause: Throwable?) {
        if (id == null || id != currentId) return
        val response = generateSequence(cause) { it.cause }.mapNotNull {
            when (it) {
                is RangeFailure -> it.code
                is HttpDataSource.InvalidResponseCodeException -> it.responseCode
                else -> null
            }
        }.firstOrNull() ?: 0
        val event = when (code) {
            in 2000..2999 -> DiagnosticEvent.MediaError
            in 3000..3999 -> DiagnosticEvent.ParseError
            in 4000..4999 -> DiagnosticEvent.DecodeError
            else -> DiagnosticEvent.PlayerError
        }
        timeline.record(source, event, operation, response)
        currentId = null
    }
}
