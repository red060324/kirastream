package io.github.red060324.kirastream.ui.player.danmaku

import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode

data class ScheduledDanmaku(
    val item: DanmakuItem,
    val trackIndex: Int,
    val durationMs: Long,
)

/**
 * Pure Kotlin collision-free multi-track scheduler for 120Hz danmaku rendering.
 * Keeps scrolling, top-pinned, and bottom-pinned tracks isolated without overlap.
 */
class DanmakuTrackScheduler(
    private val maxScrollTracks: Int = 6,
    private val maxPinnedTracks: Int = 3,
    private val scrollDurationMs: Long = 7_500L,
    private val pinnedDurationMs: Long = 4_000L,
    private val minScrollGapMs: Long = 1_400L,
) {
    private val scrollTrackFreeAt = LongArray(maxScrollTracks) { Long.MIN_VALUE }
    private val topTrackFreeAt = LongArray(maxPinnedTracks) { Long.MIN_VALUE }
    private val bottomTrackFreeAt = LongArray(maxPinnedTracks) { Long.MIN_VALUE }

    fun scheduleBatch(items: List<DanmakuItem>): List<ScheduledDanmaku> {
        reset()
        val sorted = items.sortedBy { it.timeMs }
        val result = ArrayList<ScheduledDanmaku>(sorted.size)
        for (item in sorted) {
            scheduleOne(item)?.let { result.add(it) }
        }
        return result
    }

    fun scheduleOne(item: DanmakuItem): ScheduledDanmaku? {
        return when (item.mode) {
            DanmakuMode.SCROLL -> {
                val track = findAvailableTrack(scrollTrackFreeAt, item.timeMs) ?: return null
                // Reserve head gap scaled slightly by text length to avoid mid-flight collisions.
                val extraGap = (item.content.length * 45L).coerceAtMost(1_600L)
                scrollTrackFreeAt[track] = item.timeMs + minScrollGapMs + extraGap
                ScheduledDanmaku(item = item, trackIndex = track, durationMs = scrollDurationMs)
            }
            DanmakuMode.TOP -> {
                val track = findAvailableTrack(topTrackFreeAt, item.timeMs) ?: return null
                topTrackFreeAt[track] = item.timeMs + pinnedDurationMs
                ScheduledDanmaku(item = item, trackIndex = track, durationMs = pinnedDurationMs)
            }
            DanmakuMode.BOTTOM -> {
                val track = findAvailableTrack(bottomTrackFreeAt, item.timeMs) ?: return null
                bottomTrackFreeAt[track] = item.timeMs + pinnedDurationMs
                ScheduledDanmaku(item = item, trackIndex = track, durationMs = pinnedDurationMs)
            }
        }
    }

    fun activeAt(
        scheduled: List<ScheduledDanmaku>,
        positionMs: Long,
        hideSpoilers: Boolean = false,
    ): List<ScheduledDanmaku> {
        return scheduled.filter { s ->
            (!hideSpoilers || !s.item.isSpoiler) &&
                positionMs >= s.item.timeMs &&
                positionMs <= s.item.timeMs + s.durationMs
        }
    }

    fun reset() {
        scrollTrackFreeAt.fill(Long.MIN_VALUE)
        topTrackFreeAt.fill(Long.MIN_VALUE)
        bottomTrackFreeAt.fill(Long.MIN_VALUE)
    }

    private fun findAvailableTrack(freeAt: LongArray, nowMs: Long): Int? {
        for (i in freeAt.indices) {
            if (freeAt[i] <= nowMs) return i
        }
        return null
    }
}
