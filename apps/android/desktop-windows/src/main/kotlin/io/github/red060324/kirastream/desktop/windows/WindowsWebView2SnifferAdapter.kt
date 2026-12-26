package io.github.red060324.kirastream.desktop.windows

import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.M3u8LocalRewriter
import io.github.red060324.kirastream.data.rule.SniffedMediaStream
import io.github.red060324.kirastream.desktop.shared.port.DesktopSnifferResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopTransientCacheCleanupResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopWebViewSnifferPort
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Path.Companion.toOkioPath
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstraction over a running out-of-process `kira-webview2-sniffer.exe` instance so both real
 * Windows CI and cross-platform JVM unit tests can deterministically exercise protocol, preemption,
 * pipe anti-deadlock, directory cleanup, and RuntimeMissing/crash degradation.
 */
interface ManagedWebView2Process {
    val stdin: OutputStream
    val stdout: InputStream
    val stderr: InputStream?
    fun isAlive(): Boolean
    fun waitForExit(timeoutMs: Long): Boolean
    fun exitCode(): Int
    fun destroyTreeForcibly()
}

interface WebView2ProcessRunner {
    fun start(executablePath: Path, args: List<String>): ManagedWebView2Process
}

class DefaultWebView2ProcessRunner : WebView2ProcessRunner {
    override fun start(executablePath: Path, args: List<String>): ManagedWebView2Process {
        val canonical = executablePath.toAbsolutePath().normalize()
        val pb = ProcessBuilder(listOf(canonical.toString()) + args)
            // Redirect stderr to DISCARD so msedgewebview2.exe diagnostic bursts NEVER deadlock 4 KB pipes
            .redirectError(ProcessBuilder.Redirect.DISCARD)
        val proc = pb.start()
        return object : ManagedWebView2Process {
            override val stdin: OutputStream get() = proc.outputStream
            override val stdout: InputStream get() = proc.inputStream
            override val stderr: InputStream? get() = null
            override fun isAlive(): Boolean = proc.isAlive
            override fun waitForExit(timeoutMs: Long): Boolean = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            override fun exitCode(): Int = proc.exitValue()
            override fun destroyTreeForcibly() {
                runCatching { proc.outputStream.close() }
                runCatching {
                    proc.toHandle().descendants().forEach { child ->
                        runCatching { child.destroyForcibly() }
                    }
                }
                runCatching { proc.destroyForcibly() }
                runCatching { proc.waitFor(1_000L, TimeUnit.MILLISECONDS) }
                runCatching {
                    proc.toHandle().descendants().forEach { child ->
                        runCatching { child.onExit().get(300L, TimeUnit.MILLISECONDS) }
                    }
                }
            }
        }
    }
}

@Serializable
data class WebView2SniffRequestPayload(
    val sessionId: String,
    val episodePageUrl: String,
    val referer: String = "",
    val userAgent: String = "",
    val userDataDir: String,
    val adBlockerEnabled: Boolean = true,
    val useLegacyParser: Boolean = false,
    val timeoutMs: Long = 15_000L,
)

@Serializable
data class WebView2SniffResponsePayload(
    val sessionId: String = "",
    val status: String = "",
    val version: String = "",
    val streamUrl: String = "",
    val method: String = "GET",
    val m3u8Body: String = "",
    val isHls: Boolean = false,
    val cookieHeader: String = "",
    val cookieTargetUrl: String = "",
    val errorSummary: String = "",
)

/**
 * Windows out-of-process Edge WebView2 stream sniffer implementing [DesktopWebViewSnifferPort].
 *
 * Guarantees (`AC-5`, `REV-28..REV-36`):
 * - Preemptive episode-switch cancellation: cancels active helper BEFORE acquiring [sniffMutex] so
 *   switching episodes NEVER suffers 10–15s head-of-line blocking, and discards late stale sessionIds.
 * - Per-session isolated directory `<cacheRoot>/webview2/sessions/<sessionId>/` cleaned with bounded
 *   retry after child process tree exit + startup stale-dir sweep + `clearIdleTransientCache()`.
 * - Dual-side security validation: `http(s)://` target URLs only, CRLF stripped from headers,
 *   non-`http(s)` / empty `blob:` results ignored, `m3u8Body <= 2 MB` cap, same-origin cookie backfill.
 * - POST/Blob `.m3u8` rewritten via `:core-anime` [M3u8LocalRewriter] into `<cacheRoot>` for proxy
 *   derived-segment rewriting.
 * - NEVER caches `RuntimeMissing`: clicking Retry re-probes live so installing Evergreen Runtime
 *   recovers immediately without restarting the app.
 */
class WindowsWebView2SnifferAdapter(
    private val snifferExecutablePath: Path,
    private val cacheRoot: Path,
    private val cookieStore: DesktopCookieStore? = null,
    private val processRunner: WebView2ProcessRunner = DefaultWebView2ProcessRunner(),
) : DesktopWebViewSnifferPort {

    private data class ActiveHelperSession(
        val sessionId: String,
        val sessionDir: Path,
        val process: AtomicReference<ManagedWebView2Process?> = AtomicReference(null),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    ) {
        fun cancelAndKill() {
            cancelled.set(true)
            val p = process.getAndSet(null)
            if (p != null) {
                runCatching { p.stdin.close() }
                runCatching { p.destroyTreeForcibly() }
            }
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val closed = AtomicBoolean(false)
    private val sniffMutex = Mutex()
    private val activeSession = AtomicReference<ActiveHelperSession?>(null)

    val webView2CacheRoot: Path = cacheRoot.toAbsolutePath().normalize().resolve("webview2")
    val sessionsRoot: Path = webView2CacheRoot.resolve("sessions")

    init {
        sweepStaleSessionDirectories()
    }

    /**
     * Sweeps stale session directories left behind by previous hard crashes, skipping any directory
     * currently owned by an active session.
     */
    fun sweepStaleSessionDirectories(): DesktopTransientCacheCleanupResult {
        val root = sessionsRoot
        if (!Files.isDirectory(root)) return DesktopTransientCacheCleanupResult()
        val activeDir = activeSession.get()?.sessionDir?.toAbsolutePath()?.normalize()
        var freed = 0L
        var remaining = 0L
        var skipped = 0
        runCatching {
            Files.list(root).use { stream ->
                for (child in stream.toList()) {
                    val norm = child.toAbsolutePath().normalize()
                    if (activeDir != null && norm == activeDir) {
                        remaining += directoryBytes(norm)
                        skipped++
                        continue
                    }
                    val before = directoryBytes(norm)
                    if (deleteDirectoryWithBoundedRetry(norm, maxAttempts = 2, delayMs = 50L)) {
                        freed += before
                    } else {
                        val after = directoryBytes(norm)
                        freed += (before - after).coerceAtLeast(0L)
                        remaining += after
                        skipped++
                    }
                }
            }
        }
        return DesktopTransientCacheCleanupResult(
            freedBytes = freed,
            remainingBytes = remaining,
            skippedFiles = skipped,
        )
    }

    /**
     * Live runtime probe via `kira-webview2-sniffer.exe --check-runtime`.
     * NEVER caches missing results so users can install Evergreen Runtime and retry immediately.
     */
    suspend fun checkRuntimeLive(): WebView2SniffResponsePayload = withContext(Dispatchers.IO) {
        try {
            val proc = processRunner.start(snifferExecutablePath, listOf("--check-runtime"))
            val stderrDrainer = startBoundedStderrDrainer(proc.stderr)
            try {
                val line = BufferedReader(InputStreamReader(proc.stdout, Charsets.UTF_8)).readLine().orEmpty().trim()
                proc.waitForExit(5_000L)
                if (line.isBlank()) {
                    WebView2SniffResponsePayload(status = "error", errorSummary = "嗅探助手未返回版本检测结果")
                } else {
                    json.decodeFromString<WebView2SniffResponsePayload>(line)
                }
            } finally {
                proc.destroyTreeForcibly()
                stderrDrainer?.join(300L)
            }
        } catch (t: Throwable) {
            WebView2SniffResponsePayload(
                status = "error",
                errorSummary = "无法启动 Edge WebView2 嗅探助手（${t.javaClass.simpleName}: ${t.message}）",
            )
        }
    }

    override suspend fun sniff(
        pageUrl: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        adBlockerEnabled: Boolean,
        useLegacyParser: Boolean,
    ): DesktopSnifferResult {
        if (closed.get()) {
            return DesktopSnifferResult.HelperFailure("嗅探器已关闭")
        }
        val cleanPageUrl = pageUrl.trim()
        if (!isHttpOrHttps(cleanPageUrl)) {
            return DesktopSnifferResult.Candidate(CandidateResult.PageFailure)
        }

        val sessionId = randomUuid().replace("-", "").take(16)
        val sessionDir = sessionsRoot.resolve("s-$sessionId").toAbsolutePath().normalize()
        val mySession = ActiveHelperSession(sessionId = sessionId, sessionDir = sessionDir)

        // PREEMPTIVE cancellation BEFORE acquiring sniffMutex -> eliminates 10–15s head-of-line blocking!
        val previous = activeSession.getAndSet(mySession)
        previous?.cancelAndKill()

        return sniffMutex.withLock {
            if (mySession.cancelled.get() || activeSession.get() !== mySession || closed.get()) {
                return@withLock DesktopSnifferResult.Candidate(CandidateResult.Missing)
            }
            withContext(Dispatchers.IO) {
                executeSniffSession(
                    session = mySession,
                    pageUrl = cleanPageUrl,
                    headers = headers,
                    timeoutMs = timeoutMs.coerceIn(1_000L, 120_000L),
                    adBlockerEnabled = adBlockerEnabled,
                    useLegacyParser = useLegacyParser,
                )
            }
        }
    }

    override suspend fun clearIdleTransientCache(): DesktopTransientCacheCleanupResult =
        withContext(Dispatchers.IO) {
            sweepStaleSessionDirectories()
        }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val active = activeSession.getAndSet(null)
        active?.cancelAndKill()
        if (active != null) {
            deleteDirectoryWithBoundedRetry(active.sessionDir, maxAttempts = 5, delayMs = 120L)
        }
        sweepStaleSessionDirectories()
    }

    private fun executeSniffSession(
        session: ActiveHelperSession,
        pageUrl: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        adBlockerEnabled: Boolean,
        useLegacyParser: Boolean,
    ): DesktopSnifferResult {
        var stderrDrainer: Thread? = null
        try {
            Files.createDirectories(session.sessionDir)
            val referer = stripCrlf(headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value.orEmpty())
            val userAgent = stripCrlf(headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value.orEmpty())

            val proc = processRunner.start(snifferExecutablePath, listOf("--sniff"))
            session.process.set(proc)
            if (session.cancelled.get() || closed.get()) {
                session.cancelAndKill()
                return DesktopSnifferResult.Candidate(CandidateResult.Missing)
            }

            // Drain stderr asynchronously if the runner exposes a pipe (prevents 4 KB Windows pipe deadlock)
            stderrDrainer = startBoundedStderrDrainer(proc.stderr)

            val payload = WebView2SniffRequestPayload(
                sessionId = session.sessionId,
                episodePageUrl = pageUrl,
                referer = referer,
                userAgent = userAgent,
                userDataDir = session.sessionDir.toString(),
                adBlockerEnabled = adBlockerEnabled,
                useLegacyParser = useLegacyParser,
                timeoutMs = timeoutMs,
            )
            val requestLine = json.encodeToString(payload) + "\n"
            proc.stdin.write(requestLine.toByteArray(Charsets.UTF_8))
            proc.stdin.flush()

            val responseLine = BufferedReader(InputStreamReader(proc.stdout, Charsets.UTF_8)).readLine()

            if (session.cancelled.get() || activeSession.get() !== session || closed.get()) {
                return DesktopSnifferResult.Candidate(CandidateResult.Missing)
            }

            if (responseLine.isNullOrBlank()) {
                val exited = proc.waitForExit(1_000L)
                val code = if (exited) proc.exitCode() else -1
                return DesktopSnifferResult.HelperFailure("Edge WebView2 嗅探助手异常退出（code=$code），请重试")
            }

            val resp = runCatching {
                json.decodeFromString<WebView2SniffResponsePayload>(responseLine.trim())
            }.getOrElse {
                return DesktopSnifferResult.HelperFailure("Edge WebView2 嗅探助手输出格式异常，请重试")
            }

            // Strict sessionId guard: discard any late/mismatched episode response
            if (resp.sessionId.isNotBlank() && resp.sessionId != session.sessionId) {
                return DesktopSnifferResult.Candidate(CandidateResult.Missing)
            }

            return when (resp.status.lowercase()) {
                "runtime_missing" -> DesktopSnifferResult.RuntimeMissing(
                    message = "当前 Windows 系统未安装 Microsoft Edge WebView2 运行时，无法嗅探社区番剧站（直链、本地视频与音乐功能不受影响）。请安装官方 Evergreen 运行时后点击「重试」。",
                    downloadUrl = EVERGREEN_DOWNLOAD_URL,
                )
                "timeout" -> DesktopSnifferResult.Candidate(CandidateResult.TimedOut)
                "found" -> handleFoundResponse(resp, pageUrl, referer, userAgent)
                else -> DesktopSnifferResult.HelperFailure(
                    resp.errorSummary.ifBlank { "Edge WebView2 嗅探失败，请重试" },
                )
            }
        } catch (e: CancellationException) {
            session.cancelAndKill()
            throw e
        } catch (t: Throwable) {
            if (session.cancelled.get() || closed.get()) {
                return DesktopSnifferResult.Candidate(CandidateResult.Missing)
            }
            return DesktopSnifferResult.HelperFailure(
                "Edge WebView2 嗅探助手不可用（${t.javaClass.simpleName}）：请检查安装完整性或重试，直链与本地播放仍可正常使用",
            )
        } finally {
            session.cancelAndKill()
            stderrDrainer?.join(300L)
            activeSession.compareAndSet(session, null)
            deleteDirectoryWithBoundedRetry(session.sessionDir, maxAttempts = 5, delayMs = 150L)
        }
    }

    private fun handleFoundResponse(
        resp: WebView2SniffResponsePayload,
        pageUrl: String,
        referer: String,
        userAgent: String,
    ): DesktopSnifferResult {
        val rawStreamUrl = resp.streamUrl.trim()
        val m3u8Body = resp.m3u8Body
        if (m3u8Body.toByteArray(Charsets.UTF_8).size > MAX_M3U8_BODY_BYTES) {
            return DesktopSnifferResult.HelperFailure("嗅探到的播放列表体积超过 2 MB 安全上限，已拒绝加载")
        }

        val hasValidM3u8Body = m3u8Body.isNotBlank() && m3u8Body.contains("#EXTM3U")
        val isHttpStream = isHttpOrHttps(rawStreamUrl)
        val isBlobM3u8 = rawStreamUrl.startsWith("blob:", ignoreCase = true) && hasValidM3u8Body

        // Strictly reject file://, edge://, javascript:, or empty blob: URIs
        if (!isHttpStream && !isBlobM3u8) {
            return DesktopSnifferResult.Candidate(CandidateResult.Missing)
        }

        val cookieTarget = resp.cookieTargetUrl.trim().takeIf { isHttpOrHttps(it) }
            ?: if (isHttpStream) rawStreamUrl else pageUrl
        val cleanCookie = stripCrlf(resp.cookieHeader).takeIf { it.isNotBlank() }
        if (cleanCookie != null) {
            cookieStore?.saveCookieHeader(cookieTarget, cleanCookie)
        }

        val isPostOrBlobPlaylist = hasValidM3u8Body &&
            (!resp.method.equals("GET", ignoreCase = true) || rawStreamUrl.startsWith("blob:", ignoreCase = true))

        val finalStreamUrl = if (isPostOrBlobPlaylist) {
            val baseForRewriter = if (isHttpStream) rawStreamUrl else pageUrl
            M3u8LocalRewriter.writeLocalPlaylist(
                cacheRootDir = cacheRoot.toAbsolutePath().normalize().toOkioPath(),
                rawM3u8Body = m3u8Body,
                baseUrl = baseForRewriter,
            )
        } else {
            rawStreamUrl
        }

        return DesktopSnifferResult.Candidate(
            CandidateResult.Found(
                SniffedMediaStream(
                    streamUrl = finalStreamUrl,
                    referer = referer.ifBlank { pageUrl },
                    userAgent = userAgent,
                    cookie = cleanCookie,
                    isHls = resp.isHls || isPostOrBlobPlaylist || rawStreamUrl.lowercase().contains(".m3u8"),
                ),
            ),
        )
    }

    private fun startBoundedStderrDrainer(stderr: InputStream?): Thread? {
        if (stderr == null) return null
        return Thread(
            {
                runCatching {
                    val buf = ByteArray(4096)
                    while (stderr.read(buf) >= 0) {
                        // Drain completely without buffering unbounded memory so child NEVER deadlocks on 4 KB pipe
                    }
                }
            },
            "kira-wv2-stderr-drain",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun deleteDirectoryWithBoundedRetry(dir: Path, maxAttempts: Int, delayMs: Long): Boolean {
        if (!Files.exists(dir)) return true
        repeat(maxAttempts) { attempt ->
            runCatching { dir.toFile().deleteRecursively() }
            if (!Files.exists(dir)) return true
            if (attempt + 1 < maxAttempts) {
                runCatching { Thread.sleep(delayMs * (attempt + 1)) }
            }
        }
        return !Files.exists(dir)
    }

    private fun directoryBytes(dir: Path): Long {
        if (!Files.exists(dir)) return 0L
        if (Files.isRegularFile(dir)) return runCatching { Files.size(dir) }.getOrDefault(0L)
        var total = 0L
        runCatching {
            Files.walk(dir).use { s ->
                s.filter { Files.isRegularFile(it) }.forEach { f ->
                    total += runCatching { Files.size(f) }.getOrDefault(0L)
                }
            }
        }
        return total
    }

    companion object {
        const val MAX_M3U8_BODY_BYTES: Int = 2 * 1024 * 1024
        const val EVERGREEN_DOWNLOAD_URL: String =
            "https://developer.microsoft.com/en-us/microsoft-edge/webview2/"

        internal fun isHttpOrHttps(url: String): Boolean =
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

        internal fun stripCrlf(value: String): String =
            value.substringBefore('\r').substringBefore('\n').trim()
    }
}
