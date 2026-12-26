package io.github.red060324.kirastream.core.metrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationWindowTest {
    private enum class Action { FIRST, SECOND }

    @Test
    fun membershipAndTailsAreCalculatedOnlyFromSuccessfulObservations() {
        val window = OperationWindow<Action>(100)
        fun add(duration: Long, result: OperationResult, kind: Action = Action.FIRST) {
            window.end(window.begin(kind, 90L), result, 90L + duration)
        }
        listOf(10L, 20L, 30L, 1000L).forEach { add(it, OperationResult.SUCCESS) }
        add(4500, OperationResult.FAILURE)
        add(100, OperationResult.INTERRUPTED)
        add(50, OperationResult.UNCONFIRMED)
        add(65, OperationResult.EMPTY, Action.SECOND)
        val summary = window.snapshot().summaries().associateBy { it.kind }
        val first = summary.getValue(Action.FIRST)
        assertEquals(25L, first.medianMs)
        assertEquals(1000L, first.p95Ms)
        assertEquals(4, first[OperationResult.SUCCESS])
        assertEquals(5, first.decided)
        val second = summary.getValue(Action.SECOND)
        assertNull(second.medianMs)
        assertNull(second.p95Ms)
        assertEquals(0, second.decided)
        window.clear()
        (1L..19L).forEach { add(it, OperationResult.SUCCESS) }
        add(1000, OperationResult.SUCCESS)
        assertEquals(19L, window.snapshot().summaries().single().p95Ms)
    }

    @Test
    fun completedOrderDuplicateClockRegressionClearAndStaleTickets() {
        val w = OperationWindow<Action>(2)
        val first = w.begin(Action.FIRST, 1)
        val second = w.begin(Action.SECOND, 4)
        w.end(second, OperationResult.EMPTY, 10)
        w.end(first, OperationResult.SUCCESS, 11)
        w.end(second, OperationResult.SUCCESS, 15)
        w.end(w.begin(Action.SECOND, 19), OperationResult.SUCCESS, 18)
        val old = w.snapshot()
        assertEquals(listOf(10L, 6L), old.map { it.elapsedMs })
        w.end(w.begin(Action.FIRST, 23), OperationResult.FAILURE, 23)
        assertEquals(listOf(0L, 10L), w.snapshot().map { it.elapsedMs })
        assertEquals(1, w.snapshot().summaries().size)
        val stale = w.begin(Action.FIRST, 23)
        w.clear()
        w.end(stale, OperationResult.SUCCESS, 25)
        assertTrue(w.snapshot().isEmpty())
        assertEquals(2, old.size)
        w.end(w.begin(Action.FIRST, 25), OperationResult.SUCCESS, 30)
        assertEquals(5L, w.snapshot().single().elapsedMs)
    }
}
