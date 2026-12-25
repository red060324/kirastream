package io.github.red060324.kirastream.data.update

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    private fun mockUpdater(currentVersion: String, responseBody: String): AppUpdater {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return AppUpdater(httpClient = client, currentVersion = currentVersion)
    }

    @Test
    fun appUpdater_comparesSemanticVersionsAndNormalizesAndroidPrefix() {
        assertTrue(AppUpdater.isNewerVersion("1.3.1", "1.4.0"))
        assertTrue(AppUpdater.isNewerVersion("v1.4.0", "v1.4.1"))
        assertTrue(AppUpdater.isNewerVersion("1.8.0", "android-v1.8.1"))
        assertFalse(AppUpdater.isNewerVersion("1.4.0", "1.4.0"))
        assertFalse(AppUpdater.isNewerVersion("1.4.2", "1.4.0"))
        assertFalse(AppUpdater.isNewerVersion("2.0.0", "android-v1.8.1"))
        assertFalse(AppUpdater.isNewerVersion("android-v1.8.1", "1.8.1"))
    }

    @Test
    fun appUpdater_derivesDirectApkReleasePageAndMirrorChain() {
        val directApk = "https://github.com/red060324/kirastream/releases/download/android-v1.8.1/KiraStream-android-v1.8.1.apk"
        assertEquals(directApk, AppUpdater.deriveDirectApkUrl("1.8.1", directApk))
        assertEquals(
            "https://github.com/red060324/kirastream/releases/tag/android-v1.8.1",
            AppUpdater.deriveReleasePageUrl("1.8.1", directApk),
        )
        assertEquals(
            "https://github.com/red060324/kirastream/releases/tag/android-v1.8.1",
            AppUpdater.deriveReleasePageUrl("1.8.1", "$directApk?token=1#top"),
        )
        assertEquals(
            "https://github.com/red060324/kirastream/releases/tag/v1.8.0",
            AppUpdater.deriveReleasePageUrl("1.8.0", "https://github.com/red060324/kirastream/releases/tag/v1.8.0?ref=ota"),
        )

        val fallbackApk = AppUpdater.deriveDirectApkUrl("android-v1.8.1", "https://github.com/red060324/kirastream/releases")
        assertEquals(directApk, fallbackApk)
        assertEquals(
            "https://github.com/red060324/kirastream/releases/tag/android-v1.8.1",
            AppUpdater.deriveReleasePageUrl("android-v1.8.1", "https://github.com/red060324/kirastream/releases"),
        )

        val mirrors = AppUpdater.buildMirrorCandidates(directApk, useMirror = true)
        assertEquals(3, mirrors.size)
        assertTrue(mirrors[0].startsWith("https://gh-proxy.org/"))
        assertEquals(directApk, mirrors[2])
    }

    @Test
    fun appUpdater_checkForUpdates_parsesDirectAndroidPrefixedUrlAndTransitionLegacyTag() = runTest {
        val directApk = "https://github.com/red060324/kirastream/releases/download/android-v1.8.1/KiraStream-android-v1.8.1.apk"
        val updaterNew = mockUpdater(
            currentVersion = "1.5.11",
            responseBody = """{"latestVersion":"android-v1.8.1","downloadUrl":"$directApk","changelog":"切换平台前缀"}""",
        )
        updaterNew.checkForUpdates("https://api.example.com")
        val stateNew = updaterNew.state.value as OtaUpdateState.UpdateAvailable
        assertEquals("1.5.11", stateNew.currentVersion)
        assertEquals("1.8.1", stateNew.latestVersion)
        assertEquals(directApk, stateNew.apkDownloadUrl)
        assertEquals("https://github.com/red060324/kirastream/releases/tag/android-v1.8.1", stateNew.releasePageUrl)
        assertEquals("切换平台前缀", stateNew.changelog)

        val updaterLegacy = mockUpdater(
            currentVersion = "1.5.11",
            responseBody = """{"latestVersion":"1.8.0","downloadUrl":"https://github.com/red060324/kirastream/releases/tag/v1.8.0","changelog":"过渡版本"}""",
        )
        updaterLegacy.checkForUpdates("https://api.example.com")
        val stateLegacy = updaterLegacy.state.value as OtaUpdateState.UpdateAvailable
        assertEquals("1.8.0", stateLegacy.latestVersion)
        assertEquals(
            "https://github.com/red060324/kirastream/releases/tag/v1.8.0",
            stateLegacy.releasePageUrl,
        )
    }
}
