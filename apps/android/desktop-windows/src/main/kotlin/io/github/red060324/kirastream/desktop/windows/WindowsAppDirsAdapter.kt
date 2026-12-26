package io.github.red060324.kirastream.desktop.windows

import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Windows [DesktopAppDirsPort] following Microsoft Known Folders guidelines.
 *
 * Layout under `%LOCALAPPDATA%\KiraStream\` (NEVER roaming `%APPDATA%`):
 * - `appDataRoot = <baseRoot>\data` (protected USER_LIBRARY + OFFLINE_MEDIA, shared by MSI & portable ZIP)
 * - `cacheRoot   = <baseRoot>\cache` (disposable STREAM_CACHE + META_COVER_CACHE + sqlite-native + webview2)
 *
 * Resolution priority:
 * 1) Explicit [baseRootOverride] (for isolated tests)
 * 2) On Windows: `Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)` (auto CoTaskMemFree)
 * 3) Fallback: `LOCALAPPDATA` environment variable (NEVER `APPDATA`)
 * 4) Non-Windows dev fallback: `<user.home>/AppData/Local`
 */
class WindowsAppDirsAdapter(
    baseRootOverride: Path? = null,
    private val isWindowsHost: Boolean = isWindowsOs(),
    private val knownFolderResolver: () -> String? = {
        runCatching { Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData) }.getOrNull()
    },
    private val envLookup: (String) -> String? = { System.getenv(it) },
    private val userHomeProvider: () -> String = { System.getProperty("user.home").orEmpty() },
) : DesktopAppDirsPort {

    val baseRoot: Path = (baseRootOverride ?: resolveWindowsBaseRoot()).toAbsolutePath().normalize()

    override val appDataRoot: Path = baseRoot.resolve("data").toAbsolutePath().normalize()
    override val cacheRoot: Path = baseRoot.resolve("cache").toAbsolutePath().normalize()

    val lockFile: Path = baseRoot.resolve("app.lock")
    val wakeFile: Path = baseRoot.resolve("app.lock.wake")
    val webView2CacheRoot: Path = cacheRoot.resolve("webview2")

    private fun resolveWindowsBaseRoot(): Path {
        val localAppData = if (isWindowsHost) {
            knownFolderResolver()?.takeIf { it.isNotBlank() }
                ?: envLookup("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?: Paths.get(userHomeProvider(), "AppData", "Local").toString()
        } else {
            envLookup("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?: Paths.get(userHomeProvider(), "AppData", "Local").toString()
        }
        return Paths.get(localAppData, APP_DIR_NAME)
    }

    companion object {
        const val APP_DIR_NAME: String = "KiraStream"

        fun isWindowsOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
            osName.lowercase().contains("win")
    }
}
