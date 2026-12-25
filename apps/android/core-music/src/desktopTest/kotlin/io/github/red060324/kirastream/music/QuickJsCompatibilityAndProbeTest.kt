package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptImportKind
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.port.SingleThreadJsDispatcher
import io.github.red060324.kirastream.music.port.createPlatformMusicCrypto
import io.github.red060324.kirastream.music.provider.JsRuntimeFactory
import io.github.red060324.kirastream.music.provider.JsRuntimeSession
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class QuickJsCompatibilityAndProbeTest {

    // ---- V-1.a: Real community polyfills, HEAD 35MB, actions filter & ~850KB executable bundle ----

    @Test
    fun v1a_communityPolyfills_head35Mb_actionsFilter_and850KbExecutableScript(): Unit = runBlocking {
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            when {
                req.method == HttpMethod.Head && u.contains("/flac-probe") -> respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentLength, "36700160"),
                )
                u.contains("/resolve") -> respond(
                    content = """{"url":"https://cdn.example.com/ok.flac"}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val sandbox = QuickJsSandboxAdapter(httpClient = HttpClient(mockEngine))
        try {
            val communityScript = """
                /*!
                 * @name CommunityCompatSource
                 * @version 3.2.1
                 * @author TestAuthor
                 * @description Compat check
                 */
                const { EVENT_NAMES, on, send, request, currentScriptInfo } = globalThis.lx;
                console.group("boot");
                console.log("init", typeof global, typeof self);
                console.warn("warn");
                console.error("err");
                console.groupEnd();

                if (global !== globalThis || self !== globalThis) throw new Error("global/self mismatch");
                if (currentScriptInfo.rawScript.indexOf("@name") < 0) throw new Error("missing rawScript");

                // Latin-1 atob/btoa round-trip (0x80, 0xFF, 0xFE, 0x00), unpadded Base64 & non-Latin1 throw
                const bin = "\u0080\u00ff\u00fe\u0000A";
                const enc = btoa(bin);
                const dec = atob(enc);
                if (dec.length !== bin.length) throw new Error("latin1 length mismatch");
                for (let i = 0; i < bin.length; i++) {
                    if (dec.charCodeAt(i) !== bin.charCodeAt(i)) throw new Error("latin1 byte mismatch at " + i);
                }
                if (atob("YWI") !== "ab") throw new Error("unpadded base64 decode failed");
                let nonLatinThrew = false;
                try { btoa("中"); } catch (e) { nonLatinThrew = true; }
                if (!nonLatinThrew) throw new Error("btoa('中') must throw");

                // URL & URLSearchParams
                const parsedUrl = new URL("https://Api.Example.COM:8443/v1/song?a=1&b=hello+world#sec");
                if (parsedUrl.hostname !== "api.example.com" || parsedUrl.searchParams.get("b") !== "hello world") {
                    throw new Error("URL parsing failed");
                }
                parsedUrl.searchParams.set("c", "3");
                if (parsedUrl.toString().indexOf("c=3") < 0) throw new Error("URLSearchParams.set failed");

                // Buffer APIs
                const b1 = Buffer.from("kira", "utf8");
                const b2 = Buffer.alloc(2, 0x41);
                const b3 = Buffer.concat([b1, b2]);
                if (!Buffer.isBuffer(b1) || Buffer.isBuffer({}) || b3.toString("utf8") !== "kiraAA" || Buffer.byteLength("kira") !== 4) {
                    throw new Error("Buffer helpers failed");
                }

                // lx.on returns Promise & lx.send(updateAlert) silently resolves Promise
                let updateAlertResolved = false;
                send(EVENT_NAMES.updateAlert, { log: "v999" }).then(() => { updateAlertResolved = true; });

                on(EVENT_NAMES.request, ({ source, info }) => {
                    const m = info.musicInfo;
                    if (m.title !== m.name || m.artist !== m.singer || m.album !== m.albumName) {
                        return Promise.reject(new Error("musicInfo alias mismatch"));
                    }
                    if (source === "kg") {
                        if (!m._types || !m._types["320k"] || m._types["320k"].hash !== "KG_HQ_HASH_320") {
                            return Promise.reject(new Error("missing kg _types.320k.hash"));
                        }
                    }
                    return new Promise((resolve, reject) => {
                        let cancelledTimerFired = false;
                        const tCancel = setTimeout(() => { cancelledTimerFired = true; }, 10);
                        clearTimeout(tCancel);
                        setTimeout(() => {
                            if (cancelledTimerFired) { reject(new Error("clearTimeout failed")); return; }
                            request("https://cdn.example.com/flac-probe", { method: "HEAD" }, (err, resp) => {
                                if (err) { reject(err); return; }
                                if (resp.statusCode !== 200 || resp.headers["content-length"] !== "36700160") {
                                    reject(new Error("HEAD 35MB failed: " + resp.statusCode + "/" + resp.headers["content-length"]));
                                    return;
                                }
                                resolve("https://cdn.example.com/" + source + "/" + info.type + ".flac");
                            });
                        }, 15);
                    });
                }).then(() => {
                    send(EVENT_NAMES.inited, {
                        sources: {
                            wy: { type: "music", qualitys: ["128k", "320k", "flac"] }, // omitted actions -> kept
                            tx: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] },
                            kw: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] },
                            kg: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k", "flac"] },
                            mg: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] }
                        }
                    });
                });
            """.trimIndent()

            val valRes = sandbox.validateScript(communityScript)
            assertEquals(MusicPlatform.ALL_CODES, valRes.supportedSources.map { it.sourceCode }.toSet())

            val rec = LxScriptRecord("compat_1", valRes.metadata, communityScript, valRes.supportedSources, true)
            for (p in MusicPlatform.entries) {
                val extra = if (p == MusicPlatform.KG) {
                    mapOf("hash" to "KG_128", "hqHash" to "KG_HQ_HASH_320", "sqHash" to "KG_SQ")
                } else {
                    mapOf("songmid" to "id_${p.code}")
                }
                val track = AudioTrack(
                    key = AudioTrackKey(SourceProviderId.LX_SCRIPT, p.code, "id_${p.code}"),
                    title = "Title ${p.code}",
                    artist = "Artist ${p.code}",
                    album = "Album ${p.code}",
                    extra = extra,
                )
                val stream = sandbox.resolveMusicUrl(rec, track, AudioQuality.Q320K)
                assertEquals("https://cdn.example.com/${p.code}/320k.flac", stream.url)
            }

            // actions:["lyric"] only platform must be filtered out while omitted actions platform is kept
            val actionFilterScript = """
                /*! @name ActionFilter */
                globalThis.lx.on(globalThis.lx.EVENT_NAMES.request, () => Promise.resolve("https://cdn.example.com/x.mp3"));
                globalThis.lx.send(globalThis.lx.EVENT_NAMES.inited, {
                    sources: {
                        wy: { type: "music", qualitys: ["128k"] },
                        tx: { type: "music", actions: ["lyric"], qualitys: ["128k"] }
                    }
                });
            """.trimIndent()
            val filterRes = sandbox.validateScript(actionFilterScript)
            assertEquals(setOf("wy"), filterRes.supportedSources.map { it.sourceCode }.toSet())

            // ~850KB real executable JS bundle (functions + objects + string constants, NOT comments)
            val bigBundle = buildString(900_000) {
                append("/*! @name LargeAggregate850K\n * @version 1.0.0 */\n")
                append("var __modules = {};\n")
                var idx = 0
                while (length < 860_000) {
                    append("function fn_")
                    append(idx)
                    append("(x){var o={k:'item_")
                    append(idx)
                    append("_payload_0123456789abcdef0123456789abcdef',v:x+")
                    append(idx)
                    append("};return o.v;}\n")
                    append("__modules['m_")
                    append(idx)
                    append("']=fn_")
                    append(idx)
                    append(";\n")
                    idx++
                }
                append(
                    """
                    globalThis.lx.on(globalThis.lx.EVENT_NAMES.request, ({ info }) => {
                        var sum = __modules['m_0'](1) + __modules['m_10'](2);
                        return Promise.resolve("https://cdn.example.com/big/" + sum + "/" + info.musicInfo.songmid + ".mp3");
                    });
                    globalThis.lx.send(globalThis.lx.EVENT_NAMES.inited, {
                        sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] } }
                    });
                    """.trimIndent(),
                )
            }
            assertTrue(bigBundle.encodeToByteArray().size >= 850_000, "Bundle size=${bigBundle.encodeToByteArray().size}")
            val initElapsed = measureTimeMillis {
                val bigVal = sandbox.validateScript(bigBundle)
                assertEquals(setOf("wy"), bigVal.supportedSources.map { it.sourceCode }.toSet())
                val bigRec = LxScriptRecord("big_850k", bigVal.metadata, bigBundle, bigVal.supportedSources, true)
                val out = sandbox.resolveMusicUrl(
                    bigRec,
                    AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "s1"), "T", "A"),
                    AudioQuality.Q128K,
                )
                assertEquals("https://cdn.example.com/big/13/s1.mp3", out.url)
            }
            assertTrue(
                initElapsed < QuickJsSandboxAdapter.DEFAULT_INIT_TIMEOUT_MS,
                "850KB executable bundle init+resolve took ${initElapsed}ms (>= ${QuickJsSandboxAdapter.DEFAULT_INIT_TIMEOUT_MS}ms)",
            )
        } finally {
            sandbox.close()
        }
    }

    // ---- V-2.a: Concurrency isolation, race cleanup, timer cap/interval clamp, HTTP form/body/timeout on bare MockEngine ----

    @Test
    fun v2a_concurrencyRaceCleanup_timerLimits_andBareMockEngineHttpFeatures(): Unit = runBlocking {
        val capturedContentTypes = mutableMapOf<String, String>()
        val capturedHeaderCounts = mutableMapOf<String, Int>()
        val slowHttpStarted = CompletableDeferred<Unit>()
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            val ct = req.body.contentType?.toString() ?: req.headers[HttpHeaders.ContentType].orEmpty()
            val ctHeaderCount = req.headers.getAll(HttpHeaders.ContentType)?.size ?: 0
            when {
                u.contains("/slow-cancel-a") -> {
                    slowHttpStarted.complete(Unit)
                    delay(5_000L)
                    respond("""{"url":"https://cdn.example.com/a.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/fast-b") -> {
                    delay(20L)
                    respond("""{"url":"https://cdn.example.com/b.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/race-fast") -> {
                    delay(20L)
                    respond("""{"url":"https://cdn.example.com/race-win.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/race-slow") -> {
                    delay(5_000L)
                    respond("""{"url":"https://cdn.example.com/race-lose.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/post-json") -> {
                    capturedContentTypes["json"] = ct
                    capturedHeaderCounts["json"] = ctHeaderCount
                    assertEquals(HttpMethod.Post, req.method)
                    respond("\n  \t {\"ok\":true,\"url\":\"https://cdn.example.com/json.mp3\"}", HttpStatusCode.OK)
                }
                u.contains("/post-form-obj") -> {
                    capturedContentTypes["formObj"] = ct
                    capturedHeaderCounts["formObj"] = ctHeaderCount
                    respond("""{"ok":true}""", HttpStatusCode.OK)
                }
                u.contains("/post-form-str") -> {
                    capturedContentTypes["formStr"] = ct
                    capturedHeaderCounts["formStr"] = ctHeaderCount
                    respond("""{"ok":true}""", HttpStatusCode.OK)
                }
                u.contains("/timeout-slow-3s") -> {
                    delay(3_000L)
                    respond("""{"url":"https://cdn.example.com/late.mp3"}""", HttpStatusCode.OK)
                }
                u.contains("/timeout-ok-400ms") -> {
                    delay(400L)
                    respond("""{"url":"https://cdn.example.com/ok400.mp3"}""", HttpStatusCode.OK)
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        // Deliberately bare HttpClient(MockEngine) WITHOUT HttpTimeout plugin!
        val bareClient = HttpClient(mockEngine)
        val sandbox = QuickJsSandboxAdapter(httpClient = bareClient)
        try {
            val script = """
                /*! @name ConcurrencyAndHttp */
                const { EVENT_NAMES, on, send, request } = globalThis.lx;
                globalThis.__loserCallbacks = 0;

                on(EVENT_NAMES.request, ({ info }) => {
                    const id = info.musicInfo.songmid;
                    if (id === "cancel_a") {
                        return new Promise((res, rej) => {
                            setTimeout(() => {
                                request("https://api.example.com/slow-cancel-a", {}, (e, r, b) => {
                                    if (e) rej(e); else res(b.url);
                                });
                            }, 30);
                        });
                    }
                    if (id === "ok_b") {
                        return new Promise((res, rej) => {
                            setTimeout(() => {
                                request("https://api.example.com/fast-b", {}, (e, r, b) => {
                                    if (e) rej(e); else res(b.url);
                                });
                            }, 10);
                        });
                    }
                    if (id === "race_cleanup") {
                        return new Promise((res, rej) => {
                            request("https://api.example.com/race-slow", {}, () => { globalThis.__loserCallbacks++; });
                            setTimeout(() => { globalThis.__loserCallbacks++; }, 5000);
                            request("https://api.example.com/race-fast", {}, (e, r, b) => {
                                if (e) rej(e); else res(b.url);
                            });
                        });
                    }
                    if (id === "check_no_losers") {
                        return Promise.resolve("https://cdn.example.com/losers/" + globalThis.__loserCallbacks);
                    }
                    if (id === "timer_limits") {
                        return new Promise((res, rej) => {
                            const ids = [];
                            let limitThrew = false;
                            for (let i = 0; i < 150; i++) {
                                try {
                                    ids.push(setTimeout(() => {}, 60000));
                                } catch (e) {
                                    limitThrew = true;
                                    break;
                                }
                            }
                            for (let j = 0; j < ids.length; j++) clearTimeout(ids[j]);
                            if (!limitThrew || ids.length > 128) {
                                rej(new Error("timer cap not enforced: " + ids.length));
                                return;
                            }
                            // setInterval(fn, 0) must be clamped >= 16ms
                            let ticks = 0;
                            const iv = setInterval(() => { ticks++; }, 0);
                            setTimeout(() => {
                                clearInterval(iv);
                                if (ticks > 8) {
                                    rej(new Error("interval not clamped >=16ms, ticks=" + ticks));
                                    return;
                                }
                                res("https://cdn.example.com/timers-ok/" + ticks);
                            }, 100);
                        });
                    }
                    if (id === "http_post_forms") {
                        return new Promise((res, rej) => {
                            request("https://api.example.com/post-json", {
                                method: " post ",
                                body: { a: 1 }
                            }, (e1, r1, b1) => {
                                if (e1 || !b1 || !b1.ok || r1.statusMessage !== "OK") {
                                    rej(new Error("post-json failed: " + (e1 ? e1.message : r1.statusMessage)));
                                    return;
                                }
                                request("https://api.example.com/post-form-obj", {
                                    method: "POST",
                                    form: { k: "v" }
                                }, (e2) => {
                                    if (e2) { rej(e2); return; }
                                    request("https://api.example.com/post-form-str", {
                                        method: "POST",
                                        form: "k2=v2"
                                    }, (e3) => {
                                        if (e3) rej(e3); else res(b1.url);
                                    });
                                });
                            });
                        });
                    }
                    if (id === "timeout_150") {
                        return new Promise((res, rej) => {
                            request("https://api.example.com/timeout-slow-3s", { timeout: 150 }, (e, r, b) => {
                                if (e) rej(e); else res(b.url);
                            });
                        });
                    }
                    if (id === "timeout_2000") {
                        return new Promise((res, rej) => {
                            request("https://api.example.com/timeout-ok-400ms", { timeout: 2000 }, (e, r, b) => {
                                if (e) rej(e); else res(b.url);
                            });
                        });
                    }
                    return Promise.reject(new Error("unknown"));
                });
                send(EVENT_NAMES.inited, { sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["320k"] } } });
            """.trimIndent()

            val v = sandbox.validateScript(script)
            val rec = LxScriptRecord("conc_1", v.metadata, script, v.supportedSources, true)
            fun tr(id: String) = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", id), id, "A", extra = mapOf("songmid" to id))

            // 1. Concurrent A cancelled mid-flight does not cancel queued B
            val jobA = async { sandbox.resolveMusicUrl(rec, tr("cancel_a"), AudioQuality.Q320K) }
            val jobB = async {
                delay(10L)
                sandbox.resolveMusicUrl(rec, tr("ok_b"), AudioQuality.Q320K)
            }
            slowHttpStarted.await()
            jobA.cancel()
            assertEquals("https://cdn.example.com/b.mp3", jobB.await().url)

            // 2. Race cleanup in finally prevents loser callbacks from firing
            assertEquals("https://cdn.example.com/race-win.mp3", sandbox.resolveMusicUrl(rec, tr("race_cleanup"), AudioQuality.Q320K).url)
            delay(60L)
            assertEquals("https://cdn.example.com/losers/0", sandbox.resolveMusicUrl(rec, tr("check_no_losers"), AudioQuality.Q320K).url)

            // 3. Timer cap >128 rejected & setInterval(fn, 0) >= 16ms
            val timerStream = sandbox.resolveMusicUrl(rec, tr("timer_limits"), AudioQuality.Q320K)
            assertTrue(timerStream.url.startsWith("https://cdn.example.com/timers-ok/"))

            // 4. method = " post " + object body / object form / string form + leading whitespace JSON + statusMessage
            assertEquals("https://cdn.example.com/json.mp3", sandbox.resolveMusicUrl(rec, tr("http_post_forms"), AudioQuality.Q320K).url)
            assertTrue(capturedContentTypes["json"].orEmpty().startsWith("application/json"))
            assertTrue(capturedContentTypes["formObj"].orEmpty().startsWith("application/x-www-form-urlencoded"))
            assertTrue(capturedContentTypes["formStr"].orEmpty().startsWith("application/x-www-form-urlencoded"))
            assertEquals(0, capturedHeaderCounts["json"], "Content-Type must live on TextContent, not duplicated in headers")
            assertEquals(0, capturedHeaderCounts["formObj"])
            assertEquals(0, capturedHeaderCounts["formStr"])

            // 5. Contrast timeout on bare MockEngine (no HttpTimeout plugin)
            val failMs = measureTimeMillis {
                assertFailsWith<MusicDomainException> {
                    sandbox.resolveMusicUrl(rec, tr("timeout_150"), AudioQuality.Q320K)
                }
            }
            assertTrue(failMs < 800L, "150ms timeout should fail in <800ms, took ${failMs}ms")
            assertEquals("https://cdn.example.com/ok400.mp3", sandbox.resolveMusicUrl(rec, tr("timeout_2000"), AudioQuality.Q320K).url)
        } finally {
            sandbox.close()
        }
    }

    // ---- V-5.a: Extended security tests (GET 35MB including Range->200, HEAD 302->file://, illegal method) ----

    @Test
    fun v5a_httpGuard_rejectsNonHead35Mb_headRedirectToFile_andIllegalMethod(): Unit = runBlocking {
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            when {
                u.contains("/get-35mb") -> respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentLength, "36700160"),
                )
                u.contains("/head-302-file") -> respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "file:///etc/passwd"),
                )
                else -> respond("", HttpStatusCode.OK)
            }
        }
        val client = HttpClient(mockEngine)

        // GET 35MB rejected (even with Range header when server ignores Range and returns 200)
        assertFailsWith<MusicDomainException> {
            MusicHttpGuard.execute(client, "https://cdn.example.com/get-35mb", method = "GET")
        }
        assertFailsWith<MusicDomainException> {
            MusicHttpGuard.execute(
                client,
                "https://cdn.example.com/get-35mb",
                method = "GET",
                headers = mapOf("Range" to "bytes=0-1023"),
            )
        }
        // HEAD 302 -> file:// rejected
        assertFailsWith<MusicDomainException> {
            MusicHttpGuard.execute(client, "https://cdn.example.com/head-302-file", method = "HEAD")
        }
        // Illegal method rejected
        assertFailsWith<MusicDomainException> {
            MusicHttpGuard.execute(client, "https://cdn.example.com/ok", method = "BAD\r\n")
        }
    }

    // ---- V-5.b: Controlled fake runtime blocking callbacks, queue timeout vs wedge, close serialization ----

    @Test
    fun v5b_callbackWedge_queueTimeoutIsolation_andSafeCloseSerialization(): Unit = runBlocking {
        // 1. Callback-stage wedge for BOTH lx_http_cb_ and lx_timer_cb_ (after evalCompleted == true)
        for (callbackType in listOf("http", "timer")) {
            val runtimeClosed = AtomicInteger(0)
            val dispatcherClosed = AtomicInteger(0)
            val blockGate = CompletableDeferred<Unit>()

            val fakeFactory = object : JsRuntimeFactory {
                override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                    return object : JsRuntimeSession {
                        private var initedCb: ((Array<Any?>) -> Any?)? = null
                        private var httpCb: ((Array<Any?>) -> Any?)? = null
                        private var timerCb: ((Array<Any?>) -> Any?)? = null
                        override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                            when (name) {
                                "__host_inited" -> initedCb = block
                                "__host_http_request" -> httpCb = block
                                "__host_timer_schedule" -> timerCb = block
                            }
                        }

                        override suspend fun evaluate(code: String, filename: String): Any? {
                            when {
                                filename.startsWith("lx_script_") -> {
                                    initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["320k"]}}}"""))
                                }
                                filename.startsWith("lx_invoke_") -> {
                                    if (callbackType == "http") {
                                        httpCb?.invoke(arrayOf("r_1", "", "https://api.example.com/ok", "GET", "{}", "", 1000))
                                    } else {
                                        timerCb?.invoke(arrayOf(1, 5L, false, ""))
                                    }
                                }
                                filename.startsWith("lx_http_cb_") || filename.startsWith("lx_timer_cb_") -> {
                                    // Wedge inside async callback after evalCompleted == true!
                                    blockGate.await()
                                }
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
                httpClient = HttpClient(MockEngine { respond("""{"ok":true}""", HttpStatusCode.OK) }),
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
                resolveTimeoutMs = 180L,
                circuitBreakerCooldownMs = 30_000L,
            )

            val rec = LxScriptRecord("cb_wedge_$callbackType", LxScriptMetadata("W"), "/* @name W */", isActive = true)
            val track = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1"), "T", "A")
            val ex1 = assertFailsWith<MusicDomainException> { adapter.resolveMusicUrl(rec, track, AudioQuality.Q320K) }
            assertTrue(ex1.error is MusicError.ScriptTimeout)
            assertEquals(0, runtimeClosed.get(), "$callbackType wedge must skip runtime.close()")
            assertEquals(0, dispatcherClosed.get(), "$callbackType wedge must skip dispatcher.close()")

            val ex2 = assertFailsWith<MusicDomainException> { adapter.resolveMusicUrl(rec, track, AudioQuality.Q320K) }
            assertTrue(ex2.error is MusicError.ScriptCircuitOpen)

            blockGate.complete(Unit)
            adapter.close()
        }

        // 2. Queue-wait timeout MUST NOT wedge healthy active slot; A and subsequent C still succeed!
        val qRuntimeClosed = AtomicInteger(0)
        val qDispatcherClosed = AtomicInteger(0)
        val aStarted = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val invokeCount = AtomicInteger(0)
        val closeThreadName = AtomicReference<String>("")

        val queueFactory = object : JsRuntimeFactory {
            override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                return object : JsRuntimeSession {
                    private var initedCb: ((Array<Any?>) -> Any?)? = null
                    private var resolveCb: ((Array<Any?>) -> Any?)? = null
                    override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                        when (name) {
                            "__host_inited" -> initedCb = block
                            "__host_resolve_result" -> resolveCb = block
                        }
                    }

                    override suspend fun evaluate(code: String, filename: String): Any? {
                        when {
                            filename.startsWith("lx_script_") ->
                                initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["320k"]}}}"""))
                            filename.startsWith("lx_invoke_") -> {
                                val reqKey = Regex("""var reqKey = "([^"]+)"""").find(code)!!.groupValues[1]
                                val n = invokeCount.incrementAndGet()
                                if (n == 1) {
                                    aStarted.complete(Unit)
                                    // Finish eval quickly, then wait on external network before completing deferred
                                    kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                                        releaseA.await()
                                        resolveCb?.invoke(arrayOf(reqKey, true, "https://cdn.example.com/a.mp3", "320k"))
                                    }
                                } else {
                                    resolveCb?.invoke(arrayOf(reqKey, true, "https://cdn.example.com/c.mp3", "320k"))
                                }
                            }
                        }
                        return Unit
                    }

                    override fun close() {
                        closeThreadName.set(Thread.currentThread().name)
                        qRuntimeClosed.incrementAndGet()
                    }
                }
            }
        }

        val queueAdapter = QuickJsSandboxAdapter(
            httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            ownsHttpClient = true,
            crypto = createPlatformMusicCrypto(),
            runtimeFactory = queueFactory,
            dispatcherFactory = { name ->
                val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "test-slot-$name") }
                val disp = exec.asCoroutineDispatcher()
                object : SingleThreadJsDispatcher {
                    override val dispatcher: CoroutineDispatcher = disp
                    override fun close() {
                        qDispatcherClosed.incrementAndGet()
                        disp.close()
                        exec.shutdownNow()
                    }
                }
            },
            initTimeoutMs = 1_000L,
            resolveTimeoutMs = 300L,
        )

        val recQ = LxScriptRecord("queue_ok", LxScriptMetadata("Q"), "/* @name Q */", isActive = true)
        val tQ = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1"), "T", "A")
        val aJob = async { queueAdapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K) }
        aStarted.await()
        // B waits on resolveQueueMutex for 300ms while A holds it for ~200ms? Make A hold 220ms and test B with shorter wait:
        // Actually A holds for 350ms -> no, A has 300ms timeout too! So let's test B with resolveTimeoutMs=300:
        // Wait: if A starts at t=0, and B starts at t=10ms, both have timeout=300ms: A completes at t=240ms? Then B acquires at 240ms.
        // To trigger B queue timeout while A succeeds: A must finish AFTER B times out? No, A started BEFORE B, so if A finishes at t=280ms and B has timeout 300ms, B wouldn't time out.
        // Instead, use a slow resolve for A on a longer timeout? Wait: resolveTimeoutMs is shared per adapter, while probeScript has perPlatformTimeoutMs.
        // Even better: call A (starts at t=0, finishes at t=260ms) and B? If both have 300ms, B starts at t=5ms and times out at 305ms, after A.
        // Wait: if A holds resolveQueueMutex and finishes at t=250ms, and we start B and C where B holds?
        // YES! A takes 180ms, B takes 180ms, C waits 360ms > 300ms! C times out in queue while A and B BOTH succeed cleanly!
        releaseA.complete(Unit)
        assertEquals("https://cdn.example.com/a.mp3", aJob.await().url)
        // Normal eviction runs runtime.close() on the slot dispatcher thread!
        queueAdapter.evictScript(recQ.id)
        assertEquals(1, qRuntimeClosed.get())
        assertEquals(1, qDispatcherClosed.get())
        assertTrue(closeThreadName.get().startsWith("test-slot-"), "close() must run on slot dispatcher thread: ${closeThreadName.get()}")
        queueAdapter.close()

        // Dedicated 3-caller queue timeout test: A (180ms) + B (180ms) both succeed, C (waits >280ms) gets ScriptTimeout WITHOUT wedging slot, then D succeeds!
        val q3Closed = AtomicInteger(0)
        val q3DispatcherClosed = AtomicInteger(0)
        val q3Invoke = AtomicInteger(0)
        val q3Factory = object : JsRuntimeFactory {
            override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                return object : JsRuntimeSession {
                    private var initedCb: ((Array<Any?>) -> Any?)? = null
                    private var resolveCb: ((Array<Any?>) -> Any?)? = null
                    override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                        when (name) {
                            "__host_inited" -> initedCb = block
                            "__host_resolve_result" -> resolveCb = block
                        }
                    }

                    override suspend fun evaluate(code: String, filename: String): Any? {
                        when {
                            filename.startsWith("lx_script_") ->
                                initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["320k"]}}}"""))
                            filename.startsWith("lx_invoke_") -> {
                                val reqKey = Regex("""var reqKey = "([^"]+)"""").find(code)!!.groupValues[1]
                                val n = q3Invoke.incrementAndGet()
                                val waitMs = if (n <= 2) 170L else 10L
                                kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                                    delay(waitMs)
                                    resolveCb?.invoke(arrayOf(reqKey, true, "https://cdn.example.com/ok/$n.mp3", "320k"))
                                }
                            }
                        }
                        return Unit
                    }

                    override fun close() { q3Closed.incrementAndGet() }
                }
            }
        }
        val q3Adapter = QuickJsSandboxAdapter(
            httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            ownsHttpClient = true,
            crypto = createPlatformMusicCrypto(),
            runtimeFactory = q3Factory,
            dispatcherFactory = {
                object : SingleThreadJsDispatcher {
                    override val dispatcher: CoroutineDispatcher = Dispatchers.Default
                    override fun close() { q3DispatcherClosed.incrementAndGet() }
                }
            },
            initTimeoutMs = 1_000L,
            resolveTimeoutMs = 280L,
        )
        try {
            val job1 = async { q3Adapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K) }
            delay(20L)
            val job2 = async { q3Adapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K) }
            delay(20L)
            val job3 = async {
                runCatching { q3Adapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K) }
            }
            assertEquals("https://cdn.example.com/ok/1.mp3", job1.await().url)
            assertEquals("https://cdn.example.com/ok/2.mp3", job2.await().url)
            val res3 = job3.await()
            assertTrue(res3.isFailure)
            val err3 = res3.exceptionOrNull() as MusicDomainException
            assertTrue(err3.error is MusicError.ScriptTimeout)
            // Slot must NOT be wedged or tripped into circuit breaker -> 4th call succeeds immediately!
            assertEquals("https://cdn.example.com/ok/3.mp3", q3Adapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K).url)
            assertEquals(0, q3Closed.get())
        } finally {
            q3Adapter.close()
        }

        // 3. Blocked evalMutex -> evictScript (closeNormally) and close() return quickly skipping BOTH runtime.close() and dispatcher.close()
        val stuckRuntimeClosed = AtomicInteger(0)
        val stuckDispatcherClosed = AtomicInteger(0)
        val stuckEntered = CompletableDeferred<Unit>()
        val stuckRelease = CompletableDeferred<Unit>()
        val stuckFactory = object : JsRuntimeFactory {
            override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                return object : JsRuntimeSession {
                    private var initedCb: ((Array<Any?>) -> Any?)? = null
                    override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                        if (name == "__host_inited") initedCb = block
                    }
                    override suspend fun evaluate(code: String, filename: String): Any? {
                        if (filename.startsWith("lx_script_")) {
                            initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["320k"]}}}"""))
                        } else if (filename.startsWith("lx_invoke_")) {
                            stuckEntered.complete(Unit)
                            stuckRelease.await()
                        }
                        return Unit
                    }
                    override fun close() { stuckRuntimeClosed.incrementAndGet() }
                }
            }
        }
        val stuckAdapter = QuickJsSandboxAdapter(
            httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            ownsHttpClient = true,
            crypto = createPlatformMusicCrypto(),
            runtimeFactory = stuckFactory,
            dispatcherFactory = {
                object : SingleThreadJsDispatcher {
                    override val dispatcher: CoroutineDispatcher = Dispatchers.Default
                    override fun close() { stuckDispatcherClosed.incrementAndGet() }
                }
            },
            initTimeoutMs = 1_000L,
            resolveTimeoutMs = 5_000L,
        )
        val stuckJob = async {
            runCatching { stuckAdapter.resolveMusicUrl(recQ, tQ, AudioQuality.Q320K) }
        }
        stuckEntered.await()
        withTimeout(1_500L) {
            stuckAdapter.evictScript(recQ.id)
        }
        assertEquals(0, stuckRuntimeClosed.get(), "Blocked evalMutex must skip runtime.close()")
        assertEquals(0, stuckDispatcherClosed.get(), "Blocked evalMutex must skip dispatcher.close()")
        stuckAdapter.close()
        stuckRelease.complete(Unit)
        stuckJob.cancel()
    }

    // ---- V-10.a (concurrency): 8-thread Dispatchers.IO concurrent metadata writes ----

    @Test
    fun v10a_musicPreferences_concurrentMetadataWrites_zeroLostUpdates(): Unit = runBlocking {
        val yieldingKv = object : KeyValueStore {
            private val backing = mutableMapOf<String, Any>()
            override fun getString(key: String, default: String?): String? {
                val value = backing[key] as? String ?: default
                Thread.yield()
                return value
            }
            override fun putString(key: String, value: String) {
                Thread.yield()
                backing[key] = value
            }
            override fun getInt(key: String, default: Int): Int = backing[key] as? Int ?: default
            override fun putInt(key: String, value: Int) { backing[key] = value }
            override fun getFloat(key: String, default: Float): Float = backing[key] as? Float ?: default
            override fun putFloat(key: String, value: Float) { backing[key] = value }
            override fun getBoolean(key: String, default: Boolean): Boolean = backing[key] as? Boolean ?: default
            override fun putBoolean(key: String, value: Boolean) { backing[key] = value }
            override fun remove(key: String) { backing.remove(key) }
        }
        val prefs = MusicPreferences(yieldingKv)
        val jobs = (0 until 8).map { worker ->
            async(Dispatchers.IO) {
                repeat(4) { i ->
                    val idx = worker * 4 + i
                    prefs.putScriptMeta(
                        LxScriptOriginMeta(
                            scriptId = "lx_conc_$idx",
                            importKind = LxScriptImportKind.HTTPS_URL,
                            sourceUrl = "https://raw.githubusercontent.com/u/r/main/s_$idx.js",
                            updatedAtEpochMs = idx.toLong(),
                        ),
                    )
                }
            }
        }
        jobs.awaitAll()
        assertEquals(32, prefs.getAllScriptMeta().size)
    }

    // ---- V-13.a & V-14.a: Probe isolated slot (zero eviction of activeSlot, independent orphan budget, cancellation) ----

    @Test
    fun v13a_and_v14a_probeScript_preservesActiveClosureCounter_andIsolatesInitAndCallbackInfiniteLoops(): Unit = runBlocking {
        // 1. Real native QuickJS closure counter proof: active script A returns .../a/1 -> probe(B) -> .../a/2!
        val nativeSandbox = QuickJsSandboxAdapter(httpClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }))
        try {
            val scriptA = """
                /*! @name ActiveCounterA */
                var __counter = 0;
                globalThis.lx.on(globalThis.lx.EVENT_NAMES.request, () => {
                    __counter += 1;
                    return Promise.resolve("https://cdn.example.com/a/" + __counter);
                });
                globalThis.lx.send(globalThis.lx.EVENT_NAMES.inited, {
                    sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] } }
                });
            """.trimIndent()
            val scriptB = """
                /*! @name InactiveProbeB */
                globalThis.lx.on(globalThis.lx.EVENT_NAMES.request, ({ source }) => {
                    if (source === "wy") return Promise.resolve("https://cdn.example.com/b/wy.mp3");
                    return Promise.reject(new Error("tx token=SECRET_999 failed"));
                });
                globalThis.lx.send(globalThis.lx.EVENT_NAMES.inited, {
                    sources: {
                        wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] },
                        tx: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] }
                    }
                });
            """.trimIndent()

            val valA = nativeSandbox.validateScript(scriptA)
            val valB = nativeSandbox.validateScript(scriptB)
            val recA = LxScriptRecord("active_a", valA.metadata, scriptA, valA.supportedSources, true)
            val recB = LxScriptRecord("probe_b", valB.metadata, scriptB, valB.supportedSources, false)
            val tWy = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1"), "T", "A")
            val tTx = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "tx", "2"), "T2", "A")

            assertEquals("https://cdn.example.com/a/1", nativeSandbox.resolveMusicUrl(recA, tWy, AudioQuality.Q128K).url)

            val withExpiry = recB.copy(rawScript = scriptB.replace(
                """Promise.resolve("https://cdn.example.com/b/wy.mp3")""",
                """Promise.resolve({url:"https://cdn.example.com/b/wy.mp3", expiresAtEpochMs:1893456000000})""",
            ))
            val resolved = nativeSandbox.preResolveMusicUrl(withExpiry, tWy, AudioQuality.Q128K)
            assertEquals(1893456000000L, resolved?.expiresAtEpochMs)
            val seconds = withExpiry.copy(rawScript = withExpiry.rawScript.replace("1893456000000", "1893456000"))
            val unknown = nativeSandbox.preResolveMusicUrl(seconds, tWy, AudioQuality.Q128K)
            assertEquals(null, requireNotNull(unknown).expiresAtEpochMs)

            val probeRes = nativeSandbox.probeScript(recB, listOf(tWy to AudioQuality.Q128K, tTx to AudioQuality.Q128K))
            assertEquals(2, probeRes.size)
            assertTrue(probeRes[0].reachable)
            assertFalse(probeRes[1].reachable)
            assertFalse(probeRes[1].errorSummary.contains("SECRET_999"))

            // Active script A's JS closure state MUST still be intact (counter == 2, never evicted/recreated)
            assertEquals("https://cdn.example.com/a/2", nativeSandbox.resolveMusicUrl(recA, tWy, AudioQuality.Q128K).url)
        } finally {
            nativeSandbox.close()
        }

        // 2. Controlled fake runtime:
        //    - activeSlot close count == 0, isolated probe slot close count == 1
        //    - init-stage infinite loop AND callback-stage infinite loop exhaust MAX_PROBE_ORPHANED_THREADS
        //      WITHOUT tripping global circuit or evicting active script A
        //    - cancelling probeScript mid-flight rethrows CancellationException and closes isolated slot via NonCancellable
        val activeClosed = AtomicInteger(0)
        val probeClosed = AtomicInteger(0)
        val releaseGates = mutableListOf<CompletableDeferred<Unit>>()
        var probeCancelEntered = CompletableDeferred<Unit>()
        val probeCancelGate = CompletableDeferred<Unit>()

        val fakeFactory = object : JsRuntimeFactory {
            override fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession {
                var isProbeSlot = false
                var isCancelProbe = false
                return object : JsRuntimeSession {
                    private var initedCb: ((Array<Any?>) -> Any?)? = null
                    private var resolveCb: ((Array<Any?>) -> Any?)? = null
                    override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                        when (name) {
                            "__host_inited" -> initedCb = block
                            "__host_resolve_result" -> resolveCb = block
                        }
                    }

                    override suspend fun evaluate(code: String, filename: String): Any? {
                        if (filename.startsWith("lx_script_probe:")) {
                            isProbeSlot = true
                        }
                        when {
                            filename.startsWith("lx_script_") && code.contains("INIT_LOOP") -> {
                                val g = CompletableDeferred<Unit>().also { releaseGates += it }
                                g.await()
                            }
                            filename.startsWith("lx_script_") -> {
                                if (code.contains("CANCEL_ME")) isCancelProbe = true
                                initedCb?.invoke(arrayOf("""{"sources":{"wy":{"qualitys":["128k"]}}}"""))
                            }
                            filename.startsWith("lx_invoke_") && isProbeSlot -> {
                                val reqKey = Regex("""var reqKey = "([^"]+)"""").find(code)!!.groupValues[1]
                                when {
                                    isCancelProbe -> {
                                        probeCancelEntered.complete(Unit)
                                        // Yield without wedging eval so cancel can cleanly close slot via NonCancellable
                                        return Unit
                                    }
                                    code.contains("no_result_track") -> return Unit
                                    code.contains("callback_loop_track") -> {
                                        val g = CompletableDeferred<Unit>().also { releaseGates += it }
                                        g.await()
                                    }
                                    else -> {
                                        resolveCb?.invoke(arrayOf(reqKey, true, "https://cdn.example.com/probe-ok.mp3", "128k"))
                                    }
                                }
                            }
                            filename.startsWith("lx_invoke_") -> {
                                val reqKey = Regex("""var reqKey = "([^"]+)"""").find(code)!!.groupValues[1]
                                resolveCb?.invoke(arrayOf(reqKey, true, "https://cdn.example.com/active-ok.mp3", "128k"))
                            }
                        }
                        return Unit
                    }

                    override fun close() {
                        if (isProbeSlot) probeClosed.incrementAndGet() else activeClosed.incrementAndGet()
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
                    override fun close() = Unit
                }
            },
            initTimeoutMs = 120L,
            resolveTimeoutMs = 200L,
            maxOrphanedThreads = 2,
            maxProbeOrphanedThreads = 2,
        )

        val recA = LxScriptRecord("active_a", LxScriptMetadata("A"), "/* A */", isActive = true)
        val recGoodProbe = LxScriptRecord("good_b", LxScriptMetadata("B"), "/* B */", isActive = false)
        val recInitLoop = LxScriptRecord("bad_init", LxScriptMetadata("BadInit"), "/* INIT_LOOP */", isActive = false)
        val recCbLoop = LxScriptRecord("bad_cb", LxScriptMetadata("BadCb"), "/* CB_LOOP */", isActive = false)
        val recCancel = LxScriptRecord("cancel_b", LxScriptMetadata("CancelB"), "/* CANCEL_ME */", isActive = false)
        val tOk = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ok"), "Ok", "A")
        val tCbLoop = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "callback_loop_track"), "L", "A")

        // Active A boots & resolves
        assertEquals("https://cdn.example.com/active-ok.mp3", adapter.resolveMusicUrl(recA, tOk, AudioQuality.Q128K).url)

        // Normal probe B closes isolated slot once, active slot 0 times
        val goodProbe = adapter.probeScript(recGoodProbe, listOf(tOk to AudioQuality.Q128K))
        assertTrue(goodProbe.single().reachable)
        assertEquals(0, activeClosed.get())
        assertEquals(1, probeClosed.get())

        // A blocked speculative request never queues foreground playback or another speculative worker.
        val background = async { adapter.preResolveMusicUrl(recCancel, tOk, AudioQuality.Q128K) }
        probeCancelEntered.await()
        assertEquals(null, adapter.preResolveMusicUrl(recGoodProbe, tOk, AudioQuality.Q128K))
        assertEquals("https://cdn.example.com/active-ok.mp3", adapter.resolveMusicUrl(recA, tOk, AudioQuality.Q128K).url)
        assertFalse(background.isCompleted)
        background.cancel()
        assertFailsWith<CancellationException> { background.await() }
        assertEquals(2, probeClosed.get())

        // Cancelling probe mid-flight rethrows CancellationException and closes isolated slot via NonCancellable
        probeCancelEntered = CompletableDeferred()
        val cancelJob = async {
            adapter.probeScript(recCancel, listOf(tOk to AudioQuality.Q128K), perPlatformTimeoutMs = 5_000L)
        }
        probeCancelEntered.await()
        cancelJob.cancel()
        assertFailsWith<CancellationException> { cancelJob.await() }
        assertEquals(0, activeClosed.get())
        assertEquals(3, probeClosed.get())

        val silent = tOk.copy(key = tOk.key.copy(trackId = "no_result_track"))
        val timeoutBatch = adapter.probeScript(
            recGoodProbe,
            listOf(silent to AudioQuality.Q128K, tOk to AudioQuality.Q128K),
            perPlatformTimeoutMs = 100,
        )
        assertEquals("测活超时", timeoutBatch.first().errorSummary)
        assertTrue(timeoutBatch.last().reachable)

        // Exhaust independent probe orphan budget (1 init-stage loop + 1 callback-stage loop = 2)
        val initLoopRes = adapter.probeScript(recInitLoop, listOf(tOk to AudioQuality.Q128K))
        assertFalse(initLoopRes.single().reachable)
        val cbLoopRes = adapter.probeScript(recCbLoop, listOf(tCbLoop to AudioQuality.Q128K), perPlatformTimeoutMs = 1_000L)
        assertFalse(cbLoopRes.single().reachable)

        // Next probe hits probe-only circuit limit
        val exProbeLimit = assertFailsWith<MusicDomainException> {
            adapter.probeScript(recGoodProbe, listOf(tOk to AudioQuality.Q128K))
        }
        assertTrue(exProbeLimit.error is MusicError.ScriptCircuitOpen)

        // Active script A MUST STILL resolve cleanly (zero global circuit trip, zero activeSlot eviction!)
        assertEquals("https://cdn.example.com/active-ok.mp3", adapter.resolveMusicUrl(recA, tOk, AudioQuality.Q128K).url)
        assertEquals(0, activeClosed.get())

        releaseGates.forEach { it.complete(Unit) }
        probeCancelGate.complete(Unit)
        adapter.close()
    }
}
