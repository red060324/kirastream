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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.DesktopPage
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistLinkParser
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MusicPlaylistsScreen(app: DesktopAppContainer) {
    val nav = LocalNavigation.current
    val library = app.database.musicPlaylistStore
    // Read once during composition. The header and lazy grid must see the same emission on re-entry.
    val snapshot = remember(library) { library.observePlaylists() }.collectAsState(initial = null).value
    val lists = remember(snapshot) { snapshot?.sortedBy { !it.isSystemFavorites } }
    var create by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    if (create || importing) {
        PlaylistEditor(app, importing = importing, dismiss = { create = false; importing = false })
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Muted(lists?.let { "${it.size} 张歌单" } ?: "正在加载歌单", Modifier.weight(1f))
            KiraAction("导入歌单", Icons.Rounded.Link, Modifier.testTag("playlist_import")) { importing = true }
            KiraAction("新建歌单", Icons.Rounded.Add, Modifier.testTag("playlist_create"), primary = true) { create = true }
        }
        if (lists == null) {
            LoadingRows()
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(152.dp), modifier = Modifier.fillMaxSize().testTag("playlists_grid"),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            items(lists, key = { it.id }) { list ->
                Column(Modifier.clip(RoundedCornerShape(14.dp)).testTag("playlist_${list.id}")
                    .action { nav.push(DesktopPage.LocalPlaylist(list.id)) },
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (list.isSystemFavorites) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(
                            Brush.linearGradient(listOf(colors.primary, colors.primaryContainer)), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Favorite, null, Modifier.fillMaxSize(.40f), colors.onPrimary)
                        }
                    } else {
                        DesktopCover(list.artwork, app.musicImageLoader, "歌单封面", Modifier.fillMaxWidth().aspectRatio(1f),
                            fallback = Icons.Rounded.LibraryMusic)
                    }
                    Text(list.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
                    Muted("${list.kindLabel} · ${list.trackCount} 首", lines = 1)
                }
            }
        }
    }
}

internal val Playlist.artwork get() = coverUrl.ifBlank { tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
internal val Playlist.kindLabel get() = when {
    isSystemFavorites -> "红心收藏"
    isReadOnly -> "只读 · " + (MusicPlatform.fromCode(sourceCode)?.displayName ?: sourceCode.orEmpty())
    else -> "自建歌单"
}

@Composable
internal fun PlaylistEditor(
    app: DesktopAppContainer, target: Playlist? = null, importing: Boolean = false, dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember(target?.id) { mutableStateOf(target?.name.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val title = when {
        importing -> "导入只读歌单"
        target != null -> "重命名歌单"
        else -> "新建歌单"
    }
    val actions = LocalMusicActions.current
    val library = actions.library
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (importing) {
                    Muted("支持网易云、QQ音乐、酷我、酷狗和咪咕。重复导入同一歌单会刷新本地副本。", lines = 3)
                }
                DesktopInput(text, if (importing) "歌单分享链接" else "歌单名称",
                    Modifier.fillMaxWidth().testTag("playlist_edit_input")) { text = it; error = null }
                error?.let { Text(it, color = colors.error) }
            }
        },
        confirmButton = {
            KiraAction(if (saving) "正在保存…" else "保存", modifier = Modifier.testTag("playlist_edit_confirm"),
                primary = true, enabled = text.isNotBlank() && !saving) {
                val value = text.trim()
                saving = true
                scope.launch {
                    try {
                        when {
                            importing -> {
                                val ref = ExternalPlaylistLinkParser.parse(value)
                                if (ref == null) {
                                    error = "无法识别歌单链接"
                                    return@launch
                                }
                                val result = app.musicCatalogService.fetchExternalPlaylist(ref.platform, ref.playlistId)
                                if (result.tracks.isEmpty() || result.completeness.warning != null) {
                                    error = result.completeness.warning ?: "歌单为空，保留本地副本"
                                    return@launch
                                }
                                app.saveReadOnly(result, ref.canonicalUrl)
                                actions.message("已导入「${result.name}」")
                            }
                            target != null -> library.renameCustomPlaylist(target.id, value)
                            else -> library.createCustomPlaylist(value)
                        }
                        dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = if (importing) "导入失败，保留本地副本" else "保存失败，请检查歌单名称"
                    } finally {
                        saving = false
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.hand()) { Text("取消") } },
    )
}
