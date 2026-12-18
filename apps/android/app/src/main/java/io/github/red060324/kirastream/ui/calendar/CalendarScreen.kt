package io.github.red060324.kirastream.ui.calendar

import io.github.red060324.kirastream.ui.designsystem.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.ui.designsystem.KiraAnimeGridCard
import io.github.red060324.kirastream.ui.designsystem.KiraPosterGridSkeleton
import io.github.red060324.kirastream.ui.designsystem.KiraScrollToTopFab
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    onJoinWatchParty: (String) -> Unit,
    joinRoomError: String? = null,
    onDismissJoinRoomError: () -> Unit = {},
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val todayWeekday = remember { LocalDate.now().dayOfWeek.value }
    val currentSeason = remember { SeasonSelection.current() }
    var showJoinDialog by remember { mutableStateOf(false) }
    var showSeasonSheet by remember { mutableStateOf(false) }
    var roomInput by remember { mutableStateOf("") }

    val pagerState = rememberPagerState(
        initialPage = (state.selectedWeekday - 1).coerceIn(0, 6),
        pageCount = { 7 },
    )
    val weekRowState = rememberLazyListState()
    val dayGridStates = remember { List(7) { LazyGridState() } }
    val activeDayGridState = dayGridStates[pagerState.currentPage.coerceIn(0, 6)]
    val showScrollToTop by remember(activeDayGridState) {
        derivedStateOf { activeDayGridState.firstVisibleItemIndex >= 6 }
    }
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage) {
        val targetWeekday = pagerState.currentPage + 1
        if (state.selectedWeekday != targetWeekday) {
            viewModel.selectWeekday(targetWeekday)
        }
        weekRowState.animateScrollToItem(pagerState.currentPage)
    }

    LaunchedEffect(state.sortMode, state.selectedSeason) {
        dayGridStates.forEach { it.scrollToItem(0) }
    }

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

    if (showSeasonSheet) {
        SeasonPickerBottomSheet(
            selected = state.selectedSeason,
            current = currentSeason,
            onSelect = { chosen ->
                showSeasonSheet = false
                viewModel.selectSeason(chosen)
            },
            onDismiss = { showSeasonSheet = false },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header: Season selector pill + Watch Party + Refresh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showSeasonSheet = true }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(
                    text = state.selectedSeason.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = "切换放送季度",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!state.isCurrentSeason) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { viewModel.resetToCurrentSeason() },
                    ) {
                        Text(
                            text = "回本季",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(
                    onClick = { showJoinDialog = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("一起看", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Direct 1-tap inline Sort Bar (no buried options sheet!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SwapVert,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "排序",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TimelineSortMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.sortMode == mode,
                    onClick = { viewModel.selectSortMode(mode) },
                    label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                )
            }
        }

        // Weekday selector synced with HorizontalPager
        LazyRow(
            state = weekRowState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        ) {
            items(WEEKDAY_LABELS) { (dayId, label) ->
                val dayText = buildString {
                    append(label)
                    if (state.isCurrentSeason && dayId == todayWeekday) append(" · 今日")
                }
                FilterChip(
                    selected = state.selectedWeekday == dayId,
                    onClick = {
                        if (state.selectedWeekday == dayId) {
                            scope.launch { dayGridStates[(dayId - 1).coerceIn(0, 6)].animateScrollToItem(0) }
                        } else {
                            viewModel.selectWeekday(dayId)
                            scope.launch { pagerState.animateScrollToPage(dayId - 1) }
                        }
                    },
                    label = { Text(dayText) },
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                state.isLoading -> {
                    KiraPosterGridSkeleton()
                }
                state.errorMessage != null -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "时间表加载失败",
                            subtitle = state.errorMessage ?: "请检查网络连接后重试",
                            actionLabel = "重新加载",
                            onAction = { viewModel.refresh() },
                        )
                    }
                }
                else -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { pageIndex ->
                        val dayId = pageIndex + 1
                        val dayItems = state.sortedItemsFor(dayId)
                        if (pageIndex == pagerState.currentPage) PreloadPosters(dayGridStates[pageIndex], dayItems.map { it.coverUrl })
                        if (dayItems.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                KiraStateView(
                                    icon = Icons.Rounded.CalendarMonth,
                                    title = "这一天暂无放送",
                                    subtitle = "可左右滑动查看其他星期，或点击顶部切换历史季度",
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                state = dayGridStates[pageIndex],
                                columns = GridCells.Fixed(3),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(dayItems, key = { it.bgmId }) { anime ->
                                    KiraAnimeGridCard(
                            posterId = anime.bgmId,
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

            KiraScrollToTopFab(
                visible = showScrollToTop && !state.isLoading && state.errorMessage == null,
                onClick = { scope.launch { activeDayGridState.animateScrollToItem(0) } },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeasonPickerBottomSheet(
    selected: SeasonSelection,
    current: SeasonSelection,
    onSelect: (SeasonSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    val years = remember(current.year) { (0 until 15).map { current.year - it } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "切换放送季度",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "当前正在查看 ${selected.displayTitle} (${selected.monthRangeLabel})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected != current) {
                    TextButton(onClick = { onSelect(current) }) {
                        Text("回到本季")
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
                modifier = Modifier.height(380.dp),
            ) {
                items(years, key = { it }) { yr ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${yr}年",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(1 to "1月冬", 2 to "4月春", 3 to "7月夏", 4 to "10月秋").forEach { (s, label) ->
                                val candidate = SeasonSelection(yr, s)
                                val isFuture = yr > current.year || (yr == current.year && s > current.season)
                                val isSelected = candidate == selected
                                Surface(
                                    color = when {
                                        isSelected -> MaterialTheme.colorScheme.primary
                                        isFuture -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
                                        else -> MaterialTheme.colorScheme.surfaceContainer
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(enabled = !isFuture) { onSelect(candidate) },
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = when {
                                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                                isFuture -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                                else -> MaterialTheme.colorScheme.onSurface
                                            },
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
fun AnimePosterCard(
    anime: AnimeSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    KiraAnimeGridCard(
                            posterId = anime.bgmId,
        title = anime.displayTitle,
        subtitle = anime.title,
        coverUrl = anime.coverUrl,
        rating = anime.rating,
        onClick = onClick,
        modifier = modifier,
    )
}
