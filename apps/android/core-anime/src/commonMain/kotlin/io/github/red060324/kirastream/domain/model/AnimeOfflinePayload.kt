package io.github.red060324.kirastream.domain.model

import kotlinx.serialization.Serializable

/**
 * Serializable per-episode offline download metadata persisted into `DownloadRequest.data`
 * and `OfflineDownloadItem.localRef` so playback and downloads preserve headers, manifest paths,
 * cache keys, and watch-history episode identity without reflection or `okio.Path` leakage.
 */
@Serializable
data class AnimeOfflinePayload(
    val bgmId: Long,
    val episodeId: String,
    val episodeIndex: Int,
    val episodeTitle: String,
    val ruleName: String = "",
    val detailUrl: String = "",
    val episodePageUrl: String = "",
    val requestUri: String,
    val customCacheKey: String,
    val isHls: Boolean,
    val mimeType: String = "",
    val manifestPath: String = "",
    val headers: Map<String, String> = emptyMap(),
)
