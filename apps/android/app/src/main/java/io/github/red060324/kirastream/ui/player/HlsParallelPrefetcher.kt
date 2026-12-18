package io.github.red060324.kirastream.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.File
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal data class HlsSegmentEntry(
    val index: Int,
    val url: String,
    val startTimeMs: Long,
    val durationMs: Long,
)

internal sealed interface ParsedM3u8 {
    data class Master(val bestVariantUrl: String) : ParsedM3u8
    data class Media(val segments: List<HlsSegmentEntry>) : ParsedM3u8
}

/**
 * Duration-driven 3-way parallel HLS prefetcher that writes upcoming `.ts` segments directly into
 * the shared [SimpleCache] (`kira_exo_media_cache`):
 * - Always skips the segment currently being read by ExoPlayer (`currentIdx`) to avoid lock contention.
 * - On Wi-Fi (unmetered): prefetches ~45s ahead (capped at 10 segments) with 3 concurrent coroutines,
 *   breaking through per-connection CDN throttling common on free anime hosts.
 * - On cellular (metered): conservatively prefetches ~12s ahead (capped at 2 segments) with 1 coroutine.
 */
@OptIn(UnstableApi::class)
class HlsParallelPrefetcher(
    private val context: Context,
) {
    private val parentJob = SupervisorJob()
    private val scope = CoroutineScope(parentJob + Dispatchers.IO)
    @Volatile
    private var streamJob: Job? = null
    private var playlistCall: okhttp3.Call? = null
    private var activePlaylistUrl: String = ""
    @Volatile
    private var segments: List<HlsSegmentEntry> = emptyList()
    @Volatile
    private var activeHeaders: Map<String, String> = emptyMap()
    @Volatile
    private var activeUserAgent: String = KazumiRuleEngine.DEFAULT_BROWSER_UA

    @Volatile private var latestPosition = 0L
    private var window: Job? = null
    private val writers = ConcurrentHashMap.newKeySet<CacheWriter>()
    private var inFlightUrls = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val wifiSemaphore = Semaphore(permits = 4)
    private val meteredSemaphore = Semaphore(permits = 2)

    @Volatile
    var meteredSaverEnabled: Boolean = false

    @Synchronized
    fun startForStream(
        streamUrl: String,
        userAgent: String,
        headers: Map<String, String>,
        initialPositionMs: Long = 0L,
    ) {
        if (streamUrl.isBlank()) {
            stop()
            return
        }
        if (streamUrl == activePlaylistUrl && streamJob?.isActive == true) {
            return
        }
        stop()
        if (!streamUrl.contains("m3u8", ignoreCase = true) && !streamUrl.startsWith("file:", ignoreCase = true)) {
            return
        }
        latestPosition = initialPositionMs
        activePlaylistUrl = streamUrl
        activeUserAgent = userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }
        activeHeaders = headers.toMap()

        val childJob = SupervisorJob(parentJob)
        val childScope = CoroutineScope(childJob + Dispatchers.IO)
        streamJob = childJob
        val capturedAgent = activeUserAgent
        val capturedHeaders = activeHeaders

        childScope.launch {
            val resolved = runCatching {
                resolveMediaSegments(streamUrl, capturedAgent, capturedHeaders, childJob)
            }.getOrDefault(emptyList())
            synchronized(this@HlsParallelPrefetcher) {
                if (resolved.isNotEmpty() && streamJob === childJob) {
                    segments = resolved
                    triggerPrefetchAt(latestPosition)
                }
            }
        }
    }

    @Synchronized
    fun onSeek(positionMs: Long) {
        latestPosition = positionMs
        cancelWindow()
        triggerPrefetchAt(positionMs)
    }

    private fun cancelWindow() {
        window?.cancel()
        window = null
        writers.forEach { it.cancel() }
        inFlightUrls = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    }

    @Synchronized
    fun onPlaybackPosition(positionMs: Long) {
        latestPosition = positionMs
        if (segments.isEmpty()) return
        triggerPrefetchAt(positionMs)
    }

    @Synchronized
    private fun triggerPrefetchAt(positionMs: Long) {
        val cache = KiraMediaCache.getSimpleCache(context) ?: return
        val currentSegments = segments
        if (currentSegments.isEmpty()) return

        val metered = meteredSaverEnabled && KiraMediaCache.isMeteredNetwork(context)
        val targets = selectPrefetchWindow(
            segments = currentSegments,
            positionMs = positionMs,
            isMetered = metered,
        )
        if (targets.isEmpty()) return

        val dsFactory = KiraMediaCache.buildPrefetchDataSourceFactory(
            context = context,
            userAgent = activeUserAgent,
            headers = activeHeaders,
        ) ?: return
        val parent = streamJob ?: return
        val activeStreamScope = CoroutineScope((window ?: SupervisorJob(parent).also { window = it }) + Dispatchers.IO)
        val inFlightUrls = this.inFlightUrls

        val gate = if (metered) meteredSemaphore else wifiSemaphore
        for (seg in targets) {
            if (!seg.url.startsWith("http://", ignoreCase = true) &&
                !seg.url.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            if (isAlreadyCached(cache, seg.url)) continue
            if (!inFlightUrls.add(seg.url)) continue

            activeStreamScope.launch {
                try {
                    gate.withPermit {
                        if (isAlreadyCached(cache, seg.url)) return@withPermit
                        prefetchSingleSegment(dsFactory, seg.url)
                    }
                } catch (_: CancellationException) {
                    // Stream switched or player disposed.
                } catch (_: Throwable) {
                    // Best-effort prefetch; ExoPlayer will fetch normally if a segment fails here.
                } finally {
                    inFlightUrls.remove(seg.url)
                }
            }
        }
    }

    private fun isAlreadyCached(cache: SimpleCache, url: String): Boolean = runCatching {
        cache.getCachedBytes(url, 0L, Long.MAX_VALUE) > 0L
    }.getOrDefault(false)

    private suspend fun prefetchSingleSegment(dsFactory: CacheDataSource.Factory, url: String) {
        val cacheDataSource = dsFactory.createDataSource()
        val dataSpec = DataSpec(Uri.parse(url))
        var lastBytes = 0L
        val writer = CacheWriter(
            cacheDataSource,
            dataSpec,
            /* temporaryBuffer = */ null,
            CacheWriter.ProgressListener { _, bytesCached, _ ->
                val delta = bytesCached - lastBytes
                if (delta > 0L) {
                    lastBytes = bytesCached
                    KiraMediaCache.recordDownloadedBytes(delta)
                }
            },
        )
        writers.add(writer)
        try {
            kotlinx.coroutines.runInterruptible { writer.cache() }
        } finally { writers.remove(writer) }
    }

    private fun resolveMediaSegments(
        playlistUrl: String,
        userAgent: String,
        headers: Map<String, String>,
        owner: Job,
    ): List<HlsSegmentEntry> {
        val firstBody = fetchPlaylistText(playlistUrl, userAgent, headers, owner) ?: return emptyList()
        return when (val parsed = parseM3u8Playlist(playlistUrl, firstBody)) {
            is ParsedM3u8.Media -> parsed.segments
            is ParsedM3u8.Master -> {
                val variantBody = fetchPlaylistText(parsed.bestVariantUrl, userAgent, headers, owner) ?: return emptyList()
                (parseM3u8Playlist(parsed.bestVariantUrl, variantBody) as? ParsedM3u8.Media)?.segments.orEmpty()
            }
        }
    }

    private fun fetchPlaylistText(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        owner: Job,
    ): String? {
        if (url.startsWith("file:", ignoreCase = true)) {
            val path = Uri.parse(url).path ?: return null
            return runCatching { File(path).readText() }.getOrNull()
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
        for ((k, v) in headers) {
            if (v.isNotBlank()) {
                reqBuilder.header(k, v)
            }
        }
        val call = KiraMediaCache.prefetchOkHttpClient.newCall(reqBuilder.build())
        synchronized(this) {
            if (streamJob !== owner || !owner.isActive) return null
            playlistCall = call
        }
        return try {
            call.execute().use { resp -> if (!resp.isSuccessful) null else resp.body?.string() }
        } finally {
            synchronized(this) { if (playlistCall === call) playlistCall = null }
        }
    }

    @Synchronized
    fun stop() {
        cancelWindow()
        streamJob?.cancel()
        streamJob = null
        playlistCall?.cancel()
        playlistCall = null
        activePlaylistUrl = ""
        segments = emptyList()
        inFlightUrls.clear()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        internal const val WIFI_TARGET_PREFETCH_MS = 45_000L
        internal const val WIFI_MAX_SEGMENTS = 10
        internal const val METERED_TARGET_PREFETCH_MS = 25_000L
        internal const val METERED_MAX_SEGMENTS = 5

        internal fun parseM3u8Playlist(baseUrl: String, body: String): ParsedM3u8 {
            val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

            // Detect Master Playlist (#EXT-X-STREAM-INF) and pick highest bandwidth variant.
            var bestBandwidth = -1L
            var bestVariantUrl: String? = null
            var pendingBandwidth: Long? = null
            for (line in lines) {
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val bwMatch = Regex("BANDWIDTH=(\\d+)").find(line)
                    pendingBandwidth = bwMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                } else if (pendingBandwidth != null && !line.startsWith("#")) {
                    val resolved = resolveUrl(baseUrl, line)
                    if (pendingBandwidth > bestBandwidth) {
                        bestBandwidth = pendingBandwidth
                        bestVariantUrl = resolved
                    }
                    pendingBandwidth = null
                }
            }
            if (bestVariantUrl != null) {
                return ParsedM3u8.Master(bestVariantUrl)
            }

            // Parse Media Playlist (#EXTINF:<seconds>,)
            val result = ArrayList<HlsSegmentEntry>()
            var pendingDurationMs: Long? = null
            var runningStartMs = 0L
            for (line in lines) {
                if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                    val rawNum = line.substringAfter(":").substringBefore(",").trim()
                    val sec = rawNum.toDoubleOrNull() ?: 4.0
                    pendingDurationMs = (sec * 1000.0).toLong().coerceAtLeast(500L)
                } else if (!line.startsWith("#") && pendingDurationMs != null) {
                    val segUrl = resolveUrl(baseUrl, line)
                    result.add(
                        HlsSegmentEntry(
                            index = result.size,
                            url = segUrl,
                            startTimeMs = runningStartMs,
                            durationMs = pendingDurationMs,
                        ),
                    )
                    runningStartMs += pendingDurationMs
                    pendingDurationMs = null
                }
            }
            return ParsedM3u8.Media(result)
        }

        internal fun selectPrefetchWindow(
            segments: List<HlsSegmentEntry>,
            positionMs: Long,
            isMetered: Boolean,
        ): List<HlsSegmentEntry> {
            if (segments.size <= 1) return emptyList()
            val pos = positionMs.coerceAtLeast(0L)

            // Locate the segment currently being played so we skip it (avoiding CacheDataSource lock contention).
            var currentIdx = 0
            for (i in segments.indices) {
                val seg = segments[i]
                if (pos < seg.startTimeMs + seg.durationMs) {
                    currentIdx = i
                    break
                }
                currentIdx = i
            }

            val targetDurationMs = if (isMetered) METERED_TARGET_PREFETCH_MS else WIFI_TARGET_PREFETCH_MS
            val maxSegments = if (isMetered) METERED_MAX_SEGMENTS else WIFI_MAX_SEGMENTS

            // Skip both N (currently playing) and N+1 (next up for ExoPlayer) to avoid any read/write contention.
            val selected = ArrayList<HlsSegmentEntry>(maxSegments)
            var accumulatedMs = 0L
            for (i in (currentIdx + 2) until segments.size) {
                val seg = segments[i]
                selected.add(seg)
                accumulatedMs += seg.durationMs
                if (selected.size >= maxSegments || accumulatedMs >= targetDurationMs) {
                    break
                }
            }
            return selected
        }

        internal fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
            if (relativeOrAbsolute.startsWith("http://", ignoreCase = true) ||
                relativeOrAbsolute.startsWith("https://", ignoreCase = true)
            ) {
                return relativeOrAbsolute
            }
            return runCatching {
                URI(baseUrl).resolve(relativeOrAbsolute).toString()
            }.getOrDefault(relativeOrAbsolute)
        }
    }
}
