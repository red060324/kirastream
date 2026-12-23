package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.SingleThreadJsDispatcher
import io.github.red060324.kirastream.music.port.createPlatformMusicCrypto
import io.github.red060324.kirastream.music.provider.JsRuntimeFactory
import io.github.red060324.kirastream.music.provider.JsRuntimeSession
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class QuickJsSandboxNativeTest {

    /**
     * V-1.b: Real native QuickJS executing destructured `globalThis.lx`, 5 platforms (wy/tx/kw/kg/mg),
     * utils.crypto.md5 + aesEncrypt + buffer, 2 concurrent out-of-order `lx.request` + cancelFn isolation.
     */
    @Test
    fun nativeQuickJs_destructuredLx_fivePlatforms_crypto_andConcurrentCancelRequest(): Unit = runBlocking {
        val receivedUrls = mutableListOf<String>()
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            receivedUrls += u
            when {
                u.contains("/slow-cancelled") -> {
                    delay(2_000L)
                    respond("""{"url":"https://should-not-win.example.com/a.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/fast-second") -> {
                    delay(10L)
                    respond("""{"url":"https://cdn.example.com/fast-win.flac"}""", HttpStatusCode.OK)
                }
                else -> respond(
                    """{"url":"https://cdn.example.com/track.mp3"}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        }

        val sandbox = QuickJsSandboxAdapter(httpClient = HttpClient(mockEngine))
        try {
            val script = """
                /*!
                 * @name FivePlatformTest
                 * @version 2.1.0
                 */
                const { EVENT_NAMES, on, send, request, utils } = globalThis.lx;
                on(EVENT_NAMES.request, ({ source, action, info }) => {
                    return new Promise((resolve, reject) => {
                        const sig = utils.crypto.md5(source + ":" + info.musicInfo.songmid);
                        const enc = utils.crypto.aesEncrypt(
                            utils.buffer.from("kira", "utf8"),
                            "aes-128-cbc",
                            utils.buffer.from("0123456789abcdef", "utf8"),
                            utils.buffer.from("abcdef0123456789", "utf8")
                        );
                        const encHex = utils.buffer.bufToString(enc, "hex");
                        if (!encHex || encHex.length < 16) {
                            reject(new Error("aes failed"));
                            return;
                        }
                        if (source === "wy" && info.musicInfo.songmid === "concurrent_test") {
                            let cancelledTriggered = false;
                            const cancelA = request("https://api.example.com/slow-cancelled?sig=" + sig, {}, () => {
                                cancelledTriggered = true;
                            });
                            request("https://api.example.com/fast-second?sig=" + sig, {}, (err, resp, body) => {
                                if (err) { reject(err); return; }
                                if (cancelledTriggered) { reject(new Error("cancelled callback fired")); return; }
                                resolve(body.url);
                            });
                            cancelA();
                            return;
                        }
                        request("https://api.example.com/resolve/" + source + "/" + info.musicInfo.songmid + "?sig=" + sig, {}, (err, resp, body) => {
                            if (err) reject(err);
                            else resolve(body.url + "?src=" + source + "&q=" + info.type);
                        });
                    });
                });
                send(EVENT_NAMES.inited, {
                    sources: {
                        wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k", "flac"] },
                        tx: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k", "flac"] },
                        kw: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] },
                        kg: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] },
                        mg: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] }
                    }
                });
            """.trimIndent()

            val validation = sandbox.validateScript(script)
            assertEquals("FivePlatformTest", validation.metadata.name)
            assertEquals(MusicPlatform.ALL_CODES, validation.supportedSources.map { it.sourceCode }.toSet())

            val record = LxScriptRecord(
                id = "lx_test_1",
                metadata = validation.metadata,
                rawScript = script,
                supportedSources = validation.supportedSources,
                isActive = true,
            )

            // Resolve across all 5 platforms
            for (platform in MusicPlatform.entries) {
                val track = AudioTrack(
                    key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, "id_${platform.code}"),
                    title = "Song ${platform.code}",
                    artist = "Artist",
                    extra = mapOf("songmid" to "id_${platform.code}"),
                )
                val stream = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
                assertFalse(stream.url.contains("Promise"), "Must not return raw Promise repr")
                assertEquals("https://cdn.example.com/track.mp3?src=${platform.code}&q=320k", stream.url)
            }

            // Concurrent 2-request race where A is cancelled and B resolves cleanly
            val raceTrack = AudioTrack(
                key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "concurrent_test"),
                title = "Race",
                artist = "Artist",
                extra = mapOf("songmid" to "concurrent_test"),
            )
            val raceStream = sandbox.resolveMusicUrl(record, raceTrack, AudioQuality.FLAC)
            assertEquals("https://cdn.example.com/fast-win.flac", raceStream.url)
        } finally {
            sandbox.close()
        }
    }

    /**
     * V-3.a: Real native QuickJS security & isolation:
     * - rejects file:// and >2048 returned musicUrl
     * - blocks lx.request("file://..."), content://, and https:// -> 302 -> file://
     * - never replays Set-Cookie across requests
     * - truncates >2MB chunked responses without Content-Length
     * - redacts query tokens and Cookie values in errors
     */
    @Test
    fun nativeQuickJs_securityBlocksRedirectsCookiesOversizeAndRedactsSecrets(): Unit = runBlocking {
        var secondRequestSawCookie = false
        val bigChunk = ByteArray(2 * 1024 * 1024 + 4096) { 'A'.code.toByte() }
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            if (req.headers[HttpHeaders.Cookie] != null) {
                secondRequestSawCookie = true
            }
            when {
                u.contains("/redirect-to-file") -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "file:///etc/passwd"),
                )
                u.contains("/set-cookie") -> respond(
                    content = """{"ok":true}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.SetCookie, "sid=TOP_SECRET_COOKIE; Path=/"),
                )
                u.contains("/check-cookie") -> respond(
                    content = """{"url":"https://cdn.example.com/nocookie.mp3"}""",
                    status = HttpStatusCode.OK,
                )
                u.contains("/oversize-chunked") -> respond(
                    content = bigChunk,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                )
                u.contains("/secret-fail") -> throw IllegalStateException("fail https://a.com/?token=SECRET_XYZ Cookie: sid=TOP_SECRET")
                else -> respond("""{"url":"https://cdn.example.com/ok.mp3"}""", HttpStatusCode.OK)
            }
        }

        val sandbox = QuickJsSandboxAdapter(httpClient = HttpClient(mockEngine))
        try {
            val secScript = """
                /*! @name SecTest */
                const { EVENT_NAMES, on, send, request } = globalThis.lx;
                on(EVENT_NAMES.request, ({ info }) => {
                    const id = info.musicInfo.songmid;
                    if (id === "return_file") return Promise.resolve("file:///data/local/secret.mp3");
                    if (id === "return_huge_url") return Promise.resolve("https://cdn.example.com/" + "a".repeat(2100));
                    if (id === "req_file") {
                        return new Promise((res, rej) => request("file:///etc/hosts", {}, (e) => e ? rej(e) : res("https://ok.com")));
                    }
                    if (id === "req_302_file") {
                        return new Promise((res, rej) => request("https://api.example.com/redirect-to-file", {}, (e) => e ? rej(e) : res("https://ok.com")));
                    }
                    if (id === "req_oversize") {
                        return new Promise((res, rej) => request("https://api.example.com/oversize-chunked", {}, (e) => e ? rej(e) : res("https://ok.com")));
                    }
                    if (id === "req_secret_err") {
                        return new Promise((res, rej) => request("https://api.example.com/secret-fail?token=SECRET_XYZ", {}, (e) => e ? rej(e) : res("https://ok.com")));
                    }
                    if (id === "req_cookie_pair") {
                        return new Promise((res, rej) => {
                            request("https://api.example.com/set-cookie", {}, (e1) => {
                                if (e1) { rej(e1); return; }
                                request("https://api.example.com/check-cookie", {}, (e2, r2, b2) => {
                                    if (e2) rej(e2); else res(b2.url);
                                });
                            });
                        });
                    }
                    throw new Error("boom");
                });
                send(EVENT_NAMES.inited, {
                    sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["320k"] } }
                });
            """.trimIndent()

            val valRes = sandbox.validateScript(secScript)
            val rec = LxScriptRecord("sec_1", valRes.metadata, secScript, valRes.supportedSources, true)

            fun track(id: String) = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", id), id, "A", extra = mapOf("songmid" to id))

            assertFailsWith<MusicDomainException> { sandbox.resolveMusicUrl(rec, track("return_file"), AudioQuality.Q320K) }
            assertFailsWith<MusicDomainException> { sandbox.resolveMusicUrl(rec, track("return_huge_url"), AudioQuality.Q320K) }
            assertFailsWith<MusicDomainException> { sandbox.resolveMusicUrl(rec, track("req_file"), AudioQuality.Q320K) }
            assertFailsWith<MusicDomainException> { sandbox.resolveMusicUrl(rec, track("req_302_file"), AudioQuality.Q320K) }
            assertFailsWith<MusicDomainException> { sandbox.resolveMusicUrl(rec, track("req_oversize"), AudioQuality.Q320K) }

            val errEx = assertFailsWith<MusicDomainException> {
                sandbox.resolveMusicUrl(rec, track("req_secret_err"), AudioQuality.Q320K)
            }
            assertFalse(errEx.error.userMessage.contains("SECRET_XYZ"), "Query token must be redacted: ${errEx.error.userMessage}")
            assertFalse(errEx.error.userMessage.contains("TOP_SECRET"), "Cookie secret must be redacted: ${errEx.error.userMessage}")

            val cookieStream = sandbox.resolveMusicUrl(rec, track("req_cookie_pair"), AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/nocookie.mp3", cookieStream.url)
            assertFalse(secondRequestSawCookie, "Set-Cookie must never be persisted or replayed")
        } finally {
            sandbox.close()
        }
    }

    /**
     * V-3.a: Controlled wedged eval skips QuickJs.close() (avoiding spinlock freeze) and opens circuit breaker,
     * while normal exit always calls paired runtime.close() + dispatcher.close().
     */
    @Test
    fun wedgedEval_skipsSpinningClose_andTripsCircuitBreaker(): Unit = runBlocking {
        val runtimeClosed = AtomicInteger(0)
        val dispatcherClosed = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val fakeFactory = object : JsRuntimeFactory {
            override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                return object : JsRuntimeSession {
                    private var initedCb: ((Array<Any?>) -> Any?)? = null
                    override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                        if (name == "__host_inited") initedCb = block
                    }
                    override suspend fun evaluate(code: String, filename: String): Any? {
                        if (filename.startsWith("lx_script_")) {
                            initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["320k"]}}}"""))
                            return Unit
                        }
                        if (filename.startsWith("lx_invoke_")) {
                            // Simulate synchronous infinite loop wedging eval
                            gate.await()
                        }
                        return Unit
                    }
                    override fun close() {
                        runtimeClosed.incrementAndGet()
                    }
                }
            }
        }

        val adapter = QuickJsSandboxAdapter(
            httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            ownsHttpClient = true,
            crypto = createPlatformMusicCrypto(),
            runtimeFactory = fakeFactory,
            dispatcherFactory = {
                object : SingleThreadJsDispatcher {
                    override val dispatcher: CoroutineDispatcher = Dispatchers.Default
                    override fun close() { dispatcherClosed.incrementAndGet() }
                }
            },
            initTimeoutMs = 1_000L,
            resolveTimeoutMs = 120L,
            circuitBreakerCooldownMs = 30_000L,
        )

        val rec = LxScriptRecord(
            id = "wedged_script",
            metadata = LxScriptMetadata("Wedged"),
            rawScript = "/* @name Wedged */",
            isActive = true,
        )
        val track = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1"), "T", "A")

        // First call times out while eval is wedged -> MUST NOT call close() (spinlock protection)
        val ex1 = assertFailsWith<MusicDomainException> {
            adapter.resolveMusicUrl(rec, track, AudioQuality.Q320K)
        }
        assertTrue(ex1.error is MusicError.ScriptTimeout)
        assertEquals(0, runtimeClosed.get(), "Must skip spinning runtime.close() on wedged slot")
        assertEquals(0, dispatcherClosed.get(), "Must skip blocking dispatcher.close() on wedged slot")

        // Second immediate call hits circuit breaker without spawning another thread
        val ex2 = assertFailsWith<MusicDomainException> {
            adapter.resolveMusicUrl(rec, track, AudioQuality.Q320K)
        }
        assertTrue(ex2.error is MusicError.ScriptCircuitOpen)

        gate.complete(Unit)
        adapter.close()
    }
}
