package io.github.red060324.kirastream.data.offline

import android.app.Application
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.data.music.MusicPlaybackController
import io.github.red060324.kirastream.data.music.MusicPlayerBackend
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.SniffedMediaStream
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.AudioResolutionCandidate
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.library.LibraryHubScreen
import io.github.red060324.kirastream.ui.library.LibrarySegment
import io.github.red060324.kirastream.ui.music.MusicPlayerScreen
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class OfflineColdRecoveryReliabilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    private fun sampleRule() = KazumiRule(
        name = "OfflineRule",
        version = "1.0",
        baseURL = "https://anime.example.com",
        searchURL = "https://anime.example.com/s?q=@keyword",
        searchList = "//li",
        searchName = ".//a/text()",
        searchResult = ".//a/@href",
        chapterRoads = "//ul",
        chapterResult = ".//a",
    )

    private class RecordingGateway : Media3DownloadGateway {
        val added = CopyOnWriteArrayList<DownloadRequest>()
        val paused = CopyOnWriteArrayList<String>()
        val resumed = CopyOnWriteArrayList<String>()
        val removed = CopyOnWriteArrayList<String>()
        val pauseAllCalled = AtomicBoolean(false)

        override fun addDownload(request: DownloadRequest) { added.add(request) }
        override fun pauseDownload(id: String) { paused.add(id) }
        override fun resumeDownload(id: String) { resumed.add(id) }
        override fun pauseAll() { pauseAllCalled.set(true) }
        override fun removeDownload(id: String) { removed.add(id) }
    }

    private fun dummyMusicProvider(onResolve: suspend (AudioTrack, AudioQuality) -> ResolvedAudioStream = { track, q ->
        ResolvedAudioStream(
            url = "https://cdn.example.com/${track.key.trackId}.mp3",
            quality = q,
        )
    }) = object : AudioSourceProvider {
        override val providerId = SourceProviderId.LX_SCRIPT
        override val displayName = "TestLx"
        override suspend fun resolveStream(
            track: AudioTrack,
            preferredQuality: AudioQuality,
            overrideScriptId: String?,
        ): ResolvedAudioStream = onResolve(track, preferredQuality)
        override suspend fun supportedPlatforms(): Set<String> = setOf("wy")
        override suspend fun supportedQualities(sourceCode: String): List<AudioQuality> = listOf(AudioQuality.Q128K)
    }

    private fun isLazyInitialized(instance: Any, propName: String): Boolean {
        val field = instance::class.java.getDeclaredField("$propName\$delegate")
        field.isAccessible = true
        return (field.get(instance) as Lazy<*>).isInitialized()
    }

    private class MemKv : KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = map[key] as? String ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { map[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class EmptyScripts : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { null }
        override suspend fun getScripts(): List<LxScriptRecord> = emptyList()
        override suspend fun getActiveScript(): LxScriptRecord? = null
        override suspend fun getScriptById(id: String): LxScriptRecord? = null
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {}
        override suspend fun setActiveScript(scriptId: String?) {}
        override suspend fun deleteScript(scriptId: String) {}
    }

    private class EmptyPlaylists : MusicPlaylistStore {
        override fun observePlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observePlaylist(playlistId: String): Flow<Playlist?> = MutableStateFlow(null)
        override suspend fun ensureSystemFavorites() = Unit
        override suspend fun getPlaylist(playlistId: String): Playlist? = null
        override suspend fun createCustomPlaylist(name: String, coverUrl: String) = Playlist("c1", name, PlaylistKind.CUSTOM)
        override suspend fun renameCustomPlaylist(playlistId: String, newName: String) = Unit
        override suspend fun deletePlaylist(playlistId: String) = Unit
        override suspend fun addTrack(playlistId: String, track: AudioTrack) = Unit
        override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) = Unit
        override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean = false
        override fun observeFavoriteTrackKeys(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override suspend fun toggleFavorite(track: AudioTrack): Boolean = true
        override suspend fun importOrRefreshReadOnly(
            sourceCode: String,
            externalPlaylistId: String,
            externalUrl: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ) = Playlist("imp", name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun refreshImportedPlaylist(
            playlistId: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ) = Playlist(playlistId, name, PlaylistKind.IMPORTED_READONLY)
        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?) =
            Playlist("fork", customName ?: "Fork", PlaylistKind.CUSTOM)
    }

    private class FakeMusicBackend : MusicPlayerBackend {
        private var running = false
        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            running = true
        }
        override fun setPlayWhenReady(play: Boolean) { running = play }
        override fun seekTo(positionMs: Long) = Unit
        override fun stopAndClear() { running = false }
        override fun currentPositionMs(): Long = 0L
        override fun currentDurationMs(): Long = 180_000L
        override fun isRunning(): Boolean = running
        override fun hasMedia(): Boolean = true
    }

    /**
     * V-8.a & V-11.a (Music cold read on BOTH LibraryHubScreen and MusicPlayerScreen using real KiraStreamApp):
     * - QUEUED/RESOLVING/DOWNLOADING rows converge to PAUSED with exact .part byte lengths (and 0 without .part)
     * - Re-entering LibraryHubScreen does not re-pause an in-process active download
     * - MusicPlayerScreen cold read converges QUEUED -> PAUSED, renders Download icon (no spinner),
     *   clicking music_player_download_btn resumes ("继续下载", NOT "已加入离线下载")
     * - jsSandboxPort & animeDownloadManager remain uninitialized throughout
     */
    @Test
    fun v8aAndV11a_musicColdReadBothEntryPointsAndLazyGuard() {
        val application = app()
        val store = application.offlineDownloadStore
        val musicDir = application.storagePaths.offlineDir(MusicDomainId)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resumeHold = CompletableDeferred<Unit>()
        val httpClient = HttpClient(MockEngine { respond(ByteArray(16), HttpStatusCode.OK) })
        val freshMusicMgr = MusicOfflineManager(
            store = store,
            filePort = createPlatformMusicOfflineFilePort(musicDir.absolutePath),
            sourceProvider = dummyMusicProvider { _, q ->
                resumeHold.await()
                ResolvedAudioStream("https://cdn.example.com/x.mp3", q)
            },
            httpClient = httpClient,
            scope = scope,
        )

        val t0 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "cold0"), "Song0", "Art")
        val t1 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "cold1"), "Song1", "Art")
        val t2 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "cold2"), "Song2", "Art")
        val t3 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "cold3"), "Song3", "Art")
        val tDone = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "done0"), "Done0", "Art")

        val row0 = freshMusicMgr.buildDownloadItem(t0, AudioQuality.Q128K).copy(state = DownloadState.QUEUED, downloadedBytes = 123L)
        val row1 = freshMusicMgr.buildDownloadItem(t1, AudioQuality.Q128K).copy(state = DownloadState.RESOLVING, downloadedBytes = 123L)
        val row2 = freshMusicMgr.buildDownloadItem(t2, AudioQuality.Q128K).copy(state = DownloadState.DOWNLOADING, downloadedBytes = 123L)
        val row3 = freshMusicMgr.buildDownloadItem(t3, AudioQuality.Q128K).copy(state = DownloadState.QUEUED, downloadedBytes = 99L)
        val rowDone = freshMusicMgr.buildDownloadItem(tDone, AudioQuality.Q128K).copy(state = DownloadState.COMPLETED, downloadedBytes = 64L, totalBytes = 64L)

        runBlocking {
            listOf(row0 to 3, row1 to 4, row2 to 5).forEach { (r, len) ->
                val rel = freshMusicMgr.decodePayload(r.localRef)!!.localFilePath
                val part = File(musicDir, "$rel.part")
                part.parentFile!!.mkdirs()
                part.writeBytes(ByteArray(len))
            }
            val orphan = File(musicDir, "tracks/orphan_v8a.mp3.part")
            orphan.parentFile!!.mkdirs()
            orphan.writeBytes(byteArrayOf(9, 9))
            listOf(row0, row1, row2, row3, rowDone).forEach { store.upsert(it) }
        }

        // Cold read 1: LibraryHubScreen
        var remountKey by mutableIntStateOf(0)
        composeRule.setContent {
            KiraStreamTheme {
                androidx.compose.runtime.key(remountKey) {
                    LibraryHubScreen(
                        libraryStore = application.libraryStore,
                        offlineManager = null,
                        initialSegment = LibrarySegment.OFFLINE,
                        segmentSyncNonce = 0,
                        onOpenAnime = {},
                        onLaunchOfflinePlayback = {},
                        offlineStore = store,
                        musicOfflineManager = freshMusicMgr,
                        initialOfflineDomain = MusicDomainId,
                    )
                }
            }
        }
        composeRule.waitUntil(3_000L) {
            runBlocking { store.findById(row0.id)?.state == DownloadState.PAUSED }
        }

        runBlocking {
            assertEquals(DownloadState.PAUSED, store.findById(row0.id)?.state)
            assertEquals(3L, store.findById(row0.id)?.downloadedBytes)
            assertEquals(DownloadState.PAUSED, store.findById(row1.id)?.state)
            assertEquals(4L, store.findById(row1.id)?.downloadedBytes)
            assertEquals(DownloadState.PAUSED, store.findById(row2.id)?.state)
            assertEquals(5L, store.findById(row2.id)?.downloadedBytes)
            assertEquals(DownloadState.PAUSED, store.findById(row3.id)?.state)
            assertEquals(0L, store.findById(row3.id)?.downloadedBytes)
            assertEquals(DownloadState.COMPLETED, store.findById(rowDone.id)?.state)
            assertFalse(File(musicDir, "tracks/orphan_v8a.mp3.part").exists())
            assertTrue(File(musicDir, "${freshMusicMgr.decodePayload(row0.localRef)!!.localFilePath}.part").exists())

            // Behavioral idempotency: enqueue a new active task after first reconcile, then remount screen -> NOT paused!
            val activeTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "activeNow"), "Active", "Art")
            assertTrue(freshMusicMgr.enqueueTrack(activeTrack, AudioQuality.Q128K))
            val activeId = MusicOfflineManager.itemIdFor(activeTrack.key)
            composeRule.runOnIdle { remountKey++ }
            composeRule.waitForIdle()
            val activeState = store.findById(activeId)!!.state
            assertTrue(
                "Re-entering after reconcile must not pause newly enqueued active download: $activeState",
                activeState == DownloadState.QUEUED || activeState == DownloadState.RESOLVING,
            )
            freshMusicMgr.remove(activeId)
        }

        // Lazy guard: neither jsSandboxPort nor animeDownloadManager was initialized!
        assertFalse("jsSandboxPort must remain lazy across cold reads", isLazyInitialized(application, "jsSandboxPort"))
        assertFalse("animeDownloadManager must remain lazy across music cold reads", isLazyInitialized(application, "animeDownloadManager"))

        resumeHold.complete(Unit)
        scope.cancel()
        httpClient.close()
    }

    @Test
    fun v8aAndV11a_musicPlayerScreenColdReadConvergesResumesAndStaysLazy() {
        val application = app()
        val store = application.offlineDownloadStore
        val musicDir = application.storagePaths.offlineDir(MusicDomainId)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resumeHold = CompletableDeferred<Unit>()
        val httpClient = HttpClient(MockEngine { respond(ByteArray(16), HttpStatusCode.OK) })
        val playerTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "playerCold"), "PlayerSong", "Art")
        val freshPlayerMgr = MusicOfflineManager(
            store = store,
            filePort = createPlatformMusicOfflineFilePort(musicDir.absolutePath),
            sourceProvider = dummyMusicProvider { _, q ->
                resumeHold.await()
                ResolvedAudioStream("https://cdn.example.com/p.mp3", q)
            },
            httpClient = httpClient,
            scope = scope,
        )
        val playerRow = freshPlayerMgr.buildDownloadItem(playerTrack, AudioQuality.Q128K)
            .copy(state = DownloadState.QUEUED, downloadedBytes = 55L)
        runBlocking { store.upsert(playerRow) }

        val emptyScripts = EmptyScripts()
        val emptyPlaylists = EmptyPlaylists()
        val prefs = MusicPreferences(MemKv())
        val succeedingPipeline = object : AudioResolutionPipeline {
            private val candidate = AudioResolutionCandidate(
                scriptId = "test-s1",
                scriptName = "TestScript",
                scriptVersion = "v1",
                quality = AudioQuality.Q128K,
                isFallback = false,
                isPrimary = true,
                fromTrackBinding = false,
            )
            override fun isAutoFallbackEnabled(): Boolean = false
            override suspend fun planCandidates(track: AudioTrack, preferredQuality: AudioQuality, manualOverrideScriptId: String?, excludeScriptIds: Set<String>) = listOf(candidate)
            override suspend fun selectPinnedCandidate(track: AudioTrack, preferredQuality: AudioQuality, scriptId: String, pinnedVersion: String?) = candidate
            override suspend fun resolveCandidate(track: AudioTrack, candidate: AudioResolutionCandidate, exactQuality: Boolean) = ResolvedAudioStream("https://cdn.example.com/stream.mp3", AudioQuality.Q128K)
            override suspend fun verifyScriptUnchanged(scriptId: String, expectedVersion: String): Boolean = true
            override suspend fun activePrimaryScriptRef(): Pair<String, String> = "test-s1" to "v1"
            override suspend fun peekPrimaryCandidate(track: AudioTrack, preferredQuality: AudioQuality) = candidate
            override suspend fun preResolveForNext(track: AudioTrack, preferredQuality: AudioQuality) = null
            override fun reportStreamFailure(trackKey: AudioTrackKey, scriptId: String, scriptVersion: String, nonAudio: Boolean) = Unit
            override fun recordTrackBinding(trackKey: AudioTrackKey, scriptId: String, scriptVersion: String) = Unit
            override fun clearFailureCache() = Unit
            override suspend fun effectiveSupportedPlatforms(): Set<String> = setOf("wy")
            override suspend fun canPlayTrack(track: AudioTrack): Boolean = true
            override fun observeSourceChanges(): Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()
            override fun notifyConfigChanged() = Unit
        }
        val controller = MusicPlaybackController(
            resolutionPipeline = succeedingPipeline,
            lyricsRepository = MusicLyricsRepository(
                lrclibClient = LrclibClient(httpClient, "1.0"),
                platformLyricsLookup = { null },
            ),
            offlineManager = freshPlayerMgr,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = FakeMusicBackend(),
            scope = scope,
        )
        controller.playTrack(playerTrack)

        composeRule.setContent {
            KiraStreamTheme {
                MusicPlayerScreen(
                    controller = controller,
                    playlistStore = emptyPlaylists,
                    scriptStore = emptyScripts,
                    offlineManager = freshPlayerMgr,
                    catalogService = MusicCatalogService(emptyList()),
                    onBack = {},
                    onOpenSources = {},
                    preferences = prefs,
                )
            }
        }
        composeRule.waitUntil(3_000L) {
            runBlocking { store.findById(playerRow.id)?.state == DownloadState.PAUSED }
        }
        composeRule.waitForIdle()
        // Button must render Download icon (no stuck spinner) and clicking must resume ("继续下载")
        composeRule.onNodeWithContentDescription("下载").assertIsDisplayed()
        composeRule.onNodeWithTag("music_player_download_btn").performClick()
        composeRule.waitUntil(3_000L) {
            val st = runBlocking { store.findById(playerRow.id)?.state }
            st == DownloadState.QUEUED || st == DownloadState.RESOLVING
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("继续下载").assertIsDisplayed()
        composeRule.onNodeWithText("已加入离线下载").assertDoesNotExist()

        // Lazy guard: neither jsSandboxPort nor animeDownloadManager was initialized!
        assertFalse("jsSandboxPort must remain lazy across MusicPlayerScreen cold read", isLazyInitialized(application, "jsSandboxPort"))
        assertFalse("animeDownloadManager must remain lazy across MusicPlayerScreen cold read", isLazyInitialized(application, "animeDownloadManager"))

        resumeHold.complete(Unit)
        scope.cancel()
        httpClient.close()
    }

    /**
     * V-9.a & V-11.a (Anime cold read on REAL DetailScreen + mixed 4-type LibraryHubScreen UI + non-empty lazy guard):
     */
    @Test
    fun v9aAndV11a_detailScreenColdReadMixedLibraryUiAndNonEmptyLazyGuard() {
        val application = app()
        val root = Files.createTempDirectory("kira_v9a_").toFile()
        val roomDb = Room.inMemoryDatabaseBuilder(application, KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
        val gatewayInitCalled = AtomicBoolean(false)
        val lazyGateway = RealMedia3DownloadGateway {
            gatewayInitCalled.set(true)
            error("DownloadManager must stay lazy on DetailScreen & LibraryHubScreen cold reads!")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            // 1) Mount REAL DetailScreen with non-empty Room (blank-URI QUEUED + handed-off DOWNLOADING)
            val detailManager = AnimeOfflineManager(
                store = store,
                manifestsDir = File(root, "manifests_detail"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { CandidateResult.PageFailure },
                gateway = lazyGateway,
                scope = scope,
            )
            val orphanId = AnimeOfflineManager.buildDownloadId(400602L, "1")
            val handedOffId = AnimeOfflineManager.buildDownloadId(400602L, "2")
            runBlocking {
                store.upsert(
                    OfflineDownloadItem(
                        id = orphanId,
                        domainId = AnimeDomainId,
                        groupId = "400602",
                        groupTitle = "葬送的芙莉莲",
                        itemKey = "1",
                        title = "第 1 话",
                        state = DownloadState.QUEUED,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(
                                bgmId = 400602L,
                                episodeId = "1",
                                episodeIndex = 0,
                                episodeTitle = "第 1 话",
                                ruleName = "OfflineRule",
                                requestUri = "",
                                customCacheKey = orphanId,
                                isHls = false,
                            ),
                        ),
                    ),
                )
                store.upsert(
                    OfflineDownloadItem(
                        id = handedOffId,
                        domainId = AnimeDomainId,
                        groupId = "400602",
                        groupTitle = "葬送的芙莉莲",
                        itemKey = "2",
                        title = "第 2 话",
                        state = DownloadState.DOWNLOADING,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(
                                bgmId = 400602L,
                                episodeId = "2",
                                episodeIndex = 1,
                                episodeTitle = "第 2 话",
                                ruleName = "OfflineRule",
                                requestUri = "https://cdn.example.com/ep2.mp4",
                                customCacheKey = handedOffId,
                                isHls = false,
                            ),
                        ),
                    ),
                )
            }

            val detailRepo = object : CatalogRepository {
                override suspend fun getCalendar(forceRefresh: Boolean) = CatalogResult.Success(emptyList<io.github.red060324.kirastream.domain.model.CalendarDay>())
                override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean) = CatalogResult.Success(
                    AnimeDetail(
                        anime = AnimeSummary(bgmId, "Frieren", "葬送的芙莉莲", "", 5, "2024-01-01", 9.0, 1000, rank = 1),
                        summary = "简介",
                        tags = listOf("奇幻"),
                        episodes = listOf(EpisodeItem(1L, 1.0, "EP1", "第 1 话", "2024-01-01", "24:00")),
                        officialSites = emptyList(),
                        demoStreamUrl = "",
                    ),
                )
                override suspend fun searchAnimes(query: String, limit: Int, tag: String) = CatalogResult.Success(emptyList<AnimeSummary>())
            }
            val detailVm = DetailViewModel(400602L, detailRepo)

            composeRule.setContent {
                KiraStreamTheme {
                    DetailScreen(
                        seed = null,
                        viewModel = detailVm,
                        ruleStore = application.ruleStore,
                        ruleEngine = application.ruleEngine,
                        libraryStore = application.libraryStore,
                        offlineManager = detailManager,
                        onBack = {},
                        onLaunchPlayback = {},
                        onNavigateToRuleManager = {},
                        onFindSimilarWithAi = {},
                    )
                }
            }
            composeRule.waitUntil(3_000L) {
                runBlocking { store.findById(orphanId)?.state == DownloadState.FAILED }
            }
            runBlocking {
                assertEquals(DownloadState.FAILED, store.findById(orphanId)!!.state)
                assertEquals(AnimeOfflineManager.ORPHANED_RESOLVE_ERROR_MESSAGE, store.findById(orphanId)!!.errorReason)
                assertEquals(DownloadState.DOWNLOADING, store.findById(handedOffId)!!.state)
            }
            assertFalse("DetailScreen cold read on non-empty Room must NOT init DownloadManager", gatewayInitCalled.get())
            assertFalse("DetailScreen cold read must NOT init jsSandboxPort", isLazyInitialized(application, "jsSandboxPort"))
        } finally {
            scope.cancel()
            roomDb.close()
            root.deleteRecursively()
        }
    }

    @Config(sdk = [34], qualifiers = "w320dp-h1200dp-xhdpi", application = KiraStreamApp::class)
    @Test
    fun v9a_libraryHubScreenMixedFourRowTypesPreserveValidControlsAndReplaceDeadButtons() {
        val application = app()
        val root = Files.createTempDirectory("kira_v9a_mixed_").toFile()
        val mixedGateway = RecordingGateway()
        val mixedStoreDb = Room.inMemoryDatabaseBuilder(application, KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val mixedStore = RoomOfflineDownloadStore(mixedStoreDb.offlineDownloadDao())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val inProcessRetryResolve = AtomicInteger(0)
            var inProcessFailFirst = true
            val mixedManager = AnimeOfflineManager(
                store = mixedStore,
                manifestsDir = File(root, "manifests_mixed"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = {
                    inProcessRetryResolve.incrementAndGet()
                    if (inProcessFailFirst) {
                        CandidateResult.PageFailure
                    } else {
                        CandidateResult.Found(
                            SniffedMediaStream(
                                streamUrl = "https://cdn.example.com/inproc.mp4",
                                isHls = false,
                                referer = "",
                                userAgent = "UA",
                            ),
                        )
                    }
                },
                gateway = mixedGateway,
                scope = scope,
            )

            // Seed in-process failed row (retains pendingRequests!)
            val inProcReq = AnimeEpisodeDownloadRequest(
                bgmId = 100L, animeTitle = "测试番", coverUrl = "",
                episodeId = "4", episodeIndex = 3, episodeTitle = "第 4 话（同进程失败）",
                episodePageUrl = "https://anime.example.com/4", rule = sampleRule(), detailUrl = "https://anime.example.com/d/100",
            )
            val inProcId = AnimeOfflineManager.buildDownloadId(100L, "4")
            runBlocking {
                mixedManager.enqueueEpisodes(listOf(inProcReq))
            }
            composeRule.waitUntil(3_000L) {
                runBlocking { mixedStore.findById(inProcId)?.state == DownloadState.FAILED }
            }

            // Seed orphan bgmId=100 (PAUSED blank URI), orphan bgmId=0 (FAILED blank URI), and Media3 handed-off PAUSED + FAILED
            val orphan100Id = AnimeOfflineManager.buildDownloadId(100L, "1")
            val orphan0Id = AnimeOfflineManager.buildDownloadId(0L, "9")
            val media3PausedId = AnimeOfflineManager.buildDownloadId(100L, "2")
            val media3FailedId = AnimeOfflineManager.buildDownloadId(100L, "3")
            runBlocking {
                mixedStore.upsert(
                    OfflineDownloadItem(
                        id = orphan100Id, domainId = AnimeDomainId, groupId = "100", groupTitle = "测试番",
                        itemKey = "1", title = "第 1 话（重启孤儿）", state = DownloadState.PAUSED,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(100L, "1", 0, "第 1 话", requestUri = "", customCacheKey = orphan100Id, isHls = false),
                        ),
                    ),
                )
                mixedStore.upsert(
                    OfflineDownloadItem(
                        id = orphan0Id, domainId = AnimeDomainId, groupId = "0", groupTitle = "未知番",
                        itemKey = "9", title = "第 9 话（无bgmId孤儿）", state = DownloadState.FAILED,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(0L, "9", 0, "第 9 话", requestUri = "", customCacheKey = orphan0Id, isHls = false),
                        ),
                    ),
                )
                mixedStore.upsert(
                    OfflineDownloadItem(
                        id = media3PausedId, domainId = AnimeDomainId, groupId = "100", groupTitle = "测试番",
                        itemKey = "2", title = "第 2 话（Media3暂停）", state = DownloadState.PAUSED,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(100L, "2", 1, "第 2 话", requestUri = "https://cdn.example.com/m2.mp4", customCacheKey = media3PausedId, isHls = false),
                        ),
                    ),
                )
                mixedStore.upsert(
                    OfflineDownloadItem(
                        id = media3FailedId, domainId = AnimeDomainId, groupId = "100", groupTitle = "测试番",
                        itemKey = "3", title = "第 3 话（Media3失败）", state = DownloadState.FAILED,
                        localRef = KtorApiJson.encodeToString(
                            AnimeOfflinePayload(100L, "3", 2, "第 3 话", requestUri = "https://cdn.example.com/m3.mp4", customCacheKey = media3FailedId, isHls = false),
                        ),
                    ),
                )
            }

            val openedBgmIds = CopyOnWriteArrayList<Long>()
            composeRule.setContent {
                KiraStreamTheme {
                    LibraryHubScreen(
                        libraryStore = application.libraryStore,
                        offlineManager = mixedManager,
                        initialSegment = LibrarySegment.OFFLINE,
                        segmentSyncNonce = 0,
                        onOpenAnime = { openedBgmIds.add(it) },
                        onLaunchOfflinePlayback = {},
                        offlineStore = mixedStore,
                        initialOfflineDomain = AnimeDomainId,
                    )
                }
            }
            composeRule.waitForIdle()

            // Exactly 1 "去详情重选" (for orphan100; orphan0 has bgmId=0 so omitted!),
            // Exactly 1 "继续下载" (for media3PausedId),
            // Exactly 2 "重试下载" (for media3FailedId + inProcId)!
            composeRule.onAllNodesWithContentDescription("去详情重选").assertCountEquals(1)
            composeRule.onAllNodesWithContentDescription("继续下载").assertCountEquals(1)
            composeRule.onAllNodesWithContentDescription("重试下载").assertCountEquals(2)

            // Click "去详情重选" -> navigates to bgmId=100
            composeRule.onNodeWithContentDescription("去详情重选").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(100L), openedBgmIds)

            // Click "继续下载" -> resumes Media3 handed-off row
            composeRule.onNodeWithContentDescription("继续下载").performClick()
            composeRule.waitUntil(2_000L) { mixedGateway.resumed.contains(media3PausedId) }

            // Click "重试下载" on Media3 failed + in-process failed -> both genuinely work!
            inProcessFailFirst = false
            composeRule.onAllNodesWithContentDescription("重试下载")[0].performClick()
            composeRule.waitUntil(3_000L) {
                composeRule.onAllNodesWithContentDescription("重试下载").fetchSemanticsNodes().size == 1
            }
            composeRule.onAllNodesWithContentDescription("重试下载")[0].performClick()
            composeRule.waitUntil(3_000L) {
                mixedGateway.added.any { it.id == media3FailedId } && mixedGateway.added.any { it.id == inProcId }
            }
            assertTrue(mixedGateway.added.any { it.id == media3FailedId })
            assertTrue(mixedGateway.added.any { it.id == inProcId })
            assertTrue(inProcessRetryResolve.get() >= 2)
        } finally {
            scope.cancel()
            mixedStoreDb.close()
            root.deleteRecursively()
        }
    }

    /**
     * V-10.a (AnimeOfflineManager concurrency & lifecycle):
     */
    @Test
    fun v10a_animeConcurrencyNoStarvationTimeoutNoPreemptAndRetryRecovery() = runBlocking {
        val application = app()
        val root = Files.createTempDirectory("kira_v10a_").toFile()
        val roomDb = Room.inMemoryDatabaseBuilder(application, KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
        val gateway = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            // 1) 2-ep batch: ep1 fails -> ep2 proceeds without starvation; retry(ep1) recovers
            var ep1Fail = true
            val batchMgr = AnimeOfflineManager(
                store = store,
                manifestsDir = File(root, "m1"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { req ->
                    if (req.episodeId == "1" && ep1Fail) {
                        CandidateResult.PageFailure
                    } else {
                        CandidateResult.Found(
                            SniffedMediaStream(
                                streamUrl = "https://cdn.example.com/ep${req.episodeId}.mp4",
                                isHls = false,
                                referer = "",
                                userAgent = "UA",
                            ),
                        )
                    }
                },
                gateway = gateway,
                scope = scope,
            )
            val r1 = AnimeEpisodeDownloadRequest(500L, "B", "", "1", 0, "E1", "https://e/1", sampleRule(), "https://d")
            val r2 = r1.copy(episodeId = "2", episodeIndex = 1, episodeTitle = "E2", episodePageUrl = "https://e/2")
            val id1 = AnimeOfflineManager.buildDownloadId(500L, "1")
            val id2 = AnimeOfflineManager.buildDownloadId(500L, "2")
            assertEquals(2, batchMgr.enqueueEpisodes(listOf(r1, r2)))

            var tries = 0
            while ((store.findById(id1)?.state != DownloadState.FAILED || store.findById(id2)?.state != DownloadState.DOWNLOADING) && tries++ < 100) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.FAILED, store.findById(id1)?.state)
            assertEquals(DownloadState.DOWNLOADING, store.findById(id2)?.state)
            assertTrue("ep1 failed must still be retryable in-process", batchMgr.canRetryOrResume(store.findById(id1)!!))

            ep1Fail = false
            batchMgr.retry(id1)
            tries = 0
            while (store.findById(id1)?.state != DownloadState.DOWNLOADING && tries++ < 100) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.DOWNLOADING, store.findById(id1)?.state)
            assertTrue(gateway.added.any { it.id == id1 })

            // 2) Timeout on (ep3 RESOLVING + ep4 QUEUED) prevents ep4 race; both resume cleanly
            val ep3Entered = CompletableDeferred<Unit>()
            val ep3Hold = CompletableDeferred<CandidateResult>()
            val ep4StartedCount = AtomicInteger(0)
            var releaseAll = false
            val pauseMgr = AnimeOfflineManager(
                store = store,
                manifestsDir = File(root, "m2"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { req ->
                    if (req.episodeId == "4") ep4StartedCount.incrementAndGet()
                    if (req.episodeId == "3" && !releaseAll) {
                        ep3Entered.complete(Unit)
                        ep3Hold.await()
                    } else {
                        CandidateResult.Found(
                            SniffedMediaStream(
                                streamUrl = "https://cdn.example.com/ep${req.episodeId}.mp4",
                                isHls = false,
                                referer = "",
                                userAgent = "UA",
                            ),
                        )
                    }
                },
                gateway = gateway,
                scope = scope,
            )
            val r3 = r1.copy(bgmId = 501L, episodeId = "3", episodeTitle = "E3")
            val r4 = r1.copy(bgmId = 501L, episodeId = "4", episodeTitle = "E4")
            val id3 = AnimeOfflineManager.buildDownloadId(501L, "3")
            val id4 = AnimeOfflineManager.buildDownloadId(501L, "4")
            pauseMgr.enqueueEpisodes(listOf(r3, r4))
            ep3Entered.await()

            pauseMgr.onForegroundDataSyncTimeout()
            tries = 0
            while ((store.findById(id3)?.state != DownloadState.PAUSED || store.findById(id4)?.state != DownloadState.PAUSED) && tries++ < 100) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.PAUSED, store.findById(id3)?.state)
            assertEquals(DownloadState.PAUSED, store.findById(id4)?.state)
            assertEquals("ep4 must NOT jump ahead and start sniffing on timeout", 0, ep4StartedCount.get())

            releaseAll = true
            pauseMgr.resume(id3)
            pauseMgr.resume(id4)
            tries = 0
            while ((store.findById(id3)?.state != DownloadState.DOWNLOADING || store.findById(id4)?.state != DownloadState.DOWNLOADING) && tries++ < 120) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.DOWNLOADING, store.findById(id3)?.state)
            assertEquals(DownloadState.DOWNLOADING, store.findById(id4)?.state)

            // 3) Single RESOLVING mid-flight pause -> resume succeeds
            val ep5Entered = CompletableDeferred<Unit>()
            var ep5First = true
            val singlePauseMgr = AnimeOfflineManager(
                store = store,
                manifestsDir = File(root, "m3"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = {
                    if (ep5First) {
                        ep5First = false
                        ep5Entered.complete(Unit)
                        CompletableDeferred<CandidateResult>().await()
                    } else {
                        CandidateResult.Found(
                            SniffedMediaStream(
                                streamUrl = "https://cdn.example.com/ep5.mp4",
                                isHls = false,
                                referer = "",
                                userAgent = "UA",
                            ),
                        )
                    }
                },
                gateway = gateway,
                scope = scope,
            )
            val r5 = r1.copy(bgmId = 502L, episodeId = "5", episodeTitle = "E5")
            val id5 = AnimeOfflineManager.buildDownloadId(502L, "5")
            singlePauseMgr.enqueueEpisodes(listOf(r5))
            ep5Entered.await()
            singlePauseMgr.pause(id5)
            assertEquals(DownloadState.PAUSED, store.findById(id5)?.state)
            assertTrue(singlePauseMgr.canRetryOrResume(store.findById(id5)!!))

            singlePauseMgr.resume(id5)
            tries = 0
            while (store.findById(id5)?.state != DownloadState.DOWNLOADING && tries++ < 100) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.DOWNLOADING, store.findById(id5)?.state)

            // 4) Handed-off row untouched & deleted row never resurrected by ensureReconciled
            val coldMgr = AnimeOfflineManager(
                store = store,
                manifestsDir = File(root, "m4"),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { CandidateResult.PageFailure },
                gateway = gateway,
                scope = scope,
            )
            val deletedId = AnimeOfflineManager.buildDownloadId(503L, "9")
            store.upsert(
                OfflineDownloadItem(
                    id = deletedId, domainId = AnimeDomainId, groupId = "503", groupTitle = "Del",
                    itemKey = "9", title = "E9", state = DownloadState.QUEUED,
                    localRef = KtorApiJson.encodeToString(
                        AnimeOfflinePayload(503L, "9", 0, "E9", requestUri = "", customCacheKey = deletedId, isHls = false),
                    ),
                ),
            )
            coldMgr.remove(deletedId)
            coldMgr.ensureReconciled()
            assertNull("Removed item must not be resurrected", store.findById(deletedId))
            assertEquals("Handed-off Media3 item must not be mutated", DownloadState.DOWNLOADING, store.findById(id5)?.state)
            assertNotNull(store.findById(id2))
        } finally {
            scope.cancel()
            roomDb.close()
            root.deleteRecursively()
        }
    }
}
