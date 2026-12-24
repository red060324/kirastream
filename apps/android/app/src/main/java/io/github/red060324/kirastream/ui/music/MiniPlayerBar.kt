package io.github.red060324.kirastream.ui.music

import android.provider.Settings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.music.domain.MiniPlayerControlsMode
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState

/**
 * Current height occupied by the floating MiniPlayer overlay (Expanded or CollapsedHandle),
 * immediately 0.dp when Hidden. Consumed by all scrollable routes to prevent bottom occlusion.
 */
val LocalMiniPlayerBottomPadding = compositionLocalOf { 0.dp }

@Composable
fun MiniPlayerHostOverlay(
    visibilityState: MiniPlayerVisibilityState,
    playbackState: MusicPlaybackUiState,
    showBottomBar: Boolean,
    bottomBarHeight: Dp,
    onMeasuredHeightChanged: (Dp) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onDismissWhilePlaying: () -> Unit,
    onRestoreFromDismissed: () -> Unit,
    onCloseSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    LaunchedEffect(visibilityState) {
        if (visibilityState == MiniPlayerVisibilityState.Hidden) {
            onMeasuredHeightChanged(0.dp)
        }
    }
    if (visibilityState == MiniPlayerVisibilityState.Hidden) {
        return
    }

    val containerModifier = modifier
        .fillMaxWidth()
        .then(
            if (showBottomBar) {
                Modifier.padding(bottom = bottomBarHeight)
            } else {
                Modifier.navigationBarsPadding()
            },
        )
        .onSizeChanged { size ->
            onMeasuredHeightChanged(with(density) { size.height.toDp() })
        }

    Box(
        modifier = containerModifier,
        contentAlignment = Alignment.BottomCenter,
    ) {
        when (visibilityState) {
            MiniPlayerVisibilityState.Hidden -> Unit
            MiniPlayerVisibilityState.CollapsedHandle -> {
                CollapsedPullUpHandle(
                    onRestore = onRestoreFromDismissed,
                )
            }
            is MiniPlayerVisibilityState.Expanded -> {
                val track = playbackState.currentTrack ?: return
                val debouncedBusy = rememberDebouncedLoading(
                    isBusy = playbackState.isResolving || playbackState.isBuffering,
                    key = playbackState.instance,
                )
                ExpandedMiniPlayerCard(
                    title = track.title,
                    subtitle = if (visibilityState.controls == MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X) {
                        val artistPart = track.artist.ifBlank { track.album }
                        if (artistPart.isNotBlank()) "已暂停 · $artistPart" else "已暂停"
                    } else {
                        track.displaySubtitle.ifBlank { track.artist }
                    },
                    coverUrl = track.coverUrl,
                    controlsMode = visibilityState.controls,
                    isBusy = debouncedBusy,
                    onClickCard = onOpenFullPlayer,
                    onTogglePlayPause = onTogglePlayPause,
                    onSwipeDownDismiss = {
                        if (visibilityState.controls == MiniPlayerControlsMode.PLAYING_PAUSE) {
                            onDismissWhilePlaying()
                        }
                    },
                    onCloseSession = onCloseSession,
                )
            }
        }
    }
}

/**
 * Minimal text-free bottom-center pull-up indicator pill shown on any allowed page
 * when MiniPlayer is swiped down while audio continues playing.
 */
@Composable
private fun CollapsedPullUpHandle(
    onRestore: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }
    val dotAlpha = if (animationsEnabled) {
        val infiniteTransition = rememberInfiniteTransition(label = "mini_handle_pulse")
        val animated by infiniteTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "mini_handle_dot_alpha",
        )
        animated
    } else {
        0.85f
    }
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .height(38.dp)
            .padding(horizontal = 24.dp)
            .pointerInput(onRestore) {
                detectVerticalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        dragAccum += dragAmount
                        if (dragAccum < -24f) {
                            dragAccum = 0f
                            onRestore()
                        }
                    },
                )
            }
            .clickable(onClick = onRestore)
            .semantics {
                contentDescription = "展开迷你播放器"
                role = Role.Button
            }
            .testTag("mini_player_collapsed_handle"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
            border = BorderStroke(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
            shadowElevation = 4.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 28.dp, height = 3.5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)),
                )
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun ExpandedMiniPlayerCard(
    title: String,
    subtitle: String,
    coverUrl: String,
    controlsMode: MiniPlayerControlsMode,
    isBusy: Boolean,
    onClickCard: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onCloseSession: () -> Unit,
) {
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        border = BorderStroke(
            width = 0.8.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .pointerInput(controlsMode) {
                if (controlsMode == MiniPlayerControlsMode.PLAYING_PAUSE) {
                    detectVerticalDragGestures(
                        onDragStart = { dragAccum = 0f },
                        onVerticalDrag = { _, dragAmount ->
                            dragAccum += dragAmount
                            if (dragAccum > 42f) {
                                dragAccum = 0f
                                onSwipeDownDismiss()
                            }
                        },
                    )
                }
            }
            .clickable(onClick = onClickCard)
            .testTag("mini_player_expanded"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 10.dp),
        ) {
            // Subtle top-center drag handle (no separate down button)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 32.dp, height = 3.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.40f)),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MusicCoverImage(
                    url = coverUrl,
                    contentDescription = title,
                    shape = RoundedCornerShape(10.dp),
                    iconSize = 20.dp,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("mini_player_subtitle"),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                when (controlsMode) {
                    MiniPlayerControlsMode.PLAYING_PAUSE -> {
                        IconButton(
                            onClick = onTogglePlayPause,
                            modifier = Modifier
                                .size(38.dp)
                                .testTag("mini_player_toggle_btn"),
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .testTag("mini_player_play_spinner"),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Pause,
                                    contentDescription = "暂停",
                                )
                            }
                        }
                    }
                    MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X -> {
                        IconButton(
                            onClick = onTogglePlayPause,
                            modifier = Modifier
                                .size(38.dp)
                                .testTag("mini_player_toggle_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "继续播放",
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            modifier = Modifier.size(36.dp),
                        ) {
                            IconButton(
                                onClick = onCloseSession,
                                modifier = Modifier.testTag("mini_player_close_btn"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "关闭播放条",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
