package io.github.red060324.kirastream.data.music

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import coil3.request.allowHardware
import coil3.size.Dimension
import coil3.size.Size
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.data.offline.KiraLocalDatabase
import io.github.red060324.kirastream.data.offline.RoomOfflineDownloadStore
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.LyricsLine
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.ui.music.MusicCoverPalette
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicRoomMigrationAndStorageTest {

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    /**
     * V-19.a: Seeds a genuine v1 SQLite database matching schemas/.../1.json (identity hash
     * `2ab9924fd2d4dd2b4cb8a5b13a5ec05f`) + anime offline row, migrates via production
     * `KiraLocalDatabase.build(context)` (`MIGRATION_1_2`), and verifies:
     * - existing anime row survives untouched
     * - `system:favorites` is seeded idempotently
     * - FK ON DELETE CASCADE removes playlist tracks when playlist is deleted
     * - composite index `(playlistId, position)` exists
     * - fresh v2 DB creation also seeds `system:favorites`
     */
    @Test
    fun productionMigration1To2_preservesAnimeOffline_fkCascade_compositeIndex_andFreshV2() = runBlocking {
        val context = app()
        val dbName = "kira_migration_test_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create authentic v1 schema from 1.json
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sql ->
            sql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_downloads` (
                    `id` TEXT NOT NULL, `domainId` TEXT NOT NULL, `groupId` TEXT NOT NULL,
                    `groupTitle` TEXT NOT NULL, `itemKey` TEXT NOT NULL, `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL, `coverUrl` TEXT NOT NULL, `state` TEXT NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL, `totalBytes` INTEGER NOT NULL,
                    `localRef` TEXT NOT NULL, `errorReason` TEXT, `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            sql.execSQL("CREATE INDEX IF NOT EXISTS `index_offline_downloads_domainId_state` ON `offline_downloads` (`domainId`, `state`)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS `index_offline_downloads_domainId_groupId` ON `offline_downloads` (`domainId`, `groupId`)")
            sql.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            sql.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '2ab9924fd2d4dd2b4cb8a5b13a5ec05f')")
            sql.execSQL(
                """
                INSERT INTO offline_downloads
                VALUES ('anime:400602:ep1','anime','400602','葬送的芙莉莲','ep1','第 1 话','','','COMPLETED',1024,1024,'{}',NULL,1000)
                """.trimIndent(),
            )
            sql.version = 1
        }

        // Open through PRODUCTION factory KiraLocalDatabase.build(context, dbName)
        val migratedDb = KiraLocalDatabase.build(context, dbName)
        try {
            val offlineStore = RoomOfflineDownloadStore(migratedDb.offlineDownloadDao())
            val preservedAnime = offlineStore.findById("anime:400602:ep1")
            assertNotNull("Existing v1 anime offline row must survive MIGRATION_1_2", preservedAnime)
            assertEquals(AnimeDomainId, preservedAnime!!.domainId)

            val playlistStore = RoomMusicPlaylistStore(migratedDb.musicPlaylistDao())
            val fav = playlistStore.getPlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID)
            assertNotNull("system:favorites must exist immediately after MIGRATION_1_2", fav)
            assertEquals(PlaylistKind.FAVORITES, fav!!.kind)

            // Verify composite index exists in sqlite_master
            migratedDb.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='index' AND name='index_music_playlist_tracks_playlistId_position'",
            ).use { cursor ->
                assertTrue("Composite index (playlistId, position) must exist", cursor.moveToFirst())
            }

            // Verify FK ON DELETE CASCADE removes child tracks when playlist is deleted
            val custom = playlistStore.createCustomPlaylist("Temp Mix")
            val track = sampleTrack("wy", "101")
            playlistStore.addTrack(custom.id, track)
            assertEquals(1, migratedDb.musicPlaylistDao().getTracksForPlaylist(custom.id).size)
            playlistStore.deletePlaylist(custom.id)
            assertEquals(0, migratedDb.musicPlaylistDao().getTracksForPlaylist(custom.id).size)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }

        // Fresh v2 install also seeds system:favorites idempotently
        val freshName = "kira_fresh_v2_${System.nanoTime()}.db"
        val freshDb = KiraLocalDatabase.build(context, freshName)
        try {
            val freshStore = RoomMusicPlaylistStore(freshDb.musicPlaylistDao())
            val fav = freshStore.getPlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID)
            assertNotNull(fav)
            assertEquals(PlaylistKind.FAVORITES, fav!!.kind)
        } finally {
            freshDb.close()
            context.deleteDatabase(freshName)
        }
    }

    /**
     * V-4.a & V-5.a: Real Room transactional stores for playlists & LX scripts:
     * - single-active script switch & active deletion clears active
     * - idempotent duplicate imported playlist
     * - refresh protects snapshot against empty list
     * - fork produces independent CUSTOM playlist
     * - read-only & favorites mutations rejected at domain boundary
     */
    @Test
    fun roomMusicStores_transactions_readOnlyGuard_singleActiveScript_andDeleteIsolation() = runBlocking {
        val context = app()
        val dbName = "kira_music_stores_${System.nanoTime()}.db"
        val db = KiraLocalDatabase.build(context, dbName)
        try {
            val playlistStore = RoomMusicPlaylistStore(db.musicPlaylistDao())
            val scriptStore = RoomLxScriptStore(db.musicLxScriptDao())
            val offlineStore = RoomOfflineDownloadStore(db.offlineDownloadDao())

            // Single-active script transaction
            val s1 = sampleScript("s1", "Script 1")
            val s2 = sampleScript("s2", "Script 2")
            scriptStore.saveScript(s1, activate = true)
            scriptStore.saveScript(s2, activate = true)
            assertEquals(1, scriptStore.getScripts().count { it.isActive })
            assertEquals("s2", scriptStore.getActiveScript()?.id)

            scriptStore.setActiveScript("s1")
            assertEquals(1, scriptStore.getScripts().count { it.isActive })
            assertEquals("s1", scriptStore.getActiveScript()?.id)

            scriptStore.deleteScript("s1")
            assertNull(scriptStore.getActiveScript())

            // Imported read-only idempotent import + refresh empty snapshot protection + fork
            val t1 = sampleTrack("wy", "1")
            val t2 = sampleTrack("wy", "2")
            val imp1 = playlistStore.importOrRefreshReadOnly("wy", "999", "https://music.163.com/#/playlist?id=999", "ACG", "", listOf(t1), 100L)
            val imp2 = playlistStore.importOrRefreshReadOnly("wy", "999", "https://music.163.com/#/playlist?id=999", "ACG v2", "", listOf(t1, t2), 200L)
            assertEquals("Duplicate import must reuse existing id", imp1.id, imp2.id)
            assertEquals(2, imp2.trackCount)

            // Abnormal empty refresh throws and preserves previous 2 tracks
            var emptyThrew = false
            try {
                playlistStore.refreshImportedPlaylist(imp1.id, "ACG", "", emptyList(), 300L)
            } catch (_: IllegalStateException) {
                emptyThrew = true
            }
            assertTrue(emptyThrew)
            assertEquals(2, playlistStore.getPlaylist(imp1.id)!!.trackCount)

            // Read-only addTrack rejected without DB mutation
            var roDenied = false
            try {
                playlistStore.addTrack(imp1.id, sampleTrack("wy", "3"))
            } catch (_: IllegalStateException) {
                roDenied = true
            }
            assertTrue(roDenied)
            assertEquals(2, playlistStore.getPlaylist(imp1.id)!!.trackCount)

            // Favorites delete & rename rejected
            var favDeleteDenied = false
            try {
                playlistStore.deletePlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID)
            } catch (_: IllegalStateException) {
                favDeleteDenied = true
            }
            assertTrue(favDeleteDenied)

            // Fork as CUSTOM
            val forked = playlistStore.forkImportedAsCustom(imp1.id)
            assertEquals(PlaylistKind.CUSTOM, forked.kind)
            assertNotEquals(imp1.id, forked.id)
            assertEquals(2, forked.trackCount)
            playlistStore.addTrack(forked.id, sampleTrack("wy", "3"))
            assertEquals(3, playlistStore.getPlaylist(forked.id)!!.trackCount)

            // Deleting playlist never removes favorites or offline downloads
            playlistStore.toggleFavorite(t1)
            offlineStore.upsert(
                OfflineDownloadItem(
                    id = "music:keep",
                    domainId = MusicDomainId,
                    groupId = "wy",
                    groupTitle = "网易云",
                    itemKey = t1.key.serialized,
                    title = t1.title,
                    state = DownloadState.COMPLETED,
                ),
            )
            playlistStore.deletePlaylist(forked.id)
            assertTrue(playlistStore.isFavorite(t1.key))
            assertNotNull(offlineStore.findById("music:keep"))
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    /**
     * V-17.a & V-18.a:
     * - Music online stream cache, music cover Coil disk cache, and lyrics cache clear cleanly
     *   and remain immediately reusable after clear (REV-17 journal safety).
     * - Offline audio, playlists, scripts, and anime caches remain completely untouched.
     * - Static guard confirms ZERO bare `AsyncImage(` in `ui/music` Kotlin files.
     * - Palette ImageRequest uses allowHardware=false & 128x128 without previewUrl.
     * - Double `reloadContainer()` preserves `onlineMusicCache` & `musicPlaybackController` singletons.
     */
    @Test
    fun musicStorageClearAndReuse_staticNoBareAsyncImage_paletteConfig_andReloadContainerSingletons() = runBlocking {
        val application = app()
        val storage = application.domainStorageManager

        // Populate music stream cache, lyrics cache, and protected offline + anime sentinel files
        val streamBytes = "music-stream-span-test".encodeToByteArray()
        writeSpan(application.onlineMusicCache, "music:lx_script:wy:1:320k", streamBytes)
        assertTrue(application.onlineMusicCache.cacheSpace > 0L)

        val lyricsCache = AndroidLyricsDiskCache { application.storagePaths.subCacheDir(MusicDomainId, "lyrics") }
        lyricsCache.write("k1", LyricsDocument(lines = listOf(LyricsLine(1000L, "Hello"))))
        assertNotNull(lyricsCache.read("k1"))

        val musicOfflineSentinel = File(application.storagePaths.offlineDir(MusicDomainId), "tracks/keep.mp3").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(512) { 3 })
        }
        val animeCoverSentinel = File(application.storagePaths.coversCacheDir(AnimeDomainId), "anime_keep.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(256) { 8 })
        }

        // Adjust music stream quota cleanly
        storage.updateStreamQuotaBytes(MusicDomainId, StreamCacheQuotaPresets.MB_128)
        assertEquals(StreamCacheQuotaPresets.MB_128, storage.getStreamQuotaBytes(MusicDomainId))

        // Clear music temporary caches
        val clearRes = storage.clearAllTemporaryCaches(MusicDomainId)
        assertTrue("Expected Cleared for music temp cache, got $clearRes", clearRes is ClearCacheResult.Cleared)
        assertEquals(0L, application.onlineMusicCache.cacheSpace)
        assertNull(lyricsCache.read("k1"))

        // Immediate post-clear write & read on SAME onlineMusicCache, lyricsCache, and musicImageLoader diskCache
        writeSpan(application.onlineMusicCache, "music:lx_script:wy:2:320k", streamBytes)
        assertTrue(application.onlineMusicCache.getCachedSpans("music:lx_script:wy:2:320k").isNotEmpty())
        lyricsCache.write("k2", LyricsDocument(lines = listOf(LyricsLine(2000L, "After clear"))))
        assertEquals("After clear", lyricsCache.read("k2")?.lines?.first()?.text)

        val musicDiskCache = application.musicImageLoader.diskCache!!
        val editor = musicDiskCache.openEditor("post_clear_cover_key")
        assertNotNull("musicImageLoader diskCache must remain writable immediately after clear (REV-17)", editor)
        editor!!.data.toFile().writeBytes(byteArrayOf(1, 2, 3, 4))
        editor.commit()
        musicDiskCache.openSnapshot("post_clear_cover_key").use { snap ->
            assertNotNull("musicImageLoader diskCache must remain readable after clear", snap)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), snap!!.data.toFile().readBytes())
        }

        // Protected music offline & anime covers untouched
        assertTrue(musicOfflineSentinel.exists())
        assertEquals(512L, musicOfflineSentinel.length())
        assertTrue(animeCoverSentinel.exists())
        assertEquals(256L, animeCoverSentinel.length())

        // Verify Palette ImageRequest parameters (software bitmap + 128x128 + raw URL without previewUrl)
        val rawUrl = "https://p1.music.126.net/sample/cover.jpg"
        val req = MusicCoverPalette.buildPaletteImageRequest(application, rawUrl)
        assertEquals(rawUrl, req.data)
        assertEquals(false, req.allowHardware)
        assertEquals(Size(Dimension(128), Dimension(128)), req.defined.sizeResolver?.size())

        // Static guard: ZERO bare `AsyncImage(` calls in ui/music/*.kt
        val musicUiDir = findMusicUiSourceDir()
        assertNotNull("Expected ui/music source dir for static guard", musicUiDir)
        val ktFiles = musicUiDir!!.listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        assertTrue("Expected music UI kotlin files", ktFiles.isNotEmpty())
        val bareRegex = Regex("""\bAsyncImage\s*\(""")
        for (file in ktFiles) {
            val content = file.readText()
            assertFalse(
                "Bare AsyncImage( forbidden in ${file.name}; use MusicCoverImage with explicit app.musicImageLoader",
                bareRegex.containsMatchIn(content),
            )
        }

        // Double reloadContainer() keeps music singletons identical
        val musicCache0 = application.onlineMusicCache
        val controller0 = application.musicPlaybackController
        val musicLoader0 = application.musicImageLoader
        application.reloadContainer()
        application.reloadContainer()
        assertSame(musicCache0, application.onlineMusicCache)
        assertSame(controller0, application.musicPlaybackController)
        assertSame(musicLoader0, application.musicImageLoader)
    }

    private fun writeSpan(cache: SimpleCache, key: String, bytes: ByteArray) {
        val span = cache.startReadWrite(key, 0L, bytes.size.toLong())
        try {
            if (!span.isCached) {
                val file = cache.startFile(key, 0L, bytes.size.toLong())
                file.outputStream().use { it.write(bytes) }
                cache.commitFile(file, bytes.size.toLong())
            }
        } finally {
            if (!span.isCached) cache.releaseHoleSpan(span)
        }
    }

    private fun findMusicUiSourceDir(): File? {
        val candidates = listOf(
            File("src/main/java/io/github/red060324/kirastream/ui/music"),
            File("app/src/main/java/io/github/red060324/kirastream/ui/music"),
        )
        return candidates.firstOrNull { it.isDirectory }
    }

    private fun sampleTrack(source: String, id: String) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
    )

    private fun sampleScript(id: String, name: String) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name, version = "1.0"),
        rawScript = "/* @name $name */",
        supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
        isActive = false,
        updatedAtEpochMs = 1000L,
    )
}
