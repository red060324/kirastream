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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSourceSearchResult
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicSearchScreen(
    catalogService: MusicCatalogService,
    scriptStore: LxScriptStore,
    playlistStore: MusicPlaylistStore,
    offlineManager: MusicOfflineManager,
    controller: MusicPlaybackController,
    prefillQuery: String? = null,
    onConsumePrefillQuery: () -> Unit = {},
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    resolutionPipeline: AudioResolutionPipeline? = null,
    oneClickUseCase: OneClickRecommendedSourceUseCase? = null,
) {
    val activeScript by scriptStore.observeActiveScript().collectAsStateWithLifecycle(initialValue = null)
    val installedScripts by scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList())
    val favoriteKeys by playlistStore.observeFavoriteTrackKeys().collectAsStateWithLifecycle(initialValue = emptySet())
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    val searchSources = remember(catalogService) { catalogService.availableSearchSources() }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedSourceCode by rememberSaveable {
        mutableStateOf(searchSources.firstOrNull()?.sourceCode ?: MusicPlatform.WY.code)
    }
    val selectedSource = searchSources.firstOrNull { it.sourceCode == selectedSourceCode } ?: searchSources.firstOrNull()
    var isSearching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var resultsBySource by remember { mutableStateOf<Map<String, MusicSourceSearchResult>>(emptyMap()) }
    var playHint by remember { mutableStateOf<String?>(null) }
    var emptySourceDismissed by rememberSaveable { mutableStateOf(false) }
    var isEnablingRecommended by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(installedScripts.size) {
        if (installedScripts.isNotEmpty() && playHint == "尚未配置音源脚本") {
            playHint = null
        }
    }

    fun triggerSearch(keyword: String) {
        val clean = keyword.trim()
        if (clean.isEmpty()) return
        searchJob?.cancel()
        isSearching = true
        playHint = null
        searchJob = scope.launch {
            try {
                val all = catalogService.searchAllSources(clean, limitPerSource = 20)
                resultsBySource = all.associateBy { it.sourceCode }
            } finally {
                if (isActive) {
                    isSearching = false
                }
            }
        }
    }

    LaunchedEffect(prefillQuery) {
        val pre = prefillQuery?.trim()
        if (!pre.isNullOrEmpty()) {
            query = pre
            onConsumePrefillQuery()
            triggerSearch(pre)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("音乐搜索") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("music_search_screen"),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("歌名、歌手或专辑") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "清空")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("music_search_input"),
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                items(searchSources, key = { it.sourceCode }) { source ->
                    FilterChip(
                        selected = selectedSource?.sourceCode == source.sourceCode,
                        onClick = {
                            if (selectedSourceCode != source.sourceCode) {
                                selectedSourceCode = source.sourceCode
                                playHint = null
                            }
                        },
                        label = { Text(source.displayName) },
                        modifier = Modifier.testTag("music_search_platform_${source.sourceCode}"),
                    )
                }
            }

            val isLxSourceSelected =
                (selectedSource?.providerId ?: SourceProviderId.LX_SCRIPT) == SourceProviderId.LX_SCRIPT
            if (installedScripts.isEmpty() && isLxSourceSelected && !emptySourceDismissed) {
                EmptySourceQuickEnableBar(
                    tagPrefix = "music_search",
                    isEnabling = isEnablingRecommended,
                    errorMessage = enableError,
                    onOneClickEnable = {
                        val useCase = oneClickUseCase
                        if (useCase == null) {
                            onOpenSources()
                            return@EmptySourceQuickEnableBar
                        }
                        scope.launch {
                            isEnablingRecommended = true
                            enableError = null
                            try {
                                val outcome = useCase.execute()
                                if (outcome.installedCount > 0) {
                                    playHint = null
                                } else if (outcome.hasFailures) {
                                    enableError = outcome.failures.first().second
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (err: Throwable) {
                                enableError = MusicHttpGuard.redactSecrets(err.message).ifBlank { "一键启用失败，请重试或前往音源配置" }
                            } finally {
                                isEnablingRecommended = false
                            }
                        }
                    },
                    onOpenSources = onOpenSources,
                    onDismiss = { emptySourceDismissed = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            playHint?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("music_search_source_hint"),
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
                        TextButton(onClick = onOpenSources) { Text("配音源") }
                    }
                }
            }

            val currentResult = selectedSource?.let { resultsBySource[it.sourceCode] }
            val currentSourceDisplayName = selectedSource?.displayName ?: MusicPlatform.WY.displayName
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isSearching -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    currentResult == null -> {
                        Text(
                            text = "输入关键词搜索曲库",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    currentResult.error != null -> {
                        val err = currentResult.error!!
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "${currentSourceDisplayName}搜索失败",
                            subtitle = err.userMessage,
                            actionLabel = "重试",
                            onAction = { triggerSearch(query) },
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    currentResult.tracks.isEmpty() -> {
                        Text(
                            text = "未找到相关曲目",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    else -> {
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
                            items(currentResult.tracks, key = { it.key.serialized }) { track ->
                                MusicTrackListItem(
                                    track = track,
                                    isFavorite = track.key.serialized in favoriteKeys,
                                    onPlay = {
                                        scope.launch {
                                            val sourceDisplay = selectedSource?.displayName
                                                ?: track.platform?.displayName
                                                ?: track.key.sourceCode
                                            val canPlay = when {
                                                resolutionPipeline != null -> {
                                                    val allowed = resolutionPipeline.canPlayTrack(track)
                                                    if (!allowed) {
                                                        playHint = when {
                                                            track.key.providerId != SourceProviderId.LX_SCRIPT -> "当前音源不可用"
                                                            installedScripts.isEmpty() -> "尚未配置音源脚本"
                                                            else -> "当前可用音源不支持$sourceDisplay"
                                                        }
                                                    }
                                                    allowed
                                                }
                                                track.key.providerId != SourceProviderId.LX_SCRIPT -> {
                                                    playHint = "当前音源不可用"
                                                    false
                                                }
                                                installedScripts.isEmpty() -> {
                                                    playHint = "尚未配置音源脚本"
                                                    false
                                                }
                                                else -> {
                                                    val script = activeScript
                                                    when {
                                                        script == null -> {
                                                            playHint = "尚未配置音源脚本"
                                                            false
                                                        }
                                                        !script.supportsPlatform(track.key.sourceCode) -> {
                                                            playHint = "当前脚本不支持$sourceDisplay"
                                                            false
                                                        }
                                                        else -> true
                                                    }
                                                }
                                            }
                                            if (canPlay) {
                                                playHint = null
                                                controller.playSingleInsert(track)
                                            }
                                        }
                                    },
                                    onToggleFavorite = {
                                        scope.launch { playlistStore.toggleFavorite(track) }
                                    },
                                    onDownload = {
                                        scope.launch {
                                            offlineManager.enqueueTrack(track, controller.state.value.activeQuality)
                                        }
                                    },
                                    onPlayNext = {
                                        controller.playNext(track)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MusicTrackListItem(
    track: AudioTrack,
    isFavorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDownload: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    trailingExtra: (@Composable () -> Unit)? = null,
    rowTestTag: String? = null,
) {
    var showOverflowMenu by remember { mutableStateOf(false) }
    val tagKey = "${track.key.sourceCode}_${track.key.trackId}"
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .testTag(rowTestTag ?: "music_track_$tagKey"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MusicCoverImage(
                url = track.coverUrl,
                contentDescription = track.title,
                shape = RoundedCornerShape(8.dp),
                iconSize = 18.dp,
                modifier = Modifier.size(44.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.displaySubtitle.ifBlank { track.platform?.displayName.orEmpty() },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "红心",
                    tint = if (isFavorite) Color(0xFFFF5E7E) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDownload, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "下载",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (onPlayNext != null && onRemoveFromPlaylist != null) {
                Box {
                    IconButton(
                        onClick = { showOverflowMenu = true },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("music_track_more_$tagKey"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "更多操作",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("下一首播放") },
                            leadingIcon = {
                                Icon(Icons.Rounded.QueuePlayNext, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showOverflowMenu = false
                                onPlayNext()
                            },
                            modifier = Modifier.testTag("music_track_play_next_$tagKey"),
                        )
                        DropdownMenuItem(
                            text = { Text("移出歌单") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showOverflowMenu = false
                                onRemoveFromPlaylist()
                            },
                            modifier = Modifier.testTag("music_track_remove_$tagKey"),
                        )
                    }
                }
            } else {
                if (onPlayNext != null) {
                    IconButton(
                        onClick = onPlayNext,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("music_track_play_next_$tagKey"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QueuePlayNext,
                            contentDescription = "下一首播放",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (onRemoveFromPlaylist != null) {
                    IconButton(
                        onClick = onRemoveFromPlaylist,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("music_track_remove_$tagKey"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "移出歌单",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            trailingExtra?.invoke()
        }
    }
}
