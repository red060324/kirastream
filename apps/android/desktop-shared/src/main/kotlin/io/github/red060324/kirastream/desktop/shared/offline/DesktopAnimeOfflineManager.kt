package io.github.red060324.kirastream.desktop.shared.offline

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.desktop.shared.proxy.DefaultUpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.proxy.SsrfBlockedException
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed interface AnimeOfflineEnqueueResult {
    data class Enqueued(val itemId: String) : AnimeOfflineEnqueueResult
    data class AlreadyExists(val itemId: String) : AnimeOfflineEnqueueResult
    data class RejectedUnsupported(val reason: String) : AnimeOfflineEnqueueResult
}

sealed interface LocalOfflineAnimeFileResult {
    data class Ready(val filePath: Path, val item: OfflineDownloadItem) : LocalOfflineAnimeFileResult
    data class MissingOrCorrupted(val item: OfflineDownloadItem, val reason: String) : LocalOfflineAnimeFileResult
}

/**
 * Direct single-file desktop anime offline manager (`domainId = AnimeDomainId`).
 *
 * Phase 1 boundaries & guarantees:
 * - Strictly supports direct single-file HTTP(S) downloads only (e.g. MP4/MKV/WEBM).
 * - Explicitly rejects HLS (`.m3u8`) and unresolved `useWebview=true` community pages with
 *   clear non-destructive hints, NEVER invoking or contending with foreground WebView sniffers.
 * - Symmetric durability with `MusicOfflineManager`:
 *   domain-scoped startup reconciliation (never touches music rows), `Semaphore(2)` concurrency,
 *   anti-SSRF [UpstreamAddressValidator], custom header injection, HTTP `206` resume append,
 *   upstream `200` truncate-and-rewrite, premature EOF validation, 3-tier atomic rename for
 *   Windows file locks, and barrier-guarded `remove(id)`.
 */
class DesktopAnimeOfflineManager(
    private val paths: DesktopStoragePaths,
    private val store: OfflineDownloadStore,
    private val scope: CoroutineScope,
    addressValidator: UpstreamAddressValidator? = null,
    httpClientOverride: OkHttpClient? = null,
) : OfflineDownloadEngine, AutoCloseable {

    override val domainId = AnimeDomainId

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val validator: UpstreamAddressValidator =
        addressValidator ?: DefaultUpstreamAddressValidator(proxyPortProvider = { -1 })

    private val httpClient: OkHttpClient = httpClientOverride ?: OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(validator)
        .connectTimeout(15_000L, TimeUnit.MILLISECONDS)
        .readTimeout(30_000L, TimeUnit.MILLISECONDS)
        .build()

    private val ownsHttpClient: Boolean = httpClientOverride == null

    val episodesDir: Path = paths.offlineDir(AnimeDomainId).resolve("episodes")

    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val reconcileMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var reconciled = false

    /**
     * Domain-scoped startup reconciliation: converges ONLY `AnimeDomainId` transient rows
     * (`DOWNLOADING`/`RESOLVING`/`QUEUED` -> `PAUSED`) and sweeps orphan `.part` files in
     * `offline/anime/episodes/`. Never touches `MusicDomainId` rows or files.
     */
    suspend fun reconcileOnStartup() {
        reconcileMutex.withLock {
            if (reconciled) return
            withContext(Dispatchers.IO) {
                Files.createDirectories(episodesDir)
                val animeItems = store.observeAll(AnimeDomainId).first()
                val activePartNames = mutableSetOf<String>()
                for (item in animeItems) {
                    val payload = decodePayload(item.localRef)
                    val targetFileName = payload?.manifestPath?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    if (item.state in setOf(DownloadState.DOWNLOADING, DownloadState.RESOLVING, DownloadState.QUEUED)) {
                        val partFile = targetFileName?.let { episodesDir.resolve("$it.part") }
                        val actualBytes = partFile?.takeIf { Files.isRegularFile(it) }?.let { Files.size(it) } ?: 0L
                        store.upsert(
                            item.copy(
                                state = DownloadState.PAUSED,
                                downloadedBytes = actualBytes,
                                errorReason = null,
                                updatedAtEpochMs = currentTimeMillis(),
                            ),
                        )
                        if (targetFileName != null) activePartNames += "$targetFileName.part"
                    } else if (item.state == DownloadState.PAUSED && targetFileName != null) {
                        activePartNames += "$targetFileName.part"
                    }
                }
                Files.list(episodesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".part") }
                        .forEach { partPath ->
                            if (partPath.fileName.toString() !in activePartNames) {
                                runCatching { Files.deleteIfExists(partPath) }
                            }
                        }
                }
            }
            reconciled = true
        }
    }

    suspend fun enqueueDirectEpisode(
        bgmId: Long,
        groupTitle: String,
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        coverUrl: String = "",
        ruleName: String = "",
        requiresWebviewSniffing: Boolean = false,
        isHls: Boolean = false,
    ): AnimeOfflineEnqueueResult {
        reconcileOnStartup()
        if (requiresWebviewSniffing) {
            return AnimeOfflineEnqueueResult.RejectedUnsupported(
                "首期桌面端番剧离线仅支持直连单文件，暂不对需经网页嗅探的社区站页面执行后台离线（前台在线观看不受影响）",
            )
        }
        val cleanUrl = streamUrl.trim()
        val lower = cleanUrl.lowercase()
        if (isHls || lower.contains(".m3u8")) {
            return AnimeOfflineEnqueueResult.RejectedUnsupported(
                "首期桌面端番剧离线仅支持直连单文件，暂不支持 HLS (.m3u8) 分片离线（在线播放 .m3u8 完整支持）",
            )
        }
        val parsed = cleanUrl.toHttpUrlOrNull()
            ?: return AnimeOfflineEnqueueResult.RejectedUnsupported("请输入合法的 http:// 或 https:// 单文件视频直链")
        try {
            validator.validateUrl(parsed, -1)
        } catch (e: SsrfBlockedException) {
            return AnimeOfflineEnqueueResult.RejectedUnsupported("直链地址受安全策略限制：${e.message}")
        }

        val itemId = "anime:${bgmId}:${episodeId}"
        val existing = store.findById(itemId)
        if (existing != null && existing.state != DownloadState.FAILED) {
            return AnimeOfflineEnqueueResult.AlreadyExists(itemId)
        }

        val ext = inferDirectVideoExtension(parsed.encodedPath)
        val safeName = "ep_${bgmId}_${episodeId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.$ext"
        val relativeRef = "episodes/$safeName"
        val payload = AnimeOfflinePayload(
            bgmId = bgmId,
            episodeId = episodeId,
            episodeIndex = episodeIndex,
            episodeTitle = episodeTitle,
            ruleName = ruleName,
            requestUri = cleanUrl,
            customCacheKey = itemId,
            isHls = false,
            mimeType = mimeForVideoExt(ext),
            manifestPath = relativeRef,
            headers = headers,
        )
        val item = OfflineDownloadItem(
            id = itemId,
            domainId = AnimeDomainId,
            groupId = bgmId.toString(),
            groupTitle = groupTitle,
            itemKey = episodeId,
            title = episodeTitle,
            subtitle = "第 $episodeIndex 集",
            coverUrl = coverUrl,
            state = DownloadState.QUEUED,
            downloadedBytes = 0L,
            totalBytes = 0L,
            localRef = json.encodeToString(payload),
            errorReason = null,
            updatedAtEpochMs = currentTimeMillis(),
        )
        store.upsert(item)
        launchDownload(itemId)
        return AnimeOfflineEnqueueResult.Enqueued(itemId)
    }

    /**
     * Resolves a completed offline anime file on disk. If the file was externally deleted or
     * truncated/corrupted, returns [LocalOfflineAnimeFileResult.MissingOrCorrupted] for dedicated
     * offline recovery UI (never silently falling back to online streaming).
     */
    suspend fun resolveCompletedLocalFile(itemId: String): LocalOfflineAnimeFileResult? {
        val item = store.findById(itemId) ?: return null
        if (item.domainId != AnimeDomainId || item.state != DownloadState.COMPLETED) return null
        val payload = decodePayload(item.localRef)
            ?: return LocalOfflineAnimeFileResult.MissingOrCorrupted(item, "离线元数据损坏，请删除记录后重新下载")
        val filePath = resolveLocalPath(payload.manifestPath)
            ?: return LocalOfflineAnimeFileResult.MissingOrCorrupted(item, "离线文件路径无效，请删除记录后重新下载")
        val exists = withContext(Dispatchers.IO) { Files.isRegularFile(filePath) }
        if (!exists) {
            return LocalOfflineAnimeFileResult.MissingOrCorrupted(item, "本地离线视频文件已丢失或被外部删除，请删除记录或重新下载")
        }
        val size = withContext(Dispatchers.IO) { Files.size(filePath) }
        if (size <= 0L || (item.totalBytes > 0L && size != item.totalBytes)) {
            return LocalOfflineAnimeFileResult.MissingOrCorrupted(
                item,
                "本地离线视频文件大小异常（实际 $size 字节，预期 ${item.totalBytes} 字节），请删除记录或重新下载",
            )
        }
        return LocalOfflineAnimeFileResult.Ready(filePath, item)
    }

    override suspend fun enqueue(item: OfflineDownloadItem): Boolean {
        if (item.domainId != AnimeDomainId) return false
        reconcileOnStartup()
        val payload = decodePayload(item.localRef) ?: return false
        if (payload.isHls || payload.requestUri.lowercase().contains(".m3u8")) return false
        val parsed = payload.requestUri.trim().toHttpUrlOrNull() ?: return false
        runCatching { validator.validateUrl(parsed, -1) }.onFailure { return false }
        val existing = store.findById(item.id)
        if (existing != null && existing.state != DownloadState.FAILED) return false
        store.upsert(item.copy(state = DownloadState.QUEUED, errorReason = null, updatedAtEpochMs = currentTimeMillis()))
        launchDownload(item.id)
        return true
    }

    override suspend fun pause(id: String) {
        activeJobs.remove(id)?.cancel()
        val item = store.findById(id) ?: return
        if (item.domainId != AnimeDomainId) return
        if (item.state in setOf(DownloadState.QUEUED, DownloadState.RESOLVING, DownloadState.DOWNLOADING)) {
            store.upsert(item.copy(state = DownloadState.PAUSED, updatedAtEpochMs = currentTimeMillis()))
        }
    }

    override suspend fun resume(id: String) {
        reconcileOnStartup()
        val item = store.findById(id) ?: return
        if (item.domainId != AnimeDomainId) return
        if (item.state in setOf(DownloadState.PAUSED, DownloadState.FAILED)) {
            store.upsert(item.copy(state = DownloadState.QUEUED, errorReason = null, updatedAtEpochMs = currentTimeMillis()))
            launchDownload(id)
        }
    }

    override suspend fun retry(id: String) {
        resume(id)
    }

    override suspend fun remove(id: String) {
        val job = activeJobs.remove(id)
        job?.cancel()
        job?.join()
        val item = store.findById(id)
        if (item != null && item.domainId == AnimeDomainId) {
            val payload = decodePayload(item.localRef)
            if (payload != null) {
                withContext(Dispatchers.IO) {
                    resolveLocalPath(payload.manifestPath)?.let { finalFile ->
                        runCatching { Files.deleteIfExists(finalFile) }
                        runCatching { Files.deleteIfExists(finalFile.resolveSibling("${finalFile.fileName}.part")) }
                    }
                }
            }
            store.deleteById(id)
        }
    }

    override fun close() {
        for ((_, job) in activeJobs) {
            job.cancel()
        }
        activeJobs.clear()
        if (ownsHttpClient) {
            runCatching { httpClient.dispatcher.executorService.shutdown() }
            runCatching { httpClient.connectionPool.evictAll() }
        }
    }

    private fun launchDownload(itemId: String) {
        activeJobs.remove(itemId)?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            try {
                downloadSemaphore.withPermit {
                    executeDownload(itemId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val cur = store.findById(itemId)
                if (cur != null && cur.state != DownloadState.PAUSED) {
                    store.upsert(
                        cur.copy(
                            state = DownloadState.FAILED,
                            errorReason = t.message?.take(200) ?: "离线下载失败",
                            updatedAtEpochMs = currentTimeMillis(),
                        ),
                    )
                }
            } finally {
                activeJobs.remove(itemId)
            }
        }
        activeJobs[itemId] = job
    }

    private suspend fun executeDownload(itemId: String) {
        val item = store.findById(itemId) ?: return
        val payload = decodePayload(item.localRef) ?: error("离线任务元数据无效")
        val finalFile = resolveLocalPath(payload.manifestPath) ?: error("离线路径无效")
        Files.createDirectories(finalFile.parent)
        val partFile = finalFile.resolveSibling("${finalFile.fileName}.part")

        val existingBytes = if (Files.isRegularFile(partFile)) Files.size(partFile) else 0L
        store.upsert(
            item.copy(
                state = DownloadState.DOWNLOADING,
                downloadedBytes = existingBytes,
                errorReason = null,
                updatedAtEpochMs = currentTimeMillis(),
            ),
        )

        var currentUrl = payload.requestUri.toHttpUrlOrNull() ?: error("无效下载地址")
        var currentHeaders = payload.headers
        var response: okhttp3.Response? = null

        for (hop in 0..MAX_REDIRECTS) {
            validator.validateUrl(currentUrl, -1)
            val reqBuilder = Request.Builder().url(currentUrl).get()
            for ((k, v) in currentHeaders) {
                if (k.equals("Host", ignoreCase = true) || k.equals("Range", ignoreCase = true)) continue
                reqBuilder.header(k, v)
            }
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val resp = httpClient.newCall(reqBuilder.build()).execute()
            if (resp.code in setOf(301, 302, 303, 307, 308)) {
                val loc = resp.header("Location")
                resp.close()
                if (loc.isNullOrBlank()) throw IOException("重定向缺少 Location")
                val next = currentUrl.resolve(loc) ?: throw SsrfBlockedException("非法重定向地址")
                validator.validateUrl(next, -1)
                if (UpstreamAddressValidator.isCrossOrigin(currentUrl, next)) {
                    currentHeaders = UpstreamAddressValidator.stripSensitiveHeaders(currentHeaders)
                }
                currentUrl = next
                continue
            }
            response = resp
            break
        }

        val resp = response ?: throw IOException("重定向次数过多")
        resp.use { r ->
            if (r.code != 200 && r.code != 206) {
                throw IOException("服务器返回异常状态码 HTTP ${r.code}")
            }
            val appendMode = r.code == 206 && existingBytes > 0L
            val contentLength = r.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0L }
            val expectedTotal = when {
                appendMode -> parseContentRangeTotal(r.header("Content-Range"))
                    ?: contentLength?.let { existingBytes + it }
                    ?: 0L
                else -> contentLength ?: 0L
            }
            val expectedChunkBytes = contentLength

            val bodyStream = r.body?.byteStream() ?: throw IOException("响应正文为空")
            var writtenThisRequest = 0L
            var totalWritten = if (appendMode) existingBytes else 0L
            var lastProgressTs = currentTimeMillis()

            FileOutputStream(partFile.toFile(), appendMode).use { fos ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val read = bodyStream.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    fos.write(buf, 0, read)
                    writtenThisRequest += read
                    totalWritten += read
                    val now = currentTimeMillis()
                    if (now - lastProgressTs >= 250L) {
                        lastProgressTs = now
                        store.upsert(
                            item.copy(
                                state = DownloadState.DOWNLOADING,
                                downloadedBytes = totalWritten,
                                totalBytes = expectedTotal.coerceAtLeast(totalWritten),
                                updatedAtEpochMs = now,
                            ),
                        )
                    }
                }
                fos.flush()
            }

            // Premature EOF guard: never mark COMPLETED if upstream closed early!
            if (expectedChunkBytes != null && writtenThisRequest != expectedChunkBytes) {
                throw IOException("下载提前中断（收到 $writtenThisRequest 字节，预期 $expectedChunkBytes 字节）")
            }
            if (expectedTotal > 0L && totalWritten != expectedTotal) {
                throw IOException("文件字节不完整（累计 $totalWritten 字节，预期 $expectedTotal 字节）")
            }
            if (totalWritten <= 0L) {
                throw IOException("下载内容为空")
            }

            moveWithWindowsFallback(partFile, finalFile)
            store.upsert(
                item.copy(
                    state = DownloadState.COMPLETED,
                    downloadedBytes = totalWritten,
                    totalBytes = totalWritten,
                    errorReason = null,
                    updatedAtEpochMs = currentTimeMillis(),
                ),
            )
        }
    }

    private fun moveWithWindowsFallback(src: Path, dst: Path) {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Throwable) {
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Throwable) {
                Files.deleteIfExists(dst)
                Files.move(src, dst)
            }
        }
    }

    private fun resolveLocalPath(ref: String): Path? {
        if (ref.isBlank()) return null
        val animeRoot = paths.offlineDir(AnimeDomainId).toAbsolutePath().normalize()
        val raw = runCatching { Paths.get(ref) }.getOrNull() ?: return null
        val resolved = (if (raw.isAbsolute) raw else animeRoot.resolve(raw)).toAbsolutePath().normalize()
        if (!resolved.startsWith(animeRoot)) return null
        return resolved
    }

    private fun decodePayload(raw: String): AnimeOfflinePayload? =
        runCatching { json.decodeFromString<AnimeOfflinePayload>(raw) }.getOrNull()

    private fun parseContentRangeTotal(header: String?): Long? {
        val slash = header?.lastIndexOf('/') ?: return null
        if (slash < 0 || slash >= header.lastIndex) return null
        return header.substring(slash + 1).trim().toLongOrNull()
    }

    companion object {
        private const val MAX_CONCURRENT_DOWNLOADS = 2
        private const val MAX_REDIRECTS = 5

        val Factory: (DesktopStoragePaths, OfflineDownloadStore, UpstreamAddressValidator?, CoroutineScope) -> DesktopAnimeOfflineManager =
            { paths, store, validator, scope ->
                DesktopAnimeOfflineManager(
                    paths = paths,
                    store = store,
                    scope = scope,
                    addressValidator = validator,
                )
            }

        private fun inferDirectVideoExtension(encodedPath: String): String {
            val clean = encodedPath.substringAfterLast('/').substringBefore('?').lowercase()
            return when {
                clean.endsWith(".mkv") -> "mkv"
                clean.endsWith(".webm") -> "webm"
                else -> "mp4"
            }
        }

        private fun mimeForVideoExt(ext: String): String = when (ext) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> "video/mp4"
        }
    }
}
