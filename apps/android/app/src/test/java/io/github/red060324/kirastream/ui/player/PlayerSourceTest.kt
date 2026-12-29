package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.offline.SniffPriorityCoordinator
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.DiagnosticOperation
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.data.rule.SniffedMediaStream
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceTest {
    private val payload = PlaybackLaunchPayload(
        bgmId = 42, rule = KazumiRule(name = "R", baseURL = "https://example.invalid/"),
        roads = listOf("A", "B").map { RuleChapterRoad(it, listOf(RuleEpisode("EP5", it))) },
    )

    private class Source(
        val lookup: suspend () -> OfflineDownloadItem? = { null },
        val sniff: suspend (String) -> CandidateResult = { CandidateResult.Missing },
    ) : PlayerSource {
        override suspend fun completed(key: Long) = lookup()
        override suspend fun resolve(row: RuleEpisode, operation: DiagnosticOperation?) = sniff(row.url)
    }

    @Test fun lateLookupAndPostMutexCompletionsNeverReachPlayerOrErrorCard() = runTest {
        for (failure in listOf(false, true)) {
            val latch = CompletableDeferred<Unit>()
            val calls = mutableListOf<String>()
            val mutex = SniffPriorityCoordinator()
            val a = PlaybackRequest(payload, 0, 0, 0)
            val b = PlaybackRequest(payload, 1, 0, 1)
            val last = PlaybackRequest(payload, 0, 0, 2)
            var active = a
            suspend fun load(request: PlaybackRequest, source: PlayerSource) {
                resolvePlayback(source, payload, request, null, { request === active },
                    { calls.add("route ${request.serial}") }, { calls.add("candidate ${request.serial}") })
            }
            val first = launch {
                load(a, Source(lookup = {
                    latch.await()
                    if (failure) error("query")
                    null
                }, sniff = { error("stale sniff") }))
            }
            runCurrent()
            assertTrue(calls.isEmpty())
            active = b
            val second = launch {
                load(b, Source { name ->
                    val result = mutex.runForeground { CandidateResult.Found(SniffedMediaStream(name, "", "")) }
                    latch.await()
                    if (failure) error("delayed failure")
                    result
                })
            }
            runCurrent()
            assertFalse(mutex.isForegroundActive())
            active = last
            load(last, Source { name -> mutex.runForeground { CandidateResult.Found(SniffedMediaStream(name, "", "")) } })
            latch.complete(Unit)
            first.join()
            second.join()
            assertEquals(listOf("route 1", "route 2", "candidate 2"), calls)
        }
    }

    @Test fun cancellationReleasesForegroundLockWithoutWaitingForAnOldSource() = runTest {
        val mutex = SniffPriorityCoordinator()
        val trace = mutableListOf<String>()
        val old = launch {
            val source = Source { mutex.runForeground { trace.add("B"); awaitCancellation() } }
            resolvePlayback(source, payload, PlaybackRequest(payload, 1, 0, 1), null,
                { true }, {}, { trace.add("stale") })
        }
        runCurrent()
        assertTrue(mutex.isForegroundActive())
        old.cancelAndJoin()
        assertFalse(mutex.isForegroundActive())
        val next = Source { mutex.runForeground { trace.add(it); CandidateResult.Missing } }
        resolvePlayback(next, payload, PlaybackRequest(payload, 0, 0, 2), null,
            { true }, {}, { trace.add(it.message) })
        assertEquals(listOf("B", "A", CandidateResult.Missing.message), trace)
    }

    @Test fun lookupCancellationAndFailureCannotSilentlyFallBackToOnline() = runTest {
        val routes = mutableListOf<PlaybackExecutionRoute>()
        val request = PlaybackRequest(payload, 0, 0, 0)
        suspend fun load(source: PlayerSource) {
            resolvePlayback(source, payload, request, null, { true }, routes::add, { fail("Unexpected sniff") })
        }
        try {
            load(Source(lookup = { throw CancellationException() }))
            fail("swallowed cancellation")
        } catch (_: CancellationException) {
            assertTrue(routes.isEmpty())
        }
        load(Source(lookup = { error("database unavailable") }))
        assertEquals(listOf(PlaybackExecutionRoute.Unavailable), routes)
        assertFalse(routes.single().isOnline())
        assertFalse(null.isOnline())
        assertTrue(PlaybackExecutionRoute.OnlineDirectStream.isOnline())
    }
}
