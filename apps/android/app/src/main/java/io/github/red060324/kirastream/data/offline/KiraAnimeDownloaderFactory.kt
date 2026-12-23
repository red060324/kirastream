package io.github.red060324.kirastream.data.offline

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.offline.HlsDownloader
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import okhttp3.OkHttpClient
import java.util.concurrent.Executor

/**
 * Zero-reflection Media3 [DownloaderFactory] that decodes per-episode headers from
 * [DownloadRequest.data], wraps [OkHttpDataSource.Factory] in [DefaultDataSource.Factory]
 * so both `https://` and local persisted `file:///` manifests are readable, and constructs
 * [HlsDownloader] / [ProgressiveDownloader] directly.
 */
@OptIn(UnstableApi::class)
class KiraAnimeDownloaderFactory(
    private val context: Context,
    private val offlineCache: Cache,
    private val okHttpClient: OkHttpClient,
    private val executor: Executor = Executor { it.run() },
) : DownloaderFactory {

    override fun createDownloader(request: DownloadRequest): Downloader {
        val payload = decodePayload(request.data)
        val mergedHeaders = LinkedHashMap<String, String>()
        mergedHeaders["Accept"] = "*/*"
        mergedHeaders["Accept-Language"] = KazumiRuleEngine.DEFAULT_ACCEPT_LANGUAGE
        var userAgent = KazumiRuleEngine.DEFAULT_BROWSER_UA
        payload?.headers?.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true) && v.isNotBlank()) {
                userAgent = v
            } else if (v.isNotBlank()) {
                mergedHeaders[k] = v
            }
        }

        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(mergedHeaders)

        // Wrap in DefaultDataSource.Factory so local `file:///` persisted manifests are supported.
        val upstreamFactory = DefaultDataSource.Factory(context.applicationContext, okHttpFactory)
        val cacheDataSourceFactory = CacheDataSource.Factory()
            .setCache(offlineCache)
            .setUpstreamDataSourceFactory(upstreamFactory)

        val isHls = payload?.isHls == true ||
            request.mimeType == MimeTypes.APPLICATION_M3U8 ||
            request.uri.toString().contains(".m3u8", ignoreCase = true) ||
            request.uri.scheme.equals("file", ignoreCase = true)

        val mediaItemBuilder = MediaItem.Builder()
            .setUri(request.uri)
            .setStreamKeys(request.streamKeys)
        if (!isHls && !request.customCacheKey.isNullOrBlank()) {
            mediaItemBuilder.setCustomCacheKey(request.customCacheKey)
        }
        if (isHls) {
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        } else if (!request.mimeType.isNullOrBlank()) {
            mediaItemBuilder.setMimeType(request.mimeType)
        }
        val mediaItem = mediaItemBuilder.build()

        return if (isHls) {
            HlsDownloader(mediaItem, cacheDataSourceFactory, executor)
        } else {
            ProgressiveDownloader(mediaItem, cacheDataSourceFactory, executor)
        }
    }

    companion object {
        fun decodePayload(data: ByteArray?): AnimeOfflinePayload? {
            if (data == null || data.isEmpty()) return null
            return runCatching {
                KtorApiJson.decodeFromString<AnimeOfflinePayload>(data.decodeToString())
            }.getOrNull()
        }
    }
}
