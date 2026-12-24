package io.github.red060324.kirastream.data.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.provider.AudioResponseGuard
import kotlinx.coroutines.runBlocking
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response

internal class MusicHoleException : IOException("缺失分段解析失败")
class MusicStreamHttpException(val statusCode: Int) : IOException("HTTP $statusCode")
class MusicStreamVersionException : IOException("音频版本或范围不匹配")
class MusicStreamNonAudioException(reason: String = "音源返回非音频内容") : IOException(reason)

/** Only random resource keys reach SimpleCache. Each factory pins one representation across seeks. */
@OptIn(UnstableApi::class)
class MusicStreamCache(private val cache: Cache?, client: OkHttpClient) {
    private val http = client.newBuilder().followRedirects(false).cache(null)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES).build()
    private val index = LinkedHashMap<String, Entry>()

    private class Entry(@Volatile var deadline: Long?) {
        fun authorized() = deadline?.let { it > System.currentTimeMillis() } ?: true
        @Volatile var reusableRequest: MusicStreamRequest? = null
        val key = "music-v2-" + UUID.randomUUID()
        @Volatile var version: MusicStreamVersion? = null
        // A retry may start at the last byte delivered even after an early close.
        @Volatile var deliveredEnd = -1L
        @Volatile var confirmed = false
        @Volatile var invalid = false
        @Volatile var noStore = false
    }

    @Synchronized fun invalidate(identity: String) {
        index.remove(identity)?.invalid = true
    }

    @Synchronized fun clear() {
        index.values.forEach { it.invalid = true }
        index.clear()
    }

    @Synchronized fun confirmAudio(identity: String) {
        index[identity]?.confirmed = true
    }

    @Synchronized fun allowsLinkReuse(identity: String): Boolean = index[identity]?.noStore != true

    @Synchronized private fun fresh(identity: String): Entry? =
        index[identity]?.takeIf { !it.invalid && it.authorized() && it.version?.fresh() == true }

    fun lookup(identity: String): String? {
        val entry = fresh(identity) ?: return null
        val total = entry.version?.total ?: return null
        return entry.key.takeIf { entry.confirmed && cache?.isCached(it, 0, total) == true }
    }

    fun hasPrefix(identity: String): Boolean {
        val entry = fresh(identity) ?: return false
        return entry.confirmed && cache?.isCached(entry.key, 0, 1) == true
    }

    @Synchronized private fun bind(identity: String, request: MusicStreamRequest, expires: Long?): Entry {
        val existing = fresh(identity)
        if (existing != null && (request.uri.isEmpty() || existing.reusableRequest == request)) {
            if (expires != null) existing.deadline = minOf(existing.deadline ?: Long.MAX_VALUE, expires)
            return existing
        }
        val entry = Entry(expires)
        if (request.uri.isEmpty()) return entry
        index[identity] = entry
        if (index.size > 128) index.remove(index.keys.first())
        return entry
    }

    fun factory(
        identity: String, uri: String, headers: Map<String, String>, expires: Long? = null,
        onHole: (suspend () -> ResolvedAudioStream)? = null,
    ): DataSource.Factory {
        val request = MusicStreamRequest(uri, headers.toMap())
        val entry = bind(identity, request, expires)
        // One lazy resolution per MediaSource, including reopens after a seek. Media3's
        // interruptible loader thread is the only synchronous boundary here.
        val resolved = lazy {
            val stream = try {
                runBlocking { requireNotNull(onHole).invoke() }
            } catch (_: Exception) {
                throw MusicHoleException()
            }
            stream.expiresAtEpochMs?.let { entry.deadline = minOf(entry.deadline ?: Long.MAX_VALUE, it) }
            MusicStreamRequest(stream.url, stream.headers.toMap())
        }
        return DataSource.Factory { Source(entry, request, resolved.takeIf { onHole != null }) }
    }

    suspend fun preload(identity: String, uri: String, headers: Map<String, String>, expires: Long? = null) {
        if (cache == null || uri.isEmpty() || lookup(identity) != null) return
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val request = MusicStreamRequest(uri, headers.toMap())
                val entry = bind(identity, request, expires)
                val source = Source(entry, request)
                continuation.invokeOnCancellation { source.cancel() }
                continuation.resumeWith(runCatching {
                    try {
                        val spec = DataSpec.Builder().setUri("music://preload").setLength(512L * 1024).build()
                        source.open(spec)
                        val bytes = ByteArray(8192)
                        while (continuation.isActive && entry.version?.fresh() == true &&
                            source.read(bytes, 0, bytes.size) > 0) {
                            // The bounded DataSpec includes any already cached prefix.
                        }
                    } finally {
                        source.close()
                    }
                })
            }
        }
    }

    private inner class Source(
        private val entry: Entry, private val request: MusicStreamRequest,
        private val fallback: Lazy<MusicStreamRequest>? = null,
    ) : BaseDataSource(request.uri.isNotEmpty() || fallback != null) {
        private val localOnly = request.uri.isEmpty()
        private var position = 0L
        private var limit = Long.MAX_VALUE
        private var segmentEnd = 0L
        private var responseEnd = 0L
        private var stream: InputStream? = null
        private var response: Response? = null
        private var writer: SpanWriter? = null
        private var opened = false
        @Volatile private var cancelled = false
        @Volatile private var call: Call? = null

        fun cancel() {
            cancelled = true
            call?.cancel()
        }

        override fun getUri(): Uri? = if (opened) Uri.parse("music://stream") else null

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            position = dataSpec.position
            limit = if (dataSpec.length < 0) Long.MAX_VALUE else position + dataSpec.length
            entry.version?.let { limit = minOf(limit, it.total) }
            if (localOnly && (!entry.confirmed || entry.version?.fresh() != true)) mismatch()
            if (position > limit) mismatch()
            if (position < limit) next()
            opened = true
            transferStarted(dataSpec)
            return if (limit == Long.MAX_VALUE) -1 else limit - position
        }

        private fun mismatch(): Nothing {
            entry.invalid = true
            throw MusicStreamVersionException()
        }

        private fun next() {
            if (cancelled) throw IOException("已取消")
            if (!entry.authorized()) mismatch()
            val known = entry.version
            if (known != null && known.etag == null && position == entry.deliveredEnd) mismatch()
            var end = limit
            if (cache != null && known?.fresh() == true && !entry.invalid) {
                val size = cache.getCachedLength(entry.key, position, limit - position)
                if (size > 0) {
                    val span = cache.startReadWriteNonBlocking(entry.key, position, size)
                    if (span?.isCached == true) {
                        val file = span.file ?: mismatch()
                        try {
                            stream = file.inputStream().apply { channel.position(position - span.position) }
                            segmentEnd = minOf(limit, span.position + span.length)
                            return
                        } catch (_: IOException) {
                            // Evicted after lookup. The validated network path can fill this hole.
                        }
                    } else if (span != null) cache.releaseHoleSpan(span)
                } else end = position - size
            }
            val upstream = if (localOnly) fallback?.value ?: mismatch() else request
            if (localOnly && (entry.invalid || !entry.authorized() || entry.reusableRequest != upstream)) mismatch()
            val reply = upstream.execute(http, position, end, known?.etag) {
                call = it
                if (cancelled) it.cancel()
            }
            response = reply
            // Until validated, the entire response is unread. Cancel it on rejection.
            responseEnd = Long.MAX_VALUE
            if (reply.cacheControl.noStore) entry.noStore = true
            if (known != null && reply.code == 200 && end != Long.MAX_VALUE) mismatch()
            val part = try {
                reply.inspectMusicRange(position, end, upstream)
            } catch (_: MusicStreamVersionException) {
                mismatch()
            }
            if (part.end < minOf(limit, part.total) && part.etag == null) mismatch()
            val bodyStream: InputStream = if (position == 0L && AudioResponseGuard.requiresMagicSniff(reply.header("Content-Type"))) {
                val pushback = PushbackInputStream(reply.body!!.byteStream(), AudioResponseGuard.MAX_MAGIC_SNIFF_BYTES)
                val maxProbe = minOf(AudioResponseGuard.MAX_MAGIC_SNIFF_BYTES.toLong(), part.end - position).toInt()
                val probeBuf = ByteArray(maxProbe.coerceAtLeast(0))
                var readTotal = 0
                while (readTotal < probeBuf.size) {
                    val n = pushback.read(probeBuf, readTotal, probeBuf.size - readTotal)
                    if (n < 0) break
                    readTotal += n
                }
                if (readTotal > 0 && AudioResponseGuard.isTextPayloadSignature(probeBuf, readTotal)) {
                    call?.cancel()
                    runCatching { reply.close() }
                    response = null
                    entry.invalid = true
                    throw MusicStreamNonAudioException("音源返回非音频内容")
                }
                if (readTotal > 0) {
                    pushback.unread(probeBuf, 0, readTotal)
                }
                pushback
            } else {
                reply.body!!.byteStream()
            }
            synchronized(entry) {
                val current = entry.version
                if (current != null && !current.matches(part)) {
                    if (position == entry.deliveredEnd || !current.permitsIndependentSeek(part)) mismatch()
                }
                if (current == null || part.until < current.until) {
                    entry.reusableRequest = upstream.takeIf { part.fresh() }
                    entry.version = part
                }
            }
            limit = minOf(limit, part.total)
            responseEnd = part.end
            segmentEnd = minOf(limit, part.end)
            stream = bodyStream
            if (cache != null && !entry.invalid && entry.version?.fresh() == true) {
                writer = SpanWriter.create(cache, entry.key, position, segmentEnd - position)
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= limit) return -1
            if (stream == null) next()
            val count = try {
                stream!!.read(buffer, offset, minOf(length.toLong(), segmentEnd - position).toInt())
            } catch (failure: IOException) {
                writer?.discard()
                if (response == null) mismatch()
                throw failure
            }
            if (count < 0) {
                if (segmentEnd == Long.MAX_VALUE) return -1
                writer?.discard()
                if (response == null) mismatch()
                throw EOFException("音频分段提前结束")
            }
            writer?.write(buffer, offset, count)
            position += count
            entry.deliveredEnd = position
            bytesTransferred(count)
            if (position == segmentEnd) finishPart()
            return count
        }

        private fun finishPart() {
            if (entry.invalid) writer?.discard()
            writer?.close()
            writer = null
            val input = stream
            stream = null
            val reply = response
            // OkHttp may otherwise drain an ignored Range past the prefetch budget on close.
            if (reply != null && position < responseEnd) {
                call?.cancel()
            }
            response = null
            call = null
            if (reply != null) reply.close() else input?.close()
        }

        override fun close() {
            try {
                finishPart()
            } finally {
                if (opened) transferEnded()
                opened = false
            }
        }
    }
}

/** Cache failures must not interrupt a healthy upstream. Never block foreground reads on a writer. */
@OptIn(UnstableApi::class)
private class SpanWriter(private val cache: Cache, private val hole: CacheSpan, private val file: File) {
    private val output = file.outputStream().buffered()
    private var failed = false
    private var written = 0L

    fun discard() { failed = true }

    fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (failed) return
        try {
            output.write(buffer, offset, length)
            written += length
        } catch (_: IOException) {
            discard()
        }
    }

    fun close() {
        try {
            output.close()
            if (!failed && written > 0) cache.commitFile(file, written) else file.delete()
        } catch (_: IOException) {
            file.delete()
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    companion object {
        fun create(cache: Cache, key: String, offset: Long, length: Long): SpanWriter? {
            return try {
                val span = cache.startReadWriteNonBlocking(key, offset, length) ?: return null
                if (span.isCached) return null
                try {
                    SpanWriter(cache, span, cache.startFile(key, offset, length))
                } catch (failure: IOException) {
                    cache.releaseHoleSpan(span)
                    null
                }
            } catch (_: IOException) {
                null
            }
        }
    }
}
