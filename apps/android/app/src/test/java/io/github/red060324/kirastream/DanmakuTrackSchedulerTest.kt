package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuTrackScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanmakuTrackSchedulerTest {
    private fun sample(id: Long, timeMs: Long, mode: DanmakuMode = DanmakuMode.SCROLL) =
        DanmakuItem(id, 1L, timeMs, 0, mode, "#FFFFFF", "高能名场面", "user")

    @Test
    fun scheduleBatch_assignsDistinctTracksForSimultaneousDanmakus() {
        val scheduler = DanmakuTrackScheduler(maxScrollTracks = 4)
        val batch = scheduler.scheduleBatch(
            listOf(
                sample(1, 1000L),
                sample(2, 1000L),
                sample(3, 1200L),
            ),
        )
        assertEquals(3, batch.size)
        assertEquals(setOf(0, 1, 2), batch.map { it.trackIndex }.toSet())
    }

    @Test
    fun scheduleOne_dropsGracefullyWhenAllTracksOccupiedAndRecoversLater() {
        val scheduler = DanmakuTrackScheduler(maxScrollTracks = 2, minScrollGapMs = 1000L)
        val a = scheduler.scheduleOne(sample(1, 1000L))
        val b = scheduler.scheduleOne(sample(2, 1000L))
        val dropped = scheduler.scheduleOne(sample(3, 1050L))
        val later = scheduler.scheduleOne(sample(4, 5000L))

        assertNotEquals(a?.trackIndex, b?.trackIndex)
        assertNull(dropped)
        assertEquals(0, later?.trackIndex)
    }

    @Test
    fun scheduleOne_isolatesPinnedTopAndBottomTracks() {
        val scheduler = DanmakuTrackScheduler(maxPinnedTracks = 2)
        val top = scheduler.scheduleOne(sample(1, 2000L, DanmakuMode.TOP))
        val bottom = scheduler.scheduleOne(sample(2, 2000L, DanmakuMode.BOTTOM))
        assertEquals(0, top?.trackIndex)
        assertEquals(0, bottom?.trackIndex)
    }

    @Test
    fun activeAt_hidesSpoilerDanmakusWhenShieldEnabled() {
        val scheduler = DanmakuTrackScheduler()
        val normal = DanmakuItem(1, 1L, 1000L, 0, DanmakuMode.SCROLL, "#FFFFFF", "好帅", "u1", isSpoiler = false)
        val spoiler = DanmakuItem(2, 1L, 1000L, 0, DanmakuMode.SCROLL, "#FFFFFF", "剧透：后面刀", "u2", isSpoiler = true)
        val batch = scheduler.scheduleBatch(listOf(normal, spoiler))

        assertEquals(2, scheduler.activeAt(batch, 1500L, hideSpoilers = false).size)
        val shielded = scheduler.activeAt(batch, 1500L, hideSpoilers = true)
        assertEquals(1, shielded.size)
        assertEquals(1L, shielded.first().item.id)
    }
}
