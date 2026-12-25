package io.github.red060324.kirastream.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import java.util.concurrent.TimeUnit

@Serializable
data class AppVersionResponseDto(
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val releaseUrl: String = "",
    val changelog: String = "",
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
        val changelog: String = "",
    ) : OtaUpdateState
    data class Error(val message: String) : OtaUpdateState
}

/**
 * Lightweight, permission-free app update checker.
 * Checks the backend version endpoint and hands off accelerated APK downloads directly
 * to the system browser so the app requires zero REQUEST_INSTALL_PACKAGES permissions.
 */
class AppUpdater(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    private val currentVersion: String = BuildConfig.VERSION_NAME,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<OtaUpdateState>(OtaUpdateState.Idle)
    val state: StateFlow<OtaUpdateState> = _state.asStateFlow()

    suspend fun checkForUpdates(apiBaseUrl: String, silentIfUpToDate: Boolean = false) {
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
                val current = normalizeVersion(currentVersion)
                val latest = normalizeVersion(dto.latestVersion)
                if (latest.isNotEmpty() && isNewerVersion(current, latest)) {
                    val rawUrl = dto.downloadUrl.ifBlank { dto.releaseUrl }
                    val apkUrl = deriveDirectApkUrl(latest, rawUrl)
                    val releasePage = deriveReleasePageUrl(latest, rawUrl)
                    _state.value = OtaUpdateState.UpdateAvailable(
                        currentVersion = current,
                        latestVersion = latest,
                        apkDownloadUrl = apkUrl,
                        releasePageUrl = releasePage,
                        changelog = dto.changelog.trim(),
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

    fun openDownloadInBrowser(context: Context, rawApkUrl: String, useMirror: Boolean = true) {
        val targetUrl = buildMirrorCandidates(rawApkUrl, useMirror).firstOrNull() ?: rawApkUrl
        openUrl(context, targetUrl)
        dismiss()
    }

    fun openReleasePageInBrowser(context: Context, releasePageUrl: String) {
        openUrl(context, releasePageUrl)
        dismiss()
    }

    private fun openUrl(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { err ->
                _state.value = OtaUpdateState.Error("未找到可用的系统浏览器：${err.message}")
            }
    }

    fun dismiss() {
        _state.value = OtaUpdateState.Idle
    }

    companion object {
        private val RELEASE_TAG_REGEX = Regex(
            "^https://github\\.com/red060324/kirastream/releases/(?:download|tag)/([^/?#]+)"
        )

        fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("android-v").removePrefix("v").trim()

        fun isNewerVersion(current: String, latest: String): Boolean {
            val cParts = normalizeVersion(current).split(".", "-").mapNotNull { it.toIntOrNull() }
            val lParts = normalizeVersion(latest).split(".", "-").mapNotNull { it.toIntOrNull() }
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
            val cleanVer = normalizeVersion(latestVersion)
            return "https://github.com/red060324/kirastream/releases/download/android-v$cleanVer/KiraStream-android-v$cleanVer.apk"
        }

        fun deriveReleasePageUrl(latestVersion: String, releaseUrl: String): String {
            val trimmed = releaseUrl.trim()
            val matchedTag = RELEASE_TAG_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            if (!matchedTag.isNullOrBlank()) {
                return "https://github.com/red060324/kirastream/releases/tag/$matchedTag"
            }
            val cleanVer = normalizeVersion(latestVersion)
            return "https://github.com/red060324/kirastream/releases/tag/android-v$cleanVer"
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
