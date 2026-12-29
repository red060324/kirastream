package io.github.red060324.kirastream.desktop.shared.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicPlaybackController
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicQueueState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.music.LocalMusicActions
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.delay

private val DesktopMusicQueueState.loading get() =
    isResolving || player.isBuffering || player.state == DesktopPlaybackState.LOADING

@Composable
internal fun DesktopMiniPlayBar(app: DesktopAppContainer) {
    val nav = LocalNavigation.current
    val controller = app.musicController
    val state by controller.uiState.collectAsState()
    val exclusive by app.focusCoordinator.isExclusiveForegroundActive.collectAsState()
    val visibility = MiniPlayerVisibilityPolicy.evaluate(
        nav.route, state.currentTrack != null, state.loading || state.player.state == DesktopPlaybackState.PLAYING,
        dismissedWhilePlaying = false, isExclusiveForegroundActive = exclusive,
    ) as? MiniPlayerVisibilityState.Expanded ?: return
    val track = state.currentTrack ?: return
    val actions = LocalMusicActions.current
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Column(Modifier.fillMaxWidth().testTag("music_mini_control_bar")
        .background(Brush.linearGradient(listOf(colors.surfaceContainerHigh.copy(alpha = .92f),
            colors.surfaceContainerLow.copy(alpha = .86f), colors.primaryContainer.copy(alpha = .46f))))) {
        PlaybackSeekBar(state, controller, "mini_bar_seek", Modifier.fillMaxWidth().height(18.dp))
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(54.dp).clip(RoundedCornerShape(11.dp)).testTag("mini_bar_cover").hoverable(hover)
                .action { nav.push(DesktopPage.Player) }, contentAlignment = Alignment.Center) {
                DesktopCover(track.coverUrl, app.musicImageLoader, "展开完整播放器", Modifier.fillMaxSize())
                if (hovered) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.OpenInFull, "展开播放器", tint = Color.White)
                    }
                }
            }
            Column(Modifier.weight(1f).action { nav.push(DesktopPage.Player) }) {
                Text(track.title, Modifier.testTag("mini_bar_title"), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = state.errorMessage ?: state.statusNotice ?: if (state.fallbackPlaybackTrack != null) {
                    "替播 · ${state.sourceName} · ${track.artist}"
                } else track.artist
                Muted(subtitle, Modifier.testTag("mini_bar_subtitle"), 1)
                Muted("${formatPlaybackTime(state.player.positionMs)} / ${formatPlaybackTime(state.player.durationMs)}", lines = 1)
            }
            TransportControls(state, controller, "mini_bar")
            KiraIconButton(Icons.Rounded.FileDownload, "下载原曲", Modifier.testTag("mini_bar_download").size(40.dp)) {
                actions.download(track)
            }
            VolumeControl(state, controller, "mini_bar")
            if (visibility.controls == MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X) {
                KiraIconButton(Icons.Rounded.Close, "关闭并清除播放", Modifier.testTag("mini_bar_close").size(40.dp)) {
                    controller.clearSession()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VolumeControl(state: DesktopMusicQueueState, controller: DesktopMusicPlaybackController, tag: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, "音量", Modifier.size(18.dp))
        val level = state.player.volume.coerceIn(0f, 1f)
        Slider(
            level, controller::setVolume, Modifier.width(90.dp).hand().testTag("${tag}_volume"),
            thumb = { Box(Modifier.size(11.dp).background(colors.primary, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(4.dp).background(colors.outlineVariant, CircleShape)) {
                    Box(Modifier.fillMaxWidth(level).fillMaxHeight().background(colors.primary, CircleShape))
                }
            },
        )
    }
}

@Composable
internal fun TransportControls(state: DesktopMusicQueueState, controller: DesktopMusicPlaybackController, tag: String) {
    val nav = LocalNavigation.current
    val playing = state.player.state == DesktopPlaybackState.PLAYING
    var spinner by remember(state.currentTrack?.key, state.loading) { mutableStateOf(false) }
    LaunchedEffect(state.currentTrack?.key, state.loading) {
        if (state.loading) {
            delay(300L)
            spinner = true
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val modeIcon = when (state.playMode) {
            PlayMode.SEQUENTIAL -> Icons.Rounded.Repeat
            PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
            PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
        }
        KiraIconButton(modeIcon, state.playMode.label, Modifier.size(42.dp).testTag("${tag}_mode")) {
            controller.setPlayMode(state.playMode.next())
        }
        KiraIconButton(Icons.Rounded.SkipPrevious, "上一首", Modifier.size(44.dp).testTag("${tag}_prev"),
            enabled = state.hasPrevious, size = 26.dp, onClick = controller::previous)
        val pause = playing || state.loading
        Box(Modifier.size(48.dp).clip(CircleShape).background(colors.primary)
            .testTag("${tag}_toggle").action(controller::togglePlayPause), contentAlignment = Alignment.Center) {
            Icon(if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (pause) "暂停" else "播放", Modifier.size(28.dp), colors.onPrimary)
            if (spinner) CircularProgressIndicator(Modifier.size(42.dp).testTag("${tag}_spinner"), color = colors.onPrimary,
                strokeWidth = 2.dp)
        }
        KiraIconButton(Icons.Rounded.SkipNext, "下一首", Modifier.size(44.dp).testTag("${tag}_next"),
            enabled = state.hasNext, size = 26.dp, onClick = controller::next)
        KiraIconButton(Icons.AutoMirrored.Rounded.QueueMusic, "待播队列", Modifier.size(42.dp).testTag("${tag}_queue")) {
            nav.queueVisible = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackSeekBar(
    state: DesktopMusicQueueState, controller: DesktopMusicPlaybackController, tag: String, modifier: Modifier,
) {
    val player = state.player
    val duration = player.durationMs.coerceAtLeast(1)
    val progress = (player.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val buffered = (player.bufferedPositionMs.toFloat() / duration).coerceIn(0f, 1f)
    var seeking by remember(state.currentTrack?.key) { mutableStateOf<Float?>(null) }
    Slider(
        value = seeking ?: progress,
        onValueChange = { seeking = it },
        onValueChangeFinished = {
            seeking?.let { controller.seekTo((it * duration).toLong()) }
            seeking = null
        },
        modifier = modifier.hand().testTag(tag),
        thumb = { Box(Modifier.size(11.dp).background(colors.primary, CircleShape)) },
        track = {
            Box(Modifier.fillMaxWidth().height(4.dp).background(colors.outlineVariant, CircleShape)) {
                Box(Modifier.fillMaxWidth(buffered).fillMaxHeight().background(colors.primary.copy(alpha = .32f), CircleShape))
                Box(Modifier.fillMaxWidth(seeking ?: progress).fillMaxHeight().background(colors.primary, CircleShape))
            }
        },
    )
}
