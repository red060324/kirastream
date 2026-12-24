package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistLinkParser
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.syncExternalPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
fun MusicPlaylistsTab(
    playlistStore: MusicPlaylistStore,
    catalogService: MusicCatalogService,
    onOpenPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playlists by playlistStore.observePlaylists().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    var showCreateDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var importInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }

    LaunchedEffect(playlistStore) {
        playlistStore.ensureSystemFavorites()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("music_playlists_tab"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.weight(1f).testTag("playlist_create_btn"),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("新建歌单")
            }
            OutlinedButton(
                enabled = !isImporting,
                onClick = { showImportDialog = true },
                modifier = Modifier.weight(1f).testTag("playlist_import_btn"),
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isImporting) "导入中..." else "导入歌单")
            }
        }

        feedback?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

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
            items(playlists, key = { it.id }) { pl ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPlaylist(pl.id) }
                        .testTag("playlist_card_${pl.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (pl.kind == PlaylistKind.FAVORITES) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFFF5E7E).copy(alpha = 0.16f),
                                modifier = Modifier.size(50.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color(0xFFFF5E7E))
                                }
                            }
                        } else {
                            MusicCoverImage(
                                url = pl.coverUrl,
                                contentDescription = pl.name,
                                shape = RoundedCornerShape(10.dp),
                                iconSize = 22.dp,
                                modifier = Modifier.size(50.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (pl.kind == PlaylistKind.IMPORTED_READONLY) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                    ) {
                                        Text(
                                            text = "只读同步",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "${pl.trackCount} 首",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("新建歌单") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    singleLine = true,
                    placeholder = { Text("歌单名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistName.trim().isNotEmpty(),
                    onClick = {
                        val name = newPlaylistName.trim()
                        showCreateDialog = false
                        newPlaylistName = ""
                        scope.launch {
                            playlistStore.createCustomPlaylist(name)
                        }
                    },
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("取消") } },
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入外部歌单") },
            text = {
                OutlinedTextField(
                    value = importInput,
                    onValueChange = { importInput = it },
                    singleLine = true,
                    placeholder = { Text("粘贴网易/QQ/酷我/酷狗/咪咕歌单链接") },
                    modifier = Modifier.fillMaxWidth().testTag("playlist_import_input"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = importInput.trim().isNotEmpty(),
                    onClick = {
                        val raw = importInput.trim()
                        showImportDialog = false
                        importInput = ""
                        scope.launch {
                            isImporting = true
                            feedback = null
                            val parsed = ExternalPlaylistLinkParser.parse(raw)
                            if (parsed == null) {
                                feedback = "无法识别该歌单链接"
                            } else {
                                runCatching {
                                    val detail = catalogService.fetchExternalPlaylist(parsed.platform, parsed.playlistId)
                                    playlistStore.syncExternalPlaylist(detail, currentTimeMillis(), externalUrl = parsed.canonicalUrl)
                                }.onSuccess { imported ->
                                    feedback = "已同步「${imported.name}」(${imported.trackCount} 首)"
                                }.onFailure { err ->
                                    feedback = err.message ?: "导入失败"
                                }
                            }
                            isImporting = false
                        }
                    },
                ) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicPlaylistDetailScreen(
    playlistId: String,
    playlistStore: MusicPlaylistStore,
    catalogService: MusicCatalogService,
    offlineManager: MusicOfflineManager,
    controller: MusicPlaybackController,
    onOpenPlaylist: (String) -> Unit,
    onBack: () -> Unit,
) {
    val playlist by playlistStore.observePlaylist(playlistId).collectAsStateWithLifecycle(initialValue = null)
    val favoriteKeys by playlistStore.observeFavoriteTrackKeys().collectAsStateWithLifecycle(initialValue = emptySet())
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isRefreshing by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = playlist?.name ?: "歌单",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    val pl = playlist
                    if (pl != null && pl.kind == PlaylistKind.CUSTOM) {
                        IconButton(onClick = {
                            renameText = pl.name
                            showRenameDialog = true
                        }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "重命名")
                        }
                    }
                    if (pl != null && !pl.isSystemFavorites) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    playlistStore.deletePlaylist(pl.id)
                                    onBack()
                                }
                            },
                            modifier = Modifier.testTag("playlist_delete_btn"),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除歌单")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        val pl = playlist
        if (pl == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("music_playlist_detail_${pl.id}"),
        ) {
            // Compact action strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = pl.tracks.isNotEmpty(),
                    onClick = { controller.playAllFromContext("playlist:${pl.id}", pl.tracks) },
                    modifier = Modifier.testTag("playlist_play_all_btn"),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("播放全部 (${pl.trackCount})")
                }
                if (pl.kind == PlaylistKind.IMPORTED_READONLY) {
                    OutlinedButton(
                        enabled = !isRefreshing,
                        onClick = {
                            val platform = MusicPlatform.fromCode(pl.sourceCode)
                            val extId = pl.externalPlaylistId
                            if (platform != null && !extId.isNullOrBlank()) {
                                scope.launch {
                                    isRefreshing = true
                                    statusMsg = null
                                    runCatching {
                                        val detail = catalogService.fetchExternalPlaylist(platform, extId)
                                        playlistStore.syncExternalPlaylist(detail, currentTimeMillis(), existingPlaylistId = pl.id)
                                    }.onSuccess {
                                        statusMsg = "已刷新同步"
                                    }.onFailure { err ->
                                        statusMsg = err.message ?: "刷新失败"
                                    }
                                    isRefreshing = false
                                }
                            }
                        },
                        modifier = Modifier.testTag("playlist_refresh_btn"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("刷新")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val forked = playlistStore.forkImportedAsCustom(pl.id)
                                onOpenPlaylist(forked.id)
                            }
                        },
                        modifier = Modifier.testTag("playlist_fork_btn"),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("复制自建")
                    }
                }
            }

            statusMsg?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = 16.dp + miniPlayerPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(pl.tracks, key = { idx, track -> "$idx:${track.key.serialized}" }) { idx, track ->
                    MusicTrackListItem(
                        track = track,
                        isFavorite = track.key.serialized in favoriteKeys,
                        onPlay = { controller.playFromContext("playlist:${pl.id}", pl.tracks, idx) },
                        onToggleFavorite = { scope.launch { playlistStore.toggleFavorite(track) } },
                        onDownload = {
                            scope.launch {
                                offlineManager.enqueueTrack(track, controller.state.value.activeQuality)
                            }
                        },
                        onPlayNext = { controller.playNext(track) },
                        onRemoveFromPlaylist = if (!pl.isReadOnly) {
                            { scope.launch { playlistStore.removeTrack(pl.id, track.key) } }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    if (showRenameDialog && playlist != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名歌单") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.trim().isNotEmpty(),
                    onClick = {
                        val next = renameText.trim()
                        showRenameDialog = false
                        scope.launch { playlistStore.renameCustomPlaylist(playlist!!.id, next) }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicCollectionPreviewScreen(
    sourceCode: String,
    collectionId: String,
    isChart: Boolean,
    catalogService: MusicCatalogService,
    playlistStore: MusicPlaylistStore,
    offlineManager: MusicOfflineManager,
    controller: MusicPlaybackController,
    onBack: () -> Unit,
) {
    val favoriteKeys by playlistStore.observeFavoriteTrackKeys().collectAsStateWithLifecycle(initialValue = emptySet())
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    var title by remember { mutableStateOf(if (isChart) "榜单详情" else "歌单预览") }
    var tracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var importFeedback by remember { mutableStateOf<String?>(null) }

    var retry by remember { mutableStateOf(0) }
    var preview by remember(sourceCode, collectionId, isChart) { mutableStateOf<ExternalPlaylistDetail?>(null) }
    val warning = preview?.completeness?.warning
    LaunchedEffect(sourceCode, collectionId, isChart, retry) {
        preview = null
        importFeedback = null
        isLoading = true
        errorMsg = null
        val platform = MusicPlatform.fromCode(sourceCode)
        if (platform == null) {
            errorMsg = "未知音乐平台"
            isLoading = false
            return@LaunchedEffect
        }
        runCatching {
            if (isChart) {
                val charts = runCatching { catalogService.fetchCharts(platform) }.getOrDefault(emptyList())
                charts.firstOrNull { it.id == collectionId }?.let {
                    title = it.name
                }
                tracks = catalogService.fetchChartTracks(platform, collectionId)
            } else {
                val detail = catalogService.fetchExternalPlaylist(platform, collectionId)
                ensureActive()
                preview = detail
                title = detail.name
                tracks = detail.tracks
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            errorMsg = err.message ?: "加载失败"
        }
        isLoading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag(if (isChart) "music_chart_preview" else "music_discover_preview"),
        ) {
            when {
                isLoading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                errorMsg != null -> {
                    Column(modifier = Modifier.align(Alignment.Center)) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { retry++ }) { Text("重试") }
                    }
                }
                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = tracks.isNotEmpty(),
                                onClick = {
                                    controller.playAllFromContext("online:$sourceCode:$collectionId", tracks)
                                },
                                modifier = Modifier.testTag("online_preview_play_all_btn"),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("播放全部 (${tracks.size})")
                            }
                            val snapshot = preview
                            if (snapshot != null && warning == null && tracks.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            importFeedback = try {
                                                playlistStore.syncExternalPlaylist(snapshot, currentTimeMillis())
                                                "已导入为只读歌单"
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (error: Exception) {
                                                error.message ?: "导入失败"
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("导入歌单")
                                }
                            }
                        }
                        warning?.let { message ->
                            TextButton(onClick = { retry++ }) { Text("$message · 重试") }
                        }
                        importFeedback?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 6.dp,
                                bottom = 16.dp + miniPlayerPadding,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(tracks, key = { idx, track -> "$idx:${track.key.serialized}" }) { idx, track ->
                                MusicTrackListItem(
                                    track = track,
                                    isFavorite = track.key.serialized in favoriteKeys,
                                    onPlay = {
                                        controller.playFromContext("online:$sourceCode:$collectionId", tracks, idx)
                                    },
                                    onToggleFavorite = { scope.launch { playlistStore.toggleFavorite(track) } },
                                    onDownload = {
                                        scope.launch {
                                            offlineManager.enqueueTrack(track, controller.state.value.activeQuality)
                                        }
                                    },
                                    onPlayNext = { controller.playNext(track) },
                                    rowTestTag = "online_track_${idx}_${track.key.sourceCode}_${track.key.trackId}",
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
