package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.materialkolor.DynamicMaterialTheme
import com.materialkolor.PaletteStyle
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicQueueState
import io.github.red060324.kirastream.desktop.shared.ui.DesktopTitleBar
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.shell.PlaybackSeekBar
import io.github.red060324.kirastream.desktop.shared.ui.shell.TransportControls
import io.github.red060324.kirastream.desktop.shared.ui.shell.VolumeControl
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MusicFullscreenPlayerScreen(app: DesktopAppContainer, extractor: DesktopCoverColorExtractor, compact: Boolean) {
    val nav = LocalNavigation.current
    val controller = app.musicController
    val state by controller.uiState.collectAsState()
    val track = state.currentTrack
    if (track == null) {
        LaunchedEffect(Unit) { if (nav.playerOpen) nav.back() }
        return
    }
    val actual = state.effectivePlaybackTrack ?: track
    var seed by remember(track.key, track.coverUrl) { mutableStateOf<Color?>(null) }
    var lyrics by remember(actual.key) { mutableStateOf<LyricsDocument?>(null) }
    var loading by remember(actual.key) { mutableStateOf(true) }
    var showLyrics by remember { mutableStateOf(false) }
    LaunchedEffect(track.key, track.coverUrl) { seed = extractor.extract(track.coverUrl) }
    LaunchedEffect(actual.key) {
        try {
            lyrics = app.musicLyricsRepository.loadLyrics(actual)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            lyrics = null
        } finally {
            loading = false
        }
    }
    DynamicMaterialTheme(seedColor = seed ?: colors.primary, useDarkTheme = true, style = PaletteStyle.TonalSpot, animate = true) {
        val gradient = Brush.linearGradient(listOf(
            lyricBackdrop(colors.primary), lyricBackdrop(colors.secondaryContainer), lyricBackdrop(colors.surface),
        ))
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(gradient).testTag("music_fullscreen")) {
                DesktopTitleBar(app)
                PlayerContent(app, state, track, actual, compact, lyrics, loading, showLyrics) { showLyrics = it }
            }
        }
    }
}

@Composable
private fun PlayerContent(
    app: DesktopAppContainer, state: DesktopMusicQueueState, track: AudioTrack, actual: AudioTrack,
    compact: Boolean, lyrics: LyricsDocument?, loading: Boolean, showLyrics: Boolean, displayLyrics: (Boolean) -> Unit,
) {
    val nav = LocalNavigation.current
    val controller = app.musicController
    Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 22.dp else 32.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            KiraIconButton(Icons.Rounded.KeyboardArrowDown, "收起播放器", Modifier.testTag("player_collapse"),
                size = 30.dp) { nav.back() }
            Text("正在播放", Modifier.padding(horizontal = 8.dp), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (compact) {
                TextButton(onClick = { displayLyrics(!showLyrics) }, modifier = Modifier.testTag("toggle_lyrics").hand()) {
                    Text(if (showLyrics) "封面" else "歌词", color = Color.White)
                }
            }
            VolumeControl(state, controller, "player")
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!compact || !showLyrics) {
                ArtworkColumn(app, state, track, Modifier.weight(1f).fillMaxHeight(), compact) { displayLyrics(true) }
            }
            if (!compact || showLyrics) {
                key(actual.key) {
                    MusicLyricsDesktopView(lyrics, loading, state.player.positionMs, Modifier.weight(1f).fillMaxHeight()) {
                        controller.seekTo(it)
                        controller.play()
                    }
                }
            }
        }
        PlaybackFeedback(app, state)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(formatPlaybackTime(state.player.positionMs), fontSize = 13.sp)
            PlaybackSeekBar(state, controller, "player_seek", Modifier.weight(1f).height(36.dp))
            Text(formatPlaybackTime(state.player.durationMs), fontSize = 13.sp)
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 4.dp), contentAlignment = Alignment.Center) {
            TransportControls(state, controller, "player")
        }
    }
}

@Composable
private fun ArtworkColumn(
    app: DesktopAppContainer, state: DesktopMusicQueueState, track: AudioTrack, modifier: Modifier,
    compact: Boolean, onLyrics: () -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        val shape = RoundedCornerShape(22.dp)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            val side = minOf(maxHeight, maxWidth, 380.dp)
            val touch = if (compact) Modifier.action(onLyrics) else Modifier
            DesktopCover(track.coverUrl, app.musicImageLoader, "专辑封面",
                Modifier.size(side).shadow(18.dp, shape).clip(shape).then(touch).testTag("player_art"), 22.dp)
        }
        Text(track.title, Modifier.testTag("player_title"), fontWeight = FontWeight.Bold, fontSize = 23.sp,
            lineHeight = 30.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(track.displaySubtitle, color = Color.White.copy(alpha = .8f), fontSize = 14.sp, textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TrackActions(track, "player")
            PlayerOptions(app, state, track)
        }
    }
}

@Composable
private fun PlaybackFeedback(app: DesktopAppContainer, state: DesktopMusicQueueState) {
    val scope = rememberCoroutineScope()
    val damaged = state.offlineCorruptedItemId
    val actions = LocalMusicActions.current
    if (state.fallbackPlaybackTrack != null) {
        Text("正在替播 · ${state.sourceName} · ${state.fallbackPlaybackTrack.title}",
            Modifier.fillMaxWidth().testTag("fallback_badge"), color = Color.White, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val message = state.errorMessage ?: state.statusNotice ?: return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Text(message, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (damaged != null) {
            TextButton(onClick = {
                scope.launch {
                    val result = app.musicOfflineManager.redownload(damaged)
                    actions.message(if (result) "已重新加入下载队列" else "重新下载失败")
                }
            }, modifier = Modifier.hand().testTag("player_redownload")) { Text("重新下载") }
        } else if (state.errorMessage != null) {
            TextButton(onClick = app.musicController::play, modifier = Modifier.hand()) { Text("重试") }
        }
    }
}

@Composable
private fun PlayerOptions(app: DesktopAppContainer, state: DesktopMusicQueueState, track: AudioTrack) {
    val controller = app.musicController
    var qualityMenu by remember(track.key) { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    var switch by remember(track.key) { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { qualityMenu = true }, modifier = Modifier.testTag("player_quality").hand(),
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(state.currentQuality.shortBadge, color = Color.White, maxLines = 1)
        }
        DropdownMenu(qualityMenu, { qualityMenu = false }) {
            if (state.isPlayingOfflineFile || state.effectivePlaybackTrack?.key?.providerId == SourceProviderId.BILIBILI) {
                val prefix = if (state.isPlayingOfflineFile) "离线文件" else "Bilibili"
                DropdownMenuItem(text = { Text("$prefix · ${state.currentQuality.label}（只读）") }, enabled = false, onClick = {})
            } else for (quality in AudioQuality.entries) {
                DropdownMenuItem(text = { Text(quality.label) }, onClick = {
                    qualityMenu = false
                    controller.switchQuality(quality)
                }, modifier = Modifier.hand().testTag("player_quality_${quality.code}"))
            }
        }
    }
    Box {
        val timer = state.sleepTimer
        if (timer.isActive) {
            TextButton(onClick = { sleepMenu = true }, modifier = Modifier.hand().testTag("player_sleep")) {
                Text(timer.remainingMs?.let(::formatPlaybackTime) ?: "本曲后", color = Color.White)
            }
        } else KiraIconButton(Icons.Rounded.Timer, "定时关闭", Modifier.testTag("player_sleep")) { sleepMenu = true }
        DropdownMenu(sleepMenu, { sleepMenu = false }) {
            SleepTimerPreset.entries.forEach { preset ->
                DropdownMenuItem(text = { Text(preset.label) }, modifier = Modifier.hand().testTag("sleep_${preset.name}"),
                    onClick = { sleepMenu = false; controller.setSleepTimer(preset) })
            }
        }
    }
    KiraIconButton(Icons.Rounded.SwapHoriz, "手动换源", Modifier.testTag("player_switch"),
        enabled = !state.isPlayingOfflineFile && track.key.providerId == SourceProviderId.LX_SCRIPT) { switch = true }
    if (switch) SwitchSourceDialog(app, track) { switch = false }
}

@Composable
private fun SwitchSourceDialog(app: DesktopAppContainer, track: AudioTrack, dismiss: () -> Unit) {
    val controller = app.musicController
    val scripts by remember(app) { app.database.lxScriptStore.observeScripts() }.collectAsState(emptyList())
    var candidates by remember(track) { mutableStateOf<List<AudioTrack>?>(null) }
    LaunchedEffect(track.key) {
        candidates = try {
            controller.alternativeTracks(track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("手动换源") }, text = {
        LazyColumn(Modifier.heightIn(max = 370.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Muted("本次选择不改变主音源和歌单") }
            items(scripts.filter { it.supportsPlatform(track.key.sourceCode) }) { script ->
                KiraAction(script.metadata.name, modifier = Modifier.fillMaxWidth().testTag("switch_${script.id}")) {
                    controller.switchCurrentTrackScript(script.id)
                    dismiss()
                }
            }
            item {
                HorizontalDivider()
                Text("替换当前队列曲目", Modifier.padding(top = 10.dp), fontWeight = FontWeight.Bold)
            }
            if (candidates == null) item { LoadingRows(count = 1) }
            else if (candidates.isNullOrEmpty()) item { Muted("暂无其他匹配曲目") }
            items(candidates.orEmpty()) { alternative ->
                TextButton(onClick = { controller.switchCurrentTrackCandidate(alternative); dismiss() },
                    modifier = Modifier.hand().testTag("switch_to_${alternative.key.serialized}")) {
                    Text("${alternative.platform?.displayName} · ${alternative.title} · ${alternative.artist}")
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } })
}
