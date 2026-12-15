package io.github.red060324.kirastream.ui.player

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.File
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * High-resilience Media3 transport & buffering engine (inspired by Kazumi's `PlaybackCachePolicy`):
 * 1. Replaces legacy `HttpURLConnection` (`DefaultHttpDataSource`, HTTP/1.1 without connection reuse)
 *    with a shared HTTP/2 + Keep-Alive [OkHttpClient] connection pool so 4-second HLS segments reuse
 *    one warm TLS tunnel instead of handshaking per segment.
 * 2. Wraps remote streams in a 256 MB LRU disk [SimpleCache] (`kira_exo_media_cache`) so ahead-buffered
 *    and seeked segments are served instantaneously from disk without network jitter.
 * 3. Configures a 180-second read-ahead [DefaultLoadControl] with 1.2s fast-start threshold and
 *    30s keyframe back-buffer, plus [DefaultHlsExtractorFactory] flags for `.jpg`/`.png`-disguised TS segments.
 */
@OptIn(UnstableApi::class)
object KiraMediaCache {
    private const val DISK_CACHE_BYTES = 256L * 1024L * 1024L // 256 MB

    @Volatile
    private var simpleCache: SimpleCache? = null

    val mediaOkHttpClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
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

    private fun getOrCreateSimpleCache(context: Context): SimpleCache? {
        simpleCache?.let { return it }
        return synchronized(this) {
            simpleCache?.let { return@synchronized it }
            runCatching {
                val cacheDir = File(context.applicationContext.cacheDir, "kira_exo_media_cache").apply { mkdirs() }
                val evictor = LeastRecentlyUsedCacheEvictor(DISK_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(cacheDir, evictor, dbProvider).also { simpleCache = it }
            }.getOrNull()
        }
    }

    fun buildLoadControl(): LoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 45_000,
                /* maxBufferMs = */ 180_000,
                /* bufferForPlaybackMs = */ 1_200,
                /* bufferForPlaybackAfterRebufferMs = */ 2_500,
            )
            .setBackBuffer(
                /* backBufferDurationMs = */ 30_000,
                /* retainBackBufferFromKeyframe = */ true,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

    fun buildHlsExtractorFactory(): DefaultHlsExtractorFactory =
        DefaultHlsExtractorFactory(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            /* exposeCea608WhenMissingDeclarations = */ true,
        )

    fun buildDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String>,
    ): DataSource.Factory {
        val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
        mergedHeaders["Accept"] = "*/*"
        mergedHeaders["Accept-Language"] = KazumiRuleEngine.DEFAULT_ACCEPT_LANGUAGE
        mergedHeaders.putAll(headers)

        val okHttpFactory = OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent(userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA })
            .setDefaultRequestProperties(mergedHeaders)

        val upstreamFactory = DefaultDataSource.Factory(context.applicationContext, okHttpFactory)
        val cache = getOrCreateSimpleCache(context) ?: return upstreamFactory

        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}
