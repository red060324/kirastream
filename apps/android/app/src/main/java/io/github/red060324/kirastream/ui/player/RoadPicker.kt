package io.github.red060324.kirastream.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.domain.policy.RoadMatch

@Composable
internal fun RoadDropdown(roads: List<RuleChapterRoad>, selection: PlayerSelection, request: PlaybackRequest) {
    var open by remember(request) { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text("线路 ${request.road + 1}")
            Icon(Icons.Default.KeyboardArrowDown, "切换线路")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            roads.forEachIndexed { idx, road ->
                DropdownMenuItem(
                    text = { Text("线路 ${idx + 1} · ${road.episodes.size} 集") },
                    enabled = road.episodes.isNotEmpty(),
                    onClick = {
                        open = false
                        selection.switch(request, idx)
                    },
                )
            }
        }
    }
}

@Composable
internal fun RoadPicker(roads: List<RuleChapterRoad>, selection: PlayerSelection) {
    val choice = selection.choice ?: return
    val cancel = { selection.cancelChoice(choice) }
    val reason = when (choice.reason) {
        null -> {
            // Back must also cancel a slow match, before the dialog exists.
            BackHandler(onBack = cancel)
            return
        }
        RoadMatch.Choose.MISSING -> "这条线路没有匹配的剧集，请手动选择"
        RoadMatch.Choose.DUPLICATE -> "有多个相同集数，请手动选择"
        RoadMatch.Choose.UNCERTAIN -> "无法确认是否为同一集，请手动选择"
    }
    val origin = choice.origin
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = cancel) {
        Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("切换到线路 ${choice.target + 1}", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = cancel) { Text("取消") }
                }
                HorizontalDivider()
                // Keep the cancel action visible even on short landscape windows at large font sizes.
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    item {
                        Column(
                            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val current = origin.episode?.title?.takeIf { it.isNotBlank() } ?: "第 ${origin.row + 1} 项"
                            Text("当前 · 线路 ${origin.road + 1} · $current", style = MaterialTheme.typography.bodyMedium)
                            Text(reason, style = MaterialTheme.typography.bodyMedium, color = colors.primary)
                            Text("已下载的剧集优先播放离线版本", style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                    }
                    itemsIndexed(roads[choice.target].episodes) { row, episode ->
                        Surface(onClick = { selection.choose(choice, row) }, color = colors.surfaceContainerHigh) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text((row + 1).toString(), Modifier.width(48.dp),
                                    color = colors.primary, style = MaterialTheme.typography.labelLarge)
                                Text(episode.title.ifBlank { "未命名剧集" }, fontWeight = FontWeight.Medium,
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}
