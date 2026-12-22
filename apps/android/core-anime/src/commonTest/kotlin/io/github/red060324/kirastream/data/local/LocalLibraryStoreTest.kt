package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.randomUuid
import okio.FileSystem
import okio.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalLibraryStoreTest {
    private fun tempDir(prefix: String): Path {
        val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "${prefix}_${randomUuid()}"
        FileSystem.SYSTEM.createDirectories(dir)
        return dir
    }

    @Test
    fun localLibraryStore_persistsHistorySourceMemoryAndFavoritesAcrossReloads() {
        val tmpDir = tempDir("kirastream_lib_test")
        try {
            val file = tmpDir / "kirastream_library_v1.json"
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

            // Consecutive second overwrite to exercise atomicMove over an existing target file
            store1.recordWatchProgress(
                bgmId = 400602L,
                title = "葬送的芙莉莲",
                coverUrl = "http://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg",
                episodeIndex = 4,
                episodeTitle = "第 5 话",
                positionMs = 600_000L,
                durationMs = 1_440_000L,
                ruleName = "测试源A",
                detailUrl = "https://example.org/anime/400602",
                roadIndex = 1,
            )

            val store2 = LocalLibraryStore(file)
            val rec = store2.getRecordForAnime(400602L)
            assertNotNull(rec)
            assertEquals("测试源A", rec.ruleName)
            assertEquals(4, rec.episodeIndex)
            assertEquals(600_000L, rec.positionMs)
            assertEquals("https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg", rec.coverUrl)
            assertEquals(FavoriteStatus.WATCHING, store2.getFavoriteStatus(400602L))
            assertEquals(1, store2.statsFlow.value.watchedBangumiCount)
        } finally {
            FileSystem.SYSTEM.deleteRecursively(tmpDir)
        }
    }

    @Test
    fun localLibraryStore_loadsV1514GoldenJsonAndRecoversFromCorruptedJson() {
        val tmpDir = tempDir("kirastream_lib_golden")
        try {
            val file = tmpDir / "kirastream_library_v1.json"
            val goldenJson = """
                {
                  "history": [
                    {
                      "bgmId": 400602,
                      "title": "葬送的芙莉莲",
                      "coverUrl": "https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg",
                      "episodeIndex": 1,
                      "episodeTitle": "第02话",
                      "positionMs": 120000,
                      "durationMs": 1440000,
                      "updatedAtEpochMs": 1730000000000,
                      "ruleName": "LegacyRule",
                      "detailUrl": "https://example.org/400602",
                      "roadIndex": 0
                    }
                  ],
                  "favorites": [
                    {
                      "bgmId": 400602,
                      "title": "葬送的芙莉莲",
                      "originalTitle": "葬送のフリーレン",
                      "coverUrl": "https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg",
                      "rating": 8.6,
                      "status": "WATCHING",
                      "updatedAtEpochMs": 1730000000000
                    }
                  ]
                }
            """.trimIndent()
            FileSystem.SYSTEM.write(file) { writeUtf8(goldenJson) }

            val loaded = LocalLibraryStore(file)
            val rec = loaded.getRecordForAnime(400602L)
            assertNotNull(rec)
            assertEquals("LegacyRule", rec.ruleName)
            assertEquals(1730000000000L, rec.updatedAtEpochMs)
            assertEquals("https://proxy.redverse.top/img/pic/cover/l/13/c5/400602.jpg", rec.coverUrl)
            assertEquals(FavoriteStatus.WATCHING, loaded.getFavoriteStatus(400602L))

            // Corrupted JSON degrades cleanly to empty store without throwing
            val corruptFile = tmpDir / "corrupt.json"
            FileSystem.SYSTEM.write(corruptFile) { writeUtf8("{not-valid-json") }
            val fallback = LocalLibraryStore(corruptFile)
            assertTrue(fallback.historyFlow.value.isEmpty())
            assertTrue(fallback.favoritesFlow.value.isEmpty())
        } finally {
            FileSystem.SYSTEM.deleteRecursively(tmpDir)
        }
    }
}
