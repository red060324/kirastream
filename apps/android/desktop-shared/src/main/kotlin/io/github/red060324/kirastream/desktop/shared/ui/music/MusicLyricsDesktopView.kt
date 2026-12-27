package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.LyricsDocument
import kotlinx.coroutines.delay
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MusicLyricsDesktopView(
    lyrics: LyricsDocument?,
    loading: Boolean,
    positionMs: Long,
    modifier: Modifier = Modifier,
    onSeek: (Long) -> Unit,
) {
    BoxWithConstraints(modifier.testTag("player_lyrics"), contentAlignment = Alignment.Center) {
        when {
            loading -> LoadingRows(Modifier.fillMaxWidth(.8f))
            lyrics?.isInstrumental == true -> Text("纯音乐", Modifier.testTag("lyrics_instrumental"), color = Color.White)
            lyrics == null -> Text("暂无歌词", color = Color.White)
            !lyrics.hasSyncedLines -> Text(
                lyrics.plainText?.takeIf { it.isNotBlank() } ?: "暂无歌词",
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp).testTag("lyrics_plain"),
                color = Color.White, lineHeight = 32.sp, fontSize = 18.sp, textAlign = TextAlign.Center,
            )
            else -> {
                val active = lyrics.activeLineIndexAt(positionMs).coerceAtLeast(0)
                val scroll = rememberLazyListState()
                var dragging by remember { mutableStateOf(false) }
                var locating by remember { mutableStateOf(false) }
                var gesture by remember { mutableLongStateOf(0L) }
                val centered by remember(scroll) {
                    derivedStateOf {
                        val layout = scroll.layoutInfo
                        val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
                        layout.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index ?: 0
                    }
                }
                fun interaction() {
                    gesture++
                    locating = true
                }
                LaunchedEffect(gesture, dragging, locating) {
                    if (!locating || dragging) return@LaunchedEffect
                    delay(3_000L)
                    locating = false
                }
                LaunchedEffect(scroll, active, locating, maxHeight) {
                    if (locating) return@LaunchedEffect
                    if (abs(scroll.firstVisibleItemIndex - active) > 6) scroll.scrollToItem(active)
                    else scroll.animateScrollToItem(active)
                    val layout = scroll.layoutInfo
                    val row = layout.visibleItemsInfo.firstOrNull { it.index == active } ?: return@LaunchedEffect
                    val delta = row.offset + row.size / 2 - (layout.viewportEndOffset + layout.viewportStartOffset) / 2
                    if (delta != 0) scroll.dispatchRawDelta(delta.toFloat())
                }
                LazyColumn(
                    Modifier.fillMaxSize().testTag("lyric_lines")
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithCache {
                            val fade = Brush.verticalGradient(
                                0f to Color.Transparent, .09f to Color.Black,
                                .91f to Color.Black, 1f to Color.Transparent,
                            )
                            onDrawWithContent {
                                drawContent()
                                drawRect(fade, blendMode = BlendMode.DstIn)
                            }
                        }
                        .onPointerEvent(PointerEventType.Scroll, pass = PointerEventPass.Initial) { interaction() }
                        .pointerInput(scroll) {
                            // Observe the initial pass so the list does not claim the same drag first.
                            // Automatic centering emits no pointer events and never enters seek mode.
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                var distance = 0f
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        distance += change.positionChange().y
                                        if (!dragging && abs(distance) > viewConfiguration.touchSlop) {
                                            dragging = true
                                            interaction()
                                        }
                                        if (dragging) {
                                            change.consume()
                                            scroll.dispatchRawDelta(-distance)
                                            distance = 0f
                                        }
                                    }
                                } finally {
                                    if (dragging) {
                                        dragging = false
                                        interaction()
                                    }
                                }
                            }
                        },
                    state = scroll, horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(vertical = (maxHeight / 2 - 36.dp).coerceAtLeast(0.dp)),
                ) {
                    itemsIndexed(lyrics.lines) { index, line ->
                        val highlighted = if (locating) centered == index else active == index
                        Column(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 9.dp)
                            .testTag("lyric_$index"), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Text(line.text, color = Color.White.copy(alpha = if (highlighted) 1f else .76f),
                                fontSize = 19.sp, lineHeight = 26.sp, textAlign = TextAlign.Center,
                                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Normal)
                            line.translation?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = Color.White.copy(alpha = if (highlighted) .96f else .74f),
                                    fontSize = 14.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                if (locating) {
                    val time = lyrics.lines.getOrNull(centered)?.timeMs ?: 0L
                    Row(Modifier.fillMaxWidth().offset(y = 35.dp)
                        .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatPlaybackTime(time), Modifier.testTag("lyrics_target"), color = Color.White)
                        HorizontalDivider(Modifier.weight(1f), color = Color.White.copy(alpha = .6f))
                        KiraIconButton(Icons.Rounded.PlayArrow, "从这句播放", Modifier.testTag("lyrics_seek"), tint = Color.White) {
                            locating = false
                            onSeek(time)
                        }
                    }
                }
            }
        }
    }
}
