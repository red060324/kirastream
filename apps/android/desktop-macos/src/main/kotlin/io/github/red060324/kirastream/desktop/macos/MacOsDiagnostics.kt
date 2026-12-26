package io.github.red060324.kirastream.desktop.macos

import com.dokar.quickjs.QuickJs
import io.github.red060324.kirastream.desktop.shared.media.LibMpvLoader
import io.github.red060324.kirastream.desktop.shared.storage.DesktopLocalDatabase
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.charset.Charset
import java.nio.file.Files
import javax.net.ssl.SSLContext

data class MacOsDiagnosticsReport(
    val bridgeLoaded: Boolean,
    val bridgeVersion: Int,
    val libmpvCanonicalPath: String,
    val avcodecCanonicalPath: String,
    val mpvVersion: String,
    val ffmpegVersion: String,
    val avcodecLicense: String?,
    val lgplCompliant: Boolean,
    val quickJsEvalResult: Int,
    val sqliteUserVersion: Int,
    val sqliteForeignKeysEnabled: Boolean,
    val gbkCharsetAvailable: Boolean,
    val tlsContextAvailable: Boolean,
    val error: String? = null,
) {
    val allPassed: Boolean
        get() = error == null &&
            bridgeLoaded &&
            bridgeVersion >= 1 &&
            lgplCompliant &&
            quickJsEvalResult == 42 &&
            sqliteUserVersion == DesktopLocalDatabase.CURRENT_SCHEMA_VERSION &&
            sqliteForeignKeysEnabled &&
            gbkCharsetAvailable &&
            tlsContextAvailable
}

/**
 * Formal read-only production diagnostics runner invoked via `KiraStream --diagnostics`.
 * Verifies slim Swift/JNI bridge, canonical LGPL libmpv/libavcodec loading & dual-side
 * non-GPL compliance, native QuickJS execution, sqlite-jdbc extraction into isolated cache
 * (safe from read-only mounted `.dmg` volumes), GBK charset (`jdk.charsets`), and TLS (`jdk.crypto.ec`).
 */
object MacOsDiagnostics {

    fun run(
        nativeHost: MacOsNativeMediaHost = MacOsNativeMediaHost(),
        appDirs: MacOsAppDirsAdapter = MacOsAppDirsAdapter(),
    ): MacOsDiagnosticsReport {
        var tempDir: java.nio.file.Path? = null
        return try {
            // 1. Slim Swift/JNI bridge load + async AppKit ping + clean release
            val nowPlaying = MacOsNowPlayingAdapter(nativeHost)
            val bridgeVersion = try {
                nowPlaying.pingAppKitMainThreadAsync()
                nowPlaying.bridgeVersion()
            } finally {
                nowPlaying.clear(flushTimeoutMs = 50L)
                nowPlaying.release()
            }

            // 2. Canonical libmpv + avcodec dual-side LGPL audit
            val audit = LibMpvLoader.auditLgplCompliance(nativeHost)

            // 3. Native QuickJS execution check
            val qjsResult = runBlocking {
                QuickJs.create(Dispatchers.IO).use { qjs ->
                    (qjs.evaluate<Any?>("21 * 2") as Number).toInt()
                }
            }

            // 4. sqlite-jdbc extraction into isolated cache dir (read-only .dmg safe) + WAL + FK check
            val basePaths = DesktopStoragePaths(appDirs)
            Files.createDirectories(basePaths.sqliteNativeDir)
            tempDir = Files.createTempDirectory(basePaths.sqliteNativeDir, "diag-db-")
            val diagDbPath = tempDir.resolve("diag_kira.db")
            val (userVer, fkOn) = DesktopLocalDatabase(
                dbFile = diagDbPath,
                sqliteTmpDir = basePaths.sqliteNativeDir,
            ).use { db ->
                db.currentUserVersion() to db.isForeignKeysEnabled()
            }

            // 5. jlink runtime module checks: jdk.charsets (GBK) & jdk.crypto.ec (TLS SSLContext)
            val gbkOk = Charset.forName("GBK").name().isNotBlank()
            val tlsOk = SSLContext.getDefault().protocol.isNotBlank()

            MacOsDiagnosticsReport(
                bridgeLoaded = true,
                bridgeVersion = bridgeVersion,
                libmpvCanonicalPath = nativeHost.libmpvPath.toRealPath().toString(),
                avcodecCanonicalPath = nativeHost.avcodecPath.toRealPath().toString(),
                mpvVersion = audit.mpvVersion,
                ffmpegVersion = audit.ffmpegVersion,
                avcodecLicense = audit.avcodecLicense,
                lgplCompliant = audit.isCompliant,
                quickJsEvalResult = qjsResult,
                sqliteUserVersion = userVer,
                sqliteForeignKeysEnabled = fkOn,
                gbkCharsetAvailable = gbkOk,
                tlsContextAvailable = tlsOk,
                error = audit.failureReason,
            )
        } catch (t: Throwable) {
            MacOsDiagnosticsReport(
                bridgeLoaded = false,
                bridgeVersion = 0,
                libmpvCanonicalPath = nativeHost.libmpvPath.toString(),
                avcodecCanonicalPath = nativeHost.avcodecPath.toString(),
                mpvVersion = "",
                ffmpegVersion = "",
                avcodecLicense = null,
                lgplCompliant = false,
                quickJsEvalResult = 0,
                sqliteUserVersion = 0,
                sqliteForeignKeysEnabled = false,
                gbkCharsetAvailable = false,
                tlsContextAvailable = false,
                error = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            tempDir?.toFile()?.deleteRecursively()
        }
    }

    fun formatReport(report: MacOsDiagnosticsReport): String = buildString {
        appendLine("KIRA_DIAGNOSTICS_PASSED=${report.allPassed}")
        appendLine("BRIDGE_LOADED=${report.bridgeLoaded}")
        appendLine("BRIDGE_VERSION=${report.bridgeVersion}")
        appendLine("LIBMPV_PATH=${report.libmpvCanonicalPath}")
        appendLine("AVCODEC_PATH=${report.avcodecCanonicalPath}")
        appendLine("MPV_VERSION=${report.mpvVersion}")
        appendLine("FFMPEG_VERSION=${report.ffmpegVersion}")
        appendLine("AVCODEC_LICENSE=${report.avcodecLicense ?: ""}")
        appendLine("LGPL_COMPLIANT=${report.lgplCompliant}")
        appendLine("QUICKJS_EVAL=${report.quickJsEvalResult}")
        appendLine("SQLITE_USER_VERSION=${report.sqliteUserVersion}")
        appendLine("SQLITE_FK_ON=${report.sqliteForeignKeysEnabled}")
        appendLine("GBK_CHARSET_OK=${report.gbkCharsetAvailable}")
        appendLine("TLS_CONTEXT_OK=${report.tlsContextAvailable}")
        if (report.error != null) {
            appendLine("ERROR=${report.error}")
        }
    }
}
