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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.red060324.kirastream.data.remote.CreateWatchPartyRequestDto
import io.github.red060324.kirastream.data.remote.DanmakuSocketClient
import io.github.red060324.kirastream.data.remote.WatchPartyClient
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuConstants
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.calendar.extractRoomCodeFromInput
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuHeatmapBar
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuOverlay
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuTrackScheduler
import io.github.red060324.kirastream.ui.player.danmaku.ScheduledDanmaku
import io.github.red060324.kirastream.ui.theme.KiraAmber
import io.github.red060324.kirastream.ui.theme.KiraIndigoLight
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val PLAYER_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private enum class PlayerPanelTab { DANMAKU, WATCH_PARTY }

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    episodeId: Long,
    streamUrl: String,
    title: String,
    refererHeader: String? = null,
    userAgentHeader: String? = null,
    initialWatchRoomCode: String? = null,
    defaultPlaybackSpeed: Float = 1.0f,
    danmakuOpacity: Float = 0.9f,
    apiBaseUrl: String,
    profileId: String,
    danmakuRepository: DanmakuRepository,
    syncRepository: SyncRepository,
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

    val scheduler = remember { DanmakuTrackScheduler() }
    val scheduledDanmakus = remember { mutableStateListOf<ScheduledDanmaku>() }
    val loadedBuckets = remember { mutableSetOf<Int>() }
    var heatmap by remember { mutableStateOf<DanmakuHeatmap?>(null) }
    var danmakuVisible by remember { mutableStateOf(true) }
    var hideSpoilers by remember { mutableStateOf(true) }
    var isFullscreen by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(defaultPlaybackSpeed) }
    var danmakuInput by remember { mutableStateOf("") }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var syncVersion by remember { mutableLongStateOf(0L) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var suppressSyncUntilMs by remember { mutableLongStateOf(0L) }

    var activeTab by remember(initialWatchRoomCode) {
        mutableStateOf(
            if (!initialWatchRoomCode.isNullOrBlank()) PlayerPanelTab.WATCH_PARTY else PlayerPanelTab.DANMAKU,
        )
    }
    var joinCodeInput by remember { mutableStateOf("") }
    var chatInput by remember { mutableStateOf("") }
    var lastShareText by remember { mutableStateOf<String?>(null) }
    var partyErrorMsg by remember { mutableStateOf<String?>(null) }

    val socketClient = remember(apiBaseUrl, episodeId) {
        DanmakuSocketClient(apiBaseUrl, episodeId)
    }
    val watchPartyClient = remember(apiBaseUrl) {
        WatchPartyClient(apiBaseUrl)
    }

    val danmakuOnlineCount by socketClient.onlineCount.collectAsStateWithLifecycle()
    val connectedRoomCode by watchPartyClient.connectedRoomCode.collectAsStateWithLifecycle()
    val partyOnlineCount by watchPartyClient.onlineCount.collectAsStateWithLifecycle()
    val partyMembers by watchPartyClient.members.collectAsStateWithLifecycle()
    val partyMessages by watchPartyClient.messages.collectAsStateWithLifecycle()
    val chatListState = rememberLazyListState()

    val exoPlayer = remember(streamUrl, refererHeader, userAgentHeader) {
        val httpFactory = DefaultHttpDataSource.Factory().apply {
            setAllowCrossProtocolRedirects(true)
            if (!userAgentHeader.isNullOrBlank()) {
                setUserAgent(userAgentHeader)
            }
            if (!refererHeader.isNullOrBlank()) {
                setDefaultRequestProperties(mapOf("Referer" to refererHeader))
            }
        }
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                if (streamUrl.isNotBlank()) {
                    setMediaItem(MediaItem.fromUri(streamUrl))
                    setPlaybackSpeed(playbackSpeed)
                    prepare()
                    playWhenReady = true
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
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Auto-connect to private Watch Party room if opened via deep link / room code
    LaunchedEffect(initialWatchRoomCode) {
        val code = initialWatchRoomCode?.trim()?.uppercase()
        if (!code.isNullOrEmpty()) {
            val base = apiBaseUrl.trimEnd('/')
            val shareUrl = "$base/api/v1/watch-party/join?room=$code"
            lastShareText = "来 KiraStream 和我一起看《$title》！\n点击链接直达：$shareUrl\n（或打开 App 输入房间号：$code）"
            watchPartyClient.connectRoom(code, myNickname)
        }
    }

    // Align local player immediately when initial room_state arrives
    LaunchedEffect(watchPartyClient, exoPlayer) {
        watchPartyClient.initialRoomState.collect { roomState ->
            suppressSyncUntilMs = System.currentTimeMillis() + 1_200L
            if (roomState.positionMs > 1_000L && abs(exoPlayer.currentPosition - roomState.positionMs) > 1_500L) {
                exoPlayer.seekTo(roomState.positionMs)
            }
            if (roomState.isPlaying) {
                exoPlayer.play()
            } else {
                exoPlayer.pause()
            }
            gestureHudText = "已同步至房主进度"
        }
    }

    // Receive real-time play / pause / seek sync frames from private Watch Party room peers
    LaunchedEffect(watchPartyClient, exoPlayer) {
        watchPartyClient.syncEvents.collect { evt ->
            suppressSyncUntilMs = System.currentTimeMillis() + 900L
            val localPos = exoPlayer.currentPosition.coerceAtLeast(0L)
            if (abs(localPos - evt.positionMs) > 1_500L || evt.action == "seek") {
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

    // Broadcast local play/pause changes when inside a private Watch Party room
    DisposableEffect(exoPlayer, connectedRoomCode) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (connectedRoomCode == null) return
                val now = System.currentTimeMillis()
                if (now < suppressSyncUntilMs) return
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                watchPartyClient.sendSync(
                    action = if (isPlaying) "play" else "pause",
                    positionMs = pos,
                )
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

    // Connect real-time episode danmaku WebSocket, restore cloud progress (when not joining someone's party) & load heatmap.
    LaunchedEffect(episodeId, profileId) {
        socketClient.connect()
        if (initialWatchRoomCode.isNullOrBlank()) {
            val savedProgress = syncRepository.getProgress(episodeId, profileId)
            if (savedProgress != null) {
                syncVersion = savedProgress.version
                if (savedProgress.positionMs > 3_000L) {
                    exoPlayer.seekTo(savedProgress.positionMs)
                }
            }
        }
        val hmRes = danmakuRepository.getHeatmap(episodeId)
        if (hmRes is CatalogResult.Success) {
            heatmap = hmRes.data
        }
        socketClient.incoming.collect { item ->
            scheduler.scheduleOne(item)?.let { scheduledDanmakus.add(it) }
        }
    }

    // Periodic 10-second optimistic-lock progress sync to Go cloud backend.
    LaunchedEffect(exoPlayer, episodeId, profileId) {
        while (true) {
            delay(10_000L)
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val dur = exoPlayer.duration.coerceAtLeast(0L)
            if (pos > 0L) {
                val updated = syncRepository.saveProgress(
                    episodeId = episodeId,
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

    // 60/120Hz position clock + sharded bucket pre-fetching.
    LaunchedEffect(exoPlayer, episodeId) {
        while (true) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            currentPositionMs = pos
            val bucket = DanmakuConstants.bucketForPosition(pos)
            if (loadedBuckets.add(bucket)) {
                launch {
                    val res = danmakuRepository.getBucket(episodeId, bucket)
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

    // Lifecycle-safe teardown
    DisposableEffect(lifecycleOwner, exoPlayer, socketClient, watchPartyClient) {
        val observer = LifecycleEventObserver { _, event ->
            val inPip = activity?.isInPictureInPictureMode == true
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    if (!inPip) exoPlayer.pause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            socketClient.close()
            watchPartyClient.shutdown()
            exoPlayer.release()
        }
    }

    Scaffold(
        topBar = {
            if (!isFullscreen) {
                TopAppBar(
                    title = { Text(title, maxLines = 1) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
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
                                    if (connectedRoomCode != null) {
                                        watchPartyClient.sendSync("seek", target)
                                    }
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
                    modifier = Modifier.fillMaxSize(),
                )
                gestureHudText?.let { hud ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xB3000000))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(hud, color = Color.White, style = MaterialTheme.typography.titleSmall)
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
                        FilterChip(
                            selected = activeTab == PlayerPanelTab.DANMAKU,
                            onClick = { activeTab = PlayerPanelTab.DANMAKU },
                            label = { Text("弹幕 ($danmakuOnlineCount)") },
                        )
                        FilterChip(
                            selected = activeTab == PlayerPanelTab.WATCH_PARTY,
                            onClick = { activeTab = PlayerPanelTab.WATCH_PARTY },
                            leadingIcon = { Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = {
                                Text(
                                    if (connectedRoomCode != null) {
                                        "一起看 $connectedRoomCode ($partyOnlineCount)"
                                    } else {
                                        "一起看房间"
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
                        FilterChip(
                            selected = hideSpoilers,
                            onClick = { hideSpoilers = !hideSpoilers },
                            label = { Text(if (hideSpoilers) "防剧透" else "剧透开") },
                        )
                    }

                    if (activeTab == PlayerPanelTab.DANMAKU) {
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
                                            episodeId = episodeId,
                                            timeMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                                            content = text,
                                        )
                                    }
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送弹幕")
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    } else {
                        // Private Shareable Watch Party Room & Real-Time Chat Panel
                        if (connectedRoomCode == null) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "异地一起看 · 私密语音/文字聊天房",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "创建私密房间后一键分享链接给好友，好友点击链接（或输入 6 位房间号）即可直接跳转到当前剧集，与你同步播放/暂停/拖动进度并实时聊天。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = KiraTextMuted,
                                    )
                                    partyErrorMsg?.let { err ->
                                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                    Button(
                                        onClick = {
                                            partyErrorMsg = null
                                            scope.launch {
                                                watchPartyClient.createRoom(
                                                    CreateWatchPartyRequestDto(
                                                        hostName = myNickname,
                                                        episodeId = episodeId,
                                                        title = title,
                                                        streamUrl = streamUrl,
                                                        referer = refererHeader.orEmpty(),
                                                        userAgent = userAgentHeader.orEmpty(),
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
                                        Text("创建房间并分享邀请链接")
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
                            // Active Room Header + Real-Time Chat Stream + Chat Input
                            Card(
                                colors = CardDefaults.cardColors(containerColor = KiraSurface),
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
                                        Text(
                                            text = "房间号 $connectedRoomCode · 在线 $partyOnlineCount 人",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = KiraAmber,
                                        )
                                        if (partyMembers.isNotEmpty()) {
                                            Text(
                                                text = "成员：${partyMembers.joinToString("、")}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = KiraTextMuted,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Row {
                                        TextButton(
                                            onClick = {
                                                val code = connectedRoomCode ?: return@TextButton
                                                val text = lastShareText
                                                    ?: "来 KiraStream 和我一起看《$title》！\n点击链接直达：${apiBaseUrl.trimEnd('/')}/api/v1/watch-party/join?room=$code\n（房间号：$code）"
                                                shareInviteText(text)
                                            },
                                        ) {
                                            Text("邀请")
                                        }
                                        TextButton(onClick = { watchPartyClient.disconnectRoom() }) {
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
                                    .background(KiraSurface)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(partyMessages, key = { "${it.id}-${it.createdAt}-${it.content}" }) { msg ->
                                    if (msg.kind == "system") {
                                        Text(
                                            text = "✦ ${msg.content}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = KiraTextMuted,
                                        )
                                    } else {
                                        Row(verticalAlignment = Alignment.Top) {
                                            Text(
                                                text = "${msg.sender}：",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (msg.sender == myNickname) KiraAmber else KiraIndigoLight,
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
