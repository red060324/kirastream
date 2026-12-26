package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleParser
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.playback.DesktopAnimePlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.policy.AnimeSearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AnimeDesktopTab(
    container: DesktopAppContainer,
    searchFocusTick: Int,
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val repo by container.catalogRepositoryFlow.collectAsState()
    val rules by container.ruleStore.rulesFlow.collectAsState()
    val playbackState by container.animeController.uiState.collectAsState()

    var calendarDays by remember { mutableStateOf<List<CalendarDay>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var selectedDetail by remember { mutableStateOf<AnimeDetail?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchMode by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var ruleJsonInput by remember { mutableStateOf("") }
    var ruleFeedback by remember { mutableStateOf<String?>(null) }
    var selectedRuleName by remember { mutableStateOf<String?>(null) }
    var directUrlInput by remember { mutableStateOf("") }

    fun loadCalendar(force: Boolean = false) {
        scope.launch {
            isLoading = true
            errorMessage = null
            when (val res = repo.getCalendar(forceRefresh = force)) {
                is CatalogResult.Success -> {
                    calendarDays = res.data
                    isSearchMode = false
                }
                is CatalogResult.Failure -> {
                    errorMessage = res.error.message
                }
            }
            isLoading = false
        }
    }

    fun executeSearch() {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            loadCalendar(force = false)
            return
        }
        scope.launch {
            isLoading = true
            errorMessage = null
            val parsed = AnimeSearchQuery.parse(trimmed)
            val res = repo.searchAnimes(
                query = parsed.keyword,
                limit = 25,
                tag = parsed.tag,
            )
            when (res) {
                is CatalogResult.Success -> {
                    searchResults = res.data
                    isSearchMode = true
                }
                is CatalogResult.Failure -> {
                    errorMessage = res.error.message
                }
            }
            isLoading = false
        }
    }

    fun loadDetail(bgmId: Long) {
        scope.launch {
            isLoading = true
            errorMessage = null
            when (val res = repo.getAnimeDetail(bgmId)) {
                is CatalogResult.Success -> selectedDetail = res.data
                is CatalogResult.Failure -> errorMessage = res.error.message
            }
            isLoading = false
        }
    }

    LaunchedEffect(repo) {
        loadCalendar(force = false)
    }

    if (playbackState.isActive) {
        AnimeVideoPlayerOverlay(
            controller = container.animeController,
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    Row(modifier = modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        // Left column: Calendar / Search list
        Column(modifier = Modifier.weight(1.1f).fillMaxHeight()) {
            Text("番剧", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("搜索番剧（支持 tag:标签）") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("anime_search_input")
                        .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                )
                Button(
                    onClick = { executeSearch() },
                    modifier = Modifier.testTag("anime_search_button"),
                ) { Text("搜索") }
                OutlinedButton(onClick = { loadCalendar(force = true) }) { Text("刷新") }
            }
            Spacer(Modifier.height(12.dp))

            if (isLoading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag("anime_loading"))
                }
            } else if (errorMessage != null) {
                Card(Modifier.fillMaxWidth().testTag("anime_error_card")) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(errorMessage.orEmpty(), color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { if (isSearchMode) executeSearch() else loadCalendar(force = true) }) {
                            Text("重试")
                        }
                    }
                }
            } else {
                val itemsToShow: List<AnimeSummary> = if (isSearchMode) {
                    searchResults
                } else {
                    calendarDays.flatMap { it.items }
                }
                if (itemsToShow.isEmpty()) {
                    Text(
                        text = if (isSearchMode) "未找到匹配番剧" else "暂无每日放送数据",
                        modifier = Modifier.padding(12.dp).testTag("anime_empty_state"),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize().testTag("anime_list"),
                    ) {
                        items(itemsToShow, key = { it.bgmId }) { item ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("anime_item_${item.bgmId}")
                                    .clickable { loadDetail(item.bgmId) },
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        text = item.titleCn.ifBlank { item.title },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    val meta = buildString {
                                        if (item.rating > 0.0) append("评分 ${item.rating}")
                                        if (item.rank > 0) {
                                            if (isNotEmpty()) append(" · ")
                                            append("排名 #${item.rank}")
                                        }
                                    }
                                    if (meta.isNotEmpty()) {
                                        Text(meta, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Right column: Detail + Minimal Compliant Playback Entrypoint (Rule or Own Direct URL)
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val detail = selectedDetail
            if (detail == null) {
                Card(Modifier.fillMaxWidth().testTag("anime_detail_empty")) {
                    Column(Modifier.padding(16.dp)) {
                        Text("番剧详情", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text("选择左侧任意番剧条目查看简介、标签与分集信息。")
                    }
                }
            } else {
                Card(Modifier.fillMaxWidth().testTag("anime_detail_card")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            detail.anime.displayTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text("评分 ${detail.anime.rating} · 排名 #${detail.anime.rank} · 共 ${detail.episodes.size} 集")
                        if (detail.tags.isNotEmpty()) {
                            Text("标签：${detail.tags.take(6).joinToString(" / ")}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (detail.summary.isNotBlank()) {
                            Text(detail.summary.take(240), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            HorizontalDivider()

            // Minimal Compliant Playback Entrypoint (NO built-in test streams)
            Card(Modifier.fillMaxWidth().testTag("anime_playback_entry_card")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("合规起播入口", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    // Direct URL input
                    OutlinedTextField(
                        value = directUrlInput,
                        onValueChange = { directUrlInput = it },
                        label = { Text("输入自有合法 http(s):// 直链 URL") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("anime_direct_url_input")
                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                    )
                    Button(
                        onClick = {
                            val title = selectedDetail?.anime?.displayTitle?.ifBlank { "直链播放" } ?: "直链播放"
                            container.animeController.playDirectUrl(
                                title = title,
                                episodeLabel = "直链",
                                rawUrl = directUrlInput,
                            )
                        },
                        modifier = Modifier.testTag("anime_play_direct_button"),
                    ) { Text("播放直链") }

                    HorizontalDivider()

                    // Minimal local single non-WebView JSON rule import/remove
                    Text("本地非 WebView 规则（${rules.size}）", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = ruleJsonInput,
                        onValueChange = { ruleJsonInput = it },
                        label = { Text("粘贴本地单条 Kazumi JSON 规则") },
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("anime_rule_json_input")
                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val raw = ruleJsonInput.trim()
                                scope.launch {
                                    val outcome = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val parsed = KazumiRuleParser.parseMany(raw)
                                            require(parsed.isNotEmpty()) { "规则内容为空或格式无效" }
                                            val serial = container.ruleStore.snapshots.value.serial
                                            container.ruleStore.saveManual(parsed.take(1), serial, confirmed = true)
                                            parsed.first()
                                        }
                                    }
                                    outcome.onSuccess { rule ->
                                        selectedRuleName = rule.name
                                        ruleJsonInput = ""
                                        ruleFeedback = "已导入规则：${rule.name}"
                                    }.onFailure { err ->
                                        ruleFeedback = "规则导入失败：${container.localMediaProxy.redactForLog(err.message ?: "JSON 格式无效")}"
                                    }
                                }
                            },
                            modifier = Modifier.testTag("anime_rule_import_button"),
                        ) { Text("导入规则") }
                    }
                    if (ruleFeedback != null) {
                        Text(
                            ruleFeedback.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("anime_rule_feedback"),
                        )
                    }
                    if (rules.isEmpty()) {
                        Text(
                            "尚未导入本地规则，可粘贴非 WebView JSON 规则或使用上方直链起播。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("anime_rules_empty_hint"),
                        )
                    } else {
                        for (rule in rules.take(3)) {
                            RuleRowItem(
                                rule = rule,
                                selected = selectedRuleName == rule.name,
                                onPlay = {
                                    val title = selectedDetail?.anime?.displayTitle?.ifBlank { rule.name } ?: rule.name
                                    val targetUrl = directUrlInput.trim().ifBlank { rule.baseURL }
                                    container.animeController.playWithRule(
                                        title = title,
                                        episodeLabel = rule.name,
                                        rule = rule,
                                        episodePageUrl = targetUrl,
                                    )
                                },
                                onRemove = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            container.ruleStore.removeRule(rule.name)
                                        }
                                        if (selectedRuleName == rule.name) selectedRuleName = null
                                        ruleFeedback = "已移除规则：${rule.name}"
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleRowItem(
    rule: KazumiRule,
    selected: Boolean,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("anime_rule_row_${rule.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "${rule.name}${if (rule.useWebview) " (WebView)" else ""}${if (selected) " ✓" else ""}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(
                onClick = onPlay,
                modifier = Modifier.testTag("anime_rule_play_${rule.name}"),
            ) { Text("起播") }
            TextButton(
                onClick = onRemove,
                modifier = Modifier.testTag("anime_rule_remove_${rule.name}"),
            ) { Text("移除") }
        }
    }
}

@Composable
fun AnimeVideoPlayerOverlay(
    controller: DesktopAnimePlaybackController,
    modifier: Modifier = Modifier,
) {
    val state by controller.uiState.collectAsState()
    val frame by controller.currentFrame.collectAsState()

    Column(modifier = modifier.background(Color.Black).testTag("anime_video_player_screen")) {
        // Top overlay bar: Back to detail + Title + Fullscreen toggle
        Row(
            modifier = Modifier.fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { controller.exitPlayback() },
                    modifier = Modifier.testTag("anime_player_back_button"),
                ) { Text("返回详情") }
                Text(
                    text = "${state.title} · ${state.episodeLabel}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            OutlinedButton(
                onClick = { controller.toggleFullscreen() },
                modifier = Modifier.testTag("anime_player_fullscreen_button"),
            ) { Text(if (state.isFullscreen) "退出全屏" else "全屏") }
        }

        // Video canvas (same-layer Compose Canvas, zero SwingPanel occlusion)
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val current = frame
            if (current != null) {
                Canvas(modifier = Modifier.fillMaxSize().testTag("anime_video_canvas")) {
                    val dstW = size.width.toInt().coerceAtLeast(1)
                    val dstH = size.height.toInt().coerceAtLeast(1)
                    drawImage(
                        image = current.bitmap,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(dstW, dstH),
                    )
                }
            }
            if (state.isResolving || state.player.state == DesktopPlaybackState.LOADING) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.testTag("anime_player_loading"))
                    if (state.isResolving) {
                        Text(
                            text = "正在解析播放地址...",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("anime_player_resolving_hint"),
                        )
                    }
                }
            }
            if (state.errorMessage != null) {
                Card(modifier = Modifier.padding(16.dp).testTag("anime_player_error")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.errorMessage.orEmpty(), color = MaterialTheme.colorScheme.error)
                        if (!state.runtimeMissingDownloadUrl.isNullOrBlank()) {
                            Text(
                                text = "官方下载指引：${state.runtimeMissingDownloadUrl}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("anime_player_runtime_download_hint"),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.canRetry) {
                                Button(
                                    onClick = { controller.retryLastPlayback() },
                                    modifier = Modifier.testTag("anime_player_retry_button"),
                                ) { Text("重试") }
                            }
                            OutlinedButton(onClick = { controller.exitPlayback() }) { Text("返回") }
                        }
                    }
                }
            }
        }

        // Bottom control bar: Play/Pause, Seek, 5-step playback rates (0.75x-2.0x), Volume
        Column(
            modifier = Modifier.fillMaxWidth().background(Color(0xCC000000)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val duration = state.player.durationMs.coerceAtLeast(1L)
            val progress = (state.player.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            Slider(
                value = progress,
                onValueChange = { frac -> controller.seekTo((frac * duration).toLong()) },
                modifier = Modifier.fillMaxWidth().testTag("anime_player_seek_slider"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { controller.togglePlayPause() },
                        modifier = Modifier.testTag("anime_player_toggle_button"),
                    ) {
                        Text(if (state.player.state == DesktopPlaybackState.PLAYING) "暂停" else "播放")
                    }
                    // 5-step playback rates aligned with Android: 0.75x / 1.0x / 1.25x / 1.5x / 2.0x
                    DesktopAnimePlaybackController.SUPPORTED_PLAYBACK_RATES.forEach { rate ->
                        val selected = kotlin.math.abs(state.player.playbackRate - rate) < 0.01f
                        TextButton(
                            onClick = { controller.setPlaybackRate(rate) },
                            modifier = Modifier.testTag("anime_player_rate_${rate}"),
                        ) {
                            Text(
                                text = "${rate}x",
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("音量", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = state.player.volume,
                        onValueChange = { controller.setVolume(it) },
                        modifier = Modifier.width(120.dp).testTag("anime_player_volume_slider"),
                    )
                }
            }
        }
    }
}
