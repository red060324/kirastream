package io.github.red060324.kirastream.core.metrics

import io.github.red060324.kirastream.core.PlatformLock

enum class OperationResult { SUCCESS, EMPTY, FAILURE, INTERRUPTED, UNCONFIRMED }

data class OperationSample<K : Enum<K>>(
    val kind: K,
    val result: OperationResult,
    val elapsedMs: Long,
)

data class OperationSummary<K : Enum<K>>(
    val kind: K,
    val counts: Map<OperationResult, Int>,
    val medianMs: Long?,
    val p95Ms: Long?,
) {
    operator fun get(result: OperationResult): Int = counts[result] ?: 0
    val decided: Int get() = get(OperationResult.SUCCESS) + get(OperationResult.FAILURE)
}

/** Newest completed operations first. The caller owns the in-flight tickets, never the window. */
class OperationWindow<K : Enum<K>>(val capacity: Int) {
    init {
        require(capacity > 0)
    }

    class Ticket<K : Enum<K>> internal constructor(
        internal val kind: K,
        internal val startMs: Long,
        internal val epoch: Any,
    ) {
        internal var ended = false
    }

    private val lock = PlatformLock()
    private var epoch = Any()
    private val recent = ArrayDeque<OperationSample<K>>()

    fun begin(kind: K, nowMs: Long): Ticket<K> = lock.withLock { Ticket(kind, nowMs, epoch) }

    fun end(ticket: Ticket<K>, result: OperationResult, nowMs: Long) = lock.withLock {
        if (ticket.epoch !== epoch || ticket.ended) return@withLock
        ticket.ended = true
        if (ticket.startMs < 0 || nowMs < ticket.startMs) return@withLock
        if (recent.size == capacity) recent.removeLast()
        recent.addFirst(OperationSample(ticket.kind, result, nowMs - ticket.startMs))
    }

    fun clear() = lock.withLock {
        epoch = Any()
        recent.clear()
    }

    fun snapshot(): List<OperationSample<K>> = lock.withLock { recent.toList() }
}

/** Calculate outside the recording lock on one consistent snapshot. */
fun <K : Enum<K>> List<OperationSample<K>>.summaries(): List<OperationSummary<K>> =
    groupBy { it.kind }.map { (kind, rows) ->
        val sorted = rows.filter { it.result == OperationResult.SUCCESS }.map { it.elapsedMs }.sorted()
        val n = sorted.size
        val median = if (n == 0) null else {
            val low = sorted[(n - 1) / 2]
            low + (sorted[n / 2] - low) / 2
        }
        OperationSummary(
            kind,
            rows.groupingBy { it.result }.eachCount(),
            median,
            if (n == 0) null else sorted[n - 1 - n / 20],
        )
    }
