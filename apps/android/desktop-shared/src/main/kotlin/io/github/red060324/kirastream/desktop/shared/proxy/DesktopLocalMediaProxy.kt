package io.github.red060324.kirastream.desktop.shared.proxy

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.provider.AudioResponseGuard
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.StandardSocketOptions
import javax.net.SocketFactory
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Shared JDK 17 NIO (`ServerSocketChannel + Selector`) local loopback media proxy.
 *
 * Security & protocol guarantees:
 * - Binds strictly to `InetAddress.getLoopbackAddress()` (`127.0.0.1:0`).
 * - Constant-time 256-bit `sessionToken` validation on `/stream/<token>/<mediaId>.<ext>`.
 * - Bounded `accessOrder = true` LRU map (4,096 entries) of opaque `<mediaId>` targets.
 * - Upstream OkHttp client enforces `followRedirects(false)` + manual hop checks through
 *   [UpstreamAddressValidator] mounted directly as OkHttp [okhttp3.Dns] (anti-SSRF + anti-DNS-rebinding).
 * - Strips `Cookie` and `Authorization` on cross-origin redirects (`host`/`port`/`https -> http`)
 *   and cross-origin `.m3u8` child URIs.
 * - Recursive `.m3u8` rewriting (`<= 2 MB` cap) for both remote HTTP playlists and registered
 *   local `.m3u8` files (validated via `Path.toRealPath()` against [allowedLocalRoots]), rewriting
 *   segment lines and ALL `#` tag `URI="..."` attributes (`#EXT-X-KEY`, `#EXT-X-MAP`, `#EXT-X-MEDIA`).
 * - Range-aware [DomainStreamCache]: `HEAD`, `416`, never poisons full cache with `Range: bytes=0-1`,
 *   faithful `200 OK` passthrough without forging `206` or `Content-Range`.
 * - Protocol-consistent NIO half-close & backpressure: never mis-cancels valid HTTP/1.1 `shutdownOutput()`
 *   requests on `read() == -1`; decouples blocking OkHttp reads from the `Selector` loop using a bounded
 *   per-connection write queue (`8 x 32 KB` = 256 KB) flushed via `OP_WRITE`; cancels upstream `Call`
 *   deterministically on write `IOException` (`Broken pipe`/RST), `OP_READ` `IOException` (RST), or
 *   upstream `readTimeout`.
 */
class DesktopLocalMediaProxy(
    private val streamCache: DomainStreamCache,
    private val allowedLocalRoots: List<Path> = emptyList(),
    addressValidator: UpstreamAddressValidator? = null,
    upstreamReadTimeoutMs: Long = DEFAULT_UPSTREAM_READ_TIMEOUT_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val logger: (String) -> Unit = {},
    okHttpClientConfigurer: (OkHttpClient.Builder.() -> Unit)? = null,
) : AutoCloseable {

    private sealed interface ProxyTarget {
        val domainId: DomainId
        val extension: String
        val contentType: String
    }

    private data class RemoteTarget(
        override val domainId: DomainId,
        val url: HttpUrl,
        val headers: Map<String, String>,
        val cacheKey: String?,
        override val extension: String,
        override val contentType: String,
    ) : ProxyTarget

    private data class LocalFileTarget(
        override val domainId: DomainId,
        val filePath: Path,
        val headers: Map<String, String>,
        override val extension: String,
        override val contentType: String,
    ) : ProxyTarget

    private val closed = AtomicBoolean(false)
    private val sessionTokenBytes: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val sessionToken: String = sessionTokenBytes.joinToString("") { "%02x".format(it) }
    private val mediaIdSeq = AtomicLong(0L)
    private val totalRequestCount = AtomicLong(0L)
    private val activeUpstreamCalls = AtomicInteger(0)

    private val registryLock = ReentrantLock()
    private val failures = LinkedHashMap<String, ProxyUpstreamFailure>(16, 0.75f, true)

    fun consumeFailure(mediaId: String): ProxyUpstreamFailure? = registryLock.withLock { failures.remove(mediaId) }

    private fun recordFailure(mediaId: String, failure: ProxyUpstreamFailure) = registryLock.withLock {
        if (mediaId in targetRegistry) {
            failures[mediaId] = failure
            if (failures.size > maxEntries) failures.remove(failures.keys.first())
        }
    }

    private val targetRegistry: LinkedHashMap<String, ProxyTarget> =
        object : LinkedHashMap<String, ProxyTarget>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProxyTarget>?): Boolean =
                size > maxEntries
        }

    private val serverChannel: ServerSocketChannel = ServerSocketChannel.open().apply {
        configureBlocking(false)
        bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    }
    private val selector: Selector = Selector.open()

    val bindAddress: InetAddress
        get() = (serverChannel.localAddress as InetSocketAddress).address

    val port: Int
        get() = (serverChannel.localAddress as InetSocketAddress).port

    private val validator: UpstreamAddressValidator =
        addressValidator ?: DefaultUpstreamAddressValidator(proxyPortProvider = { port })

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .apply { okHttpClientConfigurer?.invoke(this) }
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(validator)
        .socketFactory(BoundedReceiveBufferSocketFactory(UPSTREAM_SOCKET_RCVBUF_BYTES))
        .connectTimeout(10_000L, TimeUnit.MILLISECONDS)
        .readTimeout(upstreamReadTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(10_000L, TimeUnit.MILLISECONDS)
        .build()

    private val workers: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "kira-proxy-worker").apply { isDaemon = true }
    }

    private val activeConnections = ConcurrentHashMap.newKeySet<ClientConnection>()
    private val selectorThread: Thread

    init {
        serverChannel.register(selector, SelectionKey.OP_ACCEPT)
        selectorThread = Thread(::runSelectorLoop, "kira-proxy-selector").apply {
            isDaemon = true
            start()
        }
    }

    fun requestCount(): Long = totalRequestCount.get()

    fun activeUpstreamCount(): Int = activeUpstreamCalls.get()

    /**
     * Registers a remote HTTP(S) media URL under an opaque bounded `<mediaId>` and returns
     * the authenticated local loopback URL with canonical extension.
     */
    fun registerRemoteStream(
        domainId: DomainId,
        url: String,
        headers: Map<String, String> = emptyMap(),
        cacheKey: String? = null,
        hintExtension: String? = null,
    ): String {
        val parsed = url.trim().toHttpUrlOrNull()
            ?: throw SsrfBlockedException("无效的媒体 URL")
        validator.validateUrl(parsed, port)
        val ext = canonicalExtension(hintExtension ?: extractExtension(parsed.encodedPath))
        val mime = mimeForExtension(ext)
        val mediaId = nextMediaId()
        registryLock.withLock {
            targetRegistry[mediaId] = RemoteTarget(
                domainId = domainId,
                url = parsed,
                headers = headers.toMap(),
                cacheKey = cacheKey?.takeIf { it.isNotBlank() },
                extension = ext,
                contentType = mime,
            )
        }
        return buildProxyUrl(mediaId, ext)
    }

    /**
     * Registers a local media or temporary sniffed `.m3u8` file after verifying `toRealPath()`
     * containment inside [allowedLocalRoots].
     */
    fun registerLocalFile(
        domainId: DomainId,
        filePath: Path,
        headers: Map<String, String> = emptyMap(),
        hintExtension: String? = null,
    ): String {
        val realPath = UpstreamAddressValidator.validateLocalFile(filePath, allowedLocalRoots)
        val ext = canonicalExtension(hintExtension ?: extractExtension(realPath.fileName.toString()))
        val mime = mimeForExtension(ext)
        val mediaId = nextMediaId()
        registryLock.withLock {
            targetRegistry[mediaId] = LocalFileTarget(
                domainId = domainId,
                filePath = realPath,
                headers = headers.toMap(),
                extension = ext,
                contentType = mime,
            )
        }
        return buildProxyUrl(mediaId, ext)
    }

    fun isRegisteredMediaId(mediaId: String): Boolean = registryLock.withLock {
        targetRegistry.containsKey(mediaId)
    }

    fun redactForLog(raw: String): String {
        var out = raw.replace(sessionToken, "<redacted-token>")
        out = COOKIE_HEADER_REGEX.replace(out, "$1: <redacted>")
        out = SENSITIVE_QUERY_REGEX.replace(out, "$1=<redacted>")
        return out
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        for (conn in activeConnections.toList()) {
            conn.abort()
        }
        activeConnections.clear()
        runCatching { serverChannel.close() }
        runCatching { selector.wakeup() }
        runCatching { selectorThread.join(1_500L) }
        runCatching { selector.close() }
        workers.shutdownNow()
        runCatching { workers.awaitTermination(1_500L, TimeUnit.MILLISECONDS) }
        runCatching { okHttpClient.dispatcher.executorService.shutdown() }
        runCatching { okHttpClient.connectionPool.evictAll() }
        registryLock.withLock {
            failures.clear()
            targetRegistry.clear()
        }
    }

    private fun nextMediaId(): String = "m${mediaIdSeq.incrementAndGet()}"

    private fun buildProxyUrl(mediaId: String, ext: String): String =
        "http://127.0.0.1:$port/stream/$sessionToken/$mediaId.$ext"

    private fun verifyTokenConstantTime(candidate: String): Boolean {
        val a = candidate.toByteArray(Charsets.UTF_8)
        val b = sessionToken.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(a, b)
    }

    // =========================================================================
    // NIO Selector Event Loop
    // =========================================================================

    private fun runSelectorLoop() {
        while (!closed.get()) {
            try {
                selector.select(50L)
                val iter = selector.selectedKeys().iterator()
                while (iter.hasNext()) {
                    val key = iter.next()
                    iter.remove()
                    if (!key.isValid) continue
                    when {
                        key.isAcceptable -> acceptClient()
                        else -> {
                            val conn = key.attachment() as? ClientConnection ?: continue
                            if (key.isValid && key.isReadable) conn.onReadable(key)
                            if (key.isValid && key.isWritable) conn.onWritable(key)
                        }
                    }
                }
                // Apply pending interestOps updates from worker threads
                for (conn in activeConnections) {
                    conn.syncInterestOps()
                }
            } catch (_: Throwable) {
                if (closed.get()) break
            }
        }
    }

    private fun acceptClient() {
        while (!closed.get()) {
            val ch = try {
                serverChannel.accept()
            } catch (_: IOException) {
                null
            } ?: break
            try {
                ch.configureBlocking(false)
                ch.socket().tcpNoDelay = true
                runCatching { ch.setOption(StandardSocketOptions.SO_SNDBUF, CLIENT_SOCKET_SNDBUF_BYTES) }
                val conn = ClientConnection(ch)
                val key = ch.register(selector, SelectionKey.OP_READ, conn)
                conn.selectionKey = key
                activeConnections.add(conn)
            } catch (_: Throwable) {
                runCatching { ch.close() }
            }
        }
    }

    private inner class ClientConnection(
        private val channel: SocketChannel,
    ) {
        @Volatile
        var selectionKey: SelectionKey? = null

        private val headerBuf = ByteArrayOutputStream(1024)
        private val readScratch = ByteBuffer.allocate(4096)
        private val writeQueue = ArrayBlockingQueue<ByteBuffer>(WRITE_QUEUE_SLOTS)
        private var currentWriteBuf: ByteBuffer? = null

        private val requestDispatched = AtomicBoolean(false)
        private val writeFinished = AtomicBoolean(false)
        private val aborted = AtomicBoolean(false)

        @Volatile
        private var activeCall: Call? = null

        @Volatile
        private var workerThread: Thread? = null

        @Volatile
        private var wantWrite: Boolean = false

        fun isAborted(): Boolean = aborted.get()

        fun attachCall(call: Call) {
            activeCall = call
            if (aborted.get()) {
                call.cancel()
            }
        }

        fun onReadable(key: SelectionKey) {
            try {
                readScratch.clear()
                val n = channel.read(readScratch)
                if (n < 0) {
                    // TCP FIN: if request headers were ALREADY dispatched, this is a valid HTTP/1.1
                    // half-close (shutdownOutput()) — do NOT cancel the in-flight response!
                    if (!requestDispatched.get()) {
                        abort()
                    } else {
                        // Stop watching OP_READ to avoid spinning on EOF while preserving write path.
                        clearReadInterest(key)
                    }
                    return
                }
                if (n > 0 && !requestDispatched.get()) {
                    if (headerBuf.size() + n > MAX_REQUEST_HEADER_BYTES) {
                        enqueueSimpleError(431, "Request Header Fields Too Large")
                        return
                    }
                    headerBuf.write(readScratch.array(), 0, n)
                    val bytes = headerBuf.toByteArray()
                    val headerEnd = findHeaderEnd(bytes)
                    if (headerEnd >= 0) {
                        requestDispatched.set(true)
                        val rawHeader = String(bytes, 0, headerEnd, Charsets.ISO_8859_1)
                        dispatchRequest(rawHeader)
                    }
                }
            } catch (_: IOException) {
                // Peer RST (e.g. client closed with unread buffer) -> immediate upstream cancellation!
                abort()
            }
        }

        fun onWritable(key: SelectionKey) {
            try {
                while (true) {
                    val buf = currentWriteBuf ?: writeQueue.poll()?.also { currentWriteBuf = it }
                    if (buf == null) {
                        wantWrite = false
                        clearWriteInterest(key)
                        if (writeFinished.get()) {
                            closeGracefully()
                        }
                        return
                    }
                    val written = channel.write(buf)
                    if (buf.hasRemaining()) {
                        // Kernel send buffer full -> keep OP_WRITE registered for backpressure!
                        if (written == 0) return
                    } else {
                        currentWriteBuf = null
                    }
                }
            } catch (_: IOException) {
                // Broken pipe / peer RST on write -> immediate upstream cancellation!
                abort()
            }
        }

        fun syncInterestOps() {
            val key = selectionKey ?: return
            if (!key.isValid || aborted.get()) return
            if (wantWrite && (key.interestOps() and SelectionKey.OP_WRITE) == 0) {
                runCatching { key.interestOps(key.interestOps() or SelectionKey.OP_WRITE) }
            }
        }

        @Throws(IOException::class)
        fun enqueueBuffer(buf: ByteBuffer) {
            if (aborted.get()) throw IOException("Client disconnected")
            while (!aborted.get()) {
                if (writeQueue.offer(buf, 50L, TimeUnit.MILLISECONDS)) {
                    wantWrite = true
                    selector.wakeup()
                    return
                }
            }
            throw IOException("Client disconnected while backpressured")
        }

        fun finishWriting() {
            writeFinished.set(true)
            wantWrite = true
            selector.wakeup()
        }

        fun abort() {
            if (!aborted.compareAndSet(false, true)) return
            activeCall?.cancel()
            workerThread?.interrupt()
            writeQueue.clear()
            activeConnections.remove(this)
            runCatching { selectionKey?.cancel() }
            runCatching { channel.close() }
        }

        private fun closeGracefully() {
            activeConnections.remove(this)
            runCatching { selectionKey?.cancel() }
            runCatching { channel.close() }
        }

        private fun clearReadInterest(key: SelectionKey) {
            runCatching { key.interestOps(key.interestOps() and SelectionKey.OP_READ.inv()) }
        }

        private fun clearWriteInterest(key: SelectionKey) {
            runCatching { key.interestOps(key.interestOps() and SelectionKey.OP_WRITE.inv()) }
        }

        private fun enqueueSimpleError(code: Int, reason: String) {
            requestDispatched.set(true)
            val body = reason.toByteArray(Charsets.UTF_8)
            val resp = buildString {
                append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                append("Content-Type: text/plain; charset=utf-8\r\n")
                append("Content-Length: ").append(body.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.ISO_8859_1)
            runCatching {
                enqueueBuffer(ByteBuffer.wrap(resp))
                enqueueBuffer(ByteBuffer.wrap(body))
                finishWriting()
            }
        }

        private fun dispatchRequest(rawHeader: String) {
            workers.execute {
                workerThread = Thread.currentThread()
                try {
                    handleHttpRequest(this, rawHeader)
                } catch (e: SsrfBlockedException) {
                    logger(redactForLog("Proxy blocked request: ${e.message}"))
                    if (!isAborted()) enqueueSimpleError(403, "Forbidden")
                } catch (_: InterruptedException) {
                    abort()
                } catch (e: Throwable) {
                    logger(redactForLog("Proxy request error: ${e.javaClass.simpleName}: ${e.message}"))
                    if (!isAborted()) {
                        runCatching { enqueueSimpleError(502, "Bad Gateway") }
                    }
                } finally {
                    workerThread = null
                }
            }
        }
    }

    // =========================================================================
    // HTTP Request Handling, Range Cache & Recursive M3U8 Rewriting
    // =========================================================================

    private data class ParsedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    private data class ByteRange(
        val start: Long,
        val endInclusive: Long?,
    )

    private fun handleHttpRequest(conn: ClientConnection, rawHeader: String) {
        totalRequestCount.incrementAndGet()
        val req = parseRequest(rawHeader) ?: run {
            sendError(conn, 400, "Bad Request")
            return
        }
        if (req.method != "GET" && req.method != "HEAD") {
            sendError(conn, 405, "Method Not Allowed")
            return
        }

        val cleanPath = req.path.substringBefore('?')
        val match = STREAM_ROUTE_REGEX.matchEntire(cleanPath) ?: run {
            sendError(conn, 403, "Forbidden")
            return
        }
        val token = match.groupValues[1]
        val mediaId = match.groupValues[2]
        if (!verifyTokenConstantTime(token)) {
            sendError(conn, 403, "Forbidden")
            return
        }

        val target = registryLock.withLock { targetRegistry[mediaId] } ?: run {
            sendError(conn, 404, "Not Found")
            return
        }

        when (target) {
            is LocalFileTarget -> serveLocalTarget(conn, req, target)
            is RemoteTarget -> try {
                serveRemoteTarget(conn, req, target, mediaId)
            } catch (e: SsrfBlockedException) {
                recordFailure(mediaId, ProxyUpstreamFailure.SsrfBlocked)
                throw e
            } catch (e: IOException) {
                if (!conn.isAborted()) recordFailure(mediaId, ProxyUpstreamFailure.NetworkError(e.javaClass.simpleName))
                throw e
            }
        }
    }

    private fun serveLocalTarget(conn: ClientConnection, req: ParsedRequest, target: LocalFileTarget) {
        val realPath = UpstreamAddressValidator.validateLocalFile(target.filePath, allowedLocalRoots)
        if (target.extension == "m3u8") {
            val size = Files.size(realPath)
            if (size > MAX_M3U8_BYTES) {
                sendError(conn, 413, "Playlist Too Large")
                return
            }
            val rawPlaylist = Files.readString(realPath, Charsets.UTF_8)
            val rewritten = rewriteM3u8Playlist(
                domainId = target.domainId,
                playlistText = rawPlaylist,
                baseHttpUrl = null,
                baseLocalDir = realPath.parent,
                baseHeaders = target.headers,
            ).toByteArray(Charsets.UTF_8)
            serveCompleteBytes(conn, req, rewritten, target.contentType)
            return
        }
        serveFileWithRange(conn, req, realPath, target.contentType)
    }

    private fun serveRemoteTarget(conn: ClientConnection, req: ParsedRequest, target: RemoteTarget, mediaId: String) {
        if (target.extension == "m3u8") {
            serveRemoteM3u8(conn, req, target, mediaId)
            return
        }

        // Check per-domain Range-aware disk cache first (if stable cacheKey provided)
        val cacheKey = target.cacheKey
        if (cacheKey != null) {
            val cached = streamCache.lookup(target.domainId, cacheKey)
            if (cached != null) {
                streamCache.pinActiveFile(cached.file).use {
                    serveFileWithRange(conn, req, cached.file, cached.contentType)
                }
                return
            }
        }

        val rangeHeader = req.headers["range"]
        val isTinyProbe = isTinyProbeRange(rangeHeader)

        val (response, _) = executeUpstreamWithRedirects(
            conn = conn,
            initialUrl = target.url,
            initialHeaders = target.headers,
            method = req.method,
            rangeHeader = rangeHeader,
        )

        response.use { resp: Response ->
            val statusCode = resp.code
            val contentType = resp.header("Content-Type")?.takeIf { it.isNotBlank() } ?: target.contentType
            val contentLength = resp.header("Content-Length")?.toLongOrNull()
            val contentRange = resp.header("Content-Range")
            val acceptRanges = resp.header("Accept-Ranges")

            if (!resp.isSuccessful && req.method != "HEAD") {
                recordFailure(mediaId, ProxyUpstreamFailure.HttpStatus(statusCode))
            }
            if (statusCode == 416) {
                val headers = buildMap {
                    contentRange?.let { put("Content-Range", it) }
                    put("Content-Type", "text/plain; charset=utf-8")
                }
                sendHeaders(conn, 416, "Range Not Satisfiable", headers, 0L)
                conn.finishWriting()
                return
            }

            // Faithful 200 OK passthrough: NEVER forge 206 or inject fake Content-Range when upstream returns 200!
            val statusText = when (statusCode) {
                200 -> "OK"
                206 -> "Partial Content"
                404 -> "Not Found"
                403 -> "Forbidden"
                else -> resp.message.ifBlank { "OK" }
            }
            val respHeaders = linkedMapOf<String, String>()
            respHeaders["Content-Type"] = contentType
            if (acceptRanges != null) {
                respHeaders["Accept-Ranges"] = acceptRanges
            } else if (statusCode == 206 || statusCode == 200) {
                respHeaders["Accept-Ranges"] = "bytes"
            }
            if (statusCode == 206 && contentRange != null) {
                respHeaders["Content-Range"] = contentRange
            }

            val range = contentRange?.let(UpstreamRange::parse)
            val bodyStream = resp.body?.byteStream()
            val guard = target.domainId == MusicDomainId && req.method != "HEAD" &&
                (statusCode == 200 || statusCode == 206)
            // Consult the actual response MIME before filling in the extension-based default.
            val mime = resp.header("Content-Type")
            val prefix = if (guard && (statusCode == 200 || range?.start == 0L) &&
                AudioResponseGuard.requiresMagicSniff(mime)
            ) {
                bodyStream?.readNBytes(AudioResponseGuard.MAX_MAGIC_SNIFF_BYTES) ?: byteArrayOf()
            } else {
                byteArrayOf()
            }
            if (guard && (AudioResponseGuard.isRejectedContentType(mime) ||
                    AudioResponseGuard.isTextPayloadSignature(prefix))
            ) {
                recordFailure(mediaId, ProxyUpstreamFailure.NonAudio)
                sendError(conn, 502, "Bad Gateway")
                return
            }
            sendHeaders(conn, statusCode, statusText, respHeaders, contentLength)
            if (req.method == "HEAD" || bodyStream == null) {
                conn.finishWriting()
                return
            }

            val wholeRange = statusCode == 206 && rangeHeader == "bytes=0-" &&
                range?.isComplete == true && range.total <= MAX_CACHEABLE_IN_MEMORY_BYTES
            val canCache = (statusCode == 200 && rangeHeader == null) || wholeRange
            val cacheBuffer = if (cacheKey != null && canCache && !isTinyProbe &&
                (contentLength == null || contentLength <= MAX_CACHEABLE_IN_MEMORY_BYTES)
            ) ByteArrayOutputStream() else null
            var cacheOverflow = false
            val buf = ByteArray(STREAM_CHUNK_BYTES)
            var bytesReadTotal = prefix.size.toLong()
            if (prefix.isNotEmpty()) {
                conn.enqueueBuffer(ByteBuffer.wrap(prefix))
                cacheBuffer?.write(prefix)
            }

            while (!conn.isAborted()) {
                val read = bodyStream.read(buf)
                if (read < 0) break
                if (read == 0) continue
                bytesReadTotal += read
                val copy = buf.copyOf(read)
                conn.enqueueBuffer(ByteBuffer.wrap(copy))
                if (cacheBuffer != null && !cacheOverflow) {
                    if (cacheBuffer.size() + read <= MAX_CACHEABLE_IN_MEMORY_BYTES) {
                        cacheBuffer.write(copy)
                    } else {
                        cacheOverflow = true
                    }
                }
            }

            if (!conn.isAborted() && cacheBuffer != null && !cacheOverflow && cacheBuffer.size() > 0 &&
                (contentLength == null || bytesReadTotal == contentLength) &&
                (!wholeRange || bytesReadTotal == range?.total)
            ) {
                streamCache.putComplete(
                    domainId = target.domainId,
                    cacheKey = cacheKey!!,
                    contentType = contentType,
                    bytes = cacheBuffer.toByteArray(),
                )
            }
            conn.finishWriting()
        }
    }

    private fun serveRemoteM3u8(conn: ClientConnection, req: ParsedRequest, target: RemoteTarget, mediaId: String) {
        val (response, effectiveHeaders) = executeUpstreamWithRedirects(
            conn = conn,
            initialUrl = target.url,
            initialHeaders = target.headers,
            method = "GET",
            rangeHeader = null,
        )
        response.use { resp: Response ->
            if (!resp.isSuccessful) {
                recordFailure(mediaId, ProxyUpstreamFailure.HttpStatus(resp.code))
                sendError(conn, resp.code, resp.message.ifBlank { "Upstream Error" })
                return
            }
            val declaredLen = resp.header("Content-Length")?.toLongOrNull()
            if (declaredLen != null && declaredLen > MAX_M3U8_BYTES) {
                sendError(conn, 413, "Playlist Too Large")
                return
            }
            val bodyStream = resp.body?.byteStream() ?: run {
                sendError(conn, 502, "Empty Playlist")
                return
            }
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = bodyStream.read(chunk)
                if (n < 0) break
                if (out.size() + n > MAX_M3U8_BYTES) {
                    sendError(conn, 413, "Playlist Too Large")
                    return
                }
                out.write(chunk, 0, n)
            }
            val effectiveUrl = resp.request.url
            if (target.domainId == MusicDomainId && req.method != "HEAD" &&
                (AudioResponseGuard.isRejectedContentType(resp.header("Content-Type")) ||
                    AudioResponseGuard.isTextPayloadSignature(out.toByteArray()))
            ) {
                recordFailure(mediaId, ProxyUpstreamFailure.NonAudio)
                sendError(conn, 502, "Bad Gateway")
                return
            }
            val rewritten = rewriteM3u8Playlist(
                domainId = target.domainId,
                playlistText = out.toString(Charsets.UTF_8),
                baseHttpUrl = effectiveUrl,
                baseLocalDir = null,
                baseHeaders = effectiveHeaders,
            ).toByteArray(Charsets.UTF_8)
            serveCompleteBytes(conn, req, rewritten, mimeForExtension("m3u8"))
        }
    }

    private fun executeUpstreamWithRedirects(
        conn: ClientConnection,
        initialUrl: HttpUrl,
        initialHeaders: Map<String, String>,
        method: String,
        rangeHeader: String?,
    ): Pair<Response, Map<String, String>> {
        var currentUrl = initialUrl
        var currentHeaders = initialHeaders

        for (hop in 0..MAX_REDIRECTS) {
            validator.validateUrl(currentUrl, port)
            val reqBuilder = Request.Builder().url(currentUrl)
            for ((k, v) in currentHeaders) {
                if (k.equals("Host", ignoreCase = true) || k.equals("Range", ignoreCase = true)) continue
                reqBuilder.header(k, v)
            }
            if (rangeHeader != null) {
                reqBuilder.header("Range", rangeHeader)
            }
            if (method == "HEAD") {
                reqBuilder.head()
            } else {
                reqBuilder.get()
            }

            val call = okHttpClient.newCall(reqBuilder.build())
            conn.attachCall(call)
            activeUpstreamCalls.incrementAndGet()
            val resp = try {
                call.execute()
            } catch (t: Throwable) {
                activeUpstreamCalls.decrementAndGet()
                throw t
            }
            // Wrap close tracking via custom Response if we return it; for redirect hops close immediately.
            val code = resp.code
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = resp.header("Location")
                resp.close()
                activeUpstreamCalls.decrementAndGet()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect without Location header")
                }
                val nextUrl = currentUrl.resolve(location)
                    ?: throw SsrfBlockedException("非法重定向地址")
                validator.validateUrl(nextUrl, port)
                currentHeaders = forwardedMediaHeaders(currentUrl, nextUrl, currentHeaders)
                currentUrl = nextUrl
                continue
            }
            // Decrement activeUpstreamCalls when response body closes
            val originalBody = resp.body
            if (originalBody == null) {
                activeUpstreamCalls.decrementAndGet()
                return resp to currentHeaders
            }
            val counted = AtomicBoolean(false)
            val wrappedBody = object : okhttp3.ResponseBody() {
                override fun contentType() = originalBody.contentType()
                override fun contentLength() = originalBody.contentLength()
                override fun source() = originalBody.source()
                override fun close() {
                    try {
                        originalBody.close()
                    } finally {
                        if (counted.compareAndSet(false, true)) {
                            activeUpstreamCalls.decrementAndGet()
                        }
                    }
                }
            }
            return resp.newBuilder().body(wrappedBody).build() to currentHeaders
        }
        throw IOException("重定向次数过多")
    }

    private fun rewriteM3u8Playlist(
        domainId: DomainId,
        playlistText: String,
        baseHttpUrl: HttpUrl?,
        baseLocalDir: Path?,
        baseHeaders: Map<String, String>,
    ): String {
        val sb = StringBuilder(playlistText.length + 256)
        for (rawLine in playlistText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                sb.append('\n')
                continue
            }
            if (trimmed.startsWith("#")) {
                // Rewrite ALL URI="..." attributes on any # tag (#EXT-X-KEY, #EXT-X-MAP, #EXT-X-MEDIA, etc.)
                val rewrittenTag = M3U8_TAG_URI_REGEX.replace(rawLine) { m ->
                    val prefix = m.groupValues[1]
                    val rawUri = m.groupValues[2]
                    val suffix = m.groupValues[3]
                    val proxied = registerDerivedM3u8Uri(
                        domainId = domainId,
                        rawUri = rawUri,
                        baseHttpUrl = baseHttpUrl,
                        baseLocalDir = baseLocalDir,
                        baseHeaders = baseHeaders,
                        defaultExt = inferTagDefaultExt(trimmed),
                    )
                    "$prefix$proxied$suffix"
                }
                sb.append(rewrittenTag).append('\n')
            } else {
                val proxied = registerDerivedM3u8Uri(
                    domainId = domainId,
                    rawUri = trimmed,
                    baseHttpUrl = baseHttpUrl,
                    baseLocalDir = baseLocalDir,
                    baseHeaders = baseHeaders,
                    defaultExt = "ts",
                )
                sb.append(proxied).append('\n')
            }
        }
        return sb.toString()
    }

    private fun registerDerivedM3u8Uri(
        domainId: DomainId,
        rawUri: String,
        baseHttpUrl: HttpUrl?,
        baseLocalDir: Path?,
        baseHeaders: Map<String, String>,
        defaultExt: String,
    ): String {
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase()
        if (lower.startsWith("file://") || lower.startsWith("ftp://") || lower.startsWith("data:") || lower.startsWith("javascript:")) {
            throw SsrfBlockedException("播放列表包含受禁协议 URI")
        }
        // Remote HTTP(S) URI (absolute or relative to remote playlist)
        val resolvedHttp = if (lower.startsWith("http://") || lower.startsWith("https://")) {
            trimmed.toHttpUrlOrNull() ?: throw SsrfBlockedException("播放列表包含非法 HTTP URI")
        } else if (baseHttpUrl != null) {
            baseHttpUrl.resolve(trimmed) ?: throw SsrfBlockedException("无法解析播放列表相对 URI")
        } else {
            null
        }
        if (resolvedHttp != null) {
            validator.validateUrl(resolvedHttp, port)
            val childHeaders = if (baseHttpUrl == null) baseHeaders else {
                forwardedMediaHeaders(baseHttpUrl, resolvedHttp, baseHeaders)
            }
            val ext = canonicalExtension(extractExtension(resolvedHttp.encodedPath) ?: defaultExt)
            val cacheKey = if (ext != "m3u8") "hls:${domainId.value}:${resolvedHttp}" else null
            return registerRemoteStream(
                domainId = domainId,
                url = resolvedHttp.toString(),
                headers = childHeaders,
                cacheKey = cacheKey,
                hintExtension = ext,
            )
        }
        // Relative local file inside a registered local .m3u8 directory
        if (baseLocalDir != null) {
            val childPath = baseLocalDir.resolve(trimmed)
            val ext = canonicalExtension(extractExtension(trimmed) ?: defaultExt)
            return registerLocalFile(
                domainId = domainId,
                filePath = childPath,
                headers = baseHeaders,
                hintExtension = ext,
            )
        }
        throw SsrfBlockedException("无法解析播放列表子资源 URI")
    }

    private fun serveCompleteBytes(
        conn: ClientConnection,
        req: ParsedRequest,
        data: ByteArray,
        contentType: String,
    ) {
        val total = data.size.toLong()
        val rangeHeader = req.headers["range"]
        if (rangeHeader == null) {
            sendHeaders(
                conn,
                200,
                "OK",
                mapOf("Content-Type" to contentType, "Accept-Ranges" to "bytes"),
                total,
            )
            if (req.method != "HEAD" && data.isNotEmpty()) {
                conn.enqueueBuffer(ByteBuffer.wrap(data))
            }
            conn.finishWriting()
            return
        }
        val parsedRange = parseByteRange(rangeHeader, total)
        if (parsedRange == null) {
            sendHeaders(
                conn,
                416,
                "Range Not Satisfiable",
                mapOf("Content-Range" to "bytes */$total", "Content-Type" to "text/plain; charset=utf-8"),
                0L,
            )
            conn.finishWriting()
            return
        }
        val len = (parsedRange.endInclusive!! - parsedRange.start + 1L).toInt()
        sendHeaders(
            conn,
            206,
            "Partial Content",
            mapOf(
                "Content-Type" to contentType,
                "Accept-Ranges" to "bytes",
                "Content-Range" to "bytes ${parsedRange.start}-${parsedRange.endInclusive}/$total",
            ),
            len.toLong(),
        )
        if (req.method != "HEAD" && len > 0) {
            conn.enqueueBuffer(ByteBuffer.wrap(data, parsedRange.start.toInt(), len))
        }
        conn.finishWriting()
    }

    private fun serveFileWithRange(
        conn: ClientConnection,
        req: ParsedRequest,
        file: Path,
        contentType: String,
    ) {
        val total = Files.size(file)
        val rangeHeader = req.headers["range"]
        val start: Long
        val end: Long
        val statusCode: Int
        val statusText: String
        val extraHeaders = linkedMapOf(
            "Content-Type" to contentType,
            "Accept-Ranges" to "bytes",
        )

        if (rangeHeader == null) {
            start = 0L
            end = (total - 1L).coerceAtLeast(-1L)
            statusCode = 200
            statusText = "OK"
        } else {
            val range = parseByteRange(rangeHeader, total)
            if (range == null) {
                sendHeaders(
                    conn,
                    416,
                    "Range Not Satisfiable",
                    mapOf("Content-Range" to "bytes */$total", "Content-Type" to "text/plain; charset=utf-8"),
                    0L,
                )
                conn.finishWriting()
                return
            }
            start = range.start
            end = range.endInclusive!!
            statusCode = 206
            statusText = "Partial Content"
            extraHeaders["Content-Range"] = "bytes $start-$end/$total"
        }

        val length = if (end < start) 0L else (end - start + 1L)
        sendHeaders(conn, statusCode, statusText, extraHeaders, length)
        if (req.method == "HEAD" || length <= 0L) {
            conn.finishWriting()
            return
        }

        RandomAccessFile(file.toFile(), "r").use { raf ->
            raf.seek(start)
            var remaining = length
            val buf = ByteArray(STREAM_CHUNK_BYTES)
            while (remaining > 0L && !conn.isAborted()) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val n = raf.read(buf, 0, toRead)
                if (n <= 0) break
                remaining -= n
                conn.enqueueBuffer(ByteBuffer.wrap(buf.copyOf(n)))
            }
        }
        conn.finishWriting()
    }

    private fun sendHeaders(
        conn: ClientConnection,
        code: Int,
        reason: String,
        headers: Map<String, String>,
        contentLength: Long?,
    ) {
        val sb = StringBuilder(256)
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        if (contentLength != null) {
            sb.append("Content-Length: ").append(contentLength).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        conn.enqueueBuffer(ByteBuffer.wrap(sb.toString().toByteArray(Charsets.ISO_8859_1)))
    }

    private fun sendError(conn: ClientConnection, code: Int, reason: String) {
        val body = reason.toByteArray(Charsets.UTF_8)
        sendHeaders(conn, code, reason, mapOf("Content-Type" to "text/plain; charset=utf-8"), body.size.toLong())
        conn.enqueueBuffer(ByteBuffer.wrap(body))
        conn.finishWriting()
    }

    private fun parseRequest(rawHeader: String): ParsedRequest? {
        val lines = rawHeader.split("\r\n")
        val reqLine = lines.firstOrNull()?.trim() ?: return null
        val parts = reqLine.split(' ')
        if (parts.size < 2) return null
        val headers = linkedMapOf<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val k = line.substring(0, colon).trim().lowercase()
            val v = line.substring(colon + 1).trim()
            headers[k] = v
        }
        return ParsedRequest(method = parts[0].uppercase(), path = parts[1], headers = headers)
    }

    private fun parseByteRange(header: String, totalLength: Long): ByteRange? {
        if (totalLength <= 0L) return null
        val trimmed = header.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalLength - suffix).coerceAtLeast(0L)
            return ByteRange(start, totalLength - 1L)
        }
        val start = startPart.toLongOrNull() ?: return null
        if (start < 0L || start >= totalLength) return null
        val end = if (endPart.isEmpty()) {
            totalLength - 1L
        } else {
            val parsedEnd = endPart.toLongOrNull() ?: return null
            if (parsedEnd < start) return null
            minOf(parsedEnd, totalLength - 1L)
        }
        return ByteRange(start, end)
    }

    private fun isTinyProbeRange(rangeHeader: String?): Boolean {
        if (rangeHeader.isNullOrBlank()) return false
        val trimmed = rangeHeader.trim().lowercase()
        return trimmed == "bytes=0-1" || trimmed == "bytes=0-0"
    }

    private fun inferTagDefaultExt(tagLine: String): String = when {
        tagLine.startsWith("#EXT-X-KEY", ignoreCase = true) -> "key"
        tagLine.startsWith("#EXT-X-MAP", ignoreCase = true) -> "m4s"
        tagLine.startsWith("#EXT-X-MEDIA", ignoreCase = true) -> "m3u8"
        else -> "ts"
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 4_096
        const val MAX_M3U8_BYTES: Int = 2 * 1024 * 1024 // 2 MB
        const val MAX_REQUEST_HEADER_BYTES: Int = 64 * 1024
        const val MAX_REDIRECTS: Int = 5
        const val WRITE_QUEUE_SLOTS: Int = 8 // 8 x 32 KB = 256 KB max queued per connection (strictly <= 2 MB)
        const val STREAM_CHUNK_BYTES: Int = 32 * 1024
        const val CLIENT_SOCKET_SNDBUF_BYTES: Int = 64 * 1024
        const val UPSTREAM_SOCKET_RCVBUF_BYTES: Int = 64 * 1024
        const val MAX_CACHEABLE_IN_MEMORY_BYTES: Int = 16 * 1024 * 1024
        const val DEFAULT_UPSTREAM_READ_TIMEOUT_MS: Long = 15_000L

        private val STREAM_ROUTE_REGEX = Regex("^/stream/([a-f0-9]{64})/([a-zA-Z0-9_-]+)\\.([a-z0-9]{1,8})$")
        private val M3U8_TAG_URI_REGEX = Regex("""(URI=")([^"]+)(")""")
        private val COOKIE_HEADER_REGEX = Regex("""(?i)\b(Cookie|Authorization|Proxy-Authorization)\s*[:=]\s*[^\r\n,;]+""")
        private val SENSITIVE_QUERY_REGEX = Regex("""(?i)\b(token|auth|key|sig|signature|cookie|secret)=[^&\s]+""")

        private val EXTENSION_MIME_MAP: Map<String, String> = mapOf(
            "mp3" to "audio/mpeg",
            "aac" to "audio/aac",
            "m4a" to "audio/mp4",
            "flac" to "audio/flac",
            "alac" to "audio/mp4",
            "ogg" to "audio/ogg",
            "opus" to "audio/opus",
            "wav" to "audio/wav",
            "mp4" to "video/mp4",
            "mkv" to "video/x-matroska",
            "webm" to "video/webm",
            "m3u8" to "application/vnd.apple.mpegurl",
            "ts" to "video/mp2t",
            "m4s" to "video/iso.segment",
            "key" to "application/octet-stream",
        )

        fun extractExtension(path: String): String? {
            val clean = path.substringBefore('?').substringBefore('#')
            val lastSlash = clean.lastIndexOf('/')
            val fileName = if (lastSlash >= 0) clean.substring(lastSlash + 1) else clean
            val dot = fileName.lastIndexOf('.')
            if (dot <= 0 || dot >= fileName.lastIndex) return null
            return fileName.substring(dot + 1).lowercase()
        }

        fun canonicalExtension(ext: String?): String {
            val clean = ext?.trim()?.lowercase()?.removePrefix(".")
            return if (clean != null && clean in EXTENSION_MIME_MAP) clean else "mp4"
        }

        fun mimeForExtension(ext: String): String =
            EXTENSION_MIME_MAP[ext.lowercase()] ?: "application/octet-stream"
    }
}

private class BoundedReceiveBufferSocketFactory(
    private val rcvBufBytes: Int,
) : SocketFactory() {
    private val delegate: SocketFactory = getDefault()

    private fun configure(socket: Socket): Socket {
        runCatching { socket.receiveBufferSize = rcvBufBytes }
        return socket
    }

    override fun createSocket(): Socket = configure(delegate.createSocket())
    override fun createSocket(host: String?, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        configure(delegate.createSocket(address, port, localAddress, localPort))
}
