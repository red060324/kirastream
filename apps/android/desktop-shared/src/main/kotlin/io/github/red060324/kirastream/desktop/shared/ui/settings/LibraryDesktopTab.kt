package io.github.red060324.kirastream.desktop.shared.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.offline.LocalOfflineAnimeFileResult
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.music.LocalMusicActions
import io.github.red060324.kirastream.desktop.shared.ui.music.MusicPlaylistsScreen
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryDesktopTab(app: DesktopAppContainer) {
    val nav = LocalNavigation.current
    val hasAnime = app.storageManager.hasOfflineEngine(AnimeDomainId)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        PageHeader("收藏")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("我的歌单", !nav.offlineSection, Modifier.testTag("library_playlists"), Icons.Rounded.LibraryMusic) {
                nav.offlineSection = false
            }
            Choice(if (hasAnime) "离线媒体" else "离线音乐", nav.offlineSection, Modifier.testTag("library_offline"),
                Icons.Rounded.DownloadDone) { nav.offlineSection = true }
        }
        if (nav.offlineSection) OfflineList(app, hasAnime) else MusicPlaylistsScreen(app)
    }
}

@Composable
private fun OfflineList(app: DesktopAppContainer, hasAnime: Boolean) {
    val scope = rememberCoroutineScope()
    val actions = LocalMusicActions.current
    val manager = app.musicOfflineManager
    val store = app.database.offlineDownloadStore
    val downloads by remember(store) { store.observeAll(MusicDomainId) }.collectAsState(emptyList())
    val anime = if (hasAnime) {
        remember(store) { store.observeAll(AnimeDomainId) }.collectAsState(emptyList()).value
    } else emptyList()
    val tracks = remember(downloads) {
        downloads.filter { it.state == DownloadState.COMPLETED }.mapNotNull { manager.decodePayload(it.localRef)?.track }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("offline_music_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        if (anime.isNotEmpty()) {
            item { SectionTitle("离线番剧") }
            items(anime, key = { it.id }) { file ->
                val engine = app.animeOfflineManager ?: return@items
                Panel(Modifier.testTag("offline_anime_item_${file.id}")) {
                    Text("${file.groupTitle} · ${file.title}", fontWeight = FontWeight.SemiBold)
                    OfflineProgress(file)
                    Row {
                        when (file.state) {
                            DownloadState.COMPLETED -> KiraAction("离线播放",
                                modifier = Modifier.testTag("offline_anime_play_${file.id}")) {
                                scope.launch {
                                    when (val result = engine.resolveCompletedLocalFile(file.id)) {
                                        is LocalOfflineAnimeFileResult.Ready ->
                                            app.animeController.playLocalFile(file.groupTitle, file.title, result.filePath)
                                        is LocalOfflineAnimeFileResult.MissingOrCorrupted -> actions.message(result.reason)
                                        null -> Unit
                                    }
                                }
                            }
                            DownloadState.PAUSED, DownloadState.FAILED ->
                                KiraAction(if (file.state == DownloadState.PAUSED) "继续" else "重试") {
                                    scope.launch { engine.resume(file.id) }
                                }
                            else -> KiraAction("暂停") { scope.launch { engine.pause(file.id) } }
                        }
                        TextButton(onClick = { scope.launch { engine.remove(file.id) } }) { Text("删除") }
                    }
                }
            }
            item { SectionTitle("离线音乐") }
        }
        if (downloads.isEmpty()) {
            item { EmptyState("暂无离线音乐，可从歌曲列表下载", Modifier.testTag("offline_music_empty"), Icons.Rounded.Download) }
        }
        items(downloads, key = { it.id }) { file -> OfflineMusicRow(app, file, tracks) }
    }
}

@Composable
private fun OfflineMusicRow(app: DesktopAppContainer, file: OfflineDownloadItem, tracks: List<AudioTrack>) {
    val scope = rememberCoroutineScope()
    val manager = app.musicOfflineManager
    val payload = remember(file.localRef) { manager.decodePayload(file.localRef) }
    var corrupt by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) {
        if (file.state == DownloadState.COMPLETED) {
            corrupt = withContext(Dispatchers.IO) { !manager.isLocalFileIntact(file) }
        }
    }
    Panel(Modifier.testTag("offline_item_${file.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DesktopCover(payload?.track?.coverUrl, app.musicImageLoader, "离线封面", Modifier.size(58.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(file.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Muted(listOfNotNull(payload?.quality?.shortBadge, payload?.track?.artist).joinToString(" · "), lines = 1)
                if (corrupt) Text("离线文件缺失或损坏", color = colors.error, style = MaterialTheme.typography.bodyMedium)
                else OfflineProgress(file)
            }
            when (file.state) {
                DownloadState.COMPLETED -> if (corrupt) {
                    KiraAction("重新下载", modifier = Modifier.testTag("offline_redownload_${file.id}")) {
                        scope.launch { manager.redownload(file.id) }
                    }
                } else {
                    KiraAction("离线播放", Icons.Rounded.PlayArrow, Modifier.testTag("offline_play_${file.id}")) {
                        scope.launch {
                            val valid = withContext(Dispatchers.IO) { manager.isLocalFileIntact(file) }
                            val index = tracks.indexOfFirst { it.key == payload?.track?.key }
                            if (valid && index >= 0) app.musicController.playFromQueue(tracks, index) else corrupt = true
                        }
                    }
                }
                DownloadState.PAUSED -> KiraAction("继续", modifier = Modifier.testTag("offline_resume_${file.id}")) {
                    scope.launch { manager.resume(file.id) }
                }
                DownloadState.FAILED -> KiraAction("重试", modifier = Modifier.testTag("offline_retry_${file.id}")) {
                    scope.launch { manager.retry(file.id) }
                }
                else -> KiraAction("暂停", modifier = Modifier.testTag("offline_pause_${file.id}")) {
                    scope.launch { manager.pause(file.id) }
                }
            }
            KiraIconButton(Icons.Rounded.DeleteOutline, "删除", Modifier.testTag("offline_delete_${file.id}")) {
                scope.launch { manager.remove(file.id) }
            }
        }
    }
}

@Composable
private fun OfflineProgress(file: OfflineDownloadItem) {
    val label = when (file.state) {
        DownloadState.QUEUED -> "排队中"
        DownloadState.RESOLVING -> "解析中"
        DownloadState.DOWNLOADING -> "下载中"
        DownloadState.PAUSED -> "已暂停"
        DownloadState.COMPLETED -> "已完成"
        DownloadState.FAILED -> "下载失败"
    }
    val size = if (file.totalBytes > 0) " / ${formatBytes(file.totalBytes)}" else ""
    Muted("$label · ${formatBytes(file.downloadedBytes)}$size", lines = 1)
    if (file.state == DownloadState.DOWNLOADING || file.state == DownloadState.RESOLVING ||
        file.state == DownloadState.QUEUED || file.state == DownloadState.PAUSED) {
        val modifier = Modifier.fillMaxWidth().testTag("offline_progress_${file.id}")
        if (file.totalBytes > 0) LinearProgressIndicator(
            progress = { (file.downloadedBytes.toFloat() / file.totalBytes).coerceIn(0f, 1f) }, modifier = modifier,
        ) else LinearProgressIndicator(modifier)
    }
}
