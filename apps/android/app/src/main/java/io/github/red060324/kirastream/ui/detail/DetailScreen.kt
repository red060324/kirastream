package io.github.red060324.kirastream.ui.detail

import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.diagnostics.afterContentDraw
import io.github.red060324.kirastream.ui.designsystem.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.offline.AnimeEpisodeDownloadRequest
import io.github.red060324.kirastream.data.offline.AnimeOfflineManager
import io.github.red060324.kirastream.domain.model.resolveEpisode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.data.local.FavoriteStatus
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.rule.TitleTarget
import io.github.red060324.kirastream.data.rule.VerificationRequired
import io.github.red060324.kirastream.data.rule.rankedSearch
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
    CANDIDATE,
    CHALLENGE,
    NO_RESULT,
    ERROR,
}

private data class RulePrecheckState(
    val rule: KazumiRule,
    val keyword: String,
    val status: SourceSearchStatus = SourceSearchStatus.PENDING,
    val elapsedMs: Long? = null,
    val hits: List<RuleSearchHit> = emptyList(),
    val blocked: SourceSearchStatus? = null,
    val resumed: Boolean = false,
    val evidence: List<RuleSearchHit> = hits,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    seed: PosterSeed?,
    viewModel: DetailViewModel,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    libraryStore: LocalLibraryStore,
    offlineManager: AnimeOfflineManager? = null,
    bottomOverlayPadding: Dp = 0.dp,
    onBack: () -> Unit,
    onLaunchPlayback: (PlaybackLaunchPayload) -> Unit,
    onNavigateToRuleManager: () -> Unit,
    onFindSimilarWithAi: (String) -> Unit,
    onSearchByTag: (String) -> Unit = { tag -> onFindSimilarWithAi("带有「$tag」元素的高分番剧推荐") },
    measurement: Measurement? = null,
    onOpenRelatedAnime: (Long) -> Unit = {},
    onPreviewRelatedMusic: (io.github.red060324.kirastream.domain.model.RelatedSubject, String) -> Unit = { _, _ -> },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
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
    val currentBgmId = detailData?.anime?.bgmId ?: state.bgmId
    val currentFavoriteStatus = favorites.firstOrNull { it.bgmId == currentBgmId }?.status
    val savedWatchRecord = watchHistory.firstOrNull { it.bgmId == currentBgmId }
    val offlineItemsFlow = remember(offlineManager, currentBgmId) {
        if (offlineManager != null && currentBgmId > 0L) {
            offlineManager.observeAnimeDownloads(currentBgmId)
        } else {
            kotlinx.coroutines.flow.flowOf(emptyList())
        }
    }
    LaunchedEffect(offlineManager) {
        offlineManager?.ensureReconciled()
    }
    val offlineItems by offlineItemsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    // Per-rule precheck map (silent background concurrent search across all installed rules!)
    val ruleStates = remember(currentBgmId) { mutableStateMapOf<String, RulePrecheckState>() }
    val ruleSearchTokens = remember(currentBgmId) { mutableMapOf<String, Int>() }
    val restoring = remember(currentBgmId) { mutableMapOf<String, RulePrecheckState>() }
    androidx.compose.runtime.DisposableEffect(ruleSearchTokens, currentBgmId) {
        onDispose { ruleSearchTokens.clear() }
    }
    val expandedRules = remember(currentBgmId) { mutableStateMapOf<String, Boolean>() }

    var activeTab by remember(currentBgmId) { mutableStateOf(DetailTab.OVERVIEW) }
    val contentScrollState = rememberSaveable(currentBgmId, saver = ScrollState.Saver) {
        ScrollState(0)
    }
    var headerTitleHeightPx by remember(currentBgmId) { mutableIntStateOf(0) }
    var selectedSource by remember(currentBgmId) { mutableStateOf<SelectedSourceEpisodes?>(null) }
    var showSourceSheet by remember { mutableStateOf(false) }
    var sourceSheetSelectForTab by remember { mutableStateOf(true) }
    var showFavoritePicker by remember { mutableStateOf(false) }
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

    val target = remember(detailData) {
        detailData?.let { TitleTarget(it.anime.displayTitle, it.anime.title, it.aliases) }
    }
    val defaultKeyword = target?.words?.firstOrNull()
        ?: detailData?.anime?.displayTitle?.trim().orEmpty()

    suspend fun searchSingleRule(
        rule: KazumiRule,
        query: String,
        allowFallbackAlias: Boolean,
        resume: Boolean = false,
        harvested: List<RuleSearchHit>? = null,
        verificationUrl: String? = null,
    ) {
        val clean = query.trim()
        if (clean.isEmpty() || rule !in ruleStore.getRules() || target == null) return
        val prior = ruleStates[rule.name]?.takeIf { resume && it.rule == rule }
        val previous = prior?.evidence.orEmpty()
        if (prior != null) restoring[rule.name] = prior else restoring.remove(rule.name)
        if (inAppVerifyRule?.first == rule) inAppVerifyRule = null
        val token = (ruleSearchTokens[rule.name] ?: 0) + 1
        ruleSearchTokens[rule.name] = token
        fun current() = ruleSearchTokens[rule.name] == token && rule in ruleStore.getRules()
        ruleStates[rule.name] = RulePrecheckState(rule, clean, resumed = resume)
        val result = if (harvested != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                rankedSearch(target, clean, previous + harvested)
            }
        } else {
            searchAliases(
                if (allowFallbackAlias) target.words else listOf(clean),
                ::current, target = target, previous = previous,
            ) { word -> ruleEngine.search(rule, word) } ?: return
        }
        if (!current()) return
        restoring.remove(rule.name)
        if (verificationUrl != null && result.failure == null && (harvested != null || result.hits.any { it !in previous })) {
            val ua = ruleEngine.resolveUserAgentFor(rule, verificationUrl)
            WebViewCookieJar.recordVerifiedUserAgent(verificationUrl, ua)
            WebViewCookieJar.recordVerifiedUserAgent(rule.baseURL, ua)
        }
        val blocked = when (result.failure) {
            is VerificationRequired -> SourceSearchStatus.CHALLENGE
            null -> null
            else -> SourceSearchStatus.ERROR
        }
        val status = when {
            result.matched -> SourceSearchStatus.SUCCESS
            result.hits.isNotEmpty() -> SourceSearchStatus.CANDIDATE
            else -> blocked ?: SourceSearchStatus.NO_RESULT
        }
        ruleStates[rule.name] = RulePrecheckState(
            rule, result.keyword, status, result.elapsedMs, result.hits, blocked, resume, result.evidence,
        )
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
                restoring.remove(name)
                expandedRules.remove(name)
            }
        }
        if (detailData == null || defaultKeyword.isEmpty()) return@LaunchedEffect
        // Let the screen entry transition settle before kicking off concurrent rule searches.
        kotlinx.coroutines.delay(180L)
        installedRules.filter { it.name !in ruleStates.keys }.forEach { rule ->
            scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                searchSingleRule(rule, defaultKeyword, allowFallbackAlias = true)
            }
        }
    }

    fun loadSourceEpisodesIntoTab(rule: KazumiRule, detailUrl: String) {
        showSourceSheet = false
        activeTab = DetailTab.EPISODES
        selectedSource = SelectedSourceEpisodes(rule = rule, detailUrl = detailUrl, isLoading = true)
        scope.launch {
            val operation = ruleEngine.diagnostics.begin()
            ruleEngine.fetchChapterRoads(rule, detailUrl, operation)
                .onSuccess { roads ->
                    selectedSource = SelectedSourceEpisodes(
                        rule = rule,
                        detailUrl = detailUrl,
                        roads = roads,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
                .onFailure {
                    selectedSource = SelectedSourceEpisodes(
                        rule = rule,
                        detailUrl = detailUrl,
                        roads = emptyList(),
                        isLoading = false,
                        errorMessage = "未能获取「${rule.name}」选集，请重试或换源",
                    )
                }
        }
    }

    fun launchOfflineDownload(item: OfflineDownloadItem, resumePosMs: Long = 0L) {
        val detail = detailData ?: return
        val decoded = AnimeOfflineManager.decodePayload(item.localRef)
        onLaunchPlayback(
            PlaybackLaunchPayload(
                bgmId = decoded?.bgmId ?: detail.anime.bgmId,
                episodeId = decoded?.episodeId?.toLongOrNull() ?: 1L,
                title = detail.anime.displayTitle,
                coverUrl = detail.anime.coverUrl,
                detailUrl = decoded?.detailUrl.orEmpty(),
                streamUrl = decoded?.requestUri.orEmpty(),
                isHls = decoded?.isHls == true,
                initialEpisodeIndex = decoded?.episodeIndex ?: 0,
                initialPositionMs = resumePosMs,
                isOfflinePlayback = true,
                offlineDownloadId = item.id,
                offlineCacheKey = decoded?.customCacheKey ?: item.id,
                offlineEpisodeId = decoded?.episodeId ?: item.itemKey,
                offlineEpisodeIndex = decoded?.episodeIndex,
                offlineEpisodeTitle = decoded?.episodeTitle ?: item.title,
            ),
        )
    }

    // If user switches to Episodes tab and has a saved watch source, lazily load THAT single saved source.
    LaunchedEffect(activeTab, currentBgmId, savedWatchRecord?.ruleName, savedWatchRecord?.detailUrl, installedRules) {
        if (activeTab == DetailTab.EPISODES && selectedSource == null && savedWatchRecord != null) {
            val rememberedRule = installedRules.firstOrNull { it.name == savedWatchRecord.ruleName }
            if (rememberedRule != null && savedWatchRecord.detailUrl.isNotBlank()) {
                loadSourceEpisodesIntoTab(rememberedRule, savedWatchRecord.detailUrl)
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

    inAppVerifyRule?.let { (rule, kw) ->
        val round = ruleSearchTokens[rule.name]
        androidx.compose.runtime.key(currentBgmId, rule, kw, round) {
            VerificationDialog(rule, kw, ruleEngine, finish = done@{ hits, url ->
                if (inAppVerifyRule != (rule to kw) || round != ruleSearchTokens[rule.name] ||
                    rule !in ruleStore.getRules()) return@done
                inAppVerifyRule = null
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    searchSingleRule(rule, kw, allowFallbackAlias = false, resume = true, harvested = hits, verificationUrl = url)
                }
            }, dismiss = { inAppVerifyRule = null })
        }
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

    // Kazumi-style ModalBottomSheet SourceSheet (0-wait because silent precheck ran on page entry!)
    if (showSourceSheet && detailData != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                restoring.forEach { (name, prior) ->
                    ruleSearchTokens[name] = (ruleSearchTokens[name] ?: 0) + 1
                    ruleStates[name] = prior
                }
                restoring.clear()
                showSourceSheet = false
            },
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
                            "并发检索中 ${installedRules.size - pendingCount}/${installedRules.size} · 匹配 $matchedSourceCount 个来源"
                        } else {
                            "${installedRules.size} 个规则 · 匹配 $matchedSourceCount 个来源 ($totalHitCount 个条目)"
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
                                        SourceSearchStatus.PENDING -> if (st.resumed) "正在恢复…" else "检索中…"
                                        SourceSearchStatus.CANDIDATE -> "待确认 · ${st.hits.size} 条"
                                        SourceSearchStatus.CHALLENGE -> if (st.resumed) "仍需验证" else "需要网站验证"
                                        SourceSearchStatus.SUCCESS -> "匹配本番 · ${st.hits.size} 条"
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
                                                text = { Text("手动网站验证") },
                                                enabled = st.status != SourceSearchStatus.PENDING,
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
                                                        searchSingleRule(rule, st.keyword, allowFallbackAlias = false, resume = true)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }

                                if (st.hits.isNotEmpty()) {
                                    HorizontalDivider()
                                    val visible = if (isExpanded) st.hits else st.hits.take(1)
                                    visible.forEach { hit ->
                                        Row(
                                            Modifier.fillMaxWidth().clickable {
                                                if (ruleStates[rule.name] === st && rule in ruleStore.getRules()) {
                                                    if (sourceSheetSelectForTab) {
                                                        loadSourceEpisodesIntoTab(rule, hit.detailUrl)
                                                    } else {
                                                        launchWithRuleAndDetailUrl(rule, hit.detailUrl)
                                                    }
                                                }
                                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(hit.title, modifier = Modifier.weight(1f))
                                            Icon(Icons.Default.PlayArrow, contentDescription = "选源")
                                        }
                                    }
                                    if (st.hits.size > 1) {
                                        TextButton(onClick = { expandedRules[rule.name] = !isExpanded }) {
                                            Text(if (isExpanded) "收起其他条目" else "展开全部 ${st.hits.size} 条")
                                        }
                                    }
                                }
                                when (st.blocked ?: st.status) {
                                    SourceSearchStatus.CHALLENGE -> TextButton(onClick = {
                                        inAppVerifyRule = rule to st.keyword
                                    }) { Text(if (st.resumed) "仍需验证 · 去验证" else "去验证") }
                                    SourceSearchStatus.ERROR -> TextButton(onClick = {
                                        scope.launch { searchSingleRule(rule, st.keyword, false, resume = true) }
                                    }) { Text(if (st.hits.isEmpty()) "重试" else "补搜失败 · 重试") }
                                    SourceSearchStatus.NO_RESULT -> TextButton(onClick = {
                                        editKeywordInput = st.keyword
                                        editKeywordTargetRule = rule
                                    }) { Text("修改检索词") }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val fabAction = remember(installedRules, savedWatchRecord, selectedSource, offlineItems) {
        DetailFabPolicy.resolve(
            installedRules = installedRules,
            savedWatchRecord = savedWatchRecord,
            selectedSource = selectedSource,
            offlineItems = offlineItems,
        )
    }

    val topBarMode = DetailTopBarCollapsePolicy.modeFor(
        hasDetailData = detailData != null,
        hasSeed = seed != null,
    )

    Scaffold(
        modifier = Modifier.afterContentDraw(
            measurement,
            when {
                state.isLoading -> null
                state.errorMessage != null -> OperationResult.FAILURE
                detailData?.anime?.bgmId == state.bgmId -> OperationResult.SUCCESS
                else -> null
            },
        ),
        topBar = {
            DetailTopBar(
                title = detailData?.anime?.displayTitle ?: "番剧详情",
                mode = topBarMode,
                scrollPxProvider = { contentScrollState.value },
                measuredTitleHeightPx = headerTitleHeightPx,
                onBack = onBack,
            )
        },
        floatingActionButton = {
            if (detailData != null) {
                ExtendedFloatingActionButton(
                    onClick = {
                        when (val action = fabAction) {
                            is DetailFabAction.ResumeWatch -> {
                                if (action.completedOffline != null && action.rule == null) {
                                    launchOfflineDownload(action.completedOffline, resumePosMs = action.record.positionMs)
                                } else if (action.rule != null) {
                                    launchWithRuleAndDetailUrl(
                                        rule = action.rule,
                                        detailUrl = action.record.detailUrl,
                                        preferredRoadIdx = action.record.roadIndex,
                                        preferredEpIdx = action.record.episodeIndex,
                                        resumePosMs = action.record.positionMs,
                                    )
                                }
                            }
                            is DetailFabAction.PlaySelectedSource -> {
                                val src = selectedSource ?: return@ExtendedFloatingActionButton
                                val firstRoad = src.roads.indexOfFirst { it.episodes.isNotEmpty() }.coerceAtLeast(0)
                                val firstEp = src.roads.getOrNull(firstRoad)?.episodes?.firstOrNull()
                                val epId = resolveEpisode(
                                    detailData.anime.bgmId,
                                    firstEp?.title.orEmpty(),
                                    0,
                                    detailData.episodes,
                                ).key
                                onLaunchPlayback(
                                    PlaybackLaunchPayload(
                                        bgmId = detailData.anime.bgmId,
                                        episodeId = epId,
                                        title = detailData.anime.displayTitle,
                                        coverUrl = detailData.anime.coverUrl,
                                        detailUrl = src.detailUrl,
                                        rule = src.rule,
                                        roads = src.roads,
                                        catalogEpisodes = detailData.episodes,
                                        initialRoadIndex = firstRoad,
                                        initialEpisodeIndex = 0,
                                    ),
                                )
                            }
                            is DetailFabAction.PlayOfflineOnly -> {
                                launchOfflineDownload(action.offlineItem)
                            }
                            DetailFabAction.GoToRuleManager -> {
                                onNavigateToRuleManager()
                            }
                            DetailFabAction.OpenSourcePicker -> {
                                sourceSheetSelectForTab = false
                                showSourceSheet = true
                            }
                        }
                    },
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    text = {
                        Text(
                            text = fabAction.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .padding(bottom = bottomOverlayPadding)
                        .testTag("detail_fab"),
                )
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
                        .verticalScroll(contentScrollState)
                        .padding(bottom = innerPadding.calculateBottomPadding() + bottomOverlayPadding + 88.dp),
                ) {
                    DetailHeader(
                        detailData = detailData,
                        posterUrl = posterUrl,
                        topPadding = innerPadding.calculateTopPadding(),
                        currentFavoriteStatus = currentFavoriteStatus,
                        detailPoster = detailPoster,
                        onOpenFavoritePicker = { showFavoritePicker = true },
                        onFindSimilarWithAi = {
                            val tagDesc = detailData.tags.take(3).joinToString("、")
                            val prompt = if (tagDesc.isNotBlank()) {
                                "类似《${detailData.anime.displayTitle}》这种${tagDesc}氛围的高分番剧"
                            } else {
                                "和《${detailData.anime.displayTitle}》风格相似的番剧推荐"
                            }
                            onFindSimilarWithAi(prompt)
                        },
                        onCopyTitle = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("番名", detailData.anime.displayTitle))
                        },
                        onTitleBlockHeightChanged = { measuredHeight ->
                            if (measuredHeight > 0 && headerTitleHeightPx != measuredHeight) {
                                headerTitleHeightPx = measuredHeight
                            }
                        },
                    )

                    PrimaryTabRow(
                        selectedTabIndex = activeTab.ordinal,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        DetailTab.entries.forEach { tab ->
                            Tab(
                                selected = activeTab == tab,
                                onClick = {
                                    activeTab = tab
                                    viewModel.onTabSelected(tab)
                                },
                                text = { Text(tab.label) },
                                modifier = Modifier.testTag("detail_tab_${tab.name.lowercase()}"),
                            )
                        }
                    }

                    when (activeTab) {
                        DetailTab.OVERVIEW -> {
                            DetailOverviewTab(
                                detailData = detailData,
                                onTagClick = onSearchByTag,
                            )
                        }
                        DetailTab.EPISODES -> {
                            DetailEpisodesTab(
                                detailData = detailData,
                                installedRules = installedRules,
                                matchedSourceCount = matchedSourceCount,
                                pendingPrecheckCount = pendingCount,
                                selectedSource = selectedSource,
                                offlineItems = offlineItems,
                                onOpenSourceSheet = {
                                    sourceSheetSelectForTab = true
                                    showSourceSheet = true
                                },
                                onNavigateToRuleManager = onNavigateToRuleManager,
                                onRetrySelectedSource = {
                                    selectedSource?.let { src ->
                                        loadSourceEpisodesIntoTab(src.rule, src.detailUrl)
                                    }
                                },
                                onPlayEpisode = { roadIdx, epIdx ->
                                    val src = selectedSource ?: return@DetailEpisodesTab
                                    val ep = src.roads.getOrNull(roadIdx)?.episodes?.getOrNull(epIdx)
                                    val epId = resolveEpisode(
                                        detailData.anime.bgmId,
                                        ep?.title.orEmpty(),
                                        epIdx,
                                        detailData.episodes,
                                    ).key
                                    onLaunchPlayback(
                                        PlaybackLaunchPayload(
                                            bgmId = detailData.anime.bgmId,
                                            episodeId = epId,
                                            title = detailData.anime.displayTitle,
                                            coverUrl = detailData.anime.coverUrl,
                                            detailUrl = src.detailUrl,
                                            rule = src.rule,
                                            roads = src.roads,
                                            catalogEpisodes = detailData.episodes,
                                            initialRoadIndex = roadIdx,
                                            initialEpisodeIndex = epIdx,
                                        ),
                                    )
                                },
                                onPlayOfflineItem = { item -> launchOfflineDownload(item) },
                                onBatchDownload = { _, picked ->
                                    val src = selectedSource ?: return@DetailEpisodesTab
                                    val manager = offlineManager ?: return@DetailEpisodesTab
                                    scope.launch {
                                        val reqs = picked.map { (epIdx, ep) ->
                                            val epId = resolveEpisode(
                                                detailData.anime.bgmId,
                                                ep.title,
                                                epIdx,
                                                detailData.episodes,
                                            ).key.toString()
                                            AnimeEpisodeDownloadRequest(
                                                bgmId = detailData.anime.bgmId,
                                                animeTitle = detailData.anime.displayTitle,
                                                coverUrl = detailData.anime.coverUrl,
                                                episodeId = epId,
                                                episodeIndex = epIdx,
                                                episodeTitle = ep.title,
                                                episodePageUrl = ep.url,
                                                rule = src.rule,
                                                detailUrl = src.detailUrl,
                                            )
                                        }
                                        val added = manager.enqueueEpisodes(reqs)
                                        Toast.makeText(
                                            context,
                                            if (added > 0) "已添加 $added 集至离线下载队列" else "所选剧集已在离线队列中",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                            )
                        }
                        DetailTab.RELATIONS -> {
                            DetailRelationsTab(
                                state = state.relationsState,
                                onRetry = { viewModel.loadRelations(forceRefresh = true) },
                                onOpenRelatedAnime = onOpenRelatedAnime,
                                onPreviewRelatedMusic = { related ->
                                    onPreviewRelatedMusic(
                                        related,
                                        detailData?.anime?.displayTitle.orEmpty(),
                                    )
                                },
                            )
                        }
                        DetailTab.CHARACTERS -> {
                            DetailCharactersTab(
                                state = state.charactersState,
                                onRetry = { viewModel.retryCharacters() },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun sourceGroup(status: SourceSearchStatus?, elapsed: Long?) = when (status) {
    SourceSearchStatus.SUCCESS -> if (elapsed != null) 0 else 1
    SourceSearchStatus.CANDIDATE -> if (elapsed != null) 2 else 3
    SourceSearchStatus.PENDING, null -> 4
    SourceSearchStatus.CHALLENGE -> 5
    SourceSearchStatus.NO_RESULT -> 6
    SourceSearchStatus.ERROR -> 7
}

internal fun <T> rankSources(items: List<T>, state: (T) -> Pair<SourceSearchStatus?, Long?>): List<T> =
    items.map { it to state(it) }
        .sortedWith(compareBy({ sourceGroup(it.second.first, it.second.second) }, { it.second.second ?: Long.MAX_VALUE }))
        .map { it.first }

internal fun resolveDetailTopBarContainerColor(
    pageBackground: Color,
    visualState: DetailTopBarVisualState,
): Color = pageBackground.copy(alpha = visualState.backgroundAlpha)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailTopBar(
    title: String,
    mode: DetailTopBarMode,
    scrollPxProvider: () -> Int,
    measuredTitleHeightPx: Int,
    onBack: () -> Unit,
) {
    val density = LocalDensity.current
    val topGapPx = remember(density) { with(density) { 8.dp.roundToPx() } }
    val fallbackSpanPx = remember(density) { with(density) { 56.dp.roundToPx() } }
    val titleSpanPx = if (measuredTitleHeightPx > 0) measuredTitleHeightPx + topGapPx else fallbackSpanPx
    val visualState by remember(mode, titleSpanPx, scrollPxProvider) {
        derivedStateOf {
            DetailTopBarCollapsePolicy.resolve(
                mode = mode,
                scrollPx = scrollPxProvider(),
                titleSpanPx = titleSpanPx,
            )
        }
    }
    val containerColor = resolveDetailTopBarContainerColor(
        pageBackground = MaterialTheme.colorScheme.background,
        visualState = visualState,
    )
    TopAppBar(
        title = {
            if (visualState.showTopBarTitle) {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .testTag("detail_topbar_title")
                        .graphicsLayer { alpha = visualState.titleAlpha },
                )
            }
        },
        navigationIcon = {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("detail_topbar_back"),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = containerColor,
            scrolledContainerColor = containerColor,
        ),
        modifier = Modifier.testTag("detail_topbar"),
    )
}
