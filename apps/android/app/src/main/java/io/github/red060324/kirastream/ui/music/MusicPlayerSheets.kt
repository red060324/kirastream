package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPreset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualityPickerSheet(
    currentQuality: AudioQuality,
    onSelect: (AudioQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("选择音质", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(10.dp))
            AudioQuality.entries.forEach { quality ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(quality) }
                        .padding(vertical = 12.dp)
                        .testTag("quality_option_${quality.code}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(quality.label, style = MaterialTheme.typography.bodyLarge)
                    if (quality == currentQuality) {
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerSheet(
    activePreset: SleepTimerPreset,
    onSelect: (SleepTimerPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("定时关闭", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(10.dp))
            SleepTimerPreset.entries.forEach { preset ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(preset) }
                        .padding(vertical = 12.dp)
                        .testTag("sleep_timer_${preset.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(preset.label, style = MaterialTheme.typography.bodyLarge)
                    if (preset == activePreset) {
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    playlists: List<Playlist>,
    onAddToExisting: (String) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val writablePlaylists = remember(playlists) { PlaylistPolicy.filterWritableForAddDialog(playlists) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("加入歌单", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showCreateDialog = true }
                    .padding(vertical = 12.dp)
                    .testTag("add_playlist_create_inline"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "新建歌单并加入",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (writablePlaylists.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                    items(writablePlaylists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onAddToExisting(pl.id) }
                                .padding(vertical = 10.dp)
                                .testTag("add_playlist_item_${pl.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MusicCoverImage(
                                url = pl.coverUrl,
                                contentDescription = pl.name,
                                shape = RoundedCornerShape(8.dp),
                                iconSize = 18.dp,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(pl.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("新建歌单") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text("输入歌单名称") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_playlist_name_input"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.trim().isNotEmpty(),
                    onClick = {
                        val name = newName.trim()
                        showCreateDialog = false
                        onCreateAndAdd(name)
                    },
                ) { Text("创建并加入") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("取消") }
            },
        )
    }
}

internal fun resolveInitialSwitchPlatform(
    originPlatform: MusicPlatform?,
    fallbackPlatform: MusicPlatform?,
    supportedPlatforms: Set<MusicPlatform>,
    hasPlaybackError: Boolean,
): MusicPlatform {
    if (fallbackPlatform != null && fallbackPlatform in supportedPlatforms) {
        return fallbackPlatform
    }
    if (hasPlaybackError || originPlatform == null || originPlatform !in supportedPlatforms) {
        val otherSupported = MusicPlatform.entries.firstOrNull { it != originPlatform && it in supportedPlatforms }
        if (otherSupported != null) return otherSupported
    }
    return originPlatform ?: MusicPlatform.WY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualSourceSwitchSheet(
    currentTrack: AudioTrack,
    installedScripts: List<LxScriptRecord>,
    catalogService: MusicCatalogService,
    onPickScript: (String) -> Unit,
    onPickCandidate: (AudioTrack) -> Unit,
    onDismiss: () -> Unit,
    activeScriptId: String? = null,
    manualOverrideScriptId: String? = null,
    fallbackPlaybackTrack: AudioTrack? = null,
    hasPlaybackError: Boolean = false,
) {
    val compatibleScripts = remember(installedScripts, currentTrack.key.sourceCode) {
        installedScripts.filter { it.supportsPlatform(currentTrack.key.sourceCode) }
    }
    val supportedPlatforms = remember(installedScripts) {
        MusicPlatform.entries.filterTo(linkedSetOf()) { platform ->
            installedScripts.any { it.supportsPlatform(platform.code) }
        }
    }
    val initialPlatform = remember(
        currentTrack.key,
        fallbackPlaybackTrack?.key,
        supportedPlatforms,
        hasPlaybackError,
    ) {
        resolveInitialSwitchPlatform(
            originPlatform = currentTrack.platform,
            fallbackPlatform = fallbackPlaybackTrack?.platform,
            supportedPlatforms = supportedPlatforms,
            hasPlaybackError = hasPlaybackError,
        )
    }

    var selectedPlatform by remember(currentTrack.key) { mutableStateOf(initialPlatform) }
    val platformCache = remember(currentTrack.key) { mutableStateMapOf<MusicPlatform, List<AudioTrack>>() }
    val platformErrors = remember(currentTrack.key) { mutableStateMapOf<MusicPlatform, String>() }
    var loadingPlatform by remember(currentTrack.key) { mutableStateOf<MusicPlatform?>(null) }
    var retryNonce by remember(currentTrack.key) { mutableIntStateOf(0) }

    val searchQuery = remember(currentTrack.key, currentTrack.title, currentTrack.artist) {
        listOf(currentTrack.title, currentTrack.artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    LaunchedEffect(currentTrack.key, selectedPlatform, retryNonce) {
        val target = selectedPlatform
        if (target in platformCache) {
            loadingPlatform = null
            return@LaunchedEffect
        }
        platformErrors.remove(target)
        loadingPlatform = target
        try {
            val result = catalogService.searchPlatformPage(
                platform = target,
                query = searchQuery,
                page = 1,
                limit = 10,
            )
            if (result.error != null) {
                platformErrors[target] = result.error!!.userMessage
            } else {
                platformCache[target] = result.tracks.distinctBy { it.key.serialized }
            }
        } finally {
            if (loadingPlatform == target) {
                loadingPlatform = null
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("手动换源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(10.dp))

            if (compatibleScripts.isNotEmpty()) {
                Text(
                    text = "同平台切换脚本（仅当前曲）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                compatibleScripts.forEach { script ->
                    val statusLabel = when {
                        script.id == manualOverrideScriptId -> "手动锁定"
                        fallbackPlaybackTrack == null && script.id == activeScriptId -> "当前生效"
                        script.isActive -> "当前默认"
                        else -> null
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickScript(script.id) }
                            .padding(vertical = 8.dp)
                            .testTag("switch_script_${script.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(script.metadata.name, style = MaterialTheme.typography.bodyMedium)
                        if (statusLabel != null) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            Text(
                text = "按平台挑选版本",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("switch_platform_tabs"),
            ) {
                items(MusicPlatform.entries, key = { it.code }) { platform ->
                    val hasScript = platform in supportedPlatforms
                    val label = if (hasScript) platform.displayName else "${platform.displayName}·无源"
                    FilterChip(
                        selected = selectedPlatform == platform,
                        onClick = { selectedPlatform = platform },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        },
                        modifier = Modifier.testTag("switch_platform_tab_${platform.code}"),
                    )
                }
            }

            if (selectedPlatform !in supportedPlatforms) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "本机暂未安装支持${selectedPlatform.displayName}的音源脚本",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("switch_platform_unsupported_hint"),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            val activeError = platformErrors[selectedPlatform]
            val activeCandidates = platformCache[selectedPlatform]
            val isLoading = loadingPlatform == selectedPlatform && activeCandidates == null

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                }
                activeError != null -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp)
                            .testTag("switch_platform_error_${selectedPlatform.code}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "检索失败：$activeError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { retryNonce++ },
                            modifier = Modifier.testTag("switch_platform_retry_${selectedPlatform.code}"),
                        ) {
                            Text("重试")
                        }
                    }
                }
                activeCandidates.isNullOrEmpty() -> {
                    Text(
                        text = "未找到${selectedPlatform.displayName}候选",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 14.dp),
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                        items(activeCandidates, key = { it.key.serialized }) { track ->
                            val isCurrentOrigin = track.key == currentTrack.key
                            val subtitle = buildString {
                                append(track.artist.ifBlank { "未知歌手" })
                                if (track.album.isNotBlank()) {
                                    append(" · ")
                                    append(track.album)
                                }
                            }
                            val durationLabel = if (track.durationMs > 0L) {
                                formatTrackDuration(track.durationMs)
                            } else {
                                "--:--"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (isCurrentOrigin) 0.45f else 1f)
                                    .clickable(enabled = !isCurrentOrigin) { onPickCandidate(track) }
                                    .padding(vertical = 8.dp)
                                    .testTag("switch_candidate_${track.key.serialized}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MusicCoverImage(
                                    url = track.coverUrl,
                                    contentDescription = track.title,
                                    shape = RoundedCornerShape(8.dp),
                                    iconSize = 16.dp,
                                    modifier = Modifier.size(40.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = durationLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (isCurrentOrigin) {
                                        Text(
                                            text = "当前曲目",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackQueueSheet(
    queue: List<AudioTrack>,
    currentIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("待播队列 (${queue.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                itemsIndexed(queue, key = { idx, t -> "${t.key.serialized}_$idx" }) { idx, track ->
                    val isCurrent = idx == currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectIndex(idx) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist.ifBlank { track.album },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onRemoveIndex(idx) }) {
                            Icon(Icons.Rounded.Close, contentDescription = "移出队列", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
