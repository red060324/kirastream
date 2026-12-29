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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
    wantsPlayOverride: (() -> Boolean)? = null,
    onPipTogglePlayback: (() -> Unit)? = null,
    onReplayFromEnded: (() -> Unit)? = null,
    onPip: (Boolean) -> Unit,
) {
    if (activity == null) return
    val currentOnPip by rememberUpdatedState(onPip)
    val latestWantsPlay by rememberUpdatedState(wantsPlayOverride)
    val latestPipToggle by rememberUpdatedState(onPipTogglePlayback)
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
                if (activity.isInPictureInPictureMode) {
                    latestPipToggle?.invoke() ?: player.togglePlayback(currentOnReplayFromEnded)
                }
            }
        }
        val playback = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (activity.isInPictureInPictureMode &&
                    events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)
                ) {
                    val playing = latestWantsPlay?.invoke() ?: player.wantsPlay()
                    runCatching { activity.setPictureInPictureParams(pipParams(activity, playing)) }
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

internal fun ComponentActivity.enterPlayerPip(
    player: Player,
    wantsPlay: Boolean = player.wantsPlay(),
) = runCatching {
    enterPictureInPictureMode(pipParams(this, wantsPlay))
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
    player: Player,
    title: String,
    fullscreen: Boolean,
    busy: Boolean,
    speed: Float,
    danmaku: Boolean,
    requestSerial: Long = 0L,
    canDoubleTapSeek: Boolean = true,
    canHoldSpeed: Boolean = false,
    gestureInterruptKey: Any = Unit,
    visibleOverride: Boolean? = null,
    onVisibleChanged: ((Boolean) -> Unit)? = null,
    onMenuVisibilityChanged: ((Boolean) -> Unit)? = null,
    onSpeed: (Float) -> Unit,
    onDanmaku: () -> Unit,
    onSettings: () -> Unit,
    onSend: () -> Unit,
    onEpisodes: (() -> Unit)? = null,
    onLock: (() -> Unit)? = null,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onFullscreen: () -> Unit,
    onPip: () -> Unit,
    onSkip: () -> Unit,
    onRetry: () -> Unit,
    onReplayFromEnded: (() -> Unit)? = null,
    onSeek: (Long) -> Unit = { player.seekTo(it) },
    onTogglePlayback: (() -> Unit)? = null,
    onDoubleTapSeek: (TapZone) -> Unit = {},
    onHoldSpeedStart: (Long, Long) -> Boolean = { _, _ -> false },
    onHoldSpeedEnd: (Long) -> Unit = {},
    onHorizontalDragDelta: (Long) -> Unit = {},
    onHorizontalDragCommit: (Long, Long) -> Unit = { _, _ -> },
    onHorizontalDragCancel: () -> Unit = {},
    onVerticalDrag: (Boolean, Float, Float) -> Unit = { _, _, _ -> },
) {
    var internalVisible by remember(fullscreen) { mutableStateOf(!fullscreen) }
    val visible = visibleOverride ?: internalVisible
    fun setVisible(next: Boolean) {
        internalVisible = next
        onVisibleChanged?.invoke(next)
    }

    var revision by remember { mutableIntStateOf(0) }
    var speedOpen by remember(fullscreen, requestSerial) { mutableStateOf(false) }
    var menuOpen by remember(fullscreen, requestSerial) { mutableStateOf(false) }
    val anyMenuOpen = menuOpen || speedOpen
    LaunchedEffect(anyMenuOpen) { onMenuVisibilityChanged?.invoke(anyMenuOpen) }

    val sliderSession = remember(requestSerial, fullscreen) { SliderPreviewSession() }
    var previewFraction by remember(requestSerial, fullscreen) { mutableStateOf<Float?>(null) }
    var previewTargetMs by remember(requestSerial, fullscreen) { mutableStateOf<Long?>(null) }
    var playing by remember { mutableStateOf(player.wantsPlay()) }
    var duration by remember { mutableLongStateOf(player.duration.coerceAtLeast(0L)) }
    var position by remember { mutableLongStateOf(player.currentPosition.coerceAtLeast(0L)) }

    fun syncSliderState() {
        previewFraction = sliderSession.previewFraction
        previewTargetMs = sliderSession.previewTargetMs
    }

    fun commitSliderSeek(targetMs: Long) {
        syncSliderState()
        position = targetMs
        onSeek(targetMs)
    }

    DisposableEffect(sliderSession, requestSerial, fullscreen) {
        onDispose {
            sliderSession.invalidate()
            syncSliderState()
        }
    }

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
    LaunchedEffect(visible, revision, menuOpen, speedOpen, previewTargetMs != null, busy, fullscreen) {
        if (visible && !menuOpen && !speedOpen && previewTargetMs == null && !busy) {
            delay(3500)
            setVisible(false)
        }
    }
    LaunchedEffect(visible, player) {
        while (visible) {
            position = player.currentPosition.coerceAtLeast(0L)
            delay(250)
        }
    }

    val latestVisible by rememberUpdatedState(visible)
    val latestSetVisible by rememberUpdatedState(::setVisible)
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTapSeek)
    val latestOnHoldStart by rememberUpdatedState(onHoldSpeedStart)
    val latestOnHoldEnd by rememberUpdatedState(onHoldSpeedEnd)
    val latestOnHDragDelta by rememberUpdatedState(onHorizontalDragDelta)
    val latestOnHDragCommit by rememberUpdatedState(onHorizontalDragCommit)
    val latestOnHDragCancel by rememberUpdatedState(onHorizontalDragCancel)
    val latestOnVDrag by rememberUpdatedState(onVerticalDrag)

    val gestureCallbacks = remember {
        object : PlayerGestureCallbacks {
            override fun onToggleControls() {
                latestSetVisible(!latestVisible)
            }
            override fun onDoubleTapSeek(zone: TapZone) = latestOnDoubleTap(zone)
            override fun onHoldSpeedStart(pressId: Long, requestSerial: Long): Boolean =
                latestOnHoldStart(pressId, requestSerial)
            override fun onHoldSpeedEnd(pressId: Long) = latestOnHoldEnd(pressId)
            override fun onHorizontalDragDelta(accumulatedSeekMs: Long) = latestOnHDragDelta(accumulatedSeekMs)
            override fun onHorizontalDragCommit(accumulatedSeekMs: Long, requestSerial: Long) =
                latestOnHDragCommit(accumulatedSeekMs, requestSerial)
            override fun onHorizontalDragCancel() = latestOnHDragCancel()
            override fun onVerticalDrag(isLeftHalf: Boolean, dragDeltaY: Float, viewportHeight: Float) =
                latestOnVDrag(isLeftHalf, dragDeltaY, viewportHeight)
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Unified blank-surface gesture backdrop sits beneath chrome and center button.
        PlayerGestureBackdrop(
            requestSerial = requestSerial,
            canDoubleTapSeek = canDoubleTapSeek && !anyMenuOpen,
            canHoldSpeed = canHoldSpeed && !anyMenuOpen,
            interruptKey = Triple(gestureInterruptKey, anyMenuOpen, fullscreen),
            callbacks = gestureCallbacks,
            modifier = Modifier.matchParentSize(),
        )
        var top by remember(fullscreen) { mutableIntStateOf(0) }
        var bottom by remember(fullscreen) { mutableIntStateOf(0) }
        val shift by animateIntAsState(if (visible) (top - bottom) / 2 else 0, label = "playOffset")
        key(fullscreen) {
            AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.fillMaxSize().displayCutoutPadding()) {
                    if (fullscreen) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onSizeChanged { top = it.height }
                                .background(Brush.verticalGradient(listOf(Color.Black.copy(.75f), Color.Transparent)))
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val ev = awaitPointerEvent(PointerEventPass.Main)
                                            ev.changes.forEach { if (!it.isConsumed) it.consume() }
                                        }
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onFullscreen) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "退出全屏")
                            }
                            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (onLock != null) {
                                IconButton(
                                    onClick = {
                                        menuOpen = false
                                        speedOpen = false
                                        sliderSession.invalidate()
                                        syncSliderState()
                                        onLock()
                                    },
                                    modifier = Modifier.testTag("controls_lock_button"),
                                ) {
                                    Icon(Icons.Default.LockOpen, "锁定")
                                }
                            }
                            PlayerActions(onPip, onSkip, onRetry) { menuOpen = it }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .onSizeChanged { bottom = it.height }
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.86f))))
                            .padding(horizontal = 8.dp)
                            .pointerInput(Unit) {
                                // Absorb unconsumed touches in Main pass (after Slider/buttons) so bar
                                // gaps do not trigger video-surface double-tap or hold-speed.
                                awaitPointerEventScope {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Main)
                                        ev.changes.forEach { if (!it.isConsumed) it.consume() }
                                    }
                                }
                            },
                    ) {
                        // Floating time preview pill rendered strictly above the slider row so it
                        // never overlaps the thumb/finger or left/right clock labels.
                        previewTargetMs?.let { target ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xD90B101B))
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                        .semantics(mergeDescendants = true) {}
                                        .testTag("seek_preview_badge"),
                                ) {
                                    Text(
                                        text = "${playerClock(target)} / ${playerClock(duration)}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val current = previewTargetMs ?: position
                            Text(
                                text = playerClock(current),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("slider_current_time"),
                            )
                            val activeSessionId = sliderSession.sessionId
                            Slider(
                                value = previewFraction ?: (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f),
                                onValueChange = { fraction ->
                                    if (duration > 0L) {
                                        sliderSession.onValueChange(fraction, duration, activeSessionId)
                                        syncSliderState()
                                    }
                                },
                                enabled = duration > 0L,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp)
                                    .height(32.dp)
                                    .testTag("player_seek_slider")
                                    .pointerInput(sliderSession, activeSessionId, duration) {
                                        if (duration <= 0L) return@pointerInput
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                // Compose dispatches ACTION_CANCEL with pre-consumed up changes
                                                // in Initial pass, whereas a normal release has unconsumed changedToUp().
                                                val isCancel = event.changes.any {
                                                    it.changedToUpIgnoreConsumed() && it.isConsumed
                                                }
                                                if (isCancel) {
                                                    sliderSession.onPointerCancel(activeSessionId)
                                                    syncSliderState()
                                                    continue
                                                }
                                                if (event.changes.any { it.changedToDown() }) {
                                                    sliderSession.onPointerDown(activeSessionId)
                                                }
                                                val allUp = event.changes.all { !it.pressed }
                                                if (allUp && sliderSession.pointerActive) {
                                                    val normalUp = event.type == PointerEventType.Release &&
                                                        event.changes.any { it.changedToUp() }
                                                    if (normalUp) {
                                                        val committed = sliderSession.onPointerNormalUp(activeSessionId)
                                                        if (committed != null) commitSliderSeek(committed)
                                                    } else {
                                                        sliderSession.onPointerCancel(activeSessionId)
                                                        syncSliderState()
                                                    }
                                                }
                                            }
                                        }
                                    },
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
                                        drawCircle(Color.White, (if (previewTargetMs == null) 6.dp else 8.dp).toPx(), end)
                                    }
                                },
                                onValueChangeFinished = {
                                    val committed = sliderSession.onValueChangeFinished(activeSessionId)
                                    if (committed != null) {
                                        commitSliderSeek(committed)
                                    } else {
                                        syncSliderState()
                                    }
                                },
                            )
                            Text(
                                text = playerClock(duration),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("slider_total_time"),
                            )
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
                            if (fullscreen) {
                                TextButton(
                                    onClick = onSend,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text("发弹幕", color = Color.White, maxLines = 1, softWrap = false)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (fullscreen && onEpisodes != null) {
                                TextButton(
                                    onClick = {
                                        revision++
                                        speedOpen = false
                                        menuOpen = false
                                        onEpisodes()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("controls_episodes_button"),
                                ) {
                                    Text("选集", color = Color.White, maxLines = 1, softWrap = false)
                                }
                            }
                            if (fullscreen) {
                                IconButton(onClick = onSettings) {
                                    Icon(Icons.Default.Tune, "弹幕设置")
                                }
                            }
                            IconButton(onClick = { revision++; onDanmaku() }) {
                                Icon(
                                    if (danmaku) Icons.Default.Subtitles else Icons.Default.SubtitlesOff,
                                    if (danmaku) "关闭弹幕" else "打开弹幕",
                                )
                            }
                            Box {
                                TextButton(
                                    onClick = { if (!menuOpen) speedOpen = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text("${speed}×", color = Color.White, maxLines = 1, softWrap = false)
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
                                Icon(
                                    if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                    if (fullscreen) "退出全屏" else "全屏",
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        if (!busy && (visible || !playing)) {
            IconButton(
                onClick = {
                    revision++
                    onTogglePlayback?.invoke() ?: player.togglePlayback(onReplayFromEnded)
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset { IntOffset(0, shift) }
                    .background(Color.Black.copy(.48f), CircleShape),
            ) {
                Icon(
                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (playing) "暂停" else "播放",
                    Modifier.size(32.dp),
                    tint = Color.White,
                )
            }
        }
    }
}

internal fun selectedSpeed(current: Float, choice: Float?): Float? =
    choice?.takeIf { it != current && it in PLAYER_SPEEDS }
