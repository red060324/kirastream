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
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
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
    private val jniAnchorLock = PlatformLock()
    private var liveInstances: Int = 0
    private var jniReanchorRuntime: QuickJs? = null

    override fun create(
        dispatcher: CoroutineDispatcher,
        memoryLimitBytes: Long,
        maxStackBytes: Long,
    ): JsRuntimeSession {
        val qjs = jniAnchorLock.withLock {
            // Close any previous anchor before creating a fresh runtime whose initGlobals caches JavaVM*.
            jniReanchorRuntime?.let { anchor ->
                jniReanchorRuntime = null
                runCatching { anchor.close() }
            }
            QuickJs.create(jobDispatcher = dispatcher).also {
                it.memoryLimit = memoryLimitBytes
                it.maxStackSize = maxStackBytes
                liveInstances += 1
            }
        }
        return object : JsRuntimeSession {
            private var closed = false

            override fun registerFunction(name: String, block: (Array<Any?>) -> Any?) {
                qjs.function(name) { args ->
                    val res = block(args)
                    // Never pass kotlin.Unit across quickjs-kt JNI: R8 renames kotlin.Unit in Release builds,
                    // causing `TypeError: Cannot convert java type '<obfuscated>' to a js value`.
                    if (res === Unit) null else res
                }
            }

            override suspend fun evaluate(code: String, filename: String): Any? =
                qjs.evaluate<Any?>(code = code, filename = filename)

            override fun close() {
                jniAnchorLock.withLock {
                    if (closed) return@withLock
                    closed = true
                    runCatching { qjs.close() }
                    liveInstances = (liveInstances - 1).coerceAtLeast(0)
                    // Workaround for quickjs-kt 1.0.0-alpha13 native releaseGlobals unconditionally calling
                    // _clear_java_vm_cache(): if another live QuickJs runtime remains (e.g., activeSlot
                    // while a validate/probe slot closes), re-populate the cached JavaVM* via a tiny
                    // empty anchor runtime, and release the anchor as soon as liveInstances reaches 0.
                    if (liveInstances > 0) {
                        jniReanchorRuntime?.let { old ->
                            jniReanchorRuntime = null
                            runCatching { old.close() }
                        }
                        jniReanchorRuntime = runCatching {
                            QuickJs.create(jobDispatcher = dispatcher).apply {
                                memoryLimit = 64L * 1024L
                            }
                        }.getOrNull()
                    } else {
                        jniReanchorRuntime?.let { anchor ->
                            jniReanchorRuntime = null
                            runCatching { anchor.close() }
                        }
                    }
                }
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
    private val maxProbeOrphanedThreads: Int = MAX_PROBE_ORPHANED_THREADS,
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
    private var probeOrphanedThreadCount: Int = 0

    override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
        val metadata = LxHeaderParser.parse(rawScript)
        val tempId = "validate:${randomUuid()}"
        checkGlobalOrphanBudget()
        val slot = createAndBootSlot(
            scriptId = tempId,
            rawScript = rawScript,
            metadata = metadata,
            isValidation = true,
            onWedged = { wedgedSlot -> markSlotWedged(tempId, wedgedSlot) },
        )
        return try {
            LxScriptValidationResult(
                metadata = metadata,
                supportedSources = slot.supportedSources,
            )
        } finally {
            withContext(NonCancellable) {
                if (!slot.isWedged) {
                    closeEphemeralSlotSafely(slot, onWedgedDuringClose = { incrementGlobalOrphanCount() })
                }
            }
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
        return resolveOnSlot(
            slot = slot,
            scriptId = script.id,
            track = track,
            quality = quality,
            timeoutMs = resolveTimeoutMs,
            onWedged = { wedgedSlot -> markSlotWedged(script.id, wedgedSlot) },
        )
    }

    private val backgroundMutex = Mutex()

    override suspend fun preResolveMusicUrl(
        script: LxScriptRecord,
        track: AudioTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? {
        if (!backgroundMutex.tryLock()) return null
        try {
            checkCircuit(script.id)
            if (circuitLock.withLock { probeOrphanedThreadCount > 0 }) return null
            val slot = backgroundSlot(script)
            try {
                return resolveOnSlot(slot, slot.scriptId, track, quality, resolveTimeoutMs, ::markProbeSlotWedged)
            } finally {
                releaseBackground(slot)
            }
        } finally {
            backgroundMutex.unlock()
        }
    }

    private suspend fun backgroundSlot(script: LxScriptRecord): ScriptSlot {
        checkProbeOrphanBudget()
        return createAndBootSlot(
            scriptId = "probe:${randomUuid()}",
            rawScript = script.rawScript,
            metadata = script.metadata,
            isValidation = false,
            onWedged = ::markProbeSlotWedged,
            background = true,
        )
    }

    private suspend fun releaseBackground(slot: ScriptSlot) = withContext(NonCancellable) {
        if (!slot.isWedged) slot.closeNormally(::incrementProbeOrphanCount)
    }

    override suspend fun probeScript(
        script: LxScriptRecord,
        probeTracks: List<Pair<AudioTrack, AudioQuality>>,
        perPlatformTimeoutMs: Long,
    ): List<LxPlatformProbeResult> {
        if (probeTracks.isEmpty()) return emptyList()
        val results = mutableListOf<LxPlatformProbeResult>()
        withProbeSession(script, perPlatformTimeoutMs) { probe ->
            for ((track, quality) in probeTracks) results += probe(track, quality)
        }
        return results
    }

    override suspend fun withProbeSession(
        script: LxScriptRecord,
        timeoutMs: Long,
        consume: suspend (suspend (AudioTrack, AudioQuality) -> LxPlatformProbeResult) -> Unit,
    ) = backgroundMutex.withLock {
        checkProbeOrphanBudget()
        val timeout = timeoutMs.coerceIn(100L, maxOf(100L, resolveTimeoutMs))
        var slot: ScriptSlot? = null
        try {
            consume { track, quality ->
                val start = currentTimeMillis()
                val error = try {
                    val worker = slot?.takeUnless { it.isWedged } ?: backgroundSlot(script).also { slot = it }
                    resolveOnSlot(worker, worker.scriptId, track, quality, timeout, ::markProbeSlotWedged)
                    ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MusicDomainException) {
                    when (e.error) {
                        is MusicError.ScriptTimeout -> "测活超时"
                        is MusicError.ScriptCircuitOpen -> "测活沙箱不可用"
                        else -> "解析失败"
                    }
                } catch (_: Exception) {
                    "解析失败"
                }
                LxPlatformProbeResult(track.key.sourceCode, error.isEmpty(), (currentTimeMillis() - start).coerceAtLeast(0), error)
            }
        } finally {
            slot?.let { releaseBackground(it) }
        }
    }

    override suspend fun evictScript(scriptId: String) {
        val toClose = stateMutex.withLock {
            val current = activeSlot
            if (current != null && current.scriptId == scriptId) {
                activeSlot = null
                current
            } else {
                null
            }
        }
        if (toClose != null) {
            withContext(NonCancellable) {
                if (!toClose.isWedged) {
                    toClose.closeNormally(onWedgedDuringClose = { incrementGlobalOrphanCount() })
                }
            }
        }
    }

    override fun clearCircuit(scriptId: String) {
        circuitLock.withLock {
            circuitOpenUntil.remove(scriptId)
        }
    }

    override fun close() {
        val current = activeSlot
        activeSlot = null
        current?.closeNonBlocking()
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    private suspend fun resolveOnSlot(
        slot: ScriptSlot,
        scriptId: String,
        track: AudioTrack,
        quality: AudioQuality,
        timeoutMs: Long,
        onWedged: suspend (ScriptSlot) -> Unit,
    ): ResolvedAudioStream {
        // Phase 1: Wait in queue without wedging a healthy active slot on queue timeout
        val acquired = withTimeoutOrNull(timeoutMs) {
            slot.resolveQueueMutex.lock()
            true
        } ?: false
        if (!acquired) {
            throw MusicDomainException(MusicError.ScriptTimeout("音源解析排队超时"))
        }

        val reqKey = randomUuid()
        val deferred = CompletableDeferred<Result<ResolvedAudioStream>>()
        slot.registerResolveDeferred(reqKey, deferred)
        slot.setCurrentActiveReqKey(reqKey)

        val requestPayloadJson = buildLxRequestPayload(track, quality)
        val invokeCode = """
            (function() {
                var reqKey = ${jsonStringLiteral(reqKey)};
                var payload = $requestPayloadJson;
                try {
                    if (typeof globalThis.__lx_invoke_request !== 'function') {
                        __host_resolve_result(reqKey, false, "脚本未注册音源请求处理器", "");
                        return;
                    }
                    globalThis.__lx_invoke_request(reqKey, payload);
                } catch (e) {
                    __host_resolve_result(reqKey, false, String(e && e.message ? e.message : e), "");
                }
            })();
        """.trimIndent()

        var evalCompleted = false
        try {
            return withTimeout(timeoutMs) {
                slot.runEval(invokeCode, "lx_invoke_${scriptId.take(16)}.js")
                evalCompleted = true
                val outcome = deferred.await()
                outcome.getOrThrow()
            }
        } catch (e: TimeoutCancellationException) {
            if (!evalCompleted || slot.isEvalRunning()) {
                onWedged(slot)
            } else {
                slot.cancelPendingRequestsFor(reqKey)
            }
            currentCoroutineContext().ensureActive()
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
            slot.cancelPendingRequestsFor(reqKey)
            slot.setCurrentActiveReqKey("")
            slot.resolveQueueMutex.unlock()
        }
    }

    private suspend fun closeEphemeralSlotSafely(
        slot: ScriptSlot,
        onWedgedDuringClose: (() -> Unit)? = null,
    ) {
        val active = activeSlot
        if (active != null && active !== slot && !active.isWedged && !active.isClosed) {
            val locked = withTimeoutOrNull(CLOSE_MUTEX_TIMEOUT_MS) {
                active.evalMutex.lock()
                true
            } ?: false
            if (locked) {
                try {
                    slot.closeNormally(onWedgedDuringClose = onWedgedDuringClose)
                } finally {
                    active.evalMutex.unlock()
                }
                return
            }
        }
        slot.closeNormally(onWedgedDuringClose = onWedgedDuringClose)
    }

    private suspend fun acquireActiveSlot(script: LxScriptRecord): ScriptSlot {
        return stateMutex.withLock {
            val existing = activeSlot
            val desiredHash = Sha256.hex(script.rawScript)
            if (existing != null &&
                existing.scriptId == script.id &&
                existing.scriptHash == desiredHash &&
                !existing.isWedged &&
                !existing.isClosed
            ) {
                return@withLock existing
            }
            activeSlot = null
            if (existing != null && !existing.isWedged) {
                withContext(NonCancellable) {
                    existing.closeNormally(onWedgedDuringClose = { incrementGlobalOrphanCount() })
                }
            }

            val created = createAndBootSlot(
                scriptId = script.id,
                rawScript = script.rawScript,
                metadata = script.metadata,
                isValidation = false,
                onWedged = { wedgedSlot -> markSlotWedged(script.id, wedgedSlot) },
            )
            activeSlot = created
            created
        }
    }

    private suspend fun createAndBootSlot(
        scriptId: String,
        rawScript: String,
        metadata: LxScriptMetadata,
        isValidation: Boolean,
        onWedged: suspend (ScriptSlot) -> Unit,
        background: Boolean = false,
    ): ScriptSlot {
        val dispatcher = dispatcherFactory("kira-qjs-${scriptId.take(16)}")
        var created: JsRuntimeSession? = null
        val runtime = try {
            withContext(dispatcher.dispatcher) {
                runtimeFactory.create(
                    dispatcher = dispatcher.dispatcher,
                    memoryLimitBytes = MEMORY_LIMIT_BYTES,
                    maxStackBytes = MAX_STACK_BYTES,
                ).also { created = it }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + dispatcher.dispatcher) { runCatching { created?.close() } }
            dispatcher.close()
            throw e
        }

        val slot = ScriptSlot(
            scriptId = scriptId,
            scriptHash = Sha256.hex(rawScript),
            dispatcher = dispatcher,
            runtime = runtime,
            background = background,
        )

        val initDeferred = CompletableDeferred<List<LxPlatformCapability>>()
        val onCloseWedge = if (background) ::incrementProbeOrphanCount else ::incrementGlobalOrphanCount
        var evalCompleted = false
        try {
            wireHostBridges(slot, rawScript, initDeferred)
            val bootstrap = buildLxBootstrapJs(metadata)
            withTimeout(initTimeoutMs) {
                slot.runEval(bootstrap, "lx_bootstrap.js")
                slot.runEval(rawScript, "lx_script_${scriptId.take(16)}.js")
                evalCompleted = true
                val sources = initDeferred.await()
                if (sources.isEmpty()) {
                    throw MusicDomainException(MusicError.ScriptInvalid("脚本未声明任何可用音乐平台"))
                }
                slot.supportedSources = sources
            }
            return slot
        } catch (e: TimeoutCancellationException) {
            if (!evalCompleted || slot.isEvalRunning()) {
                onWedged(slot)
            } else {
                withContext(NonCancellable) {
                    slot.closeNormally(onCloseWedge)
                }
            }
            currentCoroutineContext().ensureActive()
            throw MusicDomainException(
                if (isValidation) MusicError.ScriptTimeout("脚本初始化校验超时") else MusicError.ScriptTimeout("音源初始化超时"),
                e,
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                slot.closeNormally(onCloseWedge)
            }
            throw e
        } catch (e: MusicDomainException) {
            withContext(NonCancellable) {
                slot.closeNormally(onCloseWedge)
            }
            throw e
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                slot.closeNormally(onCloseWedge)
            }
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
        rawScript: String,
        initDeferred: CompletableDeferred<List<LxPlatformCapability>>,
    ) {
        slot.runtime.registerFunction("__host_get_raw_script") {
            rawScript
        }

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
            val jsOwnerReqKey = args.getOrNull(1)?.toString().orEmpty()
            val ownerReqKey = jsOwnerReqKey.ifBlank { slot.getCurrentActiveReqKey() }
            val url = args.getOrNull(2)?.toString().orEmpty()
            val method = args.getOrNull(3)?.toString().orEmpty().ifBlank { "GET" }
            val headersJson = args.getOrNull(4)?.toString().orEmpty()
            val bodyArg = args.getOrNull(5)
            val body = bodyArg?.toString()?.takeIf { it.isNotEmpty() }
            val timeoutArg = (args.getOrNull(6) as? Number)?.toLong()
                ?: args.getOrNull(6)?.toString()?.toLongOrNull()
            val timeoutMs = timeoutArg?.takeIf { it > 0L } ?: MusicHttpGuard.DEFAULT_REQUEST_TIMEOUT_MS
            launchGuardedHttpForJs(slot, reqId, ownerReqKey, url, method, headersJson, body, timeoutMs)
            Unit
        }

        slot.runtime.registerFunction("__host_http_cancel") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            slot.cancelHttpJob(reqId)
            Unit
        }

        slot.runtime.registerFunction("__host_timer_schedule") { args ->
            val timerId = (args.getOrNull(0) as? Number)?.toInt()
                ?: args.getOrNull(0)?.toString()?.toIntOrNull()
                ?: return@registerFunction false
            val rawDelay = (args.getOrNull(1) as? Number)?.toLong()
                ?: args.getOrNull(1)?.toString()?.toLongOrNull()
                ?: 0L
            val repeat = (args.getOrNull(2) as? Boolean) ?: (args.getOrNull(2)?.toString() == "true")
            val jsOwnerReqKey = args.getOrNull(3)?.toString().orEmpty()
            val ownerReqKey = jsOwnerReqKey.ifBlank { slot.getCurrentActiveReqKey() }
            scheduleTimerForJs(slot, timerId, rawDelay, repeat, ownerReqKey)
        }

        slot.runtime.registerFunction("__host_timer_cancel") { args ->
            val timerId = (args.getOrNull(0) as? Number)?.toInt()
                ?: args.getOrNull(0)?.toString()?.toIntOrNull()
                ?: return@registerFunction Unit
            slot.cancelTimerJob(timerId)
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

    private fun scheduleTimerForJs(
        slot: ScriptSlot,
        timerId: Int,
        rawDelayMs: Long,
        repeat: Boolean,
        ownerReqKey: String,
    ): Boolean {
        if (slot.isClosed || slot.isWedged) return false
        val delayMs = if (repeat) {
            rawDelayMs.coerceAtLeast(MIN_INTERVAL_MS)
        } else {
            rawDelayMs.coerceAtLeast(0L)
        }
        if (!slot.canAddTimer()) {
            return false
        }
        val job = slot.ioScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (repeat) {
                    while (!slot.isClosed && !slot.isWedged && slot.isReqActive(ownerReqKey)) {
                        delay(delayMs)
                        if (slot.isClosed || slot.isWedged || !slot.isReqActive(ownerReqKey)) break
                        dispatchTimerCallback(slot, timerId, ownerReqKey, repeat = true)
                    }
                } else {
                    if (delayMs > 0L) delay(delayMs)
                    if (!slot.isClosed && !slot.isWedged && slot.isReqActive(ownerReqKey)) {
                        dispatchTimerCallback(slot, timerId, ownerReqKey, repeat = false)
                    }
                }
            } catch (_: CancellationException) {
                // Cancelled cleanly
            } finally {
                slot.removeTimerJob(timerId)
            }
        }
        if (!slot.registerTimerJob(timerId, ownerReqKey, job)) return false
        return job.start()
    }

    private suspend fun dispatchTimerCallback(
        slot: ScriptSlot,
        timerId: Int,
        ownerReqKey: String,
        repeat: Boolean,
    ) {
        val code = "globalThis.__lx_dispatch_timer($timerId, ${jsonStringLiteral(ownerReqKey)}, $repeat);"
        try {
            if (!slot.isClosed && !slot.isWedged) {
                slot.runEval(code, "lx_timer_cb_$timerId.js")
            }
        } catch (_: Throwable) {
            // Slot closed or wedged while dispatching timer callback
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
        timeoutMs: Long,
    ) {
        val headers = parseHeadersMap(headersJson)
        val job = slot.ioScope.launch(start = CoroutineStart.LAZY) {
            val dispatchCode = try {
                val resp = MusicHttpGuard.execute(
                    client = slot.client,
                    url = url,
                    method = method,
                    headers = headers,
                    body = body,
                    requireHttps = false,
                    timeoutMs = timeoutMs,
                )
                val respObj = buildJsonObject {
                    put("statusCode", resp.statusCode)
                    put("statusMessage", resp.statusMessage)
                    put("body", resp.bodyText)
                    put("headers", buildJsonObject {
                        for ((k, v) in resp.headers) put(k, v)
                    })
                }.toString()
                "globalThis.__lx_dispatch_http(${jsonStringLiteral(reqId)}, ${jsonStringLiteral(ownerReqKey)}, null, $respObj);"
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                val safeMsg = MusicHttpGuard.redactSecrets(e.message).ifBlank { "HTTP error" }
                "globalThis.__lx_dispatch_http(${jsonStringLiteral(reqId)}, ${jsonStringLiteral(ownerReqKey)}, ${jsonStringLiteral(safeMsg)}, null);"
            } finally {
                slot.removeHttpJob(reqId)
            }

            if (slot.isClosed || slot.isWedged || !slot.isReqActive(ownerReqKey)) return@launch
            try {
                slot.runEval(dispatchCode, "lx_http_cb_$reqId.js")
            } catch (_: Throwable) {
                // Slot closed or wedged while dispatching callback; ignore safely
            }
        }
        slot.registerHttpJob(reqId, ownerReqKey, job)
        job.start()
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
            val actionsArray = specObj["actions"] as? JsonArray
            if (actionsArray != null) {
                val hasMusicUrl = actionsArray.any {
                    (it as? JsonPrimitive)?.contentOrNull.equals("musicUrl", ignoreCase = true)
                }
                if (!hasMusicUrl) continue
            }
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
        val hqHash = track.extra["hqHash"].orEmpty()
        val sqHash = track.extra["sqHash"].orEmpty()
        val resHash = track.extra["resHash"].orEmpty()

        val typesObj = buildJsonObject {
            if (track.key.sourceCode.equals("kg", ignoreCase = true)) {
                if (hash.isNotBlank()) put("128k", buildJsonObject { put("hash", hash) })
                if (hqHash.isNotBlank()) put("320k", buildJsonObject { put("hash", hqHash) })
                if (sqHash.isNotBlank()) put("flac", buildJsonObject { put("hash", sqHash) })
                if (resHash.isNotBlank()) put("flac24bit", buildJsonObject { put("hash", resHash) })
            }
        }

        val musicInfo = buildJsonObject {
            put("songmid", songmid)
            put("id", track.key.trackId)
            put("hash", hash)
            put("copyrightId", copyrightId)
            put("strMediaMid", strMediaMid)
            put("name", track.title)
            put("title", track.title)
            put("singer", track.artist)
            put("artist", track.artist)
            put("albumName", track.album)
            put("album", track.album)
            put("albumMid", albumMid)
            put("albumId", albumId)
            put("interval", formatDuration(track.durationMs))
            put("source", track.key.sourceCode)
            put("_types", typesObj)
            for ((k, v) in track.extra) {
                if (k !in RESERVED_MUSIC_INFO_KEYS) {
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

    private fun checkProbeOrphanBudget() {
        val exceeded = circuitLock.withLock { probeOrphanedThreadCount >= maxProbeOrphanedThreads }
        if (exceeded) {
            throw MusicDomainException(MusicError.ScriptCircuitOpen("测活沙盒异常次数过多，已暂停本次测活"))
        }
    }

    private fun incrementGlobalOrphanCount() {
        circuitLock.withLock { orphanedThreadCount += 1 }
    }

    private fun incrementProbeOrphanCount() {
        circuitLock.withLock { probeOrphanedThreadCount += 1 }
    }

    private suspend fun markSlotWedged(scriptId: String, slot: ScriptSlot) {
        // CRITICAL: Never invoke QuickJs.close() or dispatcher.close() on a wedged slot.
        slot.markWedgedWithoutSpinClose()
        circuitLock.withLock {
            orphanedThreadCount += 1
            circuitOpenUntil[scriptId] = currentTimeMillis() + circuitBreakerCooldownMs
        }
        // Boot can already own stateMutex. acquireActiveSlot rejects wedged slots.
    }

    private suspend fun markProbeSlotWedged(slot: ScriptSlot) {
        // Isolated probe budget: NEVER touches global orphanedThreadCount, circuitOpenUntil, or activeSlot.
        slot.markWedgedWithoutSpinClose()
        circuitLock.withLock {
            probeOrphanedThreadCount += 1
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
        val background: Boolean,
    ) {
        val resolveQueueMutex = Mutex()
        val evalMutex = Mutex()
        val ioScope = CoroutineScope(SupervisorJob())
        val client = if (background && ownsHttpClient) MusicHttpGuard.createCookieFreeClient() else httpClient
        var supportedSources: List<LxPlatformCapability> = emptyList()

        private val lock = PlatformLock()
        private val resolveMap = mutableMapOf<String, CompletableDeferred<Result<ResolvedAudioStream>>>()
        private val httpJobs = mutableMapOf<String, Pair<String, Job>>()
        private val timerJobs = mutableMapOf<Int, Pair<String, Job>>()
        private var closed: Boolean = false
        private var wedged: Boolean = false
        private var evalRunning: Boolean = false
        private var currentActiveReqKey: String = ""

        val isClosed: Boolean
            get() = lock.withLock { closed }

        val isWedged: Boolean
            get() = lock.withLock { wedged }

        fun isEvalRunning(): Boolean = lock.withLock { evalRunning }

        fun getCurrentActiveReqKey(): String = lock.withLock { currentActiveReqKey }

        fun setCurrentActiveReqKey(reqKey: String) {
            lock.withLock { currentActiveReqKey = reqKey }
        }

        // Native JS may ignore cancellation. Keep the mutex on the worker until native
        // execution actually exits, while allowing the caller's watchdog to fire.
        suspend fun runEval(code: String, filename: String): Any? {
            val worker = CoroutineScope(SupervisorJob() + dispatcher.dispatcher)
            val task = worker.async { evaluateLocked(code, filename) }
            return try {
                task.await()
            } finally {
                worker.cancel()
            }
        }

        private suspend fun evaluateLocked(code: String, filename: String): Any? = evalMutex.withLock {
            if (isClosed || isWedged) return@withLock null
            lock.withLock { evalRunning = true }
            try {
                runtime.evaluate(code, filename)
            } finally {
                lock.withLock { evalRunning = false }
            }
        }

        fun registerResolveDeferred(reqKey: String, d: CompletableDeferred<Result<ResolvedAudioStream>>) {
            lock.withLock { resolveMap[reqKey] = d }
        }

        fun removeResolveDeferred(reqKey: String) {
            lock.withLock { resolveMap.remove(reqKey) }
        }

        fun isReqActive(ownerReqKey: String): Boolean =
            ownerReqKey.isEmpty() || lock.withLock { resolveMap.containsKey(ownerReqKey) }

        fun completeResolve(reqKey: String, ok: Boolean, payload: String, qualityCode: String) {
            val target = lock.withLock { resolveMap[reqKey] } ?: return
            if (target.isCompleted) return
            if (!ok) {
                val safeMsg = "音源解析失败"
                target.complete(Result.failure(MusicDomainException(MusicError.Unexpected(safeMsg))))
                return
            }
            try {
                val (url, headers, expiry) = parseResolvedUrlPayload(payload)
                val validUrl = MusicHttpGuard.validateResolvedStreamUrl(url)
                val resolvedQuality = AudioQuality.fromCode(qualityCode) ?: AudioQuality.Q320K
                target.complete(
                    Result.success(
                        ResolvedAudioStream(
                            url = validUrl,
                            quality = resolvedQuality,
                            headers = headers,
                            expiresAtEpochMs = expiry,
                        ),
                    ),
                )
            } catch (e: Throwable) {
                target.complete(Result.failure(e))
            }
        }

        fun registerHttpJob(reqId: String, ownerReqKey: String, job: Job) {
            lock.withLock {
                if (closed || wedged || (ownerReqKey.isNotEmpty() && ownerReqKey !in resolveMap) ||
                    (background && httpJobs.size >= MAX_BACKGROUND_REQUESTS)
                ) {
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

        fun canAddTimer(): Boolean = lock.withLock {
            !closed && !wedged && timerJobs.size < MAX_TIMERS_PER_SLOT
        }

        fun registerTimerJob(timerId: Int, ownerReqKey: String, job: Job): Boolean {
            val accepted = lock.withLock {
                if (closed || wedged || timerJobs.size >= MAX_TIMERS_PER_SLOT ||
                    (ownerReqKey.isNotEmpty() && ownerReqKey !in resolveMap)
                ) {
                    false
                } else {
                    timerJobs[timerId] = ownerReqKey to job
                    true
                }
            }
            if (!accepted) {
                job.cancel()
            }
            return accepted
        }

        fun removeTimerJob(timerId: Int) {
            lock.withLock { timerJobs.remove(timerId) }
        }

        fun cancelTimerJob(timerId: Int) {
            val job = lock.withLock { timerJobs.remove(timerId)?.second }
            job?.cancel()
        }

        fun cancelPendingRequestsFor(ownerReqKey: String) {
            if (ownerReqKey.isEmpty()) return
            val jobsToCancel = lock.withLock {
                val hKeys = httpJobs.filterValues { it.first == ownerReqKey }.keys.toList()
                val tKeys = timerJobs.filterValues { it.first == ownerReqKey }.keys.toList()
                buildList {
                    hKeys.forEach { httpJobs.remove(it)?.second?.let(::add) }
                    tKeys.forEach { timerJobs.remove(it)?.second?.let(::add) }
                }
            }
            jobsToCancel.forEach { it.cancel() }
        }

        suspend fun closeNormally(onWedgedDuringClose: (() -> Unit)? = null) {
            val snapshot = lock.withLock {
                if (closed || wedged) {
                    null
                } else {
                    closed = true
                    val jobs = httpJobs.values.map { it.second } + timerJobs.values.map { it.second }
                    httpJobs.clear()
                    timerJobs.clear()
                    val defs = resolveMap.values.toList()
                    resolveMap.clear()
                    jobs to defs
                }
            } ?: return
            snapshot.first.forEach { it.cancel() }
            ioScope.cancel()
            if (client !== httpClient) client.close()
            snapshot.second.forEach { d ->
                if (!d.isCompleted) d.cancel()
            }
            val acquired = withTimeoutOrNull(CLOSE_MUTEX_TIMEOUT_MS) {
                evalMutex.lock()
                true
            } ?: false
            if (!acquired) {
                // Eval is wedged; skip BOTH runtime.close() and dispatcher.close() to avoid spinning/blocking.
                lock.withLock { wedged = true }
                onWedgedDuringClose?.invoke()
                return
            }
            try {
                withContext(dispatcher.dispatcher) {
                    runCatching { runtime.close() }
                }
            } finally {
                evalMutex.unlock()
            }
            runCatching { dispatcher.close() }
        }

        fun closeNonBlocking() {
            val snapshot = lock.withLock {
                if (closed || wedged) {
                    null
                } else {
                    closed = true
                    val jobs = httpJobs.values.map { it.second } + timerJobs.values.map { it.second }
                    httpJobs.clear()
                    timerJobs.clear()
                    val defs = resolveMap.values.toList()
                    resolveMap.clear()
                    jobs to defs
                }
            } ?: return
            snapshot.first.forEach { it.cancel() }
            ioScope.cancel()
            if (client !== httpClient) client.close()
            snapshot.second.forEach { d ->
                if (!d.isCompleted) d.cancel()
            }
            if (evalMutex.tryLock()) {
                try {
                    runCatching { runtime.close() }
                } finally {
                    evalMutex.unlock()
                }
                runCatching { dispatcher.close() }
            } else {
                // Busy/wedged during non-suspend close(): never spin or block caller thread.
                lock.withLock { wedged = true }
            }
        }

        fun markWedgedWithoutSpinClose() {
            val snapshot = lock.withLock {
                wedged = true
                closed = true
                val jobs = httpJobs.values.map { it.second } + timerJobs.values.map { it.second }
                httpJobs.clear()
                timerJobs.clear()
                val defs = resolveMap.values.toList()
                resolveMap.clear()
                jobs to defs
            }
            snapshot.first.forEach { it.cancel() }
            ioScope.cancel()
            if (client !== httpClient) client.close()
            snapshot.second.forEach { d ->
                if (!d.isCompleted) d.cancel()
            }
            // Deliberately skip runtime.close() and dispatcher.close() to avoid spinning/blocking on wedged thread.
        }

        private fun parseResolvedUrlPayload(payload: String): Triple<String, Map<String, String>, Long?> {
            val trimmed = payload.trim()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
                if (obj != null) {
                    val url = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val headers = (obj["headers"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
                        val text = (v as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        k to text
                    }?.toMap().orEmpty()
                    // Accept only explicit millisecond timestamps, never infer from URL parameters.
                    val expiry = (obj["expiresAtEpochMs"] as? JsonPrimitive)?.contentOrNull
                        ?.toLongOrNull()?.takeIf { it in 1_000_000_000_000L..9_999_999_999_999L }
                    return Triple(url, headers, expiry)
                }
            }
            return Triple(trimmed, emptyMap(), null)
        }
    }

    private fun buildLxBootstrapJs(metadata: LxScriptMetadata): String {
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
                var _timerCallbacks = new Map();
                var _httpSeq = 0;
                var _timerSeq = 0;
                var _activeReqKey = "";

                if (typeof globalThis.global === "undefined") {
                    globalThis.global = globalThis;
                }
                if (typeof globalThis.self === "undefined") {
                    globalThis.self = globalThis;
                }
                if (typeof globalThis.console === "undefined") {
                    var _noop = function() {};
                    globalThis.console = {
                        log: _noop,
                        info: _noop,
                        warn: _noop,
                        error: _noop,
                        debug: _noop,
                        group: _noop,
                        groupEnd: _noop
                    };
                }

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
                function latin1ToBytes(str) {
                    var out = [];
                    for (var i = 0; i < str.length; i++) {
                        var c = str.charCodeAt(i);
                        if (c > 255) {
                            var err = new Error("InvalidCharacterError: character outside Latin-1 range");
                            err.name = "InvalidCharacterError";
                            throw err;
                        }
                        out.push(c & 255);
                    }
                    return out;
                }
                function bytesToLatin1(bytes) {
                    var out = "";
                    for (var i = 0; i < bytes.length; i++) {
                        out += String.fromCharCode(bytes[i] & 255);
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
                    var clean = String(str || "").replace(/[\t\n\f\r ]+/g, "").replace(/-/g, "+").replace(/_/g, "/").replace(/=+$/, "");
                    if (clean.length % 4 === 1) {
                        var err = new Error("InvalidCharacterError: invalid base64 length");
                        err.name = "InvalidCharacterError";
                        throw err;
                    }
                    var out = [];
                    for (var i = 0; i < clean.length; i += 4) {
                        var c0 = B64.indexOf(clean[i]);
                        var c1 = B64.indexOf(clean[i + 1]);
                        var c2 = i + 2 < clean.length ? B64.indexOf(clean[i + 2]) : -1;
                        var c3 = i + 3 < clean.length ? B64.indexOf(clean[i + 3]) : -1;
                        if (c0 < 0 || c1 < 0 || (i + 2 < clean.length && c2 < 0) || (i + 3 < clean.length && c3 < 0)) {
                            var e2 = new Error("InvalidCharacterError: invalid base64 character");
                            e2.name = "InvalidCharacterError";
                            throw e2;
                        }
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
                    if (enc === "latin1" || enc === "binary") return latin1ToBytes(str);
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
                    if (enc === "latin1" || enc === "binary") return bytesToLatin1(bytes);
                    return bytesToUtf8(bytes);
                }

                globalThis.btoa = function(str) {
                    return bytesToB64(latin1ToBytes(String(str)));
                };
                globalThis.atob = function(b64) {
                    return bytesToLatin1(b64ToBytes(String(b64)));
                };

                function SimpleURLSearchParams(init) {
                    this._pairs = [];
                    if (typeof init === "string") {
                        var s = init.charAt(0) === "?" ? init.slice(1) : init;
                        if (s.length > 0) {
                            var parts = s.split("&");
                            for (var i = 0; i < parts.length; i++) {
                                if (!parts[i]) continue;
                                var eq = parts[i].indexOf("=");
                                var k = eq >= 0 ? parts[i].slice(0, eq) : parts[i];
                                var v = eq >= 0 ? parts[i].slice(eq + 1) : "";
                                this._pairs.push([
                                    decodeURIComponent(k.replace(/\+/g, " ")),
                                    decodeURIComponent(v.replace(/\+/g, " "))
                                ]);
                            }
                        }
                    } else if (init && typeof init === "object") {
                        if (Array.isArray(init)) {
                            for (var j = 0; j < init.length; j++) {
                                if (Array.isArray(init[j]) && init[j].length >= 2) {
                                    this._pairs.push([String(init[j][0]), String(init[j][1])]);
                                }
                            }
                        } else if (init._pairs) {
                            for (var p = 0; p < init._pairs.length; p++) {
                                this._pairs.push([init._pairs[p][0], init._pairs[p][1]]);
                            }
                        } else {
                            for (var key in init) {
                                if (Object.prototype.hasOwnProperty.call(init, key)) {
                                    this._pairs.push([String(key), String(init[key])]);
                                }
                            }
                        }
                    }
                }
                SimpleURLSearchParams.prototype.append = function(k, v) {
                    this._pairs.push([String(k), String(v)]);
                };
                SimpleURLSearchParams.prototype.delete = function(k) {
                    var target = String(k);
                    this._pairs = this._pairs.filter(function(pair) { return pair[0] !== target; });
                };
                SimpleURLSearchParams.prototype.get = function(k) {
                    var target = String(k);
                    for (var i = 0; i < this._pairs.length; i++) {
                        if (this._pairs[i][0] === target) return this._pairs[i][1];
                    }
                    return null;
                };
                SimpleURLSearchParams.prototype.getAll = function(k) {
                    var target = String(k);
                    var out = [];
                    for (var i = 0; i < this._pairs.length; i++) {
                        if (this._pairs[i][0] === target) out.push(this._pairs[i][1]);
                    }
                    return out;
                };
                SimpleURLSearchParams.prototype.has = function(k) {
                    return this.get(k) !== null;
                };
                SimpleURLSearchParams.prototype.set = function(k, v) {
                    var target = String(k);
                    var val = String(v);
                    var found = false;
                    var out = [];
                    for (var i = 0; i < this._pairs.length; i++) {
                        if (this._pairs[i][0] === target) {
                            if (!found) {
                                out.push([target, val]);
                                found = true;
                            }
                        } else {
                            out.push(this._pairs[i]);
                        }
                    }
                    if (!found) out.push([target, val]);
                    this._pairs = out;
                };
                SimpleURLSearchParams.prototype.forEach = function(cb, thisArg) {
                    for (var i = 0; i < this._pairs.length; i++) {
                        cb.call(thisArg, this._pairs[i][1], this._pairs[i][0], this);
                    }
                };
                SimpleURLSearchParams.prototype.entries = function() {
                    return this._pairs.slice();
                };
                SimpleURLSearchParams.prototype.toString = function() {
                    return this._pairs.map(function(p) {
                        return encodeURIComponent(p[0]) + "=" + encodeURIComponent(p[1]);
                    }).join("&");
                };
                globalThis.URLSearchParams = SimpleURLSearchParams;

                function SimpleURL(input, base) {
                    var raw = String(input || "").trim();
                    if (base != null && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(raw)) {
                        var b = new SimpleURL(String(base));
                        if (raw.indexOf("//") === 0) {
                            raw = b.protocol + raw;
                        } else if (raw.charAt(0) === "/") {
                            raw = b.origin + raw;
                        } else {
                            var basePath = b.pathname.replace(/[^/]*$/, "");
                            raw = b.origin + basePath + raw;
                        }
                    }
                    var m = /^([a-zA-Z][a-zA-Z0-9+.-]*:)\/\/([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/.exec(raw);
                    if (!m) {
                        throw new TypeError("Invalid URL: " + raw);
                    }
                    this.protocol = m[1].toLowerCase();
                    var authority = m[2] || "";
                    var atIdx = authority.lastIndexOf("@");
                    var hostPort = atIdx >= 0 ? authority.slice(atIdx + 1) : authority;
                    var colonIdx = hostPort.lastIndexOf(":");
                    if (colonIdx >= 0 && hostPort.indexOf("]") < colonIdx) {
                        this.hostname = hostPort.slice(0, colonIdx).toLowerCase();
                        this.port = hostPort.slice(colonIdx + 1);
                    } else {
                        this.hostname = hostPort.toLowerCase();
                        this.port = "";
                    }
                    this.host = this.port ? (this.hostname + ":" + this.port) : this.hostname;
                    this.origin = this.protocol + "//" + this.host;
                    this.pathname = m[3] || "/";
                    this.search = m[4] || "";
                    this.hash = m[5] || "";
                    this.searchParams = new SimpleURLSearchParams(this.search);
                    this.href = this.toString();
                }
                SimpleURL.prototype.toString = function() {
                    var q = this.searchParams ? this.searchParams.toString() : "";
                    var s = q ? ("?" + q) : "";
                    return this.origin + this.pathname + s + (this.hash || "");
                };
                globalThis.URL = SimpleURL;

                globalThis.setTimeout = function(fn, delay) {
                    if (typeof fn !== "function") return 0;
                    var extraArgs = Array.prototype.slice.call(arguments, 2);
                    var id = ++_timerSeq;
                    _timerCallbacks.set(id, { fn: fn, args: extraArgs, owner: _activeReqKey });
                    var ok = __host_timer_schedule(id, Number(delay) || 0, false, _activeReqKey);
                    if (!ok) {
                        _timerCallbacks.delete(id);
                        throw new Error("Timer limit exceeded");
                    }
                    return id;
                };
                globalThis.clearTimeout = function(id) {
                    var num = Number(id) || 0;
                    if (num > 0) {
                        _timerCallbacks.delete(num);
                        __host_timer_cancel(num);
                    }
                };
                globalThis.setInterval = function(fn, delay) {
                    if (typeof fn !== "function") return 0;
                    var extraArgs = Array.prototype.slice.call(arguments, 2);
                    var id = ++_timerSeq;
                    _timerCallbacks.set(id, { fn: fn, args: extraArgs, owner: _activeReqKey });
                    var ok = __host_timer_schedule(id, Number(delay) || 0, true, _activeReqKey);
                    if (!ok) {
                        _timerCallbacks.delete(id);
                        throw new Error("Timer limit exceeded");
                    }
                    return id;
                };
                globalThis.clearInterval = function(id) {
                    globalThis.clearTimeout(id);
                };

                var EVENT_NAMES = {
                    inited: "inited",
                    request: "request",
                    updateAlert: "updateAlert"
                };

                function on(eventName, handler) {
                    if (eventName === EVENT_NAMES.request && typeof handler === "function") {
                        _reqHandler = handler;
                        return Promise.resolve();
                    }
                    return Promise.reject(new Error("The event is not supported: " + eventName));
                }

                function send(eventName, data) {
                    if (eventName === EVENT_NAMES.inited) {
                        __host_inited(JSON.stringify(data || {}));
                        return Promise.resolve();
                    }
                    if (eventName === EVENT_NAMES.updateAlert) {
                        return Promise.resolve();
                    }
                    return Promise.resolve();
                }

                function hasHeaderCI(headers, name) {
                    var target = String(name).toLowerCase();
                    for (var k in headers) {
                        if (Object.prototype.hasOwnProperty.call(headers, k) && String(k).toLowerCase() === target) {
                            return true;
                        }
                    }
                    return false;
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
                    var method = String(opts.method || "GET").trim().toUpperCase();
                    var headers = {};
                    if (opts.headers && typeof opts.headers === "object") {
                        for (var hk in opts.headers) {
                            if (Object.prototype.hasOwnProperty.call(opts.headers, hk) && opts.headers[hk] != null) {
                                headers[hk] = String(opts.headers[hk]);
                            }
                        }
                    }
                    var body = "";
                    if (opts.body != null) {
                        if (typeof opts.body === "string") {
                            body = opts.body;
                        } else {
                            body = JSON.stringify(opts.body);
                            if (!hasHeaderCI(headers, "content-type")) {
                                headers["Content-Type"] = "application/json";
                            }
                        }
                    } else if (opts.form != null) {
                        if (typeof opts.form === "string") {
                            body = opts.form;
                        } else {
                            var parts = [];
                            for (var k in opts.form) {
                                if (Object.prototype.hasOwnProperty.call(opts.form, k)) {
                                    parts.push(encodeURIComponent(k) + "=" + encodeURIComponent(String(opts.form[k])));
                                }
                            }
                            body = parts.join("&");
                        }
                        if (!hasHeaderCI(headers, "content-type")) {
                            headers["Content-Type"] = "application/x-www-form-urlencoded";
                        }
                    }
                    var timeoutMs = (typeof opts.timeout === "number" && opts.timeout > 0) ? opts.timeout : 0;
                    __host_http_request(reqId, _activeReqKey, String(url || ""), method, JSON.stringify(headers), body, timeoutMs);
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

                globalThis.__lx_dispatch_http = function(reqId, ownerReqKey, errMsg, resp) {
                    var cb = _reqCallbacks.get(reqId);
                    if (!cb) return;
                    _reqCallbacks.delete(reqId);
                    var prevKey = _activeReqKey;
                    _activeReqKey = ownerReqKey || "";
                    try {
                        if (errMsg != null) {
                            cb(new Error(String(errMsg)), null, null);
                        } else {
                            var body = resp ? resp.body : "";
                            var parsed = body;
                            try {
                                if (typeof body === "string") {
                                    var trimmed = body.trim();
                                    if (trimmed.length > 0 && (trimmed[0] === "{" || trimmed[0] === "[")) {
                                        parsed = JSON.parse(trimmed);
                                    }
                                }
                            } catch (_) {}
                            var respObj = {
                                statusCode: resp ? resp.statusCode : 0,
                                statusMessage: resp ? (resp.statusMessage || "") : "",
                                headers: resp ? (resp.headers || {}) : {},
                                body: parsed,
                                raw: bufFrom(typeof body === "string" ? body : ""),
                                rawBody: body
                            };
                            cb(null, respObj, parsed);
                        }
                    } finally {
                        _activeReqKey = prevKey;
                    }
                };

                globalThis.__lx_dispatch_timer = function(timerId, ownerReqKey, repeat) {
                    var entry = _timerCallbacks.get(timerId);
                    if (!entry) return;
                    if (!repeat) {
                        _timerCallbacks.delete(timerId);
                    }
                    var prevKey = _activeReqKey;
                    _activeReqKey = ownerReqKey || entry.owner || "";
                    try {
                        entry.fn.apply(null, entry.args || []);
                    } finally {
                        _activeReqKey = prevKey;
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
                    from: bufFrom,
                    isBuffer: function(obj) {
                        return Boolean(obj && obj.__isLxBuf === true);
                    },
                    alloc: function(size, fill) {
                        var n = Math.max(0, Number(size) || 0);
                        var f = typeof fill === "number" ? (fill & 255) : 0;
                        var arr = new Array(n);
                        for (var i = 0; i < n; i++) arr[i] = f;
                        return makeBuf(arr);
                    },
                    concat: function(list) {
                        var out = [];
                        if (Array.isArray(list)) {
                            for (var i = 0; i < list.length; i++) {
                                var chunk = toByteArray(list[i]);
                                for (var j = 0; j < chunk.length; j++) out.push(chunk[j]);
                            }
                        }
                        return makeBuf(out);
                    },
                    byteLength: function(str, enc) {
                        return toByteArray(str, enc).length;
                    }
                };

                var _scriptInfo = $scriptInfoJson;
                _scriptInfo.rawScript = String(__host_get_raw_script() || "");

                globalThis.lx = {
                    EVENT_NAMES: EVENT_NAMES,
                    on: on,
                    send: send,
                    request: request,
                    utils: utils,
                    version: "2.0.0",
                    env: "mobile",
                    currentScriptInfo: _scriptInfo
                };
            })();
        """.trimIndent()
    }

    companion object {
        const val MEMORY_LIMIT_BYTES: Long = 32L * 1024L * 1024L
        const val MAX_STACK_BYTES: Long = 512L * 1024L
        const val DEFAULT_INIT_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_CIRCUIT_COOLDOWN_MS: Long = 30_000L
        const val MAX_ORPHANED_THREADS: Int = 3
        const val MAX_PROBE_ORPHANED_THREADS: Int = 3
        const val MAX_BACKGROUND_REQUESTS: Int = 3
        const val MAX_TIMERS_PER_SLOT: Int = 128
        const val MIN_INTERVAL_MS: Long = 16L
        const val CLOSE_MUTEX_TIMEOUT_MS: Long = 300L

        private val RESERVED_MUSIC_INFO_KEYS = setOf(
            "songmid", "id", "hash", "copyrightId", "strMediaMid",
            "albumMid", "albumId", "name", "title", "singer", "artist",
            "albumName", "album", "interval", "source", "_types",
        )
    }
}
