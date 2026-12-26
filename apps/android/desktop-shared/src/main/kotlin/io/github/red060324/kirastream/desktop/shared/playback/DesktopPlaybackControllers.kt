package io.github.red060324.kirastream.desktop.shared.playback

import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackMetadata
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.port.DesktopSnifferResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionState
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopWebViewSnifferPort
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.SsrfBlockedException
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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
) {
    val currentTrack: AudioTrack?
        get() = queue.getOrNull(currentIndex)

    val hasPrevious: Boolean
        get() = currentIndex > 0 && queue.isNotEmpty()

    val hasNext: Boolean
        get() = currentIndex >= 0 && currentIndex < queue.lastIndex
}

/**
 * Shared desktop music playback controller.
 * - Generation-guarded async stream resolution (out-of-order stale callbacks discarded).
 * - Offline completed tracks bypass proxy, stream cache, and JS sandbox directly via `Path.toUri().toASCIIString()`.
 * - Observes [MediaFocusCoordinator]: pauses immediately when exclusive foreground activates,
 *   rejects external play/next/previous while exclusive foreground is active, and never auto-resumes on exit.
 */
class DesktopMusicPlaybackController(
    private val audioPlayer: DesktopAudioPlayerPort,
    private val proxy: DesktopLocalMediaProxy,
    private val sourceProvider: AudioSourceProvider,
    private val offlineStore: OfflineDownloadStore,
    private val offlineMusicDir: java.nio.file.Path,
    private val focusCoordinator: MediaFocusCoordinator,
    private val mediaSession: DesktopSystemMediaSessionPort?,
    private val scope: CoroutineScope,
    private val preferredQualityProvider: () -> AudioQuality = { AudioQuality.Q320K },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val generation = AtomicLong(0L)
    private var resolveJob: Job? = null

    private val _uiState = MutableStateFlow(DesktopMusicQueueState())
    val uiState: StateFlow<DesktopMusicQueueState> = _uiState.asStateFlow()

    init {
        scope.launch {
            audioPlayer.state.collectLatest { snap ->
                _uiState.update { cur ->
                    cur.copy(
                        player = snap,
                        errorMessage = snap.errorMessage ?: cur.errorMessage,
                    )
                }
                if (!focusCoordinator.isExclusiveForegroundActive.value && _uiState.value.currentTrack != null) {
                    mediaSession?.updatePlaybackState(
                        state = snap.state.toMediaSessionState(),
                        positionMs = snap.positionMs,
                        durationMs = snap.durationMs,
                        rate = 1f,
                    )
                }
            }
        }
        scope.launch {
            focusCoordinator.isExclusiveForegroundActive.collectLatest { exclusive ->
                if (exclusive) {
                    val st = audioPlayer.state.value.state
                    if (st == DesktopPlaybackState.PLAYING || st == DesktopPlaybackState.LOADING) {
                        resolveJob?.cancel()
                        audioPlayer.pause()
                    }
                }
            }
        }
    }

    fun playFromQueue(tracks: List<AudioTrack>, startIndex: Int) {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        if (tracks.isEmpty() || startIndex !in tracks.indices) return
        val gen = generation.incrementAndGet()
        resolveJob?.cancel()
        val track = tracks[startIndex]
        _uiState.update {
            it.copy(
                queue = tracks,
                currentIndex = startIndex,
                isResolving = true,
                isPlayingOfflineFile = false,
                errorMessage = null,
            )
        }
        mediaSession?.updateMetadata(
            DesktopPlaybackMetadata(
                title = track.title,
                subtitle = track.displaySubtitle,
                album = track.album,
                artworkUrl = track.coverUrl,
                durationMs = track.durationMs,
            ),
        )
        resolveJob = scope.launch {
            try {
                // 1. Check completed local offline file first -> physical bypass of proxy, stream cache & JS sandbox
                when (val offlineState = resolveOfflineFileState(track)) {
                    is OfflineMusicFileState.Ready -> {
                        if (gen != generation.get() || focusCoordinator.isExclusiveForegroundActive.value) return@launch
                        _uiState.update {
                            it.copy(
                                isResolving = false,
                                isPlayingOfflineFile = true,
                                currentQuality = offlineState.quality,
                                offlineCorruptedItemId = null,
                                statusNotice = null,
                                errorMessage = null,
                            )
                        }
                        audioPlayer.load(offlineState.fileUri, autoPlay = true)
                        return@launch
                    }
                    is OfflineMusicFileState.MissingOrCorrupted -> {
                        if (gen != generation.get()) return@launch
                        // Dedicated offline recovery prompt — NEVER silently fall back to online streaming
                        _uiState.update {
                            it.copy(
                                isResolving = false,
                                isPlayingOfflineFile = false,
                                offlineCorruptedItemId = offlineState.itemId,
                                errorMessage = offlineState.reason,
                            )
                        }
                        return@launch
                    }
                    OfflineMusicFileState.NotOffline -> Unit
                }

                // 2. Online resolution strictly on track's own platform via LxScriptProvider
                val preferredQuality = preferredQualityProvider()
                val resolved: ResolvedAudioStream = sourceProvider.resolveStream(
                    track = track,
                    preferredQuality = preferredQuality,
                )
                if (gen != generation.get() || focusCoordinator.isExclusiveForegroundActive.value) return@launch

                val proxyUrl = proxy.registerRemoteStream(
                    domainId = MusicDomainId,
                    url = resolved.url,
                    headers = resolved.headers,
                    cacheKey = track.key.stableCacheKey(resolved.quality),
                    hintExtension = resolved.quality.preferredExtension,
                )
                if (gen != generation.get() || focusCoordinator.isExclusiveForegroundActive.value) return@launch
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        isPlayingOfflineFile = false,
                        currentQuality = resolved.quality,
                        offlineCorruptedItemId = null,
                        statusNotice = null,
                        errorMessage = null,
                    )
                }
                audioPlayer.load(proxyUrl, autoPlay = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation.get()) return@launch
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        errorMessage = sanitizePlaybackError(e),
                    )
                }
            }
        }
    }

    fun switchQuality(quality: AudioQuality) {
        val cur = _uiState.value
        val track = cur.currentTrack ?: return
        if (cur.isPlayingOfflineFile) {
            _uiState.update { it.copy(statusNotice = "当前正在播放离线文件，仅支持只读查看音质（不断播）") }
            return
        }
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        val gen = generation.get()
        scope.launch {
            runCatching {
                val resolved = sourceProvider.resolveStream(track = track, preferredQuality = quality)
                if (gen != generation.get() || focusCoordinator.isExclusiveForegroundActive.value) return@launch
                val proxyUrl = proxy.registerRemoteStream(
                    domainId = MusicDomainId,
                    url = resolved.url,
                    headers = resolved.headers,
                    cacheKey = track.key.stableCacheKey(resolved.quality),
                    hintExtension = resolved.quality.preferredExtension,
                )
                val resumePos = audioPlayer.state.value.positionMs
                _uiState.update { it.copy(currentQuality = resolved.quality, statusNotice = "已切换音质：${resolved.quality.code}", errorMessage = null) }
                audioPlayer.load(proxyUrl, autoPlay = true)
                if (resumePos > 0L) audioPlayer.seekTo(resumePos)
            }.onFailure { err ->
                if (gen != generation.get()) return@launch
                // Keep currently playing audio uninterrupted on quality switch failure!
                _uiState.update {
                    it.copy(statusNotice = "切音质失败（保持原音频继续播放）：${sanitizePlaybackError(err)}")
                }
            }
        }
    }

    fun clearSession() {
        generation.incrementAndGet()
        resolveJob?.cancel()
        audioPlayer.stop()
        mediaSession?.clear(flushTimeoutMs = 50L)
        _uiState.value = DesktopMusicQueueState()
    }

    fun togglePlayPause() {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        when (audioPlayer.state.value.state) {
            DesktopPlaybackState.PLAYING -> audioPlayer.pause()
            DesktopPlaybackState.PAUSED, DesktopPlaybackState.READY -> audioPlayer.play()
            else -> {
                val cur = _uiState.value
                if (cur.currentTrack != null) {
                    playFromQueue(cur.queue, cur.currentIndex)
                }
            }
        }
    }

    fun play() {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        if (audioPlayer.state.value.state == DesktopPlaybackState.PAUSED ||
            audioPlayer.state.value.state == DesktopPlaybackState.READY
        ) {
            audioPlayer.play()
        }
    }

    fun pause() {
        audioPlayer.pause()
    }

    fun next() {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        val cur = _uiState.value
        if (cur.hasNext) {
            playFromQueue(cur.queue, cur.currentIndex + 1)
        }
    }

    fun previous() {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        val cur = _uiState.value
        if (cur.hasPrevious) {
            playFromQueue(cur.queue, cur.currentIndex - 1)
        }
    }

    fun seekTo(positionMs: Long) {
        if (focusCoordinator.isExclusiveForegroundActive.value) return
        audioPlayer.seekTo(positionMs)
    }

    fun setVolume(volume: Float) {
        audioPlayer.setVolume(volume)
    }

    fun stop() {
        generation.incrementAndGet()
        resolveJob?.cancel()
        audioPlayer.stop()
        _uiState.update { it.copy(isResolving = false, errorMessage = null) }
    }

    private sealed interface OfflineMusicFileState {
        data object NotOffline : OfflineMusicFileState
        data class Ready(val fileUri: String, val quality: AudioQuality) : OfflineMusicFileState
        data class MissingOrCorrupted(val itemId: String, val reason: String) : OfflineMusicFileState
    }

    private suspend fun resolveOfflineFileState(track: AudioTrack): OfflineMusicFileState {
        val item = offlineStore.findByItemKey(
            domainId = MusicDomainId,
            groupId = track.key.sourceCode,
            itemKey = track.key.serialized,
        ) ?: return OfflineMusicFileState.NotOffline
        if (item.state != DownloadState.COMPLETED) return OfflineMusicFileState.NotOffline
        if (item.localRef.isBlank()) {
            return OfflineMusicFileState.MissingOrCorrupted(item.id, "离线音频记录损坏，请删除后重新下载")
        }
        val payload = runCatching { json.decodeFromString<MusicOfflinePayload>(item.localRef) }.getOrNull()
            ?: return OfflineMusicFileState.MissingOrCorrupted(item.id, "离线音频元数据损坏，请删除后重新下载")
        val file = runCatching {
            val raw = Paths.get(payload.localFilePath)
            (if (raw.isAbsolute) raw else offlineMusicDir.resolve(raw)).toAbsolutePath().normalize()
        }.getOrNull() ?: return OfflineMusicFileState.MissingOrCorrupted(item.id, "离线文件路径无效，请删除后重新下载")
        if (!Files.isRegularFile(file) || Files.size(file) <= 0L) {
            return OfflineMusicFileState.MissingOrCorrupted(item.id, "离线音频文件已丢失或损坏，请删除记录或重新下载")
        }
        return OfflineMusicFileState.Ready(file.toUri().toASCIIString(), payload.quality)
    }

    private fun sanitizePlaybackError(e: Throwable): String {
        val msg = e.message?.trim().orEmpty()
        return when {
            msg.isBlank() -> "音频播放失败，请检查音源配置后重试"
            e is SsrfBlockedException -> msg
            msg.contains("未安装") || msg.contains("No active") -> "未安装或未激活音源脚本，请先前往音乐页导入音源"
            msg.contains("不支持") || msg.contains("unsupported", ignoreCase = true) -> "当前音源脚本不支持该平台，请切换其他已装脚本"
            msg.contains("403") || msg.contains("timeout", ignoreCase = true) || msg.contains("超时") ->
                "在线解析失败（${proxy.redactForLog(msg)}），请重试或切换音源"
            else -> proxy.redactForLog(msg)
        }
    }
}

data class DesktopAnimePlaybackState(
    val isActive: Boolean = false,
    val title: String = "",
    val episodeLabel: String = "",
    val isResolving: Boolean = false,
    val isFullscreen: Boolean = false,
    val danmakuEnabled: Boolean = true,
    val danmakuStatusMessage: String? = null,
    val runtimeMissingDownloadUrl: String? = null,
    val canRetry: Boolean = false,
    val errorMessage: String? = null,
    val player: DesktopPlayerSnapshot = DesktopPlayerSnapshot(),
)

/**
 * Shared desktop anime playback controller.
 * - Claims exclusive foreground focus on [MediaFocusCoordinator] while active (automatically pausing music).
 * - Supports 5 playback rates aligned with Android (`0.75x / 1.0x / 1.25x / 1.5x / 2.0x`).
 * - Handles direct legal `http(s)://` URLs, local video files, non-WebView [KazumiRule], and
 *   optional [DesktopWebViewSnifferPort] community site sniffing (including POST/Blob local `.m3u8`
 *   registered through [DesktopLocalMediaProxy] for derived segment rewriting + same-origin cookies).
 */
class DesktopAnimePlaybackController(
    private val videoPlayer: DesktopVideoPlayerPort,
    private val proxy: DesktopLocalMediaProxy,
    private val ruleEngine: KazumiRuleEngine,
    private val webViewSniffer: DesktopWebViewSnifferPort?,
    private val focusCoordinator: MediaFocusCoordinator,
    private val mediaSession: DesktopSystemMediaSessionPort?,
    private val scope: CoroutineScope,
    private val cookieStore: DesktopCookieStore? = null,
) {
    private data class LastRuleRequest(
        val title: String,
        val episodeLabel: String,
        val rule: KazumiRule,
        val episodePageUrl: String,
    )

    private val generation = AtomicLong(0L)
    private var resolveJob: Job? = null
    private var lastRuleRequest: LastRuleRequest? = null
    private val activeCloseables = CopyOnWriteArrayList<AutoCloseable>()

    private val _uiState = MutableStateFlow(DesktopAnimePlaybackState())
    val uiState: StateFlow<DesktopAnimePlaybackState> = _uiState.asStateFlow()

    val currentFrame: StateFlow<DesktopVideoFrame?> = videoPlayer.currentFrame

    init {
        scope.launch {
            videoPlayer.state.collectLatest { snap ->
                _uiState.update { cur ->
                    cur.copy(
                        player = snap,
                        errorMessage = snap.errorMessage ?: cur.errorMessage,
                    )
                }
                if (_uiState.value.isActive) {
                    mediaSession?.updatePlaybackState(
                        state = snap.state.toMediaSessionState(),
                        positionMs = snap.positionMs,
                        durationMs = snap.durationMs,
                        rate = snap.playbackRate,
                    )
                }
            }
        }
    }

    fun registerActiveCloseable(closeable: AutoCloseable) {
        activeCloseables += closeable
    }

    fun toggleDanmaku() {
        _uiState.update { it.copy(danmakuEnabled = !it.danmakuEnabled) }
    }

    fun reportDanmakuDegraded(reason: String) {
        _uiState.update { it.copy(danmakuStatusMessage = reason) }
    }

    fun playLocalFile(
        title: String,
        episodeLabel: String,
        filePath: Path,
    ) {
        val normalized = filePath.toAbsolutePath().normalize()
        if (!Files.isRegularFile(normalized)) {
            _uiState.update {
                it.copy(
                    isActive = true,
                    title = title,
                    episodeLabel = episodeLabel,
                    isResolving = false,
                    runtimeMissingDownloadUrl = null,
                    canRetry = false,
                    errorMessage = "本地视频文件不存在或无法读取：${normalized.fileName}",
                )
            }
            return
        }
        lastRuleRequest = null
        generation.incrementAndGet()
        resolveJob?.cancel()
        closeActiveSessionCloseables()
        focusCoordinator.requestExclusiveForeground(ANIME_FOCUS_OWNER_ID)
        _uiState.update {
            it.copy(
                isActive = true,
                title = title,
                episodeLabel = episodeLabel,
                isResolving = false,
                runtimeMissingDownloadUrl = null,
                canRetry = false,
                errorMessage = null,
            )
        }
        mediaSession?.updateMetadata(DesktopPlaybackMetadata(title = title, subtitle = episodeLabel))
        videoPlayer.load(normalized.toUri().toASCIIString(), autoPlay = true)
    }

    fun retryLastPlayback() {
        val req = lastRuleRequest ?: return
        playWithRule(req.title, req.episodeLabel, req.rule, req.episodePageUrl)
    }

    fun playDirectUrl(
        title: String,
        episodeLabel: String,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
    ) {
        val trimmed = rawUrl.trim()
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            _uiState.update {
                it.copy(
                    isActive = true,
                    title = title,
                    episodeLabel = episodeLabel,
                    isResolving = false,
                    errorMessage = "请输入合法的 http:// 或 https:// 媒体直链地址",
                )
            }
            return
        }
        val gen = generation.incrementAndGet()
        resolveJob?.cancel()
        focusCoordinator.requestExclusiveForeground(ANIME_FOCUS_OWNER_ID)
        _uiState.update {
            it.copy(
                isActive = true,
                title = title,
                episodeLabel = episodeLabel,
                isResolving = true,
                errorMessage = null,
            )
        }
        mediaSession?.updateMetadata(
            DesktopPlaybackMetadata(
                title = title,
                subtitle = episodeLabel,
            ),
        )
        resolveJob = scope.launch {
            try {
                val proxyUrl = proxy.registerRemoteStream(
                    domainId = AnimeDomainId,
                    url = trimmed,
                    headers = headers,
                    cacheKey = "anime:direct:${trimmed.hashCode()}",
                )
                if (gen != generation.get()) return@launch
                _uiState.update { it.copy(isResolving = false, errorMessage = null) }
                videoPlayer.load(proxyUrl, autoPlay = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SsrfBlockedException) {
                if (gen != generation.get()) return@launch
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        errorMessage = "直链地址受安全策略限制：${e.message}",
                    )
                }
            } catch (e: Throwable) {
                if (gen != generation.get()) return@launch
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        errorMessage = proxy.redactForLog(e.message ?: "视频地址加载失败"),
                    )
                }
            }
        }
    }

    fun playWithRule(
        title: String,
        episodeLabel: String,
        rule: KazumiRule,
        episodePageUrl: String,
    ) {
        val gen = generation.incrementAndGet()
        lastRuleRequest = LastRuleRequest(title, episodeLabel, rule, episodePageUrl)
        resolveJob?.cancel()
        closeActiveSessionCloseables()
        focusCoordinator.requestExclusiveForeground(ANIME_FOCUS_OWNER_ID)
        _uiState.update {
            it.copy(
                isActive = true,
                title = title,
                episodeLabel = episodeLabel,
                isResolving = true,
                runtimeMissingDownloadUrl = null,
                canRetry = false,
                errorMessage = null,
            )
        }
        mediaSession?.updateMetadata(
            DesktopPlaybackMetadata(
                title = title,
                subtitle = episodeLabel,
            ),
        )
        resolveJob = scope.launch {
            try {
                if (rule.useWebview) {
                    val sniffer = webViewSniffer
                    if (sniffer == null) {
                        if (gen != generation.get()) return@launch
                        _uiState.update {
                            it.copy(
                                isResolving = false,
                                canRetry = false,
                                errorMessage = "当前规则需要浏览器嗅探（useWebview=true），桌面端首期未启用该能力，请改用非 WebView 规则或输入合法直链",
                            )
                        }
                        return@launch
                    }
                    val reqHeaders = buildMap {
                        val ref = rule.referer.ifBlank { rule.baseURL }
                        if (ref.isNotBlank()) put("Referer", ref)
                        val ua = ruleEngine.resolveUserAgentFor(rule, episodePageUrl)
                        if (ua.isNotBlank()) put("User-Agent", ua)
                    }
                    val sniffed = sniffer.sniff(
                        pageUrl = episodePageUrl,
                        headers = reqHeaders,
                        adBlockerEnabled = true,
                        useLegacyParser = rule.useLegacyParser,
                    )
                    when (sniffed) {
                        is DesktopSnifferResult.Candidate -> {
                            val found = sniffed.result as? io.github.red060324.kirastream.data.rule.CandidateResult.Found
                            if (found == null) {
                                if (gen != generation.get()) return@launch
                                _uiState.update {
                                    it.copy(
                                        isResolving = false,
                                        canRetry = true,
                                        errorMessage = sniffed.result.message,
                                    )
                                }
                                return@launch
                            }
                            if (gen != generation.get()) return@launch
                            val cookieTarget = if (found.media.streamUrl.startsWith("http://", ignoreCase = true) ||
                                found.media.streamUrl.startsWith("https://", ignoreCase = true)
                            ) {
                                found.media.streamUrl
                            } else {
                                episodePageUrl
                            }
                            cookieStore?.saveCookieHeader(cookieTarget, found.media.cookie)
                            val sniffHeaders = buildMap {
                                if (found.media.referer.isNotBlank()) put("Referer", found.media.referer)
                                if (found.media.userAgent.isNotBlank()) put("User-Agent", found.media.userAgent)
                                val cookie = found.media.cookie?.takeIf { it.isNotBlank() }
                                    ?: cookieStore?.loadCookieHeader(cookieTarget)
                                if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                            }
                            val proxyUrl = if (found.media.streamUrl.startsWith("file://", ignoreCase = true)) {
                                val localPath = Paths.get(URI(found.media.streamUrl))
                                proxy.registerLocalFile(
                                    domainId = AnimeDomainId,
                                    filePath = localPath,
                                    headers = sniffHeaders,
                                    hintExtension = if (found.media.isHls) "m3u8" else null,
                                )
                            } else {
                                proxy.registerRemoteStream(
                                    domainId = AnimeDomainId,
                                    url = found.media.streamUrl,
                                    headers = sniffHeaders,
                                    hintExtension = if (found.media.isHls) "m3u8" else null,
                                )
                            }
                            _uiState.update {
                                it.copy(
                                    isResolving = false,
                                    runtimeMissingDownloadUrl = null,
                                    canRetry = false,
                                    errorMessage = null,
                                )
                            }
                            videoPlayer.load(proxyUrl, autoPlay = true)
                        }
                        is DesktopSnifferResult.RuntimeMissing -> {
                            if (gen != generation.get()) return@launch
                            _uiState.update {
                                it.copy(
                                    isResolving = false,
                                    runtimeMissingDownloadUrl = sniffed.downloadUrl,
                                    canRetry = true,
                                    errorMessage = sniffed.message,
                                )
                            }
                        }
                        is DesktopSnifferResult.HelperFailure -> {
                            if (gen != generation.get()) return@launch
                            _uiState.update {
                                it.copy(
                                    isResolving = false,
                                    runtimeMissingDownloadUrl = null,
                                    canRetry = true,
                                    errorMessage = sniffed.message,
                                )
                            }
                        }
                    }
                    return@launch
                }

                // Non-WebView rule: check direct media URL or fetch page & extract direct stream URL
                val lower = episodePageUrl.trim().lowercase()
                val isDirectMedia = lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".mkv") || lower.contains(".webm")
                val targetUrl = if (isDirectMedia) {
                    episodePageUrl.trim()
                } else {
                    val html = ruleEngine.fetchRawText(episodePageUrl.trim()).getOrElse { err ->
                        if (gen != generation.get()) return@launch
                        _uiState.update {
                            it.copy(
                                isResolving = false,
                                errorMessage = proxy.redactForLog(err.message ?: "规则解析播放地址失败"),
                            )
                        }
                        return@launch
                    }
                    extractDirectStreamFromText(html) ?: run {
                        if (gen != generation.get()) return@launch
                        _uiState.update {
                            it.copy(
                                isResolving = false,
                                errorMessage = "规则页面未提取到直接可播的音视频地址，请改用其他非 WebView 规则或输入合法直链",
                            )
                        }
                        return@launch
                    }
                }
                if (gen != generation.get()) return@launch
                val headers = buildMap {
                    val referer = rule.referer.ifBlank { rule.baseURL }
                    if (referer.isNotBlank()) put("Referer", referer)
                    val ua = ruleEngine.resolveUserAgentFor(rule, targetUrl)
                    if (ua.isNotBlank()) put("User-Agent", ua)
                }
                val proxyUrl = proxy.registerRemoteStream(
                    domainId = AnimeDomainId,
                    url = targetUrl,
                    headers = headers,
                    cacheKey = "anime:${rule.name}:${targetUrl.hashCode()}",
                )
                if (gen != generation.get()) return@launch
                _uiState.update { it.copy(isResolving = false, errorMessage = null) }
                videoPlayer.load(proxyUrl, autoPlay = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation.get()) return@launch
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        errorMessage = proxy.redactForLog(e.message ?: "番剧播放失败"),
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        when (videoPlayer.state.value.state) {
            DesktopPlaybackState.PLAYING -> videoPlayer.pause()
            DesktopPlaybackState.PAUSED, DesktopPlaybackState.READY -> videoPlayer.play()
            else -> Unit
        }
    }

    fun play() {
        videoPlayer.play()
    }

    fun pause() {
        videoPlayer.pause()
    }

    fun seekTo(positionMs: Long) {
        videoPlayer.seekTo(positionMs)
    }

    fun setVolume(volume: Float) {
        videoPlayer.setVolume(volume)
    }

    fun setPlaybackRate(rate: Float) {
        val valid = SUPPORTED_PLAYBACK_RATES.minByOrNull { kotlin.math.abs(it - rate) } ?: 1.0f
        videoPlayer.setPlaybackRate(valid)
    }

    fun setFullscreen(fullscreen: Boolean) {
        _uiState.update { it.copy(isFullscreen = fullscreen) }
    }

    fun toggleFullscreen() {
        _uiState.update { it.copy(isFullscreen = !it.isFullscreen) }
    }

    /**
     * Exits anime playback back to detail view, releasing video playback and exclusive focus
     * without closing the application and without auto-resuming paused background music.
     */
    fun exitPlayback() {
        generation.incrementAndGet()
        resolveJob?.cancel()
        closeActiveSessionCloseables()
        videoPlayer.stop()
        focusCoordinator.release(ANIME_FOCUS_OWNER_ID)
        _uiState.value = DesktopAnimePlaybackState()
    }

    private fun closeActiveSessionCloseables() {
        val items = activeCloseables.toList()
        activeCloseables.clear()
        for (c in items) {
            runCatching { c.close() }
        }
    }

    companion object {
        const val ANIME_FOCUS_OWNER_ID: String = "desktop-anime-foreground"
        val SUPPORTED_PLAYBACK_RATES: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        private val DIRECT_MEDIA_URL_REGEX = Regex("""https?://[^\s"'<>]+?\.(?:m3u8|mp4|mkv|webm)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)

        internal fun extractDirectStreamFromText(rawText: String): String? =
            DIRECT_MEDIA_URL_REGEX.find(rawText)?.value
    }
}

/**
 * Central remote/menu command dispatcher enforcing exclusive anime foreground focus:
 * - When anime exclusive foreground is active: Play/Pause/Toggle/Seek route to anime player,
 *   and NextTrack/PreviousTrack NEVER resume background music.
 * - Otherwise: all commands route to music controller.
 */
class DesktopMediaCommandRouter(
    private val focusCoordinator: MediaFocusCoordinator,
    private val musicController: DesktopMusicPlaybackController,
    private val animeController: DesktopAnimePlaybackController,
) {
    fun dispatch(command: DesktopRemoteCommand) {
        if (focusCoordinator.isExclusiveForegroundActive.value) {
            when (command) {
                DesktopRemoteCommand.Play -> animeController.play()
                DesktopRemoteCommand.Pause -> animeController.pause()
                DesktopRemoteCommand.TogglePlayPause -> animeController.togglePlayPause()
                is DesktopRemoteCommand.SeekTo -> animeController.seekTo(command.positionMs)
                DesktopRemoteCommand.NextTrack,
                DesktopRemoteCommand.PreviousTrack,
                -> Unit // Strictly do NOT resume background music during exclusive anime playback
            }
            return
        }
        when (command) {
            DesktopRemoteCommand.Play -> musicController.play()
            DesktopRemoteCommand.Pause -> musicController.pause()
            DesktopRemoteCommand.TogglePlayPause -> musicController.togglePlayPause()
            DesktopRemoteCommand.NextTrack -> musicController.next()
            DesktopRemoteCommand.PreviousTrack -> musicController.previous()
            is DesktopRemoteCommand.SeekTo -> musicController.seekTo(command.positionMs)
        }
    }
}

private fun DesktopPlaybackState.toMediaSessionState(): DesktopSystemMediaSessionState = when (this) {
    DesktopPlaybackState.PLAYING -> DesktopSystemMediaSessionState.PLAYING
    DesktopPlaybackState.PAUSED, DesktopPlaybackState.READY -> DesktopSystemMediaSessionState.PAUSED
    else -> DesktopSystemMediaSessionState.STOPPED
}
