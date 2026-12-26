package io.github.red060324.kirastream.data.music

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.LyricsLine
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Covers V-6.a, V-7.b, V-8.a, V-9.a (offline guard), and V-13.a using real SimpleCache + MusicStreamCache,
 * real KiraMusicService error-code whitelist & loadErrorHandlingPolicy, and real KiraStreamApp container wiring.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicFallbackAndServiceTest {

    private class MemKv : KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?) = (map[key] as? String) ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getBoolean(key: String, default: Boolean) = (map[key] as? Boolean) ?: default
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun getInt(key: String, default: Int) = (map[key] as? Int) ?: default
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun getFloat(key: String, default: Float) = (map[key] as? Float) ?: default
        override fun putFloat(key: String, value: Float) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class MemScripts : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { s -> s.isActive } }
        override suspend fun getScripts() = flow.value
        override suspend fun getActiveScript() = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String) = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val next = flow.value.filterNot { it.id == record.id }.map { if (activate) it.copy(isActive = false) else it }
            flow.value = next + record.copy(isActive = activate || record.isActive)
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }
        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class MemOfflineStore : OfflineDownloadStore {
        val items = MutableStateFlow<List<OfflineDownloadItem>>(emptyList())
        override fun observeAll(domainId: io.github.red060324.kirastream.core.domain.model.DomainId?) =
            items.map { list -> if (domainId == null) list else list.filter { it.domainId == domainId } }
        override fun observeByGroup(domainId: io.github.red060324.kirastream.core.domain.model.DomainId, groupId: String) =
            items.map { list -> list.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String) = items.value.firstOrNull { it.id == id }
        override suspend fun findByItemKey(domainId: io.github.red060324.kirastream.core.domain.model.DomainId, groupId: String, itemKey: String) =
            items.value.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) {
            items.value = items.value.filterNot { it.id == item.id } + item
        }
        override suspend fun deleteById(id: String) {
            items.value = items.value.filterNot { it.id == id }
        }
    }

    private class FakeOfflineFiles : MusicOfflineFilePort {
        override fun ensureTracksDir() {}
        override fun partLength(partFileName: String) = 0L
        override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) {}
        override fun truncatePart(partFileName: String) {}
        override fun deletePart(partFileName: String) {}
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String) = false
        override fun finalExists(finalFileName: String) = false
        override fun finalLength(finalFileName: String) = 0L
        override fun absoluteFinalPath(finalFileName: String) = "/tmp/$finalFileName"
        override fun deleteFinal(finalFileName: String) {}
        override fun listPartFileNames() = emptyList<String>()
    }

    private class RecordingBackend : MusicPlayerBackend {
        var playing = false
        var posMs = 0L
        var durMs = 240_000L
        var lastTrack: AudioTrack? = null
        var lastUri: String? = null
        var lastCacheKey: String? = null
        var lastStartPosMs: Long = -1L
        var playCalls = 0

        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            playCalls++
            lastTrack = track
            lastUri = uri
            lastCacheKey = customCacheKey
            lastStartPosMs = startPositionMs
            posMs = startPositionMs
            durMs = track.durationMs.takeIf { it > 0 } ?: 240_000L
            playing = true
        }
        override fun setPlayWhenReady(play: Boolean) { playing = play }
        override fun seekTo(positionMs: Long) { posMs = positionMs }
        override fun stopAndClear() { playing = false }
        override fun currentPositionMs() = posMs
        override fun currentDurationMs() = durMs
        override fun hasMedia() = lastUri != null
        override fun isRunning() = playing
    }

    private fun track(platform: String, id: String, title: String = "晴天", artist: String = "周杰伦", durationMs: Long = 240_000L) =
        AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform, id),
            title = title,
            artist = artist,
            durationMs = durationMs,
        )

    private fun script(id: String, name: String, platforms: List<String>, raw: String = "//$id", active: Boolean = false) =
        LxScriptRecord(
            id = id,
            metadata = LxScriptMetadata(name = name),
            rawScript = raw,
            supportedSources = platforms.map { LxPlatformCapability(it, listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC)) },
            isActive = active,
        )

    private suspend fun await(timeoutMs: Long = 5_000L, cond: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!cond()) delay(10L)
        }
    }

    private fun createRealStreamCache(): Triple<SimpleCache, StandaloneDatabaseProvider, MusicStreamCache> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = StandaloneDatabaseProvider(app)
        val disk = SimpleCache(Files.createTempDirectory("kira_sc_").toFile(), NoOpCacheEvictor(), db)
        val sampleAudio = ByteArray(16_384) { (it % 251).toByte() }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val range = req.header("Range")
            val start = range?.substringAfter("=")?.substringBefore("-")?.toIntOrNull() ?: 0
            val end = minOf(sampleAudio.lastIndex, range?.substringAfter("-")?.toIntOrNull() ?: sampleAudio.lastIndex)
            val builder = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .message("OK")
                .header("Cache-Control", "public, immutable, max-age=3600")
                .header("ETag", "\"v1\"")
            if (range != null) {
                builder.code(206)
                    .header("Content-Range", "bytes $start-$end/${sampleAudio.size}")
                    .body(sampleAudio.copyOfRange(start, end + 1).toResponseBody())
            } else {
                builder.code(200)
                    .body(sampleAudio.toResponseBody())
            }
            builder.build()
        }.build()
        return Triple(disk, db, MusicStreamCache(disk, http))
    }

    @Test
    fun v7b_containerWiring_injectsCatalogService_andPreservesLazyQuickJs() {
        val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
        val lazyField = KiraStreamApp::class.java.getDeclaredField("jsSandboxPort\$delegate").apply { isAccessible = true }
        val lazyDelegate = lazyField.get(app) as Lazy<*>
        assertFalse("QuickJs sandbox must stay lazily uninitialized on app startup", lazyDelegate.isInitialized())
        assertSame(
            "KiraStreamApp must wire musicCatalogService into musicPlaybackController",
            app.musicCatalogService,
            app.musicPlaybackController.catalogService,
        )
        assertFalse("Accessing controller wiring must not eagerly boot QuickJs", lazyDelegate.isInitialized())
    }

    @Test
    fun v6a_samePlatformPlaybackErrors_invalidateRealCache_fallback_andUpgradeSnapshotScript(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("v6a_").toFile()
        val (disk, db, streamCache) = createRealStreamCache()
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            scripts.saveScript(script("sA", "主源A", listOf("wy"), "//A-v1", active = true), activate = true)
            scripts.saveScript(script("sB", "备源B", listOf("wy"), "//B"), activate = false)
            scripts.saveScript(script("sC", "备源C", listOf("wy"), "//C"), activate = false)
            prefs.setScriptPriorityOrder(listOf("sA", "sB", "sC"))

            val resolved = mutableListOf<String>()
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolved += "${script.id}:${script.rawScript}"
                    return ResolvedAudioStream("https://cdn.invalid/${script.id}/${track.key.trackId}.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val lyricsRepo = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })), { null })
            val backend = RecordingBackend()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = MusicQueueStore(dir, scope),
                streamCache = { streamCache },
                catalogService = null,
            )

            val t1 = track("wy", "song_1")
            controller.playTrack(t1)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sA" }

            // Populate real SimpleCache entry for sA and confirm audio so lookup() is non-null before failure
            val idA = requireNotNull(backend.lastCacheKey)
            val ds = streamCache.factory(idA, backend.lastUri!!, emptyMap()).createDataSource()
            ds.open(DataSpec.Builder().setUri("music://stream").build())
            val buf = ByteArray(16_384)
            while (ds.read(buf, 0, buf.size) > 0) { /* drain */ }
            ds.close()
            streamCache.confirmAudio(idA)
            assertNotNull("Cache must be populated before failure", streamCache.lookup(idA))

            // 1) Non-expired 403 on A -> invalidates real cache & cascades to B -> 500/decode error on B -> cascades to C!
            controller.onBackendError(httpCode = 403)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sB" }
            assertNull("Failed sA entry must be invalidated in real MusicStreamCache", streamCache.lookup(idA))

            controller.onBackendError(httpCode = 500)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sC" }
            assertEquals(listOf("sA://A-v1", "sB://B", "sC://C"), resolved)
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("备源C"))
            assertEquals("sC", prefs.getTrackSourceBinding(t1.key.serialized)?.scriptId)

            // 2) Second play hits bound sC directly with zero A/B calls
            resolved.clear()
            controller.playTrack(t1)
            await { controller.state.value.isPlaying && resolved.size == 1 }
            assertEquals(listOf("sC://C"), resolved)

            // 3) catalogService == null all-failed terminates with MusicError.NetworkFailure
            val tFail = track("wy", "all_fail")
            controller.playTrack(tFail)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sA" }
            controller.onBackendError(httpCode = 403)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sB" }
            controller.onBackendError(httpCode = 500)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sC" }
            controller.onBackendError(httpCode = 502)
            await { !controller.state.value.isResolving && controller.state.value.error != null }
            assertTrue(controller.state.value.error is MusicError.NetworkFailure)

            // 4) Snapshot restore when script sA upgraded v1 -> v2 must NOT poison or exclude healthy sA(v2)!
            val snapDir = Files.createTempDirectory("v6a_snap_").toFile()
            val snapStore = MusicQueueStore(snapDir, scope)
            val snapTrack = track("wy", "snap_upgrade")
            val oldState = MusicPlaybackUiState(
                queue = listOf(snapTrack),
                currentIndex = 0,
                activeScriptId = "sA",
                scriptVersion = "stale_v1_hash",
                positionMs = 12_000L,
            )
            snapStore.save(oldState)
            delay(80L)
            scripts.saveScript(script("sA", "主源A", listOf("wy"), "//A-v2", active = true), activate = true)
            resolved.clear()
            val restoredController = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = snapStore,
                streamCache = { streamCache },
            )
            await { restoredController.state.value.hasActiveTrack }
            assertTrue(restoredController.resume())
            await { restoredController.state.value.isPlaying }
            assertEquals("sA", restoredController.state.value.activeScriptId)
            assertEquals(listOf("sA://A-v2"), resolved)

            // 5) Snapshot restore where primary script fails resolution cascades to backup sB!
            val failSnapDir = Files.createTempDirectory("v6a_snap_fail_").toFile()
            val failSnapStore = MusicQueueStore(failSnapDir, scope)
            val snapFailTrack = track("wy", "snap_first_fail")
            failSnapStore.save(
                MusicPlaybackUiState(
                    queue = listOf(snapFailTrack),
                    currentIndex = 0,
                    activeScriptId = "sA",
                    scriptVersion = io.github.red060324.kirastream.music.provider.scriptVersionHash("//A-v2"),
                    positionMs = 8_000L,
                ),
            )
            delay(80L)
            val failingSandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    if (script.id == "sA") throw MusicDomainException(MusicError.NetworkFailure(500, "sA snap fail"))
                    return ResolvedAudioStream("https://cdn.invalid/${script.id}/${track.key.trackId}.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val failProvider = LxScriptProvider(scripts, { failingSandbox }, prefs)
            val failPipeline = DefaultAudioResolutionPipeline(scripts, failProvider, prefs)
            val failSnapController = MusicPlaybackController(
                resolutionPipeline = failPipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = failSnapStore,
                streamCache = { streamCache },
            )
            await { failSnapController.state.value.hasActiveTrack }
            assertTrue(failSnapController.resume())
            await { failSnapController.state.value.isPlaying && failSnapController.state.value.activeScriptId == "sB" }
            assertEquals(8_000L, backend.lastStartPosMs)
            failSnapDir.deleteRecursively()
            snapDir.deleteRecursively()
        } finally {
            scope.cancel()
            disk.release()
            db.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun v7b_crossPlatformOptionB_multiPlatformScript_cacheHole_quality_detachedResume_lyrics_andRepeatOne(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("v7b_").toFile()
        val (disk, db, streamCache) = createRealStreamCache()
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            // Single multi-platform aggregate script S1 supporting BOTH wy and tx!
            scripts.saveScript(script("s1", "聚合源S1", listOf("wy", "tx"), "//s1", active = true), activate = true)

            val resolvedCalls = mutableListOf<String>()
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolvedCalls += "${script.id}:${track.key.sourceCode}:${track.key.trackId}:${quality.code}"
                    if (track.key.sourceCode == "wy") {
                        throw MusicDomainException(MusicError.NetworkFailure(403, "wy blocked"))
                    }
                    return ResolvedAudioStream("https://cdn.invalid/${track.key.sourceCode}/${track.key.trackId}/${quality.code}.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val searchCalls = AtomicInteger(0)
            val txAdapter = object : MusicCatalogPlatform {
                override val platform: MusicPlatform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
                    searchCalls.incrementAndGet()
                    // Return 10 candidates: cand1 (239s -> ranks #1), cand2 (228s -> ranks #2), cand3..cand10 + DJ noise
                    return buildList {
                        add(track("tx", "noise_dj", "晴天 (DJ版)", "周杰伦", 240_000L))
                        add(track("tx", "cand1", "晴天", "周杰伦", 239_000L))
                        add(track("tx", "cand2", "晴天", "周杰伦", 228_000L))
                        for (i in 3..10) add(track("tx", "cand$i", "晴天", "周杰伦", 226_000L))
                    }
                }
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val catalogService = MusicCatalogService(listOf(txAdapter))

            // Dual-order lyrics control: origin lyrics gated (Order A: late null) then instant null (Order B: early null)
            var originLyricsGate: CompletableDeferred<LyricsDocument?>? = CompletableDeferred()
            val txLyrics = LyricsDocument(lines = listOf(LyricsLine(1_000L, "TX 回落歌词")), sourceLabel = "QQ音乐")
            val lyricsRepo = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { t ->
                    when (t.key.sourceCode) {
                        "wy" -> originLyricsGate?.await()
                        "tx" -> txLyrics
                        else -> null
                    }
                },
            )

            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val backend = RecordingBackend()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = MusicQueueStore(dir, scope),
                streamCache = { streamCache },
                catalogService = catalogService,
            )

            val wyOrigin = track("wy", "1001", "晴天", "周杰伦", durationMs = 240_000L)
            controller.playTrack(wyOrigin)
            await { controller.state.value.isPlaying && controller.state.value.fallbackPlaybackTrack != null }

            val firstFallback = controller.state.value.fallbackPlaybackTrack!!
            assertEquals("tx", firstFallback.key.sourceCode)
            assertEquals("Cross-platform search must execute once per round", 1, searchCalls.get())
            assertEquals("Queue slot must stay on originTrack", wyOrigin.key, controller.state.value.currentTrack?.key)
            assertEquals("Backend mediaId/metadata must stay on originTrack", wyOrigin.key, backend.lastTrack?.key)
            assertTrue("Cache key must isolate playbackTrack", controller.state.value.lastCacheKey.orEmpty().contains(":tx:"))
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("QQ音乐"))
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("聚合源S1"))
            assertNull("Must NEVER write originTrack single-track binding for cross-platform fallback", prefs.getTrackSourceBinding(wyOrigin.key.serialized))

            // Snapshot must NOT persist mismatched cross-platform scriptId/scriptVersion
            val snap = MusicQueueSnapshot.from(controller.state.value)
            assertEquals(wyOrigin.key.serialized, snap.trackKey)
            assertNull(snap.scriptId)
            assertNull(snap.scriptVersion)

            // Order A lyrics fallback: origin returns null AFTER cross-platform start()
            originLyricsGate!!.complete(null)
            await { controller.state.value.lyrics?.lines?.firstOrNull()?.text == "TX 回落歌词" }

            // Real resolveMissingBytes() hole fill on cross-platform playback must pass fresh.identity == source.identity!
            val onHole = requireNotNull(controller.resolveMissingBytes())
            val holeFilled = onHole.invoke()
            assertTrue(holeFilled.url.contains("/tx/${firstFallback.key.trackId}/"))

            // Quality switch (1st: FLAC) & 2nd quality switch (Q320K) preserve originTrack mediaId & fallbackPlaybackTrack!
            backend.posMs = 30_000L
            controller.switchQuality(AudioQuality.FLAC)
            await { !controller.state.value.isResolving && controller.state.value.activeQuality == AudioQuality.FLAC }
            assertEquals(wyOrigin.key, backend.lastTrack?.key)
            assertEquals(firstFallback.key, controller.state.value.fallbackPlaybackTrack?.key)
            assertTrue(controller.state.value.lastCacheKey.orEmpty().contains(":tx:${firstFallback.key.trackId}:flac"))

            controller.switchQuality(AudioQuality.Q320K)
            await { !controller.state.value.isResolving && controller.state.value.activeQuality == AudioQuality.Q320K }
            assertEquals(wyOrigin.key, backend.lastTrack?.key)
            assertEquals(firstFallback.key, controller.state.value.fallbackPlaybackTrack?.key)
            assertTrue(controller.state.value.lastCacheKey.orEmpty().contains(":tx:${firstFallback.key.trackId}:320k"))

            // Playback error (500) on cand1 (239s) advances to cand2 (228s) WITHOUT re-searching (searchCalls stays 1!) and clamps 235s -> 0L!
            backend.posMs = 235_000L
            controller.seekTo(235_000L)
            controller.onBackendError(httpCode = 500)
            await { controller.state.value.isPlaying && controller.state.value.fallbackPlaybackTrack?.key != firstFallback.key }
            assertEquals("Multi-hop cross-platform playback failure must NOT re-search", 1, searchCalls.get())
            val secondFallback = controller.state.value.fallbackPlaybackTrack!!
            assertEquals("tx", secondFallback.key.sourceCode)
            assertEquals(228_000L, secondFallback.durationMs)
            assertEquals("Mid-track position 235s >= target duration 228s - 3s must clamp to 0L", 0L, backend.lastStartPosMs)

            // onServiceDetached() + resume() resumes cleanly without mismatching tx script to wy origin!
            controller.onServiceDetached()
            assertFalse(controller.state.value.isPlaying)
            assertTrue(controller.resume())
            await { controller.state.value.isPlaying }
            assertEquals(secondFallback.key, controller.state.value.fallbackPlaybackTrack?.key)

            // REPEAT_ONE restart must NOT re-emit cross-platform switch notice
            controller.setPlayMode(PlayMode.REPEAT_ONE)
            controller.clearStatusNotice()
            controller.onTrackEnded()
            await { controller.state.value.isPlaying }
            assertNull("REPEAT_ONE must not spam switch notice", controller.state.value.statusNotice)

            // Order B lyrics fallback: origin lyrics returns null BEFORE cross-platform start()
            originLyricsGate = null
            val wyOrigin2 = track("wy", "1002", "晴天", "周杰伦", durationMs = 240_000L)
            controller.playTrack(wyOrigin2)
            await { controller.state.value.isPlaying && controller.state.value.lyrics?.lines?.firstOrNull()?.text == "TX 回落歌词" }
        } finally {
            scope.cancel()
            disk.release()
            db.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun v8a_v9a_v13a_serviceErrorWhitelist_timeout_cancel_retryPolicy_offlineGuard_andLinkRecovery(): Unit = runBlocking {
        // 1) Explicit whitelist in KiraMusicService.isSourcePlaybackError
        val nonSourceCodes = listOf(
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )
        for (code in nonSourceCodes) {
            val ex = PlaybackException("local_$code", null, code)
            assertFalse("Error code $code must be classified as non-source error", KiraMusicService.isSourcePlaybackError(ex))
        }
        val sourceCodes = listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        for (code in sourceCodes) {
            val ex = PlaybackException("src_$code", null, code)
            assertTrue("Error code $code must be classified as source error", KiraMusicService.isSourcePlaybackError(ex))
        }

        // 1b) Real Robolectric KiraMusicService Player.Listener.onPlayerError wiring check
        val svcController = Robolectric.buildService(KiraMusicService::class.java).create()
        val realService = svcController.get()
        try {
            val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
            val probeTrack = track("wy", "svc_error_probe")
            realService.playResolvedSource(
                track = probeTrack,
                uri = "file:///nonexistent_probe.mp3",
                headers = emptyMap(),
                customCacheKey = null,
                isOfflineLocalFile = true,
                startPositionMs = 0L,
            )
            val listenerField = KiraMusicService::class.java.getDeclaredField("listener").apply { isAccessible = true }
            val registeredListener = listenerField.get(realService) as androidx.media3.common.Player.Listener
            assertNotNull("KiraMusicService must register Player.Listener on playResolvedSource", registeredListener)
            // Dispatching non-source AUDIO_TRACK_OFFLOAD_WRITE_FAILED through real listener must not crash or trigger fallback
            registeredListener.onPlayerError(
                PlaybackException("offload_fail", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED),
            )
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        } finally {
            svcController.destroy()
        }

        // 2) loadErrorHandlingPolicy: 500/502 direct & wrapped -> TIME_UNSET; IO errorCount=1 retries, errorCount=2 -> TIME_UNSET
        val policy = KiraMusicService.loadErrorHandlingPolicy()
        val defaultPolicy = DefaultLoadErrorHandlingPolicy()
        fun info(ex: IOException, count: Int) = LoadErrorHandlingPolicy.LoadErrorInfo(
            androidx.media3.exoplayer.source.LoadEventInfo(0L, DataSpec.Builder().setUri("music://stream").build(), 0L),
            androidx.media3.exoplayer.source.MediaLoadData(C.DATA_TYPE_MEDIA),
            ex,
            count,
        )
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(MusicStreamHttpException(500), 1)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(IOException("wrapped", MusicStreamHttpException(502)), 1)))
        val ioRetry1 = policy.getRetryDelayMsFor(info(IOException("transient"), 1))
        assertTrue("Generic IO errorCount=1 should allow 1 transient retry", ioRetry1 != C.TIME_UNSET && ioRetry1 == defaultPolicy.getRetryDelayMsFor(info(IOException("transient"), 1)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(IOException("persistent"), 2)))

        // 3) Controller tests: sourceError=false isolation, deterministic 150ms timeout, external cancel, offline guard, dual-mode link recovery
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("v8a_").toFile()
        val (disk, db, streamCache) = createRealStreamCache()
        try {
            val prefs = MusicPreferences(MemKv())
            val scripts = MemScripts()
            scripts.saveScript(script("s1", "主源1", listOf("wy", "tx"), "//s1", active = true), activate = true)
            scripts.saveScript(script("s2", "备源2", listOf("wy"), "//s2"), activate = false)
            prefs.setScriptPriorityOrder(listOf("s1", "s2"))

            val clock = AtomicLong(System.currentTimeMillis())
            var failAllWy = false
            var failS1Wy = false
            var failS2WyResolve = false
            val resolvedLog = mutableListOf<String>()
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolvedLog += "${script.id}:${track.key.sourceCode}:${track.key.trackId}"
                    if (track.key.sourceCode == "wy" && failAllWy) throw MusicDomainException(MusicError.NetworkFailure(500, "down"))
                    if (track.key.sourceCode == "wy" && script.id == "s1" && failS1Wy) throw MusicDomainException(MusicError.NetworkFailure(403, "s1 bad"))
                    if (track.key.sourceCode == "wy" && script.id == "s2" && failS2WyResolve) throw MusicDomainException(MusicError.NetworkFailure(500, "s2 refresh fail"))
                    return ResolvedAudioStream(
                        url = "https://cdn.invalid/${script.id}/${track.key.trackId}.mp3",
                        quality = quality,
                        expiresAtEpochMs = clock.get() + 60_000L,
                    )
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }

            val crossSearchCount = AtomicInteger(0)
            var searchGate: CompletableDeferred<List<AudioTrack>>? = null
            val txAdapter = object : MusicCatalogPlatform {
                override val platform: MusicPlatform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
                    crossSearchCount.incrementAndGet()
                    return searchGate?.await() ?: emptyList()
                }
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val catalogService = MusicCatalogService(listOf(txAdapter))
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs, now = clock::get)
            val offlineStore = MemOfflineStore()
            val offlineMgr = MusicOfflineManager(offlineStore, FakeOfflineFiles(), provider, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), scope, resolutionPipeline = pipeline)
            val lyricsRepo = MusicLyricsRepository(LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })), { null })
            val backend = RecordingBackend()
            val focus = InMemoryMediaFocusCoordinator()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = focus,
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = MusicQueueStore(dir, scope),
                streamCache = { streamCache },
                now = clock::get,
                catalogService = catalogService,
                crossPlatformSearchTimeoutMs = 150L,
            )

            // A) sourceError=false MUST NOT delete healthy cache, MUST NOT poison failure cache, MUST NOT trigger fallback/search
            val okTrack = track("wy", "ok_local")
            controller.playTrack(okTrack)
            await { controller.state.value.isPlaying }
            val okCacheId = requireNotNull(backend.lastCacheKey)
            val ds = streamCache.factory(okCacheId, backend.lastUri!!, emptyMap()).createDataSource()
            ds.open(DataSpec.Builder().setUri("music://stream").build())
            val tmp = ByteArray(16_384)
            while (ds.read(tmp, 0, tmp.size) > 0) {}
            ds.close()
            streamCache.confirmAudio(okCacheId)

            controller.onBackendError(sourceError = false)
            assertTrue(controller.state.value.error is MusicError.Unexpected)
            assertEquals(0, crossSearchCount.get())
            assertNotNull("Non-source local error must NOT invalidate healthy MusicStreamCache", streamCache.lookup(okCacheId))
            assertEquals("s1", pipeline.planCandidates(okTrack, AudioQuality.Q320K).first().scriptId)

            // B) Deterministic 150ms cross-platform search timeout -> clear timeout error message
            failAllWy = true
            searchGate = CompletableDeferred() // never completes -> triggers 150ms timeout
            controller.playTrack(track("wy", "timeout_song"))
            await { !controller.state.value.isResolving && controller.state.value.error != null }
            assertTrue(controller.state.value.error?.userMessage.orEmpty().contains("超时"))

            // C) External cancel during pending cross-platform search -> zero error, late result never hijacks
            val cancelGate = CompletableDeferred<List<AudioTrack>>()
            searchGate = cancelGate
            controller.playTrack(track("wy", "cancel_song"))
            await { crossSearchCount.get() >= 2 }
            controller.pause()
            assertFalse(controller.state.value.isPlaying)
            assertNull(controller.state.value.error)
            cancelGate.complete(listOf(track("tx", "late_hijack", "晴天", "周杰伦")))
            delay(50L)
            assertFalse("Late cross-platform search result must NEVER hijack after pause", controller.state.value.isPlaying)

            // D) V-13.a: S1 fails -> S2 plays -> versionChanged triggers 1 recovery refresh -> fails -> MUST NOT loop back to S1!
            failAllWy = false
            failS1Wy = true
            searchGate = CompletableDeferred<List<AudioTrack>>().apply { complete(emptyList()) }
            resolvedLog.clear()
            val linkTrack = track("wy", "link_loop_guard")
            controller.playTrack(linkTrack)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "s2" }
            backend.posMs = 42_000L
            controller.seekTo(42_000L)
            failS2WyResolve = true
            controller.onBackendError(versionChanged = true)
            await { !controller.state.value.isResolving && controller.state.value.error != null }
            assertEquals(
                "s1 must NEVER be retried after s2 recovery failure",
                1,
                resolvedLog.count { it == "s1:wy:link_loop_guard" },
            )
            assertTrue(controller.state.value.error?.userMessage.orEmpty().contains("未在其他平台找到匹配曲目"))

            // E) V-9.a: Offline download with autoFallback=true and ONLY tx script installed MUST fail with 0 cross-platform searches!
            scripts.deleteScript("s1")
            scripts.deleteScript("s2")
            scripts.saveScript(script("txOnly", "仅TX", listOf("tx"), "//txOnly", active = true), activate = true)
            val beforeOfflineSearch = crossSearchCount.get()
            val offTrack = track("wy", "offline_wy_only")
            offlineMgr.enqueueTrack(offTrack, AudioQuality.Q320K)
            await { offlineStore.items.value.firstOrNull { it.itemKey == offTrack.key.serialized }?.state == DownloadState.FAILED }
            assertEquals("Offline download must NEVER trigger cross-platform search", beforeOfflineSearch, crossSearchCount.get())
        } finally {
            scope.cancel()
            disk.release()
            db.close()
            dir.deleteRecursively()
        }
    }
}
