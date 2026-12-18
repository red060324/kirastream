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
        val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val chunks = mutableMapOf<Long, Deferred<ByteArray>>()
        @Volatile var response: Response? = null
        var first: InputStream? = null
        var total = -1L
        var length = -1L
        var cursor = 0L
        @Volatile var closed = false

        fun call(from: Long, to: Long): okhttp3.Call {
            val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            headers.forEach { (k,v) -> if (v.isNotBlank()) builder.header(k,v) }
            val call = httpClient.newCall(builder.header("Range", "bytes=$from-$to")
                .header("Accept-Encoding","identity").build())
            calls.add(call)
            if (closed) call.cancel()
            return call
        }

        fun verify(resp: Response, from: Long, to: Long): Long {
            val parts = range.matchEntire(resp.header("Content-Range").orEmpty())?.groupValues
                ?: throw RangeFailure(resp.code)
            val size = parts[3].toLongOrNull() ?: throw RangeFailure(resp.code)
            val end = minOf(to, size - 1)
            val declared = resp.body?.contentLength() ?: -1
            if (resp.code != 206 || from >= size || parts[1].toLongOrNull() != from ||
                parts[2].toLongOrNull() != end || (total >= 0 && total != size) ||
                (declared >= 0 && declared != end-from+1)) throw RangeFailure(resp.code)
            return size
        }

        fun schedule(index: Long) {
            for (i in maxOf(index,1L) until index+windowChunks) {
                val from = start + i * chunkSizeBytes
                if (from >= start+length) break
                val to = minOf(from+chunkSizeBytes-1,start+length-1)
                chunks.getOrPut(i) {
                    scope.async {
                        val request = call(from,to)
                        try {
                            request.execute().use { resp ->
                                verify(resp,from,to)
                                val bytes = ByteArray((to-from+1).toInt())
                                java.io.DataInputStream(resp.body!!.byteStream()).readFully(bytes)
                                onBytesDownloaded(bytes.size.toLong())
                                bytes
                            }
                        } finally { calls.remove(request) }
                    }
                }
            }
        }

        fun cancel() {
            closed = true
            scope.cancel()
            calls.forEach { it.cancel() }
            response?.close()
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
        if (requestedLen == 0L) return 0L.also { s.length = 0 }
        val end = startPos + minOf(chunkSizeBytes.toLong(), if (requestedLen < 0) Long.MAX_VALUE else requestedLen) - 1
        try {
            val resp = s.call(startPos,end).execute()
            PlaybackTrace.response(resp.code)
            s.response = resp
            if (s.closed) throw IOException("Range closed")
            val body = resp.body ?: throw IOException("Empty media response")
            when {
                resp.code == 206 -> {
                    s.total = s.verify(resp,startPos,end)
                    s.length = s.total - startPos
                }
                resp.code == 200 && startPos == 0L -> s.length = body.contentLength()
                else -> throw RangeFailure(resp.code)
            }
            if (requestedLen >= 0) s.length = if (s.length < 0) requestedLen else minOf(requestedLen,s.length)
            s.first = body.byteStream()
            if (s.total > 0) s.schedule(0)
            return s.length
        } catch (e: Exception) {
            s.cancel()
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val s = session ?: return C.RESULT_END_OF_INPUT
        if (s.length >= 0 && s.cursor >= s.length) return C.RESULT_END_OF_INPUT
        val maxRead = minOf(length.toLong(), if (s.length < 0) Long.MAX_VALUE else s.length-s.cursor).toInt()
        val idx = s.cursor / chunkSizeBytes
        val n = if (idx == 0L || s.total < 0) {
            val count = s.first!!.read(buffer,offset,if (s.total < 0) maxRead else minOf(maxRead,chunkSizeBytes-s.cursor.toInt()))
            if (count < 0) {
                if (s.length >= 0) throw java.io.EOFException("Truncated initial range")
                return C.RESULT_END_OF_INPUT
            }
            PlaybackTrace.bytes()
            onBytesDownloaded(count.toLong())
            count
        } else {
            s.schedule(idx)
            val chunk = try { runBlocking { s.chunks.getValue(idx).await() } }
                catch (e: Exception) { throw IOException("Range read interrupted",e) }
            val pos = (s.cursor % chunkSizeBytes).toInt()
            val count = minOf(maxRead, chunk.size-pos)
            chunk.copyInto(buffer,offset,pos,pos+count)
            if (pos+count == chunk.size) s.chunks.remove(idx)
            count
        }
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
