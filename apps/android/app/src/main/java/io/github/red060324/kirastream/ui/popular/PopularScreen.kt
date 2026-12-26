package io.github.red060324.kirastream.ui.popular

import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.diagnostics.afterContentDraw
import io.github.red060324.kirastream.diagnostics.contentResult
import io.github.red060324.kirastream.ui.designsystem.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.ui.designsystem.KiraAnimeGridCard
import io.github.red060324.kirastream.ui.designsystem.KiraPosterGridSkeleton
import io.github.red060324.kirastream.ui.designsystem.KiraScrollToTopFab
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PopularScreen(
    viewModel: PopularViewModel,
    installedRulesCount: Int,
    recentHistory: List<LocalWatchRecord> = emptyList(),
    onOpenOnboarding: () -> Unit,
    onOpenKeywordSearch: () -> Unit,
    onOpenAiSearch: () -> Unit,
    onAnimeClick: (Long) -> Unit,
    showTopSearchRow: Boolean = true,
    startup: Measurement? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    androidx.compose.runtime.DisposableEffect(startup) {
        onDispose { startup?.interrupt() }
    }
    val gridStates = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.runtime.saveable.listSaver<MutableMap<PopularFeedKey, LazyGridState>, Any>(
            save = { states -> states.flatMap { (key, grid) ->
                listOf(key.sort.name, key.tag, grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
            } },
            restore = { saved ->
                saved.chunked(4).associateTo(mutableMapOf()) { row ->
                    PopularFeedKey(PopularSortOption.valueOf(row[0] as String), row[1] as String) to
                        LazyGridState(row[2] as Int, row[3] as Int)
                }
            },
        ),
    ) { mutableMapOf<PopularFeedKey, LazyGridState>() }
    val activeGridState = gridStates.getOrPut(state.activeFeedKey) { LazyGridState() }
    val scope = rememberCoroutineScope()
    val coverUrls = remember(state.items) { state.items.map { it.coverUrl } }
    PreloadPosters(activeGridState, coverUrls)
    val showScrollToTop by remember(activeGridState) {
        derivedStateOf { activeGridState.firstVisibleItemIndex >= 6 }
    }
    var showGenreSheet by remember { mutableStateOf(false) }

    if (showGenreSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGenreSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "按题材筛选 · ${state.activeSort.label}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.activeTag.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                viewModel.selectTag("")
                                showGenreSheet = false
                            },
                        ) {
                            Text("重置")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = state.activeTag.isEmpty(),
                        onClick = {
                            viewModel.selectTag("")
                            showGenreSheet = false
                        },
                        label = { Text("全部题材") },
                    )
                    POPULAR_GENRE_TAGS.forEach { tag ->
                        FilterChip(
                            selected = state.activeTag == tag,
                            onClick = {
                                viewModel.selectTag(tag)
                                showGenreSheet = false
                            },
                            label = { Text(tag) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (showTopSearchRow) {
        // Top search capsule + prominent AI semantic discovery shortcut
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onOpenKeywordSearch),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "搜索番剧",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "搜番名、声优或关键词...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            FilledTonalButton(
                onClick = onOpenAiSearch,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "AI 找番",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        }

        // Clean 2-tier filter bar: 3 primary sort modes (近期热播 / 高分榜 / 热度总榜) + pinned right Genre filter
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PopularSortOption.entries.forEach { option ->
                    FilterChip(
                        selected = state.activeSort == option,
                        onClick = {
                            if (state.activeSort == option) {
                                scope.launch { activeGridState.animateScrollToItem(0) }
                            } else {
                                viewModel.selectSort(option)
                            }
                        },
                        label = { Text(option.label, maxLines = 1) },
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilterChip(
                selected = state.activeTag.isNotEmpty(),
                onClick = { showGenreSheet = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "题材筛选",
                        modifier = Modifier.size(16.dp),
                    )
                },
                trailingIcon = if (state.activeTag.isNotEmpty()) {
                    {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "清除题材筛选",
                            modifier = Modifier
                                .size(15.dp)
                                .clickable { viewModel.selectTag("") },
                        )
                    }
                } else {
                    null
                },
                label = {
                    Text(
                        text = state.activeTag.ifEmpty { "筛选" },
                        maxLines = 1,
                    )
                },
            )
        }

        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .afterContentDraw(
                    startup,
                    contentResult(
                        loading = state.items.isEmpty() && (state.isLoading || state.isRefreshing),
                        hasRows = state.items.isNotEmpty(),
                        failed = state.items.isEmpty() && state.errorMessage != null,
                    ),
                )
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                state.isLoading && state.items.isEmpty() -> {
                    KiraPosterGridSkeleton()
                }
                state.errorMessage != null && state.items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "推荐片库加载失败",
                            subtitle = state.errorMessage ?: "请检查网络连接后重试",
                            actionLabel = "重新加载",
                            onAction = { viewModel.refresh() },
                        )
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        state = activeGridState,
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize(),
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
                            PopularContinueWatchingStrip(
                                items = recentHistory.take(8),
                                onItemClick = { onAnimeClick(it.bgmId) },
                            )
                        }
                    }

                    // Subtle AI semantic discovery inspiration banner
                    item(span = { GridItemSpan(3) }) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenAiSearch),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "不知道看什么？试试 AI 语义导视",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                    Text(
                                        text = "描述剧情、氛围或排雷条件，精准挑出你想看的番",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    itemsIndexed(state.items, key = { _, it -> it.bgmId }) { index, anime ->
                        if (index >= state.items.size - 6 && state.hasMore && !state.isLoadingMore) {
                            LaunchedEffect(state.items.size) {
                                viewModel.loadMore()
                            }
                        }
                        KiraAnimeGridCard(
                            posterId = anime.bgmId,
                            title = anime.displayTitle,
                            airDate = anime.airDate,
                            coverUrl = anime.coverUrl,
                            rating = anime.rating,
                            onClick = { onAnimeClick(anime.bgmId) },
                        )
                    }

                    if (state.isLoadingMore) {
                        item(span = { GridItemSpan(3) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                            }
                        }
                    }
                }
            }
            }

            KiraScrollToTopFab(
                visible = showScrollToTop && state.items.isNotEmpty(),
                onClick = { scope.launch { activeGridState.animateScrollToItem(0) } },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun PopularContinueWatchingStrip(
    items: List<LocalWatchRecord>,
    onItemClick: (LocalWatchRecord) -> Unit,
) {
    val posters = LocalPosters.current
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Text(
            text = "继续观看",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.bgmId }) { rec ->
                val key = rememberPosterKey(rec.bgmId)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .width(216.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { posters.last = PosterSeed(rec.bgmId, rec.title, rec.coverUrl, 0.0, key); onItemClick(rec) },
                ) {
                    Column {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .aspectRatio(0.75f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            ) {
                                if (rec.coverUrl.isNotBlank()) {
                                    Poster(rec.coverUrl, rec.title, key, Modifier.fillMaxSize())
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
