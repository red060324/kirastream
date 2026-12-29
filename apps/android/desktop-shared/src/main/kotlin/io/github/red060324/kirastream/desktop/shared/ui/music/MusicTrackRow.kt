package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.AudioTrack

@Composable
internal fun RowScope.TrackActions(track: AudioTrack, tag: String) {
    val actions = LocalMusicActions.current
    val liked = track.key.serialized in actions.favorites
    KiraIconButton(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        if (liked) "取消喜欢" else "喜欢", Modifier.testTag("${tag}_favorite"),
        tint = if (liked) colors.primary else colors.onSurface) { actions.favorite(track) }
    KiraIconButton(Icons.Rounded.Add, "加入歌单", Modifier.testTag("${tag}_add")) { actions.pendingAdd = track }
    KiraIconButton(Icons.Rounded.FileDownload, "下载原曲", Modifier.testTag("${tag}_download")) { actions.download(track) }
}

@Composable
internal fun MusicTrackRow(
    container: DesktopAppContainer,
    track: AudioTrack,
    tag: String,
    remove: (() -> Unit)? = null,
    play: () -> Unit,
) {
    val actions = LocalMusicActions.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).testTag(tag).action(play)
        .padding(vertical = 9.dp, horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        DesktopCover(track.coverUrl, container.musicImageLoader, "曲目封面", Modifier.size(48.dp), 9.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(track.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(track.displaySubtitle.ifBlank { track.platform?.displayName ?: "Bilibili" }, lines = 1)
        }
        if (track.durationMs > 0) Muted(formatPlaybackTime(track.durationMs), Modifier.padding(horizontal = 8.dp))
        KiraIconButton(Icons.AutoMirrored.Rounded.PlaylistPlay, "下一首播放", Modifier.testTag("${tag}_next")) {
            container.musicController.playNext(track)
            actions.message("已设为下一首播放")
        }
        TrackActions(track, tag)
        if (remove != null) KiraIconButton(Icons.Rounded.RemoveCircleOutline, "移出歌单", Modifier.testTag("${tag}_remove"),
            onClick = remove)
    }
}
