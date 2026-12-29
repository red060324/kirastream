package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*

@Composable
internal fun MusicQueueDrawer(app: DesktopAppContainer) {
    val nav = LocalNavigation.current
    if (!nav.queueVisible) return
    val controller = app.musicController
    val state by controller.uiState.collectAsState()
    LaunchedEffect(state.queue.isEmpty()) { if (state.queue.isEmpty()) nav.queueVisible = false }
    Row(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .46f))) {
        Box(Modifier.fillMaxHeight().weight(1f).action { nav.back() })
        Surface(Modifier.width(392.dp).fillMaxHeight().testTag("queue_drawer"), shadowElevation = 16.dp) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("待播队列 · ${state.queue.size}", Modifier.weight(1f))
                    TextButton(onClick = { nav.queueVisible = false; controller.clearSession() },
                        modifier = Modifier.hand().testTag("queue_clear")) { Text("清空") }
                    KiraIconButton(Icons.Rounded.Close, "关闭队列", Modifier.testTag("queue_close")) { nav.back() }
                }
                val list = rememberLazyListState(initialFirstVisibleItemIndex = state.currentIndex.coerceAtLeast(0))
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    itemsIndexed(state.queue) { i, track ->
                        val playing = i == state.currentIndex
                        Row(Modifier.fillMaxWidth().background(if (playing) colors.primaryContainer else Color.Transparent,
                            RoundedCornerShape(12.dp)).testTag("queue_item_$i").action { controller.jumpTo(i) }
                            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (playing) Icon(Icons.Rounded.GraphicEq, "当前曲目", tint = colors.primary)
                            else Muted("${i + 1}")
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(track.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Muted(track.artist, lines = 1)
                            }
                            KiraIconButton(Icons.Rounded.Close, "移出队列", Modifier.testTag("queue_remove_$i"), size = 17.dp) {
                                controller.removeAt(i)
                            }
                        }
                    }
                }
            }
        }
    }
}
