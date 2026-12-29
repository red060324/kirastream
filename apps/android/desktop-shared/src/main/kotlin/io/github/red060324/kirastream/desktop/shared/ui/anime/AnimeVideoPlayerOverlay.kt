package io.github.red060324.kirastream.desktop.shared.ui.anime

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.playback.DesktopAnimePlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import kotlin.math.roundToInt

internal fun containFrame(frame: IntSize, area: IntSize): IntSize {
    if (frame.width <= 0 || frame.height <= 0 || area.width <= 0 || area.height <= 0) return IntSize.Zero
    val scale = minOf(area.width.toDouble() / frame.width, area.height.toDouble() / frame.height)
    return IntSize((frame.width * scale).roundToInt().coerceAtLeast(1), (frame.height * scale).roundToInt().coerceAtLeast(1))
}

@Composable
internal fun AnimeVideoPlayerOverlay(
    controller: DesktopAnimePlaybackController,
    modifier: Modifier = Modifier,
) {
    val state by controller.uiState.collectAsState()
    val frame by controller.currentFrame.collectAsState()

    Column(modifier = modifier.background(Color.Black).testTag("anime_video_player_screen")) {
        // Top overlay bar: Back to detail + Title + Fullscreen toggle
        Row(
            modifier = Modifier.fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    onClick = { controller.exitPlayback() },
                    modifier = Modifier.testTag("anime_player_back_button"),
                ) { Text("返回详情") }
                Text(
                    text = "${state.title} · ${state.episodeLabel}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                onClick = { controller.toggleFullscreen() },
                modifier = Modifier.testTag("anime_player_fullscreen_button"),
            ) { Text(if (state.isFullscreen) "退出全屏" else "全屏") }
        }

        // Video canvas (same-layer Compose Canvas, zero SwingPanel occlusion)
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val current = frame
            if (current != null) {
                Canvas(modifier = Modifier.fillMaxSize().testTag("anime_video_canvas")) {
                    val area = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    val target = containFrame(IntSize(current.width, current.height), area)
                    drawRect(Color.Black)
                    if (target != IntSize.Zero) drawImage(
                        image = current.bitmap,
                        dstOffset = IntOffset((area.width - target.width) / 2, (area.height - target.height) / 2),
                        dstSize = target,
                    )
                }
            }
            if (state.isResolving || state.player.state == DesktopPlaybackState.LOADING) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.testTag("anime_player_loading"))
                    if (state.isResolving) {
                        Text(
                            text = "正在解析播放地址...",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("anime_player_resolving_hint"),
                        )
                    }
                }
            }
            if (state.errorMessage != null) {
                Card(modifier = Modifier.padding(16.dp).testTag("anime_player_error")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.errorMessage.orEmpty(), color = MaterialTheme.colorScheme.error)
                        if (!state.runtimeMissingDownloadUrl.isNullOrBlank()) {
                            Text(
                                text = "官方下载指引：${state.runtimeMissingDownloadUrl}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("anime_player_runtime_download_hint"),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.canRetry) {
                                Button(
                                    onClick = { controller.retryLastPlayback() },
                                    modifier = Modifier.testTag("anime_player_retry_button"),
                                ) { Text("重试") }
                            }
                            OutlinedButton(onClick = { controller.exitPlayback() }) { Text("返回") }
                        }
                    }
                }
            }
        }

        // Bottom control bar: Play/Pause, Seek, 5-step playback rates (0.75x-2.0x), Volume
        Column(
            modifier = Modifier.fillMaxWidth().background(Color(0xCC000000)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val duration = state.player.durationMs.coerceAtLeast(1L)
            val progress = (state.player.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            Slider(
                value = progress,
                onValueChange = { frac -> controller.seekTo((frac * duration).toLong()) },
                modifier = Modifier.fillMaxWidth().testTag("anime_player_seek_slider"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val playing = state.player.state == DesktopPlaybackState.PLAYING
                KiraIconButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playing) "暂停" else "播放", Modifier.testTag("anime_player_toggle_button"), tint = Color.White) {
                    controller.togglePlayPause()
                }
                DesktopAnimePlaybackController.SUPPORTED_PLAYBACK_RATES.forEach { rate ->
                    val selected = kotlin.math.abs(state.player.playbackRate - rate) < 0.01f
                    TextButton(
                        onClick = { controller.setPlaybackRate(rate) },
                        modifier = Modifier.hand().weight(1f).widthIn(max = 72.dp).testTag("anime_player_rate_$rate"),
                        contentPadding = PaddingValues(2.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = if (selected) colors.onPrimary else Color.White,
                            containerColor = if (selected) colors.primary else Color.Transparent,
                        ),
                    ) { Text("${rate}x", maxLines = 1) }
                }
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, "音量", Modifier.padding(horizontal = 8.dp), Color.White)
                Slider(value = state.player.volume, onValueChange = controller::setVolume,
                    modifier = Modifier.width(108.dp).testTag("anime_player_volume_slider"))
            }
        }
    }
}
