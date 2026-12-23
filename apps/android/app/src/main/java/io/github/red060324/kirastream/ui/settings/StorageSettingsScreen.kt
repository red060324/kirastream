package io.github.red060324.kirastream.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.data.storage.AndroidDomainStorageManager
import io.github.red060324.kirastream.ui.designsystem.KiraPreferenceGroupHeader
import io.github.red060324.kirastream.ui.music.LocalMiniPlayerBottomPadding

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageSettingsContent(
    storageManager: AndroidDomainStorageManager,
    innerPadding: PaddingValues,
    onOpenOfflineDownloads: (DomainId) -> Unit,
    onClearMemoryCache: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val viewModel = remember(storageManager) {
        StorageSettingsViewModel(
            storageManager = storageManager,
            scope = scope,
            onClearMemoryCache = onClearMemoryCache,
        )
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    LaunchedEffect(viewModel) {
        viewModel.refresh()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp + miniPlayerPadding),
    ) {
        KiraPreferenceGroupHeader("分域存储")

        state.feedbackMessage?.let { msg ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        state.domains.forEach { card ->
            val domainId = card.registration.domainId
            Surface(
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("storage_domain_${domainId.value}"),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${card.registration.displayName}存储",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = formatStorageSize(card.usage.totalBytes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 1. Offline downloads row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("离线下载", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            val offlineSubtitle = if (card.hasOfflineEngine) {
                                "${formatStorageSize(card.usage.offlineBytes)} · ${card.usage.offlineItemCount} 项"
                            } else {
                                "${formatStorageSize(card.usage.offlineBytes)} · 暂未启用离线能力"
                            }
                            Text(
                                text = offlineSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (card.hasOfflineEngine) {
                            TextButton(
                                onClick = { onOpenOfflineDownloads(domainId) },
                                modifier = Modifier.testTag("storage_offline_entry_${domainId.value}"),
                            ) {
                                Text("管理离线")
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    // 2. Online stream cache & adjustable quota
                    Text("在线流缓存上限", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = if (card.hasStreamCache) {
                            "${formatStorageSize(card.usage.streamCacheBytes)} / ${formatQuotaPresetLabel(card.streamQuotaBytes)}"
                        } else {
                            "${formatStorageSize(card.usage.streamCacheBytes)} / ${formatQuotaPresetLabel(card.streamQuotaBytes)} · 暂未接入流缓存"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StreamCacheQuotaPresets.ALL_BYTES.forEach { preset ->
                            FilterChip(
                                selected = card.streamQuotaBytes == preset,
                                onClick = { viewModel.updateStreamQuota(domainId, preset) },
                                label = { Text(formatQuotaPresetLabel(preset)) },
                                modifier = Modifier.testTag("storage_quota_${domainId.value}_${preset / (1024 * 1024)}"),
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    // 3. Cover & metadata cache + clear temporary cache button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("临时缓存", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                text = formatStorageSize(card.usage.metaCoverBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            enabled = !card.isClearing,
                            onClick = { viewModel.clearDomainTemporaryCache(domainId) },
                            modifier = Modifier.testTag("storage_clear_${domainId.value}"),
                        ) {
                            Text(if (card.isClearing) "清理中..." else "清理临时缓存")
                        }
                    }
                }
            }
        }
    }
}
