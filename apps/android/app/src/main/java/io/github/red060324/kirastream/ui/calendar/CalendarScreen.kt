package io.github.red060324.kirastream.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.ui.designsystem.KiraAnimeGridCard
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import java.time.LocalDate

private val WEEKDAY_LABELS = listOf(
    1 to "周一",
    2 to "周二",
    3 to "周三",
    4 to "周四",
    5 to "周五",
    6 to "周六",
    7 to "周日",
)

private val ROOM_CODE_REGEX = Regex("""(?i)(?:room=|房间号[：:\s]*)([A-Z0-9]{6})|\b([A-Z0-9]{6})\b""")

fun extractRoomCodeFromInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.length == 6 && trimmed.all { it.isLetterOrDigit() }) {
        return trimmed.uppercase()
    }
    val match = ROOM_CODE_REGEX.find(trimmed)
    val g1 = match?.groupValues?.getOrNull(1).orEmpty()
    val g2 = match?.groupValues?.getOrNull(2).orEmpty()
    return (g1.ifEmpty { g2 }).uppercase()
}

@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    installedRulesCount: Int,
    recentHistory: List<LocalWatchRecord> = emptyList(),
    onOpenOnboarding: () -> Unit,
    onJoinWatchParty: (String) -> Unit,
    joinRoomError: String? = null,
    onDismissJoinRoomError: () -> Unit = {},
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val todayWeekday = remember { LocalDate.now().dayOfWeek.value }
    var showJoinDialog by remember { mutableStateOf(false) }
    var roomInput by remember { mutableStateOf("") }

    if (showJoinDialog) {
        AlertDialog(
            onDismissRequest = { showJoinDialog = false },
            title = { Text("加入一起看房间") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "输入好友分享的 6 位房间号，或直接粘贴整段邀请链接：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = roomInput,
                        onValueChange = { roomInput = it },
                        singleLine = false,
                        maxLines = 3,
                        label = { Text("房间号或分享链接") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val code = extractRoomCodeFromInput(roomInput)
                        if (code.isNotEmpty()) {
                            showJoinDialog = false
                            roomInput = ""
                            onJoinWatchParty(code)
                        }
                    },
                ) {
                    Text("立即进房")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJoinDialog = false }) { Text("取消") }
            },
        )
    }

    if (joinRoomError != null) {
        AlertDialog(
            onDismissRequest = onDismissJoinRoomError,
            title = { Text("无法加入房间") },
            text = { Text(joinRoomError) },
            confirmButton = {
                TextButton(onClick = onDismissJoinRoomError) { Text("知道了") }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "新番放送",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(
                    onClick = { showJoinDialog = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("一起看", style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = { viewModel.refresh() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新放送表")
                }
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        ) {
            items(WEEKDAY_LABELS) { (dayId, label) ->
                val text = if (dayId == todayWeekday) "$label · 今日" else label
                FilterChip(
                    selected = state.selectedWeekday == dayId,
                    onClick = { viewModel.selectWeekday(dayId) },
                    label = { Text(text) },
                )
            }
        }

        when {
            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.errorMessage != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    KiraStateView(
                        icon = Icons.Rounded.CloudOff,
                        title = "放送表加载失败",
                        subtitle = state.errorMessage ?: "请检查网络连接后重试",
                        actionLabel = "重新加载",
                        onAction = { viewModel.refresh() },
                    )
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (installedRulesCount == 0) {
                        item(span = { GridItemSpan(3) }) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "尚未配置番剧来源规则",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                        Text(
                                            text = "一键安装推荐规则后即可在详情页多源选集观看",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Button(onClick = onOpenOnboarding) {
                                        Text("去安装")
                                    }
                                }
                            }
                        }
                    }

                    if (recentHistory.isNotEmpty()) {
                        item(span = { GridItemSpan(3) }) {
                            ContinueWatchingStrip(
                                items = recentHistory.take(8),
                                onItemClick = { onAnimeClick(it.bgmId) },
                            )
                        }
                    }

                    items(state.activeItems, key = { it.bgmId }) { anime ->
                        KiraAnimeGridCard(
                            title = anime.displayTitle,
                            subtitle = anime.airDate,
                            coverUrl = anime.coverUrl,
                            rating = anime.rating,
                            onClick = { onAnimeClick(anime.bgmId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingStrip(
    items: List<LocalWatchRecord>,
    onItemClick: (LocalWatchRecord) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Text(
            text = "继续观看",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.bgmId }) { rec ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .width(220.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onItemClick(rec) },
                ) {
                    Column {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(44.dp)
                                    .aspectRatio(0.75f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            ) {
                                if (rec.coverUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = rec.coverUrl,
                                        contentDescription = rec.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rec.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = rec.episodeTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "继续观看",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (rec.durationMs > 0L) {
                            LinearProgressIndicator(
                                progress = { rec.progressFraction },
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AnimePosterCard(
    anime: AnimeSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    KiraAnimeGridCard(
        title = anime.displayTitle,
        subtitle = anime.title,
        coverUrl = anime.coverUrl,
        rating = anime.rating,
        onClick = onClick,
        modifier = modifier,
    )
}
