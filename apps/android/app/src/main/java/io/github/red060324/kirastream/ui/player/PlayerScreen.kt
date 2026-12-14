package io.github.red060324.kirastream.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.red060324.kirastream.data.remote.DanmakuSocketClient
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuConstants
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuHeatmapBar
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuOverlay
import io.github.red060324.kirastream.ui.player.danmaku.DanmakuTrackScheduler
import io.github.red060324.kirastream.ui.player.danmaku.ScheduledDanmaku
import io.github.red060324.kirastream.ui.theme.KiraTextMuted
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val PLAYER_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    episodeId: Long,
    streamUrl: String,
    title: String,
    refererHeader: String? = null,
    userAgentHeader: String? = null,
    defaultPlaybackSpeed: Float = 1.0f,
    danmakuOpacity: Float = 0.9f,
    apiBaseUrl: String,
    profileId: String,
    danmakuRepository: DanmakuRepository,
    syncRepository: SyncRepository,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val scheduler = remember { DanmakuTrackScheduler() }
    val scheduledDanmakus = remember { mutableStateListOf<ScheduledDanmaku>() }
    val loadedBuckets = remember { mutableSetOf<Int>() }
    var heatmap by remember { mutableStateOf<DanmakuHeatmap?>(null) }
    var danmakuVisible by remember { mutableStateOf(true) }
    var hideSpoilers by remember { mutableStateOf(true) }
    var playbackSpeed by remember { mutableFloatStateOf(defaultPlaybackSpeed) }
    var danmakuInput by remember { mutableStateOf("") }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var syncVersion by remember { mutableLongStateOf(0L) }

    val socketClient = remember(apiBaseUrl, episodeId) {
        DanmakuSocketClient(apiBaseUrl, episodeId)
    }
    val onlineCount by socketClient.onlineCount.collectAsStateWithLifecycle()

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
                setMediaItem(MediaItem.fromUri(streamUrl))
                setPlaybackSpeed(playbackSpeed)
                prepare()
                playWhenReady = true
            }
    }

    // Connect real-time episode WebSocket, restore cloud progress & load heatmap.
    LaunchedEffect(episodeId, profileId) {
        socketClient.connect()
        val savedProgress = syncRepository.getProgress(episodeId, profileId)
        if (savedProgress != null) {
            syncVersion = savedProgress.version
            if (savedProgress.positionMs > 3_000L) {
                exoPlayer.seekTo(savedProgress.positionMs)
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

    // Lifecycle-safe teardown: pause on background (unless in PiP), release decoder & WS on dispose.
    DisposableEffect(lifecycleOwner, exoPlayer, socketClient) {
        val observer = LifecycleEventObserver { _, event ->
            val activity = context as? Activity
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
            socketClient.close()
            exoPlayer.release()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val activity = context as? Activity ?: return@IconButton
                            val params = PictureInPictureParams.Builder()
                                .setAspectRatio(Rational(16, 9))
                                .build()
                            activity.enterPictureInPictureMode(params)
                        },
                    ) {
                        Icon(Icons.Default.PictureInPictureAlt, contentDescription = "画中画")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black),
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
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "高能弹幕分布 · 当前在线 $onlineCount 人",
                        style = MaterialTheme.typography.labelMedium,
                        color = KiraTextMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            selected = hideSpoilers,
                            onClick = { hideSpoilers = !hideSpoilers },
                            label = { Text(if (hideSpoilers) "防剧透" else "剧透开") },
                        )
                        FilterChip(
                            selected = danmakuVisible,
                            onClick = { danmakuVisible = !danmakuVisible },
                            label = { Text(if (danmakuVisible) "弹幕" else "弹幕关") },
                        )
                    }
                }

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
            }
        }
    }
}
