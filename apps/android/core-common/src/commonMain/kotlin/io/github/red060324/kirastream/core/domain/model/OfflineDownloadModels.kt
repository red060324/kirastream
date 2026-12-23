package io.github.red060324.kirastream.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class DownloadState {
    QUEUED,
    RESOLVING,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
}

/**
 * Pure domain representation of an offline media item.
 * Uses natural string primary key [id] and plain string [localRef] (no `okio.Path`).
 */
@Serializable
data class OfflineDownloadItem(
    val id: String,
    val domainId: DomainId,
    val groupId: String,
    val groupTitle: String,
    val itemKey: String,
    val title: String,
    val subtitle: String = "",
    val coverUrl: String = "",
    val state: DownloadState = DownloadState.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val localRef: String = "",
    val errorReason: String? = null,
    val updatedAtEpochMs: Long = 0L,
) {
    val progressFraction: Float
        get() = when {
            state == DownloadState.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        }
}
