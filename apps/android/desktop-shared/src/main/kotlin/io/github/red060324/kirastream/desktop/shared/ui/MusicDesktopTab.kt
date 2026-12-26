package io.github.red060324.kirastream.desktop.shared.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicPlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicPlatform
import kotlinx.coroutines.launch

private enum class MusicSubMode(val label: String) {
    DISCOVER("发现歌单"),
    CHARTS("榜单"),
    SEARCH("搜索"),
}

@Composable
fun MusicDesktopTab(
    container: DesktopAppContainer,
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val scripts by container.database.lxScriptStore.observeScripts().collectAsState(initial = emptyList())

    var selectedPlatform by remember { mutableStateOf(MusicPlatform.WY) }
    var subMode by remember { mutableStateOf(MusicSubMode.DISCOVER) }
    var searchQuery by remember { mutableStateOf("") }

    // Per-platform isolated state so a failure on one platform never breaks the other four
    var discoverByPlatform by remember { mutableStateOf<Map<MusicPlatform, List<MusicDiscoverPlaylist>>>(emptyMap()) }
    var chartsByPlatform by remember { mutableStateOf<Map<MusicPlatform, List<MusicChartSummary>>>(emptyMap()) }
    var tracksByPlatform by remember { mutableStateOf<Map<MusicPlatform, List<AudioTrack>>>(emptyMap()) }
    var errorByPlatform by remember { mutableStateOf<Map<MusicPlatform, String?>>(emptyMap()) }
    var loadingPlatform by remember { mutableStateOf<MusicPlatform?>(null) }

    var scriptInput by remember { mutableStateOf("") }
    var scriptFeedback by remember { mutableStateOf<String?>(null) }
    var downloadFeedback by remember { mutableStateOf<String?>(null) }

    fun loadCurrentPlatform() {
        val platform = selectedPlatform
        scope.launch {
            loadingPlatform = platform
            errorByPlatform = errorByPlatform + (platform to null)
            runCatching {
                when (subMode) {
                    MusicSubMode.DISCOVER -> {
                        val playlists = container.musicCatalogService.fetchDiscoverPlaylists(platform)
                        discoverByPlatform = discoverByPlatform + (platform to playlists)
                    }
                    MusicSubMode.CHARTS -> {
                        val charts = container.musicCatalogService.fetchCharts(platform)
                        chartsByPlatform = chartsByPlatform + (platform to charts)
                        val firstChart = charts.firstOrNull()
                        if (firstChart != null) {
                            val tracks = container.musicCatalogService.fetchChartTracks(platform, firstChart.id)
                            tracksByPlatform = tracksByPlatform + (platform to tracks)
                        }
                    }
                    MusicSubMode.SEARCH -> {
                        val clean = searchQuery.trim()
                        if (clean.isNotEmpty()) {
                            val results = container.musicCatalogService.searchAcrossPlatforms(
                                query = clean,
                                targetPlatforms = listOf(platform),
                            )
                            val r = results.firstOrNull()
                            if (r?.error != null) {
                                error(r.error!!.userMessage)
                            }
                            tracksByPlatform = tracksByPlatform + (platform to r?.tracks.orEmpty())
                        }
                    }
                }
            }.onFailure { err ->
                errorByPlatform = errorByPlatform + (platform to container.localMediaProxy.redactForLog(err.message ?: "请求失败"))
            }
            if (loadingPlatform == platform) loadingPlatform = null
        }
    }

    LaunchedEffect(selectedPlatform, subMode) {
        if (subMode != MusicSubMode.SEARCH) {
            loadCurrentPlatform()
        }
    }

    Row(modifier = modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        // Left column: 5-platform catalog discovery / charts / search
        Column(modifier = Modifier.weight(1.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("音乐", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            // 5-platform selector
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MusicPlatform.entries.forEach { platform ->
                    val selected = selectedPlatform == platform
                    OutlinedButton(
                        onClick = { selectedPlatform = platform },
                        modifier = Modifier.testTag("music_platform_${platform.code}"),
                    ) {
                        Text(
                            text = platform.displayName,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }

            // Sub-mode tabs (Discover / Charts / Search)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MusicSubMode.entries.forEach { mode ->
                    TextButton(
                        onClick = { subMode = mode },
                        modifier = Modifier.testTag("music_mode_${mode.name.lowercase()}"),
                    ) {
                        Text(
                            text = mode.label,
                            fontWeight = if (subMode == mode) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }

            if (subMode == MusicSubMode.SEARCH) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("搜索歌曲、歌手或专辑") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("music_search_input")
                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                    )
                    Button(
                        onClick = { loadCurrentPlatform() },
                        modifier = Modifier.testTag("music_search_button"),
                    ) { Text("搜索") }
                }
            }

            if (downloadFeedback != null) {
                Text(
                    downloadFeedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("music_download_feedback"),
                )
            }

            val currentError = errorByPlatform[selectedPlatform]
            if (loadingPlatform == selectedPlatform) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag("music_loading"))
                }
            } else if (currentError != null) {
                Card(Modifier.fillMaxWidth().testTag("music_error_${selectedPlatform.code}")) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${selectedPlatform.displayName} 加载失败：$currentError", color = MaterialTheme.colorScheme.error)
                        OutlinedButton(
                            onClick = { loadCurrentPlatform() },
                            modifier = Modifier.testTag("music_retry_${selectedPlatform.code}"),
                        ) { Text("重试") }
                    }
                }
            } else {
                when (subMode) {
                    MusicSubMode.DISCOVER -> {
                        val playlists = discoverByPlatform[selectedPlatform].orEmpty()
                        if (playlists.isEmpty()) {
                            Text("暂无发现歌单", modifier = Modifier.testTag("music_empty_state"))
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                                itemsIndexed(playlists, key = { _, p -> "${p.sourceCode}:${p.id}" }) { _, pl ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                scope.launch {
                                                    loadingPlatform = selectedPlatform
                                                    runCatching {
                                                        val detail = container.musicCatalogService.fetchExternalPlaylist(
                                                            selectedPlatform,
                                                            pl.id,
                                                        )
                                                        tracksByPlatform = tracksByPlatform + (selectedPlatform to detail.tracks)
                                                        subMode = MusicSubMode.CHARTS
                                                    }.onFailure { err ->
                                                        errorByPlatform = errorByPlatform + (selectedPlatform to (err.message ?: "歌单读取失败"))
                                                    }
                                                    loadingPlatform = null
                                                }
                                            },
                                    ) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(pl.name, fontWeight = FontWeight.Medium)
                                            if (pl.author.isNotBlank()) {
                                                Text(pl.author, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    MusicSubMode.CHARTS, MusicSubMode.SEARCH -> {
                        val tracks = tracksByPlatform[selectedPlatform].orEmpty()
                        if (tracks.isEmpty()) {
                            Text("暂无曲目列表", modifier = Modifier.testTag("music_empty_state"))
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f).testTag("music_track_list"),
                            ) {
                                itemsIndexed(tracks, key = { idx, t -> "${t.key.serialized}:$idx" }) { idx, track ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("music_track_row_${track.key.trackId}")
                                            .clickable {
                                                container.musicController.playFromQueue(tracks, idx)
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(track.title, fontWeight = FontWeight.Medium)
                                                Text(track.displaySubtitle, style = MaterialTheme.typography.bodySmall)
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                TextButton(
                                                    onClick = { container.musicController.playFromQueue(tracks, idx) },
                                                    modifier = Modifier.testTag("music_track_play_${track.key.trackId}"),
                                                ) { Text("播放") }
                                                OutlinedButton(
                                                    onClick = {
                                                        scope.launch {
                                                            val added = container.musicOfflineManager.enqueueTrack(
                                                                track = track,
                                                                quality = container.musicPreferences.getPreferredQuality(),
                                                            )
                                                            downloadFeedback = if (added) "已加入离线下载：${track.title}" else "该曲目已在离线列表"
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("music_track_download_${track.key.trackId}"),
                                                ) { Text("下载") }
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

        // Right column: Minimal local single-script import / activate / remove (NO repo browser or probe panel)
        Column(
            modifier = Modifier.weight(0.9f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(Modifier.fillMaxWidth().testTag("music_script_panel")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("本地音源脚本（最小入口）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = scriptInput,
                        onValueChange = { scriptInput = it },
                        label = { Text("粘贴本地音源脚本内容") },
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("music_script_input")
                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                    )
                    Button(
                        onClick = {
                            val raw = scriptInput.trim()
                            scope.launch {
                                runCatching {
                                    require(raw.isNotEmpty()) { "脚本内容不能为空" }
                                    val validated = container.jsSandbox.validateScript(raw)
                                    val record = LxScriptRecord(
                                        id = "lx_${randomUuid()}",
                                        metadata = validated.metadata,
                                        rawScript = raw,
                                        supportedSources = validated.supportedSources,
                                        isActive = true,
                                        updatedAtEpochMs = currentTimeMillis(),
                                    )
                                    container.database.lxScriptStore.saveScript(record, activate = true)
                                    container.musicPreferences.setActiveScriptId(record.id)
                                    record
                                }.onSuccess { saved ->
                                    scriptInput = ""
                                    scriptFeedback = "已导入并激活：${saved.metadata.name}"
                                }.onFailure { err ->
                                    scriptFeedback = "脚本无效：${container.localMediaProxy.redactForLog(err.message ?: "解析失败")}"
                                }
                            }
                        },
                        modifier = Modifier.testTag("music_script_import_button"),
                    ) { Text("导入并激活") }

                    if (scriptFeedback != null) {
                        Text(
                            scriptFeedback.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("music_script_feedback"),
                        )
                    }

                    HorizontalDivider()

                    if (scripts.isEmpty()) {
                        Text(
                            "尚未配置本地音源脚本，请先粘贴导入后再播放在线歌曲。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("music_script_empty"),
                        )
                    } else {
                        for (script in scripts) {
                            Row(
                                modifier = Modifier.fillMaxWidth().testTag("music_script_row_${script.id}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${script.metadata.name}${if (script.isActive) " [已激活]" else ""}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (!script.isActive) {
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    container.database.lxScriptStore.setActiveScript(script.id)
                                                    container.musicPreferences.setActiveScriptId(script.id)
                                                    scriptFeedback = "已激活：${script.metadata.name}"
                                                }
                                            },
                                            modifier = Modifier.testTag("music_script_activate_${script.id}"),
                                        ) { Text("激活") }
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                container.jsSandbox.evictScript(script.id)
                                                container.database.lxScriptStore.deleteScript(script.id)
                                                if (script.isActive) container.musicPreferences.setActiveScriptId(null)
                                                scriptFeedback = "已移除：${script.metadata.name}"
                                            }
                                        },
                                        modifier = Modifier.testTag("music_script_remove_${script.id}"),
                                    ) { Text("移除") }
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
fun MusicMiniControlBar(
    controller: DesktopMusicPlaybackController,
    onDownloadCurrent: (AudioTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.uiState.collectAsState()
    val track = state.currentTrack

    Surface(
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth().testTag("music_mini_control_bar"),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = track?.title ?: "未在播放音乐",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("mini_bar_title"),
                    )
                    val subtitle = when {
                        state.isResolving -> "正在解析音源..."
                        state.errorMessage != null -> state.errorMessage.orEmpty()
                        state.statusNotice != null -> state.statusNotice.orEmpty()
                        track != null -> track.displaySubtitle
                        else -> "在音乐或收藏页点击曲目即可开始播放"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.errorMessage != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("mini_bar_subtitle"),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { controller.previous() },
                        enabled = state.hasPrevious,
                        modifier = Modifier.testTag("mini_bar_prev"),
                    ) { Text("上一首") }

                    Button(
                        onClick = { controller.togglePlayPause() },
                        enabled = track != null,
                        modifier = Modifier.testTag("mini_bar_toggle"),
                    ) {
                        Text(if (state.player.state == DesktopPlaybackState.PLAYING) "暂停" else "播放")
                    }

                    OutlinedButton(
                        onClick = { controller.next() },
                        enabled = state.hasNext,
                        modifier = Modifier.testTag("mini_bar_next"),
                    ) { Text("下一首") }

                    OutlinedButton(
                        onClick = { if (track != null) onDownloadCurrent(track) },
                        enabled = track != null,
                        modifier = Modifier.testTag("mini_bar_download"),
                    ) { Text("下载") }

                    if (track != null && state.player.state != DesktopPlaybackState.PLAYING) {
                        TextButton(
                            onClick = { controller.clearSession() },
                            modifier = Modifier.testTag("mini_bar_close"),
                        ) { Text("×") }
                    }

                    Spacer(Modifier.width(8.dp))
                    Text("音量", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = state.player.volume,
                        onValueChange = { controller.setVolume(it) },
                        modifier = Modifier.width(100.dp).testTag("mini_bar_volume"),
                    )
                }
            }

            val dur = state.player.durationMs.coerceAtLeast(1L)
            val progress = (state.player.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            Slider(
                value = progress,
                enabled = track != null,
                onValueChange = { frac -> controller.seekTo((frac * dur).toLong()) },
                modifier = Modifier.fillMaxWidth().testTag("mini_bar_seek"),
            )
        }
    }
}
