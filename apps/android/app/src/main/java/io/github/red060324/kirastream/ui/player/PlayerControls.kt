package io.github.red060324.kirastream.ui.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import java.util.Locale

internal fun Player.togglePlayback(onReplayFromEnded: (() -> Unit)? = null) {
    if (playbackState == Player.STATE_ENDED) {
        val alreadyPlayWhenReady = playWhenReady
        seekTo(0L)
        play()
        if (alreadyPlayWhenReady) {
            onReplayFromEnded?.invoke()
        }
    } else if (playWhenReady) {
        pause()
    } else {
        play()
    }
}

private fun pipParams(activity: ComponentActivity, playing: Boolean): PictureInPictureParams {
    val label = if (playing) "暂停" else "播放"
    val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
    val intent = Intent(activity.packageName + ".PIP_TOGGLE").setPackage(activity.packageName)
    val action = RemoteAction(
        AndroidIcon.createWithResource(activity, icon), label, label,
        PendingIntent.getBroadcast(activity, 0, intent, PendingIntent.FLAG_IMMUTABLE),
    )
    return PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setActions(listOf(action))
        .apply { if (Build.VERSION.SDK_INT >= 31) setSeamlessResizeEnabled(true) }
        .build()
}

@Composable
internal fun PlayerWindow(
    activity: ComponentActivity?,
    player: Player,
    fullscreen: Boolean,
    inPip: Boolean,
    onReplayFromEnded: (() -> Unit)? = null,
    onPip: (Boolean) -> Unit,
) {
    if (activity == null) return
    val currentOnPip by rememberUpdatedState(onPip)
    val currentOnReplayFromEnded by rememberUpdatedState(onReplayFromEnded)
    DisposableEffect(activity, fullscreen && !inPip) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val oldBehavior = controller.systemBarsBehavior
        val immersive = fullscreen && !inPip
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (immersive) {
                controller.systemBarsBehavior = oldBehavior
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    DisposableEffect(activity, player) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { currentOnPip(it.isInPictureInPictureMode) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (activity.isInPictureInPictureMode) player.togglePlayback(currentOnReplayFromEnded)
            }
        }
        val playback = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (activity.isInPictureInPictureMode &&
                    events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)
                ) {
                    runCatching { activity.setPictureInPictureParams(pipParams(activity, player.wantsPlay())) }
                }
            }
        }
        ContextCompat.registerReceiver(activity, receiver, IntentFilter(activity.packageName + ".PIP_TOGGLE"),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        activity.addOnPictureInPictureModeChangedListener(listener)
        player.addListener(playback)
        onDispose {
            player.removeListener(playback)
            activity.removeOnPictureInPictureModeChangedListener(listener)
            activity.unregisterReceiver(receiver)
        }
    }
}

internal fun Player.wantsPlay() = playWhenReady && playbackState != Player.STATE_ENDED

internal fun ComponentActivity.enterPlayerPip(player: Player) = runCatching {
    enterPictureInPictureMode(pipParams(this, player.wantsPlay()))
}.getOrDefault(false)

@Composable
internal fun PlayerActions(onPip: () -> Unit, onSkip: () -> Unit, onRetry: () -> Unit, onMenu: (Boolean) -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    fun menu(value: Boolean) {
        open = value
        onMenu(value)
    }
    IconButton(onClick = onPip) { Icon(Icons.Default.PictureInPictureAlt, "画中画") }
    Box {
        IconButton(onClick = { menu(true) }) { Icon(Icons.Default.MoreVert, "更多") }
        DropdownMenu(expanded = open, onDismissRequest = { menu(false) }) {
            DropdownMenuItem(text = { Text("跳过片头 (85s)") }, onClick = { menu(false); onSkip() })
            DropdownMenuItem(text = { Text("重试当前集") }, onClick = { menu(false); onRetry() })
        }
    }
}

internal fun playerClock(ms: Long): String {
    val s = ms.coerceAtLeast(0L) / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoControls(
    player: Player, title: String, fullscreen: Boolean, busy: Boolean,
    speed: Float, danmaku: Boolean, onSpeed: (Float) -> Unit, onDanmaku: () -> Unit,
    onSettings: () -> Unit, onSend: () -> Unit,
    onPrevious: (() -> Unit)?, onNext: (() -> Unit)?, onFullscreen: () -> Unit,
    onPip: () -> Unit, onSkip: () -> Unit, onRetry: () -> Unit,
    onReplayFromEnded: (() -> Unit)? = null,
) {
    var visible by remember(fullscreen) { mutableStateOf(!fullscreen) }
    var revision by remember { mutableIntStateOf(0) }
    var speedOpen by remember(fullscreen) { mutableStateOf(false) }
    var menuOpen by remember(fullscreen) { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Float?>(null) }
    var playing by remember { mutableStateOf(player.wantsPlay()) }
    var duration by remember { mutableLongStateOf(player.duration.coerceAtLeast(0L)) }
    var position by remember { mutableLongStateOf(0L) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = player.wantsPlay()
                duration = player.duration.coerceAtLeast(0L)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(visible, revision, menuOpen, speedOpen, preview != null, busy, fullscreen) {
        if (visible && !menuOpen && !speedOpen && preview == null && !busy) {
            delay(3500)
            visible = false
        }
    }
    LaunchedEffect(visible, player) {
        while (visible) {
            position = player.currentPosition.coerceAtLeast(0L)
            delay(250)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().clickable(
            interactionSource = null, indication = null, onClickLabel = "切换播放控件",
        ) { visible = !visible })
        var top by remember(fullscreen) { mutableIntStateOf(0) }
        var bottom by remember(fullscreen) { mutableIntStateOf(0) }
        val shift by animateIntAsState(if (visible) (top-bottom)/2 else 0, label = "playOffset")
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.fillMaxSize().displayCutoutPadding()) {
                    if (fullscreen) {
                        Row(Modifier.fillMaxWidth().onSizeChanged { top = it.height }.background(Brush.verticalGradient(listOf(Color.Black.copy(.75f), Color.Transparent))),
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onFullscreen) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "退出全屏") }
                            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            PlayerActions(onPip, onSkip, onRetry) { menuOpen = it }
                        }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottom = it.height }
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.86f))))
                        .padding(horizontal = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val current = preview?.let { (it * duration).toLong() } ?: position
                            Text(playerClock(current), style = MaterialTheme.typography.labelSmall)
                            Slider(
                                value = preview ?: (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f),
                                onValueChange = { preview = it },
                                enabled = duration > 0,
                                modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(32.dp),
                                thumb = {
                                    Spacer(Modifier.size(16.dp))
                                },
                                track = { slider ->
                                    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                                        val mid = size.height / 2
                                        val end = androidx.compose.ui.geometry.Offset(slider.value * size.width, mid)
                                        val start = androidx.compose.ui.geometry.Offset(0f, mid)
                                        drawLine(Color.White.copy(.35f), start, androidx.compose.ui.geometry.Offset(size.width, mid), 4.dp.toPx())
                                        drawLine(Color(0xFF72C6FF), start, end, 4.dp.toPx())
                                        drawCircle(Color.White, (if (preview == null) 6.dp else 8.dp).toPx(), end)
                                    }
                                },
                                onValueChangeFinished = {
                                    preview?.let {
                                        position = (duration * it.toDouble()).toLong()
                                        player.seekTo(position)
                                    }
                                    preview = null
                                },
                            )
                            Text(playerClock(duration), style = MaterialTheme.typography.labelSmall)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onPrevious != null || onNext != null) {
                                IconButton(enabled = onPrevious != null, onClick = { revision++; onPrevious?.invoke() }) {
                                    Icon(Icons.Default.SkipPrevious, "上一集", tint = Color.White.copy(if (onPrevious == null) .38f else 1f))
                                }
                                IconButton(enabled = onNext != null, onClick = { revision++; onNext?.invoke() }) {
                                    Icon(Icons.Default.SkipNext, "下一集", tint = Color.White.copy(if (onNext == null) .38f else 1f))
                                }
                            }
                            if (fullscreen) TextButton(onClick = onSend) { Text("发弹幕", color=Color.White) }
                            Spacer(Modifier.weight(1f))
                            if (fullscreen) IconButton(onClick = onSettings) {
                                Icon(Icons.Default.Tune, "弹幕设置")
                            }
                            IconButton(onClick = { revision++; onDanmaku() }) {
                                Icon(if (danmaku) Icons.Default.Subtitles else Icons.Default.SubtitlesOff,
                                    if (danmaku) "关闭弹幕" else "打开弹幕")
                            }
                            Box {
                                TextButton(onClick = { if (!menuOpen) speedOpen = true }) {
                                    Text("${speed}×", color = Color.White)
                                }
                                DropdownMenu(expanded = speedOpen, onDismissRequest = { speedOpen = false }) {
                                    PLAYER_SPEEDS.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text("${option}×") },
                                            trailingIcon = { if (speed == option) Text("✓") },
                                            onClick = {
                                                speedOpen = false
                                                selectedSpeed(speed, option)?.let(onSpeed)
                                            },
                                        )
                                    }
                                }
                            }
                            IconButton(onClick = onFullscreen) {
                                Icon(if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                    if (fullscreen) "退出全屏" else "全屏")
                            }
                        }
                    }
                }
            }
        }
        if (!busy && (visible || !playing)) {
            IconButton(onClick = { revision++; player.togglePlayback(onReplayFromEnded) },
                modifier = Modifier.align(Alignment.Center).offset { IntOffset(0, shift) }
                    .background(Color.Black.copy(.48f), CircleShape)) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (playing) "暂停" else "播放", Modifier.size(32.dp), tint = Color.White)
            }
        }
    }
}

internal fun selectedSpeed(current: Float, choice: Float?): Float? =
    choice?.takeIf { it != current && it in PLAYER_SPEEDS }
