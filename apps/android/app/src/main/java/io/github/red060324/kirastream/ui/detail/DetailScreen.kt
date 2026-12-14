package io.github.red060324.kirastream.ui.detail

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleSearchHit
import io.github.red060324.kirastream.data.rule.WebViewStreamSniffer
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.ui.theme.KiraAmber
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    viewModel: DetailViewModel,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    adBlockerEnabled: Boolean = true,
    onBack: () -> Unit,
    onPlayStream: (episodeId: Long, streamUrl: String, title: String, referer: String?, userAgent: String?) -> Unit,
    onNavigateToRuleManager: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedRuleIndex by remember { mutableIntStateOf(0) }
    var searchHits by remember { mutableStateOf<List<RuleSearchHit>>(emptyList()) }
    var selectedHitIndex by remember { mutableIntStateOf(0) }
    var roads by remember { mutableStateOf<List<RuleChapterRoad>>(emptyList()) }
    var selectedRoadIndex by remember { mutableIntStateOf(0) }
    var ruleLoadingMsg by remember { mutableStateOf<String?>(null) }
    var sniffStatusMsg by remember { mutableStateOf<String?>(null) }

    val activeRule = installedRules.getOrNull(selectedRuleIndex)

    // Auto-search selected Kazumi rule when detail loads or user switches rule tab
    LaunchedEffect(state.detail?.anime?.bgmId, activeRule?.name) {
        val detail = state.detail ?: return@LaunchedEffect
        val rule = activeRule ?: return@LaunchedEffect
        searchHits = emptyList()
        roads = emptyList()
        selectedHitIndex = 0
        selectedRoadIndex = 0
        ruleLoadingMsg = "正在通过「${rule.name}」检索片源..."

        val query = detail.anime.displayTitle.trim()
        ruleEngine.search(rule, query)
            .onSuccess { hits ->
                searchHits = hits
                if (hits.isEmpty()) {
                    ruleLoadingMsg = "「${rule.name}」未检索到《$query》相关条目"
                } else {
                    ruleLoadingMsg = null
                }
            }
            .onFailure { err ->
                ruleLoadingMsg = "检索失败：${err.message}"
            }
    }

    // Auto-fetch chapter roads when a search hit is selected
    val activeHit = searchHits.getOrNull(selectedHitIndex)
    LaunchedEffect(activeRule?.name, activeHit?.detailUrl) {
        val rule = activeRule ?: return@LaunchedEffect
        val hit = activeHit ?: return@LaunchedEffect
        roads = emptyList()
        selectedRoadIndex = 0
        ruleLoadingMsg = "正在解析《${hit.title}》选集线路..."

        ruleEngine.fetchChapterRoads(rule, hit.detailUrl)
            .onSuccess { fetchedRoads ->
                roads = fetchedRoads
                ruleLoadingMsg = if (fetchedRoads.isEmpty()) "未解析到可用播放线路" else null
            }
            .onFailure { err ->
                ruleLoadingMsg = "解析选集失败：${err.message}"
            }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.detail?.anime?.displayTitle ?: "番剧详情", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        when {
            state.isLoading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            state.errorMessage != null -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.errorMessage ?: "加载失败", color = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { viewModel.load() }) { Text("重试") }
                    }
                }
            }
            state.detail != null -> {
                val detail = state.detail!!
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        AsyncImage(
                            model = detail.anime.coverUrl,
                            contentDescription = detail.anime.displayTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(128.dp)
                                .aspectRatio(0.75f)
                                .clip(RoundedCornerShape(12.dp)),
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = detail.anime.displayTitle,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = detail.anime.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = KiraTextMuted,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "评分 ${CatalogFormatters.formatRating(detail.anime.rating)}",
                                color = KiraAmber,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    onPlayStream(
                                        detail.anime.bgmId * 100L + 1L,
                                        detail.demoStreamUrl,
                                        "${detail.anime.displayTitle} · 演示播放",
                                        null,
                                        null,
                                    )
                                },
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("播放演示源")
                            }
                        }
                    }

                    // Kazumi Rule Multi-Source & Sniffer Card
                    Spacer(modifier = Modifier.height(16.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = KiraSurface),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "在线规则线路 (Kazumi 引擎)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (installedRules.isEmpty()) {
                                Text(
                                    text = "尚未导入任何自定义规则。导入 Kazumi 兼容 JSON 规则后，此处会自动检索多线路选集并嗅探无广告高清流播放。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = KiraTextMuted,
                                )
                                OutlinedButton(onClick = onNavigateToRuleManager) {
                                    Text("前往导入规则")
                                }
                            } else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    installedRules.forEachIndexed { idx, r ->
                                        FilterChip(
                                            selected = idx == selectedRuleIndex,
                                            onClick = { selectedRuleIndex = idx },
                                            label = { Text(r.name) },
                                        )
                                    }
                                }

                                if (searchHits.size > 1) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        searchHits.take(6).forEachIndexed { idx, hit ->
                                            FilterChip(
                                                selected = idx == selectedHitIndex,
                                                onClick = { selectedHitIndex = idx },
                                                label = { Text(hit.title, maxLines = 1) },
                                            )
                                        }
                                    }
                                }

                                ruleLoadingMsg?.let { msg ->
                                    Text(msg, style = MaterialTheme.typography.bodySmall, color = KiraTextMuted)
                                }

                                if (roads.isNotEmpty()) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        roads.forEachIndexed { idx, road ->
                                            FilterChip(
                                                selected = idx == selectedRoadIndex,
                                                onClick = { selectedRoadIndex = idx },
                                                label = { Text("${road.name} (${road.episodes.size})") },
                                            )
                                        }
                                    }

                                    sniffStatusMsg?.let { msg ->
                                        Text(
                                            text = msg,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }

                                    val currentEpisodes = roads.getOrNull(selectedRoadIndex)?.episodes.orEmpty()
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        currentEpisodes.forEachIndexed { epIdx, ep ->
                                            OutlinedButton(
                                                onClick = {
                                                    val rule = activeRule ?: return@OutlinedButton
                                                    val epId = detail.anime.bgmId * 100L + (epIdx + 1L)
                                                    sniffStatusMsg = "正在嗅探「${ep.title}」真实视频流 (最长 15s)..."
                                                    scope.launch {
                                                        val sniffed = WebViewStreamSniffer.sniff(
                                                            context = context,
                                                            episodePageUrl = ep.url,
                                                            rule = rule,
                                                            adBlockerEnabled = adBlockerEnabled,
                                                        )
                                                        if (sniffed != null) {
                                                            sniffStatusMsg = null
                                                            onPlayStream(
                                                                epId,
                                                                sniffed.streamUrl,
                                                                "${detail.anime.displayTitle} · ${ep.title}",
                                                                sniffed.referer,
                                                                sniffed.userAgent,
                                                            )
                                                        } else {
                                                            sniffStatusMsg = "未能嗅探到 .m3u8/.mp4 流，请尝试切换其他线路或规则"
                                                        }
                                                    }
                                                },
                                            ) {
                                                Text(ep.title)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (detail.tags.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            detail.tags.forEach { tag ->
                                AssistChip(onClick = {}, label = { Text(tag) })
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Text("简介", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = detail.summary.ifBlank { "暂无简介" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = KiraTextMuted,
                    )

                    if (detail.officialSites.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            detail.officialSites.forEach { link ->
                                OutlinedButton(
                                    onClick = {
                                        if (link.url.startsWith("https://")) {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
                                        }
                                    },
                                ) {
                                    Text("前往 ${link.site}")
                                }
                            }
                        }
                    }

                    if (detail.episodes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "弹幕池与演示分集 (${detail.episodes.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            detail.episodes.forEachIndexed { idx, ep ->
                                val epLabel = CatalogFormatters.formatEpisodeNumber(ep.epNumber)
                                OutlinedButton(
                                    onClick = {
                                        onPlayStream(
                                            detail.anime.bgmId * 100L + (idx + 1L),
                                            detail.demoStreamUrl,
                                            "${detail.anime.displayTitle} 第 $epLabel 话",
                                            null,
                                            null,
                                        )
                                    },
                                ) {
                                    Text("第 $epLabel 话")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
