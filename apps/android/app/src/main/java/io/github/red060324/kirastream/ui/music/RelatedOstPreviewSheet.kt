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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.OstSearchQuerySanitizer
import io.github.red060324.kirastream.music.port.LxScriptStore

/**
 * Lightweight candidate preview bottom sheet for Anime Detail OP/ED/OST items (decision 3A).
 * Lives in app shell (`ui.music`) so `:core-anime` and `:core-music` maintain zero coupling.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelatedOstPreviewSheet(
    rawTitle: String,
    fallbackAnimeTitle: String,
    catalogService: MusicCatalogService,
    scriptStore: LxScriptStore,
    onPlayCandidate: (AudioTrack, List<AudioTrack>) -> Unit,
    onOpenSources: () -> Unit,
    onOpenSearchWithQuery: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val activeScript by scriptStore.observeActiveScript().collectAsStateWithLifecycle(initialValue = null)
    val sanitizedQuery = remember(rawTitle, fallbackAnimeTitle) {
        OstSearchQuerySanitizer.sanitizeCandidates(rawTitle, fallbackAnimeTitle).firstOrNull().orEmpty()
    }
    var retryNonce by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var hasError by remember { mutableStateOf(false) }

    LaunchedEffect(activeScript?.id, sanitizedQuery, retryNonce) {
        val script = activeScript
        if (script == null || sanitizedQuery.isBlank()) {
            isLoading = false
            candidates = emptyList()
            hasError = false
            return@LaunchedEffect
        }
        isLoading = true
        hasError = false
        val targetPlatforms = script.supportedPlatformCodes
            .mapNotNull(MusicPlatform::fromCode)
            .ifEmpty { MusicPlatform.entries }
        val results = catalogService.searchAcrossPlatforms(
            query = sanitizedQuery,
            targetPlatforms = targetPlatforms,
            limitPerPlatform = 5,
        )
        candidates = results.flatMap { it.tracks }
        hasError = candidates.isEmpty() && results.all { it.error != null }
        isLoading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        RelatedOstPreviewContent(
            rawTitle = rawTitle,
            sanitizedQuery = sanitizedQuery,
            hasActiveScript = activeScript != null,
            isLoading = isLoading,
            hasError = hasError,
            candidates = candidates,
            onPlayCandidate = { track ->
                onPlayCandidate(track, candidates)
                onDismiss()
            },
            onOpenSources = {
                onDismiss()
                onOpenSources()
            },
            onRetry = { retryNonce++ },
            onOpenSearchWithQuery = {
                onDismiss()
                onOpenSearchWithQuery(sanitizedQuery.ifBlank { rawTitle })
            },
        )
    }
}

@Composable
internal fun RelatedOstPreviewContent(
    rawTitle: String,
    sanitizedQuery: String,
    hasActiveScript: Boolean,
    isLoading: Boolean,
    hasError: Boolean,
    candidates: List<AudioTrack>,
    onPlayCandidate: (AudioTrack) -> Unit,
    onOpenSources: () -> Unit,
    onRetry: () -> Unit,
    onOpenSearchWithQuery: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("related_ost_preview_sheet"),
    ) {
        Text(
            text = rawTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(10.dp))

        when {
            !hasActiveScript -> {
                Text(
                    text = "尚未配置可用音源脚本",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("ost_no_source_notice"),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onOpenSources,
                    modifier = Modifier.fillMaxWidth().testTag("ost_go_sources_btn"),
                ) {
                    Text("前往配置音源")
                }
            }
            isLoading -> {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp))
                }
            }
            candidates.isEmpty() -> {
                Text(
                    text = if (hasError) "检索失败，请重试或手动搜索" else "未匹配到原声候选",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("ost_empty_notice"),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.weight(1f),
                    ) { Text("重试") }
                    Button(
                        onClick = onOpenSearchWithQuery,
                        modifier = Modifier.weight(1f).testTag("ost_manual_search_btn"),
                    ) { Text("去搜索") }
                }
            }
            else -> {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(candidates, key = { it.key.serialized }) { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlayCandidate(track) }
                                .padding(vertical = 8.dp)
                                .testTag("ost_candidate_${track.key.sourceCode}_${track.key.trackId}"),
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
                                    text = "${track.platform?.displayName ?: track.key.sourceCode} · ${track.artist}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "试听",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
