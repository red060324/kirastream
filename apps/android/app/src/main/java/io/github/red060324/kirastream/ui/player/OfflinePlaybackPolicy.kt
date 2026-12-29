package io.github.red060324.kirastream.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.offline.AnimeOfflineManager
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload

sealed interface PlaybackExecutionRoute {
    data class PureOffline(
        val downloadId: String,
        val payload: AnimeOfflinePayload,
    ) : PlaybackExecutionRoute

    data object OfflineUnavailable : PlaybackExecutionRoute
    data object OnlineRuleSniff : PlaybackExecutionRoute
    data object OnlineDirectStream : PlaybackExecutionRoute
    data object Unavailable : PlaybackExecutionRoute
}

/**
 * Pure routing & Media3 read-only factory helpers for [PlayerScreen] offline playback.
 * Guarantees completed offline episodes take priority over rule sniffing (both `rule != null`
 * and `rule == null`), bypass `ParallelRangeDataSource`, disable prefetch/auto-fallback/danmaku
 * reconnects, and preserve exact episode index & title for watch history.
 */
@OptIn(UnstableApi::class)
object OfflinePlaybackPolicy {
    const val OFFLINE_PLAYBACK_ERROR_MESSAGE =
        "离线缓存文件不可用或已损坏，请返回或前往「收藏 → 离线下载」重新下载或删除"

    fun resolveRoute(
        launchPayload: PlaybackLaunchPayload,
        hasActiveRuleEpisode: Boolean,
        completedOfflineItem: OfflineDownloadItem?,
    ): PlaybackExecutionRoute {
        if (completedOfflineItem != null && completedOfflineItem.state == DownloadState.COMPLETED) {
            val decoded = AnimeOfflineManager.decodePayload(completedOfflineItem.localRef)
            if (decoded != null && decoded.requestUri.isNotBlank()) {
                return PlaybackExecutionRoute.PureOffline(
                    downloadId = completedOfflineItem.id,
                    payload = decoded,
                )
            }
        }
        if (launchPayload.isOfflinePlayback && launchPayload.streamUrl.isNotBlank()) {
            val fallbackPayload = AnimeOfflinePayload(
                bgmId = launchPayload.bgmId,
                episodeId = launchPayload.offlineEpisodeId.ifBlank { launchPayload.episodeId.toString() },
                episodeIndex = launchPayload.offlineEpisodeIndex ?: launchPayload.initialEpisodeIndex,
                episodeTitle = launchPayload.offlineEpisodeTitle
                    ?.takeIf { it.isNotBlank() }
                    ?: "第 ${(launchPayload.offlineEpisodeIndex ?: launchPayload.initialEpisodeIndex) + 1} 话",
                requestUri = launchPayload.streamUrl,
                customCacheKey = launchPayload.offlineCacheKey.ifBlank { launchPayload.offlineDownloadId.orEmpty() },
                isHls = launchPayload.isHls,
            )
            return PlaybackExecutionRoute.PureOffline(
                downloadId = launchPayload.offlineDownloadId.orEmpty(),
                payload = fallbackPayload,
            )
        }
        return when {
            // A completed record is a hit even when its local metadata cannot be read.
            completedOfflineItem?.state == DownloadState.COMPLETED -> PlaybackExecutionRoute.OfflineUnavailable
            hasActiveRuleEpisode -> PlaybackExecutionRoute.OnlineRuleSniff
            launchPayload.streamUrl.isNotBlank() -> PlaybackExecutionRoute.OnlineDirectStream
            else -> PlaybackExecutionRoute.Unavailable
        }
    }

    fun buildPureOfflineDataSourceFactory(offlineCache: Cache): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(offlineCache)
            .setUpstreamDataSourceFactory(null)
            .setCacheWriteDataSinkFactory(null)

    fun buildPureOfflineMediaItem(
        payload: AnimeOfflinePayload,
        tag: Any,
    ): MediaItem {
        val builder = MediaItem.Builder()
            .setUri(payload.requestUri)
            .setTag(tag)
        if (!payload.isHls && payload.customCacheKey.isNotBlank()) {
            builder.setCustomCacheKey(payload.customCacheKey)
        }
        if (payload.isHls) {
            builder.setMimeType(MimeTypes.APPLICATION_M3U8)
        } else if (payload.mimeType.isNotBlank()) {
            builder.setMimeType(payload.mimeType)
        }
        return builder.build()
    }

    fun resolveWatchHistoryEpisode(
        activeOfflinePayload: AnimeOfflinePayload?,
        launchPayload: PlaybackLaunchPayload,
        selectedEpisodeIndex: Int,
        activeRoadEpisodeTitle: String?,
    ): Pair<Int, String> {
        if (activeOfflinePayload != null) {
            val title = activeOfflinePayload.episodeTitle.ifBlank { "第 ${activeOfflinePayload.episodeIndex + 1} 话" }
            return activeOfflinePayload.episodeIndex to title
        }
        if (launchPayload.isOfflinePlayback) {
            val idx = launchPayload.offlineEpisodeIndex ?: selectedEpisodeIndex
            val title = launchPayload.offlineEpisodeTitle?.takeIf { it.isNotBlank() }
                ?: activeRoadEpisodeTitle?.takeIf { it.isNotBlank() }
                ?: "第 ${idx + 1} 话"
            return idx to title
        }
        return selectedEpisodeIndex to (activeRoadEpisodeTitle ?: "第 ${selectedEpisodeIndex + 1} 话")
    }
}
