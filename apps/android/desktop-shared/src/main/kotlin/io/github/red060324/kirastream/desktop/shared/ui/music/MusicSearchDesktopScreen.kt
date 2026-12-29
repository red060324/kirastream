package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*

@Composable
internal fun MusicSearchDesktopScreen(app: DesktopAppContainer, state: MusicBrowseState) {
    val nav = LocalNavigation.current
    val scope = rememberCoroutineScope()
    val selected = state.selectedSource
    val page = state.results(selected)
    DisposableEffect(state) {
        state.resumeSearch(scope)
        onDispose { state.closeSearch() }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeader("搜索", back = true) {
            DesktopSearchField(state.query, "歌曲名或歌手", "music_search", Modifier.fillMaxWidth(.62f),
                nav.searchFocusTick, { state.query = it }, { state.query = ""; state.search(scope) }) {
                state.search(scope)
            }
            KiraIconButton(Icons.Rounded.Tune, "音源配置", Modifier.testTag("search_sources")) {
                nav.push(DesktopPage.Sources)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            state.sources.forEach { source ->
                val code = source.sourceCode
                val error = state.results(code)?.error == true
                Choice(source.displayName + if (error) " · 失败" else "", selected == code,
                    Modifier.testTag("search_source_$code")) { state.selectedSource = code }
            }
        }
        if (selected != app.bilibiliAudioProvider.sourceCode) MusicSetupBanner(app)
        when {
            state.submitted.isBlank() -> EmptyState("输入关键词，同时搜索六个平台", icon = Icons.Rounded.Search)
            page == null -> LoadingRows()
            else -> {
                if (page.error) Notice("该平台搜索失败，其他平台结果仍可查看", Modifier.testTag("search_error_$selected"),
                    error = true) { state.fetch(scope, selected) }
                LaunchedEffect(page.scroll, selected) {
                    snapshotFlow {
                        val latest = state.results(selected)
                        val last = page.scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                        latest != null && !latest.loading && !latest.exhausted && !latest.error && page.scroll.isScrollInProgress &&
                            last >= latest.tracks.size - 2
                    }.collect { atEnd -> if (atEnd) state.fetch(scope, selected) }
                }
                LazyColumn(Modifier.fillMaxSize().testTag("search_results"), state = page.scroll,
                    contentPadding = PaddingValues(bottom = 24.dp)) {
                    itemsIndexed(page.tracks, key = { _, track -> track.key.serialized }) { index, track ->
                        MusicTrackRow(app, track, "search_${selected}_$index") { app.musicController.insertAndPlay(track) }
                    }
                    if (page.loading) item { LoadingRows() }
                    else if (!page.error && page.tracks.isEmpty()) item { EmptyState("该平台没有找到相关歌曲") }
                    else if (!page.error && !page.exhausted) {
                        item {
                            TextButton(onClick = { state.fetch(scope, selected) },
                                modifier = Modifier.fillMaxWidth().hand().testTag("search_more")) { Text("加载更多歌曲") }
                        }
                    }
                }
            }
        }
    }
}
