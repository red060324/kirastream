package io.github.red060324.kirastream.desktop.shared.playback

import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.QueueNavigationPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerState

data class DesktopMusicQueueState(
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isResolving: Boolean = false,
    val isPlayingOfflineFile: Boolean = false,
    val currentQuality: AudioQuality = AudioQuality.Q320K,
    val offlineCorruptedItemId: String? = null,
    val statusNotice: String? = null,
    val errorMessage: String? = null,
    val player: DesktopPlayerSnapshot = DesktopPlayerSnapshot(),
    val playMode: PlayMode = PlayMode.SEQUENTIAL,
    val pendingPlayNextCount: Int = 0,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val fallbackPlaybackTrack: AudioTrack? = null,
    val activeScriptId: String? = null,
    val sourceName: String? = null,
    val sourceError: Boolean = false,
) {
    val currentTrack: AudioTrack? get() = queue.getOrNull(currentIndex)
    val effectivePlaybackTrack get() = fallbackPlaybackTrack ?: currentTrack
    val hasPrevious get() = currentTrack != null
    val hasNext get() = currentTrack != null

    internal fun insertNext(track: AudioTrack): DesktopMusicQueueState {
        if (currentTrack == null) return copy(queue = listOf(track), currentIndex = 0, pendingPlayNextCount = 0)
        if (track.key == currentTrack?.key) return this
        val tracks = queue.toMutableList()
        val existing = tracks.indexOfFirst { it.key == track.key }
        val adjusted = currentIndex - if (existing in 0 until currentIndex) 1 else 0
        val inPending = existing in currentIndex + 1..currentIndex + pendingPlayNextCount
        if (existing >= 0) tracks.removeAt(existing)
        tracks.add(adjusted + 1, track)
        return copy(
            queue = tracks, currentIndex = adjusted,
            pendingPlayNextCount = pendingPlayNextCount + if (inPending) 0 else 1,
        )
    }

    internal fun advance(manual: Boolean): DesktopMusicQueueState {
        val queued = pendingPlayNextCount > 0 && (manual || playMode != PlayMode.REPEAT_ONE)
        val index = if (queued) currentIndex + 1 else {
            QueueNavigationPolicy.nextIndex(queue.size, currentIndex, playMode, manual)
        }
        return copy(
            currentIndex = index,
            pendingPlayNextCount = if (queued) pendingPlayNextCount - 1 else pendingPlayNextCount,
        )
    }

    internal fun without(index: Int): DesktopMusicQueueState {
        val tracks = queue.toMutableList().apply { removeAt(index) }
        val pending = index in currentIndex + 1..currentIndex + pendingPlayNextCount ||
            (index == currentIndex && pendingPlayNextCount > 0)
        return copy(
            queue = tracks,
            currentIndex = when {
                index < currentIndex -> currentIndex - 1
                currentIndex > tracks.lastIndex -> -1
                else -> currentIndex
            },
            pendingPlayNextCount = (pendingPlayNextCount - if (pending) 1 else 0).coerceAtLeast(0),
        )
    }
}
