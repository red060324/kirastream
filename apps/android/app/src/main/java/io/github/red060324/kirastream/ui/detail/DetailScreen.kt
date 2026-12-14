package io.github.red060324.kirastream.ui.detail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.rule.ApiRuleExtractor
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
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
    val diagnostics by ruleEngine.diagnosticsFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedRuleIndex by remember { mutableIntStateOf(0) }
    var customQuery by remember { mutableStateOf<String?>(null) }
    var searchHits by remember { mutableStateOf<List<RuleSearchHit>>(emptyList()) }
    var selectedHitIndex by remember { mutableIntStateOf(0) }
    var roads by remember { mutableStateOf<List<RuleChapterRoad>>(emptyList()) }
    var selectedRoadIndex by remember { mutableIntStateOf(0) }
    var ruleLoadingMsg by remember { mutableStateOf<String?>(null) }
    var sniffStatusMsg by remember { mutableStateOf<String?>(null) }

    var showEditQueryDialog by remember { mutableStateOf(false) }
    var editQueryInput by remember { mutableStateOf("") }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }

    val activeRule = installedRules.getOrNull(selectedRuleIndex)
    val detailData = state.detail

    val candidateKeywords = remember(detailData?.anime?.bgmId, detailData?.aliases) {
        if (detailData == null) {
            emptyList()
        } else {
            RecommendedKazumiRules.deriveSearchCandidates(
                primaryTitle = detailData.anime.displayTitle,
                originalTitle = detailData.anime.title,
                aliases = detailData.aliases,
            )
        }
    }

    val effectiveQuery = customQuery
        ?: candidateKeywords.firstOrNull()
        ?: detailData?.anime?.displayTitle?.trim().orEmpty()

    // Auto-search selected rule with automatic fallback to stripped base title if full title yields 0 hits
    LaunchedEffect(detailData?.anime?.bgmId, activeRule?.name, customQuery) {
        val detail = detailData ?: return@LaunchedEffect
        val rule = activeRule ?: return@LaunchedEffect
        searchHits = emptyList()
        roads = emptyList()
        selectedHitIndex = 0
        selectedRoadIndex = 0

        val primaryQuery = (customQuery ?: candidateKeywords.firstOrNull() ?: detail.anime.displayTitle).trim()
        if (primaryQuery.isEmpty()) return@LaunchedEffect

        ruleLoadingMsg = "正在通过「${rule.name}」检索《$primaryQuery》..."
        val firstRes = ruleEngine.search(rule, primaryQuery)
        val firstHits = firstRes.getOrNull().orEmpty()

        if (firstHits.isNotEmpty()) {
            searchHits = firstHits
            ruleLoadingMsg = null
            return@LaunchedEffect
        }

        // If user didn't manually lock a custom query and there's a shorter base alias, auto-retry once
        val fallbackQuery = if (customQuery == null) {
            candidateKeywords.firstOrNull { it != primaryQuery && it.length >= 2 }
        } else {
            null
        }
        if (fallbackQuery != null) {
            ruleLoadingMsg = "《$primaryQuery》无结果，自动尝试简称《$fallbackQuery》..."
            ruleEngine.search(rule, fallbackQuery)
                .onSuccess { secondHits ->
                    searchHits = secondHits
                    ruleLoadingMsg = if (secondHits.isEmpty()) {
                        "「${rule.name}」未检索到相关条目（可点上方简称/改词重搜，或点「诊断」查看原因）"
                    } else {
                        null
                    }
                }
                .onFailure { err ->
                    ruleLoadingMsg = "检索失败：${err.message}（点右上角「诊断」查看请求详情）"
                }
        } else {
            firstRes
                .onSuccess {
                    ruleLoadingMsg = "「${rule.name}」未检索到《$primaryQuery》（可改词重搜或点「诊断」排查）"
                }
                .onFailure { err ->
                    ruleLoadingMsg = "检索失败：${err.message}（点右上角「诊断」查看请求详情）"
                }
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
                ruleLoadingMsg = if (fetchedRoads.isEmpty()) "未解析到可用播放线路（可点「诊断」查看返回结构）" else null
            }
            .onFailure { err ->
                ruleLoadingMsg = "解析选集失败：${err.message}（可点「诊断」查看原因）"
            }
    }

    if (showEditQueryDialog) {
        AlertDialog(
            onDismissRequest = { showEditQueryDialog = false },
            title = { Text("修改检索关键词") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "部分站点对季数后缀或译名敏感，可输入简短核心词（如「芙莉莲」「我推的孩子」）重搜：",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    OutlinedTextField(
                        value = editQueryInput,
                        onValueChange = { editQueryInput = it },
                        singleLine = true,
                        label = { Text("搜索关键词") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val q = editQueryInput.trim()
                        if (q.isNotEmpty()) {
                            customQuery = q
                        }
                        showEditQueryDialog = false
                    },
                ) {
                    Text("重新检索")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditQueryDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showDiagnosticsDialog) {
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            title = { Text("规则请求诊断日志 (${diagnostics.size})") },
            text = {
                if (diagnostics.isEmpty()) {
                    Text("暂无规则请求记录。", style = MaterialTheme.typography.bodySmall, color = KiraTextMuted)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(diagnostics) { log ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = "[${log.time}] ${log.ruleName} · ${log.stage} (${log.durationMs}ms)",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "${log.method} ${log.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = KiraTextMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "HTTP ${log.statusCode} -> ${log.outcome}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (log.statusCode in 200..299 && !log.outcome.startsWith("0 条")) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                    if (log.snippet.isNotBlank()) {
                                        Text(
                                            text = "响应预览: ${log.snippet}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = KiraTextMuted,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = diagnostics.joinToString("\n\n") {
                            "[${it.time}] ${it.ruleName} ${it.stage}\n${it.method} ${it.url}\nHTTP ${it.statusCode} (${it.durationMs}ms) -> ${it.outcome}\n${it.snippet}"
                        }
                        cm?.setPrimaryClip(ClipData.newPlainText("KiraStream 规则诊断", text))
                    },
                ) {
                    Text("复制日志")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { ruleEngine.clearDiagnostics() }) {
                        Text("清空")
                    }
                    TextButton(onClick = { showDiagnosticsDialog = false }) {
                        Text("关闭")
                    }
                }
            },
        )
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
                actions = {
                    IconButton(onClick = { showDiagnosticsDialog = true }) {
                        Icon(Icons.Default.BugReport, contentDescription = "规则诊断日志")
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
                                .width(120.dp)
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
                            if (detail.anime.title.isNotBlank() && detail.anime.title != detail.anime.displayTitle) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = detail.anime.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = KiraTextMuted,
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Bangumi #${detail.anime.bgmId} · 评分 ${CatalogFormatters.formatRating(detail.anime.rating)}",
                                color = KiraAmber,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (detail.anime.airDate.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "首播 ${detail.anime.airDate} · 共 ${detail.episodes.size} 话",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = KiraTextMuted,
                                )
                            }
                        }
                    }

                    // User-configured Rule Multi-Source & Sniffer Card
                    Spacer(modifier = Modifier.height(16.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = KiraSurface),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "播放线路",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (activeRule != null) {
                                        TextButton(
                                            onClick = {
                                                editQueryInput = effectiveQuery
                                                showEditQueryDialog = true
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("改词", style = MaterialTheme.typography.labelMedium)
                                        }
                                        TextButton(
                                            onClick = {
                                                val rule = activeRule
                                                val url = if (rule.searchMode == "api" || rule.searchURL.isBlank()) {
                                                    rule.baseURL
                                                } else {
                                                    rule.searchURL.replace(
                                                        "@keyword",
                                                        ApiRuleExtractor.encodeUriComponent(effectiveQuery),
                                                    )
                                                }
                                                if (url.startsWith("http://") || url.startsWith("https://")) {
                                                    runCatching {
                                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                                    }
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("浏览器验证", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    TextButton(
                                        onClick = { showDiagnosticsDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("诊断", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }

                            if (installedRules.isEmpty()) {
                                Text(
                                    text = "尚未配置任何播放规则。前往「规则管理」从你的规则仓库安装或粘贴导入规则后，此处会自动检索多线路选集。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = KiraTextMuted,
                                )
                                OutlinedButton(onClick = onNavigateToRuleManager) {
                                    Text("前往规则管理")
                                }
                            } else {
                                // Rule selector chips
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    installedRules.forEachIndexed { idx, r ->
                                        FilterChip(
                                            selected = idx == selectedRuleIndex,
                                            onClick = { selectedRuleIndex = idx },
                                            label = { Text(r.name) },
                                        )
                                    }
                                }

                                // Alias / quick keyword switcher chips when multiple clean candidates exist
                                if (candidateKeywords.size > 1) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        candidateKeywords.take(5).forEach { kw ->
                                            AssistChip(
                                                onClick = { customQuery = kw },
                                                label = {
                                                    Text(
                                                        text = kw,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        maxLines = 1,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }

                                if (searchHits.size > 1) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        searchHits.take(8).forEachIndexed { idx, hit ->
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
                                                    sniffStatusMsg = "正在解析「${ep.title}」视频流 (最长 15s)..."
                                                    scope.launch {
                                                        val sniffed = WebViewStreamSniffer.sniff(
                                                            context = context,
                                                            episodePageUrl = ep.url,
                                                            rule = rule,
                                                            adBlockerEnabled = adBlockerEnabled,
                                                            ruleEngine = ruleEngine,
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
                                                            sniffStatusMsg = "未能嗅探到 .m3u8/.mp4 流，可点右上角「诊断」查看原因或切换其他线路"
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
                }
            }
        }
    }
}
