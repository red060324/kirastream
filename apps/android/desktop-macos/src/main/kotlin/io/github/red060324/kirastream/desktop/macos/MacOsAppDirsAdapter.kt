package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import java.nio.file.Path
import java.nio.file.Paths

/**
 * macOS standard 2-root directory mapping:
 * - Protected persistent data (`USER_LIBRARY`, `OFFLINE_MEDIA`): `~/Library/Application Support/KiraStream`
 * - Disposable temporary caches (`STREAM_CACHE`, `META_COVER_CACHE`, `sqlite-native`): `~/Library/Caches/KiraStream`
 */
class MacOsAppDirsAdapter(
    userHome: Path = Paths.get(System.getProperty("user.home")),
    appFolderName: String = "KiraStream",
) : DesktopAppDirsPort {
    private val normalizedHome = userHome.toAbsolutePath().normalize()

    override val appDataRoot: Path = normalizedHome
        .resolve("Library")
        .resolve("Application Support")
        .resolve(appFolderName)

    override val cacheRoot: Path = normalizedHome
        .resolve("Library")
        .resolve("Caches")
        .resolve(appFolderName)
}
