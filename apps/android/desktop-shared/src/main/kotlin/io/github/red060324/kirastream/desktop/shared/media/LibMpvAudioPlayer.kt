package io.github.red060324.kirastream.desktop.shared.media

import com.sun.jna.Pointer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Shared JNA libmpv audio-only player (`vid=no`) for macOS and Windows.
 * Calls [DesktopNativeMediaHost.ensureCLocale] idempotently before creating/initializing libmpv.
 */
class LibMpvAudioPlayer(
    private val host: DesktopNativeMediaHost,
    private val audioOutputDriver: String? = null,
) : DesktopAudioPlayerPort {

    private val _state = MutableStateFlow(DesktopPlayerSnapshot())
    override val state: StateFlow<DesktopPlayerSnapshot> = _state.asStateFlow()

    private val controlLock = ReentrantLock()
    private val closed = AtomicBoolean(false)
    private var api: LibMpvApi? = null
    private var handle: Pointer? = null
    private var eventThread: Thread? = null

    private fun ensureInitializedLocked(): Pair<LibMpvApi, Pointer> {
        check(!closed.get()) { "LibMpvAudioPlayer has been released" }
        val existingApi = api
        val existingHandle = handle
        if (existingApi != null && existingHandle != null) {
            return existingApi to existingHandle
        }
        host.ensureCLocale()
        val loadedApi = LibMpvLoader.load(host)
        val mpv = loadedApi.mpv_create() ?: error("mpv_create() failed for audio player")
        try {
            loadedApi.mpv_set_option_string(mpv, "vid", "no")
            loadedApi.mpv_set_option_string(mpv, "vo", "null")
            loadedApi.mpv_set_option_string(mpv, "keep-open", "no")
            loadedApi.mpv_set_option_string(mpv, "terminal", "no")
            loadedApi.mpv_set_option_string(mpv, "msg-level", "all=error")
            loadedApi.mpv_set_option_string(mpv, "demuxer-max-bytes", "32MiB")
            if (!audioOutputDriver.isNullOrBlank()) {
                loadedApi.mpv_set_option_string(mpv, "ao", audioOutputDriver)
            }
            val rc = loadedApi.mpv_initialize(mpv)
            check(rc >= 0) { "mpv_initialize() failed for audio player: ${loadedApi.mpv_error_string(rc)} (rc=$rc)" }
            loadedApi.mpv_observe_property(mpv, PROP_TIME_POS, "time-pos", LibMpvLoader.MPV_FORMAT_DOUBLE)
            loadedApi.mpv_observe_property(mpv, PROP_DURATION, "duration", LibMpvLoader.MPV_FORMAT_DOUBLE)
            loadedApi.mpv_observe_property(mpv, PROP_PAUSE, "pause", LibMpvLoader.MPV_FORMAT_FLAG)
        } catch (t: Throwable) {
            runCatching { loadedApi.mpv_terminate_destroy(mpv) }
            throw t
        }
        api = loadedApi
        handle = mpv
        LibMpvLoader.activeMpvInstances.incrementAndGet()
        eventThread = Thread({ runEventLoop(loadedApi, mpv) }, "kira-mpv-audio-events").apply {
            isDaemon = true
            start()
        }
        return loadedApi to mpv
    }

    override fun load(url: String, autoPlay: Boolean) {
        if (closed.get()) return
        controlLock.withLock {
            if (closed.get()) return
            runCatching {
                val (a, h) = ensureInitializedLocked()
                _state.update {
                    it.copy(
                        state = DesktopPlaybackState.LOADING,
                        positionMs = 0L,
                        durationMs = 0L,
                        errorMessage = null,
                    )
                }
                val target = LibMpvLoader.normalizeMpvLoadTarget(url)
                LibMpvLoader.setPropertyFlag(a, h, "pause", !autoPlay)
                val rc = a.mpv_command(h, arrayOf("loadfile", target, "replace", null))
                if (rc < 0) {
                    _state.update {
                        it.copy(
                            state = DesktopPlaybackState.ERROR,
                            errorMessage = "音频加载失败（${a.mpv_error_string(rc) ?: rc}）",
                        )
                    }
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        state = DesktopPlaybackState.ERROR,
                        errorMessage = err.message ?: "音频引擎初始化失败",
                    )
                }
            }
        }
    }

    override fun play() {
        controlLock.withLock {
            if (closed.get()) return
            val a = api ?: return
            val h = handle ?: return
            LibMpvLoader.setPropertyFlag(a, h, "pause", false)
            _state.update {
                if (it.state == DesktopPlaybackState.PAUSED || it.state == DesktopPlaybackState.READY) {
                    it.copy(state = DesktopPlaybackState.PLAYING)
                } else {
                    it
                }
            }
        }
    }

    override fun pause() {
        controlLock.withLock {
            if (closed.get()) return
            val a = api ?: return
            val h = handle ?: return
            LibMpvLoader.setPropertyFlag(a, h, "pause", true)
            _state.update {
                if (it.state == DesktopPlaybackState.PLAYING || it.state == DesktopPlaybackState.READY) {
                    it.copy(state = DesktopPlaybackState.PAUSED)
                } else {
                    it
                }
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        controlLock.withLock {
            if (closed.get()) return
            val a = api ?: return
            val h = handle ?: return
            val sec = (positionMs.coerceAtLeast(0L) / 1000.0).toString()
            a.mpv_command(h, arrayOf("seek", sec, "absolute", null))
            _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
        }
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        controlLock.withLock {
            if (closed.get()) return
            _state.update { it.copy(volume = clamped) }
            val a = api ?: return
            val h = handle ?: return
            LibMpvLoader.setPropertyDouble(a, h, "volume", clamped * 100.0)
        }
    }

    override fun stop() {
        controlLock.withLock {
            if (closed.get()) return
            val a = api
            val h = handle
            if (a != null && h != null) {
                runCatching { a.mpv_command(h, arrayOf("stop", null)) }
            }
            _state.update {
                it.copy(
                    state = DesktopPlaybackState.IDLE,
                    positionMs = 0L,
                    durationMs = 0L,
                    errorMessage = null,
                )
            }
        }
    }

    override fun release() {
        if (!closed.compareAndSet(false, true)) return
        val a: LibMpvApi?
        val h: Pointer?
        val thread: Thread?
        controlLock.withLock {
            a = api
            h = handle
            thread = eventThread
            api = null
            handle = null
            eventThread = null
        }
        if (a != null && h != null) {
            runCatching { a.mpv_wakeup(h) }
            runCatching { thread?.join(2_000L) }
            runCatching { a.mpv_terminate_destroy(h) }
            LibMpvLoader.activeMpvInstances.decrementAndGet()
        }
        _state.value = DesktopPlayerSnapshot()
    }

    private fun runEventLoop(loadedApi: LibMpvApi, mpv: Pointer) {
        while (!closed.get()) {
            val ev = try {
                loadedApi.mpv_wait_event(mpv, 0.2)
            } catch (_: Throwable) {
                break
            } ?: continue
            if (closed.get()) break
            when (ev.event_id) {
                LibMpvLoader.MPV_EVENT_SHUTDOWN -> break
                LibMpvLoader.MPV_EVENT_FILE_LOADED -> {
                    val durMs = ((LibMpvLoader.readPropertyDouble(loadedApi, mpv, "duration") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    val paused = LibMpvLoader.readPropertyFlag(loadedApi, mpv, "pause") ?: false
                    _state.update {
                        it.copy(
                            state = if (paused) DesktopPlaybackState.PAUSED else DesktopPlaybackState.PLAYING,
                            durationMs = durMs,
                            errorMessage = null,
                        )
                    }
                }
                LibMpvLoader.MPV_EVENT_END_FILE -> {
                    // Read mpv_event_end_file { int reason; int error; ... }
                    val reason = ev.data?.getInt(0) ?: 0
                    val errCode = ev.data?.getInt(4) ?: 0
                    if (reason == END_FILE_REASON_ERROR || errCode < 0) {
                        val msg = loadedApi.mpv_error_string(errCode) ?: "音频解码失败"
                        _state.update {
                            it.copy(
                                state = DesktopPlaybackState.ERROR,
                                errorMessage = "音频无法播放（$msg）",
                            )
                        }
                    } else if (reason == END_FILE_REASON_EOF) {
                        _state.update {
                            it.copy(
                                state = DesktopPlaybackState.ENDED,
                                positionMs = it.durationMs,
                            )
                        }
                    }
                }
                LibMpvLoader.MPV_EVENT_PROPERTY_CHANGE -> {
                    when (ev.reply_userdata) {
                        PROP_TIME_POS -> {
                            val posSec = LibMpvLoader.readPropertyDouble(loadedApi, mpv, "time-pos") ?: continue
                            val posMs = (posSec * 1000.0).toLong().coerceAtLeast(0L)
                            _state.update { it.copy(positionMs = posMs) }
                        }
                        PROP_DURATION -> {
                            val durSec = LibMpvLoader.readPropertyDouble(loadedApi, mpv, "duration") ?: continue
                            val durMs = (durSec * 1000.0).toLong().coerceAtLeast(0L)
                            _state.update { it.copy(durationMs = durMs) }
                        }
                        PROP_PAUSE -> {
                            val paused = LibMpvLoader.readPropertyFlag(loadedApi, mpv, "pause") ?: continue
                            _state.update { cur ->
                                when (cur.state) {
                                    DesktopPlaybackState.PLAYING,
                                    DesktopPlaybackState.PAUSED,
                                    DesktopPlaybackState.READY,
                                    -> cur.copy(state = if (paused) DesktopPlaybackState.PAUSED else DesktopPlaybackState.PLAYING)
                                    else -> cur
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val PROP_TIME_POS = 1L
        private const val PROP_DURATION = 2L
        private const val PROP_PAUSE = 3L
        private const val END_FILE_REASON_EOF = 0
        private const val END_FILE_REASON_ERROR = 4
    }
}
