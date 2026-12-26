package io.github.red060324.kirastream.desktop.windows

import com.sun.jna.Library
import com.sun.jna.Native
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Windows x64 [DesktopNativeMediaHost] resolving canonical absolute native binary paths
 * (anti-CWE-427: NEVER relies on implicit CWD or `%PATH%` DLL search) and idempotently
 * setting `LC_NUMERIC="C"` on both `ucrtbase` and `msvcrt` CRTs before `mpv_create()`.
 */
class WindowsNativeMediaHost(
    libmpvOverride: Path? = null,
    snifferExeOverride: Path? = null,
    private val isWindowsHost: Boolean = WindowsAppDirsAdapter.isWindowsOs(),
) : DesktopNativeMediaHost {

    private interface WinCrtLib : Library {
        fun setlocale(category: Int, locale: String?): String?
    }

    override val libmpvPath: Path = (libmpvOverride ?: resolveBundledBinary(
        propName = "kira.mpv.path",
        fileName = "libmpv-2.dll",
    )).toAbsolutePath().normalize()

    /**
     * Windows LGPL libmpv-2.dll statically links FFmpeg into a single DLL (no separate avcodec DLL).
     */
    override val avcodecPath: Path? = null

    val webView2SnifferPath: Path = (snifferExeOverride ?: resolveBundledBinary(
        propName = "kira.webview2.sniffer.path",
        fileName = "kira-webview2-sniffer.exe",
    )).toAbsolutePath().normalize()

    override fun ensureCLocale() {
        if (!isWindowsHost) return
        // Apply LC_NUMERIC="C" on both UCRT and MSVCRT so libmpv never parses decimal commas on non-US locales
        for (crtName in listOf("ucrtbase", "msvcrt")) {
            runCatching {
                val crt = Native.load(crtName, WinCrtLib::class.java)
                crt.setlocale(WINDOWS_LC_NUMERIC, "C")
            }
        }
    }

    fun isLibmpvAvailable(): Boolean = Files.isRegularFile(libmpvPath)

    fun isWebView2SnifferAvailable(): Boolean = Files.isRegularFile(webView2SnifferPath)

    companion object {
        // MSVC <locale.h> LC_NUMERIC = 4
        const val WINDOWS_LC_NUMERIC: Int = 4

        fun resolveBundledBinary(propName: String, fileName: String): Path {
            System.getProperty(propName)?.trim()?.takeIf { it.isNotBlank() }?.let { explicit ->
                return Paths.get(explicit).toAbsolutePath().normalize()
            }

            val candidates = mutableListOf<Path>()
            System.getProperty("compose.application.resources.dir")?.trim()?.takeIf { it.isNotBlank() }?.let { resDir ->
                val base = Paths.get(resDir)
                candidates.add(base.resolve("native").resolve(fileName))
                candidates.add(base.resolve(fileName))
            }
            System.getProperty("kirastream.windows.nativeResourcesDir")?.trim()?.takeIf { it.isNotBlank() }?.let { testRes ->
                candidates.add(Paths.get(testRes).resolve("native").resolve(fileName))
            }
            runCatching {
                val codeLoc = WindowsNativeMediaHost::class.java.protectionDomain?.codeSource?.location?.toURI()
                if (codeLoc != null) {
                    val jarParent = Paths.get(codeLoc).toAbsolutePath().normalize().parent
                    if (jarParent != null) {
                        candidates.add(jarParent.resolve("resources").resolve("native").resolve(fileName))
                        candidates.add(jarParent.resolve("native").resolve(fileName))
                        jarParent.parent?.let { appRoot ->
                            candidates.add(appRoot.resolve("app").resolve("resources").resolve("native").resolve(fileName))
                            candidates.add(appRoot.resolve("resources").resolve("native").resolve(fileName))
                            candidates.add(appRoot.resolve("native").resolve(fileName))
                        }
                    }
                }
            }

            for (candidate in candidates) {
                val norm = candidate.toAbsolutePath().normalize()
                if (Files.isRegularFile(norm)) {
                    return norm
                }
            }
            return candidates.firstOrNull()?.toAbsolutePath()?.normalize()
                ?: Paths.get(System.getProperty("java.io.tmpdir"), "kirastream-missing-native", fileName)
        }
    }
}
