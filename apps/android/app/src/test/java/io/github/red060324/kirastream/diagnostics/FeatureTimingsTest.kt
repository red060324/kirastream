package io.github.red060324.kirastream.diagnostics

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.core.metrics.OperationSample
import io.github.red060324.kirastream.core.metrics.summaries
import io.github.red060324.kirastream.ui.player.PlaybackProgress
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class FeatureTimingsTest {
    private var now = 10L
    private val timings = FeatureTimings { now }

    @Test
    fun launchOnlyOnceEvenWhenRestoredOrStartedByNotificationOrRoom() {
        for ((normal, restore, onboarding) in listOf(
            Triple(false, false, false), Triple(false, false, true), Triple(true, true, false),
        )) {
            val process = FeatureTimings { now }
            assertNull(process.firstOpen(0, normal, restore, onboarding))
            assertNull(process.firstOpen(3, true, false, false))
        }
        val first = timings.firstOpen(5, true, false, true)!!
        assertNull(timings.firstOpen(8, true, false, false))
        first.finish(OperationResult.SUCCESS)
        assertEquals(OperationSample(Feature.INTRO, OperationResult.SUCCESS, 5L), timings.snapshot().single())
    }

    @Test
    fun identityBeatsRouteAndUnmeasuredNavigationNeverClaimsAnOldClick() {
        val pages = PageTimings(timings, null)
        val a = String(charArrayOf('x'))
        val b = String(charArrayOf('x'))
        pages.navigate(Feature.DETAIL) { pages.changed(a) }
        val first = pages.forEntry(a, Feature.DETAIL)!!
        now += 3
        pages.navigate(Feature.DETAIL) { pages.changed(b) }
        first.finish(OperationResult.SUCCESS)
        assertNull(pages.forEntry(a, Feature.DETAIL))
        assertNull(pages.forEntry(b, Feature.HOME))
        val next = pages.forEntry(b, Feature.DETAIL)!!
        now += 12
        pages.changed(null)
        next.finish(OperationResult.SUCCESS)
        pages.navigate(Feature.TAB_ANIME) { /* state saved, no destination */ }
        pages.changed(b)
        assertNull(pages.forEntry(b, Feature.TAB_ANIME))
        assertEquals(listOf(0L, 12L, 3L), timings.snapshot().map { it.elapsedMs })
        assertTrue(timings.snapshot().all { it.result == OperationResult.INTERRUPTED })
    }

    @Test
    fun outcomeRacesAndClearDoNotReviveOldSamples() {
        val entry = timings.begin(Feature.AUDIO)!!
        val ready = CountDownLatch(1)
        val workers = List(24) { index ->
            thread {
                ready.await()
                repeat(10) { entry.finish(OperationResult.entries[index % 5]) }
            }
        }
        ready.countDown()
        workers.forEach { it.join() }
        assertEquals(1, timings.snapshot().size)
        val old = timings.begin(Feature.AI)!!
        timings.clear()
        old.finish(OperationResult.SUCCESS)
        assertTrue(timings.snapshot().isEmpty())
        repeat(130) { ms ->
            val ticket = timings.begin(Feature.DETAIL)!!
            now += ms
            ticket.finish(OperationResult.SUCCESS)
        }
        assertEquals((129L downTo 30L).toList(), timings.snapshot().map { it.elapsedMs })
        assertEquals(124L, timings.snapshot().summaries().single().p95Ms)
        assertTrue(FeatureTimings { now }.snapshot().isEmpty())
    }

    @Test
    fun failedClockIsInertEvenWhileNavigatingAndContainsNoFreeText() {
        val broken = FeatureTimings { error("private text") }
        var navigated = false
        PageTimings(broken, null).navigate(Feature.KEYWORD) { navigated = true }
        assertTrue(navigated)
        broken.firstOpen(0L, true, false, true)!!.interrupt()
        assertTrue(broken.snapshot().isEmpty())
        assertEquals(setOf("kind", "result", "elapsedMs"), OperationSample::class.java.declaredFields.map { it.name }.toSet())
        assertNull(contentResult(loading = true, hasRows = true, failed = false))
        assertEquals(OperationResult.FAILURE, contentResult(false, false, true))
        assertEquals(OperationResult.EMPTY, contentResult(false, false, false))
    }

    @Test
    fun videoReadyAndRenderedAreBothRequiredIncludingOrdinaryNonResumeStart() {
        for (target in listOf(0L, 60_000L)) {
            for (readyFirst in listOf(false, true)) {
                timings.clear()
                val start = timings.begin(Feature.VIDEO)!!
                val progress = PlaybackProgress(7, target, start)
                val old = Any()
                progress.open(7, old).onFrameMetadata(0, 1)
                now += 200 // resolution and automatic recovery both belong to this session
                val current = Any()
                val opening = progress.open(7, current)
                val operation = if (target > 0) {
                    opening.onFrameMetadata(0, 1)
                    progress.onRenderedFrame(current, 1, 0)
                    assertFalse(progress.confirm(0, true))
                    assertEquals(target, progress.requestResume())
                    progress.onSeek(0, target)
                } else opening
                operation.onFrameMetadata(target, 5)
                progress.onRenderedFrame(old, 6, target)
                progress.onRenderedFrame(current, 4, target)
                if (readyFirst) assertFalse(progress.confirm(target, true))
                assertNull(progress.positionForSave(current, target))
                assertTrue(timings.snapshot().isEmpty())
                progress.onRenderedFrame(current, 6, target)
                if (!readyFirst) assertFalse(progress.confirm(target, false))
                assertTrue(timings.snapshot().isEmpty())
                now += 70
                assertEquals(target > 0, progress.confirm(target, true))
                assertEquals(target, progress.positionForSave(current, target))
                assertFalse(progress.confirm(target, true))
                assertEquals(OperationSample(Feature.VIDEO, OperationResult.SUCCESS, 270L), timings.snapshot().single())
            }
        }
    }

    @Test
    fun videoEndOrChangedTargetIsFinalEvenIfRetriedAndRendered() {
        for ((expected, initial) in listOf(
            OperationResult.UNCONFIRMED to 0L, OperationResult.FAILURE to 60_000L, OperationResult.INTERRUPTED to 0L,
        )) {
            timings.clear()
            val media = Any()
            val progress = PlaybackProgress(7, initial, timings.begin(Feature.VIDEO))
            progress.open(7, Any())
            now += 34
            if (expected == OperationResult.INTERRUPTED) progress.onSeek(0L, 25_000L)
            else assertEquals(initial > 0, progress.onPlaybackEnded() != null)
            progress.open(7, media).onFrameMetadata(0, 1)
            progress.onRenderedFrame(media, 2, 0)
            progress.confirm(0, true)
            assertEquals(OperationSample(Feature.VIDEO, expected, 34L), timings.snapshot().single())
        }
    }
}
