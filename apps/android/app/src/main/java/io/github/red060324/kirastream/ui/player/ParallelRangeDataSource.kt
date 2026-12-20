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
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal class RangeFailure(val code: Int) : IOException("Invalid media range (HTTP $code)")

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
    @Volatile private var session: Session? = null
    private var started = false

    private inner class Session(val url: String, val start: Long, val headers: Map<String,String>) {
        private val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val chunks = mutableMapOf<Long, Deferred<ByteArray>>()
        @Volatile private var foreground: Part? = null
        private var strongTag: String? = null
        private var total = -1L
        var length = -1L
        var cursor = 0L
        @Volatile private var failure: IOException? = null
        @Volatile private var closed = false

        fun checkActive() {
            failure?.let { throw it }
            if (closed) throw IOException("Range closed")
        }

        private inner class Part(private val request: okhttp3.Call, val response: Response, val size: Long) : Closeable {
            private val stream = response.body!!.byteStream()
            private var remaining = size
            val complete get() = remaining == 0L

            fun read(buffer: ByteArray, offset: Int, limit: Int): Int {
                val max = if (remaining < 0) limit else minOf(limit.toLong(), remaining).toInt()
                val count = stream.read(buffer, offset, max)
                if (count < 0 && length < 0 && size < 0) return C.RESULT_END_OF_INPUT
                if (count <= 0) throw EOFException("Incomplete media response")
                if (remaining >= 0) remaining -= count
                // Fixed-length bodies are already bounded by HTTP framing.
                if (complete && response.body!!.contentLength() < 0 && stream.read() != -1) {
                    throw RangeFailure(response.code)
                }
                checkActive()
                return count
            }

            override fun close() {
                if (calls.remove(request)) response.close()
            }
        }

        private fun call(from: Long, to: Long): okhttp3.Call {
            val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            headers.forEach { (k,v) -> if (v.isNotBlank()) builder.header(k,v) }
            val call = httpClient.newCall(builder.header("Range", "bytes=$from-$to")
                .header("Accept-Encoding","identity").build())
            calls.add(call)
            if (closed) call.cancel()
            return call
        }

        // The first response fixes the resource size. All workers share the same validator.
        @Synchronized
        private fun verify(resp: Response, from: Long, to: Long): Long {
            val parts = range.matchEntire(resp.header("Content-Range").orEmpty())?.groupValues
                ?: throw RangeFailure(resp.code)
            val size = parts[3].toLongOrNull() ?: throw RangeFailure(resp.code)
            val end = parts[2].toLongOrNull() ?: throw RangeFailure(resp.code)
            if (resp.code != 206 || parts[1].toLongOrNull() != from || end !in from..to ||
                end >= size || (total >= 0 && total != size)) throw RangeFailure(resp.code)
            val count = end - from + 1
            val declared = resp.body!!.contentLength()
            if ((declared >= 0 && declared != count) ||
                resp.headers("Content-Length").any { it.toLongOrNull() != count }) throw RangeFailure(resp.code)
            resp.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }?.let { tag ->
                if (strongTag != null && strongTag != tag) throw RangeFailure(resp.code)
                strongTag = tag
            }
            if (total < 0) total = size
            return count
        }

        private fun fetch(from: Long, to: Long): Part {
            checkActive()
            val request = call(from, to)
            try {
                val resp = request.execute()
                try {
                    checkActive()
                    val body = resp.body ?: throw IOException("Empty media response")
                    val count = if (from == 0L && resp.code == 200) body.contentLength()
                        else verify(resp, from, to)
                    return Part(request, resp, count)
                } catch (e: Exception) {
                    resp.close()
                    throw e
                }
            } catch (e: Exception) {
                calls.remove(request)
                throw e
            }
        }

        private fun openForeground(from: Long, to: Long): Part {
            val part = fetch(from, to)
            foreground = part
            if (closed) part.close()
            checkActive()
            PlaybackTrace.response(part.response.code)
            return part
        }

        fun open(requestedLen: Long): Long {
            if (requestedLen == 0L) return 0L.also { length = 0 }
            val limit = if (requestedLen < 0) Long.MAX_VALUE else requestedLen
            val span = minOf(chunkSizeBytes - 1L, limit - 1, Long.MAX_VALUE - start)
            val first = openForeground(start, start + span)
            length = if (total >= 0) total - start else first.size
            if (requestedLen >= 0) length = if (length < 0) requestedLen else minOf(requestedLen, length)
            if (total >= 0) schedule(0)
            return length
        }

        private fun fill(from: Long, size: Int): ByteArray {
            val bytes = ByteArray(size)
            var filled = 0
            while (filled < size) {
                fetch(from + filled, from + (size - 1)).use { part ->
                    while (!part.complete) filled += part.read(bytes, filled, size - filled)
                    onBytesDownloaded(part.size)
                }
            }
            return bytes
        }

        private fun schedule(index: Long) {
            for (ahead in 0 until windowChunks) {
                val i = index + ahead
                if (i == 0L) continue
                if (i > (length - 1) / chunkSizeBytes) break
                val offset = i * chunkSizeBytes
                chunks.getOrPut(i) {
                    scope.async {
                        try {
                            fill(start + offset, minOf(chunkSizeBytes.toLong(), length - offset).toInt())
                        } catch (e: IOException) {
                            if (!closed) {
                                failure = e
                                this@Session.cancel()
                            }
                            throw e
                        }
                    }
                }
            }
        }

        // Stream the first logical chunk immediately, continuing only after a complete partial body.
        fun read(buffer: ByteArray, offset: Int, maxRead: Int): Int {
            checkActive()
            val idx = cursor / chunkSizeBytes
            if (idx == 0L || total < 0) {
                val part = foreground ?: openForeground(start + cursor, start + minOf(length, chunkSizeBytes.toLong()) - 1)
                val count = part.read(buffer, offset, maxRead)
                if (count == C.RESULT_END_OF_INPUT) return count
                if (part.complete) {
                    part.close()
                    foreground = null
                }
                PlaybackTrace.bytes()
                onBytesDownloaded(count.toLong())
                return count
            }
            schedule(idx)
            val chunk = try { runBlocking { chunks.getValue(idx).await() } }
                catch (e: Exception) { throw IOException("Range read interrupted", e) }
            checkActive()
            val pos = (cursor % chunkSizeBytes).toInt()
            val count = minOf(maxRead, chunk.size - pos)
            chunk.copyInto(buffer, offset, pos, pos + count)
            if (pos + count == chunk.size) chunks.remove(idx)
            return count
        }

        fun abort(error: Exception): Nothing {
            val interrupted = closed
            cancel()
            throw failure ?: if (interrupted) IOException("Range closed", error) else error
        }

        fun cancel() {
            closed = true
            scope.cancel()
            calls.forEach { it.cancel() }
            foreground?.close()
        }
    }

    override fun getUri(): Uri? = currentUri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentUri = dataSpec.uri
        val len = openUrl(dataSpec.uri.toString(), dataSpec.position, dataSpec.length, dataSpec.httpRequestHeaders)
        transferStarted(dataSpec)
        started = true
        return len
    }

    internal fun openUrl(url: String, startPos: Long = 0L, requestedLen: Long = -1L,
                         extraHeaders: Map<String,String> = emptyMap()): Long {
        require(startPos >= 0 && requestedLen >= -1 && chunkSizeBytes > 0 && windowChunks > 0)
        session?.cancel()
        val s = Session(url,startPos,defaultHeaders + extraHeaders)
        session = s
        try {
            return s.open(requestedLen)
        } catch (e: Exception) {
            s.abort(e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val s = session ?: return C.RESULT_END_OF_INPUT
        if (s.length >= 0 && s.cursor >= s.length) return C.RESULT_END_OF_INPUT
        val maxRead = minOf(length.toLong(), if (s.length < 0) Long.MAX_VALUE else s.length-s.cursor).toInt()
        val n = try {
            s.read(buffer, offset, maxRead).also { s.checkActive() }
        } catch (e: Exception) {
            s.abort(e)
        }
        if (n == C.RESULT_END_OF_INPUT) return n
        s.cursor += n
        if (started) bytesTransferred(n)
        return n
    }

    override fun close() {
        session?.cancel()
        session = null
        currentUri = null
        if (started) { started = false; transferEnded() }
    }

    companion object {
        private val range = Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+)""",RegexOption.IGNORE_CASE)
        const val DEFAULT_CHUNK_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB per Range chunk
        const val DEFAULT_WINDOW_CHUNKS = 3 // 3 concurrent chunks = 6 MB max RAM window

        internal fun parseTotalLength(contentRange: String): Long {
            val slashIdx = contentRange.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx + 1 >= contentRange.length) return -1L
            return contentRange.substring(slashIdx + 1).trim().toLongOrNull() ?: -1L
        }
    }
}
