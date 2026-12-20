package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.data.rule.DiagnosticTimeline
import org.junit.Assert.*
import org.junit.Test

class PlaybackDiagnosticsTest {
    @Test fun oldMediaCannotReportFailureOrFrameForTheNextSelection() {
        val events = DiagnosticTimeline()
        val log = PlaybackDiagnostics(events)
        val a = events.begin()
        log.select("untrusted", a)
        val old = log.loading()
        val b = events.begin()
        log.select("untrusted", b)
        val next = log.loading()
        log.frame(old)
        log.failure(old, 2004, RangeFailure(403))
        assertEquals(2, events.entries.value.size)
        log.failure(next,2004,java.io.IOException(RangeFailure(403)))
        assertEquals("HTTP 403 · 媒体读取失败",events.entries.value.first().summary)
        assertEquals(b.id,events.entries.value.first().operationId)
        val retry = log.loading()
        assertFalse(events.entries.value.any { it.summary.contains("已出帧") })
        log.frame(next)
        log.frame(retry)
        log.frame(retry)
        assertEquals(1,events.entries.value.count { it.summary.contains("已出帧") })
    }
}
