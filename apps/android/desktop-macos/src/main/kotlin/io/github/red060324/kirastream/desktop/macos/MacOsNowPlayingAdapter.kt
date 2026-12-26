package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackMetadata
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopSystemMediaSessionState
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal object MacOsNowPlayingJni {
    private val loadLock = ReentrantLock()
    @Volatile
    private var loaded: Boolean = false

    fun ensureLoaded(swiftCorePath: Path, jniBridgePath: Path) {
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            val swiftAbs = swiftCorePath.toAbsolutePath().normalize()
            val jniAbs = jniBridgePath.toAbsolutePath().normalize()
            check(Files.isRegularFile(swiftAbs)) { "Missing Swift bridge library: $swiftAbs" }
            check(Files.isRegularFile(jniAbs)) { "Missing JNI bridge library: $jniAbs" }
            System.load(swiftAbs.toString())
            System.load(jniAbs.toString())
            loaded = true
        }
    }

    external fun nativeBridgeVersion(): Int
    external fun nativeAppKitPingAsync(): Long
    external fun nativeActiveHandleCount(): Int
    external fun nativeCreate(callbackReceiver: Any): Long
    external fun nativeUpdateMetadata(
        handleId: Long,
        title: String,
        subtitle: String,
        album: String,
        durationSec: Double,
    )
    external fun nativeUpdatePlaybackState(
        handleId: Long,
        stateCode: Int,
        positionSec: Double,
        durationSec: Double,
        rate: Double,
    )
    external fun nativeClear(flushTimeoutMs: Int)
    external fun nativeDispatchCommand(handleId: Long, cmdCode: Int, posMs: Long)
    external fun nativeDestroy(handleId: Long)
}

/**
 * Slim macOS native `MPNowPlayingInfoCenter` + `MPRemoteCommandCenter` adapter.
 * - Never calls `DispatchQueue.main.sync` on AWT EDT.
 * - Isolates `MPRemoteCommandCenter` target tokens per monotonic `handleId`.
 * - Drains in-flight Swift/JNI callbacks before `DeleteGlobalRef`.
 */
class MacOsNowPlayingAdapter(
    private val nativeHost: MacOsNativeMediaHost,
) : DesktopSystemMediaSessionPort {

    private val lock = ReentrantLock()
    private val released = AtomicBoolean(false)

    @Volatile
    private var handler: ((DesktopRemoteCommand) -> Unit)? = null

    @Volatile
    private var handleId: Long = 0L

    private val callbackReceiver = object {
        @Suppress("unused")
        fun onNativeRemoteCommand(cbHandleId: Long, cmdCode: Int, posMs: Long) {
            if (released.get() || cbHandleId != handleId) return
            val cmd = when (cmdCode) {
                1 -> DesktopRemoteCommand.Play
                2 -> DesktopRemoteCommand.Pause
                3 -> DesktopRemoteCommand.TogglePlayPause
                4 -> DesktopRemoteCommand.NextTrack
                5 -> DesktopRemoteCommand.PreviousTrack
                6 -> DesktopRemoteCommand.SeekTo(posMs.coerceAtLeast(0L))
                else -> return
            }
            handler?.invoke(cmd)
        }
    }

    init {
        MacOsNowPlayingJni.ensureLoaded(nativeHost.swiftCoreDylibPath, nativeHost.jniBridgeDylibPath)
        handleId = MacOsNowPlayingJni.nativeCreate(callbackReceiver)
        check(handleId > 0L) { "Failed to create native macOS Now Playing handle" }
    }

    fun bridgeVersion(): Int = MacOsNowPlayingJni.nativeBridgeVersion()

    fun pingAppKitMainThreadAsync(): Long = MacOsNowPlayingJni.nativeAppKitPingAsync()

    fun activeNativeHandles(): Int = MacOsNowPlayingJni.nativeActiveHandleCount()

    fun currentHandleId(): Long = handleId

    fun dispatchNativeCommandForHandle(cmdCode: Int, posMs: Long = 0L) {
        val id = handleId
        if (id > 0L) {
            MacOsNowPlayingJni.nativeDispatchCommand(id, cmdCode, posMs)
        }
    }

    override fun updateMetadata(metadata: DesktopPlaybackMetadata) {
        if (released.get()) return
        val id = handleId
        if (id <= 0L) return
        MacOsNowPlayingJni.nativeUpdateMetadata(
            handleId = id,
            title = metadata.title,
            subtitle = metadata.subtitle,
            album = metadata.album,
            durationSec = (metadata.durationMs.coerceAtLeast(0L) / 1000.0),
        )
    }

    override fun updatePlaybackState(
        state: DesktopSystemMediaSessionState,
        positionMs: Long,
        durationMs: Long,
        rate: Float,
    ) {
        if (released.get()) return
        val id = handleId
        if (id <= 0L) return
        val stateCode = when (state) {
            DesktopSystemMediaSessionState.PLAYING -> 1
            DesktopSystemMediaSessionState.PAUSED -> 2
            DesktopSystemMediaSessionState.STOPPED -> 0
        }
        MacOsNowPlayingJni.nativeUpdatePlaybackState(
            handleId = id,
            stateCode = stateCode,
            positionSec = positionMs.coerceAtLeast(0L) / 1000.0,
            durationSec = durationMs.coerceAtLeast(0L) / 1000.0,
            rate = rate.toDouble(),
        )
    }

    override fun setCommandHandler(handler: ((DesktopRemoteCommand) -> Unit)?) {
        this.handler = handler
    }

    override fun clear(flushTimeoutMs: Long) {
        // Never block AWT Event Dispatch Thread
        val safeTimeout = if (java.awt.EventQueue.isDispatchThread()) 0 else flushTimeoutMs.coerceIn(0L, 100L).toInt()
        MacOsNowPlayingJni.nativeClear(safeTimeout)
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        handler = null
        val idToDestroy = lock.withLock {
            val id = handleId
            handleId = 0L
            id
        }
        if (idToDestroy > 0L) {
            MacOsNowPlayingJni.nativeDestroy(idToDestroy)
        }
    }
}
