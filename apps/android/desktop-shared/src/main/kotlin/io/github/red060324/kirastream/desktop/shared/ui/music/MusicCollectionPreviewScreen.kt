package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.catalog.*
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Chart and playlist ids can collide on one platform. Give chart snapshots a separate namespace. */
internal suspend fun DesktopAppContainer.loadCollection(page: DesktopPage.Preview): ExternalPlaylistDetail {
    val api = musicCatalogService
    if (!page.isChart) return api.fetchExternalPlaylist(page.platform, page.id)
    return ExternalPlaylistDetail(page.platform.code, "chart:${page.id}", page.title, page.cover,
        api.fetchChartTracks(page.platform, page.id))
}

internal suspend fun DesktopAppContainer.saveReadOnly(detail: ExternalPlaylistDetail, link: String): Playlist {
    require(detail.tracks.isNotEmpty())
    return database.musicPlaylistStore.syncExternalPlaylist(detail, currentTimeMillis(), externalUrl = link)
}

@Composable
internal fun MusicCollectionPreviewScreen(app: DesktopAppContainer, page: DesktopPage.Preview) {
    val scope = rememberCoroutineScope()
    val actions = LocalMusicActions.current
    var detail by remember(page) { mutableStateOf<ExternalPlaylistDetail?>(null) }
    var failed by remember(page) { mutableStateOf(false) }
    var saving by remember(page) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(page, attempt) {
        failed = false
        try {
            detail = app.loadCollection(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader(if (page.isChart) "榜单详情" else "歌单预览", back = true)
        val loaded = detail
        when {
            failed -> Notice("无法加载曲目", error = true) { attempt++ }
            loaded == null -> LoadingRows()
            else -> {
                val tracks = loaded.tracks.distinctBy { it.key }
                LazyColumn(Modifier.fillMaxSize().testTag("preview_tracks")) {
                    item {
                        PlaylistHero(app, loaded.name, loaded.coverUrl.ifBlank { page.cover }, page.platform.displayName, tracks) {
                            KiraAction("导入歌单", Icons.Rounded.Add, Modifier.testTag("preview_import"),
                                enabled = tracks.isNotEmpty() && loaded.completeness == PlaylistCompleteness.COMPLETE && !saving) {
                                saving = true
                                scope.launch {
                                    try {
                                        app.saveReadOnly(loaded, "${loaded.sourceCode}:${loaded.playlistId}")
                                        actions.message("已保存至我的歌单")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        actions.message("导入失败，请重试")
                                    } finally {
                                        saving = false
                                    }
                                }
                            }
                        }
                        loaded.completeness.warning?.let { Notice(it, Modifier.testTag("preview_incomplete")) }
                        if (tracks.isEmpty()) EmptyState("暂无可用曲目")
                    }
                    itemsIndexed(tracks, key = { _, track -> track.key.serialized }) { index, track ->
                        MusicTrackRow(app, track, "preview_$index") { app.musicController.playFromQueue(tracks, index) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaylistHero(
    app: DesktopAppContainer, title: String, cover: String, source: String, tracks: List<AudioTrack>,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DesktopCover(cover, app.musicImageLoader, "歌单封面", Modifier.size(128.dp), 16.dp, Icons.Rounded.LibraryMusic)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Muted("$source  ·  ${tracks.size} 首")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                KiraAction("播放全部", Icons.Rounded.PlayArrow, Modifier.testTag("playlist_play_all"), primary = true,
                    enabled = tracks.isNotEmpty()) { app.musicController.playFromQueue(tracks, 0) }
                actions()
            }
        }
    }
}
