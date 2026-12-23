package io.github.red060324.kirastream.ui.settings

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets

data class DomainStorageCardState(
    val registration: StorageDomainRegistration,
    val usage: DomainStorageUsage,
    val streamQuotaBytes: Long = StreamCacheQuotaPresets.DEFAULT_BYTES,
    val hasOfflineEngine: Boolean = false,
    val hasStreamCache: Boolean = false,
    val isClearing: Boolean = false,
)

data class StorageSettingsUiState(
    val isLoading: Boolean = true,
    val domains: List<DomainStorageCardState> = emptyList(),
    val feedbackMessage: String? = null,
)

fun formatStorageSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = safe / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format("%.2f GB", gb)
        mb >= 1.0 -> String.format("%.1f MB", mb)
        kb >= 1.0 -> String.format("%.0f KB", kb)
        else -> "$safe B"
    }
}

fun formatQuotaPresetLabel(bytes: Long): String = when (bytes) {
    StreamCacheQuotaPresets.MB_128 -> "128 MB"
    StreamCacheQuotaPresets.MB_256 -> "256 MB"
    StreamCacheQuotaPresets.MB_512 -> "512 MB"
    StreamCacheQuotaPresets.GB_1 -> "1 GB"
    else -> "${bytes / (1024L * 1024L)} MB"
}
