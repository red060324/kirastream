package io.github.red060324.kirastream.ui.search

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.InterruptOnExit
import io.github.red060324.kirastream.diagnostics.afterContentDraw
import io.github.red060324.kirastream.ui.designsystem.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.ui.designsystem.KiraAnimeGridCard
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import io.github.red060324.kirastream.ui.theme.KiraAmber

private val AI_INSPIRATION_PROMPTS = listOf(
    "慢热治愈的奇幻公路番，不胃痛",
    "智商在线的时间轮回悬疑神作",
    "适合下饭的爆笑沙雕日常，零刀子",
    "青春少女组乐队，音乐好听细腻",
    "近五年作画炸裂的高分战斗番",
    "多线伏笔精妙、结局反转的冷门佳作",
    "节奏轻快的异世界种田治愈番",
    "画风唯美、情感真挚的青春恋爱电影",
    "已完结的硬核科幻机战神作",
)

private const val AI_VISIBLE_PROMPT_COUNT = 3

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    initialMode: SearchMode? = null,
    prefillAiPrompt: String? = null,
    onConsumePrefillPrompt: () -> Unit = {},
    prefillKeywordQuery: String? = null,
    onConsumePrefillKeywordQuery: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    InterruptOnExit(viewModel, viewModel::leaveSearch)
    var promptBatchIndex by remember { mutableIntStateOf(0) }
    val batchCount = (AI_INSPIRATION_PROMPTS.size / AI_VISIBLE_PROMPT_COUNT).coerceAtLeast(1)
    val visiblePrompts = remember(promptBatchIndex) {
        val start = (promptBatchIndex % batchCount) * AI_VISIBLE_PROMPT_COUNT
        AI_INSPIRATION_PROMPTS.subList(start, (start + AI_VISIBLE_PROMPT_COUNT).coerceAtMost(AI_INSPIRATION_PROMPTS.size))
    }

    LaunchedEffect(initialMode) {
        if (initialMode != null) {
            viewModel.setMode(initialMode)
        }
    }

    LaunchedEffect(prefillAiPrompt) {
        val p = prefillAiPrompt?.trim()
        if (!p.isNullOrEmpty()) {
            onConsumePrefillPrompt()
            viewModel.runAiPrompt(p)
        }
    }

    LaunchedEffect(prefillKeywordQuery) {
        val q = prefillKeywordQuery?.trim()
        if (!q.isNullOrEmpty()) {
            onConsumePrefillKeywordQuery()
            viewModel.runKeywordQuery(q)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            }
            Text(
                text = "搜索与 AI 找番",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = state.mode == SearchMode.AI_SEMANTIC,
                onClick = { viewModel.setMode(SearchMode.AI_SEMANTIC) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                icon = {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            ) {
                Text("AI 语义导视")
            }
            SegmentedButton(
                selected = state.mode == SearchMode.KEYWORD,
                onClick = { viewModel.setMode(SearchMode.KEYWORD) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                icon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            ) {
                Text("精确搜番名")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(999.dp),
            placeholder = {
                Text(
                    if (state.mode == SearchMode.AI_SEMANTIC) {
                        "描述想看的剧情、氛围或排雷条件..."
                    } else {
                        "输入番名，或 tag:标签（如 tag:科幻）..."
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingIcon = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 6.dp),
                ) {
                    if (state.query.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.onQueryChange("") },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "清空输入",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    FilledIconButton(
                        onClick = { viewModel.submitSearch() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (state.mode == SearchMode.AI_SEMANTIC) {
                                Icons.Default.AutoAwesome
                            } else {
                                Icons.Default.Search
                            },
                            contentDescription = if (state.mode == SearchMode.AI_SEMANTIC) "寻番" else "搜索",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { viewModel.submitSearch() }),
        )

        Spacer(modifier = Modifier.height(12.dp))

        when {
            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = if (state.mode == SearchMode.AI_SEMANTIC) "百炼大模型正在全网片库为你甄选..." else "正在检索 Bangumi 片库...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            state.errorMessage != null -> {
                Box(
                    modifier = Modifier.fillMaxSize().afterContentDraw(state.measurement, OperationResult.FAILURE),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraStateView(
                        icon = Icons.Default.Search,
                        title = "检索遇到问题",
                        subtitle = state.errorMessage ?: "",
                        actionLabel = "重试",
                        onAction = { viewModel.submitSearch() },
                    )
                }
            }
            state.mode == SearchMode.AI_SEMANTIC && state.aiHits.isNotEmpty() -> {
                LazyColumn(
                    modifier = Modifier.afterContentDraw(state.measurement),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.aiHits, key = { it.anime.bgmId }) { hit ->
                        AiRecommendationCard(
                            hit = hit,
                            onClick = { onAnimeClick(hit.anime.bgmId) },
                        )
                    }
                }
            }
            state.mode == SearchMode.KEYWORD && state.items.isNotEmpty() -> {
                LazyVerticalGrid(
                    modifier = Modifier.afterContentDraw(state.measurement),
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(state.items, key = { it.bgmId }) { anime ->
                        KiraAnimeGridCard(
                            posterId = anime.bgmId,
                            title = anime.displayTitle,
                            airDate = anime.airDate,
                            coverUrl = anime.coverUrl,
                            rating = anime.rating,
                            onClick = { onAnimeClick(anime.bgmId) },
                        )
                    }
                }
            }
            state.hasSearched -> {
                Box(
                    modifier = Modifier.fillMaxSize().afterContentDraw(state.measurement, OperationResult.EMPTY),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraStateView(
                        icon = Icons.Default.Search,
                        title = "未找到匹配番剧",
                        subtitle = "可以换一种说法或缩短关键词再试一次",
                    )
                }
            }
            else -> {
                // Clean, low-noise inspiration list (3 concise prompts + rotate button)
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (state.mode == SearchMode.AI_SEMANTIC) "试试这样问 AI 导视" else "猜你想找",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { promptBatchIndex = (promptBatchIndex + 1) % batchCount },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("换一批", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    visiblePrompts.forEach { prompt ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { viewModel.runAiPrompt(prompt) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiRecommendationCard(
    hit: AiRecommendHit,
    onClick: () -> Unit,
) {
    val posters = LocalPosters.current
    val key = rememberPosterKey(hit.anime.bgmId)
    val primaryReason = hit.matchedReasons.firstOrNull { it.startsWith("✨") }
        ?: hit.matchedReasons.firstOrNull()
    val displayTags = hit.tags.ifEmpty {
        hit.matchedReasons.filterNot { it == primaryReason }
    }.take(4)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable { posters.last = PosterSeed(hit.anime.bgmId, hit.anime.displayTitle, hit.anime.coverUrl, 0.0, key); onClick() },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(86.dp)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                if (hit.anime.coverUrl.isNotBlank()) {
                    Poster(hit.anime.coverUrl, hit.anime.displayTitle, key, Modifier.fillMaxSize())
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = hit.anime.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (hit.anime.rating > 0.0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = KiraAmber,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = CatalogFormatters.formatRating(hit.anime.rating),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = KiraAmber,
                            )
                        }
                    }
                }
                if (hit.anime.airDate.isNotBlank()) {
                    Text(
                        text = "首播 ${hit.anime.airDate}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!primaryReason.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = primaryReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                }
                if (hit.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = hit.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (displayTags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        displayTags.forEach { tag ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
