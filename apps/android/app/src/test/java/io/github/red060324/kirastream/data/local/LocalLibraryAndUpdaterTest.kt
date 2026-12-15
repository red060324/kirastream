package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.data.rule.KazumiHtmlExtractor
import io.github.red060324.kirastream.data.rule.M3u8LocalRewriter
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
import io.github.red060324.kirastream.data.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LocalLibraryAndUpdaterTest {

    @Test
    fun `LocalLibraryStore persists history, source memory, and favorites across reloads`() {
        val tmpDir = Files.createTempDirectory("kirastream_lib_test").toFile()
        try {
            val file = tmpDir.resolve("library.json")
            val store1 = LocalLibraryStore(file)

            store1.recordWatchProgress(
                bgmId = 400602L,
                title = "葬送的芙莉莲",
                coverUrl = "http://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg",
                episodeIndex = 3,
                episodeTitle = "第 4 话",
                positionMs = 450_000L,
                durationMs = 1_440_000L,
                ruleName = "测试源A",
                detailUrl = "https://example.org/anime/400602",
                roadIndex = 1,
            )
            store1.setFavoriteStatus(
                bgmId = 400602L,
                title = "葬送的芙莉莲",
                originalTitle = "葬送のフリーレン",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg",
                rating = 8.6,
                status = FavoriteStatus.WATCHING,
            )

            // Reload from disk in a fresh instance (simulating process restart or cache clear)
            val store2 = LocalLibraryStore(file)
            val rec = store2.getRecordForAnime(400602L)
            assertNotNull(rec)
            assertEquals("测试源A", rec?.ruleName)
            assertEquals(3, rec?.episodeIndex)
            assertEquals("https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg", rec?.coverUrl)
            assertEquals(FavoriteStatus.WATCHING, store2.getFavoriteStatus(400602L))
            assertEquals(1, store2.statsFlow.value.watchedBangumiCount)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `AppUpdater compares semantic versions and builds Mainland mirror chain`() {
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

    @Test
    fun `KazumiHtmlExtractor distinguishes player wrappers from direct streams and upgrades same-host https`() {
        val wrapperUrl = "https://pl.example.org/addons/aplyer/atom.php?key=0&url=https%3A%2F%2Fcdn.example.org%2F01%2Fplaylist.m3u8"
        assertFalse(KazumiHtmlExtractor.isDirectMediaStreamUrl(wrapperUrl))
        assertTrue(KazumiHtmlExtractor.isDirectMediaStreamUrl("https://cdn.example.org/01/playlist.m3u8?token=abc"))

        val upgraded = KazumiHtmlExtractor.resolveUrl("https://www.example.org", "http://www.example.org/detail/20220121")
        assertEquals("https://www.example.org/detail/20220121", upgraded)

        val candidates = RecommendedKazumiRules.deriveSearchCandidates("孤独摇滚！", "ぼっち・ざ・ろっく！")
        assertTrue(candidates.contains("孤独摇滚"))
    }

    @Test
    fun `M3u8LocalRewriter absolutizes relative segments and encryption keys for POST or Blob playlists`() {
        val rawM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x1234
            #EXTINF:5.527,
            000.jpg
            #EXTINF:5.922,
            /chunks/001.jpg
        """.trimIndent()

        val tmpDir = Files.createTempDirectory("kira_m3u8_test").toFile()
        try {
            val fileUri = M3u8LocalRewriter.writeLocalPlaylist(
                cacheRootDir = tmpDir,
                rawM3u8Body = rawM3u8,
                baseUrl = "https://cdn.example.org/hls/ep01/playlist.m3u8?token=xyz",
            )
            assertTrue(fileUri.startsWith("file:"))
            val written = java.io.File(java.net.URI(fileUri)).readText()
            assertTrue(written.contains("""URI="https://cdn.example.org/hls/ep01/enc.key""""))
            assertTrue(written.contains("https://cdn.example.org/hls/ep01/000.jpg"))
            assertTrue(written.contains("https://cdn.example.org/chunks/001.jpg"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
