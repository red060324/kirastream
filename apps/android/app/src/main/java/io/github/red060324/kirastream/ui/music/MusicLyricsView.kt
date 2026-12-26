package io.github.red060324.kirastream.ui.music

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.music.domain.LyricsDocument
import kotlinx.coroutines.delay

val LyricScaleSemanticsKey: SemanticsPropertyKey<Float> = SemanticsPropertyKey("LyricScale")
var SemanticsPropertyReceiver.lyricScale: Float by LyricScaleSemanticsKey

@Composable
fun MusicLyricsView(
    lyrics: LyricsDocument?,
    isLoading: Boolean,
    positionMs: Long,
    onSeekTo: (Long) -> Unit,
    onToggleBackToCover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val nonSyncedMode = isLoading ||
        lyrics == null ||
        (!lyrics.hasSyncedLines && !lyrics.isInstrumental && lyrics.plainText.isNullOrBlank()) ||
        lyrics.isInstrumental ||
        !lyrics.hasSyncedLines

    if (nonSyncedMode) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleBackToCover,
                )
                .testTag("music_lyrics_view"),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isLoading -> {
                    CircularProgressIndicator(color = Color.White.copy(alpha = 0.85f))
                }
                lyrics == null || (!lyrics.hasSyncedLines && !lyrics.isInstrumental && lyrics.plainText.isNullOrBlank()) -> {
                    Text(
                        text = "暂无歌词",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
                lyrics.isInstrumental -> {
                    Text(
                        text = "纯音乐，请欣赏",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = lyrics.plainText.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                            color = Color.White.copy(alpha = 0.88f),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        return
    }

    val syncedLyrics = lyrics!!
    key(syncedLyrics) {
        val activeIndex = syncedLyrics.activeLineIndexAt(positionMs)
        val initialIndex = LyricsScrubPolicy.initialLineIndex(activeIndex, syncedLyrics.lines.size)
        val listState = remember(syncedLyrics) {
            LazyListState(firstVisibleItemIndex = initialIndex, firstVisibleItemScrollOffset = 0)
        }

        var isDragging by remember(syncedLyrics) { mutableStateOf(false) }
        var isScrubbing by remember(syncedLyrics) { mutableStateOf(false) }
        var hasInitialSnap by remember(syncedLyrics) { mutableStateOf(false) }
        var lastAutoFollowedIndex by remember(syncedLyrics) { mutableIntStateOf(initialIndex) }
        var wasScrubbing by remember(syncedLyrics) { mutableStateOf(false) }

        val latestIsScrubbing by rememberUpdatedState(isScrubbing)
        val latestToggleBack by rememberUpdatedState(onToggleBackToCover)

        // Only real user drag interactions enter NetEase-style scrub mode; programmatic auto-scroll never triggers it.
        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> {
                        isDragging = true
                        isScrubbing = true
                    }
                    is DragInteraction.Stop, is DragInteraction.Cancel -> {
                        isDragging = false
                    }
                }
            }
        }

        // Auto-dismiss scrub bar after 3s of idle once drag & fling settle.
        LaunchedEffect(isScrubbing, isDragging, listState.isScrollInProgress) {
            if (isScrubbing && !isDragging && !listState.isScrollInProgress) {
                delay(LyricsScrubPolicy.SCRUB_AUTO_DISMISS_MS)
                isScrubbing = false
            }
        }

        // Snap immediately on first mount / track change; animate only on subsequent line progress or scrub exit.
        LaunchedEffect(syncedLyrics, activeIndex, isScrubbing) {
            if (isScrubbing) {
                wasScrubbing = true
                return@LaunchedEffect
            }
            val targetIndex = LyricsScrubPolicy.initialLineIndex(activeIndex, syncedLyrics.lines.size)
            if (!hasInitialSnap) {
                hasInitialSnap = true
                lastAutoFollowedIndex = targetIndex
                if (listState.firstVisibleItemIndex != targetIndex || listState.firstVisibleItemScrollOffset != 0) {
                    runCatching { listState.scrollToItem(targetIndex, 0) }
                }
                return@LaunchedEffect
            }
            val returningFromScrub = wasScrubbing
            wasScrubbing = false
            if (returningFromScrub || targetIndex != lastAutoFollowedIndex) {
                lastAutoFollowedIndex = targetIndex
                runCatching { listState.animateScrollToItem(targetIndex, 0) }
            }
        }

        val centeredIndex by remember(listState, syncedLyrics) {
            derivedStateOf {
                val layout = listState.layoutInfo
                val spans = layout.visibleItemsInfo.map { item ->
                    LyricItemSpan(index = item.index, offset = item.offset, size = item.size)
                }
                LyricsScrubPolicy.findCenteredLineIndex(
                    viewportStartOffset = layout.viewportStartOffset,
                    viewportEndOffset = layout.viewportEndOffset,
                    visibleItems = spans,
                    lineCount = syncedLyrics.lines.size,
                )
            }
        }

        val focusedIndex = if (centeredIndex in syncedLyrics.lines.indices) centeredIndex else initialIndex
        val focusedLine = syncedLyrics.lines.getOrNull(focusedIndex)
        val scrubStage = LyricsScrubPolicy.scrubStage(
            isScrubbing = isScrubbing,
            isDragging = isDragging,
            isScrollInProgress = listState.isScrollInProgress,
        )

        fun seekAndExitScrub(targetMs: Long) {
            isScrubbing = false
            wasScrubbing = false
            onSeekTo(targetMs)
        }

        val baseLineStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)

        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .testTag("music_lyrics_view"),
            contentAlignment = Alignment.Center,
        ) {
            val verticalPadding = LyricsScrubPolicy.verticalCenterPaddingDp(maxHeight.value).dp

            // Layer 1 (Bottom): Blank-area tap catcher kept behind LazyColumn for backward compatibility
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (isScrubbing) {
                            isScrubbing = false
                        } else {
                            onToggleBackToCover()
                        }
                    }
                    .testTag("lyrics_blank_tap_area"),
            )

            // Layer 2 (Background center overlay — strictly BEHIND LazyColumn so text is never crossed or occluded)
            if (focusedLine != null) {
                when (scrubStage) {
                    LyricScrubStage.SCROLLING_HAIRLINE -> {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxWidth()
                                .padding(horizontal = 60.dp)
                                .height(0.75.dp)
                                .background(Color.White.copy(alpha = 0.18f))
                                .testTag("lyrics_scrub_hairline"),
                        )
                    }
                    LyricScrubStage.SETTLED_PILL -> {
                        val pillAlpha by animateFloatAsState(
                            targetValue = 0.07f,
                            animationSpec = tween(durationMillis = 180),
                            label = "lyrics_scrub_settled_alpha",
                        )
                        val pillHeight = if (focusedLine.translation.isNullOrBlank()) 48.dp else 62.dp
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = pillAlpha),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(pillHeight)
                                .testTag("lyrics_scrub_settled_pill"),
                        ) {}
                    }
                    LyricScrubStage.HIDDEN -> Unit
                }
            }

            // Layer 3 (Middle): Wrapper Box catches unconsumed blank-area taps AFTER LazyColumn & lyric items finish Main pass
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val up = waitForUpOrCancellation()
                            if (up != null && !up.isConsumed && !down.isConsumed &&
                                (up.position - down.position).getDistance() <= viewConfiguration.touchSlop
                            ) {
                                if (latestIsScrubbing) {
                                    isScrubbing = false
                                } else {
                                    latestToggleBack()
                                }
                            }
                        }
                    },
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = 56.dp,
                        end = 56.dp,
                        top = verticalPadding,
                        bottom = verticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("lyrics_list"),
                ) {
                itemsIndexed(syncedLyrics.lines, key = { idx, line -> "${line.timeMs}_$idx" }) { index, line ->
                    val isActive = index == activeIndex
                    val isFocusedInScrub = isScrubbing && index == focusedIndex
                    val highlighted = isActive || isFocusedInScrub

                    val targetScale = when {
                        isActive -> LyricsScrubPolicy.ACTIVE_LINE_SCALE
                        isFocusedInScrub -> LyricsScrubPolicy.FOCUSED_SCRUB_LINE_SCALE
                        else -> LyricsScrubPolicy.INACTIVE_LINE_SCALE
                    }
                    val animatedScale by animateFloatAsState(
                        targetValue = targetScale,
                        animationSpec = tween(durationMillis = 220),
                        label = "lyric_line_scale",
                    )
                    val mainColor by animateColorAsState(
                        targetValue = when {
                            isActive -> Color.White
                            isFocusedInScrub -> Color.White.copy(alpha = 0.92f)
                            else -> Color.White.copy(alpha = 0.48f)
                        },
                        animationSpec = tween(durationMillis = 220),
                        label = "lyric_main_color",
                    )
                    val subColor by animateColorAsState(
                        targetValue = if (highlighted) {
                            Color.White.copy(alpha = 0.84f)
                        } else {
                            Color.White.copy(alpha = 0.36f)
                        },
                        animationSpec = tween(durationMillis = 220),
                        label = "lyric_sub_color",
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (isScrubbing) {
                                    seekAndExitScrub(line.timeMs)
                                } else {
                                    onToggleBackToCover()
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .graphicsLayer {
                                scaleX = animatedScale
                                scaleY = animatedScale
                                transformOrigin = TransformOrigin.Center
                            }
                            .semantics {
                                lyricScale = animatedScale
                            }
                            .testTag("lyrics_line_$index"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = line.text,
                            style = baseLineStyle,
                            color = mainColor,
                            textAlign = TextAlign.Center,
                        )
                        if (!line.translation.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = line.translation!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = subColor,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                }
            }

            // Layer 4 (Foreground): Left timestamp & Right play button flanking center (middle Spacer passes through)
            if (scrubStage != LyricScrubStage.HIDDEN && focusedLine != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .height(56.dp)
                        .testTag("lyrics_scrub_bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(min = 52.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { seekAndExitScrub(focusedLine.timeMs) }
                            .padding(horizontal = 8.dp)
                            .testTag("lyrics_scrub_time_btn"),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = formatTrackDuration(focusedLine.timeMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(min = 48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { seekAndExitScrub(focusedLine.timeMs) }
                            .padding(horizontal = 8.dp)
                            .testTag("lyrics_scrub_play_btn"),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "跳转到当前歌词并播放",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}
