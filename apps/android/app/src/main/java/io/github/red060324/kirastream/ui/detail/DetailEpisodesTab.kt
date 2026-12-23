package io.github.red060324.kirastream.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.policy.DownloadStatePolicy
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.resolveEpisode
import io.github.red060324.kirastream.ui.designsystem.KiraStateView

/**
 * Episodes Tab:
 * - Strictly honors `resolution.source-order`: only fetches episodes after user picks a source
 *   in `SourceSheet` (or on demand for an existing saved watch source).
 * - 4-column episode grid + road selector + switch source + batch offline download mode
 *   (with idempotent dedup for queued/resolving/downloading/completed episodes).
 * - Full recovery states: loading, empty, error retry/switch-source, and no-rules (distinguishing offline availability).
 */
@Composable
fun DetailEpisodesTab(
    detailData: AnimeDetail,
    installedRules: List<KazumiRule>,
    matchedSourceCount: Int,
    pendingPrecheckCount: Int,
    selectedSource: SelectedSourceEpisodes?,
    offlineItems: List<OfflineDownloadItem>,
    onOpenSourceSheet: () -> Unit,
    onNavigateToRuleManager: () -> Unit,
    onRetrySelectedSource: () -> Unit,
    onPlayEpisode: (roadIndex: Int, episodeIndex: Int) -> Unit,
    onPlayOfflineItem: (OfflineDownloadItem) -> Unit,
    onBatchDownload: (roadIndex: Int, episodes: List<Pair<Int, RuleEpisode>>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val offlineByItemKey = remember(offlineItems) { offlineItems.associateBy { it.itemKey } }
    val completedOffline = remember(offlineItems) { offlineItems.filter { it.state == DownloadState.COMPLETED } }

    var selectedRoadIdx by remember(selectedSource?.rule?.name, selectedSource?.detailUrl) { mutableIntStateOf(0) }
    var batchDownloadMode by remember(selectedSource?.rule?.name, selectedSource?.detailUrl) { mutableStateOf(false) }
    val selectedBatchIndices = remember(selectedSource?.rule?.name, selectedSource?.detailUrl, selectedRoadIdx) {
        mutableStateListOf<Int>()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        when {
            installedRules.isEmpty() -> {
                if (completedOffline.isNotEmpty()) {
                    Text(
                        text = "已离线剧集（无规则仍可离线播放）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OfflineGrid(completedOffline, onPlayOfflineItem)
                    Spacer(modifier = Modifier.height(12.dp))
                }
                KiraStateView(
                    icon = Icons.Rounded.CloudOff,
                    title = "尚未安装规则",
                    subtitle = "前往规则管理安装番剧来源后，即可在线选集或批量离线缓存",
                    actionLabel = "前往规则管理",
                    onAction = onNavigateToRuleManager,
                )
            }

            selectedSource == null -> {
                // Pre-check status bar + Open SourceSheet button (never auto-fetches episodes)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "播放源选集",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val hint = when {
                                pendingPrecheckCount > 0 && matchedSourceCount == 0 ->
                                    "正在静默预检片源 (${installedRules.size - pendingPrecheckCount}/${installedRules.size})"
                                matchedSourceCount > 0 ->
                                    "已匹配 $matchedSourceCount 个来源，点击选择后展开选集与离线下载"
                                else ->
                                    "点击选择播放源以获取选集列表"
                            }
                            Text(
                                text = hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onOpenSourceSheet,
                            modifier = Modifier.testTag("detail_choose_source_btn"),
                        ) {
                            Text("选择播放源")
                        }
                    }
                }

                if (completedOffline.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "已离线缓存 (${completedOffline.size} 集)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OfflineGrid(completedOffline, onPlayOfflineItem)
                }

                if (detailData.episodes.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Bangumi 放送章节 (${detailData.episodes.size} 话 · 点选集选择播放源)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val rows = detailData.episodes.chunked(4)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        rows.forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowItems.forEach { ep ->
                                    val label = if (ep.epNumber % 1.0 == 0.0) "${ep.epNumber.toInt()}" else "${ep.epNumber}"
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        tonalElevation = 1.dp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable(onClick = onOpenSourceSheet),
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "第${label}话",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                repeat(4 - rowItems.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                // Selected source header: current source + switch source + batch offline toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "当前源：${selectedSource.rule.name}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = onOpenSourceSheet,
                            modifier = Modifier.testTag("detail_switch_source_btn"),
                        ) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("换源")
                        }
                        if (selectedSource.roads.isNotEmpty()) {
                            FilledTonalButton(
                                onClick = {
                                    batchDownloadMode = !batchDownloadMode
                                    selectedBatchIndices.clear()
                                },
                                modifier = Modifier.testTag("detail_batch_offline_btn"),
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (batchDownloadMode) "取消" else "批量离线")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                when {
                    selectedSource.isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("正在获取「${selectedSource.rule.name}」选集...", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    selectedSource.errorMessage != null -> {
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "获取选集失败",
                            subtitle = selectedSource.errorMessage,
                            actionLabel = "重试",
                            onAction = onRetrySelectedSource,
                        )
                    }

                    selectedSource.roads.isEmpty() -> {
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "该来源暂无可用选集",
                            subtitle = "可点击上方「换源」尝试其他播放来源",
                            actionLabel = "换源",
                            onAction = onOpenSourceSheet,
                        )
                    }

                    else -> {
                        val safeRoadIdx = selectedRoadIdx.coerceIn(0, selectedSource.roads.lastIndex)
                        if (selectedSource.roads.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                selectedSource.roads.forEachIndexed { idx, road ->
                                    FilterChip(
                                        selected = safeRoadIdx == idx,
                                        onClick = {
                                            selectedRoadIdx = idx
                                            selectedBatchIndices.clear()
                                        },
                                        label = { Text(road.name.ifBlank { "线路 ${idx + 1}" }) },
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        val episodes = selectedSource.roads[safeRoadIdx].episodes
                        if (batchDownloadMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "已选 ${selectedBatchIndices.size} 集（已下载/排队中自动去重）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    enabled = selectedBatchIndices.isNotEmpty(),
                                    onClick = {
                                        val picked = selectedBatchIndices.sorted().mapNotNull { idx ->
                                            episodes.getOrNull(idx)?.let { idx to it }
                                        }
                                        if (picked.isNotEmpty()) {
                                            onBatchDownload(safeRoadIdx, picked)
                                            batchDownloadMode = false
                                            selectedBatchIndices.clear()
                                        }
                                    },
                                    modifier = Modifier.testTag("detail_start_batch_download_btn"),
                                ) {
                                    Text("开始离线 (${selectedBatchIndices.size})")
                                }
                            }
                        }

                        // 4-column episode grid
                        val indexedRows = episodes.withIndex().chunked(4)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            indexedRows.forEach { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowItems.forEach { (epIdx, ep) ->
                                        val epKey = resolveEpisode(
                                            detailData.anime.bgmId,
                                            ep.title,
                                            epIdx,
                                            detailData.episodes,
                                        ).key.toString()
                                        val offline = offlineByItemKey[epKey]
                                        val alreadyTracked = offline != null &&
                                            DownloadStatePolicy.isActiveOrFinishedForDedup(offline.state)
                                        val isChecked = epIdx in selectedBatchIndices

                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = when {
                                                batchDownloadMode && isChecked -> MaterialTheme.colorScheme.primaryContainer
                                                offline?.state == DownloadState.COMPLETED -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                                                else -> MaterialTheme.colorScheme.surfaceContainerLow
                                            },
                                            border = if (batchDownloadMode && isChecked) {
                                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                            } else {
                                                null
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable {
                                                    if (batchDownloadMode) {
                                                        if (!alreadyTracked) {
                                                            if (isChecked) selectedBatchIndices.remove(epIdx)
                                                            else selectedBatchIndices.add(epIdx)
                                                        }
                                                    } else {
                                                        onPlayEpisode(safeRoadIdx, epIdx)
                                                    }
                                                },
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                Text(
                                                    text = ep.title,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (offline != null) {
                                                    val tag = when (offline.state) {
                                                        DownloadState.COMPLETED -> "已离线"
                                                        DownloadState.DOWNLOADING -> "${(offline.progressFraction * 100).toInt()}%"
                                                        DownloadState.QUEUED, DownloadState.RESOLVING -> "队列中"
                                                        DownloadState.PAUSED -> "已暂停"
                                                        DownloadState.FAILED -> "失败"
                                                    }
                                                    Text(
                                                        text = tag,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    repeat(4 - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineGrid(
    items: List<OfflineDownloadItem>,
    onPlayOfflineItem: (OfflineDownloadItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(4).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onPlayOfflineItem(item) },
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                repeat(4 - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
