package io.github.red060324.kirastream.data.rule

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DiagnosticTimelineTest {
    private val timeline = DiagnosticTimeline()
    private val source = "https://SENTINEL/path?token=SECRET"

    @Test
    fun separateRetriesAndNeverCorrelateSearchByTime() {
        val a = timeline.begin()
        val b = timeline.begin()
        timeline.record(source, DiagnosticEvent.Chapters, a, 200, 17)
        timeline.record(source, DiagnosticEvent.Empty, null, 200, 10)
        timeline.record(source, DiagnosticEvent.Candidate, b, 200, 120)
        timeline.record(source, DiagnosticEvent.TimedOut, a, 408, 15113)
        timeline.record(source, DiagnosticEvent.MediaError, b, 403)
        val entries = timeline.entries.value
        assertEquals(listOf(b.id, a.id, b.id, null, a.id), entries.map { it.operationId })
        assertEquals("HTTP 403 · 媒体读取失败", entries[0].summary)
        assertFalse(entries[1].summary.contains("408"))
        assertTrue(entries[1].heading.contains("15113"))
        assertFalse(entries[2].summary.contains("200"))
        assertTrue(entries[2].summary.contains("候选"))
        assertTrue(entries[3].summary.contains("无结果"))
        assertTrue(entries[3].summary.contains("200"))
    }

    @Test
    fun noPrivateStringsInMemoryOrExport() {
        val a = timeline.begin()
        timeline.record(source, DiagnosticEvent.ConnectionFailed, a, 0, 13)
        timeline.record("SENTINEL2", DiagnosticEvent.NoCandidate, null)
        val items = timeline.entries.value
        val text = items.joinToString("\n") { it.export() }
        for (s in listOf(text, items.toString())) {
            assertFalse(s.contains("SENTINEL"))
            assertFalse(s.contains("SECRET"))
            assertFalse(s.contains("HTTP 0"))
        }
        assertTrue(text.contains("连接失败"))
        assertNotEquals(items[0].source, items[1].source)
    }

    @Test
    fun clearDropsLateResultsAndNewRunsStartEmpty() {
        val old = timeline.begin()
        repeat(41) { timeline.record(source, DiagnosticEvent.Candidate, old) }
        assertEquals(40, timeline.entries.value.size)
        timeline.clear()
        timeline.record(source, DiagnosticEvent.MediaError, old, 403)
        assertTrue(timeline.entries.value.isEmpty())
        timeline.record(source, DiagnosticEvent.FirstFrame, timeline.begin())
        assertEquals(1, timeline.entries.value.size)
        assertTrue(DiagnosticTimeline().entries.value.isEmpty())
    }
}
