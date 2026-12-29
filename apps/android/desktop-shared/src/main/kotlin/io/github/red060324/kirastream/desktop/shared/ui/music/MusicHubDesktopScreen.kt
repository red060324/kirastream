package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.MusicPlatform

@Composable
internal fun MusicHubDesktopScreen(app: DesktopAppContainer, state: MusicBrowseState) {
    val nav = LocalNavigation.current
    val scope = rememberCoroutineScope()
    DisposableEffect(state) {
        state.select(scope)
        onDispose { state.closeListing() }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeader("音乐") {
            Row(Modifier.width(308.dp).height(44.dp)
                .clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainer)
                .testTag("music_open_search").action(nav::navigateToSearch).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), colors.onSurfaceVariant)
                Muted("搜索歌曲、歌手", Modifier.weight(1f), 1)
            }
            KiraIconButton(Icons.Rounded.Tune, "音源配置", Modifier.testTag("music_open_sources")) {
                nav.push(DesktopPage.Sources)
            }
        }
        MusicSetupBanner(app)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (platform in MusicPlatform.entries) {
                Choice(platform.displayName, state.platform == platform, Modifier.testTag("music_platform_${platform.code}")) {
                    state.select(scope, platform)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("发现", !state.charts, Modifier.testTag("music_discover"), Icons.Rounded.Explore) {
                state.select(scope, charts = false)
            }
            Choice("榜单", state.charts, Modifier.testTag("music_charts"), Icons.Rounded.BarChart) {
                state.select(scope, charts = true)
            }
            Spacer(Modifier.weight(1f))
            if (!state.charts) {
                TextButton(onClick = { state.loadListing(scope, newBatch = true) }, enabled = !state.busy,
                    modifier = Modifier.hand().testTag("music_next_batch")) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("换一批")
                }
            }
        }
        if (state.error) {
            Notice("${state.platform.displayName} 加载失败，请检查网络", Modifier.testTag("music_catalog_error"), true) {
                state.loadListing(scope, newBatch = state.exhausted)
            }
        }
        val grid = state.grid
        LaunchedEffect(grid) {
            snapshotFlow {
                val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                grid.isScrollInProgress && !state.charts && !state.exhausted && !state.error && !state.busy &&
                    last >= state.discoverItems.size - 2
            }.collect { atEnd -> if (atEnd) state.loadListing(scope) }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(146.dp), state = grid,
            modifier = Modifier.fillMaxSize().testTag("music_collections"),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (state.charts) {
                items(state.chartItems, key = { it.id }) { chart ->
                    CollectionCard(app, chart.name, chart.coverUrl, chart.updateFrequency, "music_chart_${chart.id}") {
                        nav.push(DesktopPage.Preview(state.platform, chart.id, chart.name, chart.coverUrl, true))
                    }
                }
            } else {
                items(state.discoverItems, key = { it.id }) { list ->
                    CollectionCard(app, list.name, list.coverUrl, list.author.ifBlank { list.playCountLabel },
                        "music_discover_${list.id}") {
                        nav.push(DesktopPage.Preview(state.platform, list.id, list.name, list.coverUrl, false))
                    }
                }
            }
            if (state.busy) {
                items(6) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PulsePlaceholder(Modifier.fillMaxWidth().aspectRatio(1f))
                        PulsePlaceholder(Modifier.fillMaxWidth(.76f).height(15.dp))
                    }
                }
            } else if (!state.error && state.chartItems.isEmpty() && state.discoverItems.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { EmptyState("该平台暂无内容") }
            } else if (!state.charts && !state.error && !state.exhausted) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = { state.loadListing(scope) }, modifier = Modifier.hand().testTag("music_more")) {
                        Text("加载更多歌单")
                    }
                }
            }
        }
    }
}

@Composable
internal fun CollectionCard(
    app: DesktopAppContainer, title: String, cover: String, subtitle: String, tag: String, open: () -> Unit,
) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).testTag(tag).action(open),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        DesktopCover(cover, app.musicImageLoader, "$title 封面", Modifier.fillMaxWidth().aspectRatio(1f),
            fallback = Icons.Rounded.LibraryMusic)
        Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
        if (subtitle.isNotBlank()) Muted(subtitle, lines = 1)
    }
}

@Composable
internal fun MusicSetupBanner(app: DesktopAppContainer) {
    val nav = LocalNavigation.current
    if (nav.bannerDismissed) return
    val scripts by remember(app) { app.database.lxScriptStore.observeScripts() }.collectAsState(initial = null)
    if (scripts?.none { it.supportedSources.isNotEmpty() } != true) return
    Row(Modifier.fillMaxWidth().testTag("music_setup_banner").background(colors.surfaceContainerLow, RoundedCornerShape(15.dp))
        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Muted("Bilibili 可直接播放，其他平台需配置音源", Modifier.weight(1f), 3)
        EnableRecommendedButton()
        TextButton(onClick = { nav.push(DesktopPage.Sources) },
            modifier = Modifier.hand().testTag("banner_sources")) { Text("前往音源配置") }
        KiraIconButton(Icons.Rounded.Close, "本会话关闭", Modifier.testTag("banner_dismiss"), size = 18.dp) {
            nav.bannerDismissed = true
        }
    }
}

@Composable
internal fun EnableRecommendedButton() {
    val actions = LocalMusicActions.current
    KiraAction(if (actions.enabling) "正在启用…" else "一键启用推荐音源", modifier = Modifier.testTag("music_one_click"),
        primary = true, enabled = !actions.enabling, onClick = actions::enableRecommended)
}
