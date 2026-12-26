package io.github.red060324.kirastream.music.playback

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.QueueNavigationPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SleepTimerState
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Narrow platform player adapter port implemented by Android (Media3/ExoPlayer)
 * and iOS (AVPlayer + AVAssetResourceLoaderDelegate + MPNowPlayingInfoCenter).
 */
interface MusicPlayerBackend {
    fun playMedia(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long = 0L,
    )

    fun setPlayWhenReady(play: Boolean)
    fun seekTo(positionMs: Long)
    fun stopAndClear()
    fun currentPositionMs(): Long
    fun currentDurationMs(): Long
}

data class MusicPlaybackUiState(
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isResolving: Boolean = false,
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
    val statusNotice: String? = null,
    val offlineMissingTrack: AudioTrack? = null,
    val activeOverrideScriptId: String? = null,
    val lastCacheKey: String? = null,
) {
    val currentTrack: AudioTrack?
        get() = queue.getOrNull(currentIndex)

    val hasActiveTrack: Boolean
        get() = currentTrack != null
}

/**
 * Cross-platform music playback orchestration controller in `:core-music` `commonMain`.
 *
 * Concurrency invariants:
 * - [jobLock] atomically guards [resolveGeneration] and the 4 mutable [Job] slots
 *   ([resolveJob], [lyricsJob], [sleepTimerJob], [progressJob]).
 * - New jobs are created with [CoroutineStart.LAZY] and registered inside [jobLock],
 *   then old jobs are cancelled and new jobs are started strictly OUTSIDE [jobLock].
 * - [jobLock] is NEVER held while invoking [backend], [preferences], or any suspend callback,
 *   eliminating TOCTOU races and AB-BA deadlocks across UI/IO/audio threads.
 */
class MusicPlaybackController(
    private val sourceProvider: LxScriptProvider,
    private val lyricsRepository: MusicLyricsRepository,
    private val offlineManager: MusicOfflineManager,
    private val preferences: MusicPreferences,
    private val mediaFocusCoordinator: MediaFocusCoordinator,
    val backend: MusicPlayerBackend,
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = 500L,
) {
    private val _state = MutableStateFlow(
        MusicPlaybackUiState(
            activeQuality = preferences.getPreferredQuality(),
            playMode = preferences.getPlayMode(),
        ),
    )
    val state: StateFlow<MusicPlaybackUiState> = _state.asStateFlow()

    private val jobLock = PlatformLock()
    private var resolveGeneration: Long = 0L
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var progressJob: Job? = null

    init {
        // Observe exclusive foreground focus (e.g., entering anime player pauses music cleanly)
        scope.launch {
            mediaFocusCoordinator.isExclusiveForegroundActive.collect { exclusive ->
                if (exclusive) {
                    val cur = _state.value
                    if (cur.isPlaying || cur.dismissedWhilePlaying) {
                        backend.setPlayWhenReady(false)
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                dismissedWhilePlaying = false,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun currentGeneration(): Long = jobLock.withLock { resolveGeneration }

    fun playTrack(track: AudioTrack, queue: List<AudioTrack> = listOf(track)) {
        val effectiveQueue = if (queue.isEmpty()) listOf(track) else queue
        val idx = effectiveQueue.indexOfFirst { it.key == track.key }.takeIf { it >= 0 } ?: 0
        playAtIndex(effectiveQueue, idx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
    }

    fun playQueue(queue: List<AudioTrack>, startIndex: Int = 0) {
        if (queue.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, queue.lastIndex)
        playAtIndex(queue, safeIdx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
    }

    fun togglePlayPause() {
        val cur = _state.value
        if (cur.currentTrack == null) return
        if (cur.isPlaying) {
            pause()
        } else {
            if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                return
            }
            if (cur.error != null || cur.offlineMissingTrack != null) {
                playAtIndex(cur.queue, cur.currentIndex, cur.positionMs, cur.activeOverrideScriptId, resetSleepTimerIfManual = false)
            } else {
                backend.setPlayWhenReady(true)
                _state.update { it.copy(isPlaying = true, error = null) }
                ensureProgressPoller()
            }
        }
    }

    fun pause() {
        backend.setPlayWhenReady(false)
        // Entering pause ALWAYS resets dismissedWhilePlaying = false to prevent ghost state
        _state.update {
            it.copy(
                isPlaying = false,
                dismissedWhilePlaying = false,
            )
        }
    }

    fun resume(): Boolean {
        if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
            return false
        }
        val cur = _state.value
        if (cur.currentTrack == null) return false
        backend.setPlayWhenReady(true)
        _state.update { it.copy(isPlaying = true, error = null) }
        ensureProgressPoller()
        return true
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        backend.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun skipNext(manual: Boolean = true) {
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (manual && cur.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) {
            cancelSleepTimer()
        }
        val nextIdx = QueueNavigationPolicy.nextIndex(
            queueSize = cur.queue.size,
            currentIndex = cur.currentIndex,
            mode = cur.playMode,
            manualSkip = manual,
        )
        if (nextIdx >= 0) {
            playAtIndex(cur.queue, nextIdx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = manual)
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
            playAtIndex(cur.queue, prevIdx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
        }
    }

    fun removeFromQueue(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        val updated = cur.queue.toMutableList().also { it.removeAt(index) }
        if (updated.isEmpty()) {
            clearSession()
            return
        }
        when {
            index == cur.currentIndex -> {
                val nextIdx = index.coerceAtMost(updated.lastIndex)
                playAtIndex(updated, nextIdx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
            }
            index < cur.currentIndex -> {
                _state.update { it.copy(queue = updated, currentIndex = cur.currentIndex - 1) }
            }
            else -> {
                _state.update { it.copy(queue = updated) }
            }
        }
    }

    fun cyclePlayMode(): PlayMode {
        val next = _state.value.playMode.next()
        preferences.setPlayMode(next)
        _state.update { it.copy(playMode = next) }
        return next
    }

    fun setPlayMode(mode: PlayMode) {
        preferences.setPlayMode(mode)
        _state.update { it.copy(playMode = mode) }
    }

    fun dismissMiniPlayer() {
        _state.update { cur ->
            if (cur.isPlaying && cur.hasActiveTrack) {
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
        val jobsToCancel = jobLock.withLock {
            resolveGeneration += 1L
            val snapshot = listOfNotNull(resolveJob, lyricsJob, sleepTimerJob, progressJob)
            resolveJob = null
            lyricsJob = null
            sleepTimerJob = null
            progressJob = null
            snapshot
        }
        for (job in jobsToCancel) {
            job.cancel()
        }
        backend.stopAndClear()
        _state.update {
            it.copy(
                queue = emptyList(),
                currentIndex = -1,
                isPlaying = false,
                isBuffering = false,
                isResolving = false,
                positionMs = 0L,
                durationMs = 0L,
                isOfflinePlayback = false,
                dismissedWhilePlaying = false,
                sleepTimer = SleepTimerState(),
                lyrics = null,
                isLyricsLoading = false,
                error = null,
                statusNotice = null,
                offlineMissingTrack = null,
                activeOverrideScriptId = null,
                lastCacheKey = null,
            )
        }
    }

    fun clearStatusNotice() {
        _state.update { it.copy(statusNotice = null) }
    }

    fun retryCurrentTrack() {
        val cur = _state.value
        if (cur.currentTrack == null) return
        playAtIndex(cur.queue, cur.currentIndex, cur.positionMs, cur.activeOverrideScriptId, resetSleepTimerIfManual = false)
    }

    /**
     * Online quality switching: preserves playback position, keeps old audio running on failure.
     * In offline playback, displays a read-only notice without interrupting playback.
     */
    fun switchQuality(targetQuality: AudioQuality) {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        if (cur.isOfflinePlayback) {
            _state.update { it.copy(statusNotice = "当前为离线 ${cur.activeQuality.shortBadge}，不可切换在线音质") }
            return
        }
        if (targetQuality == cur.activeQuality && cur.error == null) {
            return
        }
        val prevPosition = backend.currentPositionMs().takeIf { it > 0L } ?: cur.positionMs
        val overrideScriptId = cur.activeOverrideScriptId
        _state.update { it.copy(isResolving = true, statusNotice = null) }

        val (oldResolve, newResolve) = jobLock.withLock {
            val gen = ++resolveGeneration
            val prev = resolveJob
            val created = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val stream = sourceProvider.resolveStreamExactQuality(
                        track = track,
                        exactQuality = targetQuality,
                        overrideScriptId = overrideScriptId,
                    )
                    if (currentGeneration() != gen) return@launch
                    if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                        _state.update { it.copy(isResolving = false) }
                        return@launch
                    }
                    val cacheKey = track.key.stableCacheKey(stream.quality)
                    preferences.setPreferredQuality(stream.quality)
                    if (currentGeneration() != gen) return@launch
                    backend.playMedia(
                        track = track,
                        uri = stream.url,
                        headers = stream.headers,
                        customCacheKey = cacheKey,
                        isOfflineLocalFile = false,
                        startPositionMs = prevPosition,
                    )
                    if (currentGeneration() != gen) return@launch
                    _state.update {
                        it.copy(
                            isResolving = false,
                            isPlaying = true,
                            activeQuality = stream.quality,
                            positionMs = prevPosition,
                            lastCacheKey = cacheKey,
                            error = null,
                            statusNotice = "已切换至 ${stream.quality.shortBadge}",
                        )
                    }
                    ensureProgressPoller()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MusicDomainException) {
                    if (currentGeneration() == gen) {
                        // Keep existing audio playing uninterrupted!
                        _state.update {
                            it.copy(
                                isResolving = false,
                                statusNotice = e.error.userMessage,
                            )
                        }
                    }
                } catch (_: Throwable) {
                    if (currentGeneration() == gen) {
                        _state.update {
                            it.copy(
                                isResolving = false,
                                statusNotice = "切换 ${targetQuality.shortBadge} 失败，保持当前音质",
                            )
                        }
                    }
                }
            }
            resolveJob = created
            prev to created
        }
        oldResolve?.cancel()
        newResolve.start()
    }

    /**
     * Explicit manual source switch (same platform, another installed script).
     * Scoped strictly to the current track; NEVER modifies global active script preference.
     */
    fun switchCurrentTrackScript(scriptId: String) {
        val cur = _state.value
        if (cur.currentTrack == null) return
        val prevPosition = backend.currentPositionMs().takeIf { it > 0L } ?: cur.positionMs
        playAtIndex(
            queue = cur.queue,
            index = cur.currentIndex,
            startPositionMs = prevPosition,
            overrideScriptId = scriptId,
            resetSleepTimerIfManual = false,
            forceOnline = true,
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
            overrideScriptId = null,
            resetSleepTimerIfManual = false,
        )
    }

    fun setSleepTimer(preset: SleepTimerPreset) {
        val initial = SleepTimerPolicy.start(preset, currentTimeMillis())
        _state.update { it.copy(sleepTimer = initial) }
        val (oldTimer, newTimer) = jobLock.withLock {
            val prev = sleepTimerJob
            val created = if (preset == SleepTimerPreset.OFF || preset == SleepTimerPreset.END_OF_TRACK) {
                null
            } else {
                scope.launch(start = CoroutineStart.LAZY) {
                    while (isActive) {
                        delay(1_000L)
                        val (nextState, expired) = SleepTimerPolicy.tick(_state.value.sleepTimer, currentTimeMillis())
                        _state.update { it.copy(sleepTimer = nextState) }
                        if (expired) {
                            pause()
                            _state.update { it.copy(statusNotice = "定时关闭已暂停播放") }
                            break
                        }
                    }
                }
            }
            sleepTimerJob = created
            prev to created
        }
        oldTimer?.cancel()
        newTimer?.start()
    }

    fun cancelSleepTimer() {
        val oldTimer = jobLock.withLock {
            val prev = sleepTimerJob
            sleepTimerJob = null
            prev
        }
        oldTimer?.cancel()
        _state.update { it.copy(sleepTimer = SleepTimerState()) }
    }

    fun onBackendIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying && mediaFocusCoordinator.isExclusiveForegroundActive.value) {
            backend.setPlayWhenReady(false)
            return
        }
        _state.update { cur ->
            if (!isPlaying) {
                cur.copy(isPlaying = false, dismissedWhilePlaying = false)
            } else {
                cur.copy(isPlaying = true)
            }
        }
        if (isPlaying) ensureProgressPoller()
    }

    fun onBackendPlaybackStateChanged(
        isBuffering: Boolean,
        ended: Boolean,
        durationMs: Long,
    ) {
        _state.update { cur ->
            cur.copy(
                isBuffering = isBuffering,
                durationMs = if (durationMs > 0L) durationMs else cur.durationMs,
            )
        }
        if (ended) {
            onTrackEnded()
        }
    }

    fun onTrackEnded() {
        val cur = _state.value
        // SleepTimer END_OF_TRACK takes precedence even over PlayMode.REPEAT_ONE
        if (SleepTimerPolicy.shouldPauseOnTrackEnd(cur.sleepTimer)) {
            cancelSleepTimer()
            pause()
            _state.update { it.copy(statusNotice = "本曲已播完，定时关闭已暂停") }
            return
        }
        if (cur.playMode == PlayMode.REPEAT_ONE) {
            if (cur.currentTrack == null) return
            if (cur.isOfflinePlayback || cur.lastCacheKey != null) {
                backend.seekTo(0L)
                backend.setPlayWhenReady(true)
                _state.update { it.copy(positionMs = 0L, isPlaying = true) }
            } else {
                playAtIndex(cur.queue, cur.currentIndex, 0L, cur.activeOverrideScriptId, resetSleepTimerIfManual = false)
            }
            return
        }
        skipNext(manual = false)
    }

    fun onBackendError(message: String) {
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                isResolving = false,
                dismissedWhilePlaying = false,
                error = MusicError.NetworkFailure(userMessage = message),
            )
        }
    }

    private fun playAtIndex(
        queue: List<AudioTrack>,
        index: Int,
        startPositionMs: Long,
        overrideScriptId: String?,
        resetSleepTimerIfManual: Boolean,
        forceOnline: Boolean = false,
    ) {
        if (index !in queue.indices) return
        val track = queue[index]
        if (resetSleepTimerIfManual && _state.value.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) {
            cancelSleepTimer()
        }

        val preferredQuality = preferences.getPreferredQuality()

        data class TrackJobs(
            val oldResolve: Job?,
            val newResolve: Job,
            val oldLyrics: Job?,
            val newLyrics: Job,
        )

        val jobs = jobLock.withLock {
            val gen = ++resolveGeneration
            val prevResolve = resolveJob
            val prevLyrics = lyricsJob

            _state.update {
                it.copy(
                    queue = queue,
                    currentIndex = index,
                    isResolving = true,
                    isBuffering = false,
                    positionMs = startPositionMs,
                    durationMs = track.durationMs.coerceAtLeast(0L),
                    dismissedWhilePlaying = false, // Playing a new track restores MiniPlayer
                    error = null,
                    statusNotice = null,
                    offlineMissingTrack = null,
                    activeOverrideScriptId = overrideScriptId,
                    lyrics = null,
                    isLyricsLoading = true,
                )
            }

            val createdLyrics = scope.launch(start = CoroutineStart.LAZY) {
                val doc = try {
                    lyricsRepository.loadLyrics(track)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (currentGeneration() == gen) {
                    _state.update { it.copy(lyrics = doc, isLyricsLoading = false) }
                }
            }

            val createdResolve = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    // 1. Offline-first check (bypasses online cache and LX script resolution)
                    if (!forceOnline) {
                        val offlineItem = offlineManager.findItemForTrack(track.key)
                        if (offlineItem != null && offlineItem.state == DownloadState.COMPLETED) {
                            val payload = offlineManager.decodePayload(offlineItem.localRef)
                            val intactFile = offlineManager.findCompletedLocalFile(track.key)
                            if (intactFile != null && payload != null && offlineManager.isLocalFileIntact(offlineItem)) {
                                if (currentGeneration() != gen) return@launch
                                if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                                    _state.update { it.copy(isResolving = false, isPlaying = false) }
                                    return@launch
                                }
                                backend.playMedia(
                                    track = track,
                                    uri = intactFile.second,
                                    headers = emptyMap(),
                                    customCacheKey = null,
                                    isOfflineLocalFile = true,
                                    startPositionMs = startPositionMs,
                                )
                                if (currentGeneration() != gen) return@launch
                                _state.update {
                                    it.copy(
                                        isResolving = false,
                                        isPlaying = true,
                                        isOfflinePlayback = true,
                                        activeQuality = payload.quality,
                                        lastCacheKey = null,
                                        error = null,
                                        offlineMissingTrack = null,
                                    )
                                }
                                ensureProgressPoller()
                                return@launch
                            } else {
                                // Completed in local DB but file missing or corrupted -> offline recovery prompt
                                if (currentGeneration() != gen) return@launch
                                backend.setPlayWhenReady(false)
                                _state.update {
                                    it.copy(
                                        isResolving = false,
                                        isPlaying = false,
                                        isOfflinePlayback = false,
                                        offlineMissingTrack = track,
                                        error = MusicError.OfflineFileMissing(),
                                    )
                                }
                                return@launch
                            }
                        }
                    }

                    // 2. Online resolution via LxScriptProvider (strictly same-source, no cross-source substitution)
                    val stream = sourceProvider.resolveStream(
                        track = track,
                        preferredQuality = preferredQuality,
                        overrideScriptId = overrideScriptId,
                    )
                    if (currentGeneration() != gen) return@launch
                    if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                        _state.update { it.copy(isResolving = false, isPlaying = false) }
                        return@launch
                    }
                    val cacheKey = track.key.stableCacheKey(stream.quality)
                    backend.playMedia(
                        track = track,
                        uri = stream.url,
                        headers = stream.headers,
                        customCacheKey = cacheKey,
                        isOfflineLocalFile = false,
                        startPositionMs = startPositionMs,
                    )
                    if (currentGeneration() != gen) return@launch
                    _state.update {
                        it.copy(
                            isResolving = false,
                            isPlaying = true,
                            isOfflinePlayback = false,
                            activeQuality = stream.quality,
                            lastCacheKey = cacheKey,
                            error = null,
                        )
                    }
                    ensureProgressPoller()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MusicDomainException) {
                    if (currentGeneration() == gen) {
                        _state.update {
                            it.copy(
                                isResolving = false,
                                isPlaying = false,
                                error = e.error,
                            )
                        }
                    }
                } catch (_: Throwable) {
                    if (currentGeneration() == gen) {
                        _state.update {
                            it.copy(
                                isResolving = false,
                                isPlaying = false,
                                error = MusicError.Unexpected("音源解析失败"),
                            )
                        }
                    }
                }
            }

            resolveJob = createdResolve
            lyricsJob = createdLyrics
            TrackJobs(prevResolve, createdResolve, prevLyrics, createdLyrics)
        }

        jobs.oldResolve?.cancel()
        jobs.oldLyrics?.cancel()
        jobs.newLyrics.start()
        jobs.newResolve.start()
    }

    private fun ensureProgressPoller() {
        val pair: Pair<Job?, Job>? = jobLock.withLock {
            val current = progressJob
            if (current?.isActive == true) {
                null
            } else {
                val created = scope.launch(start = CoroutineStart.LAZY) {
                    while (isActive && _state.value.isPlaying) {
                        val pos = backend.currentPositionMs()
                        val dur = backend.currentDurationMs()
                        if (pos > 0L || dur > 0L) {
                            _state.update { cur ->
                                cur.copy(
                                    positionMs = if (pos > 0L) pos else cur.positionMs,
                                    durationMs = if (dur > 0L) dur else cur.durationMs,
                                )
                            }
                        }
                        delay(pollIntervalMs)
                    }
                }
                progressJob = created
                current to created
            }
        }
        if (pair != null) {
            pair.first?.cancel()
            pair.second.start()
        }
    }
}
