package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class ResolutionCoreTest {
    private val hit = RuleSearchHit("source", "show", "/id")

    @Test
    fun preservesIndividualFailuresWithoutDroppingAliasHits() = runTest {
        for (sequence in listOf("00", "01", "10", "11", "1+", "0+", "+1")) {
            val calls = mutableListOf<String>()
            val result = searchAliases(listOf("first", "second"), { true }) { key ->
                calls += key
                when (sequence[calls.lastIndex]) {
                    '1' -> Result.failure(IOException("offline"))
                    '+' -> Result.success(listOf(hit))
                    else -> Result.success(emptyList())
                }
            }!!
            assertEquals(if ('+' in sequence.substringBefore('1')) listOf(hit) else emptyList<RuleSearchHit>(), result.hits, sequence)
            assertEquals(sequence.substringBefore('+').contains('1'), result.failure != null, sequence)
            assertEquals(if (sequence.first() != '0') listOf("first") else listOf("first", "second"), calls)
        }
    }

    @Test
    fun noStaleSearchOrSwallowedCancellation() = runTest {
        var current = true
        assertNull(
            searchAliases(listOf("old", "alias"), { current }) {
                current = false
                Result.success(listOf(hit))
            },
        )
        try {
            searchAliases(listOf("new"), { true }) { Result.failure(CancellationException()) }
            fail("cancelled search became a failure")
        } catch (_: CancellationException) {
        }
    }

    @Test
    fun localOutcomesDoNotClaimHttpOrPlayback() {
        assertFalse(CandidateResult.Missing.message.contains("超时"))
        assertTrue(CandidateResult.TimedOut.message.contains("超时"))
        val timeline = DiagnosticTimeline()
        timeline.record("rule", DiagnosticEvent.Candidate, null, 200)
        assertFalse(timeline.entries.value.first().summary.contains("HTTP"))
        timeline.record("rule", DiagnosticEvent.SearchError, null, 408)
        assertTrue(timeline.entries.value.first().summary.contains("HTTP 408"))
    }
}
