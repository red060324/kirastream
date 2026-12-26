package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.offline.LocalOfflineAnimeFileResult
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

@Composable
fun OfflineMusicDesktopTab(
    container: DesktopAppContainer,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val json = remember { Json { ignoreUnknownKeys = true } }
    val items by container.database.offlineDownloadStore
        .observeAll(MusicDomainId)
        .collectAsState(initial = emptyList())
    val animeItems by container.database.offlineDownloadStore
        .observeAll(AnimeDomainId)
        .collectAsState(initial = emptyList())
    var offlineNotice by remember { mutableStateOf<String?>(null) }

    val playableTracks: List<AudioTrack> = remember(items) {
        items.mapNotNull { item ->
            runCatching { json.decodeFromString<MusicOfflinePayload>(item.localRef).track }.getOrNull()
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (container.animeOfflineManager != null) "收藏 · 离线媒体" else "收藏 · 离线音乐",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (offlineNotice != null) {
            Text(
                offlineNotice.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("offline_recovery_notice"),
            )
        }
        if (container.animeOfflineManager != null && animeItems.isNotEmpty()) {
            Text("离线番剧（直连单文件）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            for (animeItem in animeItems) {
                Card(Modifier.fillMaxWidth().testTag("offline_anime_item_${animeItem.id}")) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${animeItem.groupTitle} · ${animeItem.title}", fontWeight = FontWeight.Medium)
                            val st = buildString {
                                append(animeItem.state.name)
                                if (animeItem.totalBytes > 0L) {
                                    append(" · ${formatBytes(animeItem.downloadedBytes)} / ${formatBytes(animeItem.totalBytes)}")
                                }
                                if (!animeItem.errorReason.isNullOrBlank()) append(" · ${animeItem.errorReason}")
                            }
                            Text(st, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (animeItem.state == DownloadState.COMPLETED) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            when (val res = container.animeOfflineManager.resolveCompletedLocalFile(animeItem.id)) {
                                                is LocalOfflineAnimeFileResult.Ready -> {
                                                    offlineNotice = null
                                                    container.animeController.playLocalFile(
                                                        title = animeItem.groupTitle,
                                                        episodeLabel = animeItem.title,
                                                        filePath = res.filePath,
                                                    )
                                                }
                                                is LocalOfflineAnimeFileResult.MissingOrCorrupted -> {
                                                    offlineNotice = res.reason
                                                }
                                                null -> Unit
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("offline_anime_play_${animeItem.id}"),
                                ) { Text("离线播放") }
                            }
                            if (animeItem.state == DownloadState.PAUSED || animeItem.state == DownloadState.FAILED) {
                                OutlinedButton(
                                    onClick = { scope.launch { container.animeOfflineManager.resume(animeItem.id) } },
                                ) { Text(if (animeItem.state == DownloadState.FAILED) "重试" else "继续") }
                            }
                            TextButton(
                                onClick = { scope.launch { container.animeOfflineManager.remove(animeItem.id) } },
                            ) { Text("删除") }
                        }
                    }
                }
            }
            HorizontalDivider()
        }
        if (items.isEmpty()) {
            Text(
                "暂无离线音乐任务，可在音乐页点击单曲下载按钮入队。",
                modifier = Modifier.testTag("offline_music_empty"),
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().testTag("offline_music_list"),
            ) {
                itemsIndexed(items, key = { _, item -> item.id }) { idx, item ->
                    Card(Modifier.fillMaxWidth().testTag("offline_item_${item.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.title, fontWeight = FontWeight.Medium)
                                val statusText = buildString {
                                    append(item.state.name)
                                    if (item.totalBytes > 0L) {
                                        append(" · ${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}")
                                    }
                                    if (!item.errorReason.isNullOrBlank()) {
                                        append(" · ${item.errorReason}")
                                    }
                                }
                                Text(statusText, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (item.state == DownloadState.COMPLETED) {
                                    Button(
                                        onClick = {
                                            val payload = runCatching {
                                                json.decodeFromString<MusicOfflinePayload>(item.localRef)
                                            }.getOrNull()
                                            if (payload != null) {
                                                val targetIdx = playableTracks.indexOfFirst { it.key == payload.track.key }
                                                    .takeIf { it >= 0 } ?: 0
                                                val q = playableTracks.ifEmpty { listOf(payload.track) }
                                                container.musicController.playFromQueue(q, targetIdx)
                                            }
                                        },
                                        modifier = Modifier.testTag("offline_play_${item.id}"),
                                    ) { Text("离线播放") }
                                }
                                if (item.state == DownloadState.DOWNLOADING || item.state == DownloadState.QUEUED || item.state == DownloadState.RESOLVING) {
                                    OutlinedButton(
                                        onClick = { scope.launch { container.musicOfflineManager.pause(item.id) } },
                                        modifier = Modifier.testTag("offline_pause_${item.id}"),
                                    ) { Text("暂停") }
                                }
                                if (item.state == DownloadState.PAUSED) {
                                    OutlinedButton(
                                        onClick = { scope.launch { container.musicOfflineManager.resume(item.id) } },
                                        modifier = Modifier.testTag("offline_resume_${item.id}"),
                                    ) { Text("继续") }
                                }
                                if (item.state == DownloadState.FAILED) {
                                    OutlinedButton(
                                        onClick = { scope.launch { container.musicOfflineManager.retry(item.id) } },
                                        modifier = Modifier.testTag("offline_retry_${item.id}"),
                                    ) { Text("重试") }
                                }
                                TextButton(
                                    onClick = { scope.launch { container.musicOfflineManager.remove(item.id) } },
                                    modifier = Modifier.testTag("offline_delete_${item.id}"),
                                ) { Text("删除") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDesktopTab(
    container: DesktopAppContainer,
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val settings by container.settingsStore.settingsFlow.collectAsState()
    val registrations = remember(container) { container.storageManager.registrations() }

    var usageByDomain by remember { mutableStateOf<Map<DomainId, DomainStorageUsage>>(emptyMap()) }
    var storageMessage by remember { mutableStateOf<String?>(null) }

    var apiUrlInput by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    var apiMessage by remember { mutableStateOf<String?>(null) }

    fun refreshUsage() {
        scope.launch {
            val map = linkedMapOf<DomainId, DomainStorageUsage>()
            for (reg in registrations) {
                map[reg.domainId] = container.storageManager.inspectUsage(reg.domainId)
            }
            usageByDomain = map
        }
    }

    LaunchedEffect(registrations) {
        refreshUsage()
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        }

        // Backend API URL config with validation and atomic hot reload
        item {
            Card(Modifier.fillMaxWidth().testTag("settings_api_card")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("后端 API 地址", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = apiUrlInput,
                        onValueChange = { apiUrlInput = it },
                        label = { Text("API Base URL（默认 http://127.0.0.1:8080/）") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_api_input")
                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                    )
                    Button(
                        onClick = {
                            container.reloadContainer(apiUrlInput)
                                .onSuccess { normalized ->
                                    apiUrlInput = normalized
                                    apiMessage = "已保存并热重载 API 地址：$normalized"
                                }
                                .onFailure { err ->
                                    apiMessage = err.message ?: "API 地址格式无效"
                                }
                        },
                        modifier = Modifier.testTag("settings_api_save_button"),
                    ) { Text("保存并热重载") }
                    if (apiMessage != null) {
                        Text(
                            apiMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("settings_api_feedback"),
                        )
                    }
                }
            }
        }

        item { HorizontalDivider() }

        item {
            Text("对称分域存储概况", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (storageMessage != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    storageMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings_storage_feedback"),
                )
            }
        }

        // Business-agnostic loop over StorageDomainRegistration
        itemsIndexed(registrations, key = { _, reg -> reg.domainId.value }) { _, reg ->
            val usage = usageByDomain[reg.domainId] ?: DomainStorageUsage(reg.domainId)
            val hasOffline = container.storageManager.hasOfflineEngine(reg.domainId)
            Card(Modifier.fillMaxWidth().testTag("settings_storage_card_${reg.domainId.value}")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(reg.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    Text("离线存储（受保护）：${formatBytes(usage.offlineBytes)}（${usage.offlineItemCount} 项）")
                    Text("在线流缓存：${formatBytes(usage.streamCacheBytes)}")
                    Text("封面与目录缓存：${formatBytes(usage.metaCoverBytes)}")
                    if (!hasOffline) {
                        Text(
                            text = "当前域未启用离线下载引擎（仅保留在线播放与临时缓存管理）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_storage_no_offline_${reg.domainId.value}"),
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = container.storageManager.clearAllTemporaryCaches(reg.domainId)
                                storageMessage = when (res) {
                                    is ClearCacheResult.Cleared ->
                                        "已清理 ${reg.displayName} 临时缓存：释放 ${formatBytes(res.freedBytes)}"
                                    is ClearCacheResult.PartialFailure ->
                                        "部分清理 ${reg.displayName} 临时缓存：释放 ${formatBytes(res.freedBytes)}，剩余 ${formatBytes(res.remainingBytes)}（${res.reason}）"
                                }
                                refreshUsage()
                            }
                        },
                        modifier = Modifier.testTag("settings_clear_cache_${reg.domainId.value}"),
                    ) { Text("清理临时缓存") }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    return "%.1f MB".format(mb)
}
