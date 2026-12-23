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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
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
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.offline.AnimeOfflineManager
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import io.github.red060324.kirastream.ui.favorites.FavoritesScreen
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
    modifier: Modifier = Modifier,
) {
    var selectedSegment by rememberSaveable { mutableStateOf(initialSegment) }

    LaunchedEffect(initialSegment, segmentSyncNonce) {
        selectedSegment = initialSegment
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
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraStateView(
                        icon = Icons.Rounded.LibraryMusic,
                        title = "歌单 · M2 即将上线",
                        subtitle = "下一阶段将开放「我喜欢的音乐」、自建歌单与外部歌单导入同步。",
                    )
                }
            }
            LibrarySegment.OFFLINE -> {
                OfflineDownloadsTabContent(
                    offlineManager = offlineManager,
                    libraryStore = libraryStore,
                    onOpenAnime = onOpenAnime,
                    onLaunchOfflinePlayback = onLaunchOfflinePlayback,
                )
            }
        }
    }
}

@Composable
private fun OfflineDownloadsTabContent(
    offlineManager: AnimeOfflineManager?,
    libraryStore: LocalLibraryStore,
    onOpenAnime: (Long) -> Unit,
    onLaunchOfflinePlayback: (PlaybackLaunchPayload) -> Unit,
) {
    if (offlineManager == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            KiraStateView(
                icon = Icons.Rounded.DownloadDone,
                title = "离线下载服务未就绪",
                subtitle = "当前环境未启用持久化离线引擎",
            )
        }
        return
    }

    val items by offlineManager.observeAllAnimeDownloads().collectAsStateWithLifecycle(initialValue = emptyList())
    val notice by offlineManager.serviceNotice.collectAsStateWithLifecycle()
    val history by libraryStore.historyFlow.collectAsStateWithLifecycle()
    val historyByBgm = history.associateBy { it.bgmId }
    val scope = rememberCoroutineScope()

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
                    TextButton(onClick = { offlineManager.dismissServiceNotice() }) {
                        Text("知道了")
                    }
                }
            }
        }

        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                KiraStateView(
                    icon = Icons.Rounded.DownloadDone,
                    title = "暂无离线下载",
                    subtitle = "在任意番剧详情页的「选集」标签中，勾选剧集即可发起批量离线缓存",
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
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
                        OfflineDownloadRow(
                            item = download,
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
                            onPause = { scope.launch { offlineManager.pause(download.id) } },
                            onResume = { scope.launch { offlineManager.resume(download.id) } },
                            onRetry = { scope.launch { offlineManager.retry(download.id) } },
                            onDelete = { scope.launch { offlineManager.remove(download.id) } },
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
                        DownloadState.RESOLVING -> "正在解析流地址..."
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
                        IconButton(onClick = onResume) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "继续下载")
                        }
                    }
                    DownloadState.FAILED -> {
                        IconButton(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "重试下载")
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
