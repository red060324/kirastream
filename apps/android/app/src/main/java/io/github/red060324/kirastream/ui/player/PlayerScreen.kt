package io.github.red060324.kirastream.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.util.Rational
import androidx.annotation.OptIn
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.remote.CreateWatchPartyRequestDto
import io.github.red060324.kirastream.data.remote.DanmakuSocketClient
import io.github.red060324.kirastream.data.remote.WatchPartyClient
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.WebViewStreamSniffer
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuConstants
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuSourceOption
import io.github.red060324.kirastream.domain.model.ExternalDanmakuAnime
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.calendar.extractRoomCodeFromInput
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuHeatmapBar
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuOverlay
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuTrackScheduler
import io.github.red060324.kirastream.ui.player.danmaku.ScheduledDanmaku
import io.github.red060324.kirastream.ui.theme.KiraAmber
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val PLAYER_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private enum class PlayerPanelTab { EPISODES, DANMAKU, WATCH_PARTY }

private enum class PlaybackRetryMode(
    val refererMode: String,
    val forceHls: Boolean,
    val bypassCache: Boolean,
    val label: String,
) {
    DEFAULT("rule", false, false, "Kazumi默认"),
    WITH_PAGE_REFERER("page", false, false, "带播放页Referer"),
    NO_REFERER("none", false, false, "无Referer"),
    FORCE_HLS("none", true, false, "强制HLS"),
    BYPASS_CACHE("rule", false, true, "直连无缓存"),
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    payload: PlaybackLaunchPayload,
    adBlockerEnabled: Boolean = true,
    meteredPrefetchSaverEnabled: Boolean = true,
    defaultPlaybackSpeed: Float = 1.0f,
    autoPlayNext: Boolean = true,
    initialDanmakuEnabled: Boolean = true,
    danmakuOpacity: Float = 0.9f,
    initialSpoilerShield: Boolean = true,
    initialEnabledDanmakuSources: Set<String> = DanmakuSourceOption.entries.map { it.key }.toSet(),
    apiBaseUrl: String,
    profileId: String,
    danmakuRepository: DanmakuRepository,
    syncRepository: SyncRepository,
    libraryStore: LocalLibraryStore? = null,
    ruleEngine: KazumiRuleEngine? = null,
    onJoinAnotherRoom: (String) -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val myNickname = remember(profileId) {
        "番友_${profileId.takeLast(4).uppercase()}"
    }

    val roads = payload.roads
    val rule = payload.rule
    var selectedRoadIndex by remember(payload) {
        mutableIntStateOf(payload.initialRoadIndex.coerceIn(0, (roads.size - 1).coerceAtLeast(0)))
    }
    var selectedEpisodeIndex by remember(payload) {
        mutableIntStateOf(payload.initialEpisodeIndex.coerceAtLeast(0))
    }
    var resolveNonce by remember { mutableIntStateOf(0) }

    val activeRoad = roads.getOrNull(selectedRoadIndex)
    val activeEpisodeObj = activeRoad?.episodes?.getOrNull(selectedEpisodeIndex)
    val activeEpisodeId = if (payload.bgmId > 0L && activeEpisodeObj != null) {
        payload.bgmId * 100L + (selectedEpisodeIndex + 1L)
    } else {
        payload.episodeId
    }
    val displayTitle = if (activeEpisodeObj != null) {
        "${payload.title} · ${activeEpisodeObj.title}"
    } else {
        payload.title
    }

    // Active resolved stream state
    var resolvedStreamUrl by remember(payload) { mutableStateOf(payload.streamUrl) }
    var resolvedReferer by remember(payload) { mutableStateOf(payload.referer.orEmpty()) }
    var resolvedUserAgent by remember(payload) { mutableStateOf(payload.userAgent.orEmpty()) }
    var resolvedCookie by remember(payload) { mutableStateOf(payload.cookie) }
    var resolvedIsHls by remember(payload) { mutableStateOf(payload.isHls) }
    var isSniffing by remember(payload) { mutableStateOf(payload.streamUrl.isBlank() && rule != null && activeEpisodeObj != null) }
    var sniffingHint by remember { mutableStateOf("正在解析视频流...") }

    val scheduler = remember { DanmakuTrackScheduler() }
    val scheduledDanmakus = remember { mutableStateListOf<ScheduledDanmaku>() }
    val loadedBuckets = remember { mutableSetOf<Int>() }
    var heatmap by remember { mutableStateOf<DanmakuHeatmap?>(null) }
    var danmakuVisible by remember { mutableStateOf(initialDanmakuEnabled) }
    var hideSpoilers by remember { mutableStateOf(initialSpoilerShield) }
    var enabledDanmakuSources by remember(initialEnabledDanmakuSources) { mutableStateOf(initialEnabledDanmakuSources) }
    var manualDandanEpisodeId by remember(activeEpisodeId) { mutableStateOf<Long?>(null) }
    var manualDandanLabel by remember(activeEpisodeId) { mutableStateOf<String?>(null) }
    var showDanmakuSourceSheet by remember { mutableStateOf(false) }
    var danmakuSearchQuery by remember(payload.title) { mutableStateOf(payload.title) }
    var danmakuSearchResults by remember { mutableStateOf<List<ExternalDanmakuAnime>>(emptyList()) }
    var isSearchingDanmaku by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var hasAppliedInitialResume by remember(payload) { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(defaultPlaybackSpeed) }
    var danmakuInput by remember { mutableStateOf("") }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var syncVersion by remember { mutableLongStateOf(0L) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    val watchPartySyncController = remember { WatchPartySyncController() }

    var activeTab by remember(payload) {
        mutableStateOf(
            when {
                !payload.watchRoomCode.isNullOrBlank() -> PlayerPanelTab.WATCH_PARTY
                roads.isNotEmpty() -> PlayerPanelTab.EPISODES
                else -> PlayerPanelTab.DANMAKU
            },
        )
    }
    var joinCodeInput by remember { mutableStateOf("") }
    var chatInput by remember { mutableStateOf("") }
    var lastShareText by remember { mutableStateOf<String?>(null) }
    var partyErrorMsg by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(false) }
    var showDebouncedBuffering by remember { mutableStateOf(false) }
    var showSlowBufferSwitch by remember { mutableStateOf(false) }
    var liveSpeedLabel by remember { mutableStateOf("") }
    var isAutoRetrying by remember { mutableStateOf(false) }
    var playerErrorMsg by remember { mutableStateOf<String?>(null) }
    var activeRetryMode by remember { mutableStateOf(PlaybackRetryMode.DEFAULT) }
    var autoFallbackStep by remember { mutableIntStateOf(0) }

    // Debounce transient sub-550ms buffering; while buffering, refresh live speed and show quick road-switch after 3s.
    LaunchedEffect(isBuffering) {
        if (isBuffering) {
            delay(550L)
            showDebouncedBuffering = true
            var elapsedMs = 550L
            while (true) {
                liveSpeedLabel = KiraMediaCache.formatSpeedLabel(KiraMediaCache.currentSpeedBytesPerSec())
                if (elapsedMs >= 3_000L) {
                    showSlowBufferSwitch = true
                }
                delay(500L)
                elapsedMs += 500L
            }
        } else {
            showDebouncedBuffering = false
            showSlowBufferSwitch = false
            liveSpeedLabel = ""
        }
    }

    val socketClient = remember(apiBaseUrl, activeEpisodeId) {
        DanmakuSocketClient(apiBaseUrl, activeEpisodeId)
    }
    val watchPartyClient = remember(apiBaseUrl) {
        WatchPartyClient(apiBaseUrl)
    }

    val danmakuOnlineCount by socketClient.onlineCount.collectAsStateWithLifecycle()
    val connectedRoomCode by watchPartyClient.connectedRoomCode.collectAsStateWithLifecycle()
    val isPartyReconnecting by watchPartyClient.isReconnecting.collectAsStateWithLifecycle()
    val partyOnlineCount by watchPartyClient.onlineCount.collectAsStateWithLifecycle()
    val partyMembers by watchPartyClient.members.collectAsStateWithLifecycle()
    val partyMessages by watchPartyClient.messages.collectAsStateWithLifecycle()
    val chatListState = rememberLazyListState()

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context)
            .setLoadControl(KiraMediaCache.buildLoadControl())
            .build()
    }
    val hlsPrefetcher = remember(context) { HlsParallelPrefetcher(context) }
    hlsPrefetcher.meteredSaverEnabled = meteredPrefetchSaverEnabled
    var hasShownMeteredHint by remember { mutableStateOf(false) }
    var activeStreamHeaders by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var activeStreamUseHls by remember { mutableStateOf(false) }

    fun loadStreamWithMode(
        url: String,
        referer: String,
        ua: String,
        cookie: String?,
        isHlsHint: Boolean,
        mode: PlaybackRetryMode,
    ) {
        if (url.isBlank()) {
            isBuffering = false
            isAutoRetrying = false
            playerErrorMsg = "未解析到可用视频流地址，请切换其他线路或换源"
            return
        }
        activeRetryMode = mode
        playerErrorMsg = null
        isBuffering = true

        val headers = mutableMapOf<String, String>()
        val finalReferer = when (mode.refererMode) {
            "rule" -> referer.trim()
            "page" -> activeEpisodeObj?.url ?: referer.trim()
            else -> ""
        }
        if (finalReferer.isNotEmpty()) {
            headers["Referer"] = finalReferer
        }
        if (!cookie.isNullOrBlank()) {
            headers["Cookie"] = cookie
        }

        val useHls = mode.forceHls ||
            isHlsHint ||
            url.startsWith("file:", ignoreCase = true) ||
            url.contains("m3u8", ignoreCase = true)

        // Only wrap segmented HLS streams in the 256 MB SimpleCache; progressive MP4 files stream
        // directly over OkHttp Range (206) so 200MB-2GB files never thrash or corrupt disk cache.
        val useDiskCache = useHls && !mode.bypassCache
        val dataSourceFactory = KiraMediaCache.buildDataSourceFactory(
            context = context,
            userAgent = ua.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
            headers = headers,
            useDiskCache = useDiskCache,
        )
        activeStreamHeaders = headers.toMap()
        activeStreamUseHls = useHls
        hlsPrefetcher.stop()

        val itemBuilder = MediaItem.Builder().setUri(url)
        if (useHls) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        val mediaItem = itemBuilder.build()
        val errorPolicy = KiraMediaCache.buildLoadErrorHandlingPolicy()
        val mediaSource = if (useHls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setExtractorFactory(KiraMediaCache.buildHlsExtractorFactory())
                .setLoadErrorHandlingPolicy(errorPolicy)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(errorPolicy)
                .createMediaSource(mediaItem)
        }
        exoPlayer.stop()
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.setPlaybackSpeed(playbackSpeed)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    // Kazumi-style in-player episode resolution: sniffing runs right here so episode/road switching is seamless
    LaunchedEffect(rule?.name, selectedRoadIndex, selectedEpisodeIndex, resolveNonce) {
        autoFallbackStep = 0
        isAutoRetrying = false
        val ep = activeEpisodeObj
        if (rule != null && ep != null) {
            isSniffing = true
            isBuffering = false
            playerErrorMsg = null
            sniffingHint = "正在解析「${ep.title}」视频流..."
            exoPlayer.stop()

            val sniffed = WebViewStreamSniffer.sniff(
                context = context,
                episodePageUrl = ep.url,
                rule = rule,
                adBlockerEnabled = adBlockerEnabled,
                ruleEngine = ruleEngine,
            )
            isSniffing = false
            if (sniffed != null) {
                resolvedStreamUrl = sniffed.streamUrl
                resolvedReferer = sniffed.referer
                resolvedUserAgent = sniffed.userAgent
                resolvedCookie = sniffed.cookie
                resolvedIsHls = sniffed.isHls
                loadStreamWithMode(
                    url = sniffed.streamUrl,
                    referer = sniffed.referer,
                    ua = sniffed.userAgent,
                    cookie = sniffed.cookie,
                    isHlsHint = sniffed.isHls,
                    mode = PlaybackRetryMode.DEFAULT,
                )
            } else {
                resolvedStreamUrl = ""
                playerErrorMsg = "未嗅探到「${ep.title}」视频流（超时 15s），可尝试切换下方线路或重试"
            }
        } else if (payload.streamUrl.isNotBlank()) {
            loadStreamWithMode(
                url = payload.streamUrl,
                referer = payload.referer.orEmpty(),
                ua = payload.userAgent.orEmpty(),
                cookie = payload.cookie,
                isHlsHint = payload.isHls,
                mode = PlaybackRetryMode.DEFAULT,
            )
        } else {
            playerErrorMsg = "未获取到有效播放资源"
        }
    }

    fun shareInviteText(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("KiraStream 一起看邀请", text))
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(sendIntent, "邀请好友一起看"))
        }
    }

    fun toggleFullscreen() {
        val next = !isFullscreen
        isFullscreen = next
        activity?.requestedOrientation = if (next) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Auto-connect to private Watch Party room if opened via deep link / room code
    LaunchedEffect(payload.watchRoomCode) {
        val code = payload.watchRoomCode?.trim()?.uppercase()
        if (!code.isNullOrEmpty()) {
            val base = apiBaseUrl.trimEnd('/')
            val shareUrl = "$base/api/v1/watch-party/join?room=$code"
            lastShareText = "来 KiraStream 和我一起看《$displayTitle》！\n点击链接直达：$shareUrl\n（或打开 App 输入房间号：$code）"
            watchPartyClient.connectRoom(code, myNickname)
        }
    }

    // Align local player immediately when initial room_state arrives
    LaunchedEffect(watchPartyClient, exoPlayer) {
        watchPartyClient.initialRoomState.collect { roomState ->
            val needSeek = roomState.positionMs > 1_000L && abs(exoPlayer.currentPosition - roomState.positionMs) > 1_500L
            watchPartySyncController.onRemoteSyncApplied(
                nowMs = System.currentTimeMillis(),
                isPlaying = roomState.isPlaying,
                positionMs = roomState.positionMs,
                didSeek = needSeek,
                suppressWindowMs = 1_200L,
            )
            if (needSeek) {
                exoPlayer.seekTo(roomState.positionMs)
            }
            if (roomState.isPlaying) {
                exoPlayer.play()
            } else {
                exoPlayer.pause()
            }
            gestureHudText = "已同步至房间进度"
        }
    }

    // Receive real-time play / pause / seek sync frames from private Watch Party room peers
    LaunchedEffect(watchPartyClient, exoPlayer) {
        watchPartyClient.syncEvents.collect { evt ->
            val localPos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val needSeek = abs(localPos - evt.positionMs) > 1_500L || evt.action == "seek"
            val targetPlaying = when (evt.action) {
                "play" -> true
                "pause" -> false
                else -> exoPlayer.isPlaying
            }
            watchPartySyncController.onRemoteSyncApplied(
                nowMs = System.currentTimeMillis(),
                isPlaying = targetPlaying,
                positionMs = evt.positionMs,
                didSeek = needSeek,
                suppressWindowMs = 900L,
            )
            if (needSeek) {
                exoPlayer.seekTo(evt.positionMs)
            }
            when (evt.action) {
                "play" -> exoPlayer.play()
                "pause" -> exoPlayer.pause()
            }
            val actionCn = when (evt.action) {
                "play" -> "继续播放"
                "pause" -> "暂停了视频"
                "seek" -> "跳转了进度"
                else -> evt.action
            }
            gestureHudText = "${evt.sender.ifBlank { "好友" }} $actionCn"
        }
    }

    // Conservative 20s drift calibration: only align when drift exceeds 2.5s and player is steadily playing.
    LaunchedEffect(connectedRoomCode, exoPlayer) {
        if (connectedRoomCode == null) {
            watchPartySyncController.reset()
            return@LaunchedEffect
        }
        while (true) {
            delay(20_000L)
            val nowMs = System.currentTimeMillis()
            val targetMs = watchPartySyncController.evaluateDrift(
                nowMs = nowMs,
                localPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                localIsPlaying = exoPlayer.isPlaying,
                localIsBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING,
            )
            if (targetMs != null) {
                watchPartySyncController.onRemoteSyncApplied(
                    nowMs = nowMs,
                    isPlaying = true,
                    positionMs = targetMs,
                    didSeek = true,
                )
                exoPlayer.seekTo(targetMs)
                gestureHudText = "已自动对齐房间进度"
            }
        }
    }

    // Monitor ExoPlayer buffering, errors (with automatic Referer/HLS fallback), and Watch Party sync
    DisposableEffect(exoPlayer, connectedRoomCode, resolvedStreamUrl) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    watchPartySyncController.onPlaybackReady(System.currentTimeMillis())
                    isAutoRetrying = false
                    playerErrorMsg = null
                    // Start 3-way parallel HLS prefetch ONLY after first frame is ready so it never steals startup bandwidth.
                    if (activeStreamUseHls && resolvedStreamUrl.isNotBlank()) {
                        if (meteredPrefetchSaverEnabled && !hasShownMeteredHint && KiraMediaCache.isMeteredNetwork(context)) {
                            hasShownMeteredHint = true
                            gestureHudText = "移动数据已启用省流预取，可在播放设置中关闭"
                        }
                        hlsPrefetcher.startForStream(
                            streamUrl = resolvedStreamUrl,
                            userAgent = resolvedUserAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
                            headers = activeStreamHeaders,
                            initialPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                        )
                    }
                    if (!hasAppliedInitialResume &&
                        payload.initialPositionMs > 3_000L &&
                        selectedEpisodeIndex == payload.initialEpisodeIndex &&
                        payload.watchRoomCode.isNullOrBlank()
                    ) {
                        hasAppliedInitialResume = true
                        exoPlayer.seekTo(payload.initialPositionMs)
                        gestureHudText = "已为你续播至上次进度"
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    val road = roads.getOrNull(selectedRoadIndex)
                    if (autoPlayNext && road != null && selectedEpisodeIndex + 1 < road.episodes.size) {
                        selectedEpisodeIndex += 1
                        gestureHudText = "自动连播下一集..."
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                val cause = error.cause
                val httpCode = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
                ruleEngine?.recordDiagnostic(
                    stage = "播放(${activeRetryMode.label})",
                    ruleName = rule?.name ?: "ExoPlayer",
                    method = "GET",
                    url = resolvedStreamUrl,
                    statusCode = httpCode,
                    durationMs = 0L,
                    outcome = "${error.errorCodeName}: ${cause?.message ?: error.message}",
                    rawBody = "Referer=$resolvedReferer",
                )
                // Silent automatic 2-step smart fallback (no extra overlapping toast popups!):
                if (autoFallbackStep == 0 && (httpCode == 403 || httpCode == 401 || httpCode == 400)) {
                    autoFallbackStep = 1
                    isAutoRetrying = true
                    val nextMode = if (resolvedReferer.isBlank()) {
                        PlaybackRetryMode.WITH_PAGE_REFERER
                    } else {
                        PlaybackRetryMode.NO_REFERER
                    }
                    loadStreamWithMode(resolvedStreamUrl, resolvedReferer, resolvedUserAgent, resolvedCookie, resolvedIsHls, nextMode)
                    return
                }
                if (autoFallbackStep <= 1 && !activeRetryMode.forceHls && !resolvedIsHls &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                ) {
                    autoFallbackStep = 2
                    isAutoRetrying = true
                    loadStreamWithMode(resolvedStreamUrl, resolvedReferer, resolvedUserAgent, resolvedCookie, true, PlaybackRetryMode.FORCE_HLS)
                    return
                }
                if (autoFallbackStep <= 2 && !activeRetryMode.bypassCache &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                ) {
                    autoFallbackStep = 3
                    isAutoRetrying = true
                    loadStreamWithMode(resolvedStreamUrl, resolvedReferer, resolvedUserAgent, resolvedCookie, resolvedIsHls, PlaybackRetryMode.BYPASS_CACHE)
                    return
                }

                isAutoRetrying = false
                playerErrorMsg = when {
                    httpCode == 403 || httpCode == 401 ->
                        "视频源防盗链受限 (HTTP $httpCode)，请尝试切换下方其他线路或返回换源"
                    httpCode >= 500 ->
                        "目标片源服务器暂时不可用 (HTTP $httpCode)，请切换线路或换源"
                    httpCode > 0 ->
                        "视频流请求异常 (HTTP $httpCode)，请重试或切换其他线路"
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        "连接视频源超时，请重试或切换其他线路"
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                        "当前线路视频格式解析失败，请切换其他线路或换源"
                    else ->
                        "视频播放失败，请重试或切换其他线路"
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (connectedRoomCode == null) return
                val now = System.currentTimeMillis()
                if (!watchPartySyncController.shouldBroadcastLocalEvent(now)) return
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                watchPartySyncController.onLocalUserEvent(now, isPlaying, pos)
                watchPartyClient.sendSync(
                    action = if (isPlaying) "play" else "pause",
                    positionMs = pos,
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK) return
                if (connectedRoomCode == null) return
                val now = System.currentTimeMillis()
                if (!watchPartySyncController.shouldBroadcastLocalEvent(now)) return
                val targetMs = newPosition.positionMs.coerceAtLeast(0L)
                watchPartySyncController.onLocalUserEvent(now, exoPlayer.isPlaying, targetMs)
                watchPartyClient.sendSync(action = "seek", positionMs = targetMs)
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    // Auto-scroll room chat when new message arrives
    LaunchedEffect(partyMessages.size) {
        if (partyMessages.isNotEmpty()) {
            chatListState.animateScrollToItem(partyMessages.size - 1)
        }
    }

    // Auto-clear gesture/sync HUD toast after 1.5s.
    LaunchedEffect(gestureHudText) {
        if (gestureHudText != null) {
            delay(1_500L)
            gestureHudText = null
        }
    }

    // Connect real-time episode danmaku WebSocket, pull full Redis ZSET episode danmakus, & load heatmap
    LaunchedEffect(activeEpisodeId, profileId) {
        scheduledDanmakus.clear()
        loadedBuckets.clear()
        socketClient.connect()
        if (payload.watchRoomCode.isNullOrBlank()) {
            val savedProgress = syncRepository.getProgress(activeEpisodeId, profileId)
            if (savedProgress != null) {
                syncVersion = savedProgress.version
            }
        }
        launch {
            val allRes = danmakuRepository.getAllEpisodeDanmakus(activeEpisodeId)
            if (allRes is CatalogResult.Success && allRes.data.isNotEmpty()) {
                allRes.data.forEach { item ->
                    loadedBuckets.add(DanmakuConstants.bucketForPosition(item.timeMs.toLong()))
                    scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
                }
            }
        }
        val hmRes = danmakuRepository.getHeatmap(activeEpisodeId)
        if (hmRes is CatalogResult.Success) {
            heatmap = hmRes.data
        }
        socketClient.incoming.collect { item ->
            scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
        }
    }

    fun persistLocalWatchSnapshot() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        if (pos > 1_000L || payload.bgmId > 0L) {
            libraryStore?.recordWatchProgress(
                bgmId = payload.bgmId,
                title = payload.title,
                coverUrl = payload.coverUrl,
                episodeIndex = selectedEpisodeIndex,
                episodeTitle = activeEpisodeObj?.title ?: "第 ${selectedEpisodeIndex + 1} 话",
                positionMs = pos,
                durationMs = dur,
                ruleName = rule?.name.orEmpty(),
                detailUrl = payload.detailUrl,
                roadIndex = selectedRoadIndex,
            )
        }
    }

    // Periodic 5-second local persistence + 10-second cloud progress sync
    LaunchedEffect(exoPlayer, activeEpisodeId, profileId) {
        var tick = 0
        while (true) {
            delay(5_000L)
            tick++
            persistLocalWatchSnapshot()
            if (tick % 2 == 0) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                if (pos > 0L) {
                    val updated = syncRepository.saveProgress(
                        episodeId = activeEpisodeId,
                        positionMs = pos,
                        durationMs = dur,
                        expectedVersion = syncVersion,
                        profileId = profileId,
                    )
                    if (updated != null) {
                        syncVersion = updated.version
                    }
                }
            }
        }
    }

    // 60/120Hz position clock + sharded bucket pre-fetching.
    LaunchedEffect(exoPlayer, activeEpisodeId) {
        while (true) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            currentPositionMs = pos
            val bucket = DanmakuConstants.bucketForPosition(pos)
            if (loadedBuckets.add(bucket)) {
                launch {
                    val res = danmakuRepository.getBucket(activeEpisodeId, bucket, manualDandanEpisodeId)
                    if (res is CatalogResult.Success) {
                        res.data.forEach { item ->
                            scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
                        }
                    }
                }
            }
            delay(16L)
        }
    }

    // Advance parallel HLS prefetch window ahead of playback position every 1.5s.
    LaunchedEffect(exoPlayer, hlsPrefetcher, resolvedStreamUrl) {
        while (true) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            hlsPrefetcher.onPlaybackPosition(pos)
            delay(1_500L)
        }
    }

    // Close danmaku socket when switching episodes
    DisposableEffect(socketClient) {
        onDispose { socketClient.close() }
    }

    // Lifecycle-safe teardown
    DisposableEffect(lifecycleOwner, exoPlayer, watchPartyClient, hlsPrefetcher) {
        val observer = LifecycleEventObserver { _, event ->
            val inPip = activity?.isInPictureInPictureMode == true
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    persistLocalWatchSnapshot()
                    if (!inPip) {
                        // Suppress sync broadcast when pausing passively due to backgrounding (e.g., QQ share sheet).
                        watchPartySyncController.onLocalPauseForBackground(System.currentTimeMillis(), 1_500L)
                        exoPlayer.pause()
                        hlsPrefetcher.stop()
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    watchPartyClient.reconnectIfNeeded()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            persistLocalWatchSnapshot()
            hlsPrefetcher.release()
            lifecycleOwner.lifecycle.removeObserver(observer)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            watchPartyClient.shutdown()
            exoPlayer.release()
        }
    }

    val hasNextEpisode = activeRoad != null && selectedEpisodeIndex + 1 < activeRoad.episodes.size

    Scaffold(
        topBar = {
            if (!isFullscreen) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = payload.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subInfo = listOfNotNull(
                                activeEpisodeObj?.title,
                                rule?.name,
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            if (subInfo.isNotBlank()) {
                                Text(
                                    text = subInfo,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val nextPos = (exoPlayer.currentPosition + 85_000L)
                                    .let { p -> if (exoPlayer.duration > 0L) p.coerceAtMost(exoPlayer.duration) else p }
                                exoPlayer.seekTo(nextPos)
                                gestureHudText = "已快进 +85s (跳过OP)"
                            },
                        ) {
                            Text("+85s")
                        }
                        if (hasNextEpisode) {
                            IconButton(onClick = { selectedEpisodeIndex += 1 }) {
                                Icon(Icons.Default.SkipNext, contentDescription = "下一集")
                            }
                        }
                        IconButton(onClick = { toggleFullscreen() }) {
                            Icon(Icons.Default.Fullscreen, contentDescription = "全屏横屏")
                        }
                        IconButton(
                            onClick = {
                                val act = activity ?: return@IconButton
                                val params = PictureInPictureParams.Builder()
                                    .setAspectRatio(Rational(16, 9))
                                    .build()
                                act.enterPictureInPictureMode(params)
                            },
                        ) {
                            Icon(Icons.Default.PictureInPictureAlt, contentDescription = "画中画")
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isFullscreen) PaddingValues(0.dp) else innerPadding),
        ) {
            var accumulatedSeekMs by remember { mutableLongStateOf(0L) }
            Box(
                modifier = (if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    .background(Color.Black)
                    .pointerInput(exoPlayer, connectedRoomCode) {
                        detectHorizontalDragGestures(
                            onDragStart = { accumulatedSeekMs = 0L },
                            onHorizontalDrag = { _, dragAmount ->
                                accumulatedSeekMs += (dragAmount * 120f).toLong()
                                val sec = accumulatedSeekMs / 1000L
                                val sign = if (sec >= 0) "+" else ""
                                gestureHudText = "进度 ${sign}${sec}s"
                            },
                            onDragEnd = {
                                if (abs(accumulatedSeekMs) >= 1_000L) {
                                    val target = (exoPlayer.currentPosition + accumulatedSeekMs)
                                        .coerceAtLeast(0L)
                                        .let { pos ->
                                            val dur = exoPlayer.duration
                                            if (dur > 0L) pos.coerceAtMost(dur) else pos
                                        }
                                    exoPlayer.seekTo(target)
                                }
                                accumulatedSeekMs = 0L
                            },
                        )
                    }
                    .pointerInput(activity, audioManager) {
                        detectVerticalDragGestures { change, dragAmount ->
                            val isLeftHalf = change.position.x < size.width / 2f
                            if (isLeftHalf) {
                                val win = activity?.window ?: return@detectVerticalDragGestures
                                val lp = win.attributes
                                val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
                                val next = (cur - dragAmount / size.height).coerceIn(0.05f, 1.0f)
                                lp.screenBrightness = next
                                win.attributes = lp
                                gestureHudText = "亮度 ${(next * 100).toInt()}%"
                            } else {
                                val am = audioManager ?: return@detectVerticalDragGestures
                                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val delta = if (dragAmount < -18f) 1 else if (dragAmount > 18f) -1 else 0
                                if (delta != 0) {
                                    val nextVol = (curVol + delta).coerceIn(0, maxVol)
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                    gestureHudText = "音量 ${(nextVol * 100 / maxVol)}%"
                                }
                            }
                        }
                    },
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = true
                            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                DanmakuOverlay(
                    scheduled = scheduledDanmakus,
                    positionMs = currentPositionMs,
                    visible = danmakuVisible,
                    hideSpoilers = hideSpoilers,
                    opacity = danmakuOpacity,
                    enabledSources = enabledDanmakuSources,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isSniffing || isAutoRetrying || (showDebouncedBuffering && playerErrorMsg == null)) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xA6090B10))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        val bufferLabel = when {
                            isSniffing -> sniffingHint
                            liveSpeedLabel.isNotBlank() -> "缓冲中 · $liveSpeedLabel"
                            else -> "缓冲中…"
                        }
                        Text(
                            text = bufferLabel,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (!isSniffing && showSlowBufferSwitch && roads.size > 1) {
                            TextButton(
                                onClick = {
                                    selectedRoadIndex = (selectedRoadIndex + 1) % roads.size
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "切线路",
                                    color = KiraAmber,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
                playerErrorMsg?.let { err ->
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(16.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xEB10131C))
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = err,
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { resolveNonce++ },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text("重试", style = MaterialTheme.typography.labelMedium)
                            }
                            if (roads.size > 1) {
                                OutlinedButton(
                                    onClick = {
                                        selectedRoadIndex = (selectedRoadIndex + 1) % roads.size
                                    },
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text("切换下一线路", color = Color.White, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                gestureHudText?.let { hud ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 14.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xB3000000))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(hud, color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (isFullscreen) {
                    IconButton(
                        onClick = { toggleFullscreen() },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                    ) {
                        Icon(
                            Icons.Default.FullscreenExit,
                            contentDescription = "退出全屏",
                            tint = Color.White,
                        )
                    }
                }
            }

            if (!isFullscreen) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (roads.isNotEmpty()) {
                            FilterChip(
                                selected = activeTab == PlayerPanelTab.EPISODES,
                                onClick = { activeTab = PlayerPanelTab.EPISODES },
                                label = { Text("选集 (${activeRoad?.episodes?.size ?: 0})") },
                            )
                        }
                        FilterChip(
                            selected = activeTab == PlayerPanelTab.DANMAKU,
                            onClick = { activeTab = PlayerPanelTab.DANMAKU },
                            label = { Text("弹幕 ($danmakuOnlineCount)") },
                        )
                        FilterChip(
                            selected = activeTab == PlayerPanelTab.WATCH_PARTY,
                            onClick = { activeTab = PlayerPanelTab.WATCH_PARTY },
                            leadingIcon = {
                                if (connectedRoomCode != null && isPartyReconnecting) {
                                    ReconnectingPulseDot()
                                } else {
                                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            },
                            label = {
                                Text(
                                    when {
                                        connectedRoomCode != null && isPartyReconnecting -> "重连中…"
                                        connectedRoomCode != null -> "一起看 $connectedRoomCode ($partyOnlineCount)"
                                        else -> "一起看"
                                    },
                                )
                            },
                        )
                        FilterChip(
                            selected = playbackSpeed != 1.0f,
                            onClick = {
                                val nextIdx = (PLAYER_SPEEDS.indexOf(playbackSpeed) + 1) % PLAYER_SPEEDS.size
                                playbackSpeed = PLAYER_SPEEDS[nextIdx]
                                exoPlayer.setPlaybackSpeed(playbackSpeed)
                            },
                            label = { Text("${playbackSpeed}x") },
                        )
                        FilterChip(
                            selected = danmakuVisible,
                            onClick = { danmakuVisible = !danmakuVisible },
                            label = { Text(if (danmakuVisible) "弹幕开" else "弹幕关") },
                        )
                    }

                    when (activeTab) {
                        PlayerPanelTab.EPISODES -> {
                            // Kazumi-aligned EpisodeSelectionPanel: Road switcher + Episode Grid
                            if (roads.size > 1) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    roads.forEachIndexed { idx, r ->
                                        FilterChip(
                                            selected = idx == selectedRoadIndex,
                                            onClick = {
                                                selectedRoadIndex = idx
                                                val maxEp = (r.episodes.size - 1).coerceAtLeast(0)
                                                selectedEpisodeIndex = selectedEpisodeIndex.coerceAtMost(maxEp)
                                            },
                                            label = { Text("${r.name} (${r.episodes.size})") },
                                        )
                                    }
                                }
                            }
                            val episodes = activeRoad?.episodes.orEmpty()
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 86.dp),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                itemsIndexed(episodes) { idx, ep ->
                                    val isCurrent = idx == selectedEpisodeIndex
                                    if (isCurrent) {
                                        Button(
                                            onClick = { resolveNonce++ },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        ) {
                                            Text(ep.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { selectedEpisodeIndex = idx },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        ) {
                                            Text(ep.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }

                        PlayerPanelTab.DANMAKU -> {
                            DanmakuHeatmapBar(heatmap = heatmap)

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = danmakuInput,
                                    onValueChange = { danmakuInput = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    placeholder = { Text("发一条实时弹幕一起吐槽...") },
                                )
                                IconButton(
                                    onClick = {
                                        val text = danmakuInput.trim()
                                        if (text.isEmpty()) return@IconButton
                                        danmakuInput = ""
                                        scope.launch {
                                            danmakuRepository.sendDanmaku(
                                                episodeId = activeEpisodeId,
                                                timeMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                                                content = text,
                                            )
                                        }
                                    },
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送弹幕")
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FilterChip(
                                    selected = hideSpoilers,
                                    onClick = { hideSpoilers = !hideSpoilers },
                                    label = { Text(if (hideSpoilers) "防剧透护盾：开" else "防剧透护盾：关") },
                                )
                                FilterChip(
                                    selected = manualDandanEpisodeId != null,
                                    onClick = { showDanmakuSourceSheet = true },
                                    label = {
                                        Text(
                                            text = manualDandanLabel?.let { "弹幕源：$it" } ?: "手动换弹幕源",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }

                            Text(
                                text = "可见弹幕来源",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                DanmakuSourceOption.entries.forEach { src ->
                                    val count = scheduledDanmakus.count { it.item.source == src.key }
                                    val isOn = src.key in enabledDanmakuSources
                                    FilterChip(
                                        selected = isOn,
                                        onClick = {
                                            enabledDanmakuSources = if (isOn) {
                                                enabledDanmakuSources - src.key
                                            } else {
                                                enabledDanmakuSources + src.key
                                            }
                                        },
                                        label = { Text("${src.label} ($count)") },
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = displayTitle,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }

                        PlayerPanelTab.WATCH_PARTY -> {
                            if (connectedRoomCode == null) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = "异地一起看 · 私密聊天房",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = "创建私密房间后一键分享链接给好友，好友点击链接（或输入 6 位房间号）即可直接进入当前剧集，与你同步进度并实时聊天。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        partyErrorMsg?.let { err ->
                                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                        }
                                        Button(
                                            enabled = resolvedStreamUrl.isNotBlank(),
                                            onClick = {
                                                partyErrorMsg = null
                                                scope.launch {
                                                    watchPartyClient.createRoom(
                                                        CreateWatchPartyRequestDto(
                                                            hostName = myNickname,
                                                            episodeId = activeEpisodeId,
                                                            title = displayTitle,
                                                            streamUrl = resolvedStreamUrl,
                                                            referer = resolvedReferer,
                                                            userAgent = resolvedUserAgent,
                                                            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                                                            isPlaying = exoPlayer.isPlaying,
                                                        ),
                                                    ).onSuccess { created ->
                                                        lastShareText = created.shareText
                                                        watchPartyClient.connectRoom(created.roomCode, myNickname)
                                                        shareInviteText(created.shareText)
                                                    }.onFailure { err ->
                                                        partyErrorMsg = err.message ?: "创建房间失败"
                                                    }
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(if (resolvedStreamUrl.isNotBlank()) "创建房间并分享邀请链接" else "请等待视频流解析完成")
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            OutlinedTextField(
                                                value = joinCodeInput,
                                                onValueChange = { joinCodeInput = it },
                                                modifier = Modifier.weight(1f),
                                                singleLine = true,
                                                placeholder = { Text("输入好友房间号或粘贴链接") },
                                            )
                                            OutlinedButton(
                                                onClick = {
                                                    val code = extractRoomCodeFromInput(joinCodeInput)
                                                    if (code.isNotEmpty()) {
                                                        joinCodeInput = ""
                                                        onJoinAnotherRoom(code)
                                                    } else {
                                                        partyErrorMsg = "未识别到有效的 6 位房间号"
                                                    }
                                                },
                                            ) {
                                                Text("加入")
                                            }
                                        }
                                    }
                                }
                            } else {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (isPartyReconnecting) {
                                                    ReconnectingPulseDot()
                                                }
                                                Text(
                                                    text = if (isPartyReconnecting) {
                                                        "房间号 $connectedRoomCode · 重连中…"
                                                    } else {
                                                        "房间号 $connectedRoomCode · 在线 $partyOnlineCount 人"
                                                    },
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = KiraAmber,
                                                )
                                            }
                                            if (partyMembers.isNotEmpty()) {
                                                Text(
                                                    text = "成员：${partyMembers.joinToString("、")}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Row {
                                            TextButton(
                                                onClick = {
                                                    val code = connectedRoomCode ?: return@TextButton
                                                    val text = lastShareText
                                                        ?: "来 KiraStream 和我一起看《$displayTitle》！\n点击链接直达：${apiBaseUrl.trimEnd('/')}/api/v1/watch-party/join?room=$code\n（房间号：$code）"
                                                    shareInviteText(text)
                                                },
                                            ) {
                                                Text("邀请")
                                            }
                                            TextButton(
                                                onClick = {
                                                    persistLocalWatchSnapshot()
                                                    watchPartySyncController.reset()
                                                    watchPartyClient.disconnectRoom()
                                                    gestureHudText = "已退出房间，进度已保存，可继续单独观看"
                                                },
                                            ) {
                                                Text("退出", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }

                                LazyColumn(
                                    state = chatListState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(partyMessages, key = { "${it.id}-${it.createdAt}-${it.content}" }) { msg ->
                                        if (msg.kind == "system") {
                                            Text(
                                                text = "✦ ${msg.content}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        } else {
                                            Row(verticalAlignment = Alignment.Top) {
                                                Text(
                                                    text = "${msg.sender}：",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (msg.sender == myNickname) KiraAmber else MaterialTheme.colorScheme.primary,
                                                )
                                                Text(
                                                    text = msg.content,
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = chatInput,
                                        onValueChange = { chatInput = it },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        placeholder = { Text("在房间里和好友实时聊天...") },
                                    )
                                    IconButton(
                                        onClick = {
                                            val txt = chatInput.trim()
                                            if (txt.isEmpty()) return@IconButton
                                            chatInput = ""
                                            watchPartyClient.sendChat(txt)
                                        },
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送聊天")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDanmakuSourceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDanmakuSourceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "手动匹配全网弹幕源（弹弹play）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = danmakuSearchQuery,
                        onValueChange = { danmakuSearchQuery = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("输入番剧名称搜索...") },
                    )
                    Button(
                        enabled = !isSearchingDanmaku && danmakuSearchQuery.isNotBlank(),
                        onClick = {
                            scope.launch {
                                isSearchingDanmaku = true
                                val res = danmakuRepository.searchExternalAnimes(danmakuSearchQuery)
                                isSearchingDanmaku = false
                                if (res is CatalogResult.Success) {
                                    danmakuSearchResults = res.data
                                }
                            }
                        },
                    ) {
                        Text(if (isSearchingDanmaku) "搜索中" else "搜索")
                    }
                }
                if (danmakuSearchResults.isEmpty() && !isSearchingDanmaku) {
                    Text(
                        text = "点击「搜索」从弹弹play 开放弹幕网络匹配番剧与分集（聚合 BiliBili / 巴哈姆特 / 弹弹play）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(danmakuSearchResults) { anime ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = anime.animeTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    anime.episodes.take(24).forEach { ep ->
                                        FilterChip(
                                            selected = manualDandanEpisodeId == ep.episodeId,
                                            onClick = {
                                                manualDandanEpisodeId = ep.episodeId
                                                manualDandanLabel = "${anime.animeTitle} · ${ep.episodeTitle}"
                                                showDanmakuSourceSheet = false
                                                scope.launch {
                                                    scheduler.reset()
                                                    scheduledDanmakus.clear()
                                                    loadedBuckets.clear()
                                                    val res = danmakuRepository.getAllEpisodeDanmakus(activeEpisodeId, ep.episodeId)
                                                    if (res is CatalogResult.Success) {
                                                        res.data.forEach { item ->
                                                            scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
                                                        }
                                                        gestureHudText = "已切换弹幕源，共加载 ${res.data.size} 条弹幕"
                                                    }
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = ep.episodeTitle,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ReconnectingPulseDot() {
    val transition = rememberInfiniteTransition(label = "watchPartyReconnectPulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "watchPartyReconnectAlpha",
    )
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(KiraAmber.copy(alpha = alpha)),
    )
}
