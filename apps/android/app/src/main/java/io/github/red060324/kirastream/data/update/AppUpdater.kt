package io.github.red060324.kirastream.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.red060324.kirastream.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class AppVersionResponseDto(
    val latestVersion: String = "",
    val releaseUrl: String = "",
)

sealed interface OtaUpdateState {
    data object Idle : OtaUpdateState
    data object Checking : OtaUpdateState
    data class UpToDate(val currentVersion: String) : OtaUpdateState
    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val apkDownloadUrl: String,
        val releasePageUrl: String,
    ) : OtaUpdateState
    data class Downloading(val latestVersion: String, val progressPercent: Int) : OtaUpdateState
    data class ReadyToInstall(val latestVersion: String, val apkFile: File) : OtaUpdateState
    data class Error(val message: String) : OtaUpdateState
}

/**
 * In-app OTA update manager with Mainland China GitHub mirror failover and native
 * Android [FileProvider] package installation so users can upgrade in-place with 1 tap.
 */
class AppUpdater(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<OtaUpdateState>(OtaUpdateState.Idle)
    val state: StateFlow<OtaUpdateState> = _state.asStateFlow()

    suspend fun checkForUpdates(apiBaseUrl: String, silentIfUpToDate: Boolean = false) {
        if (_state.value is OtaUpdateState.Downloading) return
        if (!silentIfUpToDate) {
            _state.value = OtaUpdateState.Checking
        }

        withContext(Dispatchers.IO) {
            runCatching {
                val base = if (apiBaseUrl.endsWith("/")) apiBaseUrl else "$apiBaseUrl/"
                val req = Request.Builder()
                    .url("${base}api/v1/app/version")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("检查更新失败 (HTTP ${resp.code})")
                    val body = resp.body?.string().orEmpty()
                    json.decodeFromString<AppVersionResponseDto>(body)
                }
            }.onSuccess { dto ->
                val current = BuildConfig.VERSION_NAME.removePrefix("v").trim()
                val latest = dto.latestVersion.removePrefix("v").trim()
                if (latest.isNotEmpty() && isNewerVersion(current, latest)) {
                    val apkUrl = deriveDirectApkUrl(latest, dto.releaseUrl)
                    _state.value = OtaUpdateState.UpdateAvailable(
                        currentVersion = current,
                        latestVersion = latest,
                        apkDownloadUrl = apkUrl,
                        releasePageUrl = dto.releaseUrl.ifBlank {
                            "https://github.com/red060324/kirastream/releases/tag/v$latest"
                        },
                    )
                } else if (!silentIfUpToDate) {
                    _state.value = OtaUpdateState.UpToDate(current)
                }
            }.onFailure { err ->
                if (!silentIfUpToDate) {
                    _state.value = OtaUpdateState.Error(err.message ?: "无法连接更新服务")
                }
            }
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        latestVersion: String,
        rawApkUrl: String,
        useMirror: Boolean = true,
    ) {
        _state.value = OtaUpdateState.Downloading(latestVersion, 0)
        val candidates = buildMirrorCandidates(rawApkUrl, useMirror)

        val downloadedResult = withContext(Dispatchers.IO) {
            val outDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val destFile = File(outDir, "KiraStream-v$latestVersion.apk")
            var lastErr: Throwable? = null

            for (candidateUrl in candidates) {
                val attempt = runCatching {
                    val req = Request.Builder()
                        .url(candidateUrl)
                        .header("User-Agent", "KiraStream-Android/${BuildConfig.VERSION_NAME}")
                        .get()
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body ?: error("空安装包响应")
                        val totalBytes = body.contentLength()
                        val tmpFile = File(outDir, "downloading.apk.tmp")

                        body.byteStream().use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                val buf = ByteArray(16 * 1024)
                                var downloaded = 0L
                                var lastPercent = 0
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    output.write(buf, 0, read)
                                    downloaded += read
                                    if (totalBytes > 0L) {
                                        val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                        if (pct != lastPercent) {
                                            lastPercent = pct
                                            _state.value = OtaUpdateState.Downloading(latestVersion, pct)
                                        }
                                    }
                                }
                            }
                        }
                        if (tmpFile.length() < 200_000L) {
                            tmpFile.delete()
                            error("下载文件不完整")
                        }
                        if (destFile.exists()) destFile.delete()
                        if (!tmpFile.renameTo(destFile)) {
                            tmpFile.copyTo(destFile, overwrite = true)
                            tmpFile.delete()
                        }
                        destFile
                    }
                }
                if (attempt.isSuccess) {
                    return@withContext attempt
                } else {
                    lastErr = attempt.exceptionOrNull()
                }
            }
            Result.failure(lastErr ?: IllegalStateException("所有更新镜像均下载失败"))
        }

        downloadedResult
            .onSuccess { file ->
                _state.value = OtaUpdateState.ReadyToInstall(latestVersion, file)
                triggerInstallApk(context, file)
            }
            .onFailure { err ->
                _state.value = OtaUpdateState.Error("下载失败：${err.message}")
            }
    }

    fun triggerInstallApk(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    fun dismiss() {
        _state.value = OtaUpdateState.Idle
    }

    companion object {
        fun isNewerVersion(current: String, latest: String): Boolean {
            val cParts = current.removePrefix("v").split(".", "-").mapNotNull { it.toIntOrNull() }
            val lParts = latest.removePrefix("v").split(".", "-").mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(cParts.size, lParts.size)
            for (i in 0 until maxLen) {
                val c = cParts.getOrElse(i) { 0 }
                val l = lParts.getOrElse(i) { 0 }
                if (l > c) return true
                if (l < c) return false
            }
            return false
        }

        fun deriveDirectApkUrl(latestVersion: String, releaseUrl: String): String {
            val trimmed = releaseUrl.trim()
            if (trimmed.endsWith(".apk", ignoreCase = true)) {
                return trimmed
            }
            val cleanVer = latestVersion.removePrefix("v").trim()
            return "https://github.com/red060324/kirastream/releases/download/v$cleanVer/KiraStream-v$cleanVer.apk"
        }

        fun buildMirrorCandidates(rawUrl: String, useMirror: Boolean): List<String> {
            if (!useMirror || !rawUrl.startsWith("https://github.com/")) {
                return listOf(rawUrl)
            }
            return listOf(
                "https://gh-proxy.org/$rawUrl",
                "https://ghfast.top/$rawUrl",
                rawUrl,
            )
        }
    }
}
