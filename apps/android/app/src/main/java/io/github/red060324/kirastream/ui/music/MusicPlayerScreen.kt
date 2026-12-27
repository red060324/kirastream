package io.github.red060324.kirastream.ui.music

import android.app.Activity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.key
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.materialkolor.DynamicMaterialTheme
import com.materialkolor.PaletteStyle
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MusicPlayerScreen(
    controller: MusicPlaybackController,
    playlistStore: MusicPlaylistStore,
    scriptStore: LxScriptStore,
    offlineManager: MusicOfflineManager,
    catalogService: MusicCatalogService,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    preferences: MusicPreferences? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val favoriteKeys by playlistStore.observeFavoriteTrackKeys().collectAsStateWithLifecycle(initialValue = emptySet())
    val playlists by playlistStore.observePlaylists().collectAsStateWithLifecycle(initialValue = emptyList())
    val scripts by scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val app = context.applicationContext as? KiraStreamApp
    val effectivePreferences = preferences ?: app?.musicPreferences
    val offlineItemsFlow = remember(app) {
        app?.offlineDownloadStore?.observeAll(MusicDomainId) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }
    LaunchedEffect(offlineManager) {
        offlineManager.ensureReconciled()
    }
    val offlineItems by offlineItemsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    val track = state.currentTrack
    var showLyrics by remember { mutableStateOf(false) }
    var fullScreenCover by remember(effectivePreferences) {
        mutableStateOf(effectivePreferences?.isFullScreenCoverEnabled() == true)
    }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showSourceSwitchSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var transientBanner by remember { mutableStateOf<String?>(null) }
    var seedColor by remember { mutableStateOf(MusicCoverPalette.DEFAULT_SEED_COLOR) }

    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        val prevLightStatus = insetsController?.isAppearanceLightStatusBars
        val prevLightNav = insetsController?.isAppearanceLightNavigationBars
        insetsController?.isAppearanceLightStatusBars = false
        insetsController?.isAppearanceLightNavigationBars = false
        onDispose {
            if (prevLightStatus != null) insetsController.isAppearanceLightStatusBars = prevLightStatus
            if (prevLightNav != null) insetsController.isAppearanceLightNavigationBars = prevLightNav
        }
    }

    LaunchedEffect(track?.coverUrl) {
        seedColor = MusicCoverPalette.extractSeedColor(
            context = context,
            imageLoader = app?.musicImageLoader,
            coverUrl = track?.coverUrl.orEmpty(),
        )
    }

    LaunchedEffect(state.statusNoticeEvent?.id) {
        val event = state.statusNoticeEvent
        if (event != null && event.message.isNotBlank()) {
            transientBanner = event.message
            delay(2_600L)
            transientBanner = null
            controller.clearStatusNotice(event.id)
        }
    }

    LaunchedEffect(transientBanner) {
        if (transientBanner != null) {
            delay(2_600L)
            transientBanner = null
        }
    }

    val isFav = track != null && track.key.serialized in favoriteKeys
    val currentOfflineItem: OfflineDownloadItem? = remember(track?.key, offlineItems) {
        if (track == null) null else offlineItems.firstOrNull { it.itemKey == track.key.serialized }
    }

    DynamicMaterialTheme(
        seedColor = seedColor,
        useDarkTheme = true,
        style = PaletteStyle.TonalSpot,
        animate = true,
    ) {
        val bgGradient = Brush.verticalGradient(
            colors = listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                Color(0xFF10131C),
                Color(0xFF0A0C12),
            ),
        )

        val lyricsScrimExtra by animateFloatAsState(
            targetValue = if (showLyrics) 0.42f else 0f,
            animationSpec = tween(durationMillis = 240),
            label = "fullscreen_lyrics_scrim",
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgGradient)
                .testTag("music_player_screen"),
        ) {
            if (fullScreenCover) {
                val coverUrl = track?.coverUrl.orEmpty()
                if (coverUrl.isNotBlank()) {
                    MusicCoverImage(
                        url = coverUrl,
                        contentDescription = null,
                        shape = RectangleShape,
                        showPlaceholder = false,
                        modifier = Modifier
                            .matchParentSize()
                            .testTag("music_player_fullscreen_cover"),
                    )
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = (0.36f + lyricsScrimExtra).coerceAtMost(0.84f)),
                                    Color.Black.copy(alpha = (0.20f + lyricsScrimExtra).coerceAtMost(0.76f)),
                                    Color.Black.copy(alpha = (0.72f + lyricsScrimExtra * 0.4f).coerceAtMost(0.92f)),
                                    Color.Black.copy(alpha = 0.92f),
                                ),
                            ),
                        )
                        .testTag("music_player_fullscreen_scrim"),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(vertical = 8.dp),
            ) {
                // Top Bar: Collapse + Quality Capsule + More Menu
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("music_player_back"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "收起",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                    }

                    // Quality capsule
                    val qualityBadge = if (state.isOfflinePlayback) {
                        "离线 ${state.activeQuality.shortBadge}"
                    } else {
                        state.activeQuality.shortBadge
                    }
                    Surface(
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .clickable {
                                if (state.isOfflinePlayback) {
                                    controller.switchQuality(state.activeQuality)
                                } else {
                                    showQualitySheet = true
                                }
                            }
                            .testTag("music_player_quality_pill"),
                    ) {
                        Text(
                            text = qualityBadge,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { showMoreMenu = true },
                            modifier = Modifier.testTag("music_player_more"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多",
                                tint = Color.White,
                            )
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (fullScreenCover) "切换为经典封面" else "切换为全屏封面") },
                                onClick = {
                                    val next = !fullScreenCover
                                    fullScreenCover = next
                                    effectivePreferences?.setFullScreenCoverEnabled(next)
                                    showMoreMenu = false
                                },
                                modifier = Modifier.testTag("music_player_cover_mode_toggle"),
                            )
                            DropdownMenuItem(
                                text = { Text("换源") },
                                onClick = {
                                    showMoreMenu = false
                                    showSourceSwitchSheet = true
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    val timerText = when {
                                        !state.sleepTimer.isActive -> "定时关闭"
                                        state.sleepTimer.remainingMs != null ->
                                            "定时关闭 · ${formatTrackDuration(state.sleepTimer.remainingMs!!)}"
                                        else -> "定时关闭 · ${state.sleepTimer.preset.label}"
                                    }
                                    Text(timerText)
                                },
                                leadingIcon = { Icon(Icons.Rounded.Timer, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    showSleepTimerSheet = true
                                },
                            )
                        }
                    }
                }

                // Active sleep timer pill (compact, only when active)
                if (state.sleepTimer.isActive) {
                    val timerLabel = state.sleepTimer.remainingMs?.let { formatTrackDuration(it) }
                        ?: state.sleepTimer.preset.label
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 2.dp)
                            .clickable { showSleepTimerSheet = true }
                            .testTag("music_player_timer_badge"),
                    ) {
                        Text(
                            text = "定时 · $timerLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }

                // Center stage: Cover <-> Immersive Bilingual Lyrics with smooth transition
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = showLyrics,
                        transitionSpec = {
                            (fadeIn(tween(durationMillis = 220, delayMillis = 0)) +
                                scaleIn(initialScale = 0.96f, animationSpec = tween(durationMillis = 220, delayMillis = 0))) togetherWith
                                (fadeOut(tween(durationMillis = 180)) +
                                    scaleOut(targetScale = 0.96f, animationSpec = tween(durationMillis = 180)))
                        },
                        label = "music_player_cover_lyrics_stage",
                        modifier = Modifier.fillMaxSize(),
                    ) { targetShowLyrics ->
                        if (targetShowLyrics) {
                            MusicLyricsView(
                                lyrics = state.lyrics,
                                isLoading = state.isLyricsLoading,
                                positionMs = state.positionMs,
                                onSeekTo = { timeMs ->
                                    controller.seekTo(timeMs)
                                    if (!state.isPlaybackActiveOrLoading) {
                                        controller.resume()
                                    }
                                },
                                onToggleBackToCover = { showLyrics = false },
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(
                                        enabled = !showLyrics,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) { showLyrics = true }
                                    .testTag("music_player_cover_stage"),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (!fullScreenCover) {
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 20.dp)
                                            .fillMaxWidth(0.82f)
                                            .aspectRatio(1f)
                                            .testTag("music_player_classic_cover"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MusicCoverImage(
                                            url = track?.coverUrl.orEmpty(),
                                            contentDescription = track?.title,
                                            shape = RoundedCornerShape(22.dp),
                                            iconSize = 64.dp,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                ) {

                // Transient notice or actionable error strip
                val activeError = state.error
                if (activeError != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = activeError.userMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            when (activeError) {
                                is MusicError.NoActiveScript -> {
                                    TextButton(onClick = onOpenSources) { Text("配音源") }
                                }
                                is MusicError.OfflineFileMissing -> {
                                    TextButton(
                                        onClick = {
                                            track?.let { t ->
                                                scope.launch {
                                                    offlineManager.redownload(MusicOfflineManager.itemIdFor(t.key))
                                                }
                                            }
                                        },
                                    ) { Text("重新下载") }
                                }
                                else -> {
                                    TextButton(onClick = { controller.retryCurrentTrack() }) { Text("重试") }
                                    TextButton(onClick = { showSourceSwitchSheet = true }) { Text("换源") }
                                }
                            }
                        }
                    }
                } else if (!transientBanner.isNullOrBlank()) {
                    Text(
                        text = transientBanner!!,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 6.dp),
                    )
                }

                // Track info + Right action cluster (♥ / ＋ / ⬇)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track?.title ?: "未选择曲目",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = track?.displaySubtitle.orEmpty().ifBlank { "未知艺术家" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val fallbackTrack = state.fallbackPlaybackTrack
                        if (fallbackTrack != null) {
                            val platformLabel = fallbackTrack.platform?.displayName ?: fallbackTrack.key.sourceCode
                            val scriptSuffix = state.fallbackScriptName?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            Spacer(modifier = Modifier.height(4.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.testTag("music_player_fallback_badge"),
                            ) {
                                Text(
                                    text = "已切至 $platformLabel$scriptSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.92f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    // Side-by-side ♥ / ＋ / ⬇
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                track?.let { t ->
                                    scope.launch { playlistStore.toggleFavorite(t) }
                                }
                            },
                            modifier = Modifier.testTag("music_player_fav_btn"),
                        ) {
                            Icon(
                                imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = if (isFav) "取消红心" else "红心",
                                tint = if (isFav) Color(0xFFFF5E7E) else Color.White,
                            )
                        }
                        IconButton(
                            onClick = { if (track != null) showAddToPlaylistSheet = true },
                            modifier = Modifier.testTag("music_player_add_playlist_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "加入歌单",
                                tint = Color.White,
                            )
                        }
                        IconButton(
                            onClick = {
                                if (track == null) return@IconButton
                                val item = currentOfflineItem
                                if (state.fallbackPlaybackTrack != null && item?.state != DownloadState.COMPLETED) {
                                    transientBanner = "当前正由跨平台音源替播，离线下载仅支持原平台曲目；如需下载请通过「更多 → 换源」手动切换"
                                    return@IconButton
                                }
                                scope.launch {
                                    when (item?.state) {
                                        null -> {
                                            offlineManager.enqueueTrack(track, state.activeQuality)
                                            transientBanner = "已加入离线下载"
                                        }
                                        DownloadState.QUEUED,
                                        DownloadState.RESOLVING,
                                        DownloadState.DOWNLOADING,
                                        -> {
                                            offlineManager.pause(item.id)
                                            transientBanner = "已暂停下载"
                                        }
                                        DownloadState.PAUSED -> {
                                            offlineManager.resume(item.id)
                                            transientBanner = "继续下载"
                                        }
                                        DownloadState.FAILED -> {
                                            offlineManager.retry(item.id)
                                            transientBanner = "正在重试下载"
                                        }
                                        DownloadState.COMPLETED -> {
                                            transientBanner = "已离线缓存"
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.testTag("music_player_download_btn"),
                        ) {
                            when (currentOfflineItem?.state) {
                                DownloadState.COMPLETED -> Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "已下载",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                DownloadState.DOWNLOADING,
                                DownloadState.RESOLVING,
                                DownloadState.QUEUED,
                                -> CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                                DownloadState.FAILED -> Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = "下载失败重试",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "下载",
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                MusicProgress(state, controller::seekTo)

                Spacer(modifier = Modifier.height(8.dp))

                // Transport controls (PlayMode / Prev / Play-Pause / Next / Queue)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = { controller.cyclePlayMode() }) {
                        val modeIcon = when (state.playMode) {
                            PlayMode.SEQUENTIAL -> Icons.Rounded.Repeat
                            PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
                            PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
                        }
                        Icon(modeIcon, contentDescription = state.playMode.label, tint = Color.White.copy(alpha = 0.85f))
                    }
                    IconButton(onClick = { controller.skipPrevious() }) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    val showPlaySpinner = rememberDebouncedLoading(
                        isBusy = state.isResolving || state.isBuffering,
                        key = state.instance,
                    )
                    Surface(
                        shape = CircleShape,
                        color = Color.White,
                        modifier = Modifier.size(64.dp),
                    ) {
                        IconButton(
                            onClick = { controller.togglePlayPause() },
                            modifier = Modifier.testTag("music_player_play_pause"),
                        ) {
                            if (showPlaySpinner) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.5.dp,
                                    color = Color(0xFF10131C),
                                    modifier = Modifier
                                        .size(26.dp)
                                        .testTag("music_player_play_spinner"),
                                )
                            } else {
                                val activeIntent = state.isPlaybackActiveOrLoading
                                Icon(
                                    imageVector = if (activeIntent) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (activeIntent) "暂停" else "播放",
                                    tint = Color(0xFF10131C),
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }
                    }
                    IconButton(onClick = { controller.skipNext(manual = true) }) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { showQueueSheet = true }) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = "播放队列", tint = Color.White.copy(alpha = 0.85f))
                    }
                }
                }
            }

            if (showQualitySheet) {
                QualityPickerSheet(
                    currentQuality = state.activeQuality,
                    onSelect = { q ->
                        showQualitySheet = false
                        controller.switchQuality(q)
                    },
                    onDismiss = { showQualitySheet = false },
                )
            }
            if (showSleepTimerSheet) {
                SleepTimerSheet(
                    activePreset = state.sleepTimer.preset,
                    onSelect = { preset ->
                        showSleepTimerSheet = false
                        controller.setSleepTimer(preset)
                    },
                    onDismiss = { showSleepTimerSheet = false },
                )
            }
            if (showAddToPlaylistSheet && track != null) {
                AddToPlaylistSheet(
                    playlists = playlists,
                    onAddToExisting = { playlistId ->
                        showAddToPlaylistSheet = false
                        scope.launch {
                            runCatching { playlistStore.addTrack(playlistId, track) }
                                .onSuccess { transientBanner = "已加入歌单" }
                                .onFailure { transientBanner = it.message ?: "加入失败" }
                        }
                    },
                    onCreateAndAdd = { name ->
                        showAddToPlaylistSheet = false
                        scope.launch {
                            runCatching {
                                val created = playlistStore.createCustomPlaylist(name, track.coverUrl)
                                playlistStore.addTrack(created.id, track)
                            }.onSuccess { transientBanner = "已新建并加入歌单" }
                                .onFailure { transientBanner = it.message ?: "新建失败" }
                        }
                    },
                    onDismiss = { showAddToPlaylistSheet = false },
                )
            }
            if (showSourceSwitchSheet && track != null) {
                ManualSourceSwitchSheet(
                    currentTrack = track,
                    installedScripts = scripts,
                    catalogService = catalogService,
                    onPickScript = { scriptId ->
                        showSourceSwitchSheet = false
                        controller.switchCurrentTrackScript(scriptId)
                    },
                    onPickCandidate = { candidate ->
                        showSourceSwitchSheet = false
                        controller.switchCurrentTrackCandidate(candidate)
                    },
                    onDismiss = { showSourceSwitchSheet = false },
                    activeScriptId = state.activeScriptId,
                    manualOverrideScriptId = state.manualOverrideScriptId,
                    fallbackPlaybackTrack = state.fallbackPlaybackTrack,
                    hasPlaybackError = state.error != null,
                )
            }
            if (showQueueSheet) {
                PlaybackQueueSheet(
                    queue = state.queue,
                    currentIndex = state.currentIndex,
                    onSelectIndex = { idx ->
                        showQueueSheet = false
                        controller.playQueueIndex(idx)
                    },
                    onRemoveIndex = { idx -> controller.removeFromQueue(idx) },
                    onDismiss = { showQueueSheet = false },
                )
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun MusicProgress(state: MusicPlaybackUiState, onSeek: (Long, Long) -> Unit) {
    key(state.instance) {
        val totalMs = state.durationMs.coerceAtLeast(1L)
        var preview by remember { mutableStateOf<Float?>(null) }
        val shown = if (state.durationMs <= 0) 0f else preview ?: (state.positionMs.toFloat() / totalMs).coerceIn(0f, 1f)
        val buffered = if (state.durationMs <= 0) 0f else (state.bufferedPositionMs.toFloat() / totalMs).coerceIn(0f, 1f)
        Slider(
            value = shown,
            enabled = state.durationMs > 0 && !state.isResolving,
            onValueChange = { preview = it },
            onValueChangeFinished = {
                preview?.let { onSeek((it * totalMs).toLong(), state.instance) }
                preview = null
            },
            thumb = {
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(if (preview == null) 10.dp else 15.dp).background(Color.White, CircleShape))
                }
            },
            track = {
                Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                    fun segment(fraction: Float, opacity: Float) {
                        if (fraction > 0) drawLine(
                            Color.White.copy(alpha = opacity), Offset(0f, center.y),
                            Offset(size.width * fraction, center.y), size.height, StrokeCap.Round,
                        )
                    }
                    segment(1f, 0.18f)
                    segment(buffered, 0.32f)
                    segment(shown, 1f)
                }
            },
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("music_seek"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                formatTrackDuration(preview?.let { (it * totalMs).toLong() } ?: state.positionMs),
                style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f),
            )
            Text(
                formatTrackDuration(state.durationMs),
                style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f),
            )
        }
    }
}

internal fun formatTrackDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
}
