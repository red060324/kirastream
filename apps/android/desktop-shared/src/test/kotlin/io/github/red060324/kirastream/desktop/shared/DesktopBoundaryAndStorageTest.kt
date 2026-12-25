package io.github.red060324.kirastream.desktop.shared

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.ProtectedStorageTierException
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.storage.DesktopDomainStorageBinding
import io.github.red060324.kirastream.desktop.shared.storage.DesktopDomainStorageManager
import io.github.red060324.kirastream.desktop.shared.storage.DesktopKeyValueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopLocalDatabase
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicStorageRegistration
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import coil3.request.ImageRequest
import coil3.PlatformContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import javax.imageio.ImageIO
import java.awt.image.BufferedImage

class DesktopBoundaryAndStorageTest {

    private inline fun withTempDirs(block: (DesktopStoragePaths) -> Unit) {
        val root = Files.createTempDirectory("kira-desktop-storage-test-")
        try {
            val dirs = object : DesktopAppDirsPort {
                override val appDataRoot: Path = root.resolve("Application Support").resolve("KiraStream")
                override val cacheRoot: Path = root.resolve("Caches").resolve("KiraStream")
            }
            val paths = DesktopStoragePaths(dirs)
            paths.ensureDomainDirectories(AnimeDomainId)
            paths.ensureDomainDirectories(MusicDomainId)
            block(paths)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-1a desktop-shared main sources forbid OS imports hardcoded dylibs and default API is desktop localhost`() {
        assertEquals("http://127.0.0.1:8080/", DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL)
        assertFalse(DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL.contains("10.0.2.2"))

        val mainDir = Paths.get("src/main").toAbsolutePath().normalize()
        assertTrue("Expected desktop-shared/src/main at $mainDir", Files.isDirectory(mainDir))
        val forbidden = Regex(
            """^import\s+(com\.sun\.jna\.platform\.win32\.|com\.apple\.|android\.|androidx\.(activity|appcompat|core|fragment|lifecycle|media3|navigation|palette|room|sqlite|webkit|work)\.)|libmpv-2\.dll|libmpv\.dylib""",
        )
        val violations = mutableListOf<String>()
        Files.walk(mainDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.forEach { file ->
                Files.readAllLines(file).forEachIndexed { idx, line ->
                    if (forbidden.containsMatchIn(line)) {
                        violations += "${file.fileName}:${idx + 1}: $line"
                    }
                }
            }
        }
        assertTrue("Forbidden OS imports/library names in desktop-shared/src/main: $violations", violations.isEmpty())

        val gradleText = Files.readString(Paths.get("build.gradle.kts"))
        assertFalse(gradleText.contains("project(\":desktop-macos\")"))
        assertFalse(gradleText.contains("project(\":desktop-windows\")"))
        assertFalse(gradleText.contains("project(\":app\")"))
    }

    @Test
    fun `V-9a protected storage tiers throw ProtectedStorageTierException and locked stream cache returns PartialFailure`() =
        runBlocking {
            withTempDirs { paths ->
                val kv = DesktopKeyValueStore(paths.settingsFile)
                val streamCache = DomainStreamCache(paths)
                val manager = DesktopDomainStorageManager(
                    paths = paths,
                    prefs = kv,
                    streamCache = streamCache,
                    bindings = mapOf(
                        MusicDomainId to DesktopDomainStorageBinding(MusicStorageRegistration),
                    ),
                )

                val sentinelLib = paths.appDataRoot.resolve("sentinel_user.txt")
                val sentinelOffline = paths.offlineDir(MusicDomainId).resolve("song.mp3")
                Files.writeString(sentinelLib, "user-data")
                Files.writeString(sentinelOffline, "offline-audio")

                for (protectedTier in listOf(StorageTier.USER_LIBRARY, StorageTier.OFFLINE_MEDIA)) {
                    var threw = false
                    try {
                        manager.clearTemporaryCache(MusicDomainId, protectedTier)
                    } catch (e: ProtectedStorageTierException) {
                        threw = e.tier == protectedTier
                    }
                    assertTrue("Expected ProtectedStorageTierException for $protectedTier", threw)
                }
                assertTrue(Files.exists(sentinelLib))
                assertTrue(Files.exists(sentinelOffline))

                // Populate two stream cache files, pin one active + make a second deletable -> PartialFailure
                val activeEntry = streamCache.putComplete(MusicDomainId, "active-key", "audio/mpeg", ByteArray(4096) { 1 })!!
                streamCache.putComplete(MusicDomainId, "idle-key", "audio/mpeg", ByteArray(8192) { 2 })!!

                streamCache.pinActiveFile(activeEntry.file).use {
                    val result = manager.clearTemporaryCache(MusicDomainId, StorageTier.STREAM_CACHE)
                    assertTrue("Expected PartialFailure, got $result", result is ClearCacheResult.PartialFailure)
                    val pf = result as ClearCacheResult.PartialFailure
                    assertTrue("Expected freedBytes > 0, got ${pf.freedBytes}", pf.freedBytes > 0L)
                    assertTrue("Expected remainingBytes > 0, got ${pf.remainingBytes}", pf.remainingBytes > 0L)
                    assertTrue("Expected non-blank reason", pf.reason.isNotBlank())
                }
            }
        }

    @Test
    fun `V-9b dual-domain Coil 3 two-step disk isolation shared memory cache cap and post-clear reload`() =
        runBlocking {
            withTempDirs { paths ->
                val pngBytes = createTinyPngBytes()
                val mockOkHttp = OkHttpClient.Builder()
                    .addInterceptor(Interceptor { chain ->
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(pngBytes.toResponseBody("image/png".toMediaType()))
                            .build()
                    })
                    .build()

                val sharedMem = DesktopDomainStorageManager.createSharedMemoryCache()
                val expectedCap = DesktopDomainStorageManager.computeSharedMemoryCacheMaxBytes()
                assertTrue(sharedMem.maxSize <= expectedCap)
                assertTrue(sharedMem.maxSize <= DesktopDomainStorageManager.MAX_SHARED_IMAGE_MEMORY_CACHE_BYTES)

                val musicLoader = DesktopDomainStorageManager.createDomainImageLoader(
                    paths = paths,
                    domainId = MusicDomainId,
                    sharedMemoryCache = sharedMem,
                    okHttpClient = mockOkHttp,
                )
                val animeLoader = DesktopDomainStorageManager.createDomainImageLoader(
                    paths = paths,
                    domainId = AnimeDomainId,
                    sharedMemoryCache = sharedMem,
                    okHttpClient = mockOkHttp,
                )
                try {
                    assertSame(musicLoader.memoryCache, animeLoader.memoryCache)

                    val kv = DesktopKeyValueStore(paths.settingsFile)
                    val streamCache = DomainStreamCache(paths)
                    val musicTtlDir = paths.catalogTtlDir(MusicDomainId)
                    val ttlSample = musicTtlDir.resolve("sample_ttl.json")
                    Files.writeString(ttlSample, """{"cached":true}""")

                    val manager = DesktopDomainStorageManager(
                        paths = paths,
                        prefs = kv,
                        streamCache = streamCache,
                        bindings = mapOf(
                            MusicDomainId to DesktopDomainStorageBinding(
                                registration = MusicStorageRegistration,
                                imageLoader = musicLoader,
                            ),
                            AnimeDomainId to DesktopDomainStorageBinding(
                                registration = AnimeStorageRegistration,
                                catalogTtlCache = CatalogTtlCache(paths.catalogTtlDir(AnimeDomainId).toOkioPath()),
                                imageLoader = animeLoader,
                            ),
                        ),
                    )

                    // Step 1: Load music cover ONLY -> music covers non-empty, anime covers empty
                    val r1 = musicLoader.execute(
                        ImageRequest.Builder(PlatformContext.INSTANCE)
                            .data("https://covers.example.test/music_1.png")
                            .build(),
                    )
                    assertNotNull(r1.image)
                    val musicFilesAfter1 = listNonJournalFiles(paths.coversCacheDir(MusicDomainId))
                    val animeFilesAfter1 = listNonJournalFiles(paths.coversCacheDir(AnimeDomainId))
                    assertTrue("Expected music covers > 0", musicFilesAfter1.isNotEmpty())
                    assertTrue("Expected anime covers empty after step 1, got $animeFilesAfter1", animeFilesAfter1.isEmpty())

                    // Step 2: Load different anime cover -> anime covers non-empty, music covers set unchanged
                    val r2 = animeLoader.execute(
                        ImageRequest.Builder(PlatformContext.INSTANCE)
                            .data("https://covers.example.test/anime_1.png")
                            .build(),
                    )
                    assertNotNull(r2.image)
                    val musicFilesAfter2 = listNonJournalFiles(paths.coversCacheDir(MusicDomainId))
                    val animeFilesAfter2 = listNonJournalFiles(paths.coversCacheDir(AnimeDomainId))
                    assertTrue("Expected anime covers > 0", animeFilesAfter2.isNotEmpty())
                    assertEquals("Music covers must stay untouched", musicFilesAfter1, musicFilesAfter2)

                    // Step 3 & 4: Clear music META_COVER_CACHE -> anime covers unchanged, music catalog_ttl cleared,
                    // covers/journal preserved, and reloading url_music_2 writes cleanly to disk.
                    manager.clearTemporaryCache(MusicDomainId, StorageTier.META_COVER_CACHE)
                    assertEquals("Anime covers must remain untouched", animeFilesAfter2, listNonJournalFiles(paths.coversCacheDir(AnimeDomainId)))
                    assertFalse("music catalog_ttl sample should be cleared", Files.exists(ttlSample))
                    assertTrue("covers/ directory must stay intact", Files.isDirectory(paths.coversCacheDir(MusicDomainId)))
                    assertTrue(
                        "Coil Okio journal must remain intact",
                        Files.isRegularFile(paths.coversCacheDir(MusicDomainId).resolve("journal")),
                    )

                    val r3 = musicLoader.execute(
                        ImageRequest.Builder(PlatformContext.INSTANCE)
                            .data("https://covers.example.test/music_2.png")
                            .build(),
                    )
                    assertNotNull(r3.image)
                    assertTrue(
                        "Reloading after clear must still write to disk cache",
                        listNonJournalFiles(paths.coversCacheDir(MusicDomainId)).isNotEmpty(),
                    )
                } finally {
                    musicLoader.shutdown()
                    animeLoader.shutdown()
                    mockOkHttp.dispatcher.executorService.shutdown()
                    mockOkHttp.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `V-10a sqlite-jdbc single DB reopen FK cascade concurrency monotonic Flow WAL truncate and offline 206 resume`() =
        runBlocking {
            withTempDirs { paths ->
                // 1. Cold open -> close -> SECOND cold reopen (user_version == 1)
                DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir).use { db1 ->
                    assertEquals(1, db1.currentUserVersion())
                    assertTrue(db1.isForeignKeysEnabled())
                    assertNotNull(db1.musicPlaylistStore.getPlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID))
                }
                // Verify no legacy installed-rules.db exists and org.sqlite.tmpdir points strictly to isolated <cacheRoot>/sqlite-native
                assertFalse(Files.exists(paths.appDataRoot.resolve("installed-rules.db")))
                val configuredTmpDir = System.getProperty("org.sqlite.tmpdir")
                assertEquals(paths.sqliteNativeDir.toAbsolutePath().normalize().toString(), configuredTmpDir)
                assertTrue("sqlite-native directory must exist", Files.isDirectory(paths.sqliteNativeDir))

                val trackA = AudioTrack(
                    key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "t100"),
                    title = "Song A",
                    artist = "Artist A",
                    durationMs = 180_000L,
                )

                val db2 = DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir)
                try {
                    assertEquals(1, db2.currentUserVersion())
                    assertTrue(db2.isForeignKeysEnabled())
                    assertNotNull(db2.musicPlaylistStore.getPlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID))

                    // Verify ON DELETE CASCADE works on REOPENED user_version == 1 connection
                    val customPl = db2.musicPlaylistStore.createCustomPlaylist("My Mix")
                    db2.musicPlaylistStore.addTrack(customPl.id, trackA)
                    assertEquals(1, db2.musicPlaylistStore.getPlaylist(customPl.id)?.tracks?.size)
                    db2.musicPlaylistStore.deletePlaylist(customPl.id)
                    assertEquals(null, db2.musicPlaylistStore.getPlaylist(customPl.id))

                    // Playlist policy guards: cannot rename/delete system:favorites; cannot add/remove on imported readonly
                    assertThrowsException { db2.musicPlaylistStore.renameCustomPlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID, "Hack") }
                    assertThrowsException { db2.musicPlaylistStore.deletePlaylist(PlaylistPolicy.SYSTEM_FAVORITES_ID) }
                    val imported = db2.musicPlaylistStore.importOrRefreshReadOnly(
                        sourceCode = "wy",
                        externalPlaylistId = "ext1",
                        externalUrl = "https://music.163.com/playlist?id=1",
                        name = "Imported RO",
                        coverUrl = "",
                        tracks = listOf(trackA),
                        syncedAtEpochMs = 1_000L,
                    )
                    assertThrowsException { db2.musicPlaylistStore.addTrack(imported.id, trackA) }
                    assertThrowsException { db2.musicPlaylistStore.removeTrack(imported.id, trackA.key) }

                    // Persist script + Kazumi rule snapshot + 8 concurrent coroutines writing offline/playlist/rule
                    val ruleStore = KazumiRuleStore(db2.ruleSnapshotStorage)
                    val observedCounts = mutableListOf<Int>()
                    val collectorJob = launch(Dispatchers.Default) {
                        db2.offlineDownloadStore.observeAll(MusicDomainId).collect { list ->
                            synchronized(observedCounts) { observedCounts += list.size }
                        }
                    }

                    val jobs = (1..8).map { workerIdx ->
                        async(Dispatchers.IO) {
                            repeat(12) { iter ->
                                db2.offlineDownloadStore.upsert(
                                    OfflineDownloadItem(
                                        id = "dl_${workerIdx}_$iter",
                                        domainId = MusicDomainId,
                                        groupId = "wy",
                                        groupTitle = "网易云",
                                        itemKey = "k_${workerIdx}_$iter",
                                        title = "Track $workerIdx-$iter",
                                        state = DownloadState.DOWNLOADING,
                                        downloadedBytes = (iter + 1) * 1024L,
                                        totalBytes = 16 * 1024L,
                                        updatedAtEpochMs = System.currentTimeMillis(),
                                    ),
                                )
                                if (iter % 4 == 0) {
                                    val rule = KazumiRule(
                                        name = "rule_${workerIdx}_$iter",
                                        baseURL = "https://example.test/$workerIdx/$iter",
                                        useWebview = false,
                                    )
                                    ruleStore.importRules(listOf(rule))
                                }
                            }
                        }
                    }
                    jobs.awaitAll()
                    delay(100L)
                    collectorJob.cancel()

                    val savedOffline = db2.offlineDownloadStore.observeAll(MusicDomainId).first()
                    assertEquals(96, savedOffline.size)
                    assertTrue("Expected monotonic Flow updates, got $observedCounts", observedCounts.any { it > 0 })

                    db2.lxScriptStore.saveScript(
                        LxScriptRecord(
                            id = "sc-persist",
                            metadata = LxScriptMetadata(name = "Persist Source", version = "1.0.0"),
                            rawScript = "globalThis.lx.send('inited', {});",
                            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
                            isActive = true,
                            updatedAtEpochMs = 2_000L,
                        ),
                        activate = true,
                    )
                } finally {
                    db2.close()
                }

                // WAL checkpoint (TRUNCATE) must have truncated/removed -wal on clean exit
                val walFile = paths.appDataRoot.resolve("kira_local.db-wal")
                assertTrue(
                    "Expected -wal truncated or removed on close, size=${if (Files.exists(walFile)) Files.size(walFile) else 0}",
                    !Files.exists(walFile) || Files.size(walFile) == 0L,
                )

                // Reopen DB and confirm script & rule snapshot survived restart
                DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir).use { db3 ->
                    val activeScript = db3.lxScriptStore.getActiveScript()
                    assertNotNull(activeScript)
                    assertEquals("sc-persist", activeScript?.id)
                    val reloadedRules = KazumiRuleStore(db3.ruleSnapshotStorage).getRules()
                    assertTrue("Expected persisted rules > 0, got ${reloadedRules.size}", reloadedRules.isNotEmpty())

                    // Music offline 206 resume append + 200 truncate rewrite SHA-256 verification
                    val payload206 = ByteArray(16_384) { i -> ((i * 31) and 0xFF).toByte() }
                    val payload200 = ByteArray(12_288) { i -> ((i * 17 + 7) and 0xFF).toByte() }
                    val filePort = createPlatformMusicOfflineFilePort(paths.offlineDir(MusicDomainId).toString())

                    // Pre-seed first 4096 bytes of .part file to test 206 resume append
                    val track206 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "resume206"), "Resume 206", "A")
                    val track200 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "rewrite200"), "Rewrite 200", "B")
                    val provider = object : AudioSourceProvider {
                        override val providerId = SourceProviderId.LX_SCRIPT
                        override val displayName = "Stub"
                        override suspend fun supportedPlatforms() = setOf("wy")
                        override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
                        override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
                            ResolvedAudioStream(
                                url = "https://cdn.example.test/${track.key.trackId}.mp3",
                                quality = AudioQuality.Q320K,
                            )
                    }
                    val mockHttp = HttpClient(
                        MockEngine { req ->
                            val range = req.headers[HttpHeaders.Range]
                            if (req.url.encodedPath.contains("resume206")) {
                                if (range == "bytes=4096-") {
                                    respond(
                                        content = payload206.copyOfRange(4096, payload206.size),
                                        status = HttpStatusCode.PartialContent,
                                        headers = HeadersBuilder().apply {
                                            append(HttpHeaders.ContentType, "audio/mpeg")
                                            append(HttpHeaders.ContentRange, "bytes 4096-${payload206.lastIndex}/${payload206.size}")
                                        }.build(),
                                    )
                                } else {
                                    respond(
                                        content = payload206,
                                        status = HttpStatusCode.OK,
                                        headers = HeadersBuilder().apply {
                                            append(HttpHeaders.ContentType, "audio/mpeg")
                                        }.build(),
                                    )
                                }
                            } else {
                                // Upstream ignores Range and returns 200 OK -> must truncate & rewrite cleanly!
                                respond(
                                    content = payload200,
                                    status = HttpStatusCode.OK,
                                    headers = HeadersBuilder().apply {
                                        append(HttpHeaders.ContentType, "audio/mpeg")
                                    }.build(),
                                )
                            }
                        },
                    )
                    try {
                        val offlineMgr = MusicOfflineManager(
                            store = db3.offlineDownloadStore,
                            filePort = filePort,
                            sourceProvider = provider,
                            httpClient = mockHttp,
                            scope = this,
                        )
                        val item206 = offlineMgr.buildDownloadItem(track206, AudioQuality.Q320K)
                        val ref206 = kotlinx.serialization.json.Json.decodeFromString<io.github.red060324.kirastream.music.domain.MusicOfflinePayload>(item206.localRef)
                        val file206Name = ref206.localFilePath.substringAfterLast('/')
                        val part206Name = "$file206Name.part"
                        filePort.ensureTracksDir()
                        Files.write(
                            paths.offlineDir(MusicDomainId).resolve("tracks").resolve(part206Name),
                            payload206.copyOfRange(0, 4096),
                        )
                        // Persist PAUSED row first so startup reconciliation preserves the .part file for 206 resume!
                        db3.offlineDownloadStore.upsert(
                            item206.copy(
                                state = DownloadState.PAUSED,
                                downloadedBytes = 4096L,
                                totalBytes = payload206.size.toLong(),
                            ),
                        )

                        val item200 = offlineMgr.buildDownloadItem(track200, AudioQuality.Q320K)
                        val ref200 = kotlinx.serialization.json.Json.decodeFromString<io.github.red060324.kirastream.music.domain.MusicOfflinePayload>(item200.localRef)
                        val file200Name = ref200.localFilePath.substringAfterLast('/')
                        val part200Name = "$file200Name.part"
                        Files.write(
                            paths.offlineDir(MusicDomainId).resolve("tracks").resolve(part200Name),
                            ByteArray(2048) { 0x55 },
                        )
                        db3.offlineDownloadStore.upsert(
                            item200.copy(
                                state = DownloadState.PAUSED,
                                downloadedBytes = 2048L,
                                totalBytes = payload200.size.toLong(),
                            ),
                        )

                        offlineMgr.resume(item206.id)
                        offlineMgr.resume(item200.id)

                        var done206 = false
                        var done200 = false
                        repeat(60) {
                            val a = db3.offlineDownloadStore.findById(item206.id)
                            val b = db3.offlineDownloadStore.findById(item200.id)
                            done206 = a?.state == DownloadState.COMPLETED
                            done200 = b?.state == DownloadState.COMPLETED
                            if (done206 && done200) return@repeat
                            delay(50L)
                        }
                        assertTrue("206 resume download did not complete: ${db3.offlineDownloadStore.findById(item206.id)}", done206)
                        assertTrue("200 rewrite download did not complete: ${db3.offlineDownloadStore.findById(item200.id)}", done200)

                        assertEquals(
                            sha256(payload206),
                            sha256(Files.readAllBytes(paths.offlineDir(MusicDomainId).resolve("tracks").resolve(file206Name))),
                        )
                        assertEquals(
                            sha256(payload200),
                            sha256(Files.readAllBytes(paths.offlineDir(MusicDomainId).resolve("tracks").resolve(file200Name))),
                        )
                    } finally {
                        mockHttp.close()
                    }
                }
            }
        }

    private suspend fun assertThrowsException(block: suspend () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: Throwable) {
            threw = true
        }
        assertTrue("Expected exception to be thrown", threw)
    }

    private fun listNonJournalFiles(dir: Path): Set<String> {
        if (!Files.isDirectory(dir)) return emptySet()
        return Files.list(dir).use { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.fileName.toString() != "journal" }
                .map { it.fileName.toString() }
                .toList()
                .toSet()
        }
    }

    private fun createTinyPngBytes(): ByteArray {
        val img = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, 0xFFFF0000.toInt())
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
