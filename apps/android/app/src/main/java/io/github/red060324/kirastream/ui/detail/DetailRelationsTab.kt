package io.github.red060324.kirastream.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.model.RelatedSubjectKind
import io.github.red060324.kirastream.ui.designsystem.KiraStateView
import io.github.red060324.kirastream.ui.designsystem.previewUrl

/**
 * Relations Tab:
 * - Related Anime (series cross-navigation to target anime detail)
 * - Original Soundtracks (OP/ED/OST metadata display; M1 shows explicit M2 preview notice, zero fake playback).
 */
@Composable
fun DetailRelationsTab(
    state: SectionLoadState<RelatedSubject>,
    onRetry: () -> Unit,
    onOpenRelatedAnime: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var ostNotice by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        when (state) {
            SectionLoadState.Idle, SectionLoadState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }

            is SectionLoadState.Error -> {
                KiraStateView(
                    icon = Icons.Rounded.CloudOff,
                    title = "加载关联条目失败",
                    subtitle = state.message,
                    actionLabel = "重试",
                    onAction = onRetry,
                )
            }

            is SectionLoadState.Ready -> {
                if (state.items.isEmpty()) {
                    KiraStateView(
                        icon = Icons.Rounded.Movie,
                        title = "暂无关联番剧或原声音乐",
                        subtitle = "Bangumi 暂未收录该作品的相关条目",
                    )
                } else {
                    val animeList = state.items.filter { it.kind == RelatedSubjectKind.ANIME }
                    val musicList = state.items.filter { it.kind == RelatedSubjectKind.MUSIC }

                    ostNotice?.let { msg ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .testTag("detail_ost_m2_notice"),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { ostNotice = null }) {
                                    Text("知道了")
                                }
                            }
                        }
                    }

                    if (animeList.isNotEmpty()) {
                        Text(
                            text = "相关番剧 (${animeList.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            animeList.forEach { item ->
                                RelationCard(
                                    item = item,
                                    isMusic = false,
                                    onClick = { onOpenRelatedAnime(item.bgmId) },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    if (musicList.isNotEmpty()) {
                        Text(
                            text = "原声音乐 · OP / ED / OST (${musicList.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            musicList.forEach { item ->
                                RelationCard(
                                    item = item,
                                    isMusic = true,
                                    onClick = {
                                        ostNotice = "「${item.displayTitle}」原声直连试听将于下一阶段（M2 音乐引擎）开放。"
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
private fun RelationCard(
    item: RelatedSubject,
    isMusic: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("detail_relation_${item.kind.name.lowercase()}_${item.bgmId}"),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(56.dp)
                    .aspectRatio(if (isMusic) 1f else 0.72f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isMusic) Icons.Rounded.LibraryMusic else Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(22.dp),
                )
                if (item.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = previewUrl(item.coverUrl),
                        contentDescription = item.displayTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append(item.relation.ifBlank { if (isMusic) "原声音乐" else "相关番剧" })
                        if (isMusic) append(" · M2 开放直连试听")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
