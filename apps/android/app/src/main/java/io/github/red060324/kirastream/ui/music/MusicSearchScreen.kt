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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import kotlinx.coroutines.CancellationException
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
    viewModel: MusicSearchViewModel? = null,
) {
    val activeScript by scriptStore.observeActiveScript().collectAsStateWithLifecycle(initialValue = null)
    val installedScripts by scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList())
    val favoriteKeys by playlistStore.observeFavoriteTrackKeys().collectAsStateWithLifecycle(initialValue = emptySet())
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    // Single source of truth: NavBackStackEntry-scoped ViewModel in production, or scope-bound holder in standalone tests.
    val stateHolder = viewModel?.stateHolder ?: remember(catalogService, scope) {
        MusicSearchStateHolder(catalogService = catalogService, scope = scope)
    }
    val uiState by stateHolder.uiState.collectAsStateWithLifecycle()

    var playHint by remember { mutableStateOf<String?>(null) }
    var emptySourceDismissed by rememberSaveable { mutableStateOf(false) }
    var isEnablingRecommended by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(installedScripts) {
        if (installedScripts.isNotEmpty()) {
            playHint = null
        }
    }

    LaunchedEffect(resolutionPipeline) {
        resolutionPipeline?.observeSourceChanges()?.collect {
            playHint = null
        }
    }

    LaunchedEffect(prefillQuery) {
        val pre = prefillQuery?.trim()
        if (!pre.isNullOrEmpty()) {
            onConsumePrefillQuery()
            playHint = null
            stateHolder.submitSearch(pre)
        }
    }

    val selectedPlatform = uiState.selectedPlatform
    val currentPlatformState = uiState.platforms[selectedPlatform]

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
                value = uiState.inputQuery,
                onValueChange = { stateHolder.onInputQueryChange(it) },
                singleLine = true,
                placeholder = { Text("歌名、歌手或专辑") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (uiState.inputQuery.isNotEmpty()) {
                        IconButton(onClick = { stateHolder.onInputQueryChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "清空")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        playHint = null
                        stateHolder.submitSearch()
                    },
                ),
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
                items(MusicPlatform.entries, key = { it.code }) { platform ->
                    FilterChip(
                        selected = selectedPlatform == platform,
                        onClick = { stateHolder.selectPlatform(platform) },
                        label = { Text(platform.displayName) },
                        modifier = Modifier.testTag("music_search_platform_${platform.code}"),
                    )
                }
            }

            if (installedScripts.isEmpty() && !emptySourceDismissed) {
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

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    uiState.isInitialSearching -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    currentPlatformState == null -> {
                        Text(
                            text = "输入关键词搜索五平台曲库",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    currentPlatformState.error != null -> {
                        val err = currentPlatformState.error
                        KiraStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = "${selectedPlatform.displayName}搜索失败",
                            subtitle = err.userMessage,
                            actionLabel = "重试",
                            onAction = {
                                playHint = null
                                stateHolder.submitSearch(uiState.committedQuery.ifBlank { uiState.inputQuery })
                            },
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    currentPlatformState.tracks.isEmpty() -> {
                        Text(
                            text = "未找到相关曲目",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    else -> {
                        key(selectedPlatform, uiState.committedQuery) {
                            val listState = rememberLazyListState(
                                initialFirstVisibleItemIndex = currentPlatformState.scrollIndex,
                                initialFirstVisibleItemScrollOffset = currentPlatformState.scrollOffset,
                            )

                            DisposableEffect(selectedPlatform, listState) {
                                onDispose {
                                    stateHolder.updateScrollPosition(
                                        platform = selectedPlatform,
                                        index = listState.firstVisibleItemIndex,
                                        offset = listState.firstVisibleItemScrollOffset,
                                    )
                                }
                            }

                            val shouldLoadMore by remember(currentPlatformState) {
                                derivedStateOf {
                                    if (!currentPlatformState.hasMore ||
                                        currentPlatformState.isLoadingMore ||
                                        currentPlatformState.loadMoreError != null ||
                                        currentPlatformState.tracks.isEmpty()
                                    ) {
                                        return@derivedStateOf false
                                    }
                                    val layout = listState.layoutInfo
                                    val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
                                    layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - 3
                                }
                            }
                            LaunchedEffect(shouldLoadMore, selectedPlatform, currentPlatformState.page) {
                                if (shouldLoadMore) {
                                    stateHolder.loadNextPage(selectedPlatform)
                                }
                            }

                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 6.dp,
                                    bottom = 16.dp + miniPlayerPadding,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("music_search_result_list"),
                            ) {
                                items(currentPlatformState.tracks, key = { it.key.serialized }) { track ->
                                    MusicTrackListItem(
                                        track = track,
                                        isFavorite = track.key.serialized in favoriteKeys,
                                        onPlay = {
                                            scope.launch {
                                                val canPlay = when {
                                                    installedScripts.isEmpty() -> {
                                                        playHint = "尚未配置音源脚本"
                                                        false
                                                    }
                                                    resolutionPipeline != null -> {
                                                        val allowed = resolutionPipeline.canPlayTrack(track)
                                                        if (!allowed) {
                                                            playHint = "当前可用音源不支持${selectedPlatform.displayName}"
                                                        }
                                                        allowed
                                                    }
                                                    else -> {
                                                        val script = activeScript
                                                        when {
                                                            script == null -> {
                                                                playHint = "尚未配置音源脚本"
                                                                false
                                                            }
                                                            !script.supportsPlatform(track.key.sourceCode) -> {
                                                                playHint = "当前脚本不支持${selectedPlatform.displayName}"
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

                                if (currentPlatformState.isLoadingMore ||
                                    currentPlatformState.loadMoreError != null ||
                                    !currentPlatformState.hasMore
                                ) {
                                    item(key = "search_footer_${selectedPlatform.code}") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            when {
                                                currentPlatformState.isLoadingMore -> {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        modifier = Modifier.testTag("music_search_loading_more"),
                                                    ) {
                                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                                        Text(
                                                            text = "正在加载更多…",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                                currentPlatformState.loadMoreError != null -> {
                                                    Text(
                                                        text = "加载更多失败 · 点击重试",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier
                                                            .clickable { stateHolder.retryLoadMore(selectedPlatform) }
                                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                                            .testTag("music_search_load_more_retry"),
                                                    )
                                                }
                                                else -> {
                                                    Text(
                                                        text = "已显示全部结果",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.testTag("music_search_end_footer"),
                                                    )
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
