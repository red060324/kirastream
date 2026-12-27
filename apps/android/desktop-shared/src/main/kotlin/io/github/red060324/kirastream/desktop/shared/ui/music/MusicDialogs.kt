package io.github.red060324.kirastream.desktop.shared.ui.music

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
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal val LocalMusicActions = staticCompositionLocalOf<MusicActions> { error("Music actions missing") }

/** Shared song actions always receive the original library identity, even during fallback playback. */
@Stable
internal class MusicActions(
    private val app: DesktopAppContainer,
    private val scope: CoroutineScope,
    private val host: SnackbarHostState,
) {
    var pendingAdd by mutableStateOf<AudioTrack?>(null)
    var favorites by mutableStateOf(emptySet<String>())
    val library get() = app.database.musicPlaylistStore

    fun message(text: String) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            host.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }

    // A script-store emission can precede its preferences (origin and priority) being committed.
    var sourceRevision by mutableIntStateOf(0)
        private set

    fun sourcesChanged() {
        app.audioResolutionPipeline.notifyConfigChanged()
        sourceRevision++
    }

    var enabling by mutableStateOf(false)
        private set

    // Installing the first source removes the empty-state banner. Keep the remaining batch alive.
    fun enableRecommended() {
        if (enabling) return
        enabling = true
        scope.launch {
            try {
                val configured = app.musicPreferences.getSourceRepoUrl()
                val result = app.oneClickRecommendedSourceUseCase.execute(
                    explicitRepoUrl = configured.takeIf { it.isNotBlank() }?.let(::desktopRepositoryUrl),
                )
                sourceRevision++
                val suffix = if (result.hasFailures) "，${result.failures.size} 个失败" else ""
                message("已安装 ${result.installedCount} 个音源$suffix")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("启用失败，请在音源配置中检查仓库")
            } finally {
                enabling = false
            }
        }
    }

    fun favorite(track: AudioTrack) {
        scope.launch {
            try {
                library.toggleFavorite(track)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("收藏失败，请重试")
            }
        }
    }

    fun download(track: AudioTrack) {
        val state = app.musicController.uiState.value
        if (track.key == state.currentTrack?.key && state.fallbackPlaybackTrack != null) {
            message("正在替播。请切回原平台音源后下载原曲")
            return
        }
        scope.launch {
            try {
                val added = app.musicOfflineManager.enqueueTrack(track, app.musicPreferences.getPreferredQuality())
                message(if (added) "已加入离线音乐" else "离线音乐中已有这首歌")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("无法开始下载，请检查原平台音源")
            }
        }
    }
}

@Composable
internal fun MusicActionDialogs(actions: MusicActions) {
    LaunchedEffect(actions) {
        actions.library.observeFavoriteTrackKeys().collect { actions.favorites = it }
    }
    val track = actions.pendingAdd ?: return
    val lists by remember(actions) { actions.library.observePlaylists() }.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var name by remember(track) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun add(existing: Playlist?) {
        if (saving || existing?.isReadOnly == true) return
        saving = true
        scope.launch {
            try {
                val target = existing ?: actions.library.createCustomPlaylist(name.trim())
                actions.library.addTrack(target.id, track)
                actions.message("已加入「${target.name}」")
                actions.pendingAdd = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { actions.pendingAdd = null },
        title = { Text("加入歌单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Muted(track.title + " · " + track.artist, lines = 1)
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(PlaylistPolicy.filterWritableForAddDialog(lists), key = { it.id }) { list ->
                        Row(Modifier.fillMaxWidth().testTag("add_to_${list.id}").action { add(list) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(if (list.isSystemFavorites) Icons.Rounded.Favorite else Icons.Rounded.LibraryMusic,
                                null, tint = colors.primary)
                            Text(list.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Muted("${list.trackCount} 首")
                        }
                    }
                }
                DesktopInput(name, "新建歌单", Modifier.fillMaxWidth().testTag("add_new_name")) { name = it }
                if (error) Text("加入失败，请重试", color = colors.error)
            }
        },
        confirmButton = {
            KiraAction("新建并加入", Icons.Rounded.Add, Modifier.testTag("add_new_confirm"), primary = true,
                enabled = name.isNotBlank() && !saving) { add(null) }
        },
        dismissButton = { TextButton(onClick = { actions.pendingAdd = null }) { Text("取消") } },
    )
}

@Composable
internal fun ConfirmRemoval(
    title: String, description: String, dismiss: () -> Unit, confirm: () -> Unit,
) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(description) },
        confirmButton = {
            TextButton(onClick = confirm, modifier = Modifier.hand().testTag("confirm_delete")) {
                Text("删除", color = colors.error, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.hand()) { Text("取消") } })
}
