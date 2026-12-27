package io.github.red060324.kirastream.desktop.shared.playback

import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackMetadata
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionPort
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.ProxyUpstreamFailure
import io.github.red060324.kirastream.desktop.shared.storage.DesktopMusicQueueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopQueueSnapshot
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.QueueNavigationPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SleepTimerState
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.file.Path

/**
 * Serialize queue edits, native events and commits of asynchronous resolutions. Network, script and
 * disk operations happen outside the lock. The queue always owns the original catalog identity.
 */
class DesktopMusicPlaybackController(
    private val audioPlayer: DesktopAudioPlayerPort,
    private val proxy: DesktopLocalMediaProxy,
    sourceProvider: AudioSourceProvider,
    offlineStore: OfflineDownloadStore,
    offlineMusicDir: Path,
    private val focusCoordinator: MediaFocusCoordinator,
    private val mediaSession: DesktopSystemMediaSessionPort?,
    private val scope: CoroutineScope,
    private val preferredQualityProvider: () -> AudioQuality = { AudioQuality.Q320K },
    private val pipeline: AudioResolutionPipeline? = null,
    catalog: MusicCatalogService? = null,
    private val queueStore: DesktopMusicQueueStore? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val resolver = DesktopStreamResolver(sourceProvider, pipeline, catalog, proxy, offlineStore, offlineMusicDir)
    private val state = MutableStateFlow(DesktopMusicQueueState())
    val uiState = state.asStateFlow()
    private val current get() = state.value
    private val exclusive get() = focusCoordinator.isExclusiveForegroundActive.value
    private var generation = 0L
    private var resolveJob: Job? = null
    private var timerJob: Job? = null
    private var playing: DesktopSelection? = null
    private var playerGeneration = -1L
    private var refreshed = false
    private var recorded = false
    private var rejected = emptySet<Pair<String, String>>()
    private var lastCheckpoint = 0L

    init {
        if (queueStore != null) scope.launch {
            val saved = queueStore.restore() ?: return@launch
            synchronized(this@DesktopMusicPlaybackController) {
                if (generation != 0L || current.currentTrack != null) return@synchronized
                val track = saved.queue[saved.index]
                state.value = DesktopMusicQueueState(
                    queue = saved.queue,
                    currentIndex = saved.index,
                    playMode = saved.mode,
                    currentQuality = saved.quality,
                    player = DesktopPlayerSnapshot(DesktopPlaybackState.PAUSED, saved.position, track.durationMs),
                )
            }
        }
        scope.launch {
            audioPlayer.state.collect { snapshot -> onPlayerEvent(snapshot) }
        }
        scope.launch {
            focusCoordinator.isExclusiveForegroundActive.collect { active -> if (active) pause() }
        }
    }

    @Synchronized
    private fun onPlayerEvent(snap: DesktopPlayerSnapshot) {
        if (snap != audioPlayer.state.value) return
        if (current.currentTrack == null) {
            state.value = current.copy(player = snap)
            return
        }
        val selection = playing ?: return
        if (playerGeneration != snap.loadGeneration) return
        state.value = current.copy(player = snap, errorMessage = snap.errorMessage)
        if (!exclusive) mediaSession?.updatePlaybackState(
            snap.state.toMediaSessionState(), snap.positionMs, snap.durationMs, 1f,
        )
        when (snap.state) {
            DesktopPlaybackState.ERROR -> {
                playing = null
                playerGeneration = -1
                onFailure(selection)
            }
            DesktopPlaybackState.ENDED -> {
                playerGeneration = -1
                playing = null
                if (exclusive || SleepTimerPolicy.shouldPauseOnTrackEnd(current.sleepTimer)) {
                    state.value = current.copy(
                        sleepTimer = SleepTimerState(),
                        player = snap.copy(state = DesktopPlaybackState.PAUSED, positionMs = 0),
                    )
                    persist()
                } else if (current.playMode == PlayMode.REPEAT_ONE) {
                    cancelResolution()
                    start(selection, 0L)
                } else {
                    begin(current.advance(manual = false))
                }
            }
            DesktopPlaybackState.PLAYING -> {
                if (exclusive) return pause()
                val candidate = selection.candidate
                if (!recorded && candidate != null && !selection.offline) {
                    recorded = true
                    pipeline?.recordTrackBinding(selection.track.key, candidate.scriptId, candidate.scriptVersion)
                }
                if (snap.positionMs < lastCheckpoint || snap.positionMs - lastCheckpoint >= 5_000L) persist()
            }
            DesktopPlaybackState.PAUSED -> persist()
            else -> Unit
        }
    }

    private fun onFailure(selection: DesktopSelection) {
        val failure = if (selection.offline) null else proxy.consumeFailure(selection.mediaId)
        val candidate = selection.candidate
        val sourceError = failure != null && failure !is ProxyUpstreamFailure.SsrfBlocked
        val expired = failure is ProxyUpstreamFailure.HttpStatus && failure.code in setOf(401, 403, 410)
        val track = current.currentTrack ?: return
        val position = current.player.positionMs
        if (!exclusive && sourceError && candidate != null && pipeline != null) {
            if (expired && !refreshed) {
                refreshed = true
                resolve(position) {
                    try {
                        resolver.pinned(selection, selection.quality, exact = false)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        if (selection.manual || !pipeline.isAutoFallbackEnabled()) throw error
                        resolver.resolve(track, selection.quality, rejected + (selection.track.key.serialized to candidate.scriptId))
                    }
                }
                return
            }
            pipeline.reportStreamFailure(
                selection.track.key, candidate.scriptId, candidate.scriptVersion, failure == ProxyUpstreamFailure.NonAudio,
            )
            if (!selection.manual && pipeline.isAutoFallbackEnabled() && track.key.providerId == SourceProviderId.LX_SCRIPT) {
                rejected = rejected + (selection.track.key.serialized to candidate.scriptId)
                val failed = rejected
                resolve(position) { resolver.resolve(track, selection.quality, failed) }
                return
            }
        }
        state.value = current.copy(
            sourceError = sourceError,
            isResolving = false,
            errorMessage = if (sourceError) "音源暂时不可用，请换源或重试" else "音频播放失败，请重试",
        )
    }

    private fun cancelResolution() {
        generation++
        resolveJob?.cancel()
        resolveJob = null
    }

    private fun resolve(
        position: Long,
        keepStream: Boolean = false,
        action: suspend () -> DesktopSelection,
    ) {
        cancelResolution()
        val ticket = generation
        state.value = current.copy(isResolving = true, errorMessage = null, sourceError = false, statusNotice = null)
        resolveJob = scope.launch {
            val selected = try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                synchronized(this@DesktopMusicPlaybackController) {
                    if (isActive && ticket == generation) {
                        state.value = if (keepStream) {
                            current.copy(isResolving = false, statusNotice = "切换失败，保持原音频继续播放")
                        } else current.copy(
                            isResolving = false, sourceError = error !is DamagedDownload,
                            offlineCorruptedItemId = (error as? DamagedDownload)?.itemId,
                            errorMessage = message(error),
                        )
                    }
                }
                return@launch
            }
            synchronized(this@DesktopMusicPlaybackController) {
                if (!isActive || ticket != generation || exclusive) return@synchronized
                val offset = if (keepStream && playing != null) audioPlayer.state.value.positionMs else position
                start(selected, offset, autoPlay = !keepStream || current.player.state != DesktopPlaybackState.PAUSED)
            }
        }
    }

    private fun message(e: Exception): String = when {
        e is DamagedDownload -> "离线文件已丢失或损坏，请重新下载"
        e is MusicDomainException && e.error is MusicError.NoActiveScript -> "尚未配置音源，请前往音源配置"
        e is MusicDomainException && e.error is MusicError.UnsupportedPlatform -> "当前音源不支持该平台，请切换音源"
        else -> "未能解析音乐，请检查音源后重试"
    }

    private fun start(selected: DesktopSelection, position: Long, autoPlay: Boolean = true) {
        val original = current.currentTrack ?: return
        if (exclusive) return
        val fallback = selected.track.takeIf { it.key != original.key }
        val name = pipeline?.sourceDisplayName(selected.track.key.sourceCode) ?: selected.track.key.sourceCode
        playing = selected
        recorded = false
        audioPlayer.load(selected.url, autoPlay, position)
        val snap = audioPlayer.state.value
        playerGeneration = snap.loadGeneration
        state.value = current.copy(
            isResolving = false, isPlayingOfflineFile = selected.offline,
            currentQuality = selected.quality, player = snap, sourceError = false,
            errorMessage = snap.errorMessage, offlineCorruptedItemId = null,
            fallbackPlaybackTrack = fallback, activeScriptId = selected.candidate?.scriptId,
            sourceName = name, statusNotice = null,
        )
        mediaSession?.updateMetadata(
            DesktopPlaybackMetadata(original.title, original.displaySubtitle, original.album, original.coverUrl, original.durationMs),
        )
        persist()
    }

    private fun begin(next: DesktopMusicQueueState, position: Long = 0L, quality: AudioQuality = preferredQualityProvider()) {
        if (exclusive) return
        val track = next.currentTrack ?: return
        playing = null
        playerGeneration = -1
        rejected = emptySet()
        refreshed = false
        if (audioPlayer.state.value.state !in setOf(DesktopPlaybackState.IDLE, DesktopPlaybackState.ENDED)) audioPlayer.stop()
        state.value = next.copy(
            isPlayingOfflineFile = false, currentQuality = quality,
            activeScriptId = null, sourceName = null, fallbackPlaybackTrack = null, offlineCorruptedItemId = null,
            player = DesktopPlayerSnapshot(
                positionMs = position, durationMs = track.durationMs, volume = audioPlayer.state.value.volume,
            ),
        )
        resolve(position) { resolver.local(track) ?: resolver.resolve(track, quality, emptySet()) }
        persist()
    }

    @Synchronized
    fun playFromQueue(tracks: List<AudioTrack>, startIndex: Int) {
        if (startIndex !in tracks.indices || exclusive) return
        begin(current.copy(queue = tracks.toList(), currentIndex = startIndex, pendingPlayNextCount = 0))
    }

    @Synchronized
    fun insertAndPlay(track: AudioTrack) {
        if (exclusive) return
        if (current.currentTrack?.key == track.key) return play()
        if (current.currentTrack == null) return playFromQueue(listOf(track), 0)
        val next = current.insertNext(track).advance(manual = true)
        begin(next)
    }

    @Synchronized
    fun playNext(track: AudioTrack) {
        if (current.currentTrack == null) return playFromQueue(listOf(track), 0)
        state.value = current.insertNext(track)
        persist()
    }

    @Synchronized
    fun removeAt(index: Int) {
        if (index !in current.queue.indices) return
        val next = current.without(index)
        if (next.queue.isEmpty()) return clearSession()
        if (index == current.currentIndex) {
            if (next.currentTrack != null && !exclusive) return begin(next)
            // Removing the last item must not discard the remaining history or resume over video.
            stop()
            if (!exclusive) mediaSession?.clear(flushTimeoutMs = 50L)
            val target = next.currentIndex.takeIf { it >= 0 } ?: next.queue.lastIndex
            state.value = DesktopMusicQueueState(
                queue = next.queue, currentIndex = target, playMode = next.playMode,
                pendingPlayNextCount = next.pendingPlayNextCount,
                currentQuality = preferredQualityProvider(), sleepTimer = next.sleepTimer,
                player = DesktopPlayerSnapshot(
                    DesktopPlaybackState.PAUSED, durationMs = next.queue[target].durationMs,
                    volume = audioPlayer.state.value.volume,
                ),
            )
            persist()
            return
        }
        state.value = next
        persist()
    }

    @Synchronized
    fun jumpTo(index: Int) {
        if (index == current.currentIndex) play() else playFromQueue(current.queue, index)
    }

    @Synchronized
    fun next() {
        if (current.hasNext && !exclusive) begin(current.advance(manual = true))
    }

    @Synchronized
    fun previous() {
        if (!current.hasPrevious || exclusive) return
        jumpTo(QueueNavigationPolicy.previousIndex(current.queue.size, current.currentIndex, current.playMode))
    }

    @Synchronized
    fun setPlayMode(mode: PlayMode) {
        state.value = current.copy(playMode = mode)
        persist()
    }

    @Synchronized
    fun setSleepTimer(preset: SleepTimerPreset) {
        timerJob?.cancel()
        state.value = current.copy(sleepTimer = SleepTimerPolicy.start(preset, now()))
        if (preset.durationMs == null) return
        timerJob = scope.launch {
            while (isActive) {
                delay(1_000)
                synchronized(this@DesktopMusicPlaybackController) {
                    if (!isActive) return@launch
                    val (timer, expired) = SleepTimerPolicy.tick(current.sleepTimer, now())
                    state.value = current.copy(sleepTimer = timer)
                    if (expired) {
                        pause()
                        return@launch
                    }
                }
            }
        }
    }

    @Synchronized
    fun switchQuality(quality: AudioQuality) {
        if (exclusive) return
        val selected = playing ?: return
        if (selected.offline) {
            state.value = current.copy(statusNotice = "离线文件仅支持查看音质")
            return
        }
        resolve(current.player.positionMs, keepStream = true) { resolver.pinned(selected, quality, exact = true) }
    }

    suspend fun alternativeTracks(track: AudioTrack): List<AudioTrack> = resolver.alternatives(track)

    @Synchronized
    fun switchCurrentTrackScript(scriptId: String) {
        if (exclusive || current.isPlayingOfflineFile) return
        val original = current.currentTrack ?: return
        val quality = current.currentQuality
        resolve(current.player.positionMs, keepStream = playing != null) {
            resolver.resolve(original, quality, emptySet(), manualId = scriptId)
        }
    }

    @Synchronized
    fun switchCurrentTrackCandidate(track: AudioTrack) {
        if (current.currentTrack == null || exclusive) return
        val tracks = current.queue.toMutableList()
        tracks[current.currentIndex] = track
        begin(current.copy(queue = tracks))
    }

    @Synchronized
    fun togglePlayPause() {
        // A platform host can also load the audio port directly, without an application queue.
        val status = audioPlayer.state.value.state
        if (status == DesktopPlaybackState.PLAYING || status == DesktopPlaybackState.LOADING || current.isResolving) {
            pause()
        } else play()
    }

    @Synchronized
    fun play() {
        if (exclusive || current.isResolving) return
        if (current.currentTrack == null) {
            if (audioPlayer.state.value.state in setOf(DesktopPlaybackState.PAUSED, DesktopPlaybackState.READY)) audioPlayer.play()
            return
        }
        if (playing == null) begin(current, current.player.positionMs, current.currentQuality) else audioPlayer.play()
    }

    @Synchronized
    fun pause() {
        if (current.currentTrack == null) {
            if (audioPlayer.state.value.state != DesktopPlaybackState.IDLE) audioPlayer.pause()
            return
        }
        cancelResolution()
        if (playing != null) audioPlayer.pause()
        val snapshot = if (playing != null) audioPlayer.state.value else current.player
        state.value = current.copy(
            isResolving = false,
            player = snapshot.copy(state = DesktopPlaybackState.PAUSED),
        )
        persist()
    }

    @Synchronized
    fun seekTo(positionMs: Long) {
        if (exclusive) return
        val target = positionMs.coerceAtLeast(0L)
        if (current.currentTrack == null) {
            if (audioPlayer.state.value.state != DesktopPlaybackState.IDLE) audioPlayer.seekTo(target)
            return
        }
        if (playing != null) audioPlayer.seekTo(target)
        state.value = current.copy(player = current.player.copy(positionMs = target))
        persist()
    }

    fun setVolume(volume: Float) = audioPlayer.setVolume(volume)

    @Synchronized
    fun stop() {
        cancelResolution()
        playing = null
        audioPlayer.stop()
        state.value = current.copy(isResolving = false, errorMessage = null, player = audioPlayer.state.value)
    }

    @Synchronized
    fun clearSession() {
        stop()
        timerJob?.cancel()
        mediaSession?.clear(flushTimeoutMs = 50L)
        state.value = DesktopMusicQueueState()
        persist()
    }

    private fun persist() {
        val cur = current
        lastCheckpoint = cur.player.positionMs
        queueStore?.save(DesktopQueueSnapshot(cur.queue, cur.currentIndex, lastCheckpoint, cur.playMode, cur.currentQuality))
    }

    @Synchronized
    fun savePositionSnapshot() {
        if (playing != null) state.value = current.copy(player = audioPlayer.state.value)
        if (current.currentTrack != null) persist()
    }
}
