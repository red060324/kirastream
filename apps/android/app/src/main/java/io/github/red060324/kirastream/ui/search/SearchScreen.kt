package io.github.red060324.kirastream.ui.search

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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
    "慢热治愈的奇幻公路冒险番，节奏舒服不胃痛",
    "男主智商在线、逻辑严密的时间轮回悬疑神作",
    "适合吃饭看的爆笑沙雕日常喜剧，全程零刀子",
    "青春少女组建摇滚乐队，音乐好听情感细腻",
    "经费燃烧、打戏作画炸裂的近五年高分战斗番",
    "多线叙事伏笔精妙、结局神反转的冷门佳作",
)

private val AI_QUICK_MODIFIERS = listOf(
    "零刀子",
    "智商在线",
    "作画炸裂",
    "已完结",
    "节奏轻快",
    "近五年高分",
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    initialMode: SearchMode? = null,
    prefillAiPrompt: String? = null,
    onConsumePrefillPrompt: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = {
                    Text(
                        if (state.mode == SearchMode.AI_SEMANTIC) {
                            "描述想看的剧情、氛围或排雷条件..."
                        } else {
                            "输入番剧中文或日文名..."
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.submitSearch() }),
            )
            Button(onClick = { viewModel.submitSearch() }) {
                Text(if (state.mode == SearchMode.AI_SEMANTIC) "寻番" else "搜索")
            }
        }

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
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(state.items, key = { it.bgmId }) { anime ->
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
            state.hasSearched -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    KiraStateView(
                        icon = Icons.Default.Search,
                        title = "未找到匹配番剧",
                        subtitle = "可以换一种说法或缩短关键词再试一次",
                    )
                }
            }
            else -> {
                // Calm inspiration state for AI semantic discovery
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    if (state.mode == SearchMode.AI_SEMANTIC) {
                        Text(
                            text = "点选氛围 / 排雷条件快速拼装",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AI_QUICK_MODIFIERS.forEach { tag ->
                                AssistChip(
                                    onClick = {
                                        val next = if (state.query.isBlank()) tag else "${state.query.trim()}，$tag"
                                        viewModel.onQueryChange(next)
                                    },
                                    label = { Text("+ $tag", style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                    Text(
                        text = if (state.mode == SearchMode.AI_SEMANTIC) "试试这样问 AI 导视" else "热门搜索示例",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AI_INSPIRATION_PROMPTS.forEach { prompt ->
                            SuggestionChip(
                                onClick = { viewModel.runAiPrompt(prompt) },
                                label = { Text(prompt, style = MaterialTheme.typography.bodySmall) },
                            )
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
            .clickable(onClick = onClick),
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
                    AsyncImage(
                        model = hit.anime.coverUrl,
                        contentDescription = hit.anime.displayTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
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
