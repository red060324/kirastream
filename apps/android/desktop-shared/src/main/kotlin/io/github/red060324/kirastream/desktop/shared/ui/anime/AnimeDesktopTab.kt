package io.github.red060324.kirastream.desktop.shared.ui.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.data.rule.KazumiRuleParser
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.domain.model.*
import io.github.red060324.kirastream.domain.policy.AnimeSearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

// Transport exceptions may include complete signed URLs or private endpoint details.
private fun CatalogError.displayMessage(): String = when (this) {
    is CatalogError.NetworkUnavailable -> CatalogError.NetworkUnavailable().message
    is CatalogError.NotFound, is CatalogError.InvalidQuery -> message
}

@Composable
internal fun AnimeDesktopTab(container: DesktopAppContainer) {
    val nav = LocalNavigation.current
    val repo by container.catalogRepositoryFlow.collectAsState()
    var weekday by remember { mutableIntStateOf(LocalDate.now().dayOfWeek.value) }
    var search by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var days by remember { mutableStateOf<List<CalendarDay>>(emptyList()) }
    var results by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf<AnimeSummary?>(null) }
    val grid = rememberLazyGridState()
    val browsing = submitted.isBlank()

    LaunchedEffect(repo, submitted, retry) {
        loading = true
        error = null
        if (browsing) {
            when (val result = repo.getCalendar(forceRefresh = retry > 0)) {
                is CatalogResult.Success -> days = result.data
                is CatalogResult.Failure -> error = result.error.displayMessage()
            }
        } else {
            val query = AnimeSearchQuery.parse(submitted)
            when (val result = repo.searchAnimes(query = query.keyword, limit = 25, tag = query.tag)) {
                is CatalogResult.Success -> results = result.data
                is CatalogResult.Failure -> error = result.error.displayMessage()
            }
        }
        loading = false
    }
    LaunchedEffect(weekday, submitted) { grid.scrollToItem(0) }
    fun resetPanel() {
        subject = null
        details = false
    }
    val entries = remember(days, weekday, results, browsing) {
        if (browsing) CatalogFormatters.pickDayItems(days, weekday) else results
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader("番剧") {
            DesktopSearchField(
                search, "搜索番剧或 tag:标签", "anime_search", Modifier.fillMaxWidth(.60f).widthIn(max = 420.dp),
                nav.searchFocusTick, onChange = { search = it },
                onClear = { search = ""; submitted = ""; resetPanel() },
            ) {
                submitted = search.trim()
                resetPanel()
            }
            KiraIconButton(Icons.Rounded.PlayCircleOutline, "播放直链与本地规则",
                Modifier.testTag("anime_sources_open"), tint = colors.primary, size = 26.dp) { details = !details }
        }
        if (browsing) {
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(15.dp)).padding(4.dp)) {
                weekdays.forEachIndexed { i, name ->
                    val active = weekday == i + 1
                    Choice(name, active, Modifier.weight(1f).testTag("anime_day_${i + 1}")) {
                        weekday = i + 1
                        resetPanel()
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("“$submitted” 的搜索结果", Modifier.weight(1f))
                TextButton(onClick = { submitted = ""; search = ""; resetPanel() },
                    modifier = Modifier.hand().testTag("anime_return_calendar")) { Text("返回放送表") }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val narrow = maxWidth < 750.dp
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!narrow || !details) {
                    Box(Modifier.weight(1f)) {
                        when {
                            loading -> LoadingRows(Modifier.testTag("anime_loading"))
                            error != null -> Notice(error.orEmpty(), Modifier.testTag("anime_error_card"), true) { retry++ }
                            entries.isEmpty() -> EmptyState(
                                if (browsing) "这一天暂无放送" else "没有找到相关番剧",
                                Modifier.testTag("anime_empty_state"), Icons.Rounded.LiveTv,
                            )
                            else -> LazyVerticalGrid(
                                columns = GridCells.Adaptive(135.dp), state = grid,
                                modifier = Modifier.fillMaxSize().testTag("anime_list"),
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                                contentPadding = PaddingValues(bottom = 24.dp),
                            ) {
                                items(entries, key = { it.bgmId }) { item ->
                                    AnimePoster(container, item, subject?.bgmId == item.bgmId) {
                                        subject = item
                                        details = true
                                    }
                                }
                            }
                        }
                    }
                }
                if (details) {
                    AnimeDetailPanel(container, subject, if (narrow) Modifier.weight(1f) else Modifier.width(352.dp)) {
                        resetPanel()
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimePoster(container: DesktopAppContainer, item: AnimeSummary, active: Boolean, open: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).testTag("anime_item_${item.bgmId}").semantics { selected = active }
        .action(open), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        DesktopCover(item.coverUrl, container.animeImageLoader, item.displayTitle + " 海报",
            Modifier.fillMaxWidth().aspectRatio(.75f).testTag("anime_poster_${item.bgmId}"), fallback = Icons.Rounded.LiveTv)
        Text(item.displayTitle, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (active) colors.primary else colors.onSurface, fontSize = 15.sp, lineHeight = 21.sp)
        AnimeRating(item)
    }
}

@Composable
private fun AnimeRating(item: AnimeSummary) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Star, "评分", Modifier.size(16.dp), colors.primary)
        Muted(CatalogFormatters.formatRating(item.rating))
        if (item.rank > 0) Muted(" ·  排名 #${item.rank}", lines = 1)
    }
}

@Composable
private fun AnimeDetailPanel(
    container: DesktopAppContainer, subject: AnimeSummary?, modifier: Modifier, close: () -> Unit,
) {
    val repo by container.catalogRepositoryFlow.collectAsState()
    var detail by remember(subject, repo) { mutableStateOf<AnimeDetail?>(null) }
    var error by remember(subject, repo) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    LaunchedEffect(subject, repo, retry) {
        scroll.scrollTo(0)
        if (subject == null) return@LaunchedEffect
        error = null
        when (val result = repo.getAnimeDetail(subject.bgmId)) {
            is CatalogResult.Success -> detail = result.data
            is CatalogResult.Failure -> error = result.error.displayMessage()
        }
    }
    Column(modifier.fillMaxHeight().verticalScroll(scroll).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(if (subject == null) "播放来源" else "番剧详情", Modifier.weight(1f))
            KiraIconButton(Icons.Rounded.Close, "收起详情", Modifier.testTag("anime_detail_close"), onClick = close)
        }
        if (subject != null) {
            val current = detail
            val anime = current?.anime ?: subject
            Panel(Modifier.testTag("anime_detail_card")) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    DesktopCover(anime.coverUrl, container.animeImageLoader, "详情海报",
                        Modifier.width(90.dp).aspectRatio(.75f).testTag("anime_detail_poster"), fallback = Icons.Rounded.LiveTv)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(anime.displayTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 3,
                            overflow = TextOverflow.Ellipsis)
                        AnimeRating(anime)
                        if (current != null) Muted("共 ${current.episodes.size} 集")
                    }
                }
                if (error != null) Notice(error.orEmpty(), error = true) { retry++ }
                else if (current == null) PulsePlaceholder(Modifier.fillMaxWidth().height(40.dp))
                else {
                    if (current.tags.isNotEmpty()) Muted(current.tags.take(6).joinToString("  /  "))
                    if (current.summary.isNotBlank()) Text(current.summary, style = MaterialTheme.typography.bodyMedium)
                    if (current.episodes.isNotEmpty()) {
                        var expanded by remember(current) { mutableStateOf(false) }
                        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.hand().testTag("anime_episodes")) {
                            Text(if (expanded) "收起分集" else "查看分集")
                        }
                        if (expanded) for (episode in current.episodes) {
                            Muted("第 ${CatalogFormatters.formatEpisodeNumber(episode.epNumber)} 集   " +
                                episode.titleCn.ifBlank { episode.title })
                        }
                    }
                }
            }
        }
        AnimeSources(container, subject?.displayTitle.orEmpty())
    }
}

@Composable
private fun AnimeSources(container: DesktopAppContainer, title: String) {
    val rules by container.ruleStore.rulesFlow.collectAsState()
    val scope = rememberCoroutineScope()
    var directUrl by remember { mutableStateOf("") }
    var ruleText by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    Panel(Modifier.testTag("anime_playback_entry_card")) {
        SectionTitle("播放自有内容")
        DesktopInput(directUrl, "合法的 HTTP(S) 直链", Modifier.fillMaxWidth().testTag("anime_direct_url_input")) {
            directUrl = it
        }
        KiraAction("播放直链", Icons.Rounded.PlayArrow, Modifier.testTag("anime_play_direct_button"), primary = true) {
            container.animeController.playDirectUrl(title.ifBlank { "直链播放" }, "直链", directUrl)
        }
        HorizontalDivider()
        Text("本地规则 · ${rules.size}", fontWeight = FontWeight.SemiBold)
        DesktopInput(ruleText, "粘贴单条 Kazumi JSON 规则", Modifier.fillMaxWidth().testTag("anime_rule_json_input"),
            singleLine = false) { ruleText = it }
        KiraAction("导入规则", Icons.Rounded.Add, Modifier.testTag("anime_rule_import_button")) {
            val raw = ruleText.trim()
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        val parsed = KazumiRuleParser.parseMany(raw).first()
                        container.ruleStore.saveManual(listOf(parsed), container.ruleStore.snapshots.value.serial, confirmed = true)
                        parsed
                    }
                }
                outcome.onSuccess {
                    ruleText = ""
                    feedback = "已导入规则：${it.name}"
                }.onFailure { feedback = "规则导入失败，请检查 JSON 格式" }
            }
        }
        feedback?.let { Text(it, Modifier.testTag("anime_rule_feedback"), style = MaterialTheme.typography.bodyMedium) }
        if (rules.isEmpty()) Muted("尚未导入本地规则", Modifier.testTag("anime_rules_empty_hint"))
        for (rule in rules) {
            Row(Modifier.fillMaxWidth().testTag("anime_rule_row_${rule.name}"), verticalAlignment = Alignment.CenterVertically) {
                Muted(rule.name, Modifier.weight(1f))
                KiraIconButton(Icons.Rounded.PlayArrow, "按规则起播", Modifier.testTag("anime_rule_play_${rule.name}")) {
                    container.animeController.playWithRule(
                        title = title.ifBlank { rule.name }, episodeLabel = rule.name, rule = rule,
                        episodePageUrl = directUrl.trim().ifBlank { rule.baseURL },
                    )
                }
                KiraIconButton(Icons.Rounded.DeleteOutline, "移除规则", Modifier.testTag("anime_rule_remove_${rule.name}")) {
                    scope.launch {
                        withContext(Dispatchers.IO) { container.ruleStore.removeRule(rule.name) }
                        feedback = "已移除规则：${rule.name}"
                    }
                }
            }
        }
    }
}
