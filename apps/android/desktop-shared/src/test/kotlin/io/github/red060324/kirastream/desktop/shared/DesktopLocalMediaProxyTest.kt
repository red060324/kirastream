package io.github.red060324.kirastream.desktop.shared

import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.proxy.DefaultUpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.SsrfBlockedException
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.MusicDomainId
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DesktopLocalMediaProxyTest {

    private fun stubAllowlistValidator(allowedPorts: Set<Int>, proxyPortRef: () -> Int): UpstreamAddressValidator {
        val defaultValidator = DefaultUpstreamAddressValidator(proxyPortProvider = proxyPortRef)
        return object : UpstreamAddressValidator {
            override fun validateUrl(url: HttpUrl, proxyPort: Int) {
                val host = url.host.lowercase()
                if ((host == "127.0.0.1" || host == "localhost") && url.port in allowedPorts && url.port != proxyPort) {
                    if (url.scheme.lowercase() !in setOf("http", "https")) throw SsrfBlockedException("bad scheme")
                    return
                }
                defaultValidator.validateUrl(url, proxyPort)
            }

            override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) {
                if (address.isLoopbackAddress && (port in allowedPorts || port == -1)) return
                defaultValidator.validateAddress(address, port, proxyPort)
            }

            override fun lookup(hostname: String): List<InetAddress> {
                if (hostname == "127.0.0.1" || hostname == "localhost") {
                    return listOf(InetAddress.getLoopbackAddress())
                }
                return defaultValidator.lookup(hostname)
            }
        }
    }

    private fun withTempProxyEnv(
        allowedPorts: Set<Int> = emptySet(),
        maxEntries: Int = DesktopLocalMediaProxy.DEFAULT_MAX_ENTRIES,
        block: (DesktopStoragePaths, DomainStreamCache, DesktopLocalMediaProxy, CopyOnWriteArrayList<String>) -> Unit,
    ) {
        val root = Files.createTempDirectory("kira-proxy-test-")
        val logs = CopyOnWriteArrayList<String>()
        try {
            val dirs = object : DesktopAppDirsPort {
                override val appDataRoot: Path = root.resolve("app")
                override val cacheRoot: Path = root.resolve("cache")
            }
            val paths = DesktopStoragePaths(dirs).apply {
                ensureDomainDirectories(AnimeDomainId)
                ensureDomainDirectories(MusicDomainId)
            }
            val cache = DomainStreamCache(paths)
            var proxyPort = -1
            val proxy = DesktopLocalMediaProxy(
                streamCache = cache,
                allowedLocalRoots = listOf(paths.offlineRoot, paths.cacheRoot),
                addressValidator = stubAllowlistValidator(allowedPorts) { proxyPort },
                maxEntries = maxEntries,
                logger = { logs += it },
            )
            proxyPort = proxy.port
            proxy.use { block(paths, cache, it, logs) }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `audio prefix is checked before headers with split BOM and exact Range cache admission`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val valid = ByteArray(512) { (it * 5).toByte() }
        val fake = byteArrayOf(-17, -69, -65) + "  <!doctype html>blocked".toByteArray()
        val requests = AtomicInteger()
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val path = exchange.requestURI.path
            val range = exchange.requestHeaders.getFirst("Range")
            val bytes = if (path.contains("fake")) fake else valid
            if (!path.contains("empty")) {
                exchange.responseHeaders.add("Content-Type", if (path.contains("text")) "text/html" else "application/octet-stream")
            }
            val start = range?.substringAfter("=")?.substringBefore("-")?.toInt() ?: 0
            val end = range?.substringAfter("-")?.toIntOrNull() ?: (start + bytes.lastIndex)
            if (range != null) {
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${maxOf(bytes.size, end + 1)}")
            }
            exchange.sendResponseHeaders(if (range != null) 206 else 200, (end - start + 1).toLong())
            exchange.responseBody.use {
                val split = minOf(3, end - start + 1)
                it.write(bytes, 0, split)
                it.flush()
                it.write(bytes, split, end - start + 1 - split)
            }
        }
        server.start()
        val client = OkHttpClient()
        try {
            withTempProxyEnv(setOf(server.address.port)) { _, cache, proxy, _ ->
                fun get(name: String, range: String?, status: Int, isMusic: Boolean = true): ByteArray {
                    val domain = if (isMusic) MusicDomainId else AnimeDomainId
                    val url = proxy.registerRemoteStream(domain, "http://127.0.0.1:${server.address.port}/$name", cacheKey = name)
                    val req = Request.Builder().url(url).apply { if (range != null) header("Range", range) }.build()
                    return client.newCall(req).execute().use {
                        assertEquals(name, status, it.code)
                        it.body!!.bytes()
                    }
                }
                for (name in listOf("fake", "fake-empty", "fake-text")) {
                    get(name, null, 502)
                    get(name, "bytes=0-", 502)
                    assertNull(cache.lookup(MusicDomainId, name))
                    assertArrayEquals(fake, get(name, null, 200, isMusic = false))
                }
                assertArrayEquals(fake, get("fake-offset", "bytes=100-", 206))
                assertNull(cache.lookup(MusicDomainId, "fake-offset"))
                assertEquals(2, get("tiny", "bytes=0-1", 206).size)
                assertNull(cache.lookup(MusicDomainId, "tiny"))
                for (name in listOf("audio", "audio-empty")) {
                    val initial = requests.get()
                    repeat(2) { assertArrayEquals(valid, get(name, "bytes=0-", 206)) }
                    assertEquals(initial + 1, requests.get())
                }
            }
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `V-6a production DefaultUpstreamAddressValidator blocks loopback RFC1918 CGNAT ULA link-local and self-port`() {
        val validator = DefaultUpstreamAddressValidator(proxyPortProvider = { 54321 })
        val blockedUrls = listOf(
            "http://127.0.0.1:8080/a.mp4",
            "http://[::1]:8080/a.mp4",
            "http://0.0.0.0:8080/a.mp4",
            "http://0.0.0.1/a.mp4",
            "http://100.64.0.1/a.mp4",
            "http://10.0.0.1/a.mp4",
            "http://172.16.0.1/a.mp4",
            "http://192.168.1.1/a.mp4",
            "http://169.254.169.254/latest/meta-data/",
            "http://[fc00::1]/a.mp4",
            "http://[fd00::1]/a.mp4",
            "http://127.0.0.1:54321/stream/self.mp4",
            "http://localhost:8080/a.mp4",
        )
        for (raw in blockedUrls) {
            var blocked = false
            try {
                validator.validateUrl(raw.toHttpUrl(), 54321)
            } catch (_: SsrfBlockedException) {
                blocked = true
            }
            assertTrue("Production DefaultUpstreamAddressValidator MUST reject $raw", blocked)
        }
        // Public IP literal must pass
        validator.validateUrl("https://93.184.216.34/video.mp4".toHttpUrl(), 54321)
    }

    @Test
    fun `V-6a loopback bind auth token forged mediaId LRU 416 faithful 200 OK SSRF symlink escape and log redaction`() {
        val upstreamHits = AtomicInteger(0)
        val crossOriginReceivedCookie = CopyOnWriteArrayList<String>()
        val fullPayload = ByteArray(12_000) { i -> ((i * 13 + 3) and 0xFF).toByte() }

        val stub1 = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val stub2 = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        try {
            stub2.createContext("/target.mp4") { ex ->
                ex.requestHeaders.getFirst("Cookie")?.let { crossOriginReceivedCookie += it }
                ex.requestHeaders.getFirst("Authorization")?.let { crossOriginReceivedCookie += it }
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, fullPayload.size.toLong())
                ex.responseBody.use { it.write(fullPayload) }
            }
            stub2.start()

            stub1.createContext("/force200.mp3") { ex ->
                upstreamHits.incrementAndGet()
                // Upstream intentionally ignores Range and returns 200 OK
                ex.responseHeaders.add("Content-Type", "audio/mpeg")
                if (ex.requestMethod == "HEAD") {
                    ex.responseHeaders.set("Content-Length", fullPayload.size.toString())
                    ex.sendResponseHeaders(200, -1)
                    ex.close()
                } else {
                    ex.sendResponseHeaders(200, fullPayload.size.toLong())
                    ex.responseBody.use { it.write(fullPayload) }
                }
            }
            stub1.createContext("/redir-cross") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:${stub2.address.port}/target.mp4")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            stub1.createContext("/redir-private") { ex ->
                ex.responseHeaders.add("Location", "http://192.168.1.99/evil.mp4")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            stub1.createContext("/evil.m3u8") { ex ->
                val body = "#EXTM3U\nfile:///etc/passwd\n".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            stub1.createContext("/huge.m3u8") { ex ->
                val body = ByteArray(DesktopLocalMediaProxy.MAX_M3U8_BYTES + 1024) { 'A'.code.toByte() }
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            stub1.createContext("/range416.wav") { ex ->
                ex.responseHeaders.add("Content-Range", "bytes */100")
                ex.sendResponseHeaders(416, -1)
                ex.close()
            }
            stub1.start()

            val allowedPorts = setOf(stub1.address.port, stub2.address.port)
            withTempProxyEnv(allowedPorts = allowedPorts, maxEntries = 4) { paths, _, proxy, logs ->
                assertTrue(proxy.bindAddress.isLoopbackAddress)
                assertEquals("127.0.0.1", proxy.bindAddress.hostAddress)

                val client = OkHttpClient()
                try {
                    val base1 = "http://127.0.0.1:${stub1.address.port}"
                    val okUrl = proxy.registerRemoteStream(MusicDomainId, "$base1/force200.mp3")

                    // 1. Missing / wrong token -> 403, 0 upstream hits
                    val badTokenUrl = okUrl.replace(Regex("/stream/[a-f0-9]{64}/"), "/stream/${"0".repeat(64)}/")
                    client.newCall(Request.Builder().url(badTokenUrl).build()).execute().use { r ->
                        assertEquals(403, r.code)
                    }
                    assertEquals(0, upstreamHits.get())

                    // 2. Forged mediaId -> 404, 0 upstream hits
                    val forgedIdUrl = okUrl.replace(Regex("/m\\d+\\."), "/m999999.")
                    client.newCall(Request.Builder().url(forgedIdUrl).build()).execute().use { r ->
                        assertEquals(404, r.code)
                    }
                    assertEquals(0, upstreamHits.get())

                    // 3. Upstream 200 OK passthrough with Range header: MUST return 200, NO forged Content-Range, exact SHA-256
                    client.newCall(Request.Builder().url(okUrl).header("Range", "bytes=0-100").build()).execute().use { r ->
                        assertEquals(200, r.code)
                        assertNull("Must NOT forge Content-Range on 200 OK", r.header("Content-Range"))
                        assertEquals(sha256(fullPayload), sha256(r.body!!.bytes()))
                    }

                    // 4. HEAD request & 416 out-of-bounds Range
                    client.newCall(Request.Builder().url(okUrl).head().build()).execute().use { r ->
                        assertEquals(200, r.code)
                        assertEquals(fullPayload.size.toString(), r.header("Content-Length"))
                        assertEquals(0, r.body!!.bytes().size)
                    }
                    val url416 = proxy.registerRemoteStream(MusicDomainId, "$base1/range416.wav")
                    client.newCall(Request.Builder().url(url416).header("Range", "bytes=999-1000").build()).execute().use { r ->
                        assertEquals(416, r.code)
                    }

                    // 5. Cross-origin 302 strips Cookie & Authorization
                    val redirCross = proxy.registerRemoteStream(
                        AnimeDomainId,
                        "$base1/redir-cross",
                        headers = mapOf("Cookie" to "secret=1", "Authorization" to "Bearer tok", "Referer" to "https://a.test/"),
                        hintExtension = "mp4",
                    )
                    client.newCall(Request.Builder().url(redirCross).build()).execute().use { r ->
                        assertEquals(200, r.code)
                        assertArrayEquals(fullPayload, r.body!!.bytes())
                    }
                    assertTrue("Cross-origin redirect must strip Cookie/Authorization, got $crossOriginReceivedCookie", crossOriginReceivedCookie.isEmpty())

                    // 6. Private redirect, malicious file:// m3u8, >2MB m3u8 blocked
                    val redirPriv = proxy.registerRemoteStream(AnimeDomainId, "$base1/redir-private", hintExtension = "mp4")
                    client.newCall(Request.Builder().url(redirPriv).build()).execute().use { r -> assertEquals(403, r.code) }

                    val evilM3u8 = proxy.registerRemoteStream(AnimeDomainId, "$base1/evil.m3u8")
                    client.newCall(Request.Builder().url(evilM3u8).build()).execute().use { r -> assertEquals(403, r.code) }

                    val hugeM3u8 = proxy.registerRemoteStream(AnimeDomainId, "$base1/huge.m3u8")
                    client.newCall(Request.Builder().url(hugeM3u8).build()).execute().use { r -> assertEquals(413, r.code) }

                    // 7. Local file containment: reject `../` AND symlink inside allowed root pointing outside root
                    val outsideFile = Files.createTempFile("kira-outside-secret-", ".mp4")
                    try {
                        Files.writeString(outsideFile, "secret")
                        var dotDotBlocked = false
                        try {
                            proxy.registerLocalFile(AnimeDomainId, paths.cacheRoot.resolve("../outside.mp4"))
                        } catch (_: SsrfBlockedException) {
                            dotDotBlocked = true
                        }
                        assertTrue("Expected ../ escape blocked", dotDotBlocked)

                        val symlinkInside = paths.cacheRoot.resolve("evil_link.mp4")
                        Files.createSymbolicLink(symlinkInside, outsideFile)
                        var symlinkBlocked = false
                        try {
                            proxy.registerLocalFile(AnimeDomainId, symlinkInside)
                        } catch (_: SsrfBlockedException) {
                            symlinkBlocked = true
                        }
                        assertTrue("Expected symlink escape blocked by toRealPath()", symlinkBlocked)
                    } finally {
                        Files.deleteIfExists(outsideFile)
                    }

                    // 8. Bounded accessOrder LRU eviction (maxEntries = 4)
                    val m1 = proxy.registerRemoteStream(AnimeDomainId, "$base1/force200.mp3?i=1")
                    val id1 = Regex("/(m\\d+)\\.").find(m1)!!.groupValues[1]
                    repeat(5) { idx ->
                        proxy.registerRemoteStream(AnimeDomainId, "$base1/force200.mp3?i=${idx + 10}")
                    }
                    assertFalse("Oldest entry $id1 should be evicted by bounded LRU", proxy.isRegisteredMediaId(id1))

                    // 9. Log redaction & canonical extension/MIME matrix
                    val redacted = proxy.redactForLog("GET $okUrl?token=abc&sig=xyz Cookie: sess=secret")
                    assertFalse(redacted.contains("sess=secret"))
                    assertFalse(redacted.contains("sig=xyz"))
                    for ((ext, expectedMime) in mapOf("mp3" to "audio/mpeg", "flac" to "audio/flac", "ogg" to "audio/ogg", "mkv" to "video/x-matroska", "m3u8" to "application/vnd.apple.mpegurl", "m4s" to "video/iso.segment")) {
                        assertEquals(expectedMime, DesktopLocalMediaProxy.mimeForExtension(ext))
                    }
                    assertTrue(logs.none { it.contains("secret=1") })
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        } finally {
            stub1.stop(0)
            stub2.stop(0)
        }
    }

    @Test
    fun `V-5b encrypted HLS recursive rewrite with EXT-X-KEY EXT-X-MAP EXT-X-MEDIA plus Range probe non-poisoning and per-domain LRU`() {
        val headerChecks = CopyOnWriteArrayList<String>()
        val fileBytes = ByteArray(40_000) { i -> ((i * 7 + 11) and 0xFF).toByte() }
        val upstreamFileHits = AtomicInteger(0)

        val stub = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        try {
            stub.createContext("/master.m3u8") { ex ->
                if (ex.requestHeaders.getFirst("Referer") == "https://anime.ref/" &&
                    ex.requestHeaders.getFirst("Cookie") == "sid=ok"
                ) {
                    headerChecks += "master"
                }
                val body = """
                    #EXTM3U
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="JP",URI="audio.m3u8"
                    #EXT-X-STREAM-INF:BANDWIDTH=1280000,AUDIO="aud"
                    child.m3u8
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            stub.createContext("/child.m3u8") { ex ->
                if (ex.requestHeaders.getFirst("Referer") == "https://anime.ref/" &&
                    ex.requestHeaders.getFirst("Cookie") == "sid=ok"
                ) {
                    headerChecks += "child"
                }
                val body = """
                    #EXTM3U
                    #EXT-X-KEY:METHOD=AES-128,URI="enc.key"
                    #EXT-X-MAP:URI="init.mp4"
                    #EXTINF:2.0,
                    seg0.ts
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            for (sub in listOf("/audio.m3u8", "/enc.key", "/init.mp4", "/seg0.ts")) {
                stub.createContext(sub) { ex ->
                    if (ex.requestHeaders.getFirst("Referer") == "https://anime.ref/" &&
                        ex.requestHeaders.getFirst("Cookie") == "sid=ok"
                    ) {
                        headerChecks += sub
                    }
                    val payload = if (sub.endsWith(".m3u8")) {
                        "#EXTM3U\n#EXTINF:2.0,\nseg0.ts\n".toByteArray()
                    } else {
                        "BINARY:$sub".toByteArray()
                    }
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
            stub.createContext("/track.flac") { ex ->
                upstreamFileHits.incrementAndGet()
                val range = ex.requestHeaders.getFirst("Range")
                if (range == "bytes=0-1") {
                    ex.responseHeaders.add("Content-Type", "audio/flac")
                    ex.responseHeaders.add("Content-Range", "bytes 0-1/${fileBytes.size}")
                    ex.sendResponseHeaders(206, 2L)
                    ex.responseBody.use { it.write(fileBytes, 0, 2) }
                } else {
                    ex.responseHeaders.add("Content-Type", "audio/flac")
                    ex.sendResponseHeaders(200, fileBytes.size.toLong())
                    ex.responseBody.use { it.write(fileBytes) }
                }
            }
            stub.start()

            withTempProxyEnv(allowedPorts = setOf(stub.address.port)) { paths, cache, proxy, _ ->
                val client = OkHttpClient()
                try {
                    val base = "http://127.0.0.1:${stub.address.port}"
                    val masterUrl = proxy.registerRemoteStream(
                        domainId = AnimeDomainId,
                        url = "$base/master.m3u8",
                        headers = mapOf("Referer" to "https://anime.ref/", "Cookie" to "sid=ok"),
                    )
                    val masterText = client.newCall(Request.Builder().url(masterUrl).build()).execute().use { it.body!!.string() }
                    val audioUrl = Regex("""URI="(http://127\.0\.0\.1:${proxy.port}/stream/[^"]+)"""").find(masterText)!!.groupValues[1]
                    val childUrl = masterText.lines().first { it.startsWith("http://127.0.0.1:${proxy.port}/stream/") }

                    client.newCall(Request.Builder().url(audioUrl).build()).execute().use { assertEquals(200, it.code) }
                    val childText = client.newCall(Request.Builder().url(childUrl).build()).execute().use { it.body!!.string() }
                    val tagUrls = Regex("""URI="(http://127\.0\.0\.1:${proxy.port}/stream/[^"]+)"""").findAll(childText).map { it.groupValues[1] }.toList()
                    val segUrl = childText.lines().first { it.startsWith("http://127.0.0.1:${proxy.port}/stream/") }
                    assertEquals(2, tagUrls.size) // #EXT-X-KEY + #EXT-X-MAP
                    for (u in tagUrls + segUrl) {
                        client.newCall(Request.Builder().url(u).build()).execute().use { assertEquals(200, it.code) }
                    }
                    assertTrue(headerChecks.containsAll(listOf("master", "child", "/audio.m3u8", "/enc.key", "/init.mp4", "/seg0.ts")))

                    // Local temporary .m3u8 under <cacheRoot> also rewrites derived child entries
                    val localM3u8 = paths.cacheRoot.resolve("sniffed_temp.m3u8")
                    Files.writeString(localM3u8, "#EXTM3U\n#EXTINF:2.0,\n$base/seg0.ts\n")
                    val localProxyUrl = proxy.registerLocalFile(
                        domainId = AnimeDomainId,
                        filePath = localM3u8,
                        headers = mapOf("Referer" to "https://anime.ref/", "Cookie" to "sid=ok"),
                    )
                    val localRewritten = client.newCall(Request.Builder().url(localProxyUrl).build()).execute().use { it.body!!.string() }
                    assertTrue(localRewritten.contains("http://127.0.0.1:${proxy.port}/stream/"))

                    // Range bytes=0-1 probe MUST NOT poison full cache; full read caches; second full read hits cache
                    val trackUrl = proxy.registerRemoteStream(
                        domainId = MusicDomainId,
                        url = "$base/track.flac",
                        cacheKey = "music:test:track_flac",
                    )
                    client.newCall(Request.Builder().url(trackUrl).header("Range", "bytes=0-1").build()).execute().use { r ->
                        assertEquals(206, r.code)
                        assertEquals(2, r.body!!.bytes().size)
                    }
                    client.newCall(Request.Builder().url(trackUrl).build()).execute().use { r ->
                        assertEquals(200, r.code)
                        assertEquals(sha256(fileBytes), sha256(r.body!!.bytes()))
                    }
                    val hitsAfterFirstFull = upstreamFileHits.get()
                    client.newCall(Request.Builder().url(trackUrl).header("Range", "bytes=0-999").build()).execute().use { r ->
                        assertEquals(206, r.code)
                        assertEquals(1000, r.body!!.bytes().size)
                    }
                    assertEquals("Second read must hit STREAM_CACHE without hitting upstream", hitsAfterFirstFull, upstreamFileHits.get())

                    // Per-domain 64KB LRU eviction in Music must NOT delete Anime stream cache
                    cache.putComplete(AnimeDomainId, "anime-keep", "video/mp4", ByteArray(20_000) { 9 })
                    cache.setQuotaBytes(MusicDomainId, 64_000L)
                    cache.putComplete(MusicDomainId, "music-evict-1", "audio/mpeg", ByteArray(35_000) { 1 })
                    Thread.sleep(15L)
                    cache.putComplete(MusicDomainId, "music-evict-2", "audio/mpeg", ByteArray(35_000) { 2 })
                    assertTrue("Anime stream cache must remain intact", cache.lookup(AnimeDomainId, "anime-keep") != null)
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        } finally {
            stub.stop(0)
        }
    }

    @Test
    fun `V-6b NIO delayed half-close succeeds trickle disconnect cancels upstream and slow read bounds ahead bytes`() {
        val pool = Executors.newCachedThreadPool()
        val delayedChunksPayload = ByteArray(64 * 1024) { i -> (i and 0xFF).toByte() }
        val slowBytesSentByUpstream = AtomicLong(0L)
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        val serverRunning = java.util.concurrent.atomic.AtomicBoolean(true)
        val disconnected = CountDownLatch(2)

        // The two abandoned responses must also unblock their writers on the upstream side.
        fun writeUntilDisconnected(send: () -> Unit) {
            try {
                send()
            } catch (_: SocketException) {
                disconnected.countDown()
            }
        }

        val acceptThread = Thread {
            while (serverRunning.get()) {
                val sock = try { server.accept() } catch (_: Throwable) { break }
                pool.execute {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@execute
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                        }
                        val out = s.getOutputStream()
                        when {
                            reqLine.contains("/delayed-halfclose.bin") -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${delayedChunksPayload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.flush()
                                // Send in 8 chunks over ~400ms (> 300ms)
                                val chunk = delayedChunksPayload.size / 8
                                for (c in 0 until 8) {
                                    Thread.sleep(50L)
                                    out.write(delayedChunksPayload, c * chunk, chunk)
                                    out.flush()
                                }
                            }
                            reqLine.contains("/trickle.bin") -> writeUntilDisconnected {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
                                out.flush()
                                val piece = ByteArray(1024) { 0x2A }
                                repeat(200) {
                                    out.write(piece)
                                    out.flush()
                                    Thread.sleep(60L)
                                }
                            }
                            reqLine.contains("/backpressure.bin") -> writeUntilDisconnected {
                                runCatching { s.sendBufferSize = 64 * 1024 }
                                val totalBytes = 16L * 1024L * 1024L
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $totalBytes\r\nConnection: close\r\n\r\n".toByteArray())
                                out.flush()
                                val block = ByteArray(32 * 1024) { 0x33 }
                                var sent = 0L
                                while (sent < totalBytes) {
                                    out.write(block)
                                    out.flush()
                                    sent += block.size
                                    slowBytesSentByUpstream.set(sent)
                                }
                            }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            withTempProxyEnv(allowedPorts = setOf(server.localPort)) { _, _, proxy, _ ->
                val base = "http://127.0.0.1:${server.localPort}"

                // 1. Delayed multi-chunk streaming response (> 300ms) with immediate client shutdownOutput() half-close
                val halfUrl = proxy.registerRemoteStream(AnimeDomainId, "$base/delayed-halfclose.bin", hintExtension = "mp4")
                val halfPath = halfUrl.toHttpUrl().encodedPath
                Socket(InetAddress.getLoopbackAddress(), proxy.port).use { sock ->
                    sock.soTimeout = 5_000
                    sock.getOutputStream().write("GET $halfPath HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                    sock.getOutputStream().flush()
                    sock.shutdownOutput() // Legitimate HTTP/1.1 half-close!
                    val all = sock.getInputStream().readBytes()
                    val sep = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
                    assertTrue("Expected valid HTTP response on half-close", sep > 0)
                    val body = all.copyOfRange(sep + 4, all.size)
                    assertEquals(sha256(delayedChunksPayload), sha256(body))
                }

                // 2. Continuous trickle stream (60ms/chunk): client closes after first chunk -> cancels upstream within 1000ms
                val trickleUrl = proxy.registerRemoteStream(AnimeDomainId, "$base/trickle.bin", hintExtension = "mp4")
                val tricklePath = trickleUrl.toHttpUrl().encodedPath
                Socket(InetAddress.getLoopbackAddress(), proxy.port).use { sock ->
                    sock.soTimeout = 3_000
                    sock.getOutputStream().write("GET $tricklePath HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                    sock.getOutputStream().flush()
                    val firstBuf = ByteArray(512)
                    val read = sock.getInputStream().read(firstBuf)
                    assertTrue("Expected first chunk from trickle stream", read > 0)
                } // Immediate Socket.close()
                var cancelledInTime = false
                val deadline = System.currentTimeMillis() + 1_000L
                while (System.currentTimeMillis() < deadline) {
                    if (proxy.activeUpstreamCount() == 0) {
                        cancelledInTime = true
                        break
                    }
                    Thread.sleep(25L)
                }
                assertTrue("Expected upstream cancelled within 1000ms, active=${proxy.activeUpstreamCount()}", cancelledInTime)

                // 3. 16 MB stream + 500ms client read stall: proxy upstream read-ahead MUST stay strictly bounded (<= 2 MB)
                val bpUrl = proxy.registerRemoteStream(AnimeDomainId, "$base/backpressure.bin", hintExtension = "mp4")
                val bpPath = bpUrl.toHttpUrl().encodedPath
                slowBytesSentByUpstream.set(0L)
                Socket(InetAddress.getLoopbackAddress(), proxy.port).use { sock ->
                    sock.receiveBufferSize = 32 * 1024
                    sock.soTimeout = 10_000
                    sock.getOutputStream().write("GET $bpPath HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                    sock.getOutputStream().flush()
                    // Read only headers + small prefix then stall 500ms
                    val hdr = ByteArray(1024)
                    val n0 = sock.getInputStream().read(hdr)
                    assertTrue(n0 > 0)
                    Thread.sleep(500L)
                    val aheadWhileStalled = slowBytesSentByUpstream.get() - n0
                    assertTrue(
                        "Expected bounded upstream read-ahead <= 2 MB during 500ms stall, got $aheadWhileStalled bytes",
                        aheadWhileStalled <= 2L * 1024L * 1024L,
                    )
                }
                assertTrue("Both abandoned upstream writers must be released", disconnected.await(3, TimeUnit.SECONDS))
            }
        } finally {
            serverRunning.set(false)
            runCatching { server.close() }
            runCatching { acceptThread.join(1_000L) }
            pool.shutdownNow()
        }
    }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
