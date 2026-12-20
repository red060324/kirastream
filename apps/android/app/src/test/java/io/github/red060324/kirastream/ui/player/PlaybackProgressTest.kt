package io.github.red060324.kirastream.ui.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackProgressTest {
    private val episode = 99L
    private val target = 420_000L
    private val media = Any()
    private val progress = PlaybackProgress(episode, target)
    private val local = mutableListOf<Long>()
    private val cloud = mutableListOf<Long>()

    // Exercise the same position gate as the 5s and 10s timers and the lifecycle snapshot.
    private fun advance15Seconds(tag: Any, startMs: Long) {
        for (tick in 1..3) {
            val now = startMs + tick * 5000
            progress.positionForSave(tag, now)?.let { local.add(it) }
            if (tick % 2 == 0) progress.positionForSave(tag, now)?.let { cloud.add(it) }
        }
        progress.positionForSave(tag, startMs + 15000)?.let { local.add(it) }
    }

    @Test fun noWritesBeforeReadyOrAfterOnlyTheOpeningFrame() {
        val opening = progress.open(episode, media)
        advance15Seconds(media, 0)
        opening.onFrameMetadata(0, 1)
        progress.onRenderedFrame(media, 1, 0)
        assertFalse(progress.confirm(0, ready = false))
        assertEquals(target, progress.requestResume())
        assertFalse(progress.confirm(target, ready = true))
        val seek = progress.onSeek(0, target)
        seek.onFrameMetadata(0, 2)
        progress.onRenderedFrame(media, 2, target)
        assertFalse(progress.confirm(target, ready = true))
        advance15Seconds(media, target)
        assertTrue(progress.rangeError().contains("恢复"))
        progress.invalidate()
        assertNull(progress.positionForSave(media, 0))
        assertTrue(local.isEmpty())
        assertTrue(cloud.isEmpty())
    }

    @Test fun waitsForThisSeekAndFrameThenResumesNormalProgress() {
        val opening = progress.open(episode, media)
        assertEquals(target, progress.requestResume())
        val seek = progress.onSeek(0, target)
        assertNull(progress.requestResume())
        opening.onFrameMetadata(target, 5)
        progress.onRenderedFrame(media, 5, target)
        assertFalse(progress.confirm(target, ready = true))
        seek.onFrameMetadata(target - 21, 10)
        progress.onRenderedFrame(media, 9, target)
        assertFalse(progress.confirm(target, ready = true))
        progress.onRenderedFrame(media, 10, 0)
        assertFalse(progress.confirm(target, ready = true))
        progress.onRenderedFrame(media, 11, target)
        assertFalse(progress.confirm(0, ready = true))
        assertFalse(progress.confirm(target, ready = false))
        assertNull(progress.positionForSave(media, target))
        assertTrue(progress.confirm(target, ready = true))
        assertFalse(progress.confirm(target, ready = true))
        assertNull(progress.requestResume())
        advance15Seconds(media, target)
        assertEquals(listOf(425000L, 430000L, 435000L, 435000L), local)
        assertEquals(listOf(430000L), cloud)
    }

    @Test fun manualSeekSupersedesPendingResumeEvenBeforeReady() {
        for (afterSeek in listOf(false, true)) {
            val state = PlaybackProgress(episode, target)
            val opening = state.open(episode, media)
            val old = if (afterSeek) state.onSeek(0, state.requestResume()!!) else opening
            val next = state.onSeek(if (afterSeek) target else 0, 80_000)
            old.onFrameMetadata(target, 5)
            state.onRenderedFrame(media, 5, target)
            assertNull(state.requestResume())
            assertFalse(state.confirm(target, true))
            assertNull(state.positionForSave(media, target))
            assertTrue(state.rangeError().contains("跳到"))
            next.onFrameMetadata(80_001, 7)
            state.onRenderedFrame(media, 8, 80_000)
            assertFalse(state.confirm(80_000, true))
            assertEquals(80_001L, state.positionForSave(media, 80_001))
        }
    }

    @Test fun newEpisodeRejectsOldCallbacksAndStopsResuming() {
        progress.open(episode, media)
        val stale = progress.onSeek(0, progress.requestResume()!!)
        val newMedia = Any()
        val next = progress.open(episode + 1, newMedia)
        assertNull(progress.requestResume())
        stale.onFrameMetadata(target, 1)
        next.onFrameMetadata(0, 2)
        progress.onRenderedFrame(media, 3, 0)
        assertFalse(progress.confirm(0, true))
        assertNull(progress.positionForSave(newMedia, 0))
        progress.onRenderedFrame(newMedia, 4, 0)
        assertFalse(progress.confirm(0, true))
        assertEquals(5000L, progress.positionForSave(newMedia, 5000))
        assertNull(progress.positionForSave(media, 5000))
        progress.open(episode, Any())
        assertNull(progress.requestResume())
    }

    @Test fun reopeningAfterFailureOrInternalFallbackKeepsUnconfirmedTarget() {
        for (explicitFailure in listOf(false, true)) {
            val state = PlaybackProgress(episode, target)
            state.open(episode, media)
            val old = state.onSeek(0, state.requestResume()!!)
            if (explicitFailure) state.invalidate()
            val retry = Any()
            val opening = state.open(episode, retry)
            old.onFrameMetadata(target, 1)
            opening.onFrameMetadata(0, 2)
            state.onRenderedFrame(retry, 2, 0)
            assertFalse(state.confirm(0, true))
            assertNull(state.positionForSave(retry, 0))
            assertEquals(target, state.requestResume())
            val seek = state.onSeek(0, target)
            seek.onFrameMetadata(target, 4)
            state.onRenderedFrame(media, 5, target)
            assertFalse(state.confirm(target, true))
            assertNull(state.positionForSave(retry, target))
            state.onRenderedFrame(retry, 6, target)
            assertTrue(state.confirm(target, true))
            assertEquals(435000L, state.positionForSave(retry, 435000))
        }
    }

    @Test fun endBeforeResumeFrameBlocksAutoplayAndPreservesTargetAcrossRetry() {
        progress.open(episode, media)
        assertEquals(target, progress.requestResume())
        val old = progress.onSeek(0, target)
        val error = progress.onPlaybackEnded()
        assertTrue(error != null && error.contains("恢复") && error.contains("重试") && error.contains("切换线路"))
        assertFalse(progress.isCurrent(media))
        old.onFrameMetadata(target, 1)
        progress.onRenderedFrame(media, 2, target)
        assertFalse(progress.confirm(target, ready = true))
        assertNull(progress.positionForSave(media, 300_000))
        advance15Seconds(media, 300_000)
        assertTrue(local.isEmpty())
        assertTrue(cloud.isEmpty())

        val retry = Any()
        progress.open(episode, retry)
        assertEquals(target, progress.requestResume())
        val current = progress.onSeek(0, target)
        current.onFrameMetadata(target, 3)
        progress.onRenderedFrame(retry, 4, target)
        assertTrue(progress.confirm(target, ready = true))
        assertNull(progress.onPlaybackEnded())
        assertEquals(550_000L, progress.positionForSave(retry, 550_000))
    }

    @Test fun unchangedSeekKeepsOnlyAnAlreadyConfirmedPositionWritable() {
        val state = PlaybackProgress(episode, 0)
        val opening = state.open(episode, media)
        opening.onFrameMetadata(0, 1)
        state.onRenderedFrame(media, 1, 0)
        state.confirm(0, ready = true)
        assertEquals(0L, state.positionForSave(media, 0))

        assertSame(opening, state.onSeek(0, 0))
        assertEquals(15_000L, state.positionForSave(media, 15_000))
        state.onSeek(15_000, 15_001)
        assertNull(state.positionForSave(media, 15_001))
        state.onSeek(15_001, 15_001)
        assertNull(state.positionForSave(media, 15_001))
    }

    @Test fun changingEpisodeWhileResolvingAlsoDiscardsOldTarget() {
        progress.open(episode, media)
        progress.invalidate(episode + 1)
        progress.open(episode, Any())
        assertNull(progress.requestResume())
    }

    @Test fun openingAndIndexFailuresDoNotImplyManualSeek() {
        val state = PlaybackProgress(episode, 3000)
        state.open(episode, media)
        assertNull(state.requestResume())
        assertTrue(state.rangeError().contains("读取失败"))
        state.invalidate()
        val retry = state.open(episode, Any())
        assertNull(retry.targetMs)
        assertNull(state.requestResume())
    }
}
