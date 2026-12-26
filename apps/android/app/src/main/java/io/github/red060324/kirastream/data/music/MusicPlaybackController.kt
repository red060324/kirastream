package io.github.red060324.kirastream.data.music

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.QueueNavigationPolicy
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.domain.SleepTimerPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SleepTimerState
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.CrossPlatformTrackMatcher
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.TrialClipPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class NoticeEvent(
    val id: Long,
    val message: String,
)

data class MusicPlaybackUiState(
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
    val queueContextId: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isResolving: Boolean = false,
    val instance: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val scriptVersion: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeQuality: AudioQuality = AudioQuality.Q320K,
    val isOfflinePlayback: Boolean = false,
    val playMode: PlayMode = PlayMode.SEQUENTIAL,
    val dismissedWhilePlaying: Boolean = false,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val lyrics: LyricsDocument? = null,
    val isLyricsLoading: Boolean = false,
    val error: MusicError? = null,
    val statusNoticeEvent: NoticeEvent? = null,
    val offlineMissingTrack: AudioTrack? = null,
    val activeScriptId: String? = null,
    val manualOverrideScriptId: String? = null,
    val lastCacheKey: String? = null,
    val fallbackPlaybackTrack: AudioTrack? = null,
    val fallbackScriptName: String? = null,
) {
    val currentTrack: AudioTrack?
        get() = queue.getOrNull(currentIndex)

    /** Actual track currently backing stream resolution/playback (differs from [currentTrack] during cross-platform fallback). */
    val effectivePlaybackTrack: AudioTrack?
        get() = fallbackPlaybackTrack ?: currentTrack

    val hasActiveTrack: Boolean
        get() = currentTrack != null

    /** Convenience accessor for callers reading the latest notice text. */
    val statusNotice: String?
        get() = statusNoticeEvent?.message

    /** Backwards-compatible view preferring explicit manual override, else active resolved script. */
    val activeOverrideScriptId: String?
        get() = manualOverrideScriptId ?: activeScriptId

    val isPlaybackActiveOrLoading: Boolean
        get() = isPlaying || isResolving || isBuffering
}

class MusicPlaybackController(
    private val resolutionPipeline: AudioResolutionPipeline,
    private val lyricsRepository: MusicLyricsRepository,
    private val offlineManager: MusicOfflineManager,
    private val preferences: MusicPreferences,
    private val mediaFocusCoordinator: MediaFocusCoordinator,
    private val backend: MusicPlayerBackend,
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = 200L,
    private val queueStore: MusicQueueStore? = null,
    streamCache: (() -> MusicStreamCache)? = null,
    network: Flow<android.net.Network?>? = null,
    private val now: () -> Long = ::currentTimeMillis,
    internal val catalogService: MusicCatalogService? = null,
    private val crossPlatformSearchTimeoutMs: Long = DEFAULT_CROSS_PLATFORM_SEARCH_TIMEOUT_MS,
    private val timings: FeatureTimings? = null,
) {
    private val _state = MutableStateFlow(
        MusicPlaybackUiState(
            activeQuality = preferences.getPreferredQuality(),
            playMode = preferences.getPlayMode(),
        ),
    )
    val state: StateFlow<MusicPlaybackUiState> = _state.asStateFlow()

    private val sources = MusicSourceSession(resolutionPipeline, streamCache)
    private var generation = 0L
    private var startMeasurement: Measurement? = null
    private var noticeSeq = 0L
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var fallbackLyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var progressJob: Job? = null
    @Volatile private var preloadJob: Job? = null
    private var candidate: Int? = null
    internal var pendingPlayNextCount: Int = 0
        private set
    private var hasNetwork = false
    private var wantsPlayback = false
    private var prepared = false
    private var refreshing = false
    private var consecutiveVersionRecoveries = 0
    private var totalVersionRecoveries = 0
    private var selection: MusicSelection? = null
    private var currentAttemptedPairs: MutableSet<Pair<String, String>> = linkedSetOf()
    private var currentAttemptedCrossTrackKeys: MutableSet<String> = linkedSetOf()
    private var currentCrossPlatformCandidates: List<AudioTrack>? = null
    private var lastFailureError: MusicError? = null
    internal var expires: Long? = null
        private set
    @Volatile private var pendingPreference: AudioQuality? = null
    @Volatile private var currentExpectedDurationMs: Long = 0L
    @Volatile private var pendingQualitySwitch: PendingQualitySwitch? = null
    @Volatile private var pendingTrackBinding: PendingTrackBinding? = null
    private var lastSave = 0L

    private data class PendingQualitySwitch(
        val targetInstance: Long,
        val originalQuality: AudioQuality,
        val targetQuality: AudioQuality,
        val positionMs: Long,
        val originTrack: AudioTrack,
        val effectiveTrack: AudioTrack,
        val pinnedId: String,
        val pinnedVersion: String?,
        val manualOverrideScriptId: String?,
        val fallbackScriptName: String?,
    )

    private data class PendingTrackBinding(
        val targetInstance: Long,
        val trackKey: AudioTrackKey,
        val scriptId: String,
        val scriptVersion: String,
    )

    private val restoring = queueStore?.let { store ->
        scope.launch {
            val restored = store.restore() ?: return@launch
            if (generation == 0L && !_state.value.hasActiveTrack) {
                _state.value = restored
            }
        }
    }

    // Media buttons may arrive before the asynchronous queue read has completed.
    fun resumeFromSystem() {
        val requested = generation
        scope.launch {
            restoring?.join()
            if (generation == requested) resume()
        }
    }

    init {
        if (network != null) scope.launch {
            network.collect { value ->
                if (hasNetwork || value != null && state.value.hasActiveTrack) {
                    pendingPreference = null
                    sources.changeContext()
                }
                hasNetwork = value != null
                resetPreload()
            }
        }
        scope.launch {
            resolutionPipeline.observeSourceChanges().drop(1).collect {
                sources.changeContext()
                pendingPreference = null
                resetPreload()
            }
        }
        scope.launch {
            mediaFocusCoordinator.isExclusiveForegroundActive.collect { exclusive ->
                if (exclusive && state.value.hasActiveTrack) pause()
            }
        }
    }

    private fun emitNotice(message: String) {
        val event = NoticeEvent(++noticeSeq, message)
        _state.update { it.copy(statusNoticeEvent = event) }
    }

    private fun nextPlayIndex(cur: MusicPlaybackUiState, manual: Boolean): Int {
        if (cur.queue.isEmpty()) return -1
        if (pendingPlayNextCount > 0 && cur.queue.size >= 2 &&
            !(cur.playMode == PlayMode.REPEAT_ONE && !manual)
        ) {
            return (cur.currentIndex + 1) % cur.queue.size
        }
        return QueueNavigationPolicy.nextIndex(cur.queue.size, cur.currentIndex, cur.playMode, manual)
    }

    private fun resetPreload() {
        preloadJob?.cancel()
        preloadJob = null
        candidate = null
        schedulePreload()
    }

    private fun schedulePreload() {
        val cur = state.value
        if (!hasNetwork || !cur.isPlaying || cur.isResolving || cur.queue.size < 2 ||
            cur.playMode == PlayMode.REPEAT_ONE || cur.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK ||
            preloadJob != null
        ) return
        val idx = nextPlayIndex(cur, manual = false)
        if (idx < 0 || idx !in cur.queue.indices) return
        candidate = idx
        preloadJob = scope.launch {
            delay(1200)
            val next = cur.queue[idx]
            try {
                if (offlineManager.findItemForTrack(next.key)?.state != DownloadState.COMPLETED) {
                    sources.prefetch(next, preferences.getPreferredQuality())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Speculative work never changes the foreground playback result.
            }
        }
    }

    // Storage runs on IO. Never wait for the player looper while clearing disk spans.
    fun clearStreamState() {
        preloadJob?.cancel()
        pendingPreference = null
        sources.changeContext()
    }

    fun savePosition() {
        if (!state.value.hasActiveTrack) return
        samplePosition()
        queueStore?.save(state.value)
        lastSave = android.os.SystemClock.elapsedRealtime()
    }

    fun onServiceDetached() {
        (backend as? ServiceBackedMusicPlayerBackend)?.detach()
        prepared = false
        pause()
    }

    fun onServiceAttached(service: KiraMusicService) {
        (backend as? ServiceBackedMusicPlayerBackend)?.onServiceAttached(service)
    }

    fun playTrack(track: AudioTrack, queue: List<AudioTrack> = listOf(track)) {
        val effectiveQueue = if (queue.none { it.key == track.key }) listOf(track) else queue
        val idx = effectiveQueue.indexOfFirst { it.key == track.key }.takeIf { it >= 0 } ?: 0
        if (samePending(effectiveQueue, idx, null)) return
        pendingPlayNextCount = 0
        playAtIndex(
            queue = effectiveQueue,
            index = idx,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = null,
        )
    }

    fun playQueue(queue: List<AudioTrack>, startIndex: Int = 0) {
        if (queue.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, queue.lastIndex)
        if (samePending(queue, safeIdx, null)) return
        pendingPlayNextCount = 0
        playAtIndex(
            queue = queue,
            index = safeIdx,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = null,
        )
    }

    /**
     * Unified entry point for playlists, online discover/chart previews, and offline music lists.
     * - Different context (or empty queue): replaces queue, sets [contextId], starts at [clickedIndex].
     * - Same context: preserves existing queue (including any inserted Play Next tracks), locates the
     *   exact occurrence via `(track.key, occurrenceOrdinal)`:
     *   - Tapping the exact currently-playing row does NOT reset to 0s (resumes if paused/errored).
     *   - Tapping another row (including another occurrence of a duplicate track) switches cleanly.
     */
    fun playFromContext(
        contextId: String,
        tracks: List<AudioTrack>,
        clickedIndex: Int,
    ) {
        if (tracks.isEmpty()) return
        val safeClick = clickedIndex.coerceIn(0, tracks.lastIndex)
        val clickedTrack = tracks[safeClick]
        val cur = state.value

        if (cur.queueContextId == contextId && cur.queue.isNotEmpty()) {
            val targetOrdinal = countOccurrencesUpTo(tracks, safeClick, clickedTrack.key)
            val locatedIndex = findNthOccurrenceIndex(cur.queue, clickedTrack.key, targetOrdinal)
            val (targetQueue, targetIndex) = if (locatedIndex >= 0) {
                cur.queue to locatedIndex
            } else {
                val insertAt = safeClick.coerceIn(0, cur.queue.size)
                val updated = cur.queue.toMutableList().also { it.add(insertAt, clickedTrack) }
                updated to insertAt
            }

            if (targetQueue === cur.queue && targetIndex == cur.currentIndex && cur.currentTrack?.key == clickedTrack.key) {
                if (cur.isPlaying || cur.isResolving || cur.isBuffering) return
                resume()
                return
            }

            if (targetQueue === cur.queue) {
                adjustPendingPlayNextOnJump(cur.currentIndex, targetIndex)
            } else {
                pendingPlayNextCount = 0
            }
            if (samePending(targetQueue, targetIndex, contextId)) return
            playAtIndex(
                queue = targetQueue,
                index = targetIndex,
                startPositionMs = 0L,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = true,
                queueContextId = contextId,
            )
            return
        }

        if (samePending(tracks, safeClick, contextId)) return
        pendingPlayNextCount = 0
        playAtIndex(
            queue = tracks,
            index = safeClick,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = contextId,
        )
    }

    /** Replaces queue with [tracks] from index 0 and records [contextId]. */
    fun playAllFromContext(contextId: String, tracks: List<AudioTrack>) {
        if (tracks.isEmpty()) return
        if (samePending(tracks, 0, contextId)) return
        pendingPlayNextCount = 0
        playAtIndex(
            queue = tracks,
            index = 0,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = contextId,
        )
    }

    /** Switches directly to [index] inside the active queue (PlaybackQueueSheet), preserving context. */
    fun playQueueIndex(index: Int) {
        val cur = state.value
        if (index !in cur.queue.indices) return
        if (index == cur.currentIndex) {
            if (cur.isPlaying || cur.isResolving || cur.isBuffering) return
            resume()
            return
        }
        adjustPendingPlayNextOnJump(cur.currentIndex, index)
        if (samePending(cur.queue, index, cur.queueContextId)) return
        playAtIndex(
            queue = cur.queue,
            index = index,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = cur.queueContextId,
        )
    }

    /**
     * Single-track insert & immediate play for Search and Anime OST preview:
     * preserves surrounding playlist queue & `queueContextId`, deduplicating single queue.
     */
    fun playSingleInsert(track: AudioTrack) {
        val cur = state.value
        if (cur.queue.isEmpty() || cur.currentIndex !in cur.queue.indices) {
            pendingPlayNextCount = 0
            playAtIndex(
                queue = listOf(track),
                index = 0,
                startPositionMs = 0L,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = true,
                queueContextId = null,
            )
            return
        }
        if (cur.currentTrack?.key == track.key) {
            if (cur.isPlaying || cur.isResolving || cur.isBuffering) return
            resume()
            return
        }

        val (deduped, adjustedCurrent, adjustedPending) = removeDuplicateExceptCurrent(cur, track)
        val insertIndex = (adjustedCurrent + 1).coerceIn(0, deduped.size)
        deduped.add(insertIndex, track)
        pendingPlayNextCount = adjustedPending.coerceAtMost((deduped.size - 1 - insertIndex).coerceAtLeast(0))

        playAtIndex(
            queue = deduped,
            index = insertIndex,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = true,
            queueContextId = cur.queueContextId,
        )
    }

    /**
     * Inserts [track] immediately after the current track (LIFO, deduplicated single queue),
     * preserving current playback, prioritizing consumption in both sequential and SHUFFLE modes,
     * refreshing preload, and emitting a global notice.
     */
    fun playNext(track: AudioTrack) {
        val cur = state.value
        if (cur.queue.isEmpty() || cur.currentIndex !in cur.queue.indices) {
            playSingleInsert(track)
            return
        }
        if (cur.currentTrack?.key == track.key) {
            emitNotice("正在播放当前曲目")
            return
        }
        val (deduped, adjustedCurrent, adjustedPending) = removeDuplicateExceptCurrent(cur, track)
        val insertIndex = (adjustedCurrent + 1).coerceIn(0, deduped.size)
        deduped.add(insertIndex, track)
        val maxPending = (deduped.size - 1 - adjustedCurrent).coerceAtLeast(0)
        pendingPlayNextCount = (adjustedPending + 1).coerceAtMost(maxPending)

        _state.update { it.copy(queue = deduped, currentIndex = adjustedCurrent) }
        emitNotice("已添加到下一首播放")
        resetPreload()
        savePosition()
    }

    private data class DedupResult(
        val queue: MutableList<AudioTrack>,
        val currentIndex: Int,
        val pendingPlayNext: Int,
    )

    private fun removeDuplicateExceptCurrent(cur: MusicPlaybackUiState, track: AudioTrack): DedupResult {
        val updated = ArrayList<AudioTrack>(cur.queue.size + 1)
        var newCurrent = cur.currentIndex
        var newPending = pendingPlayNextCount
        val pendingEnd = cur.currentIndex + pendingPlayNextCount
        for (i in cur.queue.indices) {
            val item = cur.queue[i]
            if (i != cur.currentIndex && item.key == track.key) {
                if (i < cur.currentIndex) newCurrent--
                if (i in (cur.currentIndex + 1)..pendingEnd) {
                    newPending = (newPending - 1).coerceAtLeast(0)
                }
            } else {
                updated.add(item)
            }
        }
        return DedupResult(updated, newCurrent.coerceIn(0, (updated.size - 1).coerceAtLeast(0)), newPending)
    }

    private fun adjustPendingPlayNextOnJump(oldCurrent: Int, newIndex: Int) {
        if (pendingPlayNextCount <= 0) return
        val pendingStart = oldCurrent + 1
        val pendingEnd = oldCurrent + pendingPlayNextCount
        pendingPlayNextCount = if (newIndex in pendingStart..pendingEnd) {
            (pendingEnd - newIndex).coerceAtLeast(0)
        } else {
            0
        }
    }

    private fun countOccurrencesUpTo(
        tracks: List<AudioTrack>,
        inclusiveIndex: Int,
        key: io.github.red060324.kirastream.music.domain.AudioTrackKey,
    ): Int {
        var count = 0
        for (i in 0..inclusiveIndex) {
            if (tracks[i].key == key) count++
        }
        return count.coerceAtLeast(1)
    }

    private fun findNthOccurrenceIndex(
        queue: List<AudioTrack>,
        key: io.github.red060324.kirastream.music.domain.AudioTrackKey,
        ordinal: Int,
    ): Int {
        var seen = 0
        var lastMatch = -1
        for (i in queue.indices) {
            if (queue[i].key == key) {
                seen++
                lastMatch = i
                if (seen == ordinal) return i
            }
        }
        return lastMatch
    }

    private fun samePending(queue: List<AudioTrack>, index: Int, contextId: String?): Boolean {
        val cur = state.value
        return cur.isResolving && !prepared && cur.queue == queue && cur.currentIndex == index &&
            cur.queueContextId == contextId &&
            pendingPreference == preferences.getPreferredQuality() && !refreshing
    }

    fun togglePlayPause() {
        if (state.value.run { isPlaying || isResolving || isBuffering }) pause() else resume()
    }

    fun pause() {
        finishStart(OperationResult.INTERRUPTED)
        wantsPlayback = false
        resolveJob?.cancel()
        generation++
        if (!backend.hasMedia()) {
            backend.stopAndClear()
            prepared = false
        } else backend.setPlayWhenReady(false)
        progressJob?.cancel()
        _state.update { it.copy(isPlaying = false, isResolving = false, isBuffering = false, dismissedWhilePlaying = false) }
        resetPreload()
        savePosition()
    }

    fun resume(): Boolean {
        val cur = state.value
        if (!cur.hasActiveTrack || mediaFocusCoordinator.isExclusiveForegroundActive.value) return false
        wantsPlayback = true
        if (!prepared || cur.error != null) {
            if (!cur.isResolving) retryCurrentTrack()
        } else {
            backend.setPlayWhenReady(true)
            if (backend.isRunning()) onBackendIsPlayingChanged(true)
        }
        return true
    }

    fun seekTo(positionMs: Long, instance: Long = state.value.instance) {
        val cur = state.value
        if (instance != cur.instance || cur.isResolving || !cur.hasActiveTrack) return
        val target = positionMs.coerceIn(0, cur.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        consecutiveVersionRecoveries = 0
        if (prepared) backend.seekTo(target)
        _state.update { it.copy(positionMs = target) }
        queueStore?.save(state.value)
    }

    fun skipNext(manual: Boolean = true) {
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (manual && cur.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) {
            cancelSleepTimer()
        }
        val usingPending = pendingPlayNextCount > 0 && cur.queue.size >= 2 &&
            !(cur.playMode == PlayMode.REPEAT_ONE && !manual)
        val nextIdx = if (usingPending) {
            pendingPlayNextCount = (pendingPlayNextCount - 1).coerceAtLeast(0)
            (cur.currentIndex + 1) % cur.queue.size
        } else {
            candidate ?: QueueNavigationPolicy.nextIndex(
                queueSize = cur.queue.size,
                currentIndex = cur.currentIndex,
                mode = cur.playMode,
                manualSkip = manual,
            )
        }
        if (nextIdx >= 0) {
            playAtIndex(
                queue = cur.queue,
                index = nextIdx,
                startPositionMs = 0L,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = manual,
                queueContextId = cur.queueContextId,
            )
        }
    }

    fun skipPrevious() {
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (cur.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) {
            cancelSleepTimer()
        }
        val prevIdx = QueueNavigationPolicy.previousIndex(
            queueSize = cur.queue.size,
            currentIndex = cur.currentIndex,
            mode = cur.playMode,
        )
        if (prevIdx >= 0) {
            pendingPlayNextCount = 0
            playAtIndex(
                queue = cur.queue,
                index = prevIdx,
                startPositionMs = 0L,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = true,
                queueContextId = cur.queueContextId,
            )
        }
    }

    fun removeFromQueue(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        val pendingStart = cur.currentIndex + 1
        val pendingEnd = cur.currentIndex + pendingPlayNextCount
        val updated = cur.queue.toMutableList().also { it.removeAt(index) }
        if (updated.isEmpty()) {
            clearSession()
            return
        }
        when {
            index == cur.currentIndex -> {
                if (pendingPlayNextCount > 0) {
                    pendingPlayNextCount = (pendingPlayNextCount - 1).coerceAtLeast(0)
                }
                val nextIdx = index.coerceAtMost(updated.lastIndex)
                playAtIndex(
                    queue = updated,
                    index = nextIdx,
                    startPositionMs = 0L,
                    manualOverrideScriptId = null,
                    resetSleepTimerIfManual = true,
                    queueContextId = cur.queueContextId,
                )
            }
            index < cur.currentIndex -> {
                _state.update { it.copy(queue = updated, currentIndex = cur.currentIndex - 1) }
            }
            else -> {
                if (index in pendingStart..pendingEnd) {
                    pendingPlayNextCount = (pendingPlayNextCount - 1).coerceAtLeast(0)
                }
                _state.update { it.copy(queue = updated) }
            }
        }
        resetPreload()
        savePosition()
    }

    fun cyclePlayMode(): PlayMode {
        val next = _state.value.playMode.next()
        setPlayMode(next)
        return next
    }

    fun setPlayMode(mode: PlayMode) {
        preferences.setPlayMode(mode)
        _state.update { it.copy(playMode = mode) }
        resetPreload()
        savePosition()
    }

    fun dismissMiniPlayer() {
        _state.update { cur ->
            if (cur.isPlaybackActiveOrLoading && cur.hasActiveTrack) {
                cur.copy(dismissedWhilePlaying = true)
            } else {
                cur
            }
        }
    }

    fun restoreFromDismissed() {
        _state.update { it.copy(dismissedWhilePlaying = false) }
    }

    fun clearSession() {
        finishStart(OperationResult.INTERRUPTED)
        wantsPlayback = false
        generation++
        resolveJob?.cancel()
        lyricsJob?.cancel()
        fallbackLyricsJob?.cancel()
        sleepTimerJob?.cancel()
        progressJob?.cancel()
        prepared = false
        refreshing = false
        consecutiveVersionRecoveries = 0
        totalVersionRecoveries = 0
        selection = null
        currentExpectedDurationMs = 0L
        pendingQualitySwitch = null
        pendingTrackBinding = null
        pendingPlayNextCount = 0
        currentAttemptedPairs.clear()
        currentAttemptedCrossTrackKeys.clear()
        currentCrossPlatformCandidates = null
        lastFailureError = null
        backend.stopAndClear()
        (backend as? ServiceBackedMusicPlayerBackend)?.detach()
        _state.value = MusicPlaybackUiState(
            instance = generation,
            activeQuality = preferences.getPreferredQuality(),
            playMode = preferences.getPlayMode(),
        )
        resetPreload()
        queueStore?.save(state.value)
    }

    fun clearStatusNotice(eventId: Long? = null) {
        _state.update { cur ->
            if (eventId == null || cur.statusNoticeEvent?.id == eventId) {
                cur.copy(statusNoticeEvent = null)
            } else {
                cur
            }
        }
    }

    fun retryCurrentTrack() {
        val cur = _state.value
        if (cur.currentTrack == null) return
        if (cur.error != null) {
            // Manual retry after terminal error: reset cross-platform context and start clean from originTrack.
            val strictPin = cur.manualOverrideScriptId != null || !resolutionPipeline.isAutoFallbackEnabled()
            val pinId = if (strictPin && cur.fallbackPlaybackTrack == null) {
                cur.manualOverrideScriptId ?: cur.activeScriptId
            } else {
                null
            }
            val pinVer = if (pinId != null) cur.scriptVersion else null
            playAtIndex(
                queue = cur.queue,
                index = cur.currentIndex,
                startPositionMs = cur.positionMs,
                manualOverrideScriptId = cur.manualOverrideScriptId,
                resetSleepTimerIfManual = false,
                pinnedScriptId = pinId,
                pinnedVersion = pinVer,
                retry = true,
                preferred = cur.activeQuality,
                queueContextId = cur.queueContextId,
            )
            return
        }

        val existingFallback = cur.fallbackPlaybackTrack
        if (existingFallback != null) {
            // Resuming after onServiceDetached() while in cross-platform playback: never pin foreign script to originTrack.
            playAtIndex(
                queue = cur.queue,
                index = cur.currentIndex,
                startPositionMs = cur.positionMs,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = false,
                pinnedScriptId = cur.activeScriptId,
                pinnedVersion = cur.scriptVersion,
                retry = false,
                preferred = cur.activeQuality,
                fallbackTrack = existingFallback,
                attemptedPairs = currentAttemptedPairs.toSet(),
                attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                crossPlatformCandidates = currentCrossPlatformCandidates,
                suppressFallbackNotice = true,
                queueContextId = cur.queueContextId,
            )
            return
        }

        val strictPin = cur.manualOverrideScriptId != null || !resolutionPipeline.isAutoFallbackEnabled()
        val isResumeFromSnapshot = !prepared && cur.manualOverrideScriptId == null
        val pinId = when {
            strictPin -> cur.manualOverrideScriptId ?: cur.activeScriptId
            isResumeFromSnapshot -> cur.activeScriptId
            else -> null
        }
        val pinVer = if (pinId != null) cur.scriptVersion else null
        playAtIndex(
            queue = cur.queue,
            index = cur.currentIndex,
            startPositionMs = cur.positionMs,
            manualOverrideScriptId = cur.manualOverrideScriptId,
            resetSleepTimerIfManual = false,
            pinnedScriptId = pinId,
            pinnedVersion = pinVer,
            retry = false,
            preferred = cur.activeQuality,
            queueContextId = cur.queueContextId,
        )
    }

    /**
     * Online quality switching: preserves playback position, keeps old audio running on failure.
     * In offline playback, displays a read-only notice without interrupting playback.
     */
    fun switchQuality(targetQuality: AudioQuality) {
        val cur = _state.value
        val originTrack = cur.currentTrack ?: return
        val effectiveTrack = cur.effectivePlaybackTrack ?: return
        if (cur.isOfflinePlayback) {
            emitNotice("当前为离线 ${cur.activeQuality.shortBadge}，不可切换在线音质")
            return
        }
        val existingPending = pendingQualitySwitch
        val verifiedOriginalQuality = existingPending?.originalQuality ?: cur.activeQuality
        if (targetQuality == cur.activeQuality && existingPending == null && cur.error == null) {
            return
        }
        if (!prepared || !wantsPlayback || cur.isResolving) return
        val pinnedId = cur.manualOverrideScriptId ?: cur.activeScriptId ?: return
        val pinnedVersion = cur.scriptVersion
        val fallbackScriptName = cur.fallbackScriptName
        _state.update { it.copy(isResolving = true, statusNoticeEvent = null) }
        resetPreload()
        resolveJob = scope.launch {
            try {
                val target = sources.selectPinned(effectiveTrack, targetQuality, pinnedId, pinnedVersion)
                if (target.quality != targetQuality) throw MusicDomainException(MusicError.UnsupportedQuality(targetQuality))
                val stream = sources.resolve(effectiveTrack, target, exact = true)
                if (!isActive || cur.instance != state.value.instance || mediaFocusCoordinator.isExclusiveForegroundActive.value) return@launch
                val position = backend.currentPositionMs().takeIf { it > 0L } ?: cur.positionMs
                finishStart(OperationResult.INTERRUPTED)
                generation++
                val nextInstance = generation
                refreshing = false
                consecutiveVersionRecoveries = 0
                totalVersionRecoveries = 0
                pendingQualitySwitch = PendingQualitySwitch(
                    targetInstance = nextInstance,
                    originalQuality = verifiedOriginalQuality,
                    targetQuality = stream.quality,
                    positionMs = position,
                    originTrack = originTrack,
                    effectiveTrack = effectiveTrack,
                    pinnedId = pinnedId,
                    pinnedVersion = pinnedVersion,
                    manualOverrideScriptId = cur.manualOverrideScriptId,
                    fallbackScriptName = fallbackScriptName,
                )
                start(originTrack, effectiveTrack, stream, target, position, cur.manualOverrideScriptId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive && cur.instance == state.value.instance) {
                    _state.update { it.copy(isResolving = false) }
                    emitNotice("切换音质失败，保持当前音质")
                    schedulePreload()
                }
            }
        }
    }

    /**
     * Explicit manual source switch (same platform, another installed script).
     * Scoped strictly to the current track; NEVER modifies global active script preference.
     * Never cascades fallback on failure; on success updates per-track binding.
     */
    fun switchCurrentTrackScript(scriptId: String) {
        val cur = _state.value
        if (cur.currentTrack == null) return
        val prevPosition = if (prepared) backend.currentPositionMs() else cur.positionMs
        playAtIndex(
            queue = cur.queue,
            index = cur.currentIndex,
            startPositionMs = prevPosition,
            manualOverrideScriptId = scriptId,
            resetSleepTimerIfManual = false,
            forceOnline = true,
            queueContextId = cur.queueContextId,
        )
    }

    /**
     * Explicit manual source switch (user selects a candidate [AudioTrack] from another platform).
     * Updates current queue slot without mutating any saved playlist.
     */
    fun switchCurrentTrackCandidate(newTrack: AudioTrack) {
        val cur = _state.value
        val updatedQueue = if (cur.queue.isEmpty() || cur.currentIndex !in cur.queue.indices) {
            listOf(newTrack)
        } else {
            cur.queue.toMutableList().also { it[cur.currentIndex] = newTrack }
        }
        val targetIndex = if (cur.currentIndex in updatedQueue.indices) cur.currentIndex else 0
        playAtIndex(
            queue = updatedQueue,
            index = targetIndex,
            startPositionMs = 0L,
            manualOverrideScriptId = null,
            resetSleepTimerIfManual = false,
            queueContextId = cur.queueContextId,
        )
    }

    fun setSleepTimer(preset: SleepTimerPreset) {
        sleepTimerJob?.cancel()
        val initial = SleepTimerPolicy.start(preset, currentTimeMillis())
        _state.update { it.copy(sleepTimer = initial) }
        resetPreload()
        if (preset == SleepTimerPreset.OFF || preset == SleepTimerPreset.END_OF_TRACK) {
            return
        }
        sleepTimerJob = scope.launch {
            while (isActive) {
                delay(1_000L)
                val (nextState, expired) = SleepTimerPolicy.tick(_state.value.sleepTimer, currentTimeMillis())
                _state.update { it.copy(sleepTimer = nextState) }
                if (expired) {
                    pause()
                    emitNotice("定时关闭已暂停播放")
                    break
                }
            }
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _state.update { it.copy(sleepTimer = SleepTimerState()) }
        resetPreload()
    }

    internal fun resolveMissingBytes(): (suspend () -> ResolvedAudioStream)? {
        val source = selection ?: return null
        val current = state.value
        val track = current.effectivePlaybackTrack ?: return null
        return {
            check(state.value.instance == current.instance)
            val fresh = sources.selectPinned(track, source.preferred, source.ref.id, source.ref.version)
            check(fresh.identity == source.identity)
            sources.resolve(track, source, fillingHole = true)
        }
    }

    internal fun acceptsStart(instance: Long) = state.value.instance == instance &&
        wantsPlayback && !mediaFocusCoordinator.isExclusiveForegroundActive.value

    internal fun onAudioAdvancing(instance: Long) {
        if (prepared && instance == generation && acceptsStart(instance)) finishStart(OperationResult.SUCCESS)
    }

    private fun finishStart(result: OperationResult) {
        startMeasurement?.finish(result)
        startMeasurement = null
    }

    private fun commitPendingConfirmations(instance: Long) {
        val binding = pendingTrackBinding
        if (binding != null && binding.targetInstance == instance) {
            pendingTrackBinding = null
            resolutionPipeline.recordTrackBinding(
                trackKey = binding.trackKey,
                scriptId = binding.scriptId,
                scriptVersion = binding.scriptVersion,
            )
        }
        val qualitySwitch = pendingQualitySwitch
        if (qualitySwitch != null && qualitySwitch.targetInstance == instance) {
            pendingQualitySwitch = null
            preferences.setPreferredQuality(qualitySwitch.targetQuality)
            emitNotice("已切换至 ${qualitySwitch.targetQuality.shortBadge}")
        }
    }

    private fun rollbackPendingQualitySwitch(
        sw: PendingQualitySwitch,
        noticeMessage: String,
    ) {
        pendingQualitySwitch = null
        val failedSelection = selection
        if (failedSelection != null) {
            sources.invalidate(failedSelection.identity)
        }
        if (!wantsPlayback) {
            backend.stopAndClear()
            prepared = false
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isResolving = false,
                    activeQuality = sw.originalQuality,
                )
            }
            return
        }
        val gen = ++generation
        resolveJob?.cancel()
        progressJob?.cancel()
        prepared = false
        selection = null
        expires = null
        backend.stopAndClear()
        _state.update {
            it.copy(
                instance = gen,
                isPlaying = false,
                isResolving = true,
                isBuffering = false,
                activeQuality = sw.originalQuality,
                positionMs = sw.positionMs,
                error = null,
            )
        }
        resetPreload()
        resolveJob = scope.launch {
            try {
                val restored = sources.selectPinned(
                    sw.effectiveTrack,
                    sw.originalQuality,
                    sw.pinnedId,
                    sw.pinnedVersion,
                )
                if (!isActive || gen != generation) return@launch
                val stream = sources.resolve(sw.effectiveTrack, restored, exact = true)
                if (!isActive || gen != generation) return@launch
                if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                    pause()
                    return@launch
                }
                start(
                    originTrack = sw.originTrack,
                    playbackTrack = sw.effectiveTrack,
                    stream = stream,
                    source = restored,
                    position = sw.positionMs,
                    manualOverrideScriptId = sw.manualOverrideScriptId,
                    notice = noticeMessage,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && gen == generation) {
                    fail(safeError((e as? MusicDomainException)?.error))
                }
            }
        }
    }

    fun onBackendIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying && (!wantsPlayback || mediaFocusCoordinator.isExclusiveForegroundActive.value)) {
            backend.setPlayWhenReady(false)
            return
        }
        if (isPlaying) {
            val cur = state.value
            val backendDur = backend.currentDurationMs()
            if (backendDur > 0L && !cur.isOfflinePlayback &&
                TrialClipPolicy.isSuspectedTrialClip(currentExpectedDurationMs, backendDur, isOffline = false)
            ) {
                handleTrialClipDetected(cur.instance, backendDur)
                return
            }
            commitPendingConfirmations(cur.instance)
        }
        _state.update { cur ->
            if (!isPlaying) {
                cur.copy(isPlaying = false, dismissedWhilePlaying = false)
            } else {
                cur.copy(isPlaying = true)
            }
        }
        if (isPlaying) {
            ensureProgressPoller()
            schedulePreload()
        } else {
            // End-of-track also emits isPlaying=false. Keep the chosen shuffle index until END.
            preloadJob?.cancel()
            preloadJob = null
            savePosition()
        }
    }

    fun onBackendTrialClipDetected(instance: Long, actualDurationMs: Long) {
        handleTrialClipDetected(instance, actualDurationMs)
    }

    private fun handleTrialClipDetected(instance: Long, actualDurationMs: Long) {
        val cur = state.value
        if (instance != cur.instance || !prepared || cur.isOfflinePlayback || !cur.hasActiveTrack) {
            return
        }
        pendingTrackBinding = null
        val activeSwitch = pendingQualitySwitch
        if (activeSwitch != null && activeSwitch.targetInstance == cur.instance) {
            rollbackPendingQualitySwitch(
                sw = activeSwitch,
                noticeMessage = "切换音质失败（疑似试听片段），已保持 ${activeSwitch.originalQuality.shortBadge}",
            )
            return
        }

        val failedSelection = selection
        val effectiveTrack = cur.effectivePlaybackTrack ?: return
        if (failedSelection != null) {
            sources.invalidate(failedSelection.identity)
            resolutionPipeline.reportStreamFailure(
                trackKey = effectiveTrack.key,
                scriptId = failedSelection.ref.id,
                scriptVersion = failedSelection.ref.version,
                nonAudio = false,
            )
        }

        if (!wantsPlayback) {
            backend.stopAndClear()
            prepared = false
            progressJob?.cancel()
            _state.update { it.copy(isPlaying = false, isBuffering = false, isResolving = false) }
            return
        }

        val trialError = MusicError.NetworkFailure(
            userMessage = "疑似仅返回试听片段（${formatTrialDuration(actualDurationMs)}），请手动换源",
        )
        val failedId = failedSelection?.ref?.id ?: cur.activeScriptId
        if (cur.currentTrack?.key?.providerId == SourceProviderId.LX_SCRIPT &&
            cur.manualOverrideScriptId == null &&
            resolutionPipeline.isAutoFallbackEnabled()
        ) {
            val nextAttemptedPairs = currentAttemptedPairs.toMutableSet().apply {
                if (!failedId.isNullOrBlank()) add(effectiveTrack.key.serialized to failedId)
            }
            playAtIndex(
                queue = cur.queue,
                index = cur.currentIndex,
                startPositionMs = cur.positionMs,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = false,
                forceOnline = true,
                retry = false,
                preferred = cur.activeQuality,
                fallbackTrack = cur.fallbackPlaybackTrack,
                attemptedPairs = nextAttemptedPairs,
                attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                crossPlatformCandidates = currentCrossPlatformCandidates,
                internalRecovery = true,
                lastError = trialError,
                queueContextId = cur.queueContextId,
            )
            return
        }

        resolveJob?.cancel()
        fail(trialError)
    }

    private fun formatTrialDuration(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    }

    fun onBackendPlaybackStateChanged(
        isBuffering: Boolean,
        ended: Boolean,
        durationMs: Long,
    ) {
        val cur = state.value
        if (durationMs > 0L && !cur.isOfflinePlayback &&
            TrialClipPolicy.isSuspectedTrialClip(currentExpectedDurationMs, durationMs, isOffline = false)
        ) {
            handleTrialClipDetected(cur.instance, durationMs)
            return
        }
        if (!isBuffering && !ended && durationMs > 0L) {
            commitPendingConfirmations(cur.instance)
        }
        _state.update { stateNow ->
            stateNow.copy(
                isBuffering = isBuffering,
                durationMs = if (durationMs > 0L) durationMs else stateNow.durationMs,
            )
        }
        if (isBuffering) ensureProgressPoller()
        if (ended) {
            onTrackEnded()
        }
    }

    fun onTrackEnded() {
        if (!wantsPlayback) return
        finishStart(OperationResult.UNCONFIRMED)
        val cur = _state.value
        // SleepTimer END_OF_TRACK takes precedence even over PlayMode.REPEAT_ONE
        if (SleepTimerPolicy.shouldPauseOnTrackEnd(cur.sleepTimer)) {
            cancelSleepTimer()
            pause()
            emitNotice("本曲已播完，定时关闭已暂停")
            return
        }
        if (cur.playMode == PlayMode.REPEAT_ONE) {
            if (cur.isOfflinePlayback || cur.lastCacheKey != null) {
                backend.seekTo(0L)
                backend.setPlayWhenReady(true)
                _state.update { it.copy(positionMs = 0L, isPlaying = true) }
            } else {
                playAtIndex(
                    queue = cur.queue,
                    index = cur.currentIndex,
                    startPositionMs = 0L,
                    manualOverrideScriptId = cur.manualOverrideScriptId,
                    resetSleepTimerIfManual = false,
                    retry = cur.error != null,
                    preferred = cur.activeQuality,
                    fallbackTrack = cur.fallbackPlaybackTrack,
                    attemptedPairs = currentAttemptedPairs.toSet(),
                    attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                    crossPlatformCandidates = currentCrossPlatformCandidates,
                    suppressFallbackNotice = cur.fallbackPlaybackTrack != null,
                    queueContextId = cur.queueContextId,
                )
            }
            return
        }
        skipNext(manual = false)
    }

    fun onBackendError(
        httpCode: Int? = null,
        versionChanged: Boolean = false,
        nonAudio: Boolean = false,
        sourceError: Boolean = true,
    ) {
        val cur = state.value
        if (!wantsPlayback || !cur.hasActiveTrack) {
            if (!cur.hasActiveTrack) return
            resolveJob?.cancel()
            fail(
                if (!sourceError) {
                    MusicError.Unexpected("音频播放异常，请重试")
                } else {
                    MusicError.NetworkFailure(
                        httpCode,
                        when {
                            cur.isOfflinePlayback -> "本地音频播放失败"
                            nonAudio -> "音源返回非音频内容，请换源或重试"
                            httpCode == 403 || httpCode == 401 -> "音频访问被拒绝，请检查音源权限"
                            else -> "音频请求失败，请重试"
                        },
                    )
                },
            )
            return
        }

        if (!sourceError) {
            // Local service-binding / AudioTrack / offload / decoder-reclaimed / DRM / runtime error:
            // NEVER invalidate healthy links/cache, NEVER pollute failure cache, NEVER trigger fallback.
            resolveJob?.cancel()
            fail(MusicError.Unexpected("音频播放异常，请重试"))
            return
        }

        if (cur.isOfflinePlayback) {
            resolveJob?.cancel()
            fail(MusicError.NetworkFailure(httpCode, "本地音频播放失败"))
            return
        }

        val activeSwitch = pendingQualitySwitch
        if (activeSwitch != null && activeSwitch.targetInstance == cur.instance) {
            rollbackPendingQualitySwitch(
                sw = activeSwitch,
                noticeMessage = "切换音质失败，保持当前音质",
            )
            return
        }

        val expired = httpCode in setOf(401, 403, 410) && expires?.let { it <= now() } == true
        if (!nonAudio) {
            if (versionChanged &&
                consecutiveVersionRecoveries < MAX_CONSECUTIVE_VERSION_RECOVERIES &&
                totalVersionRecoveries < MAX_TOTAL_VERSION_RECOVERIES
            ) {
                consecutiveVersionRecoveries++
                totalVersionRecoveries++
                playAtIndex(
                    queue = cur.queue,
                    index = cur.currentIndex,
                    startPositionMs = cur.positionMs,
                    manualOverrideScriptId = cur.manualOverrideScriptId,
                    resetSleepTimerIfManual = false,
                    forceOnline = true,
                    pinnedScriptId = cur.activeScriptId,
                    pinnedVersion = cur.scriptVersion,
                    retry = true,
                    preferred = cur.activeQuality,
                    recovery = true,
                    markExpiredRefresh = false,
                    fallbackTrack = cur.fallbackPlaybackTrack,
                    attemptedPairs = currentAttemptedPairs.toSet(),
                    attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                    crossPlatformCandidates = currentCrossPlatformCandidates,
                    lastError = lastFailureError,
                    suppressFallbackNotice = true,
                    queueContextId = cur.queueContextId,
                )
                return
            }
            if (expired && !refreshing) {
                // Single same-source refresh preserving cross-platform & attempted context to prevent loops.
                playAtIndex(
                    queue = cur.queue,
                    index = cur.currentIndex,
                    startPositionMs = cur.positionMs,
                    manualOverrideScriptId = cur.manualOverrideScriptId,
                    resetSleepTimerIfManual = false,
                    forceOnline = true,
                    pinnedScriptId = cur.activeScriptId,
                    pinnedVersion = cur.scriptVersion,
                    retry = true,
                    preferred = cur.activeQuality,
                    recovery = true,
                    markExpiredRefresh = true,
                    fallbackTrack = cur.fallbackPlaybackTrack,
                    attemptedPairs = currentAttemptedPairs.toSet(),
                    attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                    crossPlatformCandidates = currentCrossPlatformCandidates,
                    lastError = lastFailureError,
                    suppressFallbackNotice = true,
                    queueContextId = cur.queueContextId,
                )
                return
            }
        }

        val backendError = MusicError.NetworkFailure(
            httpCode,
            when {
                nonAudio -> "音源返回非音频内容，请换源或重试"
                httpCode == 403 || httpCode == 401 -> "音频访问被拒绝，请检查音源权限"
                else -> "音频请求失败，请重试"
            },
        )
        val failedSelection = selection
        val effectiveTrack = cur.effectivePlaybackTrack!!
        if (failedSelection != null) {
            sources.invalidate(failedSelection.identity)
            resolutionPipeline.reportStreamFailure(
                trackKey = effectiveTrack.key,
                scriptId = failedSelection.ref.id,
                scriptVersion = failedSelection.ref.version,
                nonAudio = nonAudio,
            )
        }
        val failedId = failedSelection?.ref?.id ?: cur.activeScriptId
        if (cur.currentTrack?.key?.providerId == SourceProviderId.LX_SCRIPT &&
            cur.manualOverrideScriptId == null &&
            resolutionPipeline.isAutoFallbackEnabled()
        ) {
            val nextAttemptedPairs = currentAttemptedPairs.toMutableSet().apply {
                if (!failedId.isNullOrBlank()) add(effectiveTrack.key.serialized to failedId)
            }
            playAtIndex(
                queue = cur.queue,
                index = cur.currentIndex,
                startPositionMs = cur.positionMs,
                manualOverrideScriptId = null,
                resetSleepTimerIfManual = false,
                forceOnline = true,
                retry = false,
                preferred = cur.activeQuality,
                fallbackTrack = cur.fallbackPlaybackTrack,
                attemptedPairs = nextAttemptedPairs,
                attemptedCrossTrackKeys = currentAttemptedCrossTrackKeys.toSet(),
                crossPlatformCandidates = currentCrossPlatformCandidates,
                internalRecovery = true,
                lastError = backendError,
                queueContextId = cur.queueContextId,
            )
            return
        }

        resolveJob?.cancel()
        fail(backendError)
    }

    private fun fail(error: MusicError) {
        finishStart(OperationResult.FAILURE)
        wantsPlayback = false
        prepared = false
        pendingQualitySwitch = null
        pendingTrackBinding = null
        backend.stopAndClear()
        progressJob?.cancel()
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                isResolving = false,
                dismissedWhilePlaying = false,
                error = error,
                offlineMissingTrack = if (error is MusicError.OfflineFileMissing) it.currentTrack else null,
            )
        }
        resetPreload()
        queueStore?.save(state.value)
    }

    private fun playAtIndex(
        queue: List<AudioTrack>,
        index: Int,
        startPositionMs: Long,
        manualOverrideScriptId: String?,
        resetSleepTimerIfManual: Boolean,
        forceOnline: Boolean = false,
        pinnedScriptId: String? = null,
        pinnedVersion: String? = null,
        retry: Boolean = false,
        preferred: AudioQuality = preferences.getPreferredQuality(),
        recovery: Boolean = false,
        markExpiredRefresh: Boolean = recovery,
        internalRecovery: Boolean = recovery,
        fallbackTrack: AudioTrack? = null,
        attemptedPairs: Set<Pair<String, String>> = emptySet(),
        attemptedCrossTrackKeys: Set<String> = emptySet(),
        crossPlatformCandidates: List<AudioTrack>? = null,
        lastError: MusicError? = null,
        suppressFallbackNotice: Boolean = false,
        queueContextId: String? = state.value.queueContextId,
    ) {
        val track = queue.getOrNull(index) ?: return
        // Expired URLs, rejected trial clips and source fallback are still the same queue dispatch.
        if (!internalRecovery) {
            finishStart(OperationResult.INTERRUPTED)
            startMeasurement = timings?.begin(Feature.AUDIO)
        }
        val prevState = state.value
        val sameOriginTrack = prevState.currentTrack?.key == track.key
        val keepExistingLyrics = sameOriginTrack && prevState.lyrics != null
        val gen = ++generation
        resolveJob?.cancel()
        if (!keepExistingLyrics) {
            lyricsJob?.cancel()
            fallbackLyricsJob?.cancel()
        }
        progressJob?.cancel()
        prepared = false
        wantsPlayback = true
        refreshing = markExpiredRefresh
        if (!recovery) {
            consecutiveVersionRecoveries = 0
            totalVersionRecoveries = 0
        }
        currentExpectedDurationMs = 0L
        pendingQualitySwitch = null
        pendingTrackBinding = null
        pendingPreference = if (!retry && manualOverrideScriptId == null && attemptedPairs.isEmpty() && fallbackTrack == null) preferred else null
        selection = null
        expires = null
        currentAttemptedPairs = attemptedPairs.toMutableSet()
        currentAttemptedCrossTrackKeys = attemptedCrossTrackKeys.toMutableSet()
        currentCrossPlatformCandidates = crossPlatformCandidates
        lastFailureError = lastError
        backend.stopAndClear()
        _state.update {
            it.copy(
                instance = gen,
                queue = queue,
                currentIndex = index,
                queueContextId = queueContextId,
                isPlaying = false,
                isResolving = true,
                isBuffering = false,
                bufferedPositionMs = 0,
                positionMs = startPositionMs,
                durationMs = (fallbackTrack?.durationMs?.takeIf { d -> d > 0L } ?: track.durationMs).coerceAtLeast(0),
                activeQuality = preferred,
                activeScriptId = pinnedScriptId ?: manualOverrideScriptId,
                manualOverrideScriptId = manualOverrideScriptId,
                scriptVersion = pinnedVersion,
                isOfflinePlayback = false,
                lastCacheKey = null,
                fallbackPlaybackTrack = fallbackTrack,
                fallbackScriptName = if (fallbackTrack != null) prevState.fallbackScriptName else null,
                dismissedWhilePlaying = false,
                lyrics = if (keepExistingLyrics) prevState.lyrics else null,
                isLyricsLoading = !keepExistingLyrics,
                error = null,
                statusNoticeEvent = null,
                offlineMissingTrack = null,
            )
        }
        if (resetSleepTimerIfManual && state.value.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) cancelSleepTimer()
        resetPreload()
        queueStore?.save(state.value)
        if (!keepExistingLyrics) {
            lyricsJob = scope.launch {
                val doc = try {
                    withContext(Dispatchers.IO) { lyricsRepository.loadLyrics(track) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!isActive || state.value.currentTrack?.key != track.key) return@launch
                if (doc != null) {
                    _state.update { it.copy(lyrics = doc, isLyricsLoading = false) }
                    return@launch
                }
                val activeFallback = state.value.fallbackPlaybackTrack
                if (activeFallback != null && activeFallback.key != track.key) {
                    loadFallbackLyrics(track, activeFallback)
                } else {
                    _state.update { it.copy(lyrics = null, isLyricsLoading = false) }
                }
            }
        }

        resolveJob = scope.launch {
            try {
                val local = if (forceOnline || fallbackTrack != null) null else withContext(Dispatchers.IO) {
                    val item = offlineManager.findItemForTrack(track.key)
                    if (item?.state != DownloadState.COMPLETED) return@withContext null
                    val file = offlineManager.findCompletedLocalFile(track.key)
                    val payload = offlineManager.decodePayload(item.localRef)
                    if (file == null || payload == null || !offlineManager.isLocalFileIntact(item)) {
                        throw MusicDomainException(MusicError.OfflineFileMissing())
                    }
                    ResolvedAudioStream(file.second, payload.quality)
                }
                if (!isActive || gen != generation) return@launch

                if (local != null) {
                    if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                        pause()
                        return@launch
                    }
                    start(track, track, local, null, startPositionMs, manualOverrideScriptId)
                    return@launch
                }

                val allowAutoFallback = track.key.providerId == SourceProviderId.LX_SCRIPT &&
                    manualOverrideScriptId == null &&
                    resolutionPipeline.isAutoFallbackEnabled()

                if (pinnedScriptId != null) {
                    val activeTarget = fallbackTrack ?: track
                    val pinnedSuccess: Pair<MusicSelection, ResolvedAudioStream>? = try {
                        val pinned = sources.selectPinned(activeTarget, preferred, pinnedScriptId, pinnedVersion) { ref ->
                            if (isActive && gen == generation) {
                                _state.update { it.copy(activeScriptId = ref.id, scriptVersion = ref.version) }
                                queueStore?.save(state.value)
                            }
                        }
                        if (!isActive || gen != generation) return@launch
                        val stream = try {
                            sources.resolve(activeTarget, pinned, retry = retry)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (allowAutoFallback) {
                                resolutionPipeline.reportStreamFailure(
                                    trackKey = activeTarget.key,
                                    scriptId = pinned.ref.id,
                                    scriptVersion = pinned.ref.version,
                                    nonAudio = false,
                                )
                                currentAttemptedPairs.add(activeTarget.key.serialized to pinned.ref.id)
                                lastFailureError = safeError((e as? MusicDomainException)?.error)
                                null
                            } else {
                                throw e
                            }
                        }
                        stream?.let { pinned to it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: MusicDomainException) {
                        if (allowAutoFallback) {
                            // If script was deleted or upgraded (v1 -> v2), do NOT poison or exclude the upgraded script.
                            if (e.error !is MusicError.NoActiveScript) {
                                if (!pinnedVersion.isNullOrBlank()) {
                                    resolutionPipeline.reportStreamFailure(
                                        trackKey = activeTarget.key,
                                        scriptId = pinnedScriptId,
                                        scriptVersion = pinnedVersion,
                                        nonAudio = false,
                                    )
                                }
                                currentAttemptedPairs.add(activeTarget.key.serialized to pinnedScriptId)
                            }
                            lastFailureError = safeError(e.error)
                            null
                        } else {
                            throw e
                        }
                    } catch (e: Exception) {
                        if (allowAutoFallback) {
                            if (!pinnedVersion.isNullOrBlank()) {
                                resolutionPipeline.reportStreamFailure(
                                    trackKey = activeTarget.key,
                                    scriptId = pinnedScriptId,
                                    scriptVersion = pinnedVersion,
                                    nonAudio = false,
                                )
                            }
                            currentAttemptedPairs.add(activeTarget.key.serialized to pinnedScriptId)
                            lastFailureError = safeError((e as? MusicDomainException)?.error)
                            null
                        } else {
                            throw e
                        }
                    }
                    if (!isActive || gen != generation) return@launch
                    if (pinnedSuccess != null) {
                        if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                            pause()
                            return@launch
                        }
                        val (pinned, stream) = pinnedSuccess
                        start(
                            originTrack = track,
                            playbackTrack = activeTarget,
                            stream = stream,
                            source = pinned,
                            position = clampedStartPosition(activeTarget, startPositionMs),
                            manualOverrideScriptId = manualOverrideScriptId,
                        )
                        return@launch
                    }
                    refreshing = false
                }

                suspend fun tryPlatformCandidates(
                    targetTrack: AudioTrack,
                    isCrossPlatform: Boolean,
                    firstRetry: Boolean,
                ): Boolean {
                    val excludeScriptIds = currentAttemptedPairs
                        .filter { it.first == targetTrack.key.serialized }
                        .mapTo(hashSetOf()) { it.second }
                    val overrideId = if (isCrossPlatform) null else manualOverrideScriptId
                    val candidates = try {
                        sources.planSelections(
                            track = targetTrack,
                            preferred = preferred,
                            manualOverrideScriptId = overrideId,
                            excludeScriptIds = excludeScriptIds,
                        )
                    } catch (e: MusicDomainException) {
                        if (!isCrossPlatform &&
                            targetTrack.key.providerId == SourceProviderId.LX_SCRIPT &&
                            e.error is MusicError.UnsupportedPlatform &&
                            manualOverrideScriptId == null &&
                            !resolutionPipeline.isAutoFallbackEnabled()
                        ) {
                            val primaryRef = withContext(Dispatchers.IO) { resolutionPipeline.activePrimaryScriptRef() }
                            if (primaryRef != null && isActive && gen == generation) {
                                _state.update { it.copy(activeScriptId = primaryRef.first, scriptVersion = primaryRef.second) }
                                queueStore?.save(state.value)
                            }
                        }
                        if (allowAutoFallback && e.error is MusicError.UnsupportedPlatform) {
                            lastFailureError = safeError(e.error)
                            return false
                        }
                        if (isCrossPlatform) {
                            lastFailureError = safeError(e.error)
                            return false
                        }
                        throw e
                    }
                    if (!isActive || gen != generation) return false
                    if (candidates.isEmpty()) return false

                    for ((idx, candidateSel) in candidates.withIndex()) {
                        if (!isActive || gen != generation) return false
                        currentAttemptedPairs.add(targetTrack.key.serialized to candidateSel.ref.id)
                        _state.update {
                            it.copy(
                                activeScriptId = candidateSel.ref.id,
                                scriptVersion = candidateSel.ref.version,
                            )
                        }
                        if (!isCrossPlatform) {
                            queueStore?.save(state.value)
                        }

                        val stream = try {
                            sources.resolve(targetTrack, candidateSel, retry = firstRetry && idx == 0)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            lastFailureError = safeError((e as? MusicDomainException)?.error)
                            resolutionPipeline.reportStreamFailure(
                                trackKey = targetTrack.key,
                                scriptId = candidateSel.ref.id,
                                scriptVersion = candidateSel.ref.version,
                                nonAudio = false,
                            )
                            if (overrideId != null || !resolutionPipeline.isAutoFallbackEnabled()) {
                                break
                            }
                            continue
                        }

                        if (!isActive || gen != generation) return false
                        if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                            pause()
                            return true
                        }

                        if (!isCrossPlatform) {
                            val triggeredFallback = manualOverrideScriptId == null &&
                                (candidateSel.isFallback || attemptedPairs.isNotEmpty())
                            if (track.key.providerId == SourceProviderId.LX_SCRIPT &&
                                (manualOverrideScriptId != null || triggeredFallback)
                            ) {
                                pendingTrackBinding = PendingTrackBinding(
                                    targetInstance = gen,
                                    trackKey = track.key,
                                    scriptId = candidateSel.ref.id,
                                    scriptVersion = candidateSel.ref.version,
                                )
                            }
                            val fallbackNotice = if (triggeredFallback && !suppressFallbackNotice) {
                                "主源不可用，已由「${candidateSel.scriptName}」播放"
                            } else {
                                null
                            }
                            start(track, track, stream, candidateSel, startPositionMs, manualOverrideScriptId, fallbackNotice)
                        } else {
                            val effectivePos = clampedStartPosition(targetTrack, startPositionMs)
                            val fallbackNotice = if (!suppressFallbackNotice) {
                                val platformLabel = targetTrack.platform?.displayName ?: targetTrack.key.sourceCode
                                "原平台暂不可用，已切换至「$platformLabel · ${candidateSel.scriptName}」播放"
                            } else {
                                null
                            }
                            start(track, targetTrack, stream, candidateSel, effectivePos, null, fallbackNotice)
                        }
                        return true
                    }
                    return false
                }

                // 1) Try same-platform candidates for originTrack (when not already in cross-platform stage)
                if (fallbackTrack == null) {
                    if (tryPlatformCandidates(track, isCrossPlatform = false, firstRetry = retry)) {
                        return@launch
                    }
                } else {
                    // Already playing a cross-platform candidate: try any remaining scripts for that same cross-platform track first
                    if (tryPlatformCandidates(fallbackTrack, isCrossPlatform = true, firstRetry = false)) {
                        return@launch
                    }
                    currentAttemptedCrossTrackKeys.add(fallbackTrack.key.serialized)
                }

                if (!isActive || gen != generation) return@launch

                // 2) Option B Cross-platform auto-fallback (only when auto-fallback ON, no manual lock, catalogService wired)
                val catalog = catalogService
                if (allowAutoFallback && catalog != null) {
                    var crossSearchTimedOut = false
                    val crossCandidates = currentCrossPlatformCandidates ?: run {
                        val targetCodes = withContext(Dispatchers.IO) {
                            resolutionPipeline.effectiveSupportedPlatforms()
                        } - track.key.sourceCode.lowercase()
                        val targetPlatforms = targetCodes.mapNotNull { MusicPlatform.fromCode(it) }
                        if (targetPlatforms.isEmpty()) {
                            emptyList<AudioTrack>().also { currentCrossPlatformCandidates = it }
                        } else {
                            if (!suppressFallbackNotice) {
                                emitNotice("原平台暂不可用，正在尝试其他平台…")
                            }
                            val query = CrossPlatformTrackMatcher.buildSearchQuery(track)
                            val searchResults = withContext(Dispatchers.IO) {
                                withTimeoutOrNull(crossPlatformSearchTimeoutMs) {
                                    catalog.searchAcrossPlatforms(
                                        query = query,
                                        targetPlatforms = targetPlatforms,
                                        limitPerPlatform = CROSS_PLATFORM_SEARCH_LIMIT_PER_PLATFORM,
                                    )
                                }
                            }
                            if (!isActive || gen != generation) return@launch
                            if (searchResults == null) {
                                crossSearchTimedOut = true
                                emptyList<AudioTrack>().also { currentCrossPlatformCandidates = it }
                            } else {
                                val rawTracks = searchResults.flatMap { it.tracks }
                                CrossPlatformTrackMatcher.rankCandidates(
                                    origin = track,
                                    candidates = rawTracks,
                                    maxResults = MAX_CROSS_PLATFORM_CANDIDATES,
                                ).also { currentCrossPlatformCandidates = it }
                            }
                        }
                    }

                    for (candTrack in crossCandidates) {
                        if (!isActive || gen != generation) return@launch
                        if (currentAttemptedCrossTrackKeys.size >= MAX_CROSS_PLATFORM_CANDIDATES) break
                        if (candTrack.key.serialized in currentAttemptedCrossTrackKeys) continue
                        if (tryPlatformCandidates(candTrack, isCrossPlatform = true, firstRetry = false)) {
                            return@launch
                        }
                        currentAttemptedCrossTrackKeys.add(candTrack.key.serialized)
                    }

                    if (isActive && gen == generation) {
                        val terminal = when {
                            crossSearchTimedOut -> MusicError.NetworkFailure(userMessage = "跨平台寻源超时，请重试或手动换源")
                            crossCandidates.isEmpty() -> MusicError.NetworkFailure(userMessage = "未在其他平台找到匹配曲目，请手动换源或重试")
                            else -> lastFailureError ?: MusicError.NetworkFailure(userMessage = "可用音源均播放失败，请重试或手动换源")
                        }
                        fail(terminal)
                    }
                    return@launch
                }

                if (isActive && gen == generation) {
                    val terminal = lastFailureError ?: if (attemptedPairs.isNotEmpty()) {
                        MusicError.NetworkFailure(userMessage = "可用音源均播放失败，请重试或手动换源")
                    } else {
                        MusicError.NoActiveScript("音源不可用，请重新选择音源")
                    }
                    fail(terminal)
                }
            } catch (e: CancellationException) {
                if (isActive && gen == generation) fail(MusicError.ScriptTimeout())
                throw e
            } catch (e: Exception) {
                if (isActive && gen == generation) fail(safeError((e as? MusicDomainException)?.error))
            }
        }
    }

    private fun clampedStartPosition(targetTrack: AudioTrack, startPositionMs: Long): Long {
        if (startPositionMs <= 0L) return 0L
        val dur = targetTrack.durationMs
        if (dur > 0L && startPositionMs >= (dur - CROSS_PLATFORM_EOF_GUARD_MS).coerceAtLeast(0L)) {
            return 0L
        }
        return startPositionMs
    }

    private suspend fun loadFallbackLyrics(originTrack: AudioTrack, fallbackTrack: AudioTrack) {
        val fallbackDoc = try {
            withContext(Dispatchers.IO) { lyricsRepository.loadLyrics(fallbackTrack) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (state.value.currentTrack?.key == originTrack.key &&
            state.value.fallbackPlaybackTrack?.key == fallbackTrack.key
        ) {
            _state.update { it.copy(lyrics = fallbackDoc, isLyricsLoading = false) }
        }
    }

    private fun safeError(error: MusicError?): MusicError = when (error) {
        is MusicError.ScriptTimeout -> MusicError.ScriptTimeout(
            when {
                "排队" in error.userMessage -> "音源解析排队超时"
                "初始化" in error.userMessage -> "音源初始化超时"
                else -> "音源解析超时"
            },
        )
        is MusicError.NoActiveScript -> MusicError.NoActiveScript("音源不可用，请重新选择音源")
        is MusicError.OfflineFileMissing -> MusicError.OfflineFileMissing()
        is MusicError.ScriptCircuitOpen -> MusicError.ScriptCircuitOpen()
        is MusicError.UnsupportedPlatform -> MusicError.UnsupportedPlatform(
            sourceCode = error.sourceCode,
            userMessage = MusicHttpGuard.redactSecrets(error.userMessage).ifBlank { "当前音源不支持该平台" },
        )
        is MusicError.UnsupportedQuality -> MusicError.UnsupportedQuality(error.quality)
        is MusicError.SecurityViolation -> MusicError.SecurityViolation()
        is MusicError.NetworkFailure -> error
        else -> MusicError.Unexpected("音源解析失败，请重试")
    }

    private fun start(
        originTrack: AudioTrack,
        playbackTrack: AudioTrack,
        stream: ResolvedAudioStream,
        source: MusicSelection?,
        position: Long,
        manualOverrideScriptId: String?,
        notice: String? = null,
    ) {
        val isCrossPlatform = playbackTrack.key != originTrack.key
        val noticeEvent = notice?.let { NoticeEvent(++noticeSeq, it) }
        val expectedDuration = TrialClipPolicy.expectedDurationMs(originTrack.durationMs, playbackTrack.durationMs)
        currentExpectedDurationMs = expectedDuration
        selection = source
        expires = stream.expiresAtEpochMs
        prepared = true
        _state.update {
            it.copy(
                instance = generation,
                isResolving = false,
                isPlaying = false,
                isBuffering = true,
                positionMs = position,
                bufferedPositionMs = position,
                durationMs = playbackTrack.durationMs.takeIf { d -> d > 0L } ?: it.durationMs,
                isOfflinePlayback = source == null,
                activeQuality = stream.quality,
                activeScriptId = source?.ref?.id,
                manualOverrideScriptId = manualOverrideScriptId,
                scriptVersion = source?.ref?.version,
                error = null,
                statusNoticeEvent = noticeEvent ?: it.statusNoticeEvent,
                lastCacheKey = source?.let { playbackTrack.key.stableCacheKey(stream.quality) },
                fallbackPlaybackTrack = playbackTrack.takeIf { isCrossPlatform },
                fallbackScriptName = source?.scriptName?.takeIf { isCrossPlatform },
            )
        }
        // Keep mediaId & notification metadata bound to originTrack while customCacheKey isolates playbackTrack bytes.
        backend.playMedia(
            track = originTrack,
            uri = stream.url,
            headers = stream.headers,
            customCacheKey = source?.identity,
            isOfflineLocalFile = source == null,
            startPositionMs = position,
            expectedDurationMs = expectedDuration,
        )
        if (backend.isRunning()) {
            _state.update { it.copy(isBuffering = false) }
            onBackendIsPlayingChanged(true)
        }
        queueStore?.save(state.value)
        lastSave = android.os.SystemClock.elapsedRealtime()
        ensureProgressPoller()

        // Dual-order lyrics fallback: if originTrack lyrics already finished with null before cross-platform start(),
        // load fallbackTrack lyrics now cleanly without racing with track switches.
        if (isCrossPlatform && state.value.lyrics == null && !state.value.isLyricsLoading) {
            fallbackLyricsJob?.cancel()
            fallbackLyricsJob = scope.launch {
                loadFallbackLyrics(originTrack, playbackTrack)
            }
        }
    }

    private fun samplePosition() {
        if (!prepared || !backend.hasMedia()) return
        val cur = state.value
        val pos = backend.currentPositionMs().coerceAtLeast(0)
        val dur = backend.currentDurationMs()
        if (dur > 0L && !cur.isOfflinePlayback &&
            TrialClipPolicy.isSuspectedTrialClip(currentExpectedDurationMs, dur, isOffline = false)
        ) {
            handleTrialClipDetected(cur.instance, dur)
            return
        }
        val buffer = backend.bufferedPositionMs()
        _state.update { stateNow ->
            stateNow.copy(
                positionMs = pos,
                bufferedPositionMs = buffer.coerceAtLeast(pos),
                durationMs = dur.takeIf { it > 0 } ?: stateNow.durationMs,
            )
        }
    }

    private fun ensureProgressPoller() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive && prepared && (state.value.isPlaying || state.value.isBuffering)) {
                samplePosition()
                if (android.os.SystemClock.elapsedRealtime() - lastSave >= 5000L) savePosition()
                delay(pollIntervalMs)
            }
        }
    }

    companion object {
        private const val MAX_CONSECUTIVE_VERSION_RECOVERIES: Int = 1
        private const val MAX_TOTAL_VERSION_RECOVERIES: Int = 3
        const val DEFAULT_CROSS_PLATFORM_SEARCH_TIMEOUT_MS: Long = 5_000L
        const val MAX_CROSS_PLATFORM_CANDIDATES: Int = CrossPlatformTrackMatcher.DEFAULT_MAX_CANDIDATES
        private const val CROSS_PLATFORM_SEARCH_LIMIT_PER_PLATFORM: Int = 5
        private const val CROSS_PLATFORM_EOF_GUARD_MS: Long = 3_000L
    }
}
