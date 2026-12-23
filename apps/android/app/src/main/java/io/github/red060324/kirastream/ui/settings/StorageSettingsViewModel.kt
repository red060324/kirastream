package io.github.red060324.kirastream.ui.settings

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.data.storage.AndroidDomainStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class StorageSettingsViewModel(
    private val storageManager: AndroidDomainStorageManager,
    private val scope: CoroutineScope,
    private val onClearMemoryCache: () -> Unit = {},
) {
    private val _uiState = MutableStateFlow(StorageSettingsUiState())
    val uiState: StateFlow<StorageSettingsUiState> = _uiState.asStateFlow()

    fun refresh() {
        scope.launch {
            val regs = storageManager.registrations()
            val cards = regs.map { reg ->
                DomainStorageCardState(
                    registration = reg,
                    usage = storageManager.inspectUsage(reg.domainId),
                    streamQuotaBytes = storageManager.getStreamQuotaBytes(reg.domainId),
                    hasOfflineEngine = storageManager.hasOfflineEngine(reg.domainId),
                    hasStreamCache = storageManager.hasStreamCache(reg.domainId),
                )
            }
            _uiState.update { it.copy(isLoading = false, domains = cards) }
        }
    }

    fun updateStreamQuota(domainId: DomainId, maxBytes: Long) {
        scope.launch {
            storageManager.updateStreamQuotaBytes(domainId, maxBytes)
            val usage = storageManager.inspectUsage(domainId)
            val quota = storageManager.getStreamQuotaBytes(domainId)
            _uiState.update { state ->
                state.copy(
                    domains = state.domains.map { card ->
                        if (card.registration.domainId == domainId) {
                            card.copy(usage = usage, streamQuotaBytes = quota)
                        } else {
                            card
                        }
                    },
                    feedbackMessage = "已将在线流缓存上限更新为 ${formatQuotaPresetLabel(quota)}",
                )
            }
        }
    }

    fun clearDomainTemporaryCache(domainId: DomainId) {
        scope.launch {
            _uiState.update { state ->
                state.copy(
                    domains = state.domains.map { card ->
                        if (card.registration.domainId == domainId) card.copy(isClearing = true) else card
                    },
                )
            }
            onClearMemoryCache()
            val result = storageManager.clearAllTemporaryCaches(domainId)
            val updatedUsage = storageManager.inspectUsage(domainId)
            val domainName = storageManager.registrations()
                .firstOrNull { it.domainId == domainId }?.displayName ?: domainId.value
            val msg = when (result) {
                is ClearCacheResult.Cleared ->
                    "已清理「$domainName」临时缓存（释放 ${formatStorageSize(result.freedBytes)}），离线下载与本地追番/历史完好保留"
                is ClearCacheResult.PartialFailure ->
                    "「$domainName」部分缓存未释放（剩余 ${formatStorageSize(result.remainingBytes)}）：${result.reason}"
            }
            _uiState.update { state ->
                state.copy(
                    domains = state.domains.map { card ->
                        if (card.registration.domainId == domainId) {
                            card.copy(usage = updatedUsage, isClearing = false)
                        } else {
                            card
                        }
                    },
                    feedbackMessage = msg,
                )
            }
        }
    }
}
