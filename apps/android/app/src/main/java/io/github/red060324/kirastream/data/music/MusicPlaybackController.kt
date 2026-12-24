package io.github.red060324.kirastream.data.music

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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream

data class MusicPlaybackUiState(
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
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

class MusicPlaybackController(
    private val sourceProvider: LxScriptProvider,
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
) {
    private val _state = MutableStateFlow(
        MusicPlaybackUiState(
            activeQuality = preferences.getPreferredQuality(),
            playMode = preferences.getPlayMode(),
        ),
    )
    val state: StateFlow<MusicPlaybackUiState> = _state.asStateFlow()

    private val sources = MusicSourceSession(sourceProvider, streamCache)
    private var generation = 0L
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var progressJob: Job? = null
    @Volatile private var preloadJob: Job? = null
    private var candidate: Int? = null
    private var hasNetwork = false
    private var wantsPlayback = false
    private var prepared = false
    private var refreshing = false
    private var selection: MusicSelection? = null
    internal var expires: Long? = null
        private set
    @Volatile private var pendingPreference: AudioQuality? = null
    private var lastSave = 0L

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
            sourceProvider.observeScripts().drop(1).collect {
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
            preloadJob != null) return
        val idx = QueueNavigationPolicy.nextIndex(cur.queue.size, cur.currentIndex, cur.playMode, false)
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
        if (samePending(effectiveQueue, idx)) return
        playAtIndex(effectiveQueue, idx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
    }

    fun playQueue(queue: List<AudioTrack>, startIndex: Int = 0) {
        if (queue.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, queue.lastIndex)
        if (samePending(queue, safeIdx)) return
        playAtIndex(queue, safeIdx, startPositionMs = 0L, overrideScriptId = null, resetSleepTimerIfManual = true)
    }

    private fun samePending(queue: List<AudioTrack>, index: Int): Boolean {
        val cur = state.value
        return cur.isResolving && !prepared && cur.queue == queue && cur.currentIndex == index &&
            pendingPreference == preferences.getPreferredQuality() && !refreshing
    }

    fun togglePlayPause() {
        if (state.value.run { isPlaying || isResolving || isBuffering }) pause() else resume()
    }

    fun pause() {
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
        val nextIdx = candidate ?: QueueNavigationPolicy.nextIndex(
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
        wantsPlayback = false
        generation++
        resolveJob?.cancel()
        lyricsJob?.cancel()
        sleepTimerJob?.cancel()
        progressJob?.cancel()
        prepared = false
        selection = null
        backend.stopAndClear()
        (backend as? ServiceBackedMusicPlayerBackend)?.detach()
        _state.value = MusicPlaybackUiState(instance = generation, activeQuality = preferences.getPreferredQuality(),
            playMode = preferences.getPlayMode())
        resetPreload()
        queueStore?.save(state.value)
    }

    fun clearStatusNotice() {
        _state.update { it.copy(statusNotice = null) }
    }

    fun retryCurrentTrack() {
        val cur = _state.value
        if (cur.currentTrack == null) return
        playAtIndex(cur.queue, cur.currentIndex, cur.positionMs, cur.activeOverrideScriptId, resetSleepTimerIfManual = false, pinnedVersion = cur.scriptVersion, retry = cur.error != null, preferred = cur.activeQuality)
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
        if (!prepared || !wantsPlayback || cur.isResolving) return
        _state.update { it.copy(isResolving = true, statusNotice = null) }
        resetPreload()
        resolveJob = scope.launch {
            try {
                val target = sources.select(track, targetQuality, cur.activeOverrideScriptId, cur.scriptVersion)
                if (target.quality != targetQuality) throw MusicDomainException(MusicError.UnsupportedQuality(targetQuality))
                val stream = requireNotNull(sources.resolve(track, target, exact = true))
                if (!isActive || cur.instance != state.value.instance || mediaFocusCoordinator.isExclusiveForegroundActive.value) return@launch
                val position = backend.currentPositionMs()
                preferences.setPreferredQuality(stream.quality)
                generation++
                refreshing = false
                start(track, stream, target, position)
                _state.update { it.copy(statusNotice = "已切换至 ${stream.quality.shortBadge}") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive && cur.instance == state.value.instance) {
                    _state.update { it.copy(isResolving = false, statusNotice = "切换音质失败，保持当前音质") }
                    schedulePreload()
                }
            }
        }
    }

    /**
     * Explicit manual source switch (same platform, another installed script).
     * Scoped strictly to the current track; NEVER modifies global active script preference.
     */
    fun switchCurrentTrackScript(scriptId: String) {
        val cur = _state.value
        if (cur.currentTrack == null) return
        val prevPosition = if (prepared) backend.currentPositionMs() else cur.positionMs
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
                    _state.update { it.copy(statusNotice = "定时关闭已暂停播放") }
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
        val track = current.currentTrack ?: return null
        return {
            check(state.value.instance == current.instance)
            val fresh = sources.select(track, source.preferred, source.ref.id, source.ref.version)
            check(fresh.identity == source.identity)
            requireNotNull(sources.resolve(track, source, fillingHole = true))
        }
    }

    internal fun acceptsStart(instance: Long) = state.value.instance == instance &&
        wantsPlayback && !mediaFocusCoordinator.isExclusiveForegroundActive.value

    fun onBackendIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying && (!wantsPlayback || mediaFocusCoordinator.isExclusiveForegroundActive.value)) {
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
        if (isBuffering) ensureProgressPoller()
        if (ended) {
            onTrackEnded()
        }
    }

    fun onTrackEnded() {
        if (!wantsPlayback) return
        val cur = _state.value
        // SleepTimer END_OF_TRACK takes precedence even over PlayMode.REPEAT_ONE
        if (SleepTimerPolicy.shouldPauseOnTrackEnd(cur.sleepTimer)) {
            cancelSleepTimer()
            pause()
            _state.update { it.copy(statusNotice = "本曲已播完，定时关闭已暂停") }
            return
        }
        if (cur.playMode == PlayMode.REPEAT_ONE) {
            if (cur.isOfflinePlayback || cur.lastCacheKey != null) {
                backend.seekTo(0L)
                backend.setPlayWhenReady(true)
                _state.update { it.copy(positionMs = 0L, isPlaying = true) }
            } else {
                playAtIndex(cur.queue, cur.currentIndex, 0L, cur.activeOverrideScriptId, resetSleepTimerIfManual = false, pinnedVersion = cur.scriptVersion, retry = cur.error != null, preferred = cur.activeQuality)
            }
            return
        }
        skipNext(manual = false)
    }

    fun onBackendError(httpCode: Int? = null, versionChanged: Boolean = false) {
        val cur = state.value
        val expired = httpCode in setOf(401, 403, 410) && expires?.let { it <= now() } == true
        if (wantsPlayback && (expired || versionChanged) && !refreshing && !cur.isOfflinePlayback && cur.hasActiveTrack) {
            playAtIndex(cur.queue, cur.currentIndex, cur.positionMs, cur.activeOverrideScriptId,
                false, forceOnline = true, pinnedVersion = cur.scriptVersion, retry = true,
                preferred = cur.activeQuality, recovery = true)
            return
        }
        resolveJob?.cancel()
        selection?.let { sources.links.remove(it.identity) }
        fail(MusicError.NetworkFailure(httpCode, when {
            cur.isOfflinePlayback -> "本地音频播放失败"
            httpCode == 403 || httpCode == 401 -> "音频访问被拒绝，请检查音源权限"
            else -> "音频请求失败，请重试"
        }))
    }

    private fun fail(error: MusicError) {
        wantsPlayback = false
        prepared = false
        backend.stopAndClear()
        progressJob?.cancel()
        _state.update { it.copy(isPlaying = false, isBuffering = false, isResolving = false,
            dismissedWhilePlaying = false, error = error,
            offlineMissingTrack = if (error is MusicError.OfflineFileMissing) it.currentTrack else null) }
        resetPreload()
        queueStore?.save(state.value)
    }

    private fun playAtIndex(
        queue: List<AudioTrack>,
        index: Int,
        startPositionMs: Long,
        overrideScriptId: String?,
        resetSleepTimerIfManual: Boolean,
        forceOnline: Boolean = false,
        pinnedVersion: String? = null,
        retry: Boolean = false,
        preferred: AudioQuality = preferences.getPreferredQuality(),
        recovery: Boolean = false,
    ) {
        val track = queue.getOrNull(index) ?: return
        val gen = ++generation
        resolveJob?.cancel()
        lyricsJob?.cancel()
        progressJob?.cancel()
        prepared = false
        wantsPlayback = true
        refreshing = recovery
        pendingPreference = if (!retry && overrideScriptId == null) preferred else null
        selection = null
        expires = null
        backend.stopAndClear()
        _state.update { it.copy(
            instance = gen, queue = queue, currentIndex = index, isPlaying = false,
            isResolving = true, isBuffering = false, bufferedPositionMs = 0,
            positionMs = startPositionMs, durationMs = track.durationMs.coerceAtLeast(0),
            activeQuality = preferred, activeOverrideScriptId = overrideScriptId, scriptVersion = pinnedVersion,
            isOfflinePlayback = false, lastCacheKey = null, dismissedWhilePlaying = false,
            lyrics = null, isLyricsLoading = true, error = null, statusNotice = null, offlineMissingTrack = null,
        ) }
        if (resetSleepTimerIfManual && state.value.sleepTimer.preset == SleepTimerPreset.END_OF_TRACK) cancelSleepTimer()
        resetPreload()
        queueStore?.save(state.value)
        lyricsJob = scope.launch {
            val doc = try {
                withContext(Dispatchers.IO) { lyricsRepository.loadLyrics(track) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (isActive && state.value.currentTrack?.key == track.key) {
                _state.update { it.copy(lyrics = doc, isLyricsLoading = false) }
            }
        }

        resolveJob = scope.launch {
            try {
                val local = if (forceOnline) null else withContext(Dispatchers.IO) {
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
                val source = if (local != null) null else {
                    sources.select(track, preferred, overrideScriptId, pinnedVersion) { ref ->
                        if (isActive && gen == generation) {
                            _state.update { it.copy(activeOverrideScriptId = ref.id, scriptVersion = ref.version) }
                            queueStore?.save(state.value)
                        }
                    }
                }
                if (!isActive || gen != generation) return@launch
                val stream = local ?: requireNotNull(sources.resolve(track, requireNotNull(source), retry))
                if (!isActive || gen != generation) return@launch
                if (mediaFocusCoordinator.isExclusiveForegroundActive.value) {
                    pause()
                    return@launch
                }
                start(track, stream, source, startPositionMs)
            } catch (e: CancellationException) {
                if (isActive && gen == generation) fail(MusicError.ScriptTimeout())
                throw e
            } catch (e: Exception) {
                if (isActive && gen == generation) fail(safeError((e as? MusicDomainException)?.error))
            }
        }
    }

    private fun safeError(error: MusicError?): MusicError = when (error) {
        is MusicError.ScriptTimeout -> MusicError.ScriptTimeout(when {
            "排队" in error.userMessage -> "音源解析排队超时"
            "初始化" in error.userMessage -> "音源初始化超时"
            else -> "音源解析超时"
        })
        is MusicError.NoActiveScript -> MusicError.NoActiveScript("音源不可用，请重新选择音源")
        is MusicError.OfflineFileMissing -> MusicError.OfflineFileMissing()
        is MusicError.ScriptCircuitOpen -> MusicError.ScriptCircuitOpen()
        is MusicError.UnsupportedPlatform -> MusicError.UnsupportedPlatform(error.sourceCode)
        is MusicError.UnsupportedQuality -> MusicError.UnsupportedQuality(error.quality)
        is MusicError.SecurityViolation -> MusicError.SecurityViolation()
        else -> MusicError.Unexpected("音源解析失败，请重试")
    }

    private fun start(track: AudioTrack, stream: ResolvedAudioStream, source: MusicSelection?, position: Long) {
        selection = source
        expires = stream.expiresAtEpochMs
        prepared = true
        _state.update { it.copy(
            instance = generation, isResolving = false, isPlaying = false, isBuffering = true,
            positionMs = position, bufferedPositionMs = position, isOfflinePlayback = source == null,
            activeQuality = stream.quality, activeOverrideScriptId = source?.ref?.id,
            scriptVersion = source?.ref?.version, error = null,
            lastCacheKey = source?.let { track.key.stableCacheKey(stream.quality) },
        ) }
        backend.playMedia(track, stream.url, stream.headers, source?.identity, source == null, position)
        if (backend.isRunning()) {
            _state.update { it.copy(isBuffering = false) }
            onBackendIsPlayingChanged(true)
        }
        queueStore?.save(state.value)
        lastSave = android.os.SystemClock.elapsedRealtime()
        ensureProgressPoller()
    }

    private fun samplePosition() {
        if (!prepared || !backend.hasMedia()) return
        val pos = backend.currentPositionMs().coerceAtLeast(0)
        val dur = backend.currentDurationMs()
        val buffer = backend.bufferedPositionMs()
        _state.update { cur ->
            cur.copy(positionMs = pos, bufferedPositionMs = buffer.coerceAtLeast(pos),
                durationMs = dur.takeIf { it > 0 } ?: cur.durationMs)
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
}
