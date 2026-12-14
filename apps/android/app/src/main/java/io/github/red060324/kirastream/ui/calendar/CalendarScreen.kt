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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.ui.theme.KiraAmber
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted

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
    onOpenOnboarding: () -> Unit,
    onJoinWatchParty: (String) -> Unit,
    joinRoomError: String? = null,
    onDismissJoinRoomError: () -> Unit = {},
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showJoinDialog by remember { mutableStateOf(false) }
    var roomInput by remember { mutableStateOf("") }

    if (showJoinDialog) {
        AlertDialog(
            onDismissRequest = { showJoinDialog = false },
            title = { Text("加入一起看房间") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "输入好友分享的 6 位房间号，或直接粘贴整段邀请链接/文案：",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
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
                TextButton(onClick = { showJoinDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (joinRoomError != null) {
        AlertDialog(
            onDismissRequest = onDismissJoinRoomError,
            title = { Text("无法加入房间") },
            text = { Text(joinRoomError) },
            confirmButton = {
                TextButton(onClick = onDismissJoinRoomError) {
                    Text("知道了")
                }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "每日新番放送",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { showJoinDialog = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("一起看", style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = { viewModel.refresh() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新放送表")
                }
            }
        }

        if (installedRulesCount == 0) {
            Card(
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "尚未配置播放规则",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "导入你的规则仓库或本地 JSON 规则后即可在详情页多线路选集播放",
                            style = MaterialTheme.typography.labelSmall,
                            color = KiraTextMuted,
                        )
                    }
                    Button(onClick = onOpenOnboarding) {
                        Text("去配置")
                    }
                }
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(WEEKDAY_LABELS) { (dayId, label) ->
                FilterChip(
                    selected = state.selectedWeekday == dayId,
                    onClick = { viewModel.selectWeekday(dayId) },
                    label = { Text(label) },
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
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = state.errorMessage ?: "加载失败",
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { viewModel.refresh() }) {
                            Text("重试")
                        }
                    }
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.activeItems, key = { it.bgmId }) { anime ->
                        AnimePosterCard(anime = anime, onClick = { onAnimeClick(anime.bgmId) })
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
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = KiraSurface),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(Color(0xFF1A2030)),
            ) {
                if (anime.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = anime.coverUrl,
                        contentDescription = anime.displayTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xCC090B10))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = null,
                        tint = KiraAmber,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = CatalogFormatters.formatRating(anime.rating),
                        style = MaterialTheme.typography.labelSmall,
                        color = KiraAmber,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = anime.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = anime.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = KiraTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
