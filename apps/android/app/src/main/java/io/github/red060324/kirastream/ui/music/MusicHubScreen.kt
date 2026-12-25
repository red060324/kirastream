package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import kotlinx.coroutines.launch

private enum class MusicHubTab(val label: String) {
    DISCOVER("发现"),
    CHARTS("榜单"),
}

@Composable
fun MusicHubScreen(
    catalogService: MusicCatalogService,
    onOpenSearch: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDiscoverPlaylist: (sourceCode: String, listId: String) -> Unit,
    onOpenChart: (sourceCode: String, chartId: String) -> Unit,
    modifier: Modifier = Modifier,
    scriptStore: LxScriptStore? = null,
    oneClickUseCase: OneClickRecommendedSourceUseCase? = null,
) {
    var activeTab by rememberSaveable { mutableStateOf(MusicHubTab.DISCOVER) }
    var selectedPlatform by rememberSaveable { mutableStateOf(MusicPlatform.WY) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val installedScripts = if (scriptStore != null) {
        scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList()).value
    } else {
        null
    }
    var emptySourceDismissed by rememberSaveable { mutableStateOf(false) }
    var isEnablingRecommended by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }

    val cache = remember(catalogService) { mutableStateMapOf<MusicPlatform, List<MusicDiscoverPlaylist>>() }
    val discovering = activeTab == MusicHubTab.DISCOVER
    val discoverPlaylists = if (discovering) cache[selectedPlatform].orEmpty() else emptyList()
    val platform = selectedPlatform
    var charts by remember(platform, activeTab) { mutableStateOf<List<MusicChartSummary>>(emptyList()) }
    var isLoading by remember(platform, activeTab, reloadNonce) { mutableStateOf(true) }
    var errorMessage by remember(platform, activeTab, reloadNonce) { mutableStateOf<String?>(null) }

    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    LaunchedEffect(catalogService, activeTab, platform, reloadNonce) {
        try {
            if (discovering) {
                val cards = catalogService.fetchDiscoverPlaylists(platform)
                ensureActive()
                cache[platform] = cards
            } else {
                val result = catalogService.fetchCharts(platform)
                ensureActive()
                charts = result
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            ensureActive()
            errorMessage = err.message ?: "${platform.displayName}加载失败"
        }
        isLoading = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("music_hub_screen"),
    ) {
        // Minimal top bar: 发现 | 榜单 + Search + Source Config Gear (zero extra banners/tiles)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.weight(1f),
            ) {
                MusicHubTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    Text(
                        text = tab.label,
                        style = if (selected) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { activeTab = tab }
                            .testTag("music_hub_tab_${tab.name.lowercase()}"),
                    )
                }
            }
            if (discovering) {
                IconButton(
                    onClick = { reloadNonce++ },
                    enabled = !isLoading,
                    modifier = Modifier.testTag("music_discover_refresh"),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新歌单")
                }
            }
            IconButton(
                onClick = onOpenSearch,
                modifier = Modifier.testTag("music_hub_search_btn"),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = "搜索音乐")
            }
            IconButton(
                onClick = onOpenSources,
                modifier = Modifier.testTag("music_hub_sources_btn"),
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = "音源配置")
            }
        }

        // 5-platform selector chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            items(MusicPlatform.entries, key = { it.code }) { platform ->
                FilterChip(
                    selected = selectedPlatform == platform,
                    onClick = { selectedPlatform = platform },
                    label = { Text(platform.displayName) },
                    modifier = Modifier.testTag("music_hub_platform_${platform.code}"),
                )
            }
        }

        if (installedScripts != null && installedScripts.isEmpty() && !emptySourceDismissed) {
            EmptySourceQuickEnableBar(
                tagPrefix = "music_hub",
                isEnabling = isEnablingRecommended,
                errorMessage = enableError,
                onOneClickEnable = {
                    val useCase = oneClickUseCase
                    if (useCase == null) {
                        onOpenSources()
                        return@EmptySourceQuickEnableBar
                    }
                    scope.launch {
                        isEnablingRecommended = true
                        enableError = null
                        try {
                            val outcome = useCase.execute()
                            if (outcome.hasFailures && outcome.installedCount == 0) {
                                enableError = outcome.failures.first().second
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (err: Throwable) {
                            enableError = MusicHttpGuard.redactSecrets(err.message).ifBlank { "一键启用失败，请重试或前往音源配置" }
                        } finally {
                            isEnablingRecommended = false
                        }
                    }
                },
                onOpenSources = onOpenSources,
                onDismiss = { emptySourceDismissed = true },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (discoverPlaylists.isNotEmpty() && (isLoading || errorMessage != null)) {
            Text(
                text = if (isLoading) "正在刷新…" else "刷新失败，显示上次结果 · 点击重试",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.clickable(enabled = !isLoading) { reloadNonce++ }.padding(16.dp),
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                isLoading && discoverPlaylists.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                errorMessage != null && discoverPlaylists.isEmpty() -> {
                    KiraStateView(
                        icon = Icons.Rounded.CloudOff,
                        title = "${selectedPlatform.displayName}暂不可用",
                        subtitle = errorMessage!!,
                        actionLabel = "重试",
                        onAction = { reloadNonce++ },
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                discovering && discoverPlaylists.isEmpty() -> {
                    Text("暂无推荐歌单", modifier = Modifier.align(Alignment.Center))
                }
                discovering -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 4.dp,
                            bottom = 16.dp + miniPlayerPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(discoverPlaylists, key = { "${it.sourceCode}_${it.id}" }) { pl ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenDiscoverPlaylist(pl.sourceCode, pl.id) }
                                    .testTag("music_discover_card_${pl.sourceCode}_${pl.id}"),
                            ) {
                                MusicCoverImage(
                                    url = pl.coverUrl,
                                    contentDescription = pl.name,
                                    shape = RoundedCornerShape(12.dp),
                                    iconSize = 28.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 4.dp,
                            bottom = 16.dp + miniPlayerPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(charts, key = { "${it.sourceCode}_${it.id}" }) { chart ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                tonalElevation = 1.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenChart(chart.sourceCode, chart.id) }
                                    .testTag("music_chart_card_${chart.sourceCode}_${chart.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MusicCoverImage(
                                        url = chart.coverUrl,
                                        contentDescription = chart.name,
                                        shape = RoundedCornerShape(10.dp),
                                        iconSize = 24.dp,
                                        modifier = Modifier.size(56.dp),
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = chart.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (chart.updateFrequency.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = chart.updateFrequency,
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
}
