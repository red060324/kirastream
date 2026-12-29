package io.github.red060324.kirastream.desktop.shared

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.ProxyUpstreamFailure
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.MusicDomainId
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.*

class DesktopRedirectTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun testCertificate(root: Path): Pair<SSLContext, X509TrustManager> {
        val path = root.resolve("temporary.p12")
        val password = "ephemeral"
        val cmd = Path.of(System.getProperty("java.home"), "bin", "keytool")
        val process = ProcessBuilder(
            cmd.toString(), "-genkeypair", "-storetype", "PKCS12", "-keystore", path.toString(),
            "-alias", "test", "-keyalg", "EC", "-validity", "2", "-storepass", password,
            "-dname", "CN=a.example.test", "-ext", "SAN=dns:a.example.test,dns:b.example.test",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
        val keys = KeyStore.getInstance("PKCS12")
        Files.newInputStream(path).use { keys.load(it, password.toCharArray()) }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keys, password.toCharArray())
        }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) } to
            tm.trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    @Test
    fun `V-5a authenticated HTTPS redirects and HLS keep only safe headers across origins and reject downgrades`() {
        val root = tmp.root.toPath()
        val (ssl, trust) = testCertificate(root)
        val address = InetSocketAddress("127.0.0.1", 0)
        val tls = HttpsServer.create(address, 0).apply { httpsConfigurator = HttpsConfigurator(ssl) }
        val plain = HttpServer.create(address, 0)
        val a = "https://a.example.test:${tls.address.port}"
        val b = "https://b.example.test:${tls.address.port}"
        val insecure = "http://a.example.test:${plain.address.port}"
        val headers = mapOf("Authorization" to "Bearer private", "Cookie" to "sid=abc", "X-Token" to "token",
            "User-Agent" to "fixture-agent", "Referer" to "https://a.example.test/")
        val observed = ConcurrentHashMap<String, Map<String, String?>>()
        fun handle(exchange: HttpExchange) = exchange.use {
            val path = exchange.requestURI.path
            observed[path] = headers.mapValues { (name, _) -> exchange.requestHeaders.getFirst(name) }
            val redirect = when (path) {
                "/begin.mp3" -> "$b/bounce.mp3"
                "/bounce.mp3" -> "$a/back.mp3"
                "/http.mp3" -> "http://b.example.test:${plain.address.port}/external.mp3"
                "/mixed.mp3" -> "$insecure/forbidden.mp3"
                "/master.m3u8" -> "$b/index.m3u8"
                else -> null
            }
            if (redirect != null) {
                it.responseHeaders.add("Location", redirect)
                it.sendResponseHeaders(302, -1)
            } else {
                val body = when (path) {
                    "/index.m3u8" -> "#EXTM3U\n#EXTINF:4,\n$a/part.ts\n#EXT-X-ENDLIST\n"
                    "/downgrade.m3u8" -> "#EXTM3U\n#EXT-X-MAP:URI=\"$insecure/forbidden.ts\"\n"
                    "/denied.mp3" -> "<html>not music</html>"
                    else -> "ID3-synthetic-data"
                }.toByteArray()
                it.responseHeaders.add("Content-Type", when {
                    path.endsWith("m3u8") -> "application/vnd.apple.mpegurl"
                    path == "/denied.mp3" -> "text/html"
                    else -> "audio/mpeg"
                })
                it.sendResponseHeaders(200, if (it.requestMethod == "HEAD") -1 else body.size.toLong())
                if (it.requestMethod != "HEAD") it.responseBody.write(body)
            }
        }
        for (server in listOf(tls, plain)) {
            server.createContext("/", ::handle)
            server.start()
        }
        val client = OkHttpClient()
        val paths = DesktopStoragePaths(tempPorts(root).appDirs).apply {
            ensureDomainDirectories(AnimeDomainId)
            ensureDomainDirectories(MusicDomainId)
        }
        try {
            DesktopLocalMediaProxy(
                streamCache = DomainStreamCache(paths), allowedLocalRoots = listOf(root),
                addressValidator = localOnly(tls.address.port, plain.address.port),
                okHttpClientConfigurer = { sslSocketFactory(ssl.socketFactory, trust) },
            ).use { proxy ->
                fun request(url: String, code: Int = 200, head: Boolean = false): String {
                    val req = Request.Builder().url(url).apply { if (head) head() }.build()
                    return client.newCall(req).execute().use {
                        assertEquals(url.substringAfterLast('/'), code, it.code)
                        it.body!!.string()
                    }
                }
                fun assertFiltered(path: String, secure: Boolean) {
                    val seen = checkNotNull(observed[path])
                    for ((name, value) in headers) {
                        if (secure && name in listOf("User-Agent", "Referer")) assertEquals(value, seen[name])
                        else if (name == "User-Agent") assertNotEquals(value, seen[name])
                        else assertNull("$path leaked $name", seen[name])
                    }
                }
                request(proxy.registerRemoteStream(MusicDomainId, "$a/begin.mp3", headers))
                assertEquals(headers, observed["/begin.mp3"])
                assertFiltered("/bounce.mp3", true)
                assertFiltered("/back.mp3", true)
                request(proxy.registerRemoteStream(MusicDomainId, "$insecure/http.mp3", headers))
                assertFiltered("/external.mp3", false)
                val playlist = request(proxy.registerRemoteStream(AnimeDomainId, "$a/master.m3u8", headers))
                request(playlist.lines().single { it.startsWith("http") })
                assertFiltered("/index.m3u8", true)
                assertFiltered("/part.ts", true)
                for (path in listOf("mixed.mp3", "downgrade.m3u8")) {
                    val url = proxy.registerRemoteStream(AnimeDomainId, "$a/$path", headers)
                    request(url, 403)
                    val id = url.substringAfterLast('/').substringBefore('.')
                    assertEquals(ProxyUpstreamFailure.SsrfBlocked, proxy.consumeFailure(id))
                    assertNull(proxy.consumeFailure(id))
                }
                assertFalse(observed.keys.any { it.startsWith("/forbidden") })
                val head = proxy.registerRemoteStream(MusicDomainId, "$a/denied.mp3")
                request(head, head = true)
                assertNull(proxy.consumeFailure(head.substringAfterLast('/').substringBefore('.')))
                request(head, 502)
                assertEquals(ProxyUpstreamFailure.NonAudio, proxy.consumeFailure(head.substringAfterLast('/').substringBefore('.')))
            }
        } finally {
            tls.stop(0)
            plain.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
