package io.github.red060324.kirastream.ui.player

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuPanel
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Share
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
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.remote.CreateWatchPartyRequestDto
import io.github.red060324.kirastream.data.remote.DanmakuSocketClient
import io.github.red060324.kirastream.data.remote.WatchPartyClient
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.WebViewStreamSniffer
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuConstants
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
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

internal val PLAYER_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private enum class PlayerPanelTab { EPISODES, WATCH_PARTY }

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
    startMeasurement: Measurement? = null,
    adBlockerEnabled: Boolean = true,
    meteredPrefetchSaverEnabled: Boolean = true,
    defaultPlaybackSpeed: Float = 1.0f,
    autoPlayNext: Boolean = true,
    initialDanmakuEnabled: Boolean = true,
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
    val activity = context as? ComponentActivity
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
        remember(payload, activeEpisodeObj, selectedEpisodeIndex) {
            io.github.red060324.kirastream.domain.model.resolveEpisode(
                payload.bgmId, activeEpisodeObj.title, selectedEpisodeIndex, payload.catalogEpisodes
            ).key
        }
    } else {
        payload.episodeId
    }
    val displayTitle = if (activeEpisodeObj != null) {
        "${payload.title} · ${activeEpisodeObj.title}"
    } else {
        payload.title
    }

    // Active resolved stream state
    var resolvedStreamUrl by remember(payload, selectedRoadIndex, selectedEpisodeIndex, resolveNonce) {
        mutableStateOf(if (rule != null && activeEpisodeObj != null) "" else payload.streamUrl)
    }
    var resolvedReferer by remember(payload) { mutableStateOf(payload.referer.orEmpty()) }
    var resolvedUserAgent by remember(payload) { mutableStateOf(payload.userAgent.orEmpty()) }
    var resolvedCookie by remember(payload) { mutableStateOf(payload.cookie) }
    var resolvedIsHls by remember(payload) { mutableStateOf(payload.isHls) }
    var isSniffing by remember(payload) { mutableStateOf(payload.streamUrl.isBlank() && rule != null && activeEpisodeObj != null) }
    var sniffingHint by remember { mutableStateOf("正在解析视频流...") }

    val scheduler = remember(activeEpisodeId) { DanmakuTrackScheduler() }
    val scheduledDanmakus = remember(activeEpisodeId) { mutableStateListOf<ScheduledDanmaku>() }
    val loadedBuckets = remember(activeEpisodeId) { mutableSetOf<Int>() }
    var heatmap by remember(activeEpisodeId) { mutableStateOf<DanmakuHeatmap?>(null) }
    var danmakuVisible by remember { mutableStateOf(initialDanmakuEnabled) }
    val app = context.applicationContext as? io.github.red060324.kirastream.KiraStreamApp
    val store = app!!.settingsStore
    val dm by store.settingsFlow.collectAsStateWithLifecycle()
    var activeOfflinePayload by remember(payload, selectedRoadIndex, selectedEpisodeIndex, resolveNonce) {
        mutableStateOf<io.github.red060324.kirastream.domain.model.AnimeOfflinePayload?>(null)
    }
    val isPureOfflineSession = activeOfflinePayload != null || payload.isOfflinePlayback
    DisposableEffect(app) {
        app.mediaFocusCoordinator.requestExclusiveForeground("anime_player")
        onDispose { app.mediaFocusCoordinator.release("anime_player") }
    }
    var showPanel by remember { mutableStateOf(false) }
    var composeMessage by remember { mutableStateOf(false) }
    val sources = buildSet {
        if (dm.danmakuSourceBilibili) add("bilibili")
        if (dm.danmakuSourceGamer) add("gamer")
        if (dm.danmakuSourceDandan) add("dandanplay")
        if (dm.danmakuSourceKirastream) add("kirastream")
    }
    var isFullscreen by remember { mutableStateOf(false) }
    val progress = remember(payload) {
        val eligible = selectedEpisodeIndex == payload.initialEpisodeIndex && payload.watchRoomCode.isNullOrBlank()
        PlaybackProgress(activeEpisodeId, if (eligible) payload.initialPositionMs else 0L, startMeasurement)
    }
    // Also invalidate callbacks in the interval between a selection change and recomposition.
    val episode = selectedEpisodeIndex
    val roadIndex = selectedRoadIndex
    val attempt = resolveNonce
    fun stillSelected() = selectedEpisodeIndex == episode && selectedRoadIndex == roadIndex && resolveNonce == attempt
    var playbackSpeed by remember { mutableFloatStateOf(defaultPlaybackSpeed) }
    var danmakuInput by remember { mutableStateOf("") }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    val watchPartySyncController = remember { WatchPartySyncController() }

    var activeTab by remember(payload) {
        mutableStateOf(
            when {
                !payload.watchRoomCode.isNullOrBlank() -> PlayerPanelTab.WATCH_PARTY
                roads.isNotEmpty() -> PlayerPanelTab.EPISODES
                else -> PlayerPanelTab.EPISODES
            },
        )
    }
    var joinCodeInput by remember { mutableStateOf("") }
    var chatInput by remember { mutableStateOf("") }
    var lastShareText by remember { mutableStateOf<String?>(null) }
    var partyErrorMsg by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(false) }
    var showDebouncedBuffering by remember { mutableStateOf(false) }
    var liveSpeedLabel by remember { mutableStateOf("") }
    var isAutoRetrying by remember { mutableStateOf(false) }
    var playerErrorMsg by remember { mutableStateOf<String?>(null) }
    val initialSelection = remember(payload) { selectedRoadIndex to selectedEpisodeIndex }
    androidx.compose.runtime.SideEffect {
        if (initialSelection.first != selectedRoadIndex || initialSelection.second != selectedEpisodeIndex) {
            startMeasurement?.interrupt()
        } else if (playerErrorMsg != null) {
            startMeasurement?.finish(OperationResult.FAILURE)
        }
    }
    var activeRetryMode by remember { mutableStateOf(PlaybackRetryMode.DEFAULT) }
    var autoFallbackStep by remember { mutableIntStateOf(0) }

    // Debounce transient sub-550ms buffering; while buffering, refresh live speed.
    LaunchedEffect(isBuffering) {
        if (isBuffering) {
            delay(550L)
            showDebouncedBuffering = true
            while (true) {
                liveSpeedLabel = KiraMediaCache.formatSpeedLabel(KiraMediaCache.currentSpeedBytesPerSec())
                delay(500L)
            }
        } else {
            showDebouncedBuffering = false
            liveSpeedLabel = ""
        }
    }

    val socketClient = remember(apiBaseUrl, activeEpisodeId) {
        DanmakuSocketClient(apiBaseUrl, activeEpisodeId)
    }
    val watchPartyClient = remember(apiBaseUrl, profileId) {
        WatchPartyClient(apiBaseUrl, clientId = profileId)
    }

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

    val playbackLog = remember(exoPlayer, ruleEngine) {
        ruleEngine?.let { PlaybackDiagnostics(it.diagnostics) }
    }
    DisposableEffect(exoPlayer, playbackLog) {
        playbackLog?.let { exoPlayer.addAnalyticsListener(it) }
        onDispose { playbackLog?.let { exoPlayer.removeAnalyticsListener(it) } }
    }
    var initialOperation by remember(payload) { mutableStateOf(payload.diagnosticOperation) }

    fun currentMedia() = stillSelected() && progress.isCurrent(exoPlayer.currentMediaItem?.localConfiguration?.tag)

    fun loadStreamWithMode(
        url: String,
        referer: String,
        ua: String,
        cookie: String?,
        isHlsHint: Boolean,
        mode: PlaybackRetryMode,
        targetPlayWhenReady: Boolean = true,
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

        // Wrap segmented HLS streams in the 256 MB SimpleCache; use 3-way parallel HTTP Range
        // chunk prefetching for progressive HTTP MP4 streams so per-connection CDN throttling is bypassed.
        val useDiskCache = useHls && !mode.bypassCache
        val dataSourceFactory = if (!useHls && !mode.bypassCache && url.startsWith("http", ignoreCase = true)) {
            KiraMediaCache.buildProgressiveDataSourceFactory(
                context = context,
                userAgent = ua.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
                headers = headers,
            )
        } else {
            KiraMediaCache.buildDataSourceFactory(
                context = context,
                userAgent = ua.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
                headers = headers,
                useDiskCache = useDiskCache,
            )
        }
        activeStreamHeaders = headers.toMap()
        activeStreamUseHls = useHls
        hlsPrefetcher.stop()

        val tag = Any()
        val itemBuilder = MediaItem.Builder().setUri(url).setTag(tag)
        playbackLog?.loading()?.let { itemBuilder.setMediaId(it) }
        if (useHls) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        val mediaItem = itemBuilder.build()
        val errorPolicy = KiraMediaCache.buildLoadErrorHandlingPolicy()
        val mediaSource = if (useHls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(errorPolicy)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(errorPolicy)
                .createMediaSource(mediaItem)
        }
        val opening = progress.open(activeEpisodeId, tag)
        applyProgrammaticMediaLoad(
            player = exoPlayer,
            mediaSource = mediaSource,
            playbackSpeed = playbackSpeed,
            syncController = watchPartySyncController,
            targetPlayWhenReady = targetPlayWhenReady,
            afterStopBeforeSetSource = { exoPlayer.observeFrames(opening) },
        )
    }

    fun loadPureOffline(offlinePayload: io.github.red060324.kirastream.domain.model.AnimeOfflinePayload) {
        activeOfflinePayload = offlinePayload
        playerErrorMsg = null
        isSniffing = false
        isAutoRetrying = false
        isBuffering = true
        activeStreamHeaders = emptyMap()
        activeStreamUseHls = false // Disable online HlsParallelPrefetcher in pure offline mode.
        resolvedStreamUrl = offlinePayload.requestUri
        resolvedIsHls = offlinePayload.isHls
        hlsPrefetcher.stop()

        val tag = Any()
        val dataSourceFactory = OfflinePlaybackPolicy.buildPureOfflineDataSourceFactory(app.offlineAnimeCache)
        val mediaItem = OfflinePlaybackPolicy.buildPureOfflineMediaItem(offlinePayload, tag)
        val mediaSource = if (offlinePayload.isHls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }
        val opening = progress.open(activeEpisodeId, tag)
        applyProgrammaticMediaLoad(
            player = exoPlayer,
            mediaSource = mediaSource,
            playbackSpeed = playbackSpeed,
            syncController = watchPartySyncController,
            targetPlayWhenReady = true,
            afterStopBeforeSetSource = { exoPlayer.observeFrames(opening) },
        )
    }

    // Kazumi-style in-player episode resolution: prioritize completed offline downloads BEFORE sniffing
    LaunchedEffect(payload, selectedRoadIndex, selectedEpisodeIndex, resolveNonce) {
        progress.invalidate(activeEpisodeId)
        val operation = initialOperation ?: ruleEngine?.diagnostics?.begin()
        initialOperation = null
        playbackLog?.select(rule?.name.orEmpty(), operation)
        autoFallbackStep = 0
        isAutoRetrying = false
        activeOfflinePayload = null
        val ep = activeEpisodeObj

        val lookupEpisodeKey = payload.offlineEpisodeId.ifBlank { activeEpisodeId.toString() }
        val completedOffline = if (payload.bgmId > 0L) {
            runCatching {
                app.animeOfflineManager.findCompletedEpisode(payload.bgmId, lookupEpisodeKey)
                    ?: payload.offlineDownloadId?.let { id ->
                        app.offlineDownloadStore.findById(id)
                            ?.takeIf { it.state == io.github.red060324.kirastream.core.domain.model.DownloadState.COMPLETED }
                    }
            }.getOrNull()
        } else {
            null
        }

        when (val route = OfflinePlaybackPolicy.resolveRoute(payload, rule != null && ep != null, completedOffline)) {
            is PlaybackExecutionRoute.PureOffline -> {
                if (!stillSelected()) return@LaunchedEffect
                loadPureOffline(route.payload)
            }
            PlaybackExecutionRoute.OnlineRuleSniff -> {
                val activeRule = rule ?: return@LaunchedEffect
                val activeEp = ep ?: return@LaunchedEffect
                isSniffing = true
                isBuffering = false
                playerErrorMsg = null
                sniffingHint = "正在解析「${activeEp.title}」视频流..."
                hlsPrefetcher.stop()
                exoPlayer.stop()

                val candidate = app.sniffPriorityCoordinator.runForeground {
                    WebViewStreamSniffer.sniff(
                        context = context,
                        episodePageUrl = activeEp.url,
                        rule = activeRule,
                        adBlockerEnabled = adBlockerEnabled,
                        ruleEngine = ruleEngine,
                        operation = operation,
                    )
                }
                if (!stillSelected()) return@LaunchedEffect
                isSniffing = false
                if (candidate is CandidateResult.Found) {
                    val sniffed = candidate.media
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
                    playerErrorMsg = "${candidate.message}，可尝试切换下方线路或重试"
                }
            }
            PlaybackExecutionRoute.OnlineDirectStream -> {
                loadStreamWithMode(
                    url = payload.streamUrl,
                    referer = payload.referer.orEmpty(),
                    ua = payload.userAgent.orEmpty(),
                    cookie = payload.cookie,
                    isHlsHint = payload.isHls,
                    mode = PlaybackRetryMode.DEFAULT,
                )
            }
            PlaybackExecutionRoute.Unavailable -> {
                playerErrorMsg = if (payload.isOfflinePlayback) {
                    OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE
                } else {
                    "未获取到有效播放资源"
                }
            }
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
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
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
            val targetPlaying = resolveWatchPartyRemoteTargetPlaying(
                action = evt.action,
                needSeek = needSeek,
                playWhenReady = exoPlayer.playWhenReady,
                wantsPlay = exoPlayer.wantsPlay(),
            )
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
    DisposableEffect(exoPlayer, progress, connectedRoomCode, resolvedStreamUrl, activeEpisodeId, episode, roadIndex, attempt) {
        fun confirmProgress() {
            if (progress.confirm(exoPlayer.currentPosition, exoPlayer.playbackState == Player.STATE_READY)) {
                gestureHudText = "已为你续播至上次进度"
            }
        }
        val frames = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (!currentMedia()) return
                progress.onRenderedFrame(eventTime.mediaTag(), renderTimeMs, eventTime.eventPlaybackPositionMs)
                confirmProgress()
            }
        }
        val watchPartyListener = createWatchPartyPlayerListener(
            player = exoPlayer,
            syncController = watchPartySyncController,
            isInRoom = { watchPartyClient.connectedRoomCode.value != null },
            sendSync = { action, pos ->
                watchPartyClient.sendSync(action = action, positionMs = pos)
            },
            shouldProcessSeek = { newPosition ->
                currentMedia() && progress.isCurrent(newPosition.mediaItem?.localConfiguration?.tag)
            },
            onBeforeLocalSeekBroadcast = { startMeasurement?.interrupt() },
        )
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!currentMedia()) return
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    PlaybackTrace.finish("就绪")
                    isAutoRetrying = false
                    playerErrorMsg = null
                    // Start 3-way parallel HLS prefetch ONLY for online playback after first frame is ready.
                    if (!isPureOfflineSession && activeStreamUseHls && resolvedStreamUrl.isNotBlank()) {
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
                    val target = progress.requestResume()
                    if (target != null) exoPlayer.seekTo(target) else confirmProgress()
                } else if (playbackState == Player.STATE_ENDED) {
                    val resumeError = progress.onPlaybackEnded()
                    if (resumeError != null) {
                        isAutoRetrying = false
                        playerErrorMsg = resumeError
                        hlsPrefetcher.stop()
                        PlaybackTrace.finish("续播失败")
                        return
                    }
                    val road = roads.getOrNull(selectedRoadIndex)
                    if (autoPlayNext && road != null && selectedEpisodeIndex + 1 < road.episodes.size) {
                        selectedEpisodeIndex += 1
                        gestureHudText = "自动连播下一集..."
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!currentMedia()) return
                val rangeError = progress.rangeError()
                progress.invalidate()
                isBuffering = false
                PlaybackTrace.finish(error.errorCodeName)
                if (isPureOfflineSession) {
                    isAutoRetrying = false
                    playerErrorMsg = OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE
                    return
                }
                val cause = error.cause
                val rangeFailure = generateSequence(cause) { it.cause }.filterIsInstance<RangeFailure>().firstOrNull()
                val httpCode = rangeFailure?.code ?: generateSequence(cause) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode ?: 0
                val fallbackPlayWhenReady = if (watchPartyClient.connectedRoomCode.value != null) {
                    exoPlayer.playWhenReady
                } else {
                    true
                }
                // Silent automatic 2-step smart fallback dispatched outside ListenerSet.flushEvents().
                if (autoFallbackStep == 0 && (httpCode == 403 || httpCode == 401 || httpCode == 400)) {
                    autoFallbackStep = 1
                    isAutoRetrying = true
                    val nextMode = if (resolvedReferer.isBlank()) {
                        PlaybackRetryMode.WITH_PAGE_REFERER
                    } else {
                        PlaybackRetryMode.NO_REFERER
                    }
                    scope.launch {
                        if (stillSelected()) {
                            loadStreamWithMode(
                                url = resolvedStreamUrl,
                                referer = resolvedReferer,
                                ua = resolvedUserAgent,
                                cookie = resolvedCookie,
                                isHlsHint = resolvedIsHls,
                                mode = nextMode,
                                targetPlayWhenReady = fallbackPlayWhenReady,
                            )
                        }
                    }
                    return
                }
                if (autoFallbackStep <= 1 && !activeRetryMode.forceHls && !resolvedIsHls &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                ) {
                    autoFallbackStep = 2
                    isAutoRetrying = true
                    scope.launch {
                        if (stillSelected()) {
                            loadStreamWithMode(
                                url = resolvedStreamUrl,
                                referer = resolvedReferer,
                                ua = resolvedUserAgent,
                                cookie = resolvedCookie,
                                isHlsHint = true,
                                mode = PlaybackRetryMode.FORCE_HLS,
                                targetPlayWhenReady = fallbackPlayWhenReady,
                            )
                        }
                    }
                    return
                }
                if (autoFallbackStep <= 2 && !activeRetryMode.bypassCache &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                ) {
                    autoFallbackStep = 3
                    isAutoRetrying = true
                    scope.launch {
                        if (stillSelected()) {
                            loadStreamWithMode(
                                url = resolvedStreamUrl,
                                referer = resolvedReferer,
                                ua = resolvedUserAgent,
                                cookie = resolvedCookie,
                                isHlsHint = resolvedIsHls,
                                mode = PlaybackRetryMode.BYPASS_CACHE,
                                targetPlayWhenReady = fallbackPlayWhenReady,
                            )
                        }
                    }
                    return
                }

                isAutoRetrying = false
                playerErrorMsg = when {
                    rangeFailure != null && (httpCode == 200 || httpCode == 206 || httpCode == 416) ->
                        rangeError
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

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK || !currentMedia()) return
                if (!progress.isCurrent(newPosition.mediaItem?.localConfiguration?.tag)) return
                exoPlayer.observeFrames(
                    progress.onSeek(oldPosition.positionMs, newPosition.positionMs, roomSync = connectedRoomCode != null),
                )
                if (activeStreamUseHls) {
                    hlsPrefetcher.onSeek(newPosition.positionMs)
                }
                PlaybackTrace.start(if (activeStreamUseHls) "HLS" else "MP4", newPosition.positionMs)
                if (exoPlayer.playbackState == Player.STATE_READY) PlaybackTrace.finish("已就绪")
            }
        }
        exoPlayer.addAnalyticsListener(frames)
        exoPlayer.addListener(watchPartyListener)
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeAnalyticsListener(frames)
            exoPlayer.removeListener(watchPartyListener)
            exoPlayer.removeListener(listener)
        }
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

    // Connect real-time episode danmaku WebSocket & load heatmap (skipped in pure offline mode)
    LaunchedEffect(activeEpisodeId, profileId, isPureOfflineSession) {
        heatmap = null
        scheduledDanmakus.clear()
        loadedBuckets.clear()
        if (isPureOfflineSession) return@LaunchedEffect
        socketClient.connect()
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

    fun positionForSave(): Long? {
        if (!stillSelected() || isSniffing || playerErrorMsg != null) return null
        return progress.positionForSave(exoPlayer.currentMediaItem?.localConfiguration?.tag, exoPlayer.currentPosition)
    }

    fun persistLocalWatchSnapshot() {
        val pos = positionForSave() ?: return
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        if (pos > 1_000L || payload.bgmId > 0L) {
            val (epIdx, epTitle) = OfflinePlaybackPolicy.resolveWatchHistoryEpisode(
                activeOfflinePayload = activeOfflinePayload,
                launchPayload = payload,
                selectedEpisodeIndex = selectedEpisodeIndex,
                activeRoadEpisodeTitle = activeEpisodeObj?.title,
            )
            libraryStore?.recordWatchProgress(
                bgmId = payload.bgmId,
                title = payload.title,
                coverUrl = payload.coverUrl,
                episodeIndex = epIdx,
                episodeTitle = epTitle,
                positionMs = pos,
                durationMs = dur,
                ruleName = rule?.name.orEmpty(),
                detailUrl = payload.detailUrl,
                roadIndex = selectedRoadIndex,
            )
        }
    }

    // Periodic 5-second local persistence + 10-second cloud progress sync (cloud skipped in pure offline mode)
    PlayerCloudSyncEffect(
        activeEpisodeId = activeEpisodeId,
        profileId = profileId,
        isPureOfflineSession = isPureOfflineSession,
        watchRoomCode = payload.watchRoomCode,
        syncRepository = syncRepository,
        syncKey = listOf(exoPlayer, progress, episode, roadIndex, attempt),
        positionForSave = { positionForSave() },
        durationProvider = { exoPlayer.duration.coerceAtLeast(0L) },
        onPersistLocalSnapshot = { persistLocalWatchSnapshot() },
    )

    // 60/120Hz position clock + sharded bucket pre-fetching (skipped in pure offline mode).
    LaunchedEffect(exoPlayer, activeEpisodeId, isPureOfflineSession) {
        while (true) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            currentPositionMs = pos
            if (!isPureOfflineSession) {
                val bucket = DanmakuConstants.bucketForPosition(pos)
                if (loadedBuckets.add(bucket)) {
                    launch {
                        val res = danmakuRepository.getBucket(activeEpisodeId, bucket, null)
                        if (res is CatalogResult.Success) {
                            res.data.forEach { item ->
                                scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
                            }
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

    val saveCurrentProgress by androidx.compose.runtime.rememberUpdatedState { persistLocalWatchSnapshot() }

    // Lifecycle-safe teardown
    DisposableEffect(lifecycleOwner, exoPlayer, watchPartyClient, hlsPrefetcher) {
        val observer = LifecycleEventObserver { _, event ->
            val inPip = activity?.isInPictureInPictureMode == true
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    saveCurrentProgress()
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
            saveCurrentProgress()
            hlsPrefetcher.release()
            lifecycleOwner.lifecycle.removeObserver(observer)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            watchPartyClient.shutdown()
            PlaybackTrace.finish("离开")
            exoPlayer.release()
        }
    }

    val hasNextEpisode = activeRoad != null && selectedEpisodeIndex + 1 < activeRoad.episodes.size

    var isInPipMode by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    var isExitingPlayer by remember { mutableStateOf(false) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    val onWatchPartyReplayFromEnded: () -> Unit = {
        dispatchWatchPartyReplayFromEnded(
            syncController = watchPartySyncController,
            isInRoom = { watchPartyClient.connectedRoomCode.value != null },
            sendSync = { action, pos -> watchPartyClient.sendSync(action = action, positionMs = pos) },
        )
    }
    val handleExitBack: () -> Unit = {
        if (!isExitingPlayer) {
            startMeasurement?.interrupt()
            isExitingPlayer = true
            performWatchPartyExitBack(exoPlayer, watchPartySyncController)
            playerViewRef?.let { view ->
                view.player = null
                view.visibility = android.view.View.GONE
            }
            onBack()
        }
    }
    PlayerWindow(
        activity = activity,
        player = exoPlayer,
        fullscreen = isFullscreen,
        inPip = isInPipMode,
        onReplayFromEnded = onWatchPartyReplayFromEnded,
    ) { isInPipMode = it }
    BackHandler(enabled = isFullscreen && !isInPipMode) { toggleFullscreen() }
    BackHandler(enabled = !isFullscreen && !isInPipMode) {
        if (showPanel) {
            showPanel = false
        } else {
            handleExitBack()
        }
    }
    val videoOnly = isFullscreen || isInPipMode
    val enterPip: () -> Unit = {
        if (activity?.enterPlayerPip(exoPlayer) == true) {
            isInPipMode = true
        } else {
            gestureHudText = "画中画不可用，请检查系统权限"
        }
    }
    val skipIntro: () -> Unit = {
        startMeasurement?.interrupt()
        val target = exoPlayer.currentPosition + 85_000L
        exoPlayer.seekTo(if (exoPlayer.duration > 0) target.coerceAtMost(exoPlayer.duration) else target)
        gestureHudText = "已跳过片头"
    }

    Scaffold(
        topBar = {
            if (!videoOnly) {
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
                        IconButton(onClick = handleExitBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = { PlayerActions(enterPip, skipIntro, { resolveNonce++ }) },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (videoOnly) PaddingValues(0.dp) else innerPadding),
        ) {
            var accumulatedSeekMs by remember { mutableLongStateOf(0L) }
            Box(
                modifier = (if (videoOnly) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f))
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
                                    startMeasurement?.interrupt()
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
                if (!isExitingPlayer) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = exoPlayer
                                useController = false
                                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                                playerViewRef = this
                            }
                        },
                        update = { view ->
                            playerViewRef = view
                            if (view.player !== exoPlayer) {
                                view.player = exoPlayer
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!isInPipMode) {
                    DanmakuOverlay(
                        scheduled = scheduledDanmakus,
                        positionMs = currentPositionMs,
                        visible = danmakuVisible,
                        hideSpoilers = dm.spoilerShieldEnabled,
                        opacity = dm.danmakuOpacity,
                        enabledSources = sources, scale = dm.textScale, area = dm.danmakuAreaFraction,
                        speed = dm.scrollSpeed, modes = dm.visibleModes,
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
                    if (playerErrorMsg == null && !showPanel && !composeMessage) {
                        VideoControls(
                            player = exoPlayer,
                            title = displayTitle,
                            fullscreen = isFullscreen,
                            busy = isBuffering || isSniffing || isAutoRetrying || showDebouncedBuffering,
                            speed = playbackSpeed,
                            danmaku = danmakuVisible,
                            onSpeed = { selected ->
                                playbackSpeed = selected
                                exoPlayer.setPlaybackSpeed(playbackSpeed)
                            },
                            onDanmaku = { danmakuVisible = !danmakuVisible },
                            onSettings = { showPanel = true }, onSend = { composeMessage = true },
                            onPrevious = if (selectedEpisodeIndex > 0) ({ selectedEpisodeIndex-- }) else null,
                            onNext = if (hasNextEpisode) ({ selectedEpisodeIndex += 1 }) else null,
                            onFullscreen = { toggleFullscreen() },
                            onPip = enterPip,
                            onSkip = skipIntro,
                            onRetry = { resolveNonce++ },
                            onReplayFromEnded = onWatchPartyReplayFromEnded,
                        )
                    } else if (isFullscreen && playerErrorMsg != null) {
                        IconButton(onClick = { toggleFullscreen() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "退出全屏", tint = Color.White)
                        }
                    }
                }
            }

            if (!videoOnly) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Surface(onClick = { composeMessage = true }, modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(24.dp),color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text("发一条弹幕吧…", Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { showPanel = true }) { Icon(Icons.Default.Tune, "弹幕设置") }
                    }
                    PrimaryTabRow(selectedTabIndex = activeTab.ordinal) {
                        PlayerPanelTab.entries.forEach { tab ->
                            Tab(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                text = {
                                    val label = when (tab) {
                                        PlayerPanelTab.EPISODES -> "选集"
                                        PlayerPanelTab.WATCH_PARTY -> when {
                                            connectedRoomCode == null -> "一起看"
                                            isPartyReconnecting -> "重连中…"
                                            else -> "一起看 ($partyOnlineCount)"
                                        }
                                    }
                                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                            )
                        }
                    }

                    when (activeTab) {
                        PlayerPanelTab.EPISODES -> {
                            val episodes = activeRoad?.episodes.orEmpty()
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (episodes.isEmpty()) "当前视频没有选集" else "共 ${episodes.size} 集",
                                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                if (roads.size > 1) {
                                    var open by remember { mutableStateOf(false) }
                                    Box {
                                        TextButton(onClick = { open = true }) {
                                            Text("线路 ${selectedRoadIndex + 1}")
                                            Icon(Icons.Default.KeyboardArrowDown, "切换线路")
                                        }
                                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                            roads.forEachIndexed { idx, road ->
                                                DropdownMenuItem(
                                                    text = { Text("线路 ${idx + 1} · ${road.episodes.size} 集") },
                                                    enabled = road.episodes.isNotEmpty(),
                                                    onClick = {
                                                        open = false
                                                        selectedRoadIndex = idx
                                                        selectedEpisodeIndex = road.episodes.indices.singleOrNull { i ->
                                                            io.github.red060324.kirastream.domain.model.resolveEpisode(
                                                                payload.bgmId, road.episodes[i].title, i, payload.catalogEpisodes
                                                            ).key == activeEpisodeId
                                                        } ?: selectedEpisodeIndex.coerceAtMost(road.episodes.lastIndex)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                itemsIndexed(episodes) { idx, ep ->
                                    val isCurrent = idx == selectedEpisodeIndex
                                    val colors = MaterialTheme.colorScheme
                                    Surface(
                                        onClick = { if (isCurrent) resolveNonce++ else selectedEpisodeIndex = idx },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isCurrent) colors.primary else colors.surfaceContainerHigh,
                                        contentColor = if (isCurrent) colors.onPrimary else colors.onSurface,
                                    ) {
                                        Box(Modifier.height(48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                                            Text(ep.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelLarge)
                                        }
                                    }
                                }
                            }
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
                                                            isPlaying = resolveWatchPartyCreateRoomPlaying(exoPlayer),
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
                                                    saveCurrentProgress()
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

    if (showPanel && !isInPipMode) {
        val close = { showPanel = false }
        val panel: @Composable () -> Unit = {
            DanmakuPanel(store, danmakuVisible, { danmakuVisible = it }, close, heatmap)
        }
        if (isFullscreen) {
            BackHandler { close() }
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.matchParentSize().clickable(
                    interactionSource = null, indication = null, onClickLabel = "关闭设置", onClick = close
                ))
                Surface(Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(min = 286.dp,max = 358.dp)
                    .fillMaxWidth(.37f),color = Color(0xF5101929),contentColor = Color.White) {
                    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xff82ceff))) {
                        Box(Modifier.displayCutoutPadding()) { panel() }
                    }
                }
            }
        } else {
            ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                panel()
            }
        }
    }
    if (composeMessage && !isInPipMode) {
        AlertDialog(onDismissRequest = { composeMessage = false },
            title = { Text("发送弹幕") },
            text = { OutlinedTextField(danmakuInput, { danmakuInput = it.take(120) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = danmakuInput.isNotBlank(), onClick = {
                    val text = danmakuInput.trim()
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    composeMessage = false
                    danmakuInput = ""
                    scope.launch { danmakuRepository.sendDanmaku(episodeId = activeEpisodeId, timeMs = pos, content = text) }
                }) { Text("发送") }
            },
            dismissButton = { TextButton(onClick = { composeMessage = false }) { Text("取消") } })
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
