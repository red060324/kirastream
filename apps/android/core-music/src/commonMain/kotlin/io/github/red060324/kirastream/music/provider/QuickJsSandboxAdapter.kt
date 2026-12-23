package io.github.red060324.kirastream.music.provider

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomBytes
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicCryptoPort
import io.github.red060324.kirastream.music.port.SingleThreadJsDispatcher
import io.github.red060324.kirastream.music.port.createPlatformMusicCrypto
import io.github.red060324.kirastream.music.port.createSingleThreadJsDispatcher
import io.ktor.client.HttpClient
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal interface JsRuntimeSession {
    fun registerFunction(name: String, block: (Array<Any?>) -> Any?)
    suspend fun evaluate(code: String, filename: String): Any?
    fun close()
}

internal interface JsRuntimeFactory {
    fun create(dispatcher: CoroutineDispatcher, memoryLimitBytes: Long, maxStackBytes: Long): JsRuntimeSession
}

internal object QuickJsRuntimeFactory : JsRuntimeFactory {
    override fun create(
        dispatcher: CoroutineDispatcher,
        memoryLimitBytes: Long,
        maxStackBytes: Long,
    ): JsRuntimeSession {
        val qjs = QuickJs.create(jobDispatcher = dispatcher)
        qjs.memoryLimit = memoryLimitBytes
        qjs.maxStackSize = maxStackBytes
        return object : JsRuntimeSession {
            override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                qjs.function(name) { args -> block(args) }
            }

            override suspend fun evaluate(code: String, filename: String): Any? =
                qjs.evaluate<Any?>(code = code, filename = filename)

            override fun close() {
                qjs.close()
            }
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
class QuickJsSandboxAdapter internal constructor(
    private val httpClient: HttpClient,
    private val ownsHttpClient: Boolean,
    private val crypto: MusicCryptoPort,
    private val runtimeFactory: JsRuntimeFactory,
    private val dispatcherFactory: (String) -> SingleThreadJsDispatcher,
    private val initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
    private val resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    private val circuitBreakerCooldownMs: Long = DEFAULT_CIRCUIT_COOLDOWN_MS,
    private val maxOrphanedThreads: Int = MAX_ORPHANED_THREADS,
) : JsSandboxPort {

    constructor(
        httpClient: HttpClient? = null,
        crypto: MusicCryptoPort = createPlatformMusicCrypto(),
        initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
        resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    ) : this(
        httpClient = httpClient ?: MusicHttpGuard.createCookieFreeClient(),
        ownsHttpClient = httpClient == null,
        crypto = crypto,
        runtimeFactory = QuickJsRuntimeFactory,
        dispatcherFactory = ::createSingleThreadJsDispatcher,
        initTimeoutMs = initTimeoutMs,
        resolveTimeoutMs = resolveTimeoutMs,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val stateMutex = Mutex()
    private val circuitLock = PlatformLock()

    private var activeSlot: ScriptSlot? = null
    private val circuitOpenUntil = mutableMapOf<String, Long>()
    private var orphanedThreadCount: Int = 0

    override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
        val metadata = LxHeaderParser.parse(rawScript)
        val tempId = "validate:${randomUuid()}"
        checkGlobalOrphanBudget()
        val slot = createAndBootSlot(
            scriptId = tempId,
            rawScript = rawScript,
            metadata = metadata,
            isValidation = true,
        )
        return try {
            LxScriptValidationResult(
                metadata = metadata,
                supportedSources = slot.supportedSources,
            )
        } finally {
            slot.closeNormally()
        }
    }

    override suspend fun resolveMusicUrl(
        script: LxScriptRecord,
        track: AudioTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream {
        checkCircuit(script.id)
        checkGlobalOrphanBudget()

        val slot = acquireActiveSlot(script)
        val reqKey = randomUuid()
        val deferred = CompletableDeferred<Result<ResolvedAudioStream>>()
        slot.registerResolveDeferred(reqKey, deferred)

        val requestPayloadJson = buildLxRequestPayload(track, quality)
        val invokeCode = """
            (function() {
                var reqKey = ${jsonStringLiteral(reqKey)};
                var payload = $requestPayloadJson;
                try {
                    if (typeof globalThis.__lx_invoke_request !== 'function') {
                        __host_resolve_result(reqKey, false, "脚本未注册音源请求处理器");
                        return;
                    }
                    globalThis.__lx_invoke_request(reqKey, payload);
                } catch (e) {
                    __host_resolve_result(reqKey, false, String(e && e.message ? e.message : e));
                }
            })();
        """.trimIndent()

        var evalCompleted = false
        return try {
            withTimeout(resolveTimeoutMs) {
                slot.evalMutex.withLock {
                    withContext(slot.dispatcher.dispatcher) {
                        slot.runtime.evaluate(invokeCode, "lx_invoke_${script.id}.js")
                    }
                }
                evalCompleted = true
                val outcome = deferred.await()
                outcome.getOrThrow()
            }
        } catch (e: TimeoutCancellationException) {
            if (!evalCompleted) {
                markSlotWedged(script.id, slot)
            } else {
                slot.cancelPendingRequestsFor(reqKey)
            }
            throw MusicDomainException(MusicError.ScriptTimeout("音源解析超时"), e)
        } catch (e: CancellationException) {
            slot.cancelPendingRequestsFor(reqKey)
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(
                MusicError.Unexpected(MusicHttpGuard.redactSecrets(e.message).ifBlank { "音源执行失败" }),
                e,
            )
        } finally {
            slot.removeResolveDeferred(reqKey)
        }
    }

    override suspend fun evictScript(scriptId: String) {
        stateMutex.withLock {
            val current = activeSlot
            if (current != null && current.scriptId == scriptId) {
                activeSlot = null
                current.closeNormally()
            }
        }
    }

    override fun close() {
        val current = activeSlot
        activeSlot = null
        current?.closeNormally()
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    private suspend fun acquireActiveSlot(script: LxScriptRecord): ScriptSlot = stateMutex.withLock {
        val existing = activeSlot
        if (existing != null &&
            existing.scriptId == script.id &&
            existing.scriptHash == Sha256.hex(script.rawScript) &&
            !existing.isWedged
        ) {
            return@withLock existing
        }
        activeSlot = null
        existing?.closeNormally()

        val created = createAndBootSlot(
            scriptId = script.id,
            rawScript = script.rawScript,
            metadata = script.metadata,
            isValidation = false,
        )
        activeSlot = created
        created
    }

    private suspend fun createAndBootSlot(
        scriptId: String,
        rawScript: String,
        metadata: io.github.red060324.kirastream.music.domain.LxScriptMetadata,
        isValidation: Boolean,
    ): ScriptSlot {
        val dispatcher = dispatcherFactory("kira-qjs-${scriptId.take(16)}")
        val runtime = try {
            withContext(dispatcher.dispatcher) {
                runtimeFactory.create(
                    dispatcher = dispatcher.dispatcher,
                    memoryLimitBytes = MEMORY_LIMIT_BYTES,
                    maxStackBytes = MAX_STACK_BYTES,
                )
            }
        } catch (e: Throwable) {
            dispatcher.close()
            throw e
        }

        val slot = ScriptSlot(
            scriptId = scriptId,
            scriptHash = Sha256.hex(rawScript),
            dispatcher = dispatcher,
            runtime = runtime,
        )

        val initDeferred = CompletableDeferred<List<LxPlatformCapability>>()
        wireHostBridges(slot, initDeferred)

        val bootstrap = buildLxBootstrapJs(metadata)
        var evalCompleted = false
        try {
            withTimeout(initTimeoutMs) {
                slot.evalMutex.withLock {
                    withContext(slot.dispatcher.dispatcher) {
                        slot.runtime.evaluate(bootstrap, "lx_bootstrap.js")
                        slot.runtime.evaluate(rawScript, "lx_script_${scriptId.take(16)}.js")
                    }
                }
                evalCompleted = true
                val sources = initDeferred.await()
                if (sources.isEmpty()) {
                    throw MusicDomainException(MusicError.ScriptInvalid("脚本未声明任何可用音乐平台"))
                }
                slot.supportedSources = sources
            }
            return slot
        } catch (e: TimeoutCancellationException) {
            if (!evalCompleted) {
                markSlotWedged(scriptId, slot)
            } else {
                slot.closeNormally()
            }
            throw MusicDomainException(
                if (isValidation) MusicError.ScriptTimeout("脚本初始化校验超时") else MusicError.ScriptTimeout("音源初始化超时"),
                e,
            )
        } catch (e: CancellationException) {
            slot.closeNormally()
            throw e
        } catch (e: MusicDomainException) {
            slot.closeNormally()
            throw e
        } catch (e: Throwable) {
            slot.closeNormally()
            throw MusicDomainException(
                MusicError.ScriptInvalid(
                    MusicHttpGuard.redactSecrets(e.message).ifBlank { "脚本执行异常" },
                ),
                e,
            )
        }
    }

    private fun wireHostBridges(
        slot: ScriptSlot,
        initDeferred: CompletableDeferred<List<LxPlatformCapability>>,
    ) {
        slot.runtime.registerFunction("__host_inited") { args ->
            val payload = args.firstOrNull()?.toString().orEmpty()
            try {
                val parsed = parseSupportedSources(payload)
                if (!initDeferred.isCompleted) {
                    initDeferred.complete(parsed)
                }
            } catch (e: Throwable) {
                if (!initDeferred.isCompleted) {
                    initDeferred.completeExceptionally(e)
                }
            }
            Unit
        }

        slot.runtime.registerFunction("__host_resolve_result") { args ->
            val reqKey = args.getOrNull(0)?.toString().orEmpty()
            val ok = (args.getOrNull(1) as? Boolean) ?: (args.getOrNull(1)?.toString() == "true")
            val payload = args.getOrNull(2)?.toString().orEmpty()
            val qualityCode = args.getOrNull(3)?.toString().orEmpty()
            slot.completeResolve(reqKey, ok, payload, qualityCode)
            Unit
        }

        slot.runtime.registerFunction("__host_http_request") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            val ownerReqKey = args.getOrNull(1)?.toString().orEmpty()
            val url = args.getOrNull(2)?.toString().orEmpty()
            val method = args.getOrNull(3)?.toString().orEmpty().ifBlank { "GET" }
            val headersJson = args.getOrNull(4)?.toString().orEmpty()
            val body = args.getOrNull(5)?.toString()?.takeIf { it.isNotEmpty() && it != "null" }
            launchGuardedHttpForJs(slot, reqId, ownerReqKey, url, method, headersJson, body)
            Unit
        }

        slot.runtime.registerFunction("__host_http_cancel") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            slot.cancelHttpJob(reqId)
            Unit
        }

        slot.runtime.registerFunction("__host_md5_b64") { args ->
            val rawB64 = args.firstOrNull()?.toString().orEmpty()
            crypto.md5Hex(Base64.decode(rawB64))
        }

        slot.runtime.registerFunction("__host_aes_b64") { args ->
            val data = Base64.decode(args.getOrNull(0)?.toString().orEmpty())
            val mode = args.getOrNull(1)?.toString().orEmpty()
            val key = Base64.decode(args.getOrNull(2)?.toString().orEmpty())
            val iv = Base64.decode(args.getOrNull(3)?.toString().orEmpty())
            Base64.encode(crypto.aesEncrypt(data, mode, key, iv))
        }

        slot.runtime.registerFunction("__host_rsa_b64") { args ->
            val data = Base64.decode(args.getOrNull(0)?.toString().orEmpty())
            val pem = args.getOrNull(1)?.toString().orEmpty()
            Base64.encode(crypto.rsaEncrypt(data, pem))
        }

        slot.runtime.registerFunction("__host_random_b64") { args ->
            val size = (args.firstOrNull() as? Number)?.toInt()?.coerceIn(1, 1024) ?: 16
            Base64.encode(randomBytes(size))
        }

        slot.runtime.registerFunction("__host_zlib_inflate_b64") { args ->
            val data = Base64.decode(args.firstOrNull()?.toString().orEmpty())
            Base64.encode(crypto.zlibInflate(data))
        }

        slot.runtime.registerFunction("__host_zlib_deflate_b64") { args ->
            val data = Base64.decode(args.firstOrNull()?.toString().orEmpty())
            Base64.encode(crypto.zlibDeflate(data))
        }
    }

    private fun launchGuardedHttpForJs(
        slot: ScriptSlot,
        reqId: String,
        ownerReqKey: String,
        url: String,
        method: String,
        headersJson: String,
        body: String?,
    ) {
        val headers = parseHeadersMap(headersJson)
        val job = slot.ioScope.launch {
            val dispatchCode = try {
                val resp = MusicHttpGuard.execute(
                    client = httpClient,
                    url = url,
                    method = method,
                    headers = headers,
                    body = body,
                    requireHttps = false,
                )
                val respObj = buildJsonObject {
                    put("statusCode", resp.statusCode)
                    put("body", resp.bodyText)
                    put("headers", buildJsonObject {
                        for ((k, v) in resp.headers) put(k, v)
                    })
                }.toString()
                "globalThis.__lx_dispatch_http(${jsonStringLiteral(reqId)}, null, $respObj);"
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                val safeMsg = MusicHttpGuard.redactSecrets(e.message).ifBlank { "HTTP error" }
                "globalThis.__lx_dispatch_http(${jsonStringLiteral(reqId)}, ${jsonStringLiteral(safeMsg)}, null);"
            } finally {
                slot.removeHttpJob(reqId)
            }

            if (slot.isClosed || slot.isWedged) return@launch
            try {
                slot.evalMutex.withLock {
                    if (!slot.isClosed && !slot.isWedged) {
                        withContext(slot.dispatcher.dispatcher) {
                            slot.runtime.evaluate(dispatchCode, "lx_http_cb_$reqId.js")
                        }
                    }
                }
            } catch (_: Throwable) {
                // Slot closed or wedged while dispatching callback; ignore safely
            }
        }
        slot.registerHttpJob(reqId, ownerReqKey, job)
    }

    private fun parseHeadersMap(headersJson: String): Map<String, String> {
        if (headersJson.isBlank() || headersJson == "null") return emptyMap()
        return try {
            val obj = json.parseToJsonElement(headersJson).jsonObject
            buildMap {
                for ((k, v) in obj) {
                    val text = (v as? JsonPrimitive)?.contentOrNull ?: continue
                    put(k, text)
                }
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun parseSupportedSources(payloadJson: String): List<LxPlatformCapability> {
        if (payloadJson.isBlank()) return emptyList()
        val root = json.parseToJsonElement(payloadJson).jsonObject
        val sourcesObj = (root["sources"] as? JsonObject) ?: return emptyList()
        val capabilities = mutableListOf<LxPlatformCapability>()
        for ((code, rawSpec) in sourcesObj) {
            val normalizedCode = code.trim().lowercase()
            if (normalizedCode !in MusicPlatform.ALL_CODES) continue
            val specObj = rawSpec as? JsonObject ?: continue
            val qualities = (specObj["qualitys"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(AudioQuality::fromCode) }
                ?.distinct()
                .orEmpty()
                .ifEmpty { listOf(AudioQuality.Q128K, AudioQuality.Q320K) }
            capabilities += LxPlatformCapability(
                sourceCode = normalizedCode,
                qualities = qualities,
            )
        }
        return capabilities
    }

    private fun buildLxRequestPayload(track: AudioTrack, quality: AudioQuality): String {
        val songmid = track.extra["songmid"].orEmpty().ifBlank { track.key.trackId }
        val hash = track.extra["hash"].orEmpty().ifBlank { track.key.trackId }
        val copyrightId = track.extra["copyrightId"].orEmpty().ifBlank { track.key.trackId }
        val strMediaMid = track.extra["strMediaMid"].orEmpty().ifBlank { songmid }
        val albumMid = track.extra["albumMid"].orEmpty()
        val albumId = track.extra["albumId"].orEmpty()
        val musicInfo = buildJsonObject {
            put("songmid", songmid)
            put("id", track.key.trackId)
            put("hash", hash)
            put("copyrightId", copyrightId)
            put("strMediaMid", strMediaMid)
            put("name", track.title)
            put("singer", track.artist)
            put("albumName", track.album)
            put("albumMid", albumMid)
            put("albumId", albumId)
            put("interval", formatDuration(track.durationMs))
            put("source", track.key.sourceCode)
            for ((k, v) in track.extra) {
                if (k !in setOf("songmid", "hash", "copyrightId", "strMediaMid", "albumMid", "albumId")) {
                    put(k, v)
                }
            }
        }
        return buildJsonObject {
            put("source", track.key.sourceCode)
            put("action", "musicUrl")
            put("info", buildJsonObject {
                put("type", quality.code)
                put("musicInfo", musicInfo)
            })
        }.toString()
    }

    private fun checkCircuit(scriptId: String) {
        val now = currentTimeMillis()
        val openUntil = circuitLock.withLock { circuitOpenUntil[scriptId] } ?: return
        if (now < openUntil) {
            throw MusicDomainException(MusicError.ScriptCircuitOpen("音源脚本异常已暂停，请稍后重试或切换脚本"))
        }
        circuitLock.withLock { circuitOpenUntil.remove(scriptId) }
    }

    private fun checkGlobalOrphanBudget() {
        val exceeded = circuitLock.withLock { orphanedThreadCount >= maxOrphanedThreads }
        if (exceeded) {
            throw MusicDomainException(MusicError.ScriptCircuitOpen("脚本沙盒异常次数过多，已触发安全熔断"))
        }
    }

    private suspend fun markSlotWedged(scriptId: String, slot: ScriptSlot) {
        // CRITICAL: Never invoke QuickJs.close() on a wedged synchronous infinite loop;
        // quickjs-kt 1.0.0-alpha13 uses busy-wait spinlocks inside close() that would freeze the caller.
        slot.markWedgedWithoutSpinClose()
        circuitLock.withLock {
            orphanedThreadCount += 1
            circuitOpenUntil[scriptId] = currentTimeMillis() + circuitBreakerCooldownMs
        }
        stateMutex.withLock {
            if (activeSlot === slot) {
                activeSlot = null
            }
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    }

    private fun jsonStringLiteral(raw: String): String =
        JsonPrimitive(raw).toString()

    private inner class ScriptSlot(
        val scriptId: String,
        val scriptHash: String,
        val dispatcher: SingleThreadJsDispatcher,
        val runtime: JsRuntimeSession,
    ) {
        val evalMutex = Mutex()
        val ioScope = CoroutineScope(SupervisorJob())
        var supportedSources: List<LxPlatformCapability> = emptyList()

        private val lock = PlatformLock()
        private val resolveMap = mutableMapOf<String, CompletableDeferred<Result<ResolvedAudioStream>>>()
        private val httpJobs = mutableMapOf<String, Pair<String, Job>>()
        private var closed: Boolean = false
        private var wedged: Boolean = false

        val isClosed: Boolean
            get() = lock.withLock { closed }

        val isWedged: Boolean
            get() = lock.withLock { wedged }

        fun registerResolveDeferred(reqKey: String, d: CompletableDeferred<Result<ResolvedAudioStream>>) {
            lock.withLock { resolveMap[reqKey] = d }
        }

        fun removeResolveDeferred(reqKey: String) {
            lock.withLock { resolveMap.remove(reqKey) }
        }

        fun completeResolve(reqKey: String, ok: Boolean, payload: String, qualityCode: String) {
            val target = lock.withLock { resolveMap[reqKey] } ?: return
            if (target.isCompleted) return
            if (!ok) {
                val safeMsg = MusicHttpGuard.redactSecrets(payload).ifBlank { "音源解析失败" }
                target.complete(Result.failure(MusicDomainException(MusicError.Unexpected(safeMsg))))
                return
            }
            try {
                val (url, headers) = parseResolvedUrlPayload(payload)
                val validUrl = MusicHttpGuard.validateResolvedStreamUrl(url)
                val resolvedQuality = AudioQuality.fromCode(qualityCode) ?: AudioQuality.Q320K
                target.complete(
                    Result.success(
                        ResolvedAudioStream(
                            url = validUrl,
                            quality = resolvedQuality,
                            headers = headers,
                        ),
                    ),
                )
            } catch (e: Throwable) {
                target.complete(Result.failure(e))
            }
        }

        fun registerHttpJob(reqId: String, ownerReqKey: String, job: Job) {
            lock.withLock {
                if (closed || wedged) {
                    job.cancel()
                } else {
                    httpJobs[reqId] = ownerReqKey to job
                }
            }
        }

        fun removeHttpJob(reqId: String) {
            lock.withLock { httpJobs.remove(reqId) }
        }

        fun cancelHttpJob(reqId: String) {
            val job = lock.withLock { httpJobs.remove(reqId)?.second }
            job?.cancel()
        }

        fun cancelPendingRequestsFor(ownerReqKey: String) {
            val toCancel = lock.withLock {
                val keys = httpJobs.filterValues { it.first == ownerReqKey }.keys.toList()
                keys.mapNotNull { httpJobs.remove(it)?.second }
            }
            toCancel.forEach { it.cancel() }
        }

        fun closeNormally() {
            val snapshot = lock.withLock {
                if (closed || wedged) {
                    null
                } else {
                    closed = true
                    val jobs = httpJobs.values.map { it.second }
                    httpJobs.clear()
                    val defs = resolveMap.values.toList()
                    resolveMap.clear()
                    jobs to defs
                }
            } ?: return
            snapshot.first.forEach { it.cancel() }
            ioScope.cancel()
            snapshot.second.forEach { d ->
                if (!d.isCompleted) d.cancel()
            }
            runCatching { runtime.close() }
            runCatching { dispatcher.close() }
        }

        fun markWedgedWithoutSpinClose() {
            val snapshot = lock.withLock {
                wedged = true
                closed = true
                val jobs = httpJobs.values.map { it.second }
                httpJobs.clear()
                val defs = resolveMap.values.toList()
                resolveMap.clear()
                jobs to defs
            }
            snapshot.first.forEach { it.cancel() }
            ioScope.cancel()
            snapshot.second.forEach { d ->
                if (!d.isCompleted) d.cancel()
            }
            // Deliberately skip runtime.close() and dispatcher.close() to avoid spinning/blocking on wedged thread.
        }

        private fun parseResolvedUrlPayload(payload: String): Pair<String, Map<String, String>> {
            val trimmed = payload.trim()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
                if (obj != null) {
                    val url = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val headers = (obj["headers"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
                        val text = (v as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        k to text
                    }?.toMap().orEmpty()
                    return url to headers
                }
            }
            return trimmed to emptyMap()
        }
    }

    private fun buildLxBootstrapJs(metadata: io.github.red060324.kirastream.music.domain.LxScriptMetadata): String {
        val scriptInfoJson = buildJsonObject {
            put("name", metadata.name)
            put("description", metadata.description)
            put("version", metadata.version)
            put("author", metadata.author)
            put("homepage", metadata.homepage)
        }.toString()

        return """
            (function() {
                var _reqHandler = null;
                var _reqCallbacks = new Map();
                var _httpSeq = 0;
                var _activeReqKey = "";

                var B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
                function utf8ToBytes(str) {
                    var out = [];
                    for (var i = 0; i < str.length; i++) {
                        var c = str.charCodeAt(i);
                        if (c < 0x80) out.push(c);
                        else if (c < 0x800) { out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f)); }
                        else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
                            var c2 = str.charCodeAt(++i);
                            var cp = ((c - 0xd800) << 10) + (c2 - 0xdc00) + 0x10000;
                            out.push(0xf0 | (cp >> 18), 0x80 | ((cp >> 12) & 0x3f), 0x80 | ((cp >> 6) & 0x3f), 0x80 | (cp & 0x3f));
                        } else {
                            out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
                        }
                    }
                    return out;
                }
                function bytesToUtf8(bytes) {
                    var out = "";
                    for (var i = 0; i < bytes.length;) {
                        var b = bytes[i++];
                        if (b < 0x80) out += String.fromCharCode(b);
                        else if ((b & 0xe0) === 0xc0) out += String.fromCharCode(((b & 0x1f) << 6) | (bytes[i++] & 0x3f));
                        else if ((b & 0xf0) === 0xe0) out += String.fromCharCode(((b & 0x0f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f));
                        else {
                            var cp = ((b & 0x07) << 18) | ((bytes[i++] & 0x3f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f);
                            cp -= 0x10000;
                            out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
                        }
                    }
                    return out;
                }
                function bytesToB64(bytes) {
                    var out = "";
                    for (var i = 0; i < bytes.length; i += 3) {
                        var b0 = bytes[i] & 255;
                        var has1 = i + 1 < bytes.length;
                        var has2 = i + 2 < bytes.length;
                        var b1 = has1 ? (bytes[i + 1] & 255) : 0;
                        var b2 = has2 ? (bytes[i + 2] & 255) : 0;
                        out += B64[b0 >> 2] + B64[((b0 & 3) << 4) | (b1 >> 4)];
                        out += has1 ? B64[((b1 & 15) << 2) | (b2 >> 6)] : "=";
                        out += has2 ? B64[b2 & 63] : "=";
                    }
                    return out;
                }
                function b64ToBytes(str) {
                    var clean = String(str || "").replace(/[^A-Za-z0-9+/]/g, "");
                    var out = [];
                    for (var i = 0; i < clean.length; i += 4) {
                        var c0 = B64.indexOf(clean[i]);
                        var c1 = B64.indexOf(clean[i + 1]);
                        var c2 = i + 2 < clean.length ? B64.indexOf(clean[i + 2]) : -1;
                        var c3 = i + 3 < clean.length ? B64.indexOf(clean[i + 3]) : -1;
                        out.push((c0 << 2) | (c1 >> 4));
                        if (c2 >= 0) out.push(((c1 & 15) << 4) | (c2 >> 2));
                        if (c3 >= 0) out.push(((c2 & 3) << 6) | c3);
                    }
                    return out;
                }
                function hexToBytes(hex) {
                    var clean = String(hex || "").replace(/\s+/g, "");
                    var out = [];
                    for (var i = 0; i + 1 < clean.length; i += 2) {
                        out.push(parseInt(clean.substr(i, 2), 16) & 255);
                    }
                    return out;
                }
                function bytesToHex(bytes) {
                    var out = "";
                    for (var i = 0; i < bytes.length; i++) {
                        var h = (bytes[i] & 255).toString(16);
                        out += h.length < 2 ? "0" + h : h;
                    }
                    return out;
                }
                function toByteArray(input, encoding) {
                    if (input == null) return [];
                    if (input && input.__isLxBuf && Array.isArray(input._bytes)) return input._bytes.slice();
                    if (Array.isArray(input)) return input.slice();
                    if (input instanceof Uint8Array) return Array.from(input);
                    var str = String(input);
                    var enc = String(encoding || "utf8").toLowerCase();
                    if (enc === "base64") return b64ToBytes(str);
                    if (enc === "hex") return hexToBytes(str);
                    return utf8ToBytes(str);
                }
                function makeBuf(bytes) {
                    return {
                        __isLxBuf: true,
                        _bytes: bytes,
                        length: bytes.length,
                        toString: function(enc) { return bufToString(this, enc); }
                    };
                }
                function bufFrom(data, encoding) {
                    return makeBuf(toByteArray(data, encoding));
                }
                function bufToString(buf, encoding) {
                    var bytes = toByteArray(buf);
                    var enc = String(encoding || "utf8").toLowerCase();
                    if (enc === "base64") return bytesToB64(bytes);
                    if (enc === "hex") return bytesToHex(bytes);
                    return bytesToUtf8(bytes);
                }

                var EVENT_NAMES = {
                    inited: "inited",
                    request: "request",
                    updateAlert: "updateAlert"
                };

                function on(eventName, handler) {
                    if (eventName === EVENT_NAMES.request && typeof handler === "function") {
                        _reqHandler = handler;
                    }
                }

                function send(eventName, data) {
                    if (eventName === EVENT_NAMES.inited) {
                        __host_inited(JSON.stringify(data || {}));
                    }
                    return Promise.resolve();
                }

                function request(url, options, callback) {
                    var opts = options;
                    var cb = callback;
                    if (typeof options === "function") {
                        cb = options;
                        opts = {};
                    }
                    opts = opts || {};
                    var reqId = "r_" + (++_httpSeq);
                    if (typeof cb === "function") {
                        _reqCallbacks.set(reqId, cb);
                    }
                    var method = String(opts.method || "GET").toUpperCase();
                    var headersJson = JSON.stringify(opts.headers || {});
                    var body = "";
                    if (opts.body != null) {
                        body = typeof opts.body === "string" ? opts.body : JSON.stringify(opts.body);
                    } else if (opts.form != null) {
                        var parts = [];
                        for (var k in opts.form) {
                            if (Object.prototype.hasOwnProperty.call(opts.form, k)) {
                                parts.push(encodeURIComponent(k) + "=" + encodeURIComponent(String(opts.form[k])));
                            }
                        }
                        body = parts.join("&");
                    }
                    __host_http_request(reqId, _activeReqKey, String(url || ""), method, headersJson, body);
                    return function cancel() {
                        _reqCallbacks.delete(reqId);
                        __host_http_cancel(reqId);
                    };
                }

                var utils = {
                    buffer: {
                        from: bufFrom,
                        bufToString: bufToString
                    },
                    crypto: {
                        md5: function(str) {
                            return __host_md5_b64(bytesToB64(toByteArray(str)));
                        },
                        randomBytes: function(size) {
                            return makeBuf(b64ToBytes(__host_random_b64(Number(size) || 16)));
                        },
                        aesEncrypt: function(buffer, mode, key, iv) {
                            var resB64 = __host_aes_b64(
                                bytesToB64(toByteArray(buffer)),
                                String(mode || "aes-128-cbc"),
                                bytesToB64(toByteArray(key)),
                                bytesToB64(toByteArray(iv))
                            );
                            return makeBuf(b64ToBytes(resB64));
                        },
                        rsaEncrypt: function(buffer, key) {
                            var resB64 = __host_rsa_b64(bytesToB64(toByteArray(buffer)), String(key || ""));
                            return makeBuf(b64ToBytes(resB64));
                        }
                    },
                    zlib: {
                        inflate: function(buf) {
                            return Promise.resolve(makeBuf(b64ToBytes(__host_zlib_inflate_b64(bytesToB64(toByteArray(buf))))));
                        },
                        deflate: function(buf) {
                            return Promise.resolve(makeBuf(b64ToBytes(__host_zlib_deflate_b64(bytesToB64(toByteArray(buf))))));
                        }
                    }
                };

                globalThis.__lx_dispatch_http = function(reqId, errMsg, resp) {
                    var cb = _reqCallbacks.get(reqId);
                    if (!cb) return;
                    _reqCallbacks.delete(reqId);
                    if (errMsg != null) {
                        cb(new Error(String(errMsg)), null, null);
                    } else {
                        var body = resp ? resp.body : "";
                        var parsed = body;
                        try {
                            if (typeof body === "string" && (body.startsWith("{") || body.startsWith("["))) {
                                parsed = JSON.parse(body);
                            }
                        } catch (_) {}
                        var respObj = {
                            statusCode: resp ? resp.statusCode : 0,
                            headers: resp ? (resp.headers || {}) : {},
                            body: parsed,
                            rawBody: body
                        };
                        cb(null, respObj, parsed);
                    }
                };

                globalThis.__lx_invoke_request = function(reqKey, payload) {
                    if (typeof _reqHandler !== "function") {
                        __host_resolve_result(reqKey, false, "脚本未注册 request 事件处理器", "");
                        return;
                    }
                    var prevKey = _activeReqKey;
                    _activeReqKey = reqKey;
                    var qualityCode = (payload && payload.info && payload.info.type) ? String(payload.info.type) : "";
                    try {
                        var result = _reqHandler(payload);
                        Promise.resolve(result).then(function(val) {
                            if (typeof val === "string") {
                                __host_resolve_result(reqKey, true, val, qualityCode);
                            } else if (val && typeof val === "object") {
                                __host_resolve_result(reqKey, true, JSON.stringify(val), qualityCode);
                            } else {
                                __host_resolve_result(reqKey, false, "脚本未返回有效直链", qualityCode);
                            }
                        }, function(err) {
                            __host_resolve_result(reqKey, false, String(err && err.message ? err.message : err), qualityCode);
                        });
                    } finally {
                        _activeReqKey = prevKey;
                    }
                };

                globalThis.Buffer = {
                    from: bufFrom
                };

                globalThis.lx = {
                    EVENT_NAMES: EVENT_NAMES,
                    on: on,
                    send: send,
                    request: request,
                    utils: utils,
                    version: "2.0.0",
                    env: "mobile",
                    currentScriptInfo: $scriptInfoJson
                };
            })();
        """.trimIndent()
    }

    companion object {
        const val MEMORY_LIMIT_BYTES: Long = 16L * 1024L * 1024L
        const val MAX_STACK_BYTES: Long = 512L * 1024L
        const val DEFAULT_INIT_TIMEOUT_MS: Long = 5_000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_CIRCUIT_COOLDOWN_MS: Long = 30_000L
        const val MAX_ORPHANED_THREADS: Int = 3
    }
}
