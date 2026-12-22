package io.github.red060324.kirastream.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun appUpdater_comparesSemanticVersionsAndBuildsMainlandMirrorChain() {
        assertTrue(AppUpdater.isNewerVersion("1.3.1", "1.4.0"))
        assertTrue(AppUpdater.isNewerVersion("v1.4.0", "v1.4.1"))
        assertFalse(AppUpdater.isNewerVersion("1.4.0", "1.4.0"))
        assertFalse(AppUpdater.isNewerVersion("1.4.2", "1.4.0"))

        val apkUrl = AppUpdater.deriveDirectApkUrl("1.4.0", "https://github.com/red060324/kirastream/releases")
        assertEquals(
            "https://github.com/red060324/kirastream/releases/download/v1.4.0/KiraStream-v1.4.0.apk",
            apkUrl,
        )
        val mirrors = AppUpdater.buildMirrorCandidates(apkUrl, useMirror = true)
        assertEquals(3, mirrors.size)
        assertTrue(mirrors[0].startsWith("https://gh-proxy.org/"))
    }
}
