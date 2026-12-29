package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.*
import io.github.red060324.kirastream.music.catalog.syncExternalPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal suspend fun DesktopAppContainer.refreshPlaylist(list: Playlist) {
    require(PlaylistPolicy.canRefresh(list) == PlaylistMutationResult.Allowed)
    val platform = checkNotNull(MusicPlatform.fromCode(list.sourceCode))
    val id = checkNotNull(list.externalPlaylistId)
    val updated = loadCollection(DesktopPage.Preview(platform, id.removePrefix("chart:"), list.name, list.coverUrl,
        isChart = id.startsWith("chart:"))).requireComplete()
    require(updated.tracks.isNotEmpty() && updated.sourceCode == platform.code && updated.playlistId == id)
    database.musicPlaylistStore.syncExternalPlaylist(updated, currentTimeMillis(), existingPlaylistId = list.id)
}

@Composable
internal fun MusicLocalPlaylistDetailScreen(app: DesktopAppContainer, id: String) {
    val nav = LocalNavigation.current
    val scope = rememberCoroutineScope()
    val actions = LocalMusicActions.current
    val library = actions.library
    val selected by remember(id) { library.observePlaylist(id) }.collectAsState(initial = null)
    val list = selected
    var rename by remember(id) { mutableStateOf(false) }
    var delete by remember(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader("我的歌单", back = true) {
            if (list != null && !list.isSystemFavorites) {
                if (!list.isReadOnly) {
                    KiraIconButton(Icons.Rounded.Edit, "重命名", Modifier.testTag("playlist_rename")) { rename = true }
                }
                KiraIconButton(Icons.Rounded.DeleteOutline, "删除歌单", Modifier.testTag("playlist_delete")) { delete = true }
            }
        }
        if (list == null) {
            LoadingRows()
            return@Column
        }
        if (rename) PlaylistEditor(app, target = list) { rename = false }
        if (delete) ConfirmRemoval("删除「${list.name}」？", "红心收藏与已下载的文件会保留。", { delete = false }) {
            scope.launch {
                library.deletePlaylist(id)
                nav.back()
            }
        }
        if (failed) Notice("刷新失败，已保留原有曲目", error = true)
        LazyColumn(Modifier.fillMaxSize().testTag("playlist_tracks")) {
            item {
                PlaylistHero(app, list.name, list.artwork, list.kindLabel, list.tracks) {
                    if (list.isReadOnly) {
                        KiraIconButton(Icons.Rounded.Refresh, "刷新歌单", Modifier.testTag("playlist_refresh"), enabled = !busy) {
                            busy = true
                            failed = false
                            scope.launch {
                                try {
                                    app.refreshPlaylist(list)
                                    actions.message("歌单已刷新")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    busy = false
                                }
                            }
                        }
                        KiraAction("复刻为自建", modifier = Modifier.testTag("playlist_fork")) {
                            scope.launch {
                                val copy = library.forkImportedAsCustom(id)
                                nav.push(DesktopPage.LocalPlaylist(copy.id))
                            }
                        }
                    }
                }
                if (list.tracks.isEmpty()) EmptyState("这张歌单还没有歌曲")
            }
            itemsIndexed(list.tracks, key = { _, track -> track.key.serialized }) { index, track ->
                MusicTrackRow(app, track, "local_$index",
                    remove = if (list.isReadOnly) null else {
                        { scope.launch { library.removeTrack(id, track.key) } }
                    },
                ) { app.musicController.playFromQueue(list.tracks, index) }
            }
        }
    }
}
