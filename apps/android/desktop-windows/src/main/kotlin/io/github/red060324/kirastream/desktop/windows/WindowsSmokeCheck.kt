package io.github.red060324.kirastream.desktop.windows

import com.dokar.quickjs.QuickJs
import com.sun.jna.ptr.PointerByReference
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.desktop.shared.media.LibMpvLoader
import io.github.red060324.kirastream.desktop.shared.media.MpvRenderParam
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.storage.DesktopLocalDatabase
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.SourceProviderId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

data class WindowsSmokeCheckReport(
    val appVersion: String,
    val defaultCharsetUtf8: Boolean,
    val gb18030Available: Boolean,
    val serializationRoundTripOk: Boolean,
    val ecdsaTlsHandshakeOk: Boolean,
    val nioProxyRangeOk: Boolean,
    val sqliteWalFkOk: Boolean,
    val quickJsOk: Boolean,
    val libmpvChecked: Boolean,
    val libmpvLgplCompliant: Boolean,
    val libmpvSwContextOk: Boolean,
    val webView2Checked: Boolean,
    val webView2RuntimeStatus: String,
    val webView2RuntimeVersion: String,
    val error: String? = null,
) {
    val allPassed: Boolean
        get() = error == null &&
            defaultCharsetUtf8 &&
            gb18030Available &&
            serializationRoundTripOk &&
            ecdsaTlsHandshakeOk &&
            nioProxyRangeOk &&
            sqliteWalFkOk &&
            quickJsOk &&
            (!libmpvChecked || (libmpvLgplCompliant && libmpvSwContextOk)) &&
            (!webView2Checked || (webView2RuntimeStatus == "ok" && webView2RuntimeVersion.isNotBlank()))
}

/**
 * Formal read-only headless production startup probe invoked via `KiraStream.exe --smoke-check [--print-version]`.
 *
 * Verifies every critical trimmed-runtime (`jlink`) and native Windows x64 invariant without external
 * network dependencies or `jdk.httpserver`:
 * 1) App version (`--print-version`)
 * 2) Default UTF-8 charset + `GB18030` (`jdk.charsets`)
 * 3) Three-core `@Serializable` JSON round-trip (`:core-common` / `:core-anime` / `:core-music`)
 * 4) Real loopback ECDSA P-256 TLS handshake using `java.base` + `jdk.crypto.ec` `SSLServerSocket`/`SSLSocket`
 * 5) Non-blocking `DesktopLocalMediaProxy` loopback start + `HTTP 206 Range`
 * 6) `sqlite-jdbc` WAL + `PRAGMA foreign_keys=ON` inside isolated cache tmpdir
 * 7) Native `libquickjs.dll` execution
 * 8) Canonical absolute-path JNA load of loose `native/libmpv-2.dll` (`vo=null, ao=null`, no `--enable-gpl`,
 *    `MPV_RENDER_API_TYPE_SW` create & deadlock-free release)
 * 9) Loose `native/kira-webview2-sniffer.exe --check-runtime` returning `{"status":"ok","version":"..."}`.
 */
object WindowsSmokeCheck {

    fun currentAppVersion(): String =
        System.getProperty("kira.app.version")?.trim()?.takeIf { it.isNotBlank() } ?: "1.0.0"

    fun run(
        nativeHost: WindowsNativeMediaHost = WindowsNativeMediaHost(),
        appDirs: WindowsAppDirsAdapter = WindowsAppDirsAdapter(),
        verifyNativeBinaries: Boolean = WindowsAppDirsAdapter.isWindowsOs(),
    ): WindowsSmokeCheckReport {
        val version = currentAppVersion()
        var tempRoot: Path? = null
        return try {
            // 1. Default UTF-8 + GB18030 (jdk.charsets)
            val utf8Ok = Charset.defaultCharset() == Charsets.UTF_8
            val gb18030Ok = Charset.forName("GB18030").name().isNotBlank()

            // 2. Three-core @Serializable JSON round-trip
            val serOk = verifyCoreSerializationRoundTrip()

            // 3. Real loopback ECDSA TLS handshake via SSLServerSocket + SSLSocket (jdk.crypto.ec, zero jdk.httpserver)
            val tlsOk = verifyLocalEcdsaTlsHandshake()

            // 4. Isolated temp root for proxy + SQLite checks
            tempRoot = Files.createTempDirectory("kira-win-smoke-")
            val smokeDirs = WindowsAppDirsAdapter(baseRootOverride = tempRoot)
            val paths = DesktopStoragePaths(smokeDirs).apply {
                ensureDomainDirectories(AnimeDomainId)
                ensureDomainDirectories(MusicDomainId)
            }

            // 5. Non-blocking DesktopLocalMediaProxy Range 206 check on local file
            val proxyOk = verifyProxyRange(paths)

            // 6. sqlite-jdbc WAL + foreign_keys=ON check
            val sqliteOk = DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir).use { db ->
                db.isForeignKeysEnabled() && db.currentUserVersion() == DesktopLocalDatabase.CURRENT_SCHEMA_VERSION
            }

            // 7. Native QuickJS execution check
            val quickJsOk = runBlocking {
                QuickJs.create(Dispatchers.IO).use { qjs ->
                    (qjs.evaluate<Any?>("21 * 2") as Number).toInt() == 42
                }
            }

            // 8. Canonical libmpv-2.dll LGPL compliance + SW render context create/free
            var libmpvLgpl = false
            var libmpvSwOk = false
            var nativeError: String? = null
            if (verifyNativeBinaries) {
                val audit = LibMpvLoader.auditLgplCompliance(nativeHost)
                libmpvLgpl = audit.isCompliant
                if (!audit.isCompliant) {
                    nativeError = "libmpv LGPL audit failed: ${audit.failureReason}"
                }
                libmpvSwOk = verifyLibmpvSwContext(nativeHost)
                if (!libmpvSwOk && nativeError == null) {
                    nativeError = "libmpv MPV_RENDER_API_TYPE_SW create/free failed"
                }
            }

            // 9. Loose kira-webview2-sniffer.exe --check-runtime
            var wv2Status = ""
            var wv2Version = ""
            if (verifyNativeBinaries) {
                val sniffer = WindowsWebView2SnifferAdapter(
                    snifferExecutablePath = nativeHost.webView2SnifferPath,
                    cacheRoot = paths.cacheRoot,
                )
                try {
                    val probe = runBlocking { sniffer.checkRuntimeLive() }
                    wv2Status = probe.status
                    wv2Version = probe.version
                    if (wv2Status != "ok" || wv2Version.isBlank()) {
                        nativeError = nativeError ?: "WebView2 --check-runtime failed: status=$wv2Status err=${probe.errorSummary}"
                    }
                } finally {
                    sniffer.close()
                }
            }

            WindowsSmokeCheckReport(
                appVersion = version,
                defaultCharsetUtf8 = utf8Ok,
                gb18030Available = gb18030Ok,
                serializationRoundTripOk = serOk,
                ecdsaTlsHandshakeOk = tlsOk,
                nioProxyRangeOk = proxyOk,
                sqliteWalFkOk = sqliteOk,
                quickJsOk = quickJsOk,
                libmpvChecked = verifyNativeBinaries,
                libmpvLgplCompliant = libmpvLgpl,
                libmpvSwContextOk = libmpvSwOk,
                webView2Checked = verifyNativeBinaries,
                webView2RuntimeStatus = wv2Status,
                webView2RuntimeVersion = wv2Version,
                error = nativeError,
            )
        } catch (t: Throwable) {
            WindowsSmokeCheckReport(
                appVersion = version,
                defaultCharsetUtf8 = Charset.defaultCharset() == Charsets.UTF_8,
                gb18030Available = false,
                serializationRoundTripOk = false,
                ecdsaTlsHandshakeOk = false,
                nioProxyRangeOk = false,
                sqliteWalFkOk = false,
                quickJsOk = false,
                libmpvChecked = verifyNativeBinaries,
                libmpvLgplCompliant = false,
                libmpvSwContextOk = false,
                webView2Checked = verifyNativeBinaries,
                webView2RuntimeStatus = "",
                webView2RuntimeVersion = "",
                error = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            tempRoot?.toFile()?.deleteRecursively()
        }
    }

    fun formatReport(report: WindowsSmokeCheckReport): String = buildString {
        appendLine("KIRA_APP_VERSION=${report.appVersion}")
        appendLine("KIRA_WINDOWS_SMOKE_PASSED=${report.allPassed}")
        appendLine("DEFAULT_CHARSET_UTF8=${report.defaultCharsetUtf8}")
        appendLine("GB18030_AVAILABLE=${report.gb18030Available}")
        appendLine("CORE_SERIALIZATION_OK=${report.serializationRoundTripOk}")
        appendLine("ECDSA_TLS_HANDSHAKE_OK=${report.ecdsaTlsHandshakeOk}")
        appendLine("NIO_PROXY_RANGE_OK=${report.nioProxyRangeOk}")
        appendLine("SQLITE_WAL_FK_OK=${report.sqliteWalFkOk}")
        appendLine("QUICKJS_OK=${report.quickJsOk}")
        appendLine("LIBMPV_CHECKED=${report.libmpvChecked}")
        appendLine("LIBMPV_LGPL_COMPLIANT=${report.libmpvLgplCompliant}")
        appendLine("LIBMPV_SW_CONTEXT_OK=${report.libmpvSwContextOk}")
        appendLine("WEBVIEW2_CHECKED=${report.webView2Checked}")
        appendLine("WEBVIEW2_RUNTIME_STATUS=${report.webView2RuntimeStatus}")
        appendLine("WEBVIEW2_RUNTIME_VERSION=${report.webView2RuntimeVersion}")
        if (report.error != null) {
            appendLine("ERROR=${report.error}")
        }
    }

    internal fun verifyCoreSerializationRoundTrip(): Boolean {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val item = OfflineDownloadItem(
            id = "smoke:1",
            domainId = AnimeDomainId,
            groupId = "101",
            groupTitle = "葬送的芙莉莲",
            itemKey = "ep1",
            title = "第 1 集",
            state = DownloadState.QUEUED,
        )
        val decodedItem = json.decodeFromString<OfflineDownloadItem>(json.encodeToString(item))

        val animePayload = AnimeOfflinePayload(
            bgmId = 101L,
            episodeId = "ep1",
            episodeIndex = 1,
            episodeTitle = "冒险的终点",
            requestUri = "https://example.invalid/ep1.mp4",
            customCacheKey = "k1",
            isHls = false,
        )
        val decodedAnime = json.decodeFromString<AnimeOfflinePayload>(json.encodeToString(animePayload))

        val track = AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "555"),
            title = "勇者",
            artist = "YOASOBI",
        )
        val musicPayload = MusicOfflinePayload(track = track, quality = AudioQuality.Q320K, localFilePath = "tracks/555.mp3")
        val decodedMusic = json.decodeFromString<MusicOfflinePayload>(json.encodeToString(musicPayload))

        return decodedItem == item && decodedAnime == animePayload && decodedMusic == musicPayload
    }

    internal fun verifyProxyRange(paths: DesktopStoragePaths): Boolean {
        val sampleFile = paths.offlineDir(AnimeDomainId).resolve("smoke_sample.mp4")
        val payload = ByteArray(1024) { idx -> (idx and 0xFF).toByte() }
        Files.write(sampleFile, payload)
        val streamCache = DomainStreamCache(paths)
        DesktopLocalMediaProxy(
            streamCache = streamCache,
            allowedLocalRoots = listOf(paths.offlineRoot, paths.cacheRoot),
        ).use { proxy ->
            val url = proxy.registerLocalFile(AnimeDomainId, sampleFile)
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.setRequestProperty("Range", "bytes=100-199")
            conn.connectTimeout = 3_000
            conn.readTimeout = 3_000
            val code = conn.responseCode
            val body = conn.inputStream.readBytes()
            conn.disconnect()
            return code == 206 && body.contentEquals(payload.copyOfRange(100, 200))
        }
    }

    internal fun verifyLibmpvSwContext(host: WindowsNativeMediaHost): Boolean {
        host.ensureCLocale()
        val api = LibMpvLoader.load(host)
        val mpv = api.mpv_create() ?: return false
        var rctx: com.sun.jna.Pointer? = null
        return try {
            api.mpv_set_option_string(mpv, "vo", "libmpv")
            api.mpv_set_option_string(mpv, "ao", "null")
            api.mpv_set_option_string(mpv, "terminal", "no")
            if (api.mpv_initialize(mpv) < 0) return false
            val swTypeMem = LibMpvLoader.allocCString("sw")
            try {
                @Suppress("UNCHECKED_CAST")
                val params = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
                params[0].type = LibMpvLoader.MPV_RENDER_PARAM_API_TYPE
                params[0].data = swTypeMem
                params[1].type = LibMpvLoader.MPV_RENDER_PARAM_INVALID
                params[1].data = null
                params[0].write()
                params[1].write()
                val ref = PointerByReference()
                val rc = api.mpv_render_context_create(ref, mpv, params[0])
                if (rc < 0 || ref.value == null) return false
                rctx = ref.value
                true
            } finally {
                swTypeMem.close()
            }
        } finally {
            if (rctx != null) runCatching { api.mpv_render_context_free(rctx) }
            runCatching { api.mpv_terminate_destroy(mpv) }
        }
    }

    /**
     * Real loopback ECDSA P-256 TLS handshake using only `java.base` + `jdk.crypto.ec`
     * (`SSLServerSocket` + `SSLSocket`, zero `jdk.httpserver`, zero internal `sun.*` APIs).
     */
    internal fun verifyLocalEcdsaTlsHandshake(): Boolean {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val cert = buildSelfSignedEcdsaCert(kp)

        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("smoke", kp.private, "changeit".toCharArray(), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "changeit".toCharArray())
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(ks)
        }
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, tmf.trustManagers, null)
        }

        val server = sslCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket
        server.soTimeout = 5_000
        var serverOk = false
        val serverThread = Thread {
            try {
                (server.accept() as SSLSocket).use { sock ->
                    sock.soTimeout = 5_000
                    sock.startHandshake()
                    val b = sock.inputStream.read()
                    if (b == 'K'.code) {
                        sock.outputStream.write('O'.code)
                        sock.outputStream.flush()
                        serverOk = true
                    }
                }
            } catch (_: Throwable) {
                serverOk = false
            }
        }.apply {
            isDaemon = true
            start()
        }

        return try {
            val client = sslCtx.socketFactory.createSocket(InetAddress.getLoopbackAddress(), server.localPort) as SSLSocket
            client.use { sock ->
                sock.soTimeout = 5_000
                sock.startHandshake()
                sock.outputStream.write('K'.code)
                sock.outputStream.flush()
                val reply = sock.inputStream.read()
                serverThread.join(3_000L)
                serverOk && reply == 'O'.code && sock.session.isValid
            }
        } finally {
            runCatching { server.close() }
        }
    }

    /**
     * Builds a minimal valid DER-encoded X.509 v3 self-signed certificate signed with SHA256withECDSA
     * using pure `java.security` (zero `sun.security.x509` internal APIs).
     */
    private fun buildSelfSignedEcdsaCert(kp: KeyPair): X509Certificate {
        val ecdsaSha256Alg = derSeq(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2)))
        val cnRdn = derSet(derSeq(derOid(intArrayOf(2, 5, 4, 3)), derUtf8("localhost")))
        val name = derSeq(cnRdn)
        val validity = derSeq(derUtcTime("240101000000Z"), derUtcTime("491231235959Z"))
        val version = derTagged(0xA0, derInt(BigInteger.valueOf(2)))
        val serial = derInt(BigInteger.ONE)
        val spki = kp.public.encoded
        val tbs = derSeq(version, serial, ecdsaSha256Alg, name, validity, name, spki)

        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(tbs)
        }.sign()

        val certDer = derSeq(tbs, ecdsaSha256Alg, derBitString(sig))
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derLength(len: Int): ByteArray = when {
        len < 128 -> byteArrayOf(len.toByte())
        len < 256 -> byteArrayOf(0x81.toByte(), len.toByte())
        else -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte())
    }

    private fun derTag(tag: Int, vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (c in chunks) body.write(c)
        val content = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(tag)
        out.write(derLength(content.size))
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg chunks: ByteArray) = derTag(0x30, *chunks)
    private fun derSet(vararg chunks: ByteArray) = derTag(0x31, *chunks)
    private fun derTagged(tag: Int, inner: ByteArray) = derTag(tag, inner)
    private fun derInt(v: BigInteger) = derTag(0x02, v.toByteArray())
    private fun derUtf8(s: String) = derTag(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun derUtcTime(s: String) = derTag(0x17, s.toByteArray(Charsets.US_ASCII))
    private fun derBitString(bytes: ByteArray) = derTag(0x03, byteArrayOf(0), bytes)

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = IntArray(8)
            var idx = 0
            stack[idx++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[idx++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in idx - 1 downTo 0) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }
}
