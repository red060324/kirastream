package io.github.red060324.kirastream.desktop.shared.port

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.desktop.shared.offline.DesktopAnimeOfflineManager
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

/**
 * Minimal 2-root OS directory contract shared across desktop shells (macOS / Windows).
 * [appDataRoot] holds protected persistent data (USER_LIBRARY + OFFLINE_MEDIA).
 * [cacheRoot] holds disposable temporary caches (STREAM_CACHE + META_COVER_CACHE + sqlite-native).
 * Both roots MUST be strictly disjoint.
 */
interface DesktopAppDirsPort {
    val appDataRoot: Path
    val cacheRoot: Path
}

/**
 * Supplies canonical absolute native library paths and process-level C locale setup
 * without embedding OS-specific library names inside `:desktop-shared`.
 */
interface DesktopNativeMediaHost {
    val libmpvPath: Path

    /**
     * Optional sibling FFmpeg avcodec shared library path for dual-side runtime license checks.
     * Nullable because Windows LGPL builds may statically link FFmpeg into a single DLL.
     */
    val avcodecPath: Path?
        get() = null

    /**
     * Idempotently ensures C `LC_NUMERIC` is `"C"` before creating/initializing libmpv instances.
     */
    fun ensureCLocale()
}

data class DesktopPlaybackMetadata(
    val title: String,
    val subtitle: String = "",
    val album: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
)

enum class DesktopSystemMediaSessionState {
    STOPPED,
    PLAYING,
    PAUSED,
}

sealed interface DesktopRemoteCommand {
    data object Play : DesktopRemoteCommand
    data object Pause : DesktopRemoteCommand
    data object TogglePlayPause : DesktopRemoteCommand
    data object NextTrack : DesktopRemoteCommand
    data object PreviousTrack : DesktopRemoteCommand
    data class SeekTo(val positionMs: Long) : DesktopRemoteCommand
}

/**
 * Optional OS media session bridge (macOS Now Playing / Windows SMTC).
 * Capability by presence: nullable when omitted.
 */
interface DesktopSystemMediaSessionPort {
    fun updateMetadata(metadata: DesktopPlaybackMetadata)
    fun updatePlaybackState(
        state: DesktopSystemMediaSessionState,
        positionMs: Long,
        durationMs: Long,
        rate: Float = 1f,
    )

    fun setCommandHandler(handler: ((DesktopRemoteCommand) -> Unit)?)
    fun clear(flushTimeoutMs: Long = 0L)
    fun release()
}

/**
 * Optional OS system tray port (null on macOS Phase 1 MVP; used by Windows or Phase 2 Tray).
 */
interface DesktopTrayPort {
    val closeToTrayEnabled: Boolean
    fun updateTooltip(text: String)
    fun release()
}

/**
 * Optional single-instance OS lock and wake-up port (null on macOS Phase 1 MVP; used by Windows).
 */
interface DesktopSingleInstancePort {
    fun tryAcquire(onWakeUp: () -> Unit): Boolean
    fun release()
}

/**
 * Structured result for optional desktop WebView stream sniffers, distinguishing runtime/helper failures
 * from `:core-anime` [CandidateResult].
 */
sealed interface DesktopSnifferResult {
    data class Candidate(val result: CandidateResult) : DesktopSnifferResult
    data class RuntimeMissing(
        val message: String,
        val downloadUrl: String? = null,
    ) : DesktopSnifferResult
    data class HelperFailure(val message: String) : DesktopSnifferResult
}

data class DesktopTransientCacheCleanupResult(
    val freedBytes: Long = 0L,
    val remainingBytes: Long = 0L,
    val skippedFiles: Int = 0,
)

/**
 * Optional headless WebView stream sniffer port (null on macOS Phase 1 MVP; implemented on Windows Phase 1).
 */
interface DesktopWebViewSnifferPort {
    suspend fun sniff(
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 15_000L,
        adBlockerEnabled: Boolean = true,
        useLegacyParser: Boolean = false,
    ): DesktopSnifferResult

    /**
     * Optional OS-agnostic hook called during META_COVER_CACHE cleanup to sweep idle sniffer
     * transient directories while safely skipping locked files.
     */
    suspend fun clearIdleTransientCache(): DesktopTransientCacheCleanupResult =
        DesktopTransientCacheCleanupResult()

    fun close()
}

enum class DesktopPlaybackState {
    IDLE,
    LOADING,
    READY,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
}

data class DesktopPlayerSnapshot(
    val state: DesktopPlaybackState = DesktopPlaybackState.IDLE,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackRate: Float = 1f,
    val volume: Float = 1f,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val errorMessage: String? = null,
    val isBuffering: Boolean = false,
    val bufferedPositionMs: Long = 0L,
    val loadGeneration: Long = 0L,
)

data class DesktopVideoFrame(
    val width: Int,
    val height: Int,
    val sequence: Long,
    val bitmap: ImageBitmap,
)

interface DesktopAudioPlayerPort {
    val state: StateFlow<DesktopPlayerSnapshot>
    fun load(url: String, autoPlay: Boolean = true)
    fun load(url: String, autoPlay: Boolean = true, startPositionMs: Long) {
        load(url, autoPlay)
        if (startPositionMs > 0L) seekTo(startPositionMs)
    }
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setVolume(volume: Float)
    fun stop()
    fun release()
}

interface DesktopVideoPlayerPort {
    val state: StateFlow<DesktopPlayerSnapshot>
    val currentFrame: StateFlow<DesktopVideoFrame?>
    fun load(url: String, autoPlay: Boolean = true)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setVolume(volume: Float)
    fun setPlaybackRate(rate: Float)
    fun stop()
    fun release()
}

interface DesktopWindowChromePort {
    val titleBarTopInsetDp: Float
    val captionButtonsLeadingInsetDp: Float
    val isNativeFullscreen: StateFlow<Boolean>

    @Composable
    fun WindowDragArea(modifier: Modifier, content: @Composable () -> Unit)
}

fun interface DesktopFilePickerPort {
    suspend fun pickFile(title: String, allowedExtensions: List<String>): Path?
}

data class DesktopPlatformPorts(
    val appDirs: DesktopAppDirsPort,
    val nativeMediaHost: DesktopNativeMediaHost,
    val systemMediaSession: DesktopSystemMediaSessionPort? = null,
    val tray: DesktopTrayPort? = null,
    val singleInstance: DesktopSingleInstancePort? = null,
    val webViewSniffer: DesktopWebViewSnifferPort? = null,
    val animeOfflineFactory: ((DesktopStoragePaths, OfflineDownloadStore, UpstreamAddressValidator?, CoroutineScope) -> DesktopAnimeOfflineManager)? = null,
    val defaultApiBaseUrl: String = DEFAULT_DESKTOP_API_BASE_URL,
    val audioOutputDriver: String? = null,
    val windowChrome: DesktopWindowChromePort? = null,
    val filePicker: DesktopFilePickerPort? = null,
) {
    companion object {
        const val DEFAULT_DESKTOP_API_BASE_URL: String = "http://127.0.0.1:8080/"
    }
}
