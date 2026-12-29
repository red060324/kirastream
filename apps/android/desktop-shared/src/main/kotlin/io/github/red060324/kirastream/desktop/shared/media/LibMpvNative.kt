package io.github.red060324.kirastream.desktop.shared.media

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.DoubleByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface LibMpvApi : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_observe_property(ctx: Pointer, replyUserdata: Long, name: String, format: Int): Int
    fun mpv_command(ctx: Pointer, args: Array<String?>): Int
    fun mpv_command_async(ctx: Pointer, replyUserdata: Long, args: Array<String?>): Int
    fun mpv_wait_event(ctx: Pointer, timeout: Double): MpvEvent?
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_free(data: Pointer)
    fun mpv_terminate_destroy(ctx: Pointer)
    fun mpv_error_string(error: Int): String?

    fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: MpvRenderParam): Int
    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: MpvRenderUpdateFn?, callbackCtx: Pointer?)
    fun mpv_render_context_update(ctx: Pointer): Long
    fun mpv_render_context_get_info(ctx: Pointer, param: MpvRenderParam.ByValue): Int
    fun mpv_render_context_render(ctx: Pointer, params: MpvRenderParam): Int
    fun mpv_render_context_free(ctx: Pointer)
}

interface LibAvCodecApi : Library {
    fun avcodec_license(): String?
    fun avcodec_configuration(): String?
}

fun interface MpvRenderUpdateFn : Callback {
    fun invoke(cbCtx: Pointer?)
}

@Structure.FieldOrder("event_id", "error", "reply_userdata", "data")
open class MpvEvent : Structure() {
    @JvmField var event_id: Int = 0
    @JvmField var error: Int = 0
    @JvmField var reply_userdata: Long = 0L
    @JvmField var data: Pointer? = null
}

@Structure.FieldOrder("type", "data")
open class MpvRenderParam : Structure() {
    // get_info takes one struct by value. The other render functions take an array pointer.
    class ByValue : MpvRenderParam(), Structure.ByValue

    @JvmField var type: Int = 0
    @JvmField var data: Pointer? = null
}

data class LibMpvLicenseAudit(
    val mpvVersion: String,
    val ffmpegVersion: String,
    val mpvConfiguration: String,
    val avcodecLicense: String?,
    val avcodecConfiguration: String?,
    val isCompliant: Boolean,
    val failureReason: String? = null,
)

object LibMpvLoader {
    const val MPV_EVENT_NONE = 0
    const val MPV_EVENT_SHUTDOWN = 1
    const val MPV_EVENT_COMMAND_REPLY = 5
    const val MPV_EVENT_START_FILE = 6
    const val MPV_EVENT_END_FILE = 7
    const val MPV_EVENT_FILE_LOADED = 8
    const val MPV_EVENT_PLAYBACK_RESTART = 21
    const val MPV_EVENT_PROPERTY_CHANGE = 22

    const val MPV_FORMAT_STRING = 1
    const val MPV_FORMAT_FLAG = 3
    const val MPV_FORMAT_INT64 = 4
    const val MPV_FORMAT_DOUBLE = 5

    const val MPV_RENDER_PARAM_INVALID = 0
    const val MPV_RENDER_PARAM_API_TYPE = 1
    const val MPV_RENDER_PARAM_NEXT_FRAME_INFO = 11
    const val MPV_RENDER_FRAME_INFO_PRESENT = 1L
    const val MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 12
    const val MPV_RENDER_PARAM_SW_SIZE = 17
    const val MPV_RENDER_PARAM_SW_FORMAT = 18
    const val MPV_RENDER_PARAM_SW_STRIDE = 19
    const val MPV_RENDER_PARAM_SW_POINTER = 20
    const val MPV_RENDER_UPDATE_FRAME = 1L

    private val loadedApis = ConcurrentHashMap<String, LibMpvApi>()
    private val loadedAvCodecs = ConcurrentHashMap<String, LibAvCodecApi>()

    val activeMpvInstances = AtomicInteger(0)
    val activeRenderContexts = AtomicInteger(0)
    val activeOffHeapBuffers = AtomicInteger(0)

    fun load(host: DesktopNativeMediaHost): LibMpvApi {
        val canonical = host.libmpvPath.toAbsolutePath().normalize()
        check(Files.isRegularFile(canonical)) {
            "Native libmpv binary not found at canonical path: $canonical"
        }
        return loadedApis.computeIfAbsent(canonical.toString()) { path ->
            Native.load(path, LibMpvApi::class.java)
        }
    }

    fun loadAvCodec(host: DesktopNativeMediaHost): LibAvCodecApi? {
        val avPath = host.avcodecPath?.toAbsolutePath()?.normalize() ?: return null
        check(Files.isRegularFile(avPath)) {
            "Sibling FFmpeg avcodec binary not found at canonical path: $avPath"
        }
        return loadedAvCodecs.computeIfAbsent(avPath.toString()) { path ->
            Native.load(path, LibAvCodecApi::class.java)
        }
    }

    fun normalizeMpvLoadTarget(url: String): String {
        if (url.startsWith("file://", ignoreCase = true)) {
            return runCatching { Paths.get(URI(url)).toAbsolutePath().normalize().toString() }.getOrDefault(url)
        }
        return url
    }

    fun readPropertyString(api: LibMpvApi, handle: Pointer, name: String): String? {
        val ptr = api.mpv_get_property_string(handle, name) ?: return null
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            api.mpv_free(ptr)
        }
    }

    fun readPropertyDouble(api: LibMpvApi, handle: Pointer, name: String): Double? {
        val ref = DoubleByReference()
        val rc = api.mpv_get_property(handle, name, MPV_FORMAT_DOUBLE, ref.pointer)
        return if (rc >= 0) ref.value else null
    }

    fun readPropertyLong(api: LibMpvApi, handle: Pointer, name: String): Long? {
        val ref = LongByReference()
        val rc = api.mpv_get_property(handle, name, MPV_FORMAT_INT64, ref.pointer)
        return if (rc >= 0) ref.value else null
    }

    fun readPropertyFlag(api: LibMpvApi, handle: Pointer, name: String): Boolean? {
        val ref = IntByReference()
        val rc = api.mpv_get_property(handle, name, MPV_FORMAT_FLAG, ref.pointer)
        return if (rc >= 0) ref.value != 0 else null
    }

    fun setPropertyDouble(api: LibMpvApi, handle: Pointer, name: String, value: Double): Int {
        val ref = DoubleByReference(value)
        return api.mpv_set_property(handle, name, MPV_FORMAT_DOUBLE, ref.pointer)
    }

    fun setPropertyFlag(api: LibMpvApi, handle: Pointer, name: String, value: Boolean): Int {
        val ref = IntByReference(if (value) 1 else 0)
        return api.mpv_set_property(handle, name, MPV_FORMAT_FLAG, ref.pointer)
    }

    /**
     * Dual-side runtime LGPL compliance audit verifying BOTH:
     * 1) `mpv-configuration` contains `-Dgpl=false` and does NOT contain `-Dgpl=true`;
     * 2) When `host.avcodecPath != null`, `avcodec_license()` starts with `"LGPL"` and
     *    `avcodec_configuration()` contains ZERO `--enable-gpl` and ZERO `--enable-nonfree`.
     */
    fun auditLgplCompliance(host: DesktopNativeMediaHost): LibMpvLicenseAudit {
        host.ensureCLocale()
        val api = load(host)
        val mpv = api.mpv_create() ?: error("mpv_create() returned null")
        return try {
            api.mpv_set_option_string(mpv, "vo", "null")
            api.mpv_set_option_string(mpv, "ao", "null")
            api.mpv_set_option_string(mpv, "terminal", "no")
            val rc = api.mpv_initialize(mpv)
            check(rc >= 0) { "mpv_initialize failed during license audit: rc=$rc" }

            val mpvVer = readPropertyString(api, mpv, "mpv-version").orEmpty()
            val ffVer = readPropertyString(api, mpv, "ffmpeg-version").orEmpty()
            val mpvCfg = readPropertyString(api, mpv, "mpv-configuration").orEmpty()

            val avApi = loadAvCodec(host)
            val avLic = avApi?.avcodec_license()
            val avCfg = avApi?.avcodec_configuration()

            val failures = mutableListOf<String>()
            val hasExplicitNonGpl = mpvCfg.contains("-Dgpl=false") || mpvCfg.contains("--disable-gpl")
            if (!hasExplicitNonGpl) failures += "mpv-configuration missing -Dgpl=false/--disable-gpl"
            if (mpvCfg.contains("-Dgpl=true")) failures += "mpv-configuration contains -Dgpl=true"
            if (mpvCfg.contains("--enable-gpl")) failures += "mpv-configuration contains --enable-gpl"
            if (mpvCfg.contains("--enable-nonfree")) failures += "mpv-configuration contains --enable-nonfree"
            if (avApi != null) {
                if (avLic == null || !avLic.startsWith("LGPL", ignoreCase = true)) {
                    failures += "avcodec_license is not LGPL: $avLic"
                }
                if (avCfg != null && avCfg.contains("--enable-gpl")) {
                    failures += "avcodec_configuration contains --enable-gpl"
                }
                if (avCfg != null && avCfg.contains("--enable-nonfree")) {
                    failures += "avcodec_configuration contains --enable-nonfree"
                }
            }

            LibMpvLicenseAudit(
                mpvVersion = mpvVer,
                ffmpegVersion = ffVer,
                mpvConfiguration = mpvCfg,
                avcodecLicense = avLic,
                avcodecConfiguration = avCfg,
                isCompliant = failures.isEmpty(),
                failureReason = failures.takeIf { it.isNotEmpty() }?.joinToString("; "),
            )
        } finally {
            api.mpv_terminate_destroy(mpv)
        }
    }

    fun allocCString(value: String): Memory {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val mem = Memory((bytes.size + 1).toLong())
        mem.write(0, bytes, 0, bytes.size)
        mem.setByte(bytes.size.toLong(), 0)
        return mem
    }
}
