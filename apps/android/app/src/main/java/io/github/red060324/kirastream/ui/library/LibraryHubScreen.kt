package io.github.red060324.kirastream.ui.library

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.offline.AnimeOfflineManager
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import io.github.red060324.kirastream.ui.favorites.FavoritesScreen
import io.github.red060324.kirastream.ui.music.LocalMiniPlayerBottomPadding
import io.github.red060324.kirastream.ui.music.MusicCoverImage
import io.github.red060324.kirastream.ui.music.MusicPlaylistsTab
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.settings.formatStorageSize
import kotlinx.coroutines.launch

enum class LibrarySegment(val label: String) {
    WATCHLIST("追番"),
    PLAYLISTS("歌单"),
    OFFLINE("离线下载"),
}

/**
 * Pure context-memory resolver for the Library tab default segment:
 * - Entering from Anime -> defaults to WATCHLIST (追番)
 * - Entering from Music -> defaults to PLAYLISTS (歌单)
 * - Explicit deep jump (e.g. from Storage Settings) -> honors override
 */
object LibraryContextPolicy {
    fun defaultSegmentFor(
        lastMediaDomain: DomainId,
        explicitOverride: LibrarySegment? = null,
    ): LibrarySegment = explicitOverride ?: when (lastMediaDomain) {
        AnimeDomainId -> LibrarySegment.WATCHLIST
        else -> LibrarySegment.PLAYLISTS
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryHubScreen(
    libraryStore: LocalLibraryStore,
    offlineManager: AnimeOfflineManager?,
    initialSegment: LibrarySegment,
    segmentSyncNonce: Int,
    onOpenAnime: (Long) -> Unit,
    onLaunchOfflinePlayback: (PlaybackLaunchPayload) -> Unit,
    offlineStore: OfflineDownloadStore? = null,
    musicOfflineManager: MusicOfflineManager? = null,
    musicPlaylistStore: MusicPlaylistStore? = null,
    musicCatalogService: MusicCatalogService? = null,
    musicPlaybackController: MusicPlaybackController? = null,
    initialOfflineDomain: DomainId = AnimeDomainId,
    onOpenMusicPlaylist: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedSegment by rememberSaveable { mutableStateOf(initialSegment) }
    var selectedOfflineDomainValue by rememberSaveable { mutableStateOf(initialOfflineDomain.value) }

    LaunchedEffect(initialSegment, initialOfflineDomain, segmentSyncNonce) {
        selectedSegment = initialSegment
        selectedOfflineDomainValue = initialOfflineDomain.value
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = "收藏",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(10.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                LibrarySegment.entries.forEachIndexed { index, seg ->
                    SegmentedButton(
                        selected = selectedSegment == seg,
                        onClick = { selectedSegment = seg },
                        shape = SegmentedButtonDefaults.itemShape(index, LibrarySegment.entries.size),
                        modifier = Modifier.testTag("library_seg_${seg.name.lowercase()}"),
                    ) {
                        Text(seg.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        when (selectedSegment) {
            LibrarySegment.WATCHLIST -> {
                FavoritesScreen(
                    libraryStore = libraryStore,
                    onOpenAnime = onOpenAnime,
                    showHeader = false,
                )
            }
            LibrarySegment.PLAYLISTS -> {
                if (musicPlaylistStore != null && musicCatalogService != null) {
                    MusicPlaylistsTab(
                        playlistStore = musicPlaylistStore,
                        catalogService = musicCatalogService,
                        onOpenPlaylist = onOpenMusicPlaylist,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        KiraStateView(
                            icon = Icons.Rounded.LibraryMusic,
                            title = "暂无歌单",
                            subtitle = "歌单服务未初始化",
                        )
                    }
                }
            }
            LibrarySegment.OFFLINE -> {
                DualDomainOfflineDownloadsTab(
                    selectedDomain = DomainId(selectedOfflineDomainValue),
                    onSelectDomain = { selectedOfflineDomainValue = it.value },
                    offlineStore = offlineStore,
                    animeOfflineManager = offlineManager,
                    musicOfflineManager = musicOfflineManager,
                    musicPlaybackController = musicPlaybackController,
                    libraryStore = libraryStore,
                    onOpenAnime = onOpenAnime,
                    onLaunchAnimeOfflinePlayback = onLaunchOfflinePlayback,
                )
            }
        }
    }
}

@Composable
private fun DualDomainOfflineDownloadsTab(
    selectedDomain: DomainId,
    onSelectDomain: (DomainId) -> Unit,
    offlineStore: OfflineDownloadStore?,
    animeOfflineManager: AnimeOfflineManager?,
    musicOfflineManager: MusicOfflineManager?,
    musicPlaybackController: MusicPlaybackController?,
    libraryStore: LocalLibraryStore,
    onOpenAnime: (Long) -> Unit,
    onLaunchAnimeOfflinePlayback: (PlaybackLaunchPayload) -> Unit,
) {
    val allItemsFlow = remember(offlineStore, animeOfflineManager) {
        when {
            offlineStore != null -> offlineStore.observeAll(null)
            animeOfflineManager != null -> animeOfflineManager.observeAllAnimeDownloads()
            else -> kotlinx.coroutines.flow.flowOf(emptyList())
        }
    }
    LaunchedEffect(musicOfflineManager) {
        musicOfflineManager?.ensureReconciled()
    }
    LaunchedEffect(animeOfflineManager) {
        animeOfflineManager?.ensureReconciled()
    }
    val allItems by allItemsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val animeItems = remember(allItems) { allItems.filter { it.domainId == AnimeDomainId } }
    val musicItems = remember(allItems) { allItems.filter { it.domainId == MusicDomainId } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedDomain == AnimeDomainId,
                onClick = { onSelectDomain(AnimeDomainId) },
                label = { Text("番剧 (${animeItems.size})") },
                modifier = Modifier.testTag("offline_domain_tab_anime"),
            )
            FilterChip(
                selected = selectedDomain == MusicDomainId,
                onClick = { onSelectDomain(MusicDomainId) },
                label = { Text("音乐 (${musicItems.size})") },
                modifier = Modifier.testTag("offline_domain_tab_music"),
            )
        }

        if (selectedDomain == MusicDomainId) {
            MusicOfflineListContent(
                items = musicItems,
                musicOfflineManager = musicOfflineManager,
                musicPlaybackController = musicPlaybackController,
            )
        } else {
            AnimeOfflineListContent(
                items = animeItems,
                offlineManager = animeOfflineManager,
                libraryStore = libraryStore,
                onOpenAnime = onOpenAnime,
                onLaunchOfflinePlayback = onLaunchAnimeOfflinePlayback,
            )
        }
    }
}

@Composable
private fun MusicOfflineListContent(
    items: List<OfflineDownloadItem>,
    musicOfflineManager: MusicOfflineManager?,
    musicPlaybackController: MusicPlaybackController?,
) {
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            KiraStateView(
                icon = Icons.Rounded.DownloadDone,
                title = "暂无离线音乐",
                subtitle = "在歌曲播放页点击下载即可缓存到本地",
            )
        }
        return
    }

    val playableTracks: List<AudioTrack> = remember(items, musicOfflineManager) {
        items.mapNotNull { item ->
            if (item.state == DownloadState.COMPLETED) {
                musicOfflineManager?.decodePayload(item.localRef)?.track
            } else {
                null
            }
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = 16.dp + miniPlayerPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_music_list"),
    ) {
        items(items, key = { it.id }) { download ->
            val intact = musicOfflineManager?.isLocalFileIntact(download) ?: (download.state == DownloadState.COMPLETED)
            val payload = musicOfflineManager?.decodePayload(download.localRef)
            Surface(
                shape = RoundedCornerShape(14.dp),
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("offline_music_row_${download.id}"),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MusicCoverImage(
                            url = download.coverUrl,
                            contentDescription = download.title,
                            shape = RoundedCornerShape(8.dp),
                            iconSize = 18.dp,
                            modifier = Modifier.size(44.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = download.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val statusText = when {
                                download.state == DownloadState.COMPLETED && !intact -> "本地文件缺失，点击重下"
                                download.state == DownloadState.COMPLETED ->
                                    "${payload?.quality?.shortBadge.orEmpty()} · ${formatStorageSize(download.totalBytes.coerceAtLeast(download.downloadedBytes))}"
                                download.state == DownloadState.QUEUED -> "排队中"
                                download.state == DownloadState.RESOLVING -> "解析中..."
                                download.state == DownloadState.DOWNLOADING ->
                                    "下载中 ${(download.progressFraction * 100).toInt()}%"
                                download.state == DownloadState.PAUSED ->
                                    "已暂停 · ${formatStorageSize(download.downloadedBytes)}"
                                else -> download.errorReason ?: "下载失败"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (download.state == DownloadState.FAILED || (download.state == DownloadState.COMPLETED && !intact)) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        when {
                            download.state == DownloadState.COMPLETED && intact -> {
                                IconButton(
                                    onClick = {
                                        val track = payload?.track ?: return@IconButton
                                        val list = playableTracks.ifEmpty { listOf(track) }
                                        val clickedIdx = list.indexOfFirst { it.key == track.key }.coerceAtLeast(0)
                                        musicPlaybackController?.playFromContext(
                                            contextId = "offline:music",
                                            tracks = list,
                                            clickedIndex = clickedIdx,
                                        )
                                    },
                                    modifier = Modifier.testTag("offline_music_play_${download.id}"),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "离线播放")
                                }
                                IconButton(
                                    onClick = {
                                        val track = payload?.track ?: return@IconButton
                                        musicPlaybackController?.playNext(track)
                                    },
                                    modifier = Modifier.testTag("offline_music_play_next_${download.id}"),
                                ) {
                                    Icon(Icons.Rounded.QueuePlayNext, contentDescription = "下一首播放")
                                }
                            }
                            download.state == DownloadState.COMPLETED && !intact -> {
                                IconButton(
                                    onClick = { scope.launch { musicOfflineManager?.redownload(download.id) } },
                                    modifier = Modifier.testTag("offline_music_redownload_${download.id}"),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "重新下载")
                                }
                            }
                            download.state == DownloadState.DOWNLOADING ||
                                download.state == DownloadState.QUEUED ||
                                download.state == DownloadState.RESOLVING -> {
                                IconButton(onClick = { scope.launch { musicOfflineManager?.pause(download.id) } }) {
                                    Icon(Icons.Rounded.Pause, contentDescription = "暂停")
                                }
                            }
                            download.state == DownloadState.PAUSED -> {
                                IconButton(onClick = { scope.launch { musicOfflineManager?.resume(download.id) } }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "继续")
                                }
                            }
                            download.state == DownloadState.FAILED -> {
                                IconButton(onClick = { scope.launch { musicOfflineManager?.retry(download.id) } }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "重试")
                                }
                            }
                        }
                        IconButton(onClick = { scope.launch { musicOfflineManager?.remove(download.id) } }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除", modifier = Modifier.size(18.dp))
                        }
                    }
                    if (download.state == DownloadState.DOWNLOADING || download.state == DownloadState.PAUSED) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { download.progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimeOfflineListContent(
    items: List<OfflineDownloadItem>,
    offlineManager: AnimeOfflineManager?,
    libraryStore: LocalLibraryStore,
    onOpenAnime: (Long) -> Unit,
    onLaunchOfflinePlayback: (PlaybackLaunchPayload) -> Unit,
) {
    if (offlineManager == null && items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            KiraStateView(
                icon = Icons.Rounded.DownloadDone,
                title = "暂无离线番剧",
                subtitle = "在番剧详情选集页发起缓存",
            )
        }
        return
    }

    val notice by (offlineManager?.serviceNotice ?: remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) })
        .collectAsStateWithLifecycle()
    val history by libraryStore.historyFlow.collectAsStateWithLifecycle()
    val historyByBgm = history.associateBy { it.bgmId }
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    val grouped = items.groupBy { it.groupId }

    Column(modifier = Modifier.fillMaxSize()) {
        notice?.let { msg ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { offlineManager?.dismissServiceNotice() }) {
                        Text("知道了")
                    }
                }
            }
        }

        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                KiraStateView(
                    icon = Icons.Rounded.DownloadDone,
                    title = "暂无离线番剧",
                    subtitle = "在番剧详情「选集」中勾选剧集即可离线缓存",
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 16.dp + miniPlayerPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.testTag("offline_anime_list"),
            ) {
                grouped.forEach { (groupId, groupItems) ->
                    val bgmId = groupId.toLongOrNull() ?: 0L
                    val groupTitle = groupItems.firstOrNull()?.groupTitle.orEmpty().ifBlank { "番剧 #$groupId" }
                    item(key = "header_$groupId") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = groupTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (bgmId > 0L) {
                                TextButton(onClick = { onOpenAnime(bgmId) }) {
                                    Text("看详情")
                                }
                            }
                        }
                    }
                    items(groupItems, key = { it.id }) { download ->
                        val canRetryOrResume = offlineManager?.canRetryOrResume(download) == true
                        OfflineDownloadRow(
                            item = download,
                            canRetryOrResume = canRetryOrResume,
                            onOpenDetail = if (bgmId > 0L) ({ onOpenAnime(bgmId) }) else null,
                            onPlay = {
                                val decoded = AnimeOfflineManager.decodePayload(download.localRef)
                                val savedPos = historyByBgm[bgmId]
                                    ?.takeIf { decoded != null && it.episodeIndex == decoded.episodeIndex }
                                    ?.positionMs ?: 0L
                                onLaunchOfflinePlayback(
                                    PlaybackLaunchPayload(
                                        bgmId = decoded?.bgmId ?: bgmId,
                                        episodeId = decoded?.episodeId?.toLongOrNull() ?: 1L,
                                        title = download.groupTitle,
                                        coverUrl = download.coverUrl,
                                        detailUrl = decoded?.detailUrl.orEmpty(),
                                        streamUrl = decoded?.requestUri.orEmpty(),
                                        isHls = decoded?.isHls == true,
                                        initialEpisodeIndex = decoded?.episodeIndex ?: 0,
                                        initialPositionMs = savedPos,
                                        isOfflinePlayback = true,
                                        offlineDownloadId = download.id,
                                        offlineCacheKey = decoded?.customCacheKey ?: download.id,
                                        offlineEpisodeId = decoded?.episodeId ?: download.itemKey,
                                        offlineEpisodeIndex = decoded?.episodeIndex,
                                        offlineEpisodeTitle = decoded?.episodeTitle ?: download.title,
                                    ),
                                )
                            },
                            onPause = { scope.launch { offlineManager?.pause(download.id) } },
                            onResume = { scope.launch { offlineManager?.resume(download.id) } },
                            onRetry = { scope.launch { offlineManager?.retry(download.id) } },
                            onDelete = { scope.launch { offlineManager?.remove(download.id) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineDownloadRow(
    item: OfflineDownloadItem,
    canRetryOrResume: Boolean,
    onOpenDetail: (() -> Unit)?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val statusText = when (item.state) {
                        DownloadState.QUEUED -> "排队中"
                        DownloadState.RESOLVING -> "解析中..."
                        DownloadState.DOWNLOADING -> {
                            val pct = (item.progressFraction * 100).toInt()
                            "下载中 $pct% · ${formatStorageSize(item.downloadedBytes)}"
                        }
                        DownloadState.PAUSED -> "已暂停 · ${formatStorageSize(item.downloadedBytes)}"
                        DownloadState.COMPLETED -> "已完成 · ${formatStorageSize(item.totalBytes.coerceAtLeast(item.downloadedBytes))}"
                        DownloadState.FAILED -> item.errorReason ?: "下载失败"
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.state == DownloadState.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                when (item.state) {
                    DownloadState.COMPLETED -> {
                        IconButton(onClick = onPlay) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "离线播放")
                        }
                    }
                    DownloadState.DOWNLOADING, DownloadState.QUEUED, DownloadState.RESOLVING -> {
                        IconButton(onClick = onPause) {
                            Icon(Icons.Rounded.Pause, contentDescription = "暂停下载")
                        }
                    }
                    DownloadState.PAUSED -> {
                        if (canRetryOrResume) {
                            IconButton(onClick = onResume) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "继续下载")
                            }
                        } else if (onOpenDetail != null) {
                            IconButton(onClick = onOpenDetail) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "去详情重选")
                            }
                        }
                    }
                    DownloadState.FAILED -> {
                        if (canRetryOrResume) {
                            IconButton(onClick = onRetry) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "重试下载")
                            }
                        } else if (onOpenDetail != null) {
                            IconButton(onClick = onOpenDetail) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "去详情重选")
                            }
                        }
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除离线", modifier = Modifier.size(20.dp))
                }
            }
            if (item.state == DownloadState.DOWNLOADING || item.state == DownloadState.PAUSED) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
