package io.github.red060324.kirastream.desktop.macos

import com.sun.jna.Library
import com.sun.jna.Native
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

private interface MacOsLibC : Library {
    fun setlocale(category: Int, locale: String?): String?
}

/**
 * Resolves packaged or Gradle-staged macOS arm64 native libraries strictly by canonical absolute path
 * (never relying on `DYLD_LIBRARY_PATH` or `/opt/homebrew`) and provides idempotent `LC_NUMERIC="C"` init.
 */
class MacOsNativeMediaHost(
    private val nativeResourcesRoot: Path = resolveNativeResourcesRoot(),
) : DesktopNativeMediaHost {

    override val libmpvPath: Path = nativeResourcesRoot
        .resolve("libmpv")
        .resolve("libmpv.dylib")
        .toAbsolutePath()
        .normalize()

    override val avcodecPath: Path = nativeResourcesRoot
        .resolve("libmpv")
        .resolve("libavcodec.dylib")
        .toAbsolutePath()
        .normalize()

    val swiftCoreDylibPath: Path = nativeResourcesRoot
        .resolve("bridge")
        .resolve("libkira_swift_core.dylib")
        .toAbsolutePath()
        .normalize()

    val jniBridgeDylibPath: Path = nativeResourcesRoot
        .resolve("bridge")
        .resolve("libkira_jni_bridge.dylib")
        .toAbsolutePath()
        .normalize()

    override fun ensureCLocale() {
        val result = libC.setlocale(MACOS_LC_NUMERIC, "C")
        check(result == "C") { "Failed to set macOS LC_NUMERIC=C (got=$result)" }
    }

    fun currentCLocale(): String? = libC.setlocale(MACOS_LC_NUMERIC, null)

    companion object {
        // Verified against macOS SDK <locale.h>: LC_NUMERIC == 4
        const val MACOS_LC_NUMERIC: Int = 4

        private val libC: MacOsLibC by lazy {
            Native.load("c", MacOsLibC::class.java)
        }

        fun resolveNativeResourcesRoot(): Path {
            // 1. Packaged Compose Desktop jpackage resources directory (`compose.application.resources.dir`)
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { prop ->
                val p = Paths.get(prop).toAbsolutePath().normalize()
                if (Files.isDirectory(p.resolve("libmpv"))) return p
            }
            // 2. Gradle test/run staged native resources property
            System.getProperty("kirastream.macos.nativeResourcesDir")?.takeIf { it.isNotBlank() }?.let { prop ->
                val p = Paths.get(prop).toAbsolutePath().normalize()
                if (Files.isDirectory(p.resolve("libmpv"))) return p
            }
            // 3. Relative to running code source inside .app/Contents/app/resources
            val codeLoc = runCatching {
                Paths.get(MacOsNativeMediaHost::class.java.protectionDomain.codeSource.location.toURI())
            }.getOrNull()
            if (codeLoc != null) {
                var cur: Path? = codeLoc.parent
                repeat(4) {
                    val candidate = cur?.resolve("resources")
                    if (candidate != null && Files.isDirectory(candidate.resolve("libmpv"))) {
                        return candidate.toAbsolutePath().normalize()
                    }
                    cur = cur?.parent
                }
            }
            // 4. Local module build directory fallback during direct IDE runs
            val localBuild = Paths.get("build/macos-native-resources/macos-arm64").toAbsolutePath().normalize()
            if (Files.isDirectory(localBuild.resolve("libmpv"))) return localBuild
            return Paths.get("apps/android/desktop-macos/build/macos-native-resources/macos-arm64")
                .toAbsolutePath()
                .normalize()
        }
    }
}
