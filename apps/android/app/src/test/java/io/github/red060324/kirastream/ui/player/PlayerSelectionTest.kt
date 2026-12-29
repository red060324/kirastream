package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.policy.RoadMatch
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSelectionTest {
    private val a = (1..7).map { "第${it}集" }
    private val b = listOf("SP1", "EP1", "EP2", "EP3", "EP4", "EP5", "EP7", "EP6")
    private fun launch(vararg roads: List<String>, start: Int = 0) = PlaybackLaunchPayload(
        bgmId = 42, episodeId = 4205, initialEpisodeIndex = 4, initialRoadIndex = start,
        rule = KazumiRule(name = "local", baseURL = "https://example.invalid/"),
        initialPositionMs = 420_000,
        roads = roads.mapIndexed { r, titles ->
            RuleChapterRoad("R$r", titles.mapIndexed { i, t -> RuleEpisode(t, "$r/$i") })
        },
        catalogEpisodes = (1..1000).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") },
    )

    private fun TestScope.player(vararg roads: List<String>, start: Int = 0) =
        PlayerSelection(launch(*roads, start = start), this, StandardTestDispatcher(testScheduler))

    @Test fun errorCardWrapsButDropdownChoosesExactRoadAndPreservesPendingResume() = runTest {
        val player = player(b, a, emptyList(), start = 1)
        val origin = player.request
        assertEquals(0, player.nextRoad)
        player.switch(origin, 2)
        assertSame(origin, player.request)
        player.switch(origin, player.nextRoad!!)
        advanceUntilIdle()
        val selected = player.request
        assertEquals("0/5", selected.episode?.url)
        assertEquals(4205L, selected.key)
        player.progress.open(selected.key, Any())
        assertEquals(420_000L, player.progress.requestResume())
        player.selectRow(selected, 6)
        assertEquals(4207L, player.request.key)
        player.selectRow(selected, 4)
        assertEquals(4207L, player.request.key)
        assertNull(player(a, emptyList()).nextRoad)

        val multiple = player(a, emptyList(), b, a)
        assertEquals(2, multiple.nextRoad)
        multiple.switch(multiple.request, 3)
        advanceUntilIdle()
        assertEquals("3/4", multiple.request.episode?.url)
    }

    @Test fun manualChoiceClearsResumeEvenWhenEpisodeKeyMatches() = runTest {
        val player = player(a, listOf("EP5", "第5集", "EP6"))
        val original = player.request
        player.switch(original, 1)
        advanceUntilIdle()
        val picker = player.choice!!
        assertEquals(RoadMatch.Choose.DUPLICATE, picker.reason)
        assertSame(original, player.request)
        player.choose(picker, 1)
        player.choose(picker, 0)
        val selected = player.request
        assertEquals("1/1", selected.episode?.url)
        assertEquals(4205L, selected.key)
        player.progress.open(selected.key, Any())
        assertNull(player.progress.requestResume())
        player.selectRow(selected, 2)
        assertEquals(4206L, player.request.key)
    }

    @Test fun cancelDismissRetryAndAutoplayInvalidateTheOldPicker() = runTest {
        repeat(4) { action ->
            val player = player(a, a.take(3))
            val original = player.request
            val tag = Any()
            player.progress.open(original.key, tag)
            player.switch(original, 1)
            advanceUntilIdle()
            val picker = requireNotNull(player.choice)
            assertEquals(RoadMatch.Choose.MISSING, picker.reason)
            assertTrue(player.progress.isCurrent(tag))
            when (action) {
                0 -> player.cancelChoice(picker)
                1 -> player.retry(original)
                2 -> player.selectRow(original, original.row + 1)
                3 -> player.close()
            }
            assertNull(player.choice)
            player.choose(picker, 1)
            assertEquals(0, player.request.road)
            assertEquals(if (action == 2) 5 else 4, player.request.row)
            if (action == 0) {
                assertSame(original, player.request)
                assertTrue(player.progress.isCurrent(tag))
            } else assertFalse(player.progress.isCurrent(tag))
        }
    }

    @Test fun currentRoadDoesNothingWhileRetryAndBackToSameRowInvalidateOldCallbacks() = runTest {
        val player = player(a, b)
        val original = player.request
        player.switch(original, 0)
        assertSame(original, player.request)
        player.selectRow(original, 4)
        assertEquals(1L, player.request.serial)
        val firstA = player.request
        player.switch(firstA, 1)
        advanceUntilIdle()
        val second = player.request
        player.switch(second, 0)
        advanceUntilIdle()
        assertFalse(player.current(firstA))
        assertFalse(player.current(second))
        assertEquals(3L, player.request.serial)
        assertEquals("0/4", player.request.episode?.url)
        player.retry(firstA)
        assertEquals(3L, player.request.serial)
    }

    @Test fun aThousandRowsDoNotHoldUpAnotherSelectionCancellationOrExit() = runTest {
        val long = (1..1000).map { "EP$it" }
        val reverse = long.reversed()
        repeat(3) { action ->
            val queue = ArrayDeque<Runnable>()
            val work = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    queue.addLast(block)
                }
            }
            val selection = PlayerSelection(launch(long, reverse, long), this, work)
            val first = selection.request
            selection.switch(first, 1)
            runCurrent()
            // Worker is paused. The page must still accept another user intent.
            assertNotNull(selection.choice)
            when (action) {
                0 -> selection.switch(first, 2)
                1 -> selection.cancelChoice()
                2 -> selection.close()
            }
            runCurrent()
            while (queue.isNotEmpty()) queue.removeFirst().run()
            advanceUntilIdle()
            assertNull(selection.choice)
            if (action == 0) assertEquals("2/4", selection.request.episode?.url)
            else assertSame(first, selection.request)
        }
    }

    @Test fun onlyCommittingANewRowInterruptsStartupEvenWhenItsKeyMatches() = runTest {
        val timings = FeatureTimings { testScheduler.currentTime }
        val selection = PlayerSelection(
            launch(a, b, a.take(3)), this, StandardTestDispatcher(testScheduler), timings.begin(Feature.VIDEO),
        )
        val original = selection.request
        selection.switch(original, 2)
        advanceUntilIdle()
        assertNotNull(selection.choice)
        selection.cancelChoice()
        selection.switch(original, 0)
        assertTrue(timings.snapshot().isEmpty())
        selection.switch(original, 1)
        advanceUntilIdle()
        assertEquals(original.key, selection.request.key)
        assertEquals(OperationResult.INTERRUPTED, timings.snapshot().single().result)
        val fresh = Any()
        val operation = selection.progress.open(original.key, fresh)
        operation.onFrameMetadata(0, 1)
        selection.progress.onRenderedFrame(fresh, 1, 0)
        val target = selection.progress.requestResume()!!
        val seek = selection.progress.onSeek(0, target)
        seek.onFrameMetadata(target, 2)
        selection.progress.onRenderedFrame(fresh, 2, target)
        assertTrue(selection.progress.confirm(target, ready = true))
        assertEquals(OperationResult.INTERRUPTED, timings.snapshot().single().result)
    }

    @Test fun pendingResumeSurvivesFailedSameEpisodeSwitchAndOnlyNewTargetFrameConfirmsRetry() = runTest {
        for (endEarly in listOf(false, true)) {
            val selection = player(a, b)
            val progress = selection.progress
            val oldMedia = Any()
            progress.open(selection.request.key, oldMedia)
            val stale = progress.onSeek(0, progress.requestResume()!!)
            selection.switch(selection.request, 1)
            advanceUntilIdle()
            val firstB = selection.request
            assertEquals("1/5", firstB.episode?.url)
            val failedMedia = Any()
            val opening = progress.open(firstB.key, failedMedia)
            opening.onFrameMetadata(0, 1)
            progress.onRenderedFrame(failedMedia, 2, 0)
            assertFalse(progress.confirm(0, ready = true))
            assertEquals(420_000L, progress.requestResume())
            val failed = progress.onSeek(0, 420_000)
            failed.onFrameMetadata(0, 3)
            stale.onFrameMetadata(420_000, 4)
            progress.onRenderedFrame(oldMedia, 5, 420_000)
            progress.onRenderedFrame(failedMedia, 6, 0)
            assertFalse(progress.confirm(420_000, ready = true))
            assertNull(progress.positionForSave(failedMedia, 420_000))
            if (endEarly) assertNotNull(progress.onPlaybackEnded()) else progress.invalidate()
            assertNull(progress.positionForSave(failedMedia, 0))

            selection.retry(firstB)
            assertNotSame(firstB, selection.request)
            assertEquals("1/5", selection.request.episode?.url)
            val retryMedia = Any()
            progress.open(selection.request.key, retryMedia)
            assertEquals(420_000L, progress.requestResume())
            val retry = progress.onSeek(0, 420_000)
            failed.onFrameMetadata(420_000, 7)
            progress.onRenderedFrame(failedMedia, 8, 420_000)
            assertFalse(progress.confirm(420_000, ready = true))
            assertNull(progress.positionForSave(retryMedia, 420_000))
            retry.onFrameMetadata(420_000, 9)
            progress.onRenderedFrame(retryMedia, 10, 420_000)
            assertFalse(progress.confirm(420_000, ready = false))
            assertTrue(progress.confirm(420_000, ready = true))
            assertFalse(progress.confirm(420_000, ready = true))
            assertEquals(435_000L, progress.positionForSave(retryMedia, 435_000))
            assertNull(progress.positionForSave(failedMedia, 435_000))
        }
    }

    @Test fun handSeekingOnNewRoadSupersedesTheUnconfirmedTargetAndOldFrame() = runTest {
        val selection = player(a, b)
        val first = Any()
        val progress = selection.progress
        progress.open(4205, first)
        val firstSeek = progress.onSeek(0, progress.requestResume()!!)
        selection.switch(selection.request, 1)
        advanceUntilIdle()
        val next = Any()
        progress.open(selection.request.key, next)
        val repeatSeek = progress.onSeek(0, progress.requestResume()!!)
        assertEquals(420_000L, repeatSeek.targetMs)
        val userSeek = progress.onSeek(420_000, 60_000)
        firstSeek.onFrameMetadata(420_000, 5)
        repeatSeek.onFrameMetadata(420_000, 6)
        progress.onRenderedFrame(first, 7, 420_000)
        progress.onRenderedFrame(next, 7, 420_000)
        assertNull(progress.requestResume())
        assertFalse(progress.confirm(420_000, true))
        assertNull(progress.positionForSave(next, 60_000))
        userSeek.onFrameMetadata(60_000, 8)
        progress.onRenderedFrame(next, 9, 60_000)
        assertFalse(progress.confirm(60_000, true))
        assertEquals(60_000L, progress.positionForSave(next, 60_000))
    }
}
