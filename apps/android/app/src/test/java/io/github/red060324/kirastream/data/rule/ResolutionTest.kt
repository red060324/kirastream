package io.github.red060324.kirastream.data.rule

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ResolutionTest {
    private val hit = RuleSearchHit("source", "show", "/id")

    @Test fun preservesIndividualFailuresWithoutDroppingAliasHits() = runBlocking {
        for (sequence in listOf("00","01","10","11","1+","0+","+1")) {
            val calls = mutableListOf<String>()
            val result = searchAliases(listOf("first","second"), { true }) { key ->
                calls += key
                when(sequence[calls.lastIndex]) {
                    '1' -> Result.failure(IOException("offline"))
                    '+' -> Result.success(listOf(hit))
                    else -> Result.success(emptyList())
                }
            }!!
            assertEquals(sequence, if ('+' in sequence.substringBefore('1')) listOf(hit) else emptyList<RuleSearchHit>(), result.hits)
            assertEquals(sequence, sequence.substringBefore('+').contains('1'), result.failure != null)
            assertEquals(if (sequence.first() != '0') listOf("first") else listOf("first","second"), calls)
        }
    }

    @Test fun noStaleSearchOrSwallowedCancellation() = runBlocking {
        var current = true
        assertNull(searchAliases(listOf("old","alias"), { current }) {
            current = false
            Result.success(listOf(hit))
        })
        try {
            searchAliases(listOf("new"), { true }) { Result.failure(CancellationException()) }
            fail("cancelled search became a failure")
        } catch (_: CancellationException) {}
    }

    private fun session() = ActiveSniffSession(File("."), "https://example.invalid/episode", false, "", "test")

    @Test fun callbacksCannotMoveFromOldPageToNewSelection() = runBlocking {
        val callbacks = listOf<(KiraSniffJsBridge) -> Unit>(
            { it.onM3u8Found("https://example.invalid/old.m3u8","GET",null) },
            { it.onVideoFound("https://example.invalid/old.mp4") },
            { it.onIframeFound("https://example.invalid/player?url=https://example.invalid/old.mp4") },
        )
        for (send in callbacks) {
            val a = session()
            val bridge = KiraSniffJsBridge(a)
            a.deferred.cancel()
            val b = session()
            val current = KiraSniffJsBridge(b)
            send(bridge)
            assertFalse(b.deferred.isCompleted)
            current.onVideoFound("https://example.invalid/current.mp4")
            send(bridge)
            assertEquals("https://example.invalid/current.mp4", b.deferred.await().streamUrl)
        }
    }

    @Test fun localOutcomesDoNotClaimHttpOrPlayback() {
        assertFalse(CandidateResult.Missing.message.contains("超时"))
        assertTrue(CandidateResult.TimedOut.message.contains("超时"))
        val timeline = DiagnosticTimeline()
        timeline.record("rule", DiagnosticEvent.Candidate, null, 200)
        assertFalse(timeline.entries.value.first().summary.contains("HTTP"))
        timeline.record("rule", DiagnosticEvent.SearchError, null, 408)
        assertTrue(timeline.entries.value.first().summary.contains("HTTP 408"))
    }
}
