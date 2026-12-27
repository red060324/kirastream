package io.github.red060324.kirastream.desktop.shared.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Shared JNA libmpv video player (`vo=libmpv`, `hwdec=auto-copy`, `MPV_RENDER_API_TYPE_SW` `"bgr0"`).
 *
 * Lifecycle & rendering invariants:
 * - Calls [DesktopNativeMediaHost.ensureCLocale] idempotently before every `mpv_create`/`mpv_initialize`.
 * - Renders into reusable off-heap Ping-Pong double buffers with explicit `stride = width * 4`
 *   (supporting non-64B-aligned widths such as 854x480) and maps into Skia `ColorType.BGRA_8888` +
 *   `ColorAlphaType.OPAQUE` (zero RB channel inversion).
 * - [frameLock] synchronizes ABR resize and `release()` against frame publishing.
 * - `mpv_render_update_fn` ONLY releases [renderSignal] (NEVER calls any `mpv_*` API) and is held
 *   by strong Kotlin reference until AFTER `mpv_render_context_free`.
 * - Deadlock-free teardown:
 *   `closed -> set_update_callback(null) -> join renderThread -> render_context_free -> release callback ref -> mpv_wakeup + join eventThread -> terminate_destroy -> release off-heap buffers`.
 */
class LibMpvVideoPlayer(
    private val host: DesktopNativeMediaHost,
    private val audioOutputDriver: String? = null,
    private val onFrameTimingNanos: ((Long) -> Unit)? = null,
) : DesktopVideoPlayerPort {

    private val _state = MutableStateFlow(DesktopPlayerSnapshot())
    override val state: StateFlow<DesktopPlayerSnapshot> = _state.asStateFlow()

    private val _currentFrame = MutableStateFlow<DesktopVideoFrame?>(null)
    override val currentFrame: StateFlow<DesktopVideoFrame?> = _currentFrame.asStateFlow()

    private val controlLock = ReentrantLock()
    private val frameLock = ReentrantLock()
    private val closed = AtomicBoolean(false)
    private val renderSignal = Semaphore(0)
    private val frameSeq = AtomicLong(0L)

    private var api: LibMpvApi? = null
    private var handle: Pointer? = null
    private var renderContext: Pointer? = null
    private var updateCallbackRef: MpvRenderUpdateFn? = null
    private var eventThread: Thread? = null
    private var renderThread: Thread? = null

    // Zero-copy reusable off-heap Ping-Pong Skia Bitmaps (mpv renders directly into Skia pixel memory)
    private var pingPongWidth: Int = 0
    private var pingPongHeight: Int = 0
    private val skiaBitmaps = arrayOfNulls<Bitmap>(2)
    private val skiaPixelPointers = arrayOfNulls<Pointer>(2)
    private val composeBitmaps = arrayOfNulls<ImageBitmap>(2)
    private var bufferIndex: Int = 0

    // Keep C string pointers alive for SW render calls
    private val swFormatBgr0: Memory = LibMpvLoader.allocCString("bgr0")

    private fun ensureInitializedLocked(): Pair<LibMpvApi, Pointer> {
        check(!closed.get()) { "LibMpvVideoPlayer has been released" }
        val existingApi = api
        val existingHandle = handle
        if (existingApi != null && existingHandle != null) {
            return existingApi to existingHandle
        }
        host.ensureCLocale()
        val loadedApi = LibMpvLoader.load(host)
        val mpv = loadedApi.mpv_create() ?: error("mpv_create() failed for video player")
        var rctx: Pointer? = null
        try {
            loadedApi.mpv_set_option_string(mpv, "vo", "libmpv")
            loadedApi.mpv_set_option_string(mpv, "hwdec", "auto-copy")
            // NV12 needs chroma upsampling even at native resolution. Keep bicubic
            // luma scaling while using bilinear chroma for the full-size bgr0 frame.
            loadedApi.mpv_set_option_string(mpv, "sws-scaler", "bicublin")
            loadedApi.mpv_set_option_string(mpv, "keep-open", "yes")
            loadedApi.mpv_set_option_string(mpv, "terminal", "no")
            loadedApi.mpv_set_option_string(mpv, "msg-level", "all=error")
            loadedApi.mpv_set_option_string(mpv, "sub-auto", "fuzzy")
            loadedApi.mpv_set_option_string(mpv, "sub-visibility", "yes")
            if (!audioOutputDriver.isNullOrBlank()) {
                loadedApi.mpv_set_option_string(mpv, "ao", audioOutputDriver)
            }
            val initRc = loadedApi.mpv_initialize(mpv)
            check(initRc >= 0) {
                "mpv_initialize() failed for video player: ${loadedApi.mpv_error_string(initRc)} (rc=$initRc)"
            }

            // Create MPV_RENDER_API_TYPE_SW context
            val swTypeMem = LibMpvLoader.allocCString("sw")
            val createParams = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
            createParams[0].type = LibMpvLoader.MPV_RENDER_PARAM_API_TYPE
            createParams[0].data = swTypeMem
            createParams[1].type = LibMpvLoader.MPV_RENDER_PARAM_INVALID
            createParams[1].data = null
            createParams[0].write()
            createParams[1].write()

            val ctxRef = PointerByReference()
            val swRc = loadedApi.mpv_render_context_create(ctxRef, mpv, createParams[0])
            check(swRc >= 0 && ctxRef.value != null) {
                "mpv_render_context_create(sw) failed: rc=$swRc"
            }
            rctx = ctxRef.value

            loadedApi.mpv_observe_property(mpv, PROP_TIME_POS, "time-pos", LibMpvLoader.MPV_FORMAT_DOUBLE)
            loadedApi.mpv_observe_property(mpv, PROP_DURATION, "duration", LibMpvLoader.MPV_FORMAT_DOUBLE)
            loadedApi.mpv_observe_property(mpv, PROP_PAUSE, "pause", LibMpvLoader.MPV_FORMAT_FLAG)
            loadedApi.mpv_observe_property(mpv, PROP_DWIDTH, "dwidth", LibMpvLoader.MPV_FORMAT_INT64)
            loadedApi.mpv_observe_property(mpv, PROP_DHEIGHT, "dheight", LibMpvLoader.MPV_FORMAT_INT64)

            // Strong reference held until AFTER mpv_render_context_free; callback ONLY releases semaphore.
            val cb = MpvRenderUpdateFn { _ ->
                if (!closed.get() && renderSignal.availablePermits() < 2) {
                    renderSignal.release()
                }
            }
            updateCallbackRef = cb
            loadedApi.mpv_render_context_set_update_callback(rctx, cb, null)
        } catch (t: Throwable) {
            if (rctx != null) runCatching { loadedApi.mpv_render_context_free(rctx) }
            updateCallbackRef = null
            runCatching { loadedApi.mpv_terminate_destroy(mpv) }
            throw t
        }

        api = loadedApi
        handle = mpv
        renderContext = rctx
        LibMpvLoader.activeMpvInstances.incrementAndGet()
        LibMpvLoader.activeRenderContexts.incrementAndGet()

        val finalCtx = rctx!!
        eventThread = Thread({ runEventLoop(loadedApi, mpv) }, "kira-mpv-video-events").apply {
            isDaemon = true
            start()
        }
        renderThread = Thread({ runRenderLoop(loadedApi, mpv, finalCtx) }, "kira-mpv-video-render").apply {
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
                            errorMessage = "视频加载失败（${a.mpv_error_string(rc) ?: rc}）",
                        )
                    }
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        state = DesktopPlaybackState.ERROR,
                        errorMessage = err.message ?: "视频引擎初始化失败",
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

    override fun setPlaybackRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 3.0f)
        controlLock.withLock {
            if (closed.get()) return
            _state.update { it.copy(playbackRate = clamped) }
            val a = api ?: return
            val h = handle ?: return
            LibMpvLoader.setPropertyDouble(a, h, "speed", clamped.toDouble())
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
            frameLock.withLock {
                _currentFrame.value = null
            }
            _state.update {
                it.copy(
                    state = DesktopPlaybackState.IDLE,
                    positionMs = 0L,
                    durationMs = 0L,
                    videoWidth = 0,
                    videoHeight = 0,
                    errorMessage = null,
                )
            }
        }
    }

    override fun release() {
        if (!closed.compareAndSet(false, true)) return
        val a: LibMpvApi?
        val h: Pointer?
        val rctx: Pointer?
        val rThread: Thread?
        val eThread: Thread?
        controlLock.withLock {
            a = api
            h = handle
            rctx = renderContext
            rThread = renderThread
            eThread = eventThread
            api = null
            handle = null
            renderContext = null
            renderThread = null
            eventThread = null
        }

        if (a != null && rctx != null) {
            // 1. Detach callback so no new notifications fire
            runCatching { a.mpv_render_context_set_update_callback(rctx, null, null) }
            // 2. Wake and join render thread BEFORE freeing render context
            renderSignal.release(4)
            runCatching { rThread?.join(2_000L) }
            // 3. Free render context
            runCatching { a.mpv_render_context_free(rctx) }
            LibMpvLoader.activeRenderContexts.decrementAndGet()
        }
        // 4. Release strong callback reference ONLY AFTER render_context_free
        updateCallbackRef = null

        if (a != null && h != null) {
            // 5. Wake and join event thread BEFORE terminate_destroy
            runCatching { a.mpv_wakeup(h) }
            runCatching { eThread?.join(2_000L) }
            // 6. Destroy mpv instance
            runCatching { a.mpv_terminate_destroy(h) }
            LibMpvLoader.activeMpvInstances.decrementAndGet()
        }

        // 7. Release Ping-Pong off-heap Skia Bitmaps under frameLock
        frameLock.withLock {
            _currentFrame.value = null
            clearPingPongLocked()
        }
        runCatching { swFormatBgr0.close() }
        _state.value = DesktopPlayerSnapshot()
    }

    private fun runRenderLoop(loadedApi: LibMpvApi, mpv: Pointer, rctx: Pointer) {
        val sizeMem = Memory(8L) // int[2]
        val strideMem = Memory(Native.SIZE_T_SIZE.toLong())
        val noBlockMem = Memory(4L).apply { setInt(0, 0) } // MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 0
        val renderParams = MpvRenderParam().toArray(6) as Array<MpvRenderParam>
        val frameInfo = Memory(16L) // mpv_render_frame_info { uint64_t flags, int64_t target_time }
        val nextFrame = MpvRenderParam.ByValue().apply {
            type = LibMpvLoader.MPV_RENDER_PARAM_NEXT_FRAME_INFO
            data = frameInfo
        }

        try {
            while (!closed.get()) {
                try {
                    renderSignal.tryAcquire(50L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    if (closed.get()) break
                }
                if (closed.get()) break

                val flags = try {
                    loadedApi.mpv_render_context_update(rctx)
                } catch (_: Throwable) {
                    break
                }
                if ((flags and LibMpvLoader.MPV_RENDER_UPDATE_FRAME) == 0L) continue
                if (closed.get()) break

                val w = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dwidth") ?: 0L).toInt().coerceIn(0, MAX_FRAME_WIDTH)
                val h = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dheight") ?: 0L).toInt().coerceIn(0, MAX_FRAME_HEIGHT)
                if (w <= 0 || h <= 0) continue

                val t0 = System.nanoTime()
                // During replacement dwidth/dheight can already describe the new stream while
                // the pending frame was discarded. Rendering now would scale the old picture.
                if (loadedApi.mpv_render_context_get_info(rctx, nextFrame) >= 0 &&
                    frameInfo.getLong(0) and LibMpvLoader.MPV_RENDER_FRAME_INFO_PRESENT == 0L
                ) continue
                val frame = frameLock.withLock {
                    if (closed.get()) return@withLock null
                    ensurePingPongLocked(w, h)
                    val slot = bufferIndex
                    bufferIndex = 1 - bufferIndex

                    val pixelPtr = skiaPixelPointers[slot] ?: return@withLock null
                    val bitmap = skiaBitmaps[slot] ?: return@withLock null
                    val composeBmp = composeBitmaps[slot] ?: return@withLock null

                    val stride = w * 4
                    sizeMem.setInt(0, w)
                    sizeMem.setInt(4, h)
                    if (Native.SIZE_T_SIZE == 8) {
                        strideMem.setLong(0, stride.toLong())
                    } else {
                        strideMem.setInt(0, stride)
                    }

                    renderParams[0].type = LibMpvLoader.MPV_RENDER_PARAM_SW_SIZE
                    renderParams[0].data = sizeMem
                    renderParams[1].type = LibMpvLoader.MPV_RENDER_PARAM_SW_FORMAT
                    renderParams[1].data = swFormatBgr0
                    renderParams[2].type = LibMpvLoader.MPV_RENDER_PARAM_SW_STRIDE
                    renderParams[2].data = strideMem
                    renderParams[3].type = LibMpvLoader.MPV_RENDER_PARAM_SW_POINTER
                    renderParams[3].data = pixelPtr
                    renderParams[4].type = LibMpvLoader.MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME
                    renderParams[4].data = noBlockMem
                    renderParams[5].type = LibMpvLoader.MPV_RENDER_PARAM_INVALID
                    renderParams[5].data = null
                    for (p in renderParams) p.write()

                    val rc = loadedApi.mpv_render_context_render(rctx, renderParams[0])
                    if (rc < 0) return@withLock null

                    bitmap.notifyPixelsChanged()
                    DesktopVideoFrame(
                        width = w,
                        height = h,
                        sequence = frameSeq.incrementAndGet(),
                        bitmap = composeBmp,
                    )
                }
                val elapsed = System.nanoTime() - t0
                if (frame != null && !closed.get()) {
                    _currentFrame.value = frame
                    onFrameTimingNanos?.invoke(elapsed)
                }
            }
        } finally {
            runCatching { frameInfo.close() }
            runCatching { sizeMem.close() }
            runCatching { strideMem.close() }
            runCatching { noBlockMem.close() }
        }
    }

    private fun ensurePingPongLocked(width: Int, height: Int) {
        if (pingPongWidth == width && pingPongHeight == height && skiaBitmaps[0] != null) return
        clearPingPongLocked()
        val stride = width * 4
        val byteSize = width.toLong() * height.toLong() * 4L
        require(byteSize in 1L..MAX_FRAME_BYTES) { "Frame buffer size out of bounds: ${width}x${height}" }
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        for (i in 0..1) {
            val bmp = Bitmap()
            check(bmp.allocPixels(info, stride)) { "Failed to allocate Skia Ping-Pong Bitmap ${width}x${height}" }
            val addr = bmp.peekPixels()?.use { it.addr } ?: 0L
            check(addr != 0L) { "Failed to obtain native pixel pointer for Skia Bitmap ${width}x${height}" }
            skiaBitmaps[i] = bmp
            skiaPixelPointers[i] = Pointer(addr)
            composeBitmaps[i] = bmp.asComposeImageBitmap()
            LibMpvLoader.activeOffHeapBuffers.incrementAndGet()
        }
        pingPongWidth = width
        pingPongHeight = height
        bufferIndex = 0
    }

    private fun clearPingPongLocked() {
        for (i in 0..1) {
            if (skiaBitmaps[i] != null) {
                runCatching { skiaBitmaps[i]?.close() }
                skiaBitmaps[i] = null
                skiaPixelPointers[i] = null
                composeBitmaps[i] = null
                LibMpvLoader.activeOffHeapBuffers.decrementAndGet()
            }
        }
        pingPongWidth = 0
        pingPongHeight = 0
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
                    val w = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dwidth") ?: 0L).toInt().coerceAtLeast(0)
                    val h = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dheight") ?: 0L).toInt().coerceAtLeast(0)
                    _state.update {
                        it.copy(
                            state = if (paused) DesktopPlaybackState.PAUSED else DesktopPlaybackState.PLAYING,
                            durationMs = durMs,
                            videoWidth = w,
                            videoHeight = h,
                            errorMessage = null,
                        )
                    }
                    if (renderSignal.availablePermits() < 2) renderSignal.release()
                }
                LibMpvLoader.MPV_EVENT_END_FILE -> {
                    val reason = ev.data?.getInt(0) ?: 0
                    val errCode = ev.data?.getInt(4) ?: 0
                    if (reason == END_FILE_REASON_ERROR || errCode < 0) {
                        val msg = loadedApi.mpv_error_string(errCode) ?: "视频解码失败"
                        _state.update {
                            it.copy(
                                state = DesktopPlaybackState.ERROR,
                                errorMessage = "视频无法播放（$msg）",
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
                            _state.update { it.copy(positionMs = (posSec * 1000.0).toLong().coerceAtLeast(0L)) }
                        }
                        PROP_DURATION -> {
                            val durSec = LibMpvLoader.readPropertyDouble(loadedApi, mpv, "duration") ?: continue
                            _state.update { it.copy(durationMs = (durSec * 1000.0).toLong().coerceAtLeast(0L)) }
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
                        PROP_DWIDTH, PROP_DHEIGHT -> {
                            val w = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dwidth") ?: 0L).toInt().coerceAtLeast(0)
                            val h = (LibMpvLoader.readPropertyLong(loadedApi, mpv, "dheight") ?: 0L).toInt().coerceAtLeast(0)
                            if (w > 0 && h > 0) {
                                _state.update { it.copy(videoWidth = w, videoHeight = h) }
                                if (renderSignal.availablePermits() < 2) renderSignal.release()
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
        private const val PROP_DWIDTH = 4L
        private const val PROP_DHEIGHT = 5L
        private const val END_FILE_REASON_EOF = 0
        private const val END_FILE_REASON_ERROR = 4
        const val MAX_FRAME_WIDTH = 4096
        const val MAX_FRAME_HEIGHT = 2160
        const val MAX_FRAME_BYTES: Long = MAX_FRAME_WIDTH.toLong() * MAX_FRAME_HEIGHT.toLong() * 4L
    }
}
