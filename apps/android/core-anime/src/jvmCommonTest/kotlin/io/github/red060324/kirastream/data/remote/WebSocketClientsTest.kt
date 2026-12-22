package io.github.red060324.kirastream.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class LoopbackHttpStatusServer(
    private val statusLine: String,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    val acceptedCount = AtomicInteger(0)
    val baseUrl: String get() = "http://127.0.0.1:${serverSocket.localPort}"

    private val worker = Thread {
        while (running.get() && !serverSocket.isClosed) {
            try {
                val socket = serverSocket.accept()
                acceptedCount.incrementAndGet()
                try {
                    socket.soTimeout = 1_000
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val resp = "HTTP/1.1 $statusLine\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().flush()
                } catch (_: Throwable) {
                } finally {
                    runCatching { socket.close() }
                }
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                break
            }
        }
    }.apply {
        isDaemon = true
        name = "watchparty-loopback-stub"
        start()
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        runCatching { worker.join(500L) }
    }
}

class WebSocketClientsTest {

    @Test
    fun watchPartyClient_realOkHttp404StopsReconnectWithSingleConnection() = runBlocking {
        LoopbackHttpStatusServer("404 Not Found").use { server ->
            val client = WatchPartyClient(server.baseUrl, clientId = "test-404")
            try {
                client.connectRoom("DEAD01", "Alice")

                // Wait until handshake completes and verify no reconnect happens within 2 seconds
                val deadline = System.currentTimeMillis() + 2_200L
                while (System.currentTimeMillis() < deadline) {
                    delay(100L)
                }

                assertEquals(1, server.acceptedCount.get(), "404 handshake must not trigger reconnect")
                assertNull(client.connectedRoomCode.value)
                assertFalse(client.isReconnecting.value)
            } finally {
                client.shutdown()
            }
        }
    }

    @Test
    fun watchPartyClient_realOkHttp503TriggersReconnectAndStopsOnDisconnectAndShutdown() = runBlocking {
        LoopbackHttpStatusServer("503 Service Unavailable").use { server ->
            val client = WatchPartyClient(server.baseUrl, clientId = "test-503")
            try {
                client.connectRoom("LIVE01", "Bob")

                // Initial failure + 1_000ms backoff -> second attempt should arrive within 3.5s
                val waitStart = System.currentTimeMillis()
                while (server.acceptedCount.get() < 2 && System.currentTimeMillis() - waitStart < 3_500L) {
                    delay(100L)
                }
                assertTrue(server.acceptedCount.get() >= 2, "503 handshake must trigger reconnect")

                client.disconnectRoom()
                client.disconnectRoom() // idempotent
                client.shutdown()
                client.shutdown() // idempotent

                assertNull(client.connectedRoomCode.value)
                assertFalse(client.isReconnecting.value)

                delay(300L)
                val countAfterShutdown = server.acceptedCount.get()
                delay(1_300L)
                assertEquals(countAfterShutdown, server.acceptedCount.get(), "No reconnect allowed after shutdown")
            } finally {
                client.shutdown()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractOkHttpPingIntervalMs(client: HttpClient): Int {
        val cfg = client.engineConfig as OkHttpConfig
        val field = OkHttpConfig::class.java.getDeclaredField("config").apply { isAccessible = true }
        val configurator = field.get(cfg) as (OkHttpClient.Builder) -> Unit
        val builder = OkHttpClient.Builder()
        configurator(builder)
        return builder.build().pingIntervalMillis
    }

    @Test
    fun bothWebSocketClients_configureOkHttpEnginePingInterval30sAndSupportIdempotentClose() {
        val wp = WatchPartyClient("https://example.invalid")
        val dm = DanmakuSocketClient("https://example.invalid", episodeId = 42L)
        try {
            assertEquals(30_000, extractOkHttpPingIntervalMs(wp.httpClient))
            assertEquals(30_000, extractOkHttpPingIntervalMs(dm.httpClient))

            // Repeated close / shutdown and post-close sends must be idempotent and never throw
            wp.disconnectRoom()
            wp.shutdown()
            wp.shutdown()
            wp.sendChat("after shutdown")
            wp.sendSync("play", 1000L)

            dm.close()
            dm.close()
            dm.sendSyncControl("pause", 2000L, "tester")
        } finally {
            wp.shutdown()
            dm.close()
        }
    }

    @Test
    fun watchPartyHttp_createRoomAndFetchRoomHandle200_404_500() = runTest {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        var status = HttpStatusCode.OK
        val mockHttp = HttpClient(MockEngine) {
            engine {
                addHandler { req ->
                    when {
                        status != HttpStatusCode.OK -> respond("""{"error":"fail"}""", status, jsonHeaders)
                        req.url.encodedPath == "/api/v1/watch-party/rooms" -> respond(
                            """{"roomCode":"ABC123","shareText":"join","room":{"roomCode":"ABC123","hostName":"Host","episodeId":7,"title":"Ep1","streamUrl":"https://cdn/a.m3u8"}}""",
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                        req.url.encodedPath == "/api/v1/watch-party/rooms/ABC123" -> respond(
                            """{"roomCode":"ABC123","hostName":"Host","episodeId":7,"title":"Ep1","streamUrl":"https://cdn/a.m3u8"}""",
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                        else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
                    }
                }
            }
        }

        val wp = WatchPartyClient("https://api.example.com/", httpClientFactory = { mockHttp })
        val req = CreateWatchPartyRequestDto(
            hostName = "Host",
            episodeId = 7L,
            title = "Ep1",
            streamUrl = "https://cdn/a.m3u8",
        )

        val created = wp.createRoom(req)
        assertTrue(created.isSuccess)
        assertEquals("ABC123", created.getOrThrow().roomCode)

        val fetched = WatchPartyClient.fetchRoom("https://api.example.com/", "abc123", client = mockHttp)
        assertTrue(fetched.isSuccess)
        assertEquals("ABC123", fetched.getOrThrow().roomCode)

        status = HttpStatusCode.NotFound
        val notFound = WatchPartyClient.fetchRoom("https://api.example.com/", "abc123", client = mockHttp)
        assertTrue(notFound.isFailure)
        assertTrue(notFound.exceptionOrNull()?.message.orEmpty().contains("不存在"))
        assertTrue(wp.createRoom(req).isFailure)

        status = HttpStatusCode.InternalServerError
        assertTrue(WatchPartyClient.fetchRoom("https://api.example.com/", "abc123", client = mockHttp).isFailure)
        assertTrue(wp.createRoom(req).isFailure)

        mockHttp.close()
    }
}
