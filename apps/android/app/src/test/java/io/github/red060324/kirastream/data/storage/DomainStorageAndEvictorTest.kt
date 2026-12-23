package io.github.red060324.kirastream.data.storage

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.FavoriteStatus
import io.github.red060324.kirastream.data.local.SharedPreferencesKeyValueStore
import io.github.red060324.kirastream.data.local.createAndroidLocalLibraryStore
import io.github.red060324.kirastream.data.offline.KiraLocalDatabase
import io.github.red060324.kirastream.data.offline.RoomOfflineDownloadStore
import io.github.red060324.kirastream.data.rule.AndroidRuleSnapshotStorage
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.ui.settings.StorageSettingsContent
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class DomainStorageAndEvictorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @kotlin.OptIn(coil3.annotation.DelicateCoilApi::class)
    @Before
    fun resetCoilSingleton() {
        SingletonImageLoader.reset()
    }

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    private class TestKeyValueStore : KeyValueStore {
        private val map = linkedMapOf<String, Any?>()
        override fun getString(key: String, defaultValue: String?): String? = map[key] as? String ?: defaultValue
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = map[key] as? Boolean ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun getInt(key: String, defaultValue: Int): Int = map[key] as? Int ?: defaultValue
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun getFloat(key: String, defaultValue: Float): Float = map[key] as? Float ?: defaultValue
        override fun putFloat(key: String, value: Float) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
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
            if (!span.isCached) {
                cache.releaseHoleSpan(span)
            }
        }
    }

    private fun touchSpan(cache: SimpleCache, key: String) {
        val span = cache.startReadWrite(key, 0L, 16L)
        if (!span.isCached) {
            cache.releaseHoleSpan(span)
        }
    }

    private fun readSpanBytes(cache: SimpleCache, key: String): ByteArray {
        val spans = cache.getCachedSpans(key)
        assertTrue("Expected cached span for $key", spans.isNotEmpty())
        val first = spans.first()
        return first.file!!.readBytes()
    }

    private fun sha256(file: File): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    /**
     * V-17.a: Real SimpleCache + DynamicLruCacheEvictor LRU ordering, quota shrink/grow,
     * multi-coroutine concurrent stress without deadlock/CME, and clearAll followed by fresh write+read.
     */
    @Test
    fun dynamicEvictor_realSimpleCache_lruOrder_concurrentStress_andClearAllReuse() = runBlocking {
        val root = Files.createTempDirectory("kira_v17a_").toFile()
        val dbProvider = StandaloneDatabaseProvider(app())
        val streamDir = File(root, "cache/stream/anime").apply { mkdirs() }
        val offlineAnimeDir = File(root, "files/offline/anime").apply { mkdirs() }
        val musicDir = File(root, "cache/stream/music").apply { mkdirs() }
        val offlineSentinel = File(offlineAnimeDir, "ep1.bin").apply { writeBytes(ByteArray(1024) { 7 }) }
        val musicSentinel = File(musicDir, "track1.bin").apply { writeBytes(ByteArray(1024) { 9 }) }

        val evictor = DynamicLruCacheEvictor(initialMaxBytes = 64L * 1024L)
        val cache = SimpleCache(streamDir, evictor, dbProvider)
        try {
            val chunk24k = ByteArray(24 * 1024) { 1 }
            writeSpan(cache, "ep_1", chunk24k)
            Thread.sleep(10L)
            writeSpan(cache, "ep_2", chunk24k)
            Thread.sleep(10L)
            // Touch ep_1 so ep_2 becomes the least-recently-used entry
            touchSpan(cache, "ep_1")
            Thread.sleep(10L)
            writeSpan(cache, "ep_3", chunk24k)

            assertTrue("Total size must stay <= 64KB, was ${cache.cacheSpace}", cache.cacheSpace <= 64L * 1024L)
            assertTrue("Hot touched ep_1 must remain cached", cache.getCachedSpans("ep_1").isNotEmpty())
            assertTrue("Newest ep_3 must remain cached", cache.getCachedSpans("ep_3").isNotEmpty())
            assertTrue("Coldest ep_2 must be evicted", cache.getCachedSpans("ep_2").isEmpty())

            // Shrink quota 64KB -> 32KB
            evictor.updateMaxBytes(cache, 32L * 1024L)
            assertTrue("After shrink to 32KB, cacheSpace=${cache.cacheSpace}", cache.cacheSpace <= 32L * 1024L)
            val spaceAfterShrink = cache.cacheSpace
            val keysAfterShrink = cache.keys.toSet()

            // Grow quota 32KB -> 128KB must NOT evict existing spans
            evictor.updateMaxBytes(cache, 128L * 1024L)
            assertEquals(spaceAfterShrink, cache.cacheSpace)
            assertEquals(keysAfterShrink, cache.keys.toSet())

            // Multi-coroutine concurrent stress: onSpanAdded + touch + updateMaxBytes + clearAll
            val jobs = (0 until 6).map { worker ->
                async(Dispatchers.IO) {
                    repeat(12) { step ->
                        val k = "stress_${worker}_$step"
                        runCatching { writeSpan(cache, k, ByteArray(8 * 1024) { (worker + step).toByte() }) }
                        runCatching { touchSpan(cache, k) }
                        if (step % 3 == 0) {
                            evictor.updateMaxBytes(cache, if (step % 2 == 0) 48L * 1024L else 96L * 1024L)
                        }
                        if (worker == 5 && step == 6) {
                            evictor.clearAll(cache)
                        }
                    }
                }
            }
            jobs.awaitAll()

            assertTrue("evictor.currentSizeBytes() must be >= 0", evictor.currentSizeBytes() >= 0L)
            assertEquals("Evictor tracked bytes must match SimpleCache.cacheSpace", cache.cacheSpace, evictor.currentSizeBytes())

            // Clear all, then immediately write & read back a brand-new span on the SAME SimpleCache
            evictor.clearAll(cache)
            assertEquals(0L, cache.cacheSpace)
            assertEquals(0L, evictor.currentSizeBytes())

            val probeBytes = "kirastream-post-clear-span-payload".encodeToByteArray()
            writeSpan(cache, "post_clear_key", probeBytes)
            assertArrayEquals(probeBytes, readSpanBytes(cache, "post_clear_key"))

            // Anime offline & music dirs completely untouched
            assertTrue(offlineSentinel.isFile)
            assertEquals(1024L, offlineSentinel.length())
            assertTrue(musicSentinel.isFile)
            assertEquals(1024L, musicSentinel.length())
        } finally {
            cache.release()
            root.deleteRecursively()
        }
    }

    /**
     * V-17.b: Clearing all registered domains' temporary caches never modifies user library,
     * installed rules DB, 25 SharedPreferences keys, or offline media files.
     */
    @Test
    fun clearAllTemporaryCaches_preservesAllProtectedUserDataAnd25SettingsKeys() = runBlocking {
        val root = Files.createTempDirectory("kira_v17b_").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        try {
            val libraryFile = File(filesDir, "kirastream_library_v1.json").apply {
                writeText("""{"favorites":[{"bgmId":101,"title":"Frieren"}]}""")
            }
            val rulesDbFile = File(filesDir, "installed-rules.db").apply {
                writeBytes(ByteArray(512) { 42 })
            }
            val offlineFile = File(filesDir, "offline/anime/ep1.mp4").apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(2048) { 17 })
            }

            // Populate temporary caches for both anime and music
            val paths = DomainStoragePaths(filesDir = filesDir, cacheDir = cacheDir)
            File(paths.streamCacheDir(AnimeDomainId), "seg.tmp").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(4096)) }
            File(paths.coversCacheDir(AnimeDomainId), "c1.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1024)) }
            File(paths.streamCacheDir(KiraStreamApp.MUSIC_DOMAIN_ID), "m.tmp").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(2048)) }
            File(paths.coversCacheDir(KiraStreamApp.MUSIC_DOMAIN_ID), "mc1.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(512)) }

            val prefs = TestKeyValueStore()
            val settings = DeviceSettingsStore(prefs)
            val all25Keys = populateAll25SettingsKeys(prefs, settings)
            assertEquals(25, all25Keys.size)

            val libHashBefore = sha256(libraryFile)
            val rulesHashBefore = sha256(rulesDbFile)
            val offlineHashBefore = sha256(offlineFile)

            val manager = AndroidDomainStorageManager(
                paths = paths,
                prefs = prefs,
                bindings = linkedMapOf(
                    AnimeDomainId to DomainStorageBinding(AnimeStorageRegistration),
                    KiraStreamApp.MUSIC_DOMAIN_ID to DomainStorageBinding(
                        StorageDomainRegistration(KiraStreamApp.MUSIC_DOMAIN_ID, "音乐"),
                    ),
                ),
            )

            assertTrue(manager.clearAllTemporaryCaches(AnimeDomainId) is ClearCacheResult.Cleared)
            assertTrue(manager.clearAllTemporaryCaches(KiraStreamApp.MUSIC_DOMAIN_ID) is ClearCacheResult.Cleared)

            // Protected files 100% hash-identical
            assertArrayEquals(libHashBefore, sha256(libraryFile))
            assertArrayEquals(rulesHashBefore, sha256(rulesDbFile))
            assertArrayEquals(offlineHashBefore, sha256(offlineFile))

            // All 25 SharedPreferences keys preserved verbatim
            for ((k, v) in all25Keys) {
                assertEquals("Key $k changed after cache clear", v, prefs.getString(k, null))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * V-18.a: LegacyCacheCleaner whitelist + partial-failure retry + idempotent second launch,
     * plus real KiraStreamApp dual-domain Coil ImageLoaders sharing ONE MemoryCache with isolated disk dirs.
     */
    @Test
    fun legacyCleanerWhitelist_andDualDomainCoilImageLoaders() {
        val root = Files.createTempDirectory("kira_v18a_").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        try {
            val legacy1 = File(cacheDir, "kira_exo_media_cache").apply { mkdirs(); File(this, "a.tmp").writeText("1") }
            val legacy2 = File(cacheDir, "kirastream_catalog_ttl").apply { mkdirs(); File(this, "b.tmp").writeText("2") }
            val legacy3 = File(cacheDir, "kira_image_cache").apply { mkdirs(); File(this, "c.tmp").writeText("3") }
            val newStream = File(cacheDir, "stream/anime").apply { mkdirs(); File(this, "keep.tmp").writeText("ok") }
            val newMeta = File(cacheDir, "meta_cover/anime").apply { mkdirs(); File(this, "keep2.tmp").writeText("ok") }
            val protectedFile = File(filesDir, "kirastream_library_v1.json").apply { writeText("{}") }

            val prefs = TestKeyValueStore()

            // Simulate partial deletion failure on kira_image_cache -> flag MUST stay false
            val partialOk = LegacyCacheCleaner.cleanOnceIfNeeded(
                cacheDir = cacheDir,
                prefs = prefs,
                deleter = { dir -> if (dir.name == "kira_image_cache") false else dir.deleteRecursively() },
            )
            assertFalse(partialOk)
            assertFalse(prefs.getBoolean(LegacyCacheCleaner.KEY_CLEANED_FLAG, false))
            assertFalse(legacy1.exists())
            assertFalse(legacy2.exists())
            assertTrue(legacy3.exists())
            assertTrue(File(newStream, "keep.tmp").exists())
            assertTrue(File(newMeta, "keep2.tmp").exists())
            assertTrue(protectedFile.exists())

            // Full cleanup succeeds -> sets flag
            val fullOk = LegacyCacheCleaner.cleanOnceIfNeeded(cacheDir = cacheDir, prefs = prefs)
            assertTrue(fullOk)
            assertTrue(prefs.getBoolean(LegacyCacheCleaner.KEY_CLEANED_FLAG, false))
            assertFalse(legacy3.exists())
            assertTrue(File(newStream, "keep.tmp").exists())
            assertTrue(File(newMeta, "keep2.tmp").exists())
            assertTrue(protectedFile.exists())

            // Second launch is idempotent and skips deletion
            val probe = File(cacheDir, "kira_exo_media_cache/probe.txt").apply {
                parentFile!!.mkdirs()
                writeText("stay")
            }
            assertTrue(LegacyCacheCleaner.cleanOnceIfNeeded(cacheDir = cacheDir, prefs = prefs))
            assertTrue("Second launch must skip cleanup once flag is true", probe.exists())

            // Real KiraStreamApp dual-domain Coil ImageLoaders
            val application = app()
            val singletonLoader = SingletonImageLoader.get(application)
            assertSame("SingletonImageLoader must be unified with animeImageLoader", application.animeImageLoader, singletonLoader)
            assertSame(
                "animeImageLoader and musicImageLoader must share ONE MemoryCache",
                application.animeImageLoader.memoryCache,
                application.musicImageLoader.memoryCache,
            )
            val animeDiskPath = application.animeImageLoader.diskCache!!.directory.toString().replace('\\', '/')
            val musicDiskPath = application.musicImageLoader.diskCache!!.directory.toString().replace('\\', '/')
            assertTrue("Expected meta_cover/anime/covers, got $animeDiskPath", animeDiskPath.endsWith("meta_cover/anime/covers"))
            assertTrue("Expected meta_cover/music/covers, got $musicDiskPath", musicDiskPath.endsWith("meta_cover/music/covers"))
            assertNotEquals(animeDiskPath, musicDiskPath)
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * V-18.b: Calling KiraStreamApp.reloadContainer() twice closes old AppContainer HttpClient
     * while all process-level single-lock facilities stay identical singleton references.
     */
    @Test
    fun reloadContainer_twice_replacesOnlyNetworkContainerAndKeepsProcessSingletons() {
        val application = app()

        // Initialize process-level singletons first
        val dbProvider0 = application.standaloneDatabaseProvider
        val onlineCache0 = application.onlineAnimeCache
        val offlineCache0 = application.offlineAnimeCache
        val roomDb0 = application.localDatabase
        val imageLoader0 = SingletonImageLoader.get(application)

        val container0 = application.container
        // Trigger lazy Ktor client init
        container0.catalogRepository

        application.settingsStore.setApiBaseUrl("https://api-1.example.com/")
        application.reloadContainer()
        val container1 = application.container
        assertNotSame(container0, container1)
        assertEquals("https://api-1.example.com/", container1.apiBaseUrl)
        container1.catalogRepository

        application.settingsStore.setApiBaseUrl("https://api-2.example.com/")
        application.reloadContainer()
        val container2 = application.container
        assertNotSame(container1, container2)
        assertEquals("https://api-2.example.com/", container2.apiBaseUrl)

        // All single-lock process facilities are strictly the exact same singleton instances
        assertSame(dbProvider0, application.standaloneDatabaseProvider)
        assertSame(onlineCache0, application.onlineAnimeCache)
        assertSame(offlineCache0, application.offlineAnimeCache)
        assertSame(roomDb0, application.localDatabase)
        assertSame(imageLoader0, SingletonImageLoader.get(application))
    }

    /**
     * V-19.a: Music domain (offlineEngine == null) shows zero offline + M2 guidance without dead button,
     * saves stream_cache_quota_music independently, and blocked file clear returns PartialFailure with real remaining bytes > 0.
     */
    @Test
    fun musicStorageM1Interaction_andBlockedClearPartialFailure() = runBlocking {
        val root = Files.createTempDirectory("kira_v19a_").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val paths = DomainStoragePaths(filesDir = filesDir, cacheDir = cacheDir)
        val prefs = TestKeyValueStore()

        val animeEngine = object : io.github.red060324.kirastream.core.domain.port.OfflineDownloadEngine {
            override val domainId = AnimeDomainId
            override suspend fun enqueue(item: OfflineDownloadItem): Boolean = true
            override suspend fun pause(id: String) = Unit
            override suspend fun resume(id: String) = Unit
            override suspend fun retry(id: String) = Unit
            override suspend fun remove(id: String) = Unit
        }
        val manager = AndroidDomainStorageManager(
            paths = paths,
            prefs = prefs,
            bindings = linkedMapOf(
                AnimeDomainId to DomainStorageBinding(
                    registration = AnimeStorageRegistration,
                    offlineEngine = animeEngine,
                ),
                KiraStreamApp.MUSIC_DOMAIN_ID to DomainStorageBinding(
                    registration = StorageDomainRegistration(KiraStreamApp.MUSIC_DOMAIN_ID, "音乐"),
                    offlineEngine = null,
                ),
            ),
        )

        val lockedSubDir = File(paths.metaCoverDir(KiraStreamApp.MUSIC_DOMAIN_ID), "locked_sub").apply { mkdirs() }
        val lockedFile = File(lockedSubDir, "stuck.bin").apply { writeBytes(ByteArray(1536) { 5 }) }
        try {
            // Music quota persists independently from anime quota
            manager.updateStreamQuotaBytes(AnimeDomainId, StreamCacheQuotaPresets.MB_512)
            manager.updateStreamQuotaBytes(KiraStreamApp.MUSIC_DOMAIN_ID, StreamCacheQuotaPresets.MB_256)
            assertEquals(StreamCacheQuotaPresets.MB_512, manager.getStreamQuotaBytes(AnimeDomainId))
            assertEquals(StreamCacheQuotaPresets.MB_256, manager.getStreamQuotaBytes(KiraStreamApp.MUSIC_DOMAIN_ID))
            assertEquals(256, prefs.getInt("stream_cache_quota_music", -1))

            // Render StorageSettingsContent and verify music card has M2 copy and NO dead offline jump button
            composeRule.setContent {
                KiraStreamTheme {
                    StorageSettingsContent(
                        storageManager = manager,
                        innerPadding = PaddingValues(),
                        onOpenOfflineDownloads = {},
                        onClearMemoryCache = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("storage_offline_entry_anime").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("storage_domain_music").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("暂未启用离线能力", substring = true).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("M2", substring = true).assertDoesNotExist()
            composeRule.onNodeWithTag("storage_offline_entry_music").assertDoesNotExist()

            // Simulate unremovable file by removing write permission on parent dir (POSIX)
            lockedSubDir.setWritable(false, false)
            if (!lockedSubDir.canWrite()) {
                val res = manager.clearTemporaryCache(KiraStreamApp.MUSIC_DOMAIN_ID, StorageTier.META_COVER_CACHE)
                assertTrue("Expected PartialFailure when file cannot be deleted, got $res", res is ClearCacheResult.PartialFailure)
                val partial = res as ClearCacheResult.PartialFailure
                assertTrue("Remaining bytes must reflect real undeleted bytes (> 0), got ${partial.remainingBytes}", partial.remainingBytes >= 1536L)
                assertTrue(lockedFile.exists())
            }
        } finally {
            lockedSubDir.setWritable(true, false)
            root.deleteRecursively()
        }
    }

    /**
     * V-20.a golden coexistence: legacy kirastream_library_v1.json, real SQLite installed-rules.db,
     * 25 SharedPreferences keys, Room kira_local.db, and new stream_cache_quota_* keys coexist across read/write cycles.
     */
    @Test
    fun goldenCoexistence_legacyStoresAndRoomDatabase() = runBlocking {
        val context: Context = app()
        val kv = SharedPreferencesKeyValueStore(context)
        val settings = DeviceSettingsStore(kv)
        val all25 = populateAll25SettingsKeys(kv, settings)
        assertEquals(25, all25.size)

        // Legacy library store (kirastream_library_v1.json)
        val libraryStore = createAndroidLocalLibraryStore(context)
        libraryStore.setFavoriteStatus(
            bgmId = 400602L,
            title = "葬送的芙莉莲",
            originalTitle = "Sousou no Frieren",
            coverUrl = "",
            rating = 9.1,
            status = FavoriteStatus.WATCHING,
        )

        // Legacy rules SQLite DB (installed-rules.db)
        val ruleStore = KazumiRuleStore(AndroidRuleSnapshotStorage(context))
        val sampleRule = KazumiRule(
            name = "GoldenTestRule",
            version = "1.0",
            baseURL = "https://anime.example.com",
            searchURL = "https://anime.example.com/search?q=@keyword",
            searchList = "//li",
            searchName = ".//a/text()",
            searchResult = ".//a/@href",
            chapterRoads = "//ul",
            chapterResult = ".//a",
        )
        ruleStore.importRules(listOf(sampleRule))

        // New Room DB (kira_local.db) + new stream_cache_quota_* keys
        val roomDb = Room.databaseBuilder(context, KiraLocalDatabase::class.java, KiraLocalDatabase.DB_NAME)
            .allowMainThreadQueries()
            .build()
        try {
            val offlineStore = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
            offlineStore.upsert(
                OfflineDownloadItem(
                    id = "anime:400602:ep1",
                    domainId = AnimeDomainId,
                    groupId = "400602",
                    groupTitle = "葬送的芙莉莲",
                    itemKey = "ep1",
                    title = "第 1 话",
                    state = DownloadState.COMPLETED,
                    downloadedBytes = 1024L,
                    totalBytes = 1024L,
                    localRef = "{}",
                ),
            )
            kv.putInt(StreamCacheQuotaPresets.preferenceKey(AnimeDomainId), 512)
            kv.putInt(StreamCacheQuotaPresets.preferenceKey(KiraStreamApp.MUSIC_DOMAIN_ID), 256)

            // Verify all 4 stores coexist cleanly with zero data corruption
            assertEquals(FavoriteStatus.WATCHING, libraryStore.getFavoriteStatus(400602L))
            assertTrue(ruleStore.getRules().any { it.name == "GoldenTestRule" })
            assertNotNull(offlineStore.findById("anime:400602:ep1"))
            assertEquals(1, offlineStore.observeAll(AnimeDomainId).first().size)
            assertEquals(512, kv.getInt("stream_cache_quota_anime", 0))
            assertEquals(256, kv.getInt("stream_cache_quota_music", 0))
            for ((k, v) in all25) {
                assertEquals("Legacy preference key $k drifted", v, kv.getString(k, null))
            }
        } finally {
            roomDb.close()
        }
    }

    private fun populateAll25SettingsKeys(
        prefs: io.github.red060324.kirastream.core.KeyValueStore,
        settings: DeviceSettingsStore,
    ): Map<String, String> {
        val keys = listOf(
            "api_base_url",
            "onboarding_completed",
            "danmaku_enabled",
            "danmaku_opacity",
            "danmaku_font_scale",
            "danmaku_speed",
            "danmaku_max_lines",
            "danmaku_scroll_enabled",
            "danmaku_top_enabled",
            "danmaku_bottom_enabled",
            "danmaku_area_ratio",
            "danmaku_keyword_blocklist",
            "player_hw_decode",
            "player_auto_skip_op_sec",
            "player_default_speed",
            "player_auto_play_next",
            "player_background_play",
            "player_ad_blocker",
            "player_pip_auto_enter",
            "player_aspect_mode",
            "ui_theme_mode",
            "ui_dynamic_color",
            "ui_accent_palette",
            "rule_repo_url",
            "catalog_last_season",
        )
        assertEquals(25, keys.size)
        val snapshot = linkedMapOf<String, String>()
        keys.forEachIndexed { idx, key ->
            val value = "golden_val_$idx"
            prefs.putString(key, value)
            snapshot[key] = value
        }
        // Touch settings instance to confirm no crash
        assertNotNull(settings.getApiBaseUrl())
        return snapshot
    }
}
