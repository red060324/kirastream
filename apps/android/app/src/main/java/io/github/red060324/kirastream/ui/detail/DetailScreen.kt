package io.github.red060324.kirastream.ui.detail

import io.github.red060324.kirastream.ui.designsystem.*
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.local.FavoriteStatus
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.rule.ApiRuleExtractor
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
import io.github.red060324.kirastream.data.rule.WebViewCookieJar
import io.github.red060324.kirastream.data.rule.RuleSearchHit
import io.github.red060324.kirastream.data.rule.searchAliases
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.ui.designsystem.KiraBackdropHeader
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.theme.KiraAmber
import kotlinx.coroutines.launch

internal enum class SourceSearchStatus {
    PENDING,
    SUCCESS,
    NO_RESULT,
    ERROR,
}

private data class RulePrecheckState(
    val rule: KazumiRule,
    val keyword: String,
    val status: SourceSearchStatus = SourceSearchStatus.PENDING,
    val elapsedMs: Long? = null,
    val hits: List<RuleSearchHit> = emptyList(),
    val errorMsg: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    seed: PosterSeed?,
    viewModel: DetailViewModel,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    libraryStore: LocalLibraryStore,
    onBack: () -> Unit,
    onLaunchPlayback: (PlaybackLaunchPayload) -> Unit,
    onNavigateToRuleManager: () -> Unit,
    onFindSimilarWithAi: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val diagnostics by ruleEngine.diagnosticsFlow.collectAsStateWithLifecycle()
    val favorites by libraryStore.favoritesFlow.collectAsStateWithLifecycle()
    val watchHistory by libraryStore.historyFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var zoom by remember { mutableStateOf(false) }
    val posterUrl = seed?.url?.takeIf { it.isNotBlank() } ?: state.detail?.anime?.coverUrl.orEmpty()
    if (zoom) PosterZoom(posterUrl) { zoom = false }
    // Keep the painter and shared node alive if the request completes mid-flight.
    val detailPoster = remember(posterUrl, seed?.key) {
        androidx.compose.runtime.movableContentOf { title: String ->
            Box(
                Modifier.width(116.dp).aspectRatio(0.72f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Poster(posterUrl, title, seed?.key.orEmpty(), Modifier.fillMaxSize().clickable { zoom = true })
            }
        }
    }
    val detailData = state.detail
    val currentBgmId = detailData?.anime?.bgmId ?: 0L
    val currentFavoriteStatus = favorites.firstOrNull { it.bgmId == currentBgmId }?.status
    val savedWatchRecord = watchHistory.firstOrNull { it.bgmId == currentBgmId }

    // Per-rule precheck map (silent background concurrent search across all installed rules!)
    val ruleStates = remember(currentBgmId) { mutableStateMapOf<String, RulePrecheckState>() }
    val ruleSearchTokens = remember(currentBgmId) { mutableMapOf<String, Int>() }
    val expandedRules = remember(currentBgmId) { mutableStateMapOf<String, Boolean>() }
    var autoExpandedFirst by remember(currentBgmId) { mutableStateOf(false) }

    var showSourceSheet by remember { mutableStateOf(false) }
    var showFavoritePicker by remember { mutableStateOf(false) }
    var summaryExpanded by remember { mutableStateOf(false) }
    var loadingPlaylistMsg by remember { mutableStateOf<String?>(null) }
    var inlineSheetNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(inlineSheetNotice) {
        if (inlineSheetNotice != null) {
            kotlinx.coroutines.delay(3_500L)
            inlineSheetNotice = null
        }
    }

    // Secondary per-source dialogs triggered from SourceSheet's ⋮ menu
    var editKeywordTargetRule by remember { mutableStateOf<KazumiRule?>(null) }
    var editKeywordInput by remember { mutableStateOf("") }
    var aliasPickerTargetRule by remember { mutableStateOf<KazumiRule?>(null) }
    var inAppVerifyRule by remember(currentBgmId) { mutableStateOf<Pair<KazumiRule, String>?>(null) }
    var diagnosticsFilterRule by remember { mutableStateOf<String?>(null) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }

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

    val defaultKeyword = candidateKeywords.firstOrNull()
        ?: detailData?.anime?.displayTitle?.trim().orEmpty()

    suspend fun searchSingleRule(rule: KazumiRule, query: String, allowFallbackAlias: Boolean) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || rule !in ruleStore.getRules()) return
        val sessionToken = (ruleSearchTokens[rule.name] ?: 0) + 1
        ruleSearchTokens[rule.name] = sessionToken

        ruleStates[rule.name] = RulePrecheckState(
            rule = rule,
            keyword = cleanQuery,
            status = SourceSearchStatus.PENDING,
        )
        val normalizedPrimary = cleanQuery.trimEnd('!', '！', '?', '？', '.', '。').trim()
        val fallbacks = if (allowFallbackAlias) {
            val distinct = candidateKeywords.filter { cand ->
                cand.length >= 2 &&
                    cand != cleanQuery &&
                    cand.trimEnd('!', '！', '?', '？', '.', '。').trim() != normalizedPrimary
            }
            val chineseFallbacks = distinct.filter { RecommendedKazumiRules.isChineseCandidate(it) }
            (chineseFallbacks.ifEmpty { distinct }).take(2)
        } else {
            emptyList()
        }

        val result = searchAliases(
            listOf(cleanQuery) + fallbacks,
            isCurrent = { ruleSearchTokens[rule.name] == sessionToken && rule in ruleStore.getRules() },
        ) { word -> ruleEngine.search(rule, word) } ?: return
        val status = when {
            result.hits.isNotEmpty() -> SourceSearchStatus.SUCCESS
            result.failure != null -> SourceSearchStatus.ERROR
            else -> SourceSearchStatus.NO_RESULT
        }
        ruleStates[rule.name] = RulePrecheckState(
            rule = rule,
            keyword = result.keyword,
            status = status,
            elapsedMs = result.elapsedMs,
            hits = result.hits,
            errorMsg = result.failure?.message,
        )
        if (status == SourceSearchStatus.SUCCESS && !autoExpandedFirst) {
            autoExpandedFirst = true
            expandedRules[rule.name] = true
        }
    }

    // Zero-Wait Silent Concurrent Pre-Check: starts automatically when entering DetailScreen,
    // without auto-jumping, so clicking "选择播放源" opens SourceSheet instantaneously!
    LaunchedEffect(currentBgmId, installedRules, defaultKeyword) {
        if (inAppVerifyRule?.first !in installedRules) inAppVerifyRule = null
        if (editKeywordTargetRule !in installedRules) editKeywordTargetRule = null
        if (aliasPickerTargetRule !in installedRules) aliasPickerTargetRule = null
        ruleStates.keys.toList().forEach { name ->
            if (ruleStates[name]?.rule !in installedRules) {
                ruleSearchTokens[name] = (ruleSearchTokens[name] ?: 0) + 1
                ruleStates.remove(name)
                expandedRules.remove(name)
            }
        }
        if (detailData == null || defaultKeyword.isEmpty()) return@LaunchedEffect
        installedRules.filter { it.name !in ruleStates.keys }.forEach { rule ->
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                searchSingleRule(rule, defaultKeyword, allowFallbackAlias = true)
            }
        }
    }

    fun launchWithRuleAndDetailUrl(
        rule: KazumiRule,
        detailUrl: String,
        preferredRoadIdx: Int = 0,
        preferredEpIdx: Int = 0,
        resumePosMs: Long = 0L,
    ) {
        val detail = detailData ?: return
        if (loadingPlaylistMsg != null) return
        scope.launch {
            inlineSheetNotice = null
            loadingPlaylistMsg = "正在获取「${rule.name}」播放列表…"
            val operation = ruleEngine.diagnostics.begin()
            ruleEngine.fetchChapterRoads(rule, detailUrl, operation)
                .onSuccess { roads ->
                    loadingPlaylistMsg = null
                    if (roads.isEmpty()) {
                        val msg = "未能从「${rule.name}」解析到剧集，请尝试其他条目或换源"
                        if (showSourceSheet) {
                            inlineSheetNotice = msg
                        } else {
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                        return@onSuccess
                    }
                    showSourceSheet = false
                    val safeRoad = preferredRoadIdx.coerceIn(0, roads.lastIndex)
                    val maxEp = (roads[safeRoad].episodes.size - 1).coerceAtLeast(0)
                    val list = roads[safeRoad].episodes
                    val saved = savedWatchRecord?.takeIf { resumePosMs > 0 }
                    val resumeAt = saved?.let { record ->
                        io.github.red060324.kirastream.domain.model.resumeIndex(
                            record.episodeTitle, list.map { it.title }, detail.anime.bgmId, detail.episodes
                        )
                    }
                    if (saved != null && resumeAt == null) {
                        Toast.makeText(context, "历史集数已变更，请重新选集", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    val safeEp = resumeAt ?: preferredEpIdx.coerceIn(0, maxEp)
                    val epId = io.github.red060324.kirastream.domain.model.resolveEpisode(
                        detail.anime.bgmId, list.getOrNull(safeEp)?.title.orEmpty(), safeEp, detail.episodes
                    ).key
                    onLaunchPlayback(
                        PlaybackLaunchPayload(
                            bgmId = detail.anime.bgmId,
                            episodeId = epId,
                            title = detail.anime.displayTitle,
                            coverUrl = detail.anime.coverUrl,
                            detailUrl = detailUrl,
                            diagnosticOperation = operation,
                            rule = rule,
                            roads = roads,
                            catalogEpisodes = detail.episodes,
                            initialRoadIndex = safeRoad,
                            initialEpisodeIndex = safeEp,
                            initialPositionMs = resumePosMs,
                        ),
                    )
                }
                .onFailure {
                    loadingPlaylistMsg = null
                    val msg = "未能获取「${rule.name}」播放列表，请重试或选择其他来源"
                    if (showSourceSheet) {
                        inlineSheetNotice = msg
                    } else {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
        }
    }

    val pendingCount = installedRules.count { r ->
        (ruleStates[r.name]?.status ?: SourceSearchStatus.PENDING) == SourceSearchStatus.PENDING
    }
    val matchedSourceCount = installedRules.count { r ->
        ruleStates[r.name]?.status == SourceSearchStatus.SUCCESS &&
            !ruleStates[r.name]?.hits.isNullOrEmpty()
    }
    val totalHitCount = installedRules.sumOf { r -> ruleStates[r.name]?.hits?.size ?: 0 }

    // Dialogs: Favorite Status Picker
    if (showFavoritePicker && detailData != null) {
        AlertDialog(
            onDismissRequest = { showFavoritePicker = false },
            title = { Text("设置追番状态") },
            text = {
                Column {
                    FavoriteStatus.entries.forEach { st ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    libraryStore.setFavoriteStatus(
                                        bgmId = detailData.anime.bgmId,
                                        title = detailData.anime.displayTitle,
                                        originalTitle = detailData.anime.title,
                                        coverUrl = detailData.anime.coverUrl,
                                        rating = detailData.anime.rating,
                                        status = st,
                                    )
                                    showFavoritePicker = false
                                }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(st.label, style = MaterialTheme.typography.bodyLarge)
                            if (currentFavoriteStatus == st) {
                                Text("当前", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    if (currentFavoriteStatus != null) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        TextButton(
                            onClick = {
                                libraryStore.setFavoriteStatus(
                                    bgmId = detailData.anime.bgmId,
                                    title = detailData.anime.displayTitle,
                                    originalTitle = detailData.anime.title,
                                    coverUrl = detailData.anime.coverUrl,
                                    rating = detailData.anime.rating,
                                    status = null,
                                )
                                showFavoritePicker = false
                            },
                        ) {
                            Text("取消追番", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {},
        )
    }

    // Dialog: Custom keyword per rule
    editKeywordTargetRule?.let { targetRule ->
        AlertDialog(
            onDismissRequest = { editKeywordTargetRule = null },
            title = { Text("修改「${targetRule.name}」检索词") },
            text = {
                OutlinedTextField(
                    value = editKeywordInput,
                    onValueChange = { editKeywordInput = it },
                    singleLine = true,
                    label = { Text("检索关键词") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val q = editKeywordInput.trim()
                        editKeywordTargetRule = null
                        if (q.isNotEmpty()) {
                            expandedRules[targetRule.name] = true
                            scope.launch { searchSingleRule(targetRule, q, allowFallbackAlias = false) }
                        }
                    },
                ) { Text("重新检索") }
            },
            dismissButton = {
                TextButton(onClick = { editKeywordTargetRule = null }) { Text("取消") }
            },
        )
    }

    // Dialog: Alias picker per rule
    aliasPickerTargetRule?.let { targetRule ->
        AlertDialog(
            onDismissRequest = { aliasPickerTargetRule = null },
            title = { Text("选择别名检索「${targetRule.name}」") },
            text = {
                Column {
                    candidateKeywords.forEach { alias ->
                        TextButton(
                            onClick = {
                                aliasPickerTargetRule = null
                                expandedRules[targetRule.name] = true
                                scope.launch { searchSingleRule(targetRule, alias, allowFallbackAlias = false) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(alias, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { aliasPickerTargetRule = null }) { Text("关闭") }
            },
        )
    }

    // Dialog: In-App Shared-Cookie Verification WebView (replaces broken external browser jump!)
    inAppVerifyRule?.let { (rule, kw) ->
        InAppVerificationWebViewDialog(
            rule = rule,
            keyword = kw,
            onVerifiedAndRetry = verified@{ harvestedHtml ->
                inAppVerifyRule = null
                expandedRules[rule.name] = true
                if (rule !in ruleStore.getRules()) return@verified
                val harvestedHits = harvestedHtml?.let { ruleEngine.tryParseHarvestedSearch(rule, it) }
                if (!harvestedHits.isNullOrEmpty()) {
                    // An older automatic search cannot overwrite verified hits.
                    ruleSearchTokens[rule.name] = (ruleSearchTokens[rule.name] ?: 0) + 1
                    ruleStates[rule.name] = RulePrecheckState(
                        rule = rule,
                        keyword = kw,
                        status = SourceSearchStatus.SUCCESS,
                        hits = harvestedHits,
                    )
                    Toast.makeText(context, "验证成功，已获取 ${harvestedHits.size} 个结果", Toast.LENGTH_SHORT).show()
                } else {
                    scope.launch { searchSingleRule(rule, kw, allowFallbackAlias = false) }
                }
            },
            onDismiss = { inAppVerifyRule = null },
        )
    }

    // Only show standalone loading indicator when resuming directly from DetailScreen (outside SourceSheet)
    if (!showSourceSheet && loadingPlaylistMsg != null) {
        AlertDialog(
            onDismissRequest = {},
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Text(loadingPlaylistMsg.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {},
        )
    }

    // Dialog: Rule Request Diagnostics (supports filtering by ruleName!)
    if (showDiagnosticsDialog) {
        val shownLogs = if (diagnosticsFilterRule != null) {
            diagnostics.filter { it.source == diagnosticsFilterRule }
        } else {
            diagnostics
        }
        AlertDialog(
            onDismissRequest = {
                showDiagnosticsDialog = false
                diagnosticsFilterRule = null
            },
            title = {
                val suffix = diagnosticsFilterRule?.let { " · $it" }.orEmpty()
                Text("规则诊断日志$suffix (${shownLogs.size})")
            },
            text = {
                if (shownLogs.isEmpty()) {
                    Text("暂无请求诊断记录。", style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(shownLogs) { log ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = log.heading,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = log.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (!log.failed) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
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
                        val text = shownLogs.joinToString("\n\n") { it.export() }
                        cm?.setPrimaryClip(ClipData.newPlainText("KiraStream 规则诊断", text))
                    },
                ) { Text("复制日志") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDiagnosticsDialog = false
                        diagnosticsFilterRule = null
                    },
                ) { Text("关闭") }
            },
        )
    }

    // Kazumi-style ModalBottomSheet SourceSheet (0-wait because silent precheck ran on page entry!)
    if (showSourceSheet && detailData != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSourceSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(min = 320.dp, max = 600.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "选择播放来源",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        val sub = if (pendingCount > 0) {
                            "并发检索中 ${installedRules.size - pendingCount}/${installedRules.size} · 已找到 $totalHitCount 个条目"
                        } else {
                            "${installedRules.size} 个规则 · $matchedSourceCount 个源命中 ($totalHitCount 个条目)"
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(top = 6.dp))

                if (loadingPlaylistMsg != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = loadingPlaylistMsg.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                } else if (inlineSheetNotice != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = inlineSheetNotice.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                val listState = rememberLazyListState()
                var touching by remember { mutableStateOf(false) }
                var menuOwner by remember { mutableStateOf<String?>(null) }
                val ranked = rankSources(installedRules) { rule ->
                    val state = ruleStates[rule.name]
                    state?.status to state?.elapsedMs
                }
                // Freeze only the order during gestures. A revision of the same source
                // keeps its slot, while clicks and results always use the live rule.
                val order = ranked.map { it.name }
                val byName = installedRules.associateBy { it.name }
                var shown by remember(currentBgmId) { mutableStateOf(order) }
                val locked = touching || listState.isScrollInProgress ||
                    menuOwner?.let { name -> installedRules.any { it.name == name } } == true ||
                    editKeywordTargetRule != null || aliasPickerTargetRule != null || inAppVerifyRule != null
                LaunchedEffect(order, locked) {
                    if (!locked && shown != order) {
                        if (!listState.canScrollBackward) listState.requestScrollToItem(0)
                        shown = order
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    touching = event.changes.any { it.pressed }
                                } while (touching)
                            } finally { touching = false }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(shown.mapNotNull(byName::get), key = { it.name }) { rule ->
                        val st = ruleStates[rule.name]?.takeIf { it.rule == rule } ?: RulePrecheckState(rule, defaultKeyword)
                        val isExpanded = expandedRules[rule.name] == true
                        val menuOpen = menuOwner == rule.name

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { expandedRules[rule.name] = !isExpanded }
                                        .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = rule.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        st.elapsedMs?.let {
                                            Text("搜索 ${it} ms", style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (st.keyword != defaultKeyword) {
                                            Text(
                                                text = "检索词：${st.keyword}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    val statusText = when (st.status) {
                                        SourceSearchStatus.PENDING -> "检索中…"
                                        SourceSearchStatus.SUCCESS -> "${st.hits.size} 个结果"
                                        SourceSearchStatus.NO_RESULT -> "无结果"
                                        SourceSearchStatus.ERROR -> "搜索失败"
                                    }
                                    val statusColor = when (st.status) {
                                        SourceSearchStatus.SUCCESS -> MaterialTheme.colorScheme.primary
                                        SourceSearchStatus.ERROR -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = statusColor,
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Box {
                                        IconButton(onClick = { menuOwner = rule.name }) {
                                            Icon(
                                                imageVector = Icons.Default.MoreVert,
                                                contentDescription = "${rule.name} 更多操作",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = menuOpen,
                                            onDismissRequest = { menuOwner = null },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("修改此源检索词") },
                                                onClick = {
                                                    menuOwner = null
                                                    editKeywordInput = st.keyword
                                                    editKeywordTargetRule = rule
                                                },
                                            )
                                            if (candidateKeywords.size > 1) {
                                                DropdownMenuItem(
                                                    text = { Text("切换候选别名重搜") },
                                                    onClick = {
                                                        menuOwner = null
                                                        aliasPickerTargetRule = rule
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("App 内置网页过验证") },
                                                onClick = {
                                                    menuOwner = null
                                                    inAppVerifyRule = rule to st.keyword
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("重新检索此来源") },
                                                onClick = {
                                                    menuOwner = null
                                                    scope.launch {
                                                        searchSingleRule(rule, st.keyword, allowFallbackAlias = false)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }

                                if (isExpanded) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                    when (st.status) {
                                        SourceSearchStatus.PENDING -> {
                                            Row(
                                                modifier = Modifier.padding(16.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                                Text("正在检索…", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        SourceSearchStatus.SUCCESS -> {
                                            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                                st.hits.forEach { hit ->
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable {
                                                                if (ruleStates[rule.name] !== st || rule !in ruleStore.getRules()) return@clickable
                                                                launchWithRuleAndDetailUrl(
                                                                    rule = rule,
                                                                    detailUrl = hit.detailUrl,
                                                                )
                                                            }
                                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text(
                                                            text = hit.title,
                                                            style = MaterialTheme.typography.bodyLarge,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        Spacer(modifier = Modifier.width(12.dp))
                                                        Icon(
                                                            imageVector = Icons.Default.PlayArrow,
                                                            contentDescription = "播放",
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        SourceSearchStatus.NO_RESULT, SourceSearchStatus.ERROR -> {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        editKeywordInput = st.keyword
                                                        editKeywordTargetRule = rule
                                                    },
                                                ) { Text("修改检索词") }
                                                TextButton(
                                                    onClick = { inAppVerifyRule = rule to st.keyword },
                                                ) { Text("内置网页过验证") }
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
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = detailData?.anime?.displayTitle ?: "番剧详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        },
        bottomBar = {
            if (detailData != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 3.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (installedRules.isEmpty()) {
                            Button(
                                onClick = onNavigateToRuleManager,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("尚未安装规则 · 前往规则管理")
                            }
                        } else {
                            val rememberedRule = savedWatchRecord?.let { rec ->
                                installedRules.firstOrNull { it.name == rec.ruleName }
                            }
                            if (savedWatchRecord != null &&
                                rememberedRule != null &&
                                savedWatchRecord.detailUrl.isNotBlank()
                            ) {
                                Button(
                                    onClick = {
                                        launchWithRuleAndDetailUrl(
                                            rule = rememberedRule,
                                            detailUrl = savedWatchRecord.detailUrl,
                                            preferredRoadIdx = savedWatchRecord.roadIndex,
                                            preferredEpIdx = savedWatchRecord.episodeIndex,
                                            resumePosMs = savedWatchRecord.positionMs,
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "继续看 ${savedWatchRecord.episodeTitle} (${rememberedRule.name})",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FilledTonalButton(onClick = { showSourceSheet = true }) {
                                    Text("换源 ($matchedSourceCount)")
                                }
                            } else {
                                Button(
                                    onClick = { showSourceSheet = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    val label = when {
                                        pendingCount > 0 && matchedSourceCount == 0 ->
                                            "正在预检片源 (${installedRules.size - pendingCount}/${installedRules.size}) · 点击选择"
                                        matchedSourceCount > 0 ->
                                            "选择播放源 (已匹配 $matchedSourceCount 个可用源)"
                                        else ->
                                            "选择播放源 (手动改词或验证)"
                                    }
                                    Text(label)
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        when {
            detailData == null && seed != null -> {
                Row(Modifier.fillMaxWidth().padding(innerPadding).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    detailPoster(seed.title)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(seed.title, style = MaterialTheme.typography.titleLarge)
                        if (seed.rating > 0) Text("★ ${seed.rating}")
                        if (state.errorMessage != null) TextButton(onClick = { viewModel.load() }) { Text("重新加载详情") }
                        else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                }
            }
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
                    KiraStateView(
                        icon = Icons.Rounded.CloudOff,
                        title = "加载详情失败",
                        subtitle = state.errorMessage ?: "",
                        actionLabel = "重试",
                        onAction = { viewModel.load() },
                    )
                }
            }
            detailData != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = innerPadding.calculateBottomPadding() + 16.dp),
                ) {
                    // 1. Immersive Mihon/Kazumi Blurred Backdrop Header
                    KiraBackdropHeader(coverUrl = posterUrl) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    top = innerPadding.calculateTopPadding() + 8.dp,
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = 16.dp,
                                ),
                        ) {
                            detailPoster(detailData.anime.displayTitle)
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = detailData.anime.displayTitle,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (detailData.anime.title.isNotBlank() &&
                                    detailData.anime.title != detailData.anime.displayTitle
                                ) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = detailData.anime.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "★ ${CatalogFormatters.formatRating(detailData.anime.rating)} · Bangumi #${detailData.anime.bgmId}",
                                    color = KiraAmber,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (detailData.anime.airDate.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val epNote = if (detailData.episodes.isNotEmpty()) " · 共 ${detailData.episodes.size} 话" else ""
                                    Text(
                                        text = "首播 ${detailData.anime.airDate}$epNote",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    // 2. Mihon-style Clean 4-Action Row (no nested cards!)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        DetailQuickAction(
                            icon = if (currentFavoriteStatus != null) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            label = currentFavoriteStatus?.label ?: "追番",
                            highlighted = currentFavoriteStatus != null,
                            onClick = { showFavoritePicker = true },
                        )
                        DetailQuickAction(
                            icon = Icons.Default.AutoAwesome,
                            label = "找相似番",
                            onClick = {
                                val tagDesc = detailData.tags.take(3).joinToString("、")
                                val prompt = if (tagDesc.isNotBlank()) {
                                    "类似《${detailData.anime.displayTitle}》这种${tagDesc}氛围的高分番剧"
                                } else {
                                    "和《${detailData.anime.displayTitle}》风格相似的番剧推荐"
                                }
                                onFindSimilarWithAi(prompt)
                            },
                        )
                        DetailQuickAction(
                            icon = Icons.Default.ContentCopy,
                            label = "复制番名",
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("番名", detailData.anime.displayTitle))
                            },
                        )
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )

                    // 3. Expandable Synopsis + Genre Tags
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .animateContentSize(),
                    ) {
                        Text(
                            text = "剧情简介",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        val summaryText = detailData.summary.ifBlank { "暂无剧情简介" }
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (summaryExpanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { summaryExpanded = !summaryExpanded },
                        )
                        if (summaryText.length > 90) {
                            Text(
                                text = if (summaryExpanded) "收起简介" else "展开全文",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .clickable { summaryExpanded = !summaryExpanded },
                            )
                        }
                    }

                    if (detailData.tags.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            detailData.tags.forEach { tag ->
                                SuggestionChip(
                                    onClick = { onFindSimilarWithAi("带有「$tag」元素的高分番剧推荐") },
                                    label = { Text(tag) },
                                )
                            }
                        }
                    }

                    // 4. Bangumi Official Broadcast Episodes Reference List
                    if (detailData.episodes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(
                            text = "放送章节 (${detailData.episodes.size} 话)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            detailData.episodes.take(24).forEach { ep ->
                                val epNumText = if (ep.epNumber % 1.0 == 0.0) {
                                    ep.epNumber.toInt().toString()
                                } else {
                                    ep.epNumber.toString()
                                }
                                val epTitle = ep.titleCn.ifBlank { ep.title }.ifBlank { "第 $epNumText 话" }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showSourceSheet = true }
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "第 $epNumText 话 · $epTitle",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (ep.airDate.isNotBlank()) {
                                        Text(
                                            text = ep.airDate,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun DetailQuickAction(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InAppVerificationWebViewDialog(
    rule: KazumiRule,
    keyword: String,
    onVerifiedAndRetry: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val targetUrl = remember(rule, keyword) {
        if (rule.searchMode == "api" || rule.searchURL.isBlank()) {
            rule.baseURL
        } else {
            rule.searchURL.replace("@keyword", ApiRuleExtractor.encodeUriComponent(keyword))
        }
    }
    val verifyUa = remember(rule) {
        rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }
    }
    var heldWebView by remember { mutableStateOf<WebView?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("应用内网页验证 · ${rule.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "若站点开启人机验证，请在下方完成验证后点击「验证完成并重搜」（Cookie 与 UA 将自动绑定同步）：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            heldWebView = this
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = verifyUa
                            webViewClient = WebViewClient()
                            webChromeClient = WebChromeClient()
                            loadUrl(targetUrl)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(12.dp)),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    runCatching { CookieManager.getInstance().flush() }
                    WebViewCookieJar.recordVerifiedUserAgent(targetUrl, verifyUa)
                    WebViewCookieJar.recordVerifiedUserAgent(rule.baseURL, verifyUa)
                    val wv = heldWebView
                    if (wv != null) {
                        wv.evaluateJavascript("(function(){return document.documentElement?document.documentElement.outerHTML:'';})()") { rawJsonStr ->
                            val decodedHtml = runCatching {
                                kotlinx.serialization.json.Json.decodeFromString<String>(rawJsonStr ?: "\"\"")
                            }.getOrNull()
                            onVerifiedAndRetry(decodedHtml)
                        }
                    } else {
                        onVerifiedAndRetry(null)
                    }
                },
            ) {
                Text("验证完成并重搜")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

internal fun sourceGroup(status: SourceSearchStatus?, elapsed: Long?) = when (status) {
    SourceSearchStatus.SUCCESS -> if (elapsed != null) 0 else 1
    SourceSearchStatus.NO_RESULT -> 3
    SourceSearchStatus.ERROR -> 4
    else -> 2
}

internal fun <T> rankSources(items: List<T>, state: (T) -> Pair<SourceSearchStatus?, Long?>): List<T> =
    items.map { it to state(it) }
        .sortedWith(compareBy({ sourceGroup(it.second.first, it.second.second) }, { it.second.second ?: Long.MAX_VALUE }))
        .map { it.first }
