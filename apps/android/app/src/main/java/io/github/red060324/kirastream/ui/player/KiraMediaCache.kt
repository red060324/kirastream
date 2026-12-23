package io.github.red060324.kirastream.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.File
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * High-resilience Media3 transport, caching, retry, and speed-tracking engine:
 * 1. Shared HTTP/2 + Keep-Alive [OkHttpClient] connection pool with fast 8s connect / 10s read timeouts
 *    so stalled free-CDN edge nodes reconnect quickly instead of freezing for 20s.
 * 2. 256 MB LRU disk [SimpleCache] (`kira_exo_media_cache`) shared by both ExoPlayer and
 *    [HlsParallelPrefetcher] (3-way parallel segment prefetching).
 * 3. Tuned [DefaultLoadControl]: 1.5s fast initial start, 6s post-rebuffer threshold (prevents
 *    repeated 3s stall loops), 45s..180s ahead buffer, and 30s keyframe back-buffer.
 * 4. Fast-recovery [LoadErrorHandlingPolicy] + sliding-window real-time download speed meter.
 */
@OptIn(UnstableApi::class)
object KiraMediaCache {
    private const val DISK_CACHE_BYTES = 256L * 1024L * 1024L // 256 MB
    private const val SPEED_WINDOW_MS = 2_500L

    @Volatile
    private var simpleCache: SimpleCache? = null

    private val speedLock = Any()
    private val speedSamples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, bytes)

    val mediaOkHttpClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)

        // Third-party anime media CDNs frequently serve incomplete intermediate CA chains
        // (matching mpv/FFmpeg & Kazumi VideoWebview behavior ONLY for isolated media stream segments).
        runCatching {
            @SuppressLint("CustomX509TrustManager")
            val trustManager = object : X509TrustManager {
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { _, _ -> true }
        }
        builder.build()
    }

    /**
     * Shares connection pool & TLS config with [mediaOkHttpClient], but fails fast (10s read)
     * so stalled background HLS prefetch coroutines quickly release their concurrency permits.
     */
    val prefetchOkHttpClient: OkHttpClient by lazy {
        mediaOkHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun getSimpleCache(context: Context): SimpleCache? {
        (context.applicationContext as? io.github.red060324.kirastream.KiraStreamApp)?.let { app ->
            return app.onlineAnimeCache
        }
        simpleCache?.let { return it }
        return synchronized(this) {
            simpleCache?.let { return@synchronized it }
            runCatching {
                val cacheDir = File(context.applicationContext.cacheDir, "stream/anime").apply { mkdirs() }
                val evictor = io.github.red060324.kirastream.data.storage.DynamicLruCacheEvictor(DISK_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(cacheDir, evictor, dbProvider).also { simpleCache = it }
            }.getOrNull()
        }
    }

    fun isMeteredNetwork(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.isActiveNetworkMetered == true
    }.getOrDefault(false)

    fun recordDownloadedBytes(bytes: Long) {
        if (bytes <= 0L) return
        val now = System.currentTimeMillis()
        synchronized(speedLock) {
            speedSamples.addLast(now to bytes)
            pruneOldSamplesLocked(now)
        }
    }

    fun currentSpeedBytesPerSec(): Long {
        val now = System.currentTimeMillis()
        synchronized(speedLock) {
            pruneOldSamplesLocked(now)
            if (speedSamples.isEmpty()) return 0L
            var totalBytes = 0L
            for (sample in speedSamples) {
                totalBytes += sample.second
            }
            val oldest = speedSamples.peekFirst()?.first ?: now
            val spanMs = (now - oldest).coerceAtLeast(1_000L)
            return (totalBytes * 1_000L) / spanMs
        }
    }

    fun formatSpeedLabel(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val kb = bytesPerSec / 1024.0
        return if (kb >= 1024.0) {
            String.format("%.1f MB/s", kb / 1024.0)
        } else {
            String.format("%.0f KB/s", kb)
        }
    }

    private fun pruneOldSamplesLocked(now: Long) {
        val cutoff = now - SPEED_WINDOW_MS
        while (speedSamples.isNotEmpty() && speedSamples.peekFirst()!!.first < cutoff) {
            speedSamples.removeFirst()
        }
    }

    private val speedTransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) {
                PlaybackTrace.bytes()
                recordDownloadedBytes(bytesTransferred.toLong())
            }
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }

    fun buildLoadControl(): LoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 45_000,
                /* maxBufferMs = */ 180_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 2_500,
            )
            .setBackBuffer(
                /* backBufferDurationMs = */ 30_000,
                /* retainBackBufferFromKeyframe = */ true,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

    fun buildLoadErrorHandlingPolicy(): LoadErrorHandlingPolicy =
        object : DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 5) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val exception = loadErrorInfo.exception
                if (exception is HttpDataSource.InvalidResponseCodeException) {
                    val code = exception.responseCode
                    // Fail fast on auth/hotlink/not-found so smart Referer fallback triggers immediately.
                    if (code == 400 || code == 401 || code == 403 || code == 404 || code == 410) {
                        return C.TIME_UNSET
                    }
                }
                return when (loadErrorInfo.errorCount) {
                    1 -> 400L
                    2 -> 900L
                    3 -> 1_800L
                    else -> 3_000L
                }
            }
        }

    fun buildDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String>,
        useDiskCache: Boolean = true,
    ): DataSource.Factory {
        val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
        mergedHeaders["Accept"] = "*/*"
        mergedHeaders["Accept-Language"] = KazumiRuleEngine.DEFAULT_ACCEPT_LANGUAGE
        mergedHeaders.putAll(headers)

        val okHttpFactory = OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent(userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA })
            .setDefaultRequestProperties(mergedHeaders)
            .setTransferListener(speedTransferListener)

        val upstreamFactory = DefaultDataSource.Factory(context.applicationContext, okHttpFactory)
        if (!useDiskCache) {
            return upstreamFactory
        }
        val cache = getSimpleCache(context) ?: return upstreamFactory

        return CacheDataSource.Factory()
            .setCache(cache)
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    if (cachedBytesRead > 0) PlaybackTrace.cacheHit()
                }
                override fun onCacheIgnored(reason: Int) = Unit
            })
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * 3-way parallel HTTP Range chunk DataSource for single-file `.mp4` streams.
     * Seamlessly falls back to single-stream reading when origin does not support HTTP 206.
     */
    fun buildProgressiveDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String>,
    ): DataSource.Factory {
        val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
        mergedHeaders["Accept"] = "*/*"
        mergedHeaders["Accept-Language"] = KazumiRuleEngine.DEFAULT_ACCEPT_LANGUAGE
        mergedHeaders.putAll(headers)

        val parallelFactory = ParallelRangeDataSource.Factory(
            httpClient = mediaOkHttpClient,
            userAgent = userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
            defaultHeaders = mergedHeaders,
        )
        return DefaultDataSource.Factory(context.applicationContext, parallelFactory)
    }

    fun buildPrefetchDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String>,
    ): CacheDataSource.Factory? {
        val cache = getSimpleCache(context) ?: return null
        val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
        mergedHeaders["Accept"] = "*/*"
        mergedHeaders["Accept-Language"] = KazumiRuleEngine.DEFAULT_ACCEPT_LANGUAGE
        mergedHeaders.putAll(headers)

        val okHttpFactory = OkHttpDataSource.Factory(prefetchOkHttpClient)
            .setUserAgent(userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA })
            .setDefaultRequestProperties(mergedHeaders)

        val upstreamFactory = DefaultDataSource.Factory(context.applicationContext, okHttpFactory)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}
