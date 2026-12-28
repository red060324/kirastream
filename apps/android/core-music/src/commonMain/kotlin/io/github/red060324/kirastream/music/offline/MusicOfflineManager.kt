package io.github.red060324.kirastream.music.offline

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.policy.DownloadStatePolicy
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.provider.AudioResolutionCandidate
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.AudioResponseGuard
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.Sha256
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile

class MusicOfflineManager(
    private val store: OfflineDownloadStore,
    private val filePort: MusicOfflineFilePort,
    private val sourceProvider: AudioSourceProvider,
    private val httpClient: HttpClient,
    private val scope: CoroutineScope,
    private val onProgressCommitIntervalMs: Long = 350L,
    private val maxConcurrentDownloads: Int = 2,
    private val resolutionPipeline: AudioResolutionPipeline? = null,
) : OfflineDownloadEngine {

    override val domainId: DomainId = MusicDomainId

    private val json = Json { ignoreUnknownKeys = true }
    private val reconcileMutex = Mutex()
    private val downloadSemaphore = Semaphore(maxConcurrentDownloads.coerceAtLeast(1))
    private val jobLock = PlatformLock()
    private val activeJobs = mutableMapOf<String, Job>()
    private val cancelledIds = mutableSetOf<String>()
    private val pausedIds = mutableSetOf<String>()
    @Volatile
    private var reconciled = false

    suspend fun ensureReconciled() {
        if (reconciled) return
        withContext(Dispatchers.IO) {
            reconcileMutex.withLock {
                if (reconciled) return@withLock
                reconcileOnStartupLocked()
                reconciled = true
            }
        }
    }

    private suspend fun reconcileOnStartupLocked() {
        filePort.ensureTracksDir()
        // Strictly filter ONLY domainId == MusicDomainId; never touch anime or other domains!
        val musicItems = store.observeAll(MusicDomainId).first()
        val expectedPartNames = mutableSetOf<String>()
        for (item in musicItems) {
            val payload = decodePayload(item.localRef)
            val partName = payload?.let { partFileNameFor(it.localFilePath) }
            if (partName != null && item.state != DownloadState.COMPLETED) {
                expectedPartNames += partName
            }
            if (item.state == DownloadState.QUEUED ||
                item.state == DownloadState.RESOLVING ||
                item.state == DownloadState.DOWNLOADING
            ) {
                val partLen = partName?.let { filePort.partLength(it) } ?: item.downloadedBytes
                store.upsert(
                    item.copy(
                        state = DownloadState.PAUSED,
                        downloadedBytes = partLen,
                        errorReason = null,
                        updatedAtEpochMs = currentTimeMillis(),
                    ),
                )
            }
        }
        // Clean orphan .part files with no matching music Room row
        for (partFile in filePort.listPartFileNames()) {
            if (partFile !in expectedPartNames) {
                filePort.deletePart(partFile)
            }
        }
    }

    suspend fun enqueueTrack(
        track: AudioTrack,
        quality: AudioQuality,
    ): Boolean {
        val item = buildDownloadItem(track, quality)
        return enqueue(item)
    }

    override suspend fun enqueue(item: OfflineDownloadItem): Boolean {
        ensureReconciled()
        require(item.domainId == MusicDomainId) { "MusicOfflineManager only handles music domain" }
        val existing = store.findById(item.id)
        if (existing != null && DownloadStatePolicy.isActiveOrFinishedForDedup(existing.state)) {
            return false
        }
        val queued = item.copy(
            state = DownloadState.QUEUED,
            errorReason = null,
            updatedAtEpochMs = currentTimeMillis(),
        )
        jobLock.withLock {
            cancelledIds.remove(queued.id)
            pausedIds.remove(queued.id)
        }
        store.upsert(queued)
        launchDownloadJob(queued.id)
        return true
    }

    override suspend fun pause(id: String) {
        ensureReconciled()
        val job = jobLock.withLock {
            pausedIds.add(id)
            activeJobs.remove(id)
        }
        job?.cancelAndJoin()
        val current = store.findById(id) ?: return
        if (current.domainId != MusicDomainId) return
        if (current.state == DownloadState.COMPLETED || current.state == DownloadState.PAUSED) return
        if (DownloadStatePolicy.canTransition(current.state, DownloadState.PAUSED)) {
            val payload = decodePayload(current.localRef)
            val partLen = payload?.let { filePort.partLength(partFileNameFor(it.localFilePath)) }
                ?: current.downloadedBytes
            store.upsert(
                current.copy(
                    state = DownloadState.PAUSED,
                    downloadedBytes = partLen,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
        }
    }

    override suspend fun resume(id: String) {
        ensureReconciled()
        val current = store.findById(id) ?: return
        if (current.domainId != MusicDomainId) return
        if (current.state != DownloadState.PAUSED && current.state != DownloadState.FAILED) return
        jobLock.withLock {
            cancelledIds.remove(id)
            pausedIds.remove(id)
        }
        store.upsert(
            current.copy(
                state = DownloadState.QUEUED,
                errorReason = null,
                updatedAtEpochMs = currentTimeMillis(),
            ),
        )
        launchDownloadJob(id)
    }

    override suspend fun retry(id: String) {
        resume(id)
    }

    override suspend fun remove(id: String) {
        ensureReconciled()
        val job = jobLock.withLock {
            cancelledIds.add(id)
            pausedIds.remove(id)
            activeJobs.remove(id)
        }
        job?.cancelAndJoin()

        val existing = store.findById(id)
        if (existing != null && existing.domainId == MusicDomainId) {
            decodePayload(existing.localRef)?.let { payload ->
                val finalName = finalFileNameFor(payload.localFilePath)
                filePort.deletePart(partFileNameFor(payload.localFilePath))
                filePort.deleteFinal(finalName)
            }
            store.deleteById(id)
        }
    }

    /**
     * Re-downloads a corrupted or missing completed item by removing it first (cleaning DB + disk)
     * and re-enqueueing cleanly without mutating `:core-common` [DownloadStatePolicy].
     */
    suspend fun redownload(id: String): Boolean {
        ensureReconciled()
        val existing = store.findById(id) ?: return false
        if (existing.domainId != MusicDomainId) return false
        val payload = decodePayload(existing.localRef) ?: return false
        remove(id)
        return enqueueTrack(payload.track, payload.quality)
    }

    suspend fun findCompletedLocalFile(trackKey: AudioTrackKey): Pair<OfflineDownloadItem, String>? {
        val id = itemIdFor(trackKey)
        val item = store.findById(id) ?: return null
        if (item.domainId != MusicDomainId || item.state != DownloadState.COMPLETED) return null
        val payload = decodePayload(item.localRef) ?: return null
        val finalName = finalFileNameFor(payload.localFilePath)
        if (!filePort.finalExists(finalName)) return null
        return item to filePort.absoluteFinalPath(finalName)
    }

    suspend fun findItemForTrack(trackKey: AudioTrackKey): OfflineDownloadItem? =
        store.findById(itemIdFor(trackKey))

    fun isLocalFileIntact(item: OfflineDownloadItem): Boolean {
        if (item.domainId != MusicDomainId || item.state != DownloadState.COMPLETED) return false
        val payload = decodePayload(item.localRef) ?: return false
        val finalName = finalFileNameFor(payload.localFilePath)
        if (!filePort.finalExists(finalName)) return false
        if (item.totalBytes > 0L && filePort.finalLength(finalName) != item.totalBytes) return false
        return true
    }

    fun decodePayload(localRef: String): MusicOfflinePayload? =
        runCatching { json.decodeFromString<MusicOfflinePayload>(localRef) }.getOrNull()

    fun buildDownloadItem(track: AudioTrack, quality: AudioQuality): OfflineDownloadItem {
        val provider = resolutionPipeline?.providerFor(track.key.providerId)
            ?: sourceProvider.takeIf { it.providerId == track.key.providerId }
        val effectiveQuality = provider?.normalizeOfflineQuality(track.key.sourceCode, quality) ?: quality
        val ext = provider?.preferredFileExtension(effectiveQuality) ?: effectiveQuality.preferredExtension
        val mimeType = provider?.preferredMimeType(effectiveQuality)
            ?: if (ext == "flac") "audio/flac" else "audio/mpeg"
        val hash = Sha256.hex(track.key.serialized)
        val relPath = "tracks/$hash.$ext"
        val payload = MusicOfflinePayload(
            track = track,
            quality = effectiveQuality,
            localFilePath = relPath,
            mimeType = mimeType,
        )
        val platformName = provider?.sourceDisplayName(track.key.sourceCode)
            ?: resolutionPipeline?.sourceDisplayName(track.key.sourceCode)
            ?: MusicPlatform.fromCode(track.key.sourceCode)?.displayName
            ?: track.key.sourceCode
        return OfflineDownloadItem(
            id = itemIdFor(track.key),
            domainId = MusicDomainId,
            groupId = track.key.sourceCode,
            groupTitle = platformName,
            itemKey = track.key.serialized,
            title = track.title,
            subtitle = track.displaySubtitle,
            coverUrl = track.coverUrl,
            state = DownloadState.QUEUED,
            downloadedBytes = 0L,
            totalBytes = 0L,
            localRef = json.encodeToString(payload),
            errorReason = null,
            updatedAtEpochMs = currentTimeMillis(),
        )
    }

    private fun launchDownloadJob(id: String) {
        val job = scope.launch {
            try {
                downloadSemaphore.withPermit {
                    runDownloadPipeline(id)
                }
            } finally {
                jobLock.withLock {
                    if (activeJobs[id] === coroutineContext[Job]) {
                        activeJobs.remove(id)
                    }
                }
            }
        }
        jobLock.withLock {
            activeJobs[id]?.cancel()
            activeJobs[id] = job
        }
    }

    private suspend fun runDownloadPipeline(id: String) {
        if (isCancelledOrPaused(id)) return
        val initial = store.findById(id) ?: return
        if (initial.state == DownloadState.COMPLETED) return
        val payload = decodePayload(initial.localRef) ?: run {
            markFailed(initial, "离线元数据损坏")
            return
        }

        val finalName = finalFileNameFor(payload.localFilePath)
        val partName = partFileNameFor(payload.localFilePath)

        // Transition QUEUED -> RESOLVING
        var current = initial.copy(
            state = DownloadState.RESOLVING,
            errorReason = null,
            updatedAtEpochMs = currentTimeMillis(),
        )
        if (!commitIfNotCancelled(current)) return

        val pipeline = resolutionPipeline
        if (pipeline != null) {
            runPipelineManagedDownload(id, current, payload, partName, finalName, pipeline)
            return
        }

        // Legacy single-provider mode (when no AudioResolutionPipeline is injected)
        var resolved: ResolvedAudioStream = try {
            sourceProvider.resolveStream(payload.track, payload.quality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            markFailed(current, e.error.userMessage)
            return
        } catch (e: Throwable) {
            markFailed(current, MusicHttpGuard.redactSecrets(e.message).ifBlank { "解析音频地址失败" })
            return
        }

        if (isCancelledOrPaused(id)) return

        for (attempt in 0..1) {
            val outcome = executeStreamingDownload(
                item = current,
                stream = resolved,
                partName = partName,
                finalName = finalName,
            )
            when (outcome) {
                is DownloadAttemptOutcome.Completed -> return
                is DownloadAttemptOutcome.Cancelled -> return
                is DownloadAttemptOutcome.NonAudioResponse -> {
                    if (!isCancelledOrPaused(id)) {
                        filePort.deletePart(partName)
                        markFailed(current, outcome.reason, clearProgress = true)
                    }
                    return
                }
                is DownloadAttemptOutcome.ExpiredUrl -> {
                    if (attempt == 0 && !isCancelledOrPaused(id)) {
                        resolved = try {
                            sourceProvider.resolveStream(payload.track, payload.quality)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: MusicDomainException) {
                            markFailed(current, e.error.userMessage)
                            return
                        } catch (e: Throwable) {
                            markFailed(current, "刷新音频地址失败")
                            return
                        }
                        current = store.findById(id) ?: return
                        continue
                    } else {
                        markFailed(current, "音频链接已失效 (HTTP ${outcome.statusCode})")
                        return
                    }
                }
                is DownloadAttemptOutcome.NetworkPaused -> {
                    if (!isCancelledOrPaused(id)) {
                        val partLen = filePort.partLength(partName)
                        val latest = store.findById(id) ?: current
                        commitIfNotCancelled(
                            latest.copy(
                                state = DownloadState.PAUSED,
                                downloadedBytes = partLen,
                                errorReason = outcome.reason,
                                updatedAtEpochMs = currentTimeMillis(),
                            ),
                        )
                    }
                    return
                }
                is DownloadAttemptOutcome.FatalFailed -> {
                    markFailed(current, outcome.reason)
                    return
                }
            }
        }
    }

    private suspend fun runPipelineManagedDownload(
        id: String,
        initialCurrent: OfflineDownloadItem,
        payload: MusicOfflinePayload,
        partName: String,
        finalName: String,
        pipeline: AudioResolutionPipeline,
    ) {
        var current = initialCurrent
        val attemptedScriptIds = linkedSetOf<String>()
        var lastErrorMessage = "解析音频地址失败"
        var sawNonAudio = false

        while (!isCancelledOrPaused(id)) {
            val candidates: List<AudioResolutionCandidate> = try {
                pipeline.planCandidates(
                    track = payload.track,
                    preferredQuality = payload.quality,
                    manualOverrideScriptId = null,
                    excludeScriptIds = attemptedScriptIds,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicDomainException) {
                if (attemptedScriptIds.isEmpty()) {
                    markFailed(current, e.error.userMessage)
                    return
                }
                break
            } catch (e: Throwable) {
                if (attemptedScriptIds.isEmpty()) {
                    markFailed(current, MusicHttpGuard.redactSecrets(e.message).ifBlank { "解析音频地址失败" })
                    return
                }
                break
            }

            val candidate = candidates.firstOrNull() ?: break
            val isCrossScriptFallback = attemptedScriptIds.isNotEmpty()
            attemptedScriptIds += candidate.scriptId

            if (isCrossScriptFallback) {
                if (isCancelledOrPaused(id)) return
                // NEVER splice bytes from two different scripts: clear previous script's .part
                filePort.deletePart(partName)
                current = (store.findById(id) ?: current).copy(
                    state = DownloadState.RESOLVING,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                )
                if (!commitIfNotCancelled(current)) return
            }

            var resolved = try {
                pipeline.resolveCandidate(payload.track, candidate, exactQuality = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicDomainException) {
                lastErrorMessage = e.error.userMessage
                pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = false)
                if (!pipeline.isAutoFallbackEnabled()) break
                continue
            } catch (e: Throwable) {
                lastErrorMessage = MusicHttpGuard.redactSecrets(e.message).ifBlank { "解析音频地址失败" }
                pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = false)
                if (!pipeline.isAutoFallbackEnabled()) break
                continue
            }

            if (isCancelledOrPaused(id)) return

            var shouldFallback = false
            for (attempt in 0..1) {
                val outcome = executeStreamingDownload(
                    item = current,
                    stream = resolved,
                    partName = partName,
                    finalName = finalName,
                )
                when (outcome) {
                    is DownloadAttemptOutcome.Completed -> {
                        if (candidate.isFallback) {
                            pipeline.recordTrackBinding(payload.track.key, candidate.scriptId, candidate.scriptVersion)
                        }
                        return
                    }
                    is DownloadAttemptOutcome.Cancelled -> return
                    is DownloadAttemptOutcome.NonAudioResponse -> {
                        sawNonAudio = true
                        lastErrorMessage = outcome.reason
                        pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = true)
                        shouldFallback = pipeline.isAutoFallbackEnabled()
                        break
                    }
                    is DownloadAttemptOutcome.ExpiredUrl -> {
                        if (attempt == 0 && !isCancelledOrPaused(id)) {
                            resolved = try {
                                pipeline.resolveCandidate(payload.track, candidate, exactQuality = false)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: MusicDomainException) {
                                lastErrorMessage = e.error.userMessage
                                pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = false)
                                shouldFallback = pipeline.isAutoFallbackEnabled()
                                break
                            } catch (e: Throwable) {
                                lastErrorMessage = "刷新音频地址失败"
                                pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = false)
                                shouldFallback = pipeline.isAutoFallbackEnabled()
                                break
                            }
                            current = store.findById(id) ?: return
                            continue
                        } else {
                            lastErrorMessage = "音频链接已失效 (HTTP ${outcome.statusCode})"
                            pipeline.reportStreamFailure(payload.track.key, candidate.scriptId, candidate.scriptVersion, nonAudio = false)
                            shouldFallback = pipeline.isAutoFallbackEnabled()
                            break
                        }
                    }
                    is DownloadAttemptOutcome.NetworkPaused -> {
                        if (!isCancelledOrPaused(id)) {
                            val partLen = filePort.partLength(partName)
                            val latest = store.findById(id) ?: current
                            commitIfNotCancelled(
                                latest.copy(
                                    state = DownloadState.PAUSED,
                                    downloadedBytes = partLen,
                                    errorReason = outcome.reason,
                                    updatedAtEpochMs = currentTimeMillis(),
                                ),
                            )
                        }
                        return
                    }
                    is DownloadAttemptOutcome.FatalFailed -> {
                        markFailed(current, outcome.reason)
                        return
                    }
                }
            }
            if (!shouldFallback) break
        }

        if (!isCancelledOrPaused(id)) {
            if (sawNonAudio) {
                filePort.deletePart(partName)
                markFailed(current, lastErrorMessage, clearProgress = true)
            } else {
                markFailed(current, lastErrorMessage)
            }
        }
    }

    private suspend fun executeStreamingDownload(
        item: OfflineDownloadItem,
        stream: ResolvedAudioStream,
        partName: String,
        finalName: String,
    ): DownloadAttemptOutcome {
        var currentUrl = try {
            validateOfflineStreamUrl(stream.url)
        } catch (e: MusicDomainException) {
            return DownloadAttemptOutcome.FatalFailed(e.error.userMessage)
        }

        filePort.ensureTracksDir()
        var resumeOffset = filePort.partLength(partName)
        var knownTotal = item.totalBytes
        var crossOriginRedirect = false
        var allowHttpsSafeHeaders = true

        return try {
            for (hop in 0..MusicHttpGuard.MAX_REDIRECTS) {
                if (isCancelledOrPaused(item.id)) return DownloadAttemptOutcome.Cancelled
                val hopResult = httpClient.prepareGet(currentUrl) {
                    for ((k, v) in stream.headers) {
                        val lower = k.lowercase()
                        if (lower in MANAGED_STREAM_HEADERS) continue
                        val permitted = when {
                            !crossOriginRedirect -> true
                            allowHttpsSafeHeaders -> lower in SAFE_CROSS_ORIGIN_HTTPS_HEADERS
                            else -> false
                        }
                        if (permitted) {
                            header(k, v)
                        }
                    }
                    if (resumeOffset > 0L) {
                        header(HttpHeaders.Range, "bytes=$resumeOffset-")
                    }
                }.execute { response ->
                    if (isCancelledOrPaused(item.id)) {
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                    }

                    val status = response.status.value
                    if (status in REDIRECT_STATUSES) {
                        val location = response.headers[HttpHeaders.Location]?.trim().orEmpty()
                        if (location.isEmpty()) {
                            return@execute StreamingHopResult.Done(
                                DownloadAttemptOutcome.FatalFailed("重定向缺少目标地址"),
                            )
                        }
                        val nextUrl = try {
                            resolveOfflineRedirectUrl(currentUrl, location)
                        } catch (e: MusicDomainException) {
                            return@execute StreamingHopResult.Done(
                                DownloadAttemptOutcome.FatalFailed(e.error.userMessage),
                            )
                        }
                        return@execute StreamingHopResult.Redirect(nextUrl)
                    }

                    if (status == 403 || status == 404 || status == 410) {
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.ExpiredUrl(status))
                    }
                    if (status != 200 && status != 206) {
                        return@execute StreamingHopResult.Done(
                            DownloadAttemptOutcome.FatalFailed("下载失败 (HTTP $status)"),
                        )
                    }

                    val contentType = response.headers[HttpHeaders.ContentType]
                    if (AudioResponseGuard.isRejectedContentType(contentType)) {
                        return@execute StreamingHopResult.Done(
                            DownloadAttemptOutcome.NonAudioResponse("音源返回无效音频内容"),
                        )
                    }

                    val pendingKnownTotal: Long
                    val shouldTruncateFor200: Boolean
                    if (status == 206) {
                        val contentRange = response.headers[HttpHeaders.ContentRange].orEmpty()
                        val parsed = parseContentRange(contentRange)
                            ?: return@execute StreamingHopResult.Done(
                                DownloadAttemptOutcome.FatalFailed("服务端 206 响应缺少有效 Content-Range"),
                            )
                        if (parsed.start != resumeOffset) {
                            return@execute StreamingHopResult.Done(
                                DownloadAttemptOutcome.FatalFailed("断点续传偏移不匹配"),
                            )
                        }
                        pendingKnownTotal = if (parsed.total > 0L) {
                            if (knownTotal > 0L && knownTotal != parsed.total) {
                                return@execute StreamingHopResult.Done(
                                    DownloadAttemptOutcome.FatalFailed("断点续传文件总长发生冲突"),
                                )
                            }
                            parsed.total
                        } else {
                            knownTotal
                        }
                        shouldTruncateFor200 = false
                    } else {
                        val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
                        pendingKnownTotal = if (contentLength > 0L) contentLength else knownTotal
                        shouldTruncateFor200 = resumeOffset > 0L
                    }

                    val channel = response.bodyAsChannel()
                    // Strictly at logical offset 0, sniff up to 64 bytes (loop-accumulating small chunks)
                    // BEFORE truncating any existing .part or committing DOWNLOADING.
                    var sniffBuf: ByteArray? = null
                    var sniffLen = 0
                    val isLogicalOffsetZero = (status == 200) || (status == 206 && resumeOffset == 0L)
                    if (isLogicalOffsetZero && AudioResponseGuard.requiresMagicSniff(contentType)) {
                        val probe = ByteArray(AudioResponseGuard.MAX_MAGIC_SNIFF_BYTES)
                        while (sniffLen < probe.size) {
                            if (isCancelledOrPaused(item.id)) {
                                return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                            }
                            val n = channel.readAvailable(probe, sniffLen, probe.size - sniffLen)
                            if (n < 0) break
                            if (n == 0) continue
                            sniffLen += n
                        }
                        if (isCancelledOrPaused(item.id)) {
                            return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                        }
                        if (sniffLen > 0 && AudioResponseGuard.isTextPayloadSignature(probe, sniffLen)) {
                            return@execute StreamingHopResult.Done(
                                DownloadAttemptOutcome.NonAudioResponse("音源返回无效音频内容"),
                            )
                        }
                        sniffBuf = probe
                    }

                    knownTotal = pendingKnownTotal
                    if (shouldTruncateFor200) {
                        filePort.truncatePart(partName)
                        resumeOffset = 0L
                    }

                    var written = resumeOffset
                    var latestItem = item.copy(
                        state = DownloadState.DOWNLOADING,
                        downloadedBytes = written,
                        totalBytes = knownTotal,
                        errorReason = null,
                        updatedAtEpochMs = currentTimeMillis(),
                    )
                    if (!commitIfNotCancelled(latestItem)) {
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                    }

                    if (sniffBuf != null && sniffLen > 0) {
                        if (isCancelledOrPaused(item.id)) {
                            return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                        }
                        filePort.appendPart(partName, sniffBuf, sniffLen)
                        written += sniffLen
                    }

                    val buf = ByteArray(16 * 1024)
                    var lastCommitMs = currentTimeMillis()
                    while (true) {
                        if (isCancelledOrPaused(item.id)) {
                            return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                        }
                        val read = channel.readAvailable(buf, 0, buf.size)
                        if (read < 0) break
                        if (read == 0) continue
                        if (isCancelledOrPaused(item.id)) {
                            return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                        }

                        filePort.appendPart(partName, buf, read)
                        written += read
                        val now = currentTimeMillis()
                        if (now - lastCommitMs >= onProgressCommitIntervalMs) {
                            latestItem = latestItem.copy(
                                downloadedBytes = written,
                                totalBytes = knownTotal,
                                updatedAtEpochMs = now,
                            )
                            if (!commitIfNotCancelled(latestItem)) {
                                return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                            }
                            lastCommitMs = now
                        }
                    }

                    if (isCancelledOrPaused(item.id)) {
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                    }

                    // Premature EOF guard before atomic rename
                    val actualPartLen = filePort.partLength(partName)
                    if (actualPartLen <= 0L) {
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.FatalFailed("下载内容为空"))
                    }
                    if (knownTotal > 0L && actualPartLen != knownTotal) {
                        return@execute StreamingHopResult.Done(
                            DownloadAttemptOutcome.FatalFailed("音频流提前中断，校验未通过"),
                        )
                    }

                    val moved = filePort.atomicMovePartToFinal(partName, finalName)
                    if (!moved) {
                        return@execute StreamingHopResult.Done(
                            DownloadAttemptOutcome.FatalFailed("写入本地离线文件失败"),
                        )
                    }
                    val finalSize = filePort.finalLength(finalName).takeIf { it > 0L } ?: actualPartLen
                    val syncedLocalRef = decodePayload(latestItem.localRef)?.let { existingPayload ->
                        if (existingPayload.quality != stream.quality) {
                            json.encodeToString(existingPayload.copy(quality = stream.quality))
                        } else {
                            latestItem.localRef
                        }
                    } ?: latestItem.localRef
                    val completed = latestItem.copy(
                        state = DownloadState.COMPLETED,
                        downloadedBytes = finalSize,
                        totalBytes = if (knownTotal > 0L) knownTotal else finalSize,
                        localRef = syncedLocalRef,
                        errorReason = null,
                        updatedAtEpochMs = currentTimeMillis(),
                    )
                    if (!commitIfNotCancelled(completed)) {
                        filePort.deleteFinal(finalName)
                        return@execute StreamingHopResult.Done(DownloadAttemptOutcome.Cancelled)
                    }
                    StreamingHopResult.Done(DownloadAttemptOutcome.Completed)
                }

                when (hopResult) {
                    is StreamingHopResult.Done -> return hopResult.outcome
                    is StreamingHopResult.Redirect -> {
                        if (hop == MusicHttpGuard.MAX_REDIRECTS) {
                            return DownloadAttemptOutcome.FatalFailed("重定向次数过多")
                        }
                        val nextUrl = hopResult.nextUrl
                        val currentHttps = isHttpsUrl(currentUrl)
                        val nextHttps = isHttpsUrl(nextUrl)
                        if (!isSameOrigin(currentUrl, nextUrl)) {
                            crossOriginRedirect = true
                            allowHttpsSafeHeaders = allowHttpsSafeHeaders && currentHttps && nextHttps
                        } else if (crossOriginRedirect) {
                            allowHttpsSafeHeaders = allowHttpsSafeHeaders && currentHttps && nextHttps
                        }
                        currentUrl = nextUrl
                    }
                }
            }
            DownloadAttemptOutcome.FatalFailed("重定向次数过多")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val safe = MusicHttpGuard.redactSecrets(e.message).ifBlank { "网络连接中断" }
            DownloadAttemptOutcome.NetworkPaused(safe)
        }
    }

    private fun validateOfflineStreamUrl(rawUrl: String): String {
        val validated = MusicHttpGuard.validateResolvedStreamUrl(rawUrl)
        val parsed = runCatching { Url(validated) }.getOrNull()
            ?: throw MusicDomainException(MusicError.SecurityViolation("不合法的音频下载地址"))
        if (parsed.host.isBlank()) {
            throw MusicDomainException(MusicError.SecurityViolation("不合法的音频下载地址"))
        }
        val authority = validated
            .substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if ('@' in authority || parsed.user != null || parsed.password != null) {
            throw MusicDomainException(MusicError.SecurityViolation("地址包含凭据"))
        }
        return validated
    }

    private fun resolveOfflineRedirectUrl(baseUrl: String, location: String): String {
        val trimmed = location.trim()
        val candidate = when {
            trimmed.startsWith("//") -> {
                val baseScheme = Url(baseUrl).protocol.name.lowercase()
                "$baseScheme:$trimmed"
            }
            SCHEME_PREFIX_REGEX.containsMatchIn(trimmed) -> trimmed
            else -> {
                val base = runCatching { Url(baseUrl) }.getOrNull()
                    ?: throw MusicDomainException(MusicError.SecurityViolation("无效重定向"))
                val scheme = base.protocol.name.lowercase()
                val portPart = if (base.specifiedPort != 0 && base.specifiedPort != base.protocol.defaultPort) {
                    ":${base.specifiedPort}"
                } else {
                    ""
                }
                val origin = "$scheme://${base.host}$portPart"
                when {
                    trimmed.startsWith("/") -> "$origin$trimmed"
                    trimmed.startsWith("?") -> "$origin${base.encodedPath.ifBlank { "/" }}$trimmed"
                    trimmed.startsWith("#") -> {
                        val q = base.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
                        "$origin${base.encodedPath.ifBlank { "/" }}$q$trimmed"
                    }
                    else -> {
                        val basePath = base.encodedPath.ifBlank { "/" }
                        val dir = basePath.substringBeforeLast('/', "")
                        val combined = normalizeRelativePath("$dir/$trimmed")
                        "$origin$combined"
                    }
                }
            }
        }
        val validated = validateOfflineStreamUrl(candidate)
        if (isHttpsUrl(baseUrl) && !isHttpsUrl(validated)) {
            throw MusicDomainException(MusicError.SecurityViolation("禁止降级重定向"))
        }
        return validated
    }

    private fun normalizeRelativePath(rawPathWithSuffix: String): String {
        val hashIdx = rawPathWithSuffix.indexOf('#')
        val withoutFrag = if (hashIdx >= 0) rawPathWithSuffix.substring(0, hashIdx) else rawPathWithSuffix
        val frag = if (hashIdx >= 0) rawPathWithSuffix.substring(hashIdx) else ""
        val queryIdx = withoutFrag.indexOf('?')
        val pathOnly = if (queryIdx >= 0) withoutFrag.substring(0, queryIdx) else withoutFrag
        val query = if (queryIdx >= 0) withoutFrag.substring(queryIdx) else ""

        val segments = mutableListOf<String>()
        for (seg in pathOnly.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(seg)
            }
        }
        val trailingSlash = pathOnly.endsWith("/") && segments.isNotEmpty()
        val normalizedPath = "/" + segments.joinToString("/") + if (trailingSlash) "/" else ""
        return "$normalizedPath$query$frag"
    }

    private fun isHttpsUrl(url: String): Boolean = url.startsWith("https://", ignoreCase = true)

    private fun isSameOrigin(firstUrl: String, secondUrl: String): Boolean {
        val a = runCatching { Url(firstUrl) }.getOrNull() ?: return false
        val b = runCatching { Url(secondUrl) }.getOrNull() ?: return false
        return a.protocol.name.equals(b.protocol.name, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port
    }

    private suspend fun markFailed(
        item: OfflineDownloadItem,
        reason: String,
        clearProgress: Boolean = false,
    ) {
        if (isCancelledOrPaused(item.id)) return
        val latest = store.findById(item.id) ?: return
        if (latest.state == DownloadState.COMPLETED) return
        commitIfNotCancelled(
            latest.copy(
                state = DownloadState.FAILED,
                downloadedBytes = if (clearProgress) 0L else latest.downloadedBytes,
                totalBytes = if (clearProgress) 0L else latest.totalBytes,
                errorReason = reason,
                updatedAtEpochMs = currentTimeMillis(),
            ),
        )
    }

    private suspend fun commitIfNotCancelled(item: OfflineDownloadItem): Boolean {
        if (isCancelledOrPaused(item.id)) return false
        store.upsert(item)
        return true
    }

    private fun isCancelledOrPaused(id: String): Boolean =
        jobLock.withLock { id in cancelledIds || id in pausedIds }

    private fun finalFileNameFor(relativePath: String): String =
        relativePath.substringAfterLast('/')

    private fun partFileNameFor(relativePath: String): String =
        "${finalFileNameFor(relativePath)}.part"

    private data class ParsedContentRange(val start: Long, val end: Long, val total: Long)

    private fun parseContentRange(header: String): ParsedContentRange? {
        val m = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val end = m.groupValues[2].toLongOrNull() ?: return null
        val total = m.groupValues[3].toLongOrNull() ?: 0L
        return ParsedContentRange(start, end, total)
    }

    private sealed interface StreamingHopResult {
        data class Done(val outcome: DownloadAttemptOutcome) : StreamingHopResult
        data class Redirect(val nextUrl: String) : StreamingHopResult
    }

    private sealed interface DownloadAttemptOutcome {
        data object Completed : DownloadAttemptOutcome
        data object Cancelled : DownloadAttemptOutcome
        data class NonAudioResponse(val reason: String) : DownloadAttemptOutcome
        data class ExpiredUrl(val statusCode: Int) : DownloadAttemptOutcome
        data class NetworkPaused(val reason: String) : DownloadAttemptOutcome
        data class FatalFailed(val reason: String) : DownloadAttemptOutcome
    }

    companion object {
        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
        private val SCHEME_PREFIX_REGEX = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val MANAGED_STREAM_HEADERS = setOf(
            "range",
            "if-range",
            "host",
            "connection",
            "content-length",
            "transfer-encoding",
            "accept-encoding",
            "proxy-authorization",
        )
        private val SAFE_CROSS_ORIGIN_HTTPS_HEADERS = setOf("referer", "user-agent")

        fun itemIdFor(trackKey: AudioTrackKey): String =
            "music:${Sha256.hex(trackKey.serialized)}"
    }
}
