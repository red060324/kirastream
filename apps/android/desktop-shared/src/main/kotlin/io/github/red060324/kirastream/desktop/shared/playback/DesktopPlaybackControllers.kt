package io.github.red060324.kirastream.desktop.shared.playback

import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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

internal fun DesktopPlaybackState.toMediaSessionState(): DesktopSystemMediaSessionState = when (this) {
    DesktopPlaybackState.PLAYING -> DesktopSystemMediaSessionState.PLAYING
    DesktopPlaybackState.PAUSED, DesktopPlaybackState.READY -> DesktopSystemMediaSessionState.PAUSED
    else -> DesktopSystemMediaSessionState.STOPPED
}
