package io.github.red060324.kirastream.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.displayCutoutPadding
import io.github.red060324.kirastream.data.rule.RuleChapterRoad

/** Pure availability rule for the fullscreen episode drawer. */
internal fun canOpenEpisodeDrawer(
    hasRule: Boolean,
    isOfflinePlayback: Boolean,
    roads: List<RuleChapterRoad>,
    activeRoadIndex: Int,
): Boolean {
    if (!hasRule || isOfflinePlayback) return false
    return roads.getOrNull(activeRoadIndex)?.episodes?.isNotEmpty() == true
}

/** Pure availability rule for road switching inside the drawer (requires >= 2 non-empty roads). */
internal fun canSwitchRoadInDrawer(
    canSwitch: Boolean,
    roads: List<RuleChapterRoad>,
): Boolean = canSwitch && roads.count { it.episodes.isNotEmpty() } > 1

/**
 * Fullscreen right-side episode and road drawer.
 * Owns only its open session token and lazy scroll position; all episode/road selection
 * delegates to [PlayerSelection] without maintaining a second index copy.
 */
@Composable
internal fun FullscreenEpisodeDrawer(
    sessionToken: Any,
    origin: PlaybackRequest,
    roads: List<RuleChapterRoad>,
    selection: PlayerSelection,
    onDismiss: () -> Unit,
) {
    val episodes = roads.getOrNull(origin.road)?.episodes.orEmpty()
    if (episodes.isEmpty()) return
    val subOverlayActive = selection.choice != null
    val allowRoadSwitch = canSwitchRoadInDrawer(selection.canSwitch, roads)

    // Back closes this drawer when no RoadPicker/matching sub-layer is on top.
    BackHandler(enabled = !subOverlayActive) { onDismiss() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(sessionToken) {
                // Absorb stray pointer events so gestures never penetrate to the video layer.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        // Scrim area outside the drawer closes the drawer without affecting playback.
        Box(
            modifier = Modifier
                .matchParentSize()
                .testTag("episode_drawer_scrim")
                .clickable(
                    enabled = !subOverlayActive,
                    interactionSource = null,
                    indication = null,
                    onClickLabel = "关闭选集",
                    onClick = onDismiss,
                ),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .widthIn(min = 286.dp, max = 380.dp)
                .fillMaxWidth(0.40f)
                .testTag("episode_drawer_panel"),
            color = Color(0xF5101929),
            contentColor = Color.White,
        ) {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF82CEFF))) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .displayCutoutPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Pinned header: always visible on short windows and large font scales.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "选集",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { if (!subOverlayActive) onDismiss() },
                            enabled = !subOverlayActive,
                            modifier = Modifier.testTag("episode_drawer_close"),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "关闭选集")
                        }
                    }

                    // Road selector row + episode count
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        if (allowRoadSwitch) {
                            DrawerRoadDropdown(
                                roads = roads,
                                origin = origin,
                                enabled = !subOverlayActive,
                                onSelectRoad = { target ->
                                    if (!subOverlayActive && selection.current(origin)) {
                                        selection.switch(origin, target, ownerTag = sessionToken)
                                    }
                                },
                            )
                        } else {
                            Text(
                                text = "线路 ${origin.road + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "共 ${episodes.size} 集",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                        )
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.14f))

                    // Initial scroll starts directly at the active row so long lists (e.g. ep 108/120)
                    // show the current episode immediately without an extra jump.
                    key(sessionToken) {
                        val gridState = rememberLazyGridState(
                            initialFirstVisibleItemIndex = origin.row.coerceIn(0, episodes.lastIndex),
                        )
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Adaptive(minSize = 84.dp),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("episode_drawer_grid"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 12.dp),
                        ) {
                            itemsIndexed(episodes) { idx, ep ->
                                val isCurrent = idx == origin.row
                                val colors = MaterialTheme.colorScheme
                                Surface(
                                    onClick = {
                                        if (!subOverlayActive && selection.current(origin)) {
                                            selection.selectRow(origin, idx)
                                            onDismiss()
                                        }
                                    },
                                    enabled = !subOverlayActive,
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isCurrent) colors.primary else Color(0xFF1D283B),
                                    contentColor = if (isCurrent) colors.onPrimary else Color.White,
                                    modifier = Modifier
                                        .semantics { selected = isCurrent }
                                        .testTag("episode_drawer_item_$idx"),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = 6.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = ep.title.ifBlank { "第 ${idx + 1} 集" },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerRoadDropdown(
    roads: List<RuleChapterRoad>,
    origin: PlaybackRequest,
    enabled: Boolean,
    onSelectRoad: (Int) -> Unit,
) {
    var expanded by remember(origin) { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { if (enabled) expanded = true },
            enabled = enabled,
            modifier = Modifier.testTag("episode_drawer_road_button"),
        ) {
            Text("线路 ${origin.road + 1}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "抽屉切换线路")
        }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            roads.forEachIndexed { idx, road ->
                DropdownMenuItem(
                    text = { Text("线路 ${idx + 1} · ${road.episodes.size} 集") },
                    enabled = road.episodes.isNotEmpty(),
                    onClick = {
                        expanded = false
                        onSelectRoad(idx)
                    },
                )
            }
        }
    }
}
