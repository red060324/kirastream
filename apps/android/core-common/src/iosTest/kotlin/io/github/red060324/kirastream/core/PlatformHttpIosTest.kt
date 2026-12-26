package io.github.red060324.kirastream.core

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.SHUT_RDWR
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

/**
 * V-5.b: Verifies real Darwin HTTP engine behavior against a local loopback POSIX TCP server
 * (strictly no MockEngine):
 * - Set-Cookie is never stored or replayed on subsequent requests
 * - Cache-Control: max-age=3600 is never served from URLCache
 * - Custom User-Agent header arrives intact
 * - followRedirects = false returns raw 302 without following Location
 * - Timeout surfaces DarwinHttpRequestException recognized by isNetworkTimeoutException()
 */
@OptIn(ExperimentalForeignApi::class)
class PlatformHttpIosTest {

    private class LoopbackHttpServer(
        private val handler: (requestText: String) -> String?,
    ) {
        val serverFd: Int
        val port: Int
        private var acceptJob: Job? = null

        init {
            serverFd = socket(AF_INET, SOCK_STREAM, 0)
            check(serverFd >= 0) { "Failed to create loopback socket" }
            memScoped {
                val opt = alloc<IntVar>()
                opt.value = 1
                setsockopt(serverFd, SOL_SOCKET, SO_REUSEADDR, opt.ptr, sizeOf<IntVar>().convert())

                val addr = alloc<sockaddr_in>()
                addr.sin_family = AF_INET.convert()
                // 127.0.0.1 in network byte order (big-endian) on little-endian Apple arm64/x86_64
                addr.sin_addr.s_addr = 0x0100007Fu
                addr.sin_port = 0u
                val bindRc = bind(serverFd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert())
                check(bindRc == 0) { "Failed to bind loopback socket: $bindRc" }
                check(listen(serverFd, 16) == 0) { "Failed to listen on loopback socket" }

                val bound = alloc<sockaddr_in>()
                val len = alloc<socklen_tVar>()
                len.value = sizeOf<sockaddr_in>().convert()
                check(getsockname(serverFd, bound.ptr.reinterpret<sockaddr>(), len.ptr) == 0) {
                    "Failed to query bound port"
                }
                val rawPort = bound.sin_port.toInt() and 0xFFFF
                port = ((rawPort and 0xFF) shl 8) or ((rawPort ushr 8) and 0xFF)
            }
        }

        fun start(scope: kotlinx.coroutines.CoroutineScope) {
            acceptJob = scope.launch(Dispatchers.IO) {
                while (true) {
                    val clientFd = accept(serverFd, null, null)
                    if (clientFd < 0) break
                    launch(Dispatchers.IO) {
                        try {
                            val reqText = readHttpRequest(clientFd)
                            val resp = handler(reqText)
                            if (resp != null) {
                                sendAll(clientFd, resp.encodeToByteArray())
                            } else {
                                // Keep connection open briefly to trigger client socket timeout
                                delay(2_500L)
                            }
                        } finally {
                            shutdown(clientFd, SHUT_RDWR)
                            close(clientFd)
                        }
                    }
                }
            }
        }

        fun stop() {
            shutdown(serverFd, SHUT_RDWR)
            close(serverFd)
            acceptJob?.cancel()
        }

        private fun readHttpRequest(fd: Int): String {
            val buf = ByteArray(4096)
            val sb = StringBuilder()
            while (true) {
                val n = buf.usePinned { pinned ->
                    recv(fd, pinned.addressOf(0), buf.size.convert(), 0).toInt()
                }
                if (n <= 0) break
                sb.append(buf.decodeToString(0, n))
                if (sb.contains("\r\n\r\n")) break
            }
            return sb.toString()
        }

        private fun sendAll(fd: Int, bytes: ByteArray) {
            if (bytes.isEmpty()) return
            var sent = 0
            bytes.usePinned { pinned ->
                while (sent < bytes.size) {
                    val n = send(fd, pinned.addressOf(sent), (bytes.size - sent).convert(), 0).toInt()
                    if (n <= 0) break
                    sent += n
                }
            }
        }
    }

    @Test
    fun realDarwinClient_enforcesNoCookie_noCache_userAgent_noRedirect_andTimeoutClassification(): Unit = runBlocking {
        val lock = PlatformLock()
        var counterHits = 0
        val receivedRequests = mutableListOf<String>()

        val server = LoopbackHttpServer { req ->
            val firstLine = req.lineSequence().firstOrNull().orEmpty()
            val path = firstLine.split(' ').getOrNull(1).orEmpty()
            lock.withLock { receivedRequests += req }
            when {
                path.startsWith("/cookie-cache") -> {
                    val hit = lock.withLock {
                        counterHits += 1
                        counterHits
                    }
                    val body = "hit=$hit"
                    buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/plain\r\n")
                        append("Set-Cookie: sid=secret_darwin_cookie; Path=/\r\n")
                        append("Cache-Control: public, max-age=3600\r\n")
                        append("Content-Length: ${body.length}\r\n")
                        append("Connection: close\r\n\r\n")
                        append(body)
                    }
                }
                path.startsWith("/redirect") -> {
                    buildString {
                        append("HTTP/1.1 302 Found\r\n")
                        append("Location: http://127.0.0.1/should-not-follow\r\n")
                        append("Content-Length: 0\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                }
                path.startsWith("/slow") -> null
                else -> "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            }
        }
        server.start(this)
        val client = createPlatformHttpClient(
            followRedirects = false,
            connectTimeoutMs = 2_000L,
            socketTimeoutMs = 500L,
        )
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"

            // 1. Two consecutive requests to /cookie-cache
            val r1 = client.get("$baseUrl/cookie-cache") {
                header(HttpHeaders.UserAgent, "kirastream/test")
            }
            assertEquals(HttpStatusCode.OK, r1.status)
            assertEquals("hit=1", r1.bodyAsText())

            val r2 = client.get("$baseUrl/cookie-cache") {
                header(HttpHeaders.UserAgent, "kirastream/test")
            }
            assertEquals(HttpStatusCode.OK, r2.status)
            assertEquals("hit=2", r2.bodyAsText(), "URLCache must NOT serve cached response")

            val captured = lock.withLock { receivedRequests.toList() }
            assertTrue(captured.size >= 2)
            assertTrue(
                captured[0].contains("kirastream/test"),
                "Custom User-Agent must arrive intact: ${captured[0]}",
            )
            assertFalse(
                captured[1].lines().any { it.startsWith("Cookie:", ignoreCase = true) },
                "Second request must carry zero Cookie header: ${captured[1]}",
            )

            // 2. followRedirects = false must return raw 302
            val r302 = client.get("$baseUrl/redirect")
            assertEquals(HttpStatusCode.Found, r302.status)

            // 3. Socket timeout must classify as network timeout via DarwinHttpRequestException
            var caughtTimeout: Throwable? = null
            try {
                client.get("$baseUrl/slow").bodyAsText()
            } catch (t: Throwable) {
                caughtTimeout = t
            }
            assertTrue(caughtTimeout != null, "Expected timeout exception from /slow endpoint")
            assertTrue(
                isNetworkTimeoutException(caughtTimeout),
                "Expected isNetworkTimeoutException=true, got: $caughtTimeout",
            )
        } finally {
            client.close()
            server.stop()
        }
    }

    @Test
    fun realDarwinClient_forwardsExplicitCookieHeader_withoutPersistingServerSetCookie(): Unit = runBlocking {
        val lock = PlatformLock()
        val receivedRequests = mutableListOf<String>()

        val server = LoopbackHttpServer { req ->
            lock.withLock { receivedRequests += req }
            val body = "cookie-passthrough-ok"
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/plain\r\n")
                append("Set-Cookie: server_tok=must_not_persist; Path=/; HttpOnly\r\n")
                append("Content-Length: ${body.length}\r\n")
                append("Connection: close\r\n\r\n")
                append(body)
            }
        }
        server.start(this)
        val client = createPlatformHttpClient(
            followRedirects = false,
            connectTimeoutMs = 2_000L,
            socketTimeoutMs = 2_000L,
        )
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"

            // 1. Explicit Cookie header set by caller must arrive verbatim on the wire
            val first = client.get("$baseUrl/explicit") {
                header(HttpHeaders.Cookie, "explicit_sid=tok_42; pref=compact")
            }
            assertEquals(HttpStatusCode.OK, first.status)
            assertEquals("cookie-passthrough-ok", first.bodyAsText())

            // 2. Subsequent request without explicit Cookie must carry ZERO Cookie header
            val second = client.get("$baseUrl/followup")
            assertEquals(HttpStatusCode.OK, second.status)
            assertEquals("cookie-passthrough-ok", second.bodyAsText())

            val captured = lock.withLock { receivedRequests.toList() }
            assertEquals(2, captured.size)
            val firstCookieLine = captured[0].lines().firstOrNull { it.startsWith("Cookie:", ignoreCase = true) }
            assertTrue(
                firstCookieLine != null && firstCookieLine.contains("explicit_sid=tok_42") && firstCookieLine.contains("pref=compact"),
                "Explicit Cookie header must pass through intact, got: ${captured[0]}",
            )
            assertFalse(
                captured[1].lines().any { it.startsWith("Cookie:", ignoreCase = true) },
                "Server Set-Cookie must never leak into subsequent request, got: ${captured[1]}",
            )
        } finally {
            client.close()
            server.stop()
        }
    }
}
