package io.github.red060324.kirastream.data.offline

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.policy.DownloadStatePolicy
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
interface Media3DownloadGateway {
    fun addDownload(request: DownloadRequest)
    fun pauseDownload(id: String)
    fun resumeDownload(id: String)
    fun pauseAll()
    fun removeDownload(id: String)
}

@OptIn(UnstableApi::class)
class RealMedia3DownloadGateway(
    private val downloadManagerProvider: () -> DownloadManager,
) : Media3DownloadGateway {
    constructor(downloadManager: DownloadManager) : this({ downloadManager })

    private val downloadManager: DownloadManager
        get() = downloadManagerProvider()

    override fun addDownload(request: DownloadRequest) {
        downloadManager.addDownload(request)
    }

    override fun pauseDownload(id: String) {
        downloadManager.setStopReason(id, STOP_REASON_USER_PAUSED)
    }

    override fun resumeDownload(id: String) {
        downloadManager.setStopReason(id, Download.STOP_REASON_NONE)
    }

    override fun pauseAll() {
        downloadManager.pauseDownloads()
    }

    override fun removeDownload(id: String) {
        downloadManager.removeDownload(id)
    }

    companion object {
        const val STOP_REASON_USER_PAUSED = 1
    }
}

data class AnimeEpisodeDownloadRequest(
    val bgmId: Long,
    val animeTitle: String,
    val coverUrl: String,
    val episodeId: String,
    val episodeIndex: Int,
    val episodeTitle: String,
    val episodePageUrl: String,
    val rule: KazumiRule,
    val detailUrl: String,
)

/**
 * Orchestrates anime batch offline downloads:
 * - Idempotent dedup for already queued/resolving/downloading/completed episodes.
 * - Serial background sniffing via [SniffPriorityCoordinator] (preempted by foreground playback).
 * - Mandatory copy of local `file:///` rewritten playlists into persistent `filesDir/offline/anime/manifests/`.
 * - Safe async deletion: Media3-enqueued tasks wait for [onDownloadRemoved] before wiping manifest & Room;
 *   in-progress `QUEUED`/`RESOLVING` tasks cancel sniffing with a cancellation barrier to prevent zombie writes.
 */
@OptIn(UnstableApi::class)
class AnimeOfflineManager(
    val store: OfflineDownloadStore,
    private val manifestsDir: File,
    private val sniffCoordinator: SniffPriorityCoordinator,
    private val sniffResolver: suspend (AnimeEpisodeDownloadRequest) -> CandidateResult,
    private val gateway: Media3DownloadGateway,
    private val onStartService: () -> DownloadServiceStartStatus = { DownloadServiceStartStatus.Started },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : OfflineDownloadEngine {

    override val domainId: DomainId = AnimeDomainId

    private val queueMutex = Mutex()
    private val pendingRequests = ConcurrentHashMap<String, AnimeEpisodeDownloadRequest>()
    private val activeResolveJobs = ConcurrentHashMap<String, Job>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingMedia3Removals = ConcurrentHashMap.newKeySet<String>()

    private val _serviceNotice = MutableStateFlow<String?>(null)
    val serviceNotice: StateFlow<String?> = _serviceNotice.asStateFlow()

    private var workerJob: Job? = null

    fun observeAllAnimeDownloads(): Flow<List<OfflineDownloadItem>> = store.observeAll(AnimeDomainId)

    fun observeAnimeDownloads(bgmId: Long): Flow<List<OfflineDownloadItem>> =
        store.observeByGroup(AnimeDomainId, bgmId.toString())

    suspend fun findCompletedEpisode(bgmId: Long, episodeId: String): OfflineDownloadItem? {
        val item = store.findByItemKey(AnimeDomainId, bgmId.toString(), episodeId) ?: return null
        return item.takeIf { it.state == DownloadState.COMPLETED }
    }

    suspend fun enqueueEpisodes(requests: List<AnimeEpisodeDownloadRequest>): Int {
        var added = 0
        for (req in requests) {
            val id = buildDownloadId(req.bgmId, req.episodeId)
            val existing = store.findById(id)
            if (existing != null && DownloadStatePolicy.isActiveOrFinishedForDedup(existing.state)) {
                continue
            }
            cancelledIds.remove(id)
            pendingMedia3Removals.remove(id)
            pendingRequests[id] = req

            val initialPayload = AnimeOfflinePayload(
                bgmId = req.bgmId,
                episodeId = req.episodeId,
                episodeIndex = req.episodeIndex,
                episodeTitle = req.episodeTitle,
                ruleName = req.rule.name,
                detailUrl = req.detailUrl,
                episodePageUrl = req.episodePageUrl,
                requestUri = "",
                customCacheKey = id,
                isHls = false,
            )
            val item = OfflineDownloadItem(
                id = id,
                domainId = AnimeDomainId,
                groupId = req.bgmId.toString(),
                groupTitle = req.animeTitle,
                itemKey = req.episodeId,
                title = req.episodeTitle,
                subtitle = req.rule.name,
                coverUrl = req.coverUrl,
                state = DownloadState.QUEUED,
                downloadedBytes = 0L,
                totalBytes = 0L,
                localRef = KtorApiJson.encodeToString(initialPayload),
                errorReason = null,
                updatedAtEpochMs = currentTimeMillis(),
            )
            store.upsert(item)
            added++
        }
        if (added > 0) {
            handleServiceStartStatus(onStartService())
            ensureWorkerRunning()
        }
        return added
    }

    override suspend fun enqueue(item: OfflineDownloadItem): Boolean {
        val existing = store.findById(item.id)
        if (existing != null && DownloadStatePolicy.isActiveOrFinishedForDedup(existing.state)) {
            return false
        }
        cancelledIds.remove(item.id)
        pendingMedia3Removals.remove(item.id)
        store.upsert(item.copy(updatedAtEpochMs = currentTimeMillis()))
        val payload = runCatching {
            KtorApiJson.decodeFromString<AnimeOfflinePayload>(item.localRef)
        }.getOrNull()
        if (payload != null && payload.requestUri.isNotBlank()) {
            submitToMedia3(item.id, payload)
        }
        return true
    }

    override suspend fun pause(id: String) {
        val existing = store.findById(id) ?: return
        activeResolveJobs.remove(id)?.cancel()
        if (existing.state == DownloadState.DOWNLOADING) {
            gateway.pauseDownload(id)
        }
        if (DownloadStatePolicy.canTransition(existing.state, DownloadState.PAUSED)) {
            store.upsert(
                existing.copy(
                    state = DownloadState.PAUSED,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
        }
    }

    override suspend fun resume(id: String) {
        val existing = store.findById(id) ?: return
        if (existing.state != DownloadState.PAUSED) return
        val payload = decodePayload(existing.localRef)
        if (payload != null && payload.requestUri.isNotBlank()) {
            gateway.resumeDownload(id)
            handleServiceStartStatus(onStartService())
            store.upsert(
                existing.copy(
                    state = DownloadState.DOWNLOADING,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
        } else if (pendingRequests.containsKey(id)) {
            store.upsert(
                existing.copy(
                    state = DownloadState.QUEUED,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
            ensureWorkerRunning()
        }
    }

    override suspend fun retry(id: String) {
        val existing = store.findById(id) ?: return
        if (existing.state != DownloadState.FAILED) return
        cancelledIds.remove(id)
        val payload = decodePayload(existing.localRef)
        if (payload != null && payload.requestUri.isNotBlank() && !pendingRequests.containsKey(id)) {
            store.upsert(
                existing.copy(
                    state = DownloadState.QUEUED,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
            submitToMedia3(id, payload)
        } else if (pendingRequests.containsKey(id)) {
            store.upsert(
                existing.copy(
                    state = DownloadState.QUEUED,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
            handleServiceStartStatus(onStartService())
            ensureWorkerRunning()
        }
    }

    override suspend fun remove(id: String) {
        cancelledIds.add(id)
        pendingRequests.remove(id)
        activeResolveJobs.remove(id)?.cancel()

        val existing = store.findById(id)
        val isEnqueuedInMedia3 = existing != null && existing.state in setOf(
            DownloadState.DOWNLOADING,
            DownloadState.PAUSED,
            DownloadState.COMPLETED,
        ) && decodePayload(existing.localRef)?.requestUri?.isNotBlank() == true

        if (isEnqueuedInMedia3) {
            pendingMedia3Removals.add(id)
            gateway.removeDownload(id)
        } else {
            finalizeLocalCleanup(id, existing)
        }
    }

    fun onDownloadChanged(download: Download) {
        val id = download.request.id
        if (id in cancelledIds || id in pendingMedia3Removals) return
        scope.launch {
            if (id in cancelledIds || id in pendingMedia3Removals) return@launch
            val existing = store.findById(id) ?: return@launch
            val mappedState = when (download.state) {
                Download.STATE_QUEUED -> DownloadState.QUEUED
                Download.STATE_DOWNLOADING -> DownloadState.DOWNLOADING
                Download.STATE_STOPPED -> DownloadState.PAUSED
                Download.STATE_COMPLETED -> DownloadState.COMPLETED
                Download.STATE_FAILED -> DownloadState.FAILED
                Download.STATE_REMOVING -> return@launch
                else -> existing.state
            }
            val total = download.contentLength.takeIf { it > 0L }
                ?: if (mappedState == DownloadState.COMPLETED) download.bytesDownloaded else existing.totalBytes
            val err = if (mappedState == DownloadState.FAILED) {
                "媒体分片下载失败 (code=${download.failureReason})"
            } else {
                null
            }
            store.upsert(
                existing.copy(
                    state = mappedState,
                    downloadedBytes = download.bytesDownloaded.coerceAtLeast(0L),
                    totalBytes = total.coerceAtLeast(0L),
                    errorReason = err,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
        }
    }

    fun onDownloadRemoved(downloadId: String) {
        scope.launch {
            val existing = store.findById(downloadId)
            pendingMedia3Removals.remove(downloadId)
            finalizeLocalCleanup(downloadId, existing)
        }
    }

    fun onForegroundDataSyncTimeout() {
        gateway.pauseAll()
        _serviceNotice.value = "Android 15 后台下载达到系统单次限时，已优雅暂停并保留断点，请回前台一键续传"
        scope.launch {
            activeResolveJobs.values.forEach { it.cancel() }
            activeResolveJobs.clear()
            store.observeAll(AnimeDomainId).collect { items ->
                items.filter { it.state in setOf(DownloadState.QUEUED, DownloadState.RESOLVING, DownloadState.DOWNLOADING) }
                    .forEach { item ->
                        if (DownloadStatePolicy.canTransition(item.state, DownloadState.PAUSED)) {
                            store.upsert(
                                item.copy(
                                    state = DownloadState.PAUSED,
                                    errorReason = "后台下载达到系统限时，已暂停保留进度",
                                    updatedAtEpochMs = currentTimeMillis(),
                                ),
                            )
                        }
                    }
                throw CancellationException("single-shot pause sweep complete")
            }
        }
    }

    fun dismissServiceNotice() {
        _serviceNotice.value = null
    }

    suspend fun processNextPendingForTest(): Boolean {
        val entry = pendingRequests.entries.firstOrNull() ?: return false
        return resolveAndSubmitSingle(entry.key, entry.value)
    }

    private fun ensureWorkerRunning() {
        scope.launch {
            queueMutex.withLock {
                if (workerJob?.isActive == true) return@withLock
                workerJob = scope.launch {
                    while (true) {
                        val next = pendingRequests.entries.firstOrNull() ?: break
                        if (sniffCoordinator.isForegroundActive()) {
                            delay(50L)
                            continue
                        }
                        resolveAndSubmitSingle(next.key, next.value)
                    }
                }
            }
        }
    }

    private suspend fun resolveAndSubmitSingle(
        id: String,
        req: AnimeEpisodeDownloadRequest,
    ): Boolean {
        if (id in cancelledIds) {
            pendingRequests.remove(id)
            return false
        }
        val current = store.findById(id)
        if (current == null || current.state != DownloadState.QUEUED) {
            pendingRequests.remove(id)
            return false
        }

        store.upsert(current.copy(state = DownloadState.RESOLVING, errorReason = null, updatedAtEpochMs = currentTimeMillis()))

        val job = scope.launch {
            try {
                val result = sniffCoordinator.runBackground {
                    sniffResolver(req)
                }
                if (id in cancelledIds) return@launch
                when (result) {
                    is CandidateResult.Found -> {
                        val media = result.media
                        val (persistedUri, persistedManifestPath) = persistLocalManifestIfNeeded(
                            rawUri = media.streamUrl,
                            downloadId = id,
                            manifestsDir = manifestsDir,
                        )
                        if (id in cancelledIds) {
                            if (persistedManifestPath.isNotBlank()) {
                                runCatching { File(persistedManifestPath).delete() }
                            }
                            return@launch
                        }
                        val headers = buildMap<String, String> {
                            if (media.referer.isNotBlank()) put("Referer", media.referer)
                            if (media.userAgent.isNotBlank()) put("User-Agent", media.userAgent)
                            val cookie = media.cookie
                            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                        }
                        val isHls = media.isHls ||
                            persistedUri.contains(".m3u8", ignoreCase = true) ||
                            persistedUri.startsWith("file:", ignoreCase = true)
                        val payload = AnimeOfflinePayload(
                            bgmId = req.bgmId,
                            episodeId = req.episodeId,
                            episodeIndex = req.episodeIndex,
                            episodeTitle = req.episodeTitle,
                            ruleName = req.rule.name,
                            detailUrl = req.detailUrl,
                            episodePageUrl = req.episodePageUrl,
                            requestUri = persistedUri,
                            customCacheKey = id,
                            isHls = isHls,
                            mimeType = if (isHls) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP4,
                            manifestPath = persistedManifestPath,
                            headers = headers,
                        )
                        pendingRequests.remove(id)
                        store.upsert(
                            current.copy(
                                state = DownloadState.DOWNLOADING,
                                localRef = KtorApiJson.encodeToString(payload),
                                errorReason = null,
                                updatedAtEpochMs = currentTimeMillis(),
                            ),
                        )
                        submitToMedia3(id, payload)
                    }
                    else -> {
                        pendingRequests.remove(id)
                        store.upsert(
                            current.copy(
                                state = DownloadState.FAILED,
                                errorReason = sanitizeErrorReason(result.message),
                                updatedAtEpochMs = currentTimeMillis(),
                            ),
                        )
                    }
                }
            } catch (_: ForegroundPreemptedException) {
                if (id !in cancelledIds) {
                    val latest = store.findById(id)
                    if (latest != null && DownloadStatePolicy.canTransition(latest.state, DownloadState.QUEUED)) {
                        store.upsert(
                            latest.copy(
                                state = DownloadState.QUEUED,
                                errorReason = null,
                                updatedAtEpochMs = currentTimeMillis(),
                            ),
                        )
                    }
                }
            } catch (_: CancellationException) {
                // Respect user cancellation/delete barrier: never resurrect deleted items.
            } catch (e: Exception) {
                if (id !in cancelledIds) {
                    pendingRequests.remove(id)
                    store.upsert(
                        current.copy(
                            state = DownloadState.FAILED,
                            errorReason = sanitizeErrorReason(e.message ?: "离线解析失败"),
                            updatedAtEpochMs = currentTimeMillis(),
                        ),
                    )
                }
            } finally {
                activeResolveJobs.remove(id)
            }
        }
        activeResolveJobs[id] = job
        job.join()
        return true
    }

    private fun submitToMedia3(id: String, payload: AnimeOfflinePayload) {
        if (id in cancelledIds) return
        val dataBytes = KtorApiJson.encodeToString(payload).encodeToByteArray()
        val builder = DownloadRequest.Builder(id, Uri.parse(payload.requestUri))
            .setData(dataBytes)
        // Media3 forbids customCacheKey for adaptive (HLS) DownloadRequests (throws IllegalArgumentException).
        if (!payload.isHls && payload.customCacheKey.isNotBlank()) {
            builder.setCustomCacheKey(payload.customCacheKey)
        }
        if (payload.mimeType.isNotBlank()) {
            builder.setMimeType(payload.mimeType)
        }
        gateway.addDownload(builder.build())
    }

    private suspend fun finalizeLocalCleanup(id: String, existing: OfflineDownloadItem?) {
        val manifestPath = existing?.localRef?.let { decodePayload(it)?.manifestPath }.orEmpty()
        if (manifestPath.isNotBlank()) {
            runCatching { File(manifestPath).delete() }
        }
        runCatching { File(manifestsDir, "${safeFileName(id)}.m3u8").delete() }
        store.deleteById(id)
    }

    private fun handleServiceStartStatus(status: DownloadServiceStartStatus) {
        when (status) {
            DownloadServiceStartStatus.Started -> Unit
            DownloadServiceStartStatus.StartedWithoutNotificationPermission -> {
                _serviceNotice.value = "未开启通知权限，前台队列正常运行；建议开启通知以保持后台稳定下载"
            }
            is DownloadServiceStartStatus.ForegroundRestricted -> {
                _serviceNotice.value = status.reason
            }
        }
    }

    companion object {
        fun buildDownloadId(bgmId: Long, episodeId: String): String =
            "anime:$bgmId:$episodeId"

        fun decodePayload(localRef: String): AnimeOfflinePayload? {
            if (localRef.isBlank()) return null
            return runCatching {
                KtorApiJson.decodeFromString<AnimeOfflinePayload>(localRef)
            }.getOrNull()
        }

        /**
         * Copies any `file:///` rewritten m3u8 manifest out of `cacheDir/kira_sniffed_playlists/`
         * into persistent `filesDir/offline/anime/manifests/` so 6h cache eviction or cache clearing
         * never breaks offline downloads or playback.
         */
        fun persistLocalManifestIfNeeded(
            rawUri: String,
            downloadId: String,
            manifestsDir: File,
        ): Pair<String, String> {
            val trimmed = rawUri.trim()
            if (!trimmed.startsWith("file:", ignoreCase = true)) {
                return trimmed to ""
            }
            val sourcePath = Uri.parse(trimmed).path ?: trimmed.removePrefix("file://")
            val sourceFile = File(sourcePath)
            require(sourceFile.isFile) { "Local rewritten manifest not found" }
            manifestsDir.mkdirs()
            val targetFile = File(manifestsDir, "${safeFileName(downloadId)}.m3u8")
            sourceFile.copyTo(targetFile, overwrite = true)
            val persistedUri = UrlUtils.pathToFileUri(targetFile.toOkioPath())
            return persistedUri to targetFile.absolutePath
        }

        private fun safeFileName(id: String): String =
            id.replace(Regex("[^a-zA-Z0-9._-]"), "_")

        private fun sanitizeErrorReason(raw: String): String =
            raw.replace(Regex("https?://\\S+"), "[url]").take(160).ifBlank { "下载失败" }
    }
}
