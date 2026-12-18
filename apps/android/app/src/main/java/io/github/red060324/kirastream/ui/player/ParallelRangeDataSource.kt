package io.github.red060324.kirastream.ui.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 3-way parallel HTTP Range chunk prefetcher for progressive single-file `.mp4` streams.
 *
 * Breaks through per-connection CDN throttling (300-500 KB/s) common on free anime hosts:
 * - Maintains a bounded 3-chunk (3 x 2MB = 6MB max) in-memory sliding window ahead of the read cursor.
 * - On seek, ExoPlayer calls close() + open(newPosition), immediately cancelling old chunk jobs and
 *   starting Range reads directly at the seek offset without downloading intermediate bytes.
 * - Seamlessly falls back to single-stream reading if the origin server does not support HTTP 206 Range.
 */
@OptIn(UnstableApi::class)
class ParallelRangeDataSource(
    private val httpClient: OkHttpClient,
    private val userAgent: String,
    private val defaultHeaders: Map<String, String> = emptyMap(),
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    private val windowChunks: Int = DEFAULT_WINDOW_CHUNKS,
    private val onBytesDownloaded: (Long) -> Unit = { KiraMediaCache.recordDownloadedBytes(it) },
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val httpClient: OkHttpClient,
        private val userAgent: String,
        private val defaultHeaders: Map<String, String> = emptyMap(),
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = ParallelRangeDataSource(
            httpClient = httpClient,
            userAgent = userAgent,
            defaultHeaders = defaultHeaders,
        )
    }

    private var currentUri: Uri? = null
    private var currentUrl: String = ""
    private var requestHeaders: Map<String, String> = emptyMap()

    // Fallback single-stream state (when server returns 200 instead of 206)
    private var fallbackResponse: Response? = null
    private var fallbackStream: InputStream? = null

    // Parallel Range state
    private var parallelMode: Boolean = false
    private var baseOffset: Long = 0L
    private var readCursor: Long = 0L
    private var endOffsetExclusive: Long = C.LENGTH_UNSET.toLong()
    private var totalResourceLength: Long = C.LENGTH_UNSET.toLong()
    private var activeScope: CoroutineScope? = null
    private val chunkDeferreds = ConcurrentHashMap<Int, Deferred<ByteArray>>()

    override fun getUri(): Uri? = currentUri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentUri = dataSpec.uri
        val len = openUrl(
            url = dataSpec.uri.toString(),
            startPos = dataSpec.position.coerceAtLeast(0L),
            requestedLen = dataSpec.length,
            extraHeaders = dataSpec.httpRequestHeaders,
        )
        transferStarted(dataSpec)
        return len
    }

    internal fun openUrl(
        url: String,
        startPos: Long = 0L,
        requestedLen: Long = C.LENGTH_UNSET.toLong(),
        extraHeaders: Map<String, String> = emptyMap(),
    ): Long {
        currentUrl = url
        val merged = LinkedHashMap<String, String>(defaultHeaders.size + extraHeaders.size)
        merged.putAll(defaultHeaders)
        merged.putAll(extraHeaders)
        requestHeaders = merged

        val firstChunkEnd = if (requestedLen != C.LENGTH_UNSET.toLong() && requestedLen < chunkSizeBytes) {
            startPos + requestedLen - 1L
        } else {
            startPos + chunkSizeBytes - 1L
        }

        val probeReq = buildRangeRequest(currentUrl, startPos, firstChunkEnd)
        val probeResp = try {
            httpClient.newCall(probeReq).execute()
        } catch (e: IOException) {
            throw e
        }

        if (probeResp.code == 206) {
            val contentRange = probeResp.header("Content-Range").orEmpty()
            val totalLen = parseTotalLength(contentRange)
            val firstBytes = probeResp.use { resp ->
                resp.body?.bytes() ?: ByteArray(0)
            }
            if (firstBytes.isNotEmpty()) {
                onBytesDownloaded(firstBytes.size.toLong())
            }

            if (totalLen > 0L) {
                parallelMode = true
                baseOffset = startPos
                readCursor = startPos
                totalResourceLength = totalLen
                val remaining = (totalLen - startPos).coerceAtLeast(0L)
                val effectiveLen = if (requestedLen != C.LENGTH_UNSET.toLong()) {
                    minOf(requestedLen, remaining)
                } else {
                    remaining
                }
                endOffsetExclusive = startPos + effectiveLen

                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                activeScope = scope
                chunkDeferreds.clear()
                chunkDeferreds[0] = scope.async { firstBytes }
                scheduleWindowLocked(0)
                return effectiveLen
            } else {
                // 206 without parseable total length: serve the bytes we already read via fallback stream
                parallelMode = false
                fallbackStream = firstBytes.inputStream()
                return firstBytes.size.toLong()
            }
        }

        if (probeResp.isSuccessful) {
            // Origin returned 200 OK (does not support Range) -> stream directly without overhead
            parallelMode = false
            fallbackResponse = probeResp
            fallbackStream = probeResp.body?.byteStream()
            return probeResp.body?.contentLength() ?: C.LENGTH_UNSET.toLong()
        }

        val code = probeResp.code
        probeResp.close()
        throw IOException("Unexpected HTTP status $code for $currentUrl")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!parallelMode) {
            val stream = fallbackStream ?: return C.RESULT_END_OF_INPUT
            val n = stream.read(buffer, offset, length)
            if (n == -1) return C.RESULT_END_OF_INPUT
            bytesTransferred(n)
            onBytesDownloaded(n.toLong())
            return n
        }

        if (readCursor >= endOffsetExclusive) {
            return C.RESULT_END_OF_INPUT
        }

        val relOffset = readCursor - baseOffset
        val chunkIndex = (relOffset / chunkSizeBytes).toInt()
        val offsetInChunk = (relOffset % chunkSizeBytes).toInt()

        scheduleWindowLocked(chunkIndex)
        val deferred = chunkDeferreds[chunkIndex] ?: return C.RESULT_END_OF_INPUT
        val chunkBytes = try {
            runBlocking { deferred.await() }
        } catch (e: Exception) {
            throw (e as? IOException) ?: IOException("Parallel range chunk #$chunkIndex failed", e)
        }

        if (offsetInChunk >= chunkBytes.size) {
            return C.RESULT_END_OF_INPUT
        }

        val maxByEnd = (endOffsetExclusive - readCursor).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val available = chunkBytes.size - offsetInChunk
        val toCopy = minOf(length, available, maxByEnd)
        System.arraycopy(chunkBytes, offsetInChunk, buffer, offset, toCopy)
        readCursor += toCopy
        bytesTransferred(toCopy)

        // Evict fully consumed chunk immediately to keep memory strictly bounded
        if (offsetInChunk + toCopy >= chunkBytes.size) {
            chunkDeferreds.remove(chunkIndex)
            scheduleWindowLocked(chunkIndex + 1)
        }
        return toCopy
    }

    override fun close() {
        val wasOpen = currentUri != null
        activeScope?.cancel()
        activeScope = null
        chunkDeferreds.clear()
        runCatching { fallbackStream?.close() }
        runCatching { fallbackResponse?.close() }
        fallbackStream = null
        fallbackResponse = null
        parallelMode = false
        currentUri = null
        if (wasOpen) {
            transferEnded()
        }
    }

    private fun scheduleWindowLocked(currentChunkIndex: Int) {
        val scope = activeScope ?: return
        for (i in 0 until windowChunks) {
            val idx = currentChunkIndex + i
            val chunkStart = baseOffset + idx.toLong() * chunkSizeBytes
            if (chunkStart >= endOffsetExclusive) break
            val chunkEnd = minOf(chunkStart + chunkSizeBytes - 1L, endOffsetExclusive - 1L)
            chunkDeferreds.computeIfAbsent(idx) {
                scope.async {
                    fetchRangeChunk(chunkStart, chunkEnd)
                }
            }
        }
    }

    private fun fetchRangeChunk(start: Long, end: Long): ByteArray {
        var lastError: IOException? = null
        repeat(2) {
            val req = buildRangeRequest(currentUrl, start, end)
            try {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("Range HTTP ${resp.code} for bytes=$start-$end")
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (bytes.isNotEmpty()) {
                        onBytesDownloaded(bytes.size.toLong())
                    }
                    return bytes
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Range fetch failed for bytes=$start-$end")
    }

    private fun buildRangeRequest(url: String, start: Long, end: Long): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
            .header("User-Agent", userAgent)
        for ((k, v) in requestHeaders) {
            if (!k.equals("Range", ignoreCase = true) && !k.equals("User-Agent", ignoreCase = true)) {
                builder.header(k, v)
            }
        }
        return builder.build()
    }

    private fun buildMergedHeaders(dataSpec: DataSpec): Map<String, String> {
        val merged = LinkedHashMap<String, String>(defaultHeaders.size + dataSpec.httpRequestHeaders.size)
        merged.putAll(defaultHeaders)
        merged.putAll(dataSpec.httpRequestHeaders)
        return merged
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB per Range chunk
        const val DEFAULT_WINDOW_CHUNKS = 3 // 3 concurrent chunks = 6 MB max RAM window

        internal fun parseTotalLength(contentRange: String): Long {
            val slashIdx = contentRange.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx + 1 >= contentRange.length) return -1L
            return contentRange.substring(slashIdx + 1).trim().toLongOrNull() ?: -1L
        }
    }
}
