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
import java.util.Locale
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

    // A command reply can precede END_FILE for the *previous* playlist entry.
    // Mutate both halves of the association on the same lock as load and stop.
    private var requested = 0L
    private var confirmed = -1L
    private var playing = -1L
    private var entryId = -1L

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
            // Each load replaces the entry. A reused AO can report the previous entry's
            // buffered duration as part of the new start position after rapid replacements.
            loadedApi.mpv_set_option_string(mpv, "gapless-audio", "no")
            loadedApi.mpv_set_option_string(mpv, "terminal", "no")
            loadedApi.mpv_set_option_string(mpv, "msg-level", "all=error")
            loadedApi.mpv_set_option_string(mpv, "demuxer-max-bytes", "32MiB")
            if (!audioOutputDriver.isNullOrBlank()) {
                loadedApi.mpv_set_option_string(mpv, "ao", audioOutputDriver)
            }
            val rc = loadedApi.mpv_initialize(mpv)
            check(rc >= 0) { "mpv_initialize() failed for audio player: ${loadedApi.mpv_error_string(rc)} (rc=$rc)" }
            loadedApi.mpv_observe_property(mpv, PROP_BUFFERING, "paused-for-cache", LibMpvLoader.MPV_FORMAT_FLAG)
            loadedApi.mpv_observe_property(mpv, PROP_BUFFER_END, "demuxer-cache-time", LibMpvLoader.MPV_FORMAT_DOUBLE)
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

    override fun load(url: String, autoPlay: Boolean) = load(url, autoPlay, 0L)

    override fun load(url: String, autoPlay: Boolean, startPositionMs: Long) {
        controlLock.withLock {
            if (closed.get()) return
            val generation = ++requested
            val offset = startPositionMs.coerceAtLeast(0L)
            _state.value = DesktopPlayerSnapshot(
                state = DesktopPlaybackState.LOADING,
                positionMs = offset,
                volume = _state.value.volume,
                loadGeneration = generation,
            )
            runCatching {
                val (a, h) = ensureInitializedLocked()
                val target = LibMpvLoader.normalizeMpvLoadTarget(url)
                val start = if (offset > 0L) String.format(Locale.ROOT, "+%.3f", offset / 1000.0) else "none"
                check(a.mpv_set_property_string(h, "start", start) >= 0)
                LibMpvLoader.setPropertyFlag(a, h, "pause", !autoPlay)
                LibMpvLoader.setPropertyDouble(a, h, "volume", _state.value.volume * 100.0)
                val rc = a.mpv_command_async(h, generation, arrayOf("loadfile", target, "replace", null))
                if (rc < 0) failLoad(a, rc)
            }.onFailure {
                _state.update { it.copy(state = DesktopPlaybackState.ERROR, errorMessage = "音频引擎初始化失败") }
            }
        }
    }

    private fun failLoad(a: LibMpvApi, rc: Int) {
        _state.update {
            it.copy(
                state = DesktopPlaybackState.ERROR,
                isBuffering = false,
                errorMessage = "音频无法播放（${a.mpv_error_string(rc) ?: rc}）",
            )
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
            ++requested
            val a = api
            val h = handle
            if (a != null && h != null) runCatching { a.mpv_command(h, arrayOf("stop", null)) }
            _state.value = DesktopPlayerSnapshot(volume = _state.value.volume, loadGeneration = requested)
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
            if (ev.event_id == LibMpvLoader.MPV_EVENT_SHUTDOWN) break
            controlLock.withLock {
                if (closed.get()) return
                when (ev.event_id) {
                    LibMpvLoader.MPV_EVENT_COMMAND_REPLY -> {
                        if (ev.reply_userdata == requested) {
                            if (ev.error < 0) failLoad(loadedApi, ev.error) else confirmed = requested
                        }
                    }
                    LibMpvLoader.MPV_EVENT_START_FILE -> {
                        playing = confirmed
                        entryId = ev.data?.getLong(0) ?: -1L
                    }
                    else -> if (playing == requested && confirmed == requested) {
                        handleEvent(loadedApi, mpv, ev)
                    }
                }
            }
        }
    }

    private fun handleEvent(a: LibMpvApi, h: Pointer, ev: MpvEvent) {
        fun millis(name: String): Long? = LibMpvLoader.readPropertyDouble(a, h, name)
            ?.takeIf { it.isFinite() }?.let { (it * 1000).toLong().coerceAtLeast(0) }
        fun pauseState() = if (LibMpvLoader.readPropertyFlag(a, h, "pause") == true) {
            DesktopPlaybackState.PAUSED
        } else {
            DesktopPlaybackState.PLAYING
        }

        val cur = _state.value
        _state.value = when (ev.event_id) {
            LibMpvLoader.MPV_EVENT_FILE_LOADED -> cur.copy(
                state = pauseState(),
                durationMs = millis("duration") ?: cur.durationMs,
                errorMessage = null,
            )
            LibMpvLoader.MPV_EVENT_END_FILE -> {
                val data = ev.data ?: return
                if (entryId < 0 || data.getLong(8) != entryId) return
                val reason = data.getInt(0)
                val code = data.getInt(4)
                playing = -1L
                when {
                    reason == END_FILE_REASON_ERROR || code < 0 -> return failLoad(a, code)
                    reason == END_FILE_REASON_EOF -> cur.copy(
                        state = DesktopPlaybackState.ENDED,
                        positionMs = cur.durationMs,
                        isBuffering = false,
                    )
                    else -> return
                }
            }
            LibMpvLoader.MPV_EVENT_PROPERTY_CHANGE -> when (ev.reply_userdata) {
                PROP_TIME_POS -> cur.copy(positionMs = millis("time-pos") ?: return)
                PROP_DURATION -> cur.copy(durationMs = millis("duration") ?: return)
                PROP_BUFFERING -> cur.copy(isBuffering = LibMpvLoader.readPropertyFlag(a, h, "paused-for-cache") == true)
                PROP_BUFFER_END -> cur.copy(bufferedPositionMs = millis("demuxer-cache-time") ?: 0)
                PROP_PAUSE -> when (cur.state) {
                    DesktopPlaybackState.PLAYING, DesktopPlaybackState.PAUSED,
                    DesktopPlaybackState.READY -> cur.copy(state = pauseState())
                    else -> return
                }
                else -> return
            }
            else -> return
        }
    }

    companion object {
        private const val PROP_TIME_POS = 1L
        private const val PROP_DURATION = 2L
        private const val PROP_PAUSE = 3L
        private const val PROP_BUFFERING = 4L
        private const val PROP_BUFFER_END = 5L
        private const val END_FILE_REASON_EOF = 0
        private const val END_FILE_REASON_ERROR = 4
    }
}
