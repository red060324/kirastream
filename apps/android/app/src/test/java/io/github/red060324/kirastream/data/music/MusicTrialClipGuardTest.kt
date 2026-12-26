package io.github.red060324.kirastream.data.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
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
import io.github.red060324.kirastream.music.domain.MusicPlatform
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic tests covering V-1.a, V-1.b, V-1.c (real KiraMusicService + real MusicStreamCache),
 * V-2.b (controller immutable duration + short poll + direct STATE_ENDED),
 * V-3.a (auto-fallback OFF & manual lock), V-3.b (all-trial bounded termination & zero binding pollution),
 * V-3.c (switchQuality trial/error rollback & positive preference commit), and V-4.a (offline exemption).
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicTrialClipGuardTest {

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

    private class FakeOfflineFiles(
        private val existingFiles: Map<String, Pair<String, Long>> = emptyMap(),
    ) : MusicOfflineFilePort {
        override fun ensureTracksDir() {}
        override fun partLength(partFileName: String) = 0L
        override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) {}
        override fun truncatePart(partFileName: String) {}
        override fun deletePart(partFileName: String) {}
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String) = false
        override fun finalExists(finalFileName: String) = finalFileName in existingFiles
        override fun finalLength(finalFileName: String) = existingFiles[finalFileName]?.second ?: 0L
        override fun absoluteFinalPath(finalFileName: String) = existingFiles[finalFileName]?.first ?: "/tmp/$finalFileName"
        override fun deleteFinal(finalFileName: String) {}
        override fun listPartFileNames() = emptyList<String>()
    }

    /**
     * Async-gated test backend that mirrors KiraMusicService: does NOT auto-start running
     * before duration readiness, records expectedDurationMs, and lets tests drive exact
     * readiness / duration / ended / error transitions.
     */
    private class GatedTestBackend : MusicPlayerBackend {
        var playing = false
        var posMs = 0L
        var durMs = 0L
        @Volatile var lastUri: String? = null
        @Volatile var lastCacheKey: String? = null
        @Volatile var lastStartPosMs: Long = -1L
        @Volatile var lastExpectedDurationMs: Long = -1L
        @Volatile var playCalls = 0
        @Volatile var playWhenReadyTrueCalls = 0
        val playHistory = java.util.Collections.synchronizedList(mutableListOf<Triple<String, Long, Long>>()) // uri, startPos, expectedDur

        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            playMedia(track, uri, headers, customCacheKey, isOfflineLocalFile, startPositionMs, track.durationMs)
        }

        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
            expectedDurationMs: Long,
        ) {
            lastUri = uri
            lastCacheKey = customCacheKey
            lastStartPosMs = startPositionMs
            lastExpectedDurationMs = expectedDurationMs
            posMs = startPositionMs
            durMs = 0L
            playing = false
            playHistory += Triple(uri, startPositionMs, expectedDurationMs)
            playCalls++
        }

        override fun setPlayWhenReady(play: Boolean) {
            playing = play
            if (play) playWhenReadyTrueCalls++
        }

        override fun seekTo(positionMs: Long) { posMs = positionMs }
        override fun stopAndClear() { playing = false; durMs = 0L }
        override fun currentPositionMs() = posMs
        override fun currentDurationMs() = durMs
        override fun hasMedia() = lastUri != null
        override fun isRunning() = playing
    }

    private fun script(id: String, name: String, platforms: List<String>, active: Boolean = false) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name),
        rawScript = "/* @name $name $id */",
        supportedSources = platforms.map { LxPlatformCapability(it, listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC)) },
        isActive = active,
    )

    private fun track(platform: String, id: String, title: String, artist: String, durationMs: Long) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform, id),
        title = title,
        artist = artist,
        album = "改变自己",
        durationMs = durationMs,
    )

    private fun createSimpleCache(): Pair<SimpleCache, java.io.File> {
        val dir = Files.createTempDirectory("kira-trial-cache").toFile()
        val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
        val cache = SimpleCache(dir, NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
        return cache to dir
    }

    private fun createAudioOkHttp(bodySize: Int = 2048): OkHttpClient {
        val payload = ByteArray(bodySize) { idx -> if (idx < 3) "ID3"[idx].code.toByte() else (idx and 0x7F).toByte() }
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/mpeg")
                    .header("Content-Length", payload.size.toString())
                    .header("Cache-Control", "public, max-age=3600, immutable")
                    .header("ETag", "\"v1\"")
                    .body(payload.toResponseBody())
                    .build()
            }
            .build()
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(10L)
        }
    }

    /**
     * V-1.a: S1 returns a 60s VIP trial clip for a 300s track -> never confirmed in MusicStreamCache,
     * never pollutes TrackSourceBinding, reports failure cache, auto-falls back to S2 (300s full),
     * commits S2 binding only after full confirmation, and 2nd play goes straight to S2.
     */
    @Test
    fun v1a_trialClip_skipsCacheConfirm_evictsCache_fallsBackToFullScript_andReusesFullOnReplay() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val (simpleCache, cacheDir) = createSimpleCache()
        try {
            val streamCache = MusicStreamCache(simpleCache, createAudioOkHttp())
            val prefs = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val scripts = MemScripts().apply {
                saveScript(script("s1", "主源S1", listOf("wy"), active = true), activate = true)
                saveScript(script("s2", "备源S2", listOf("wy"), active = false), activate = false)
            }
            val resolvedOrder = mutableListOf<String>()
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolvedOrder += script.id
                    return ResolvedAudioStream("https://cdn.example.com/${script.id}/${track.key.trackId}.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offline,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                streamCache = { streamCache },
                pollIntervalMs = 5_000L,
            )

            val song = track("wy", "1001", "落叶归根", "王力宏", durationMs = 300_000L)
            controller.playTrack(song, listOf(song))
            awaitUntil { backend.playCalls == 1 }
            val s1CacheKey = requireNotNull(backend.lastCacheKey)
            // Simulate unconfirmed stream bytes buffered into MusicStreamCache before STATE_READY
            val ds = streamCache.factory(s1CacheKey, backend.lastUri!!, emptyMap()).createDataSource()
            ds.open(DataSpec.Builder().setUri("music://stream").setLength(512).build())
            ds.read(ByteArray(512), 0, 512)
            ds.close()
            assertFalse("Unconfirmed trial bytes must not be lookup-ready", streamCache.hasPrefix(s1CacheKey))

            // S1 yields 60s trial clip on STATE_READY -> rejected, invalidated, never bound, falls back to S2
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            awaitUntil { backend.playCalls == 2 }
            assertFalse("Trial clip S1 must NEVER be confirmed in cache", streamCache.hasPrefix(s1CacheKey))
            assertNull("Trial clip S1 must NEVER be looked up in cache", streamCache.lookup(s1CacheKey))
            assertNull("TrackSourceBinding must not be committed before S2 confirms full length", prefs.getTrackSourceBinding(song.key.serialized))
            assertEquals("s2", controller.state.value.activeScriptId)

            // S2 yields full 300s track -> confirmed, binding committed
            val s2CacheKey = requireNotNull(backend.lastCacheKey)
            val ds2 = streamCache.factory(s2CacheKey, backend.lastUri!!, emptyMap()).createDataSource()
            ds2.open(DataSpec.Builder().setUri("music://stream").build())
            val buf = ByteArray(4096)
            while (ds2.read(buf, 0, buf.size) > 0) {}
            ds2.close()
            streamCache.confirmAudio(s2CacheKey)
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            assertEquals(300_000L, controller.state.value.durationMs)
            assertTrue(streamCache.hasPrefix(s2CacheKey))
            assertEquals("s2", prefs.getTrackSourceBinding(song.key.serialized)?.scriptId)

            // Replay -> goes straight to S2 without touching S1 trial stream again
            controller.playTrack(song, listOf(song))
            awaitUntil { backend.playCalls == 3 }
            assertEquals("s2", controller.state.value.activeScriptId)
            assertEquals(listOf("s1", "s2"), resolvedOrder.take(2))
            assertTrue("Replay must not retry failed trial script s1", resolvedOrder.last() == "s2")
        } finally {
            scope.cancel()
            simpleCache.release()
            cacheDir.deleteRecursively()
        }
    }

    /**
     * V-1.b: Same-platform S1 returns 60s trial clip -> transparently falls back to cross-platform TX full 300s,
     * preserving originTrack identity, fallback badge, and zero TrackSourceBinding pollution.
     */
    @Test
    fun v1b_trialClip_cascadesToCrossPlatformFullTrack_withoutBindingPollution() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val scripts = MemScripts().apply {
                saveScript(script("s1", "聚合S1", listOf("wy", "tx"), active = true), activate = true)
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream =
                    ResolvedAudioStream("https://cdn.example.com/${track.key.sourceCode}/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val txPlatform = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int) = listOf(
                    track("tx", "003qRkRB0VMFkU", "落叶归根", "王力宏", 313_000L),
                )
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offline,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                catalogService = MusicCatalogService(listOf(txPlatform)),
                pollIntervalMs = 5_000L,
            )

            val origin = track("wy", "25642946", "落叶归根", "王力宏", 313_000L)
            controller.playTrack(origin, listOf(origin))
            awaitUntil { backend.playCalls == 1 }

            // Origin WY returns 60s trial clip -> cross-platform falls back to TX full 313s
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            awaitUntil { backend.playCalls == 2 }
            assertEquals("wy:25642946", "${controller.state.value.currentTrack?.key?.sourceCode}:${controller.state.value.currentTrack?.key?.trackId}")
            assertEquals("tx", controller.state.value.fallbackPlaybackTrack?.key?.sourceCode)
            assertEquals("聚合S1", controller.state.value.fallbackScriptName)
            assertNull("Trial clip must never pollute TrackSourceBinding", prefs.getTrackSourceBinding(origin.key.serialized))

            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 313_000L)
            assertEquals(313_000L, controller.state.value.durationMs)
            assertNull(controller.state.value.error)
        } finally {
            scope.cancel()
        }
    }

    /**
     * V-1.c: Real Robolectric KiraMusicService + real MusicStreamCache verifying:
     * 1) playResolvedSource starts with playWhenReady == false and blocks premature setPlayWhenReady(true);
     * 2) 60s trial on STATE_READY skips confirmAudio, invalidates cache, stops player, notifies controller;
     * 3) 300s full track confirms cache and flips playWhenReady = true when acceptsStart == true;
     * 4) 300s full track when paused during buffering (acceptsStart == false) keeps playWhenReady == false;
     * 5) C.TIME_UNSET on STATE_READY releases gate without confirmAudio, then onTimelineChanged
     *    intercepts 60s trial OR confirms 300s full track.
     */
    @Test
    fun v1c_realKiraMusicService_trialGate_blocksLeak_defersTimeUnsetConfirm_andHonorsPause() {
        val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
        val serviceController = Robolectric.buildService(KiraMusicService::class.java).create()
        val service = serviceController.get()
        val (simpleCache, cacheDir) = createSimpleCache()
        val streamCache = MusicStreamCache(simpleCache, createAudioOkHttp())
        // Inject our deterministic MusicStreamCache onto KiraStreamApp for this test
        val cacheField = KiraStreamApp::class.java.getDeclaredField("musicStreamCache\$delegate")
        cacheField.isAccessible = true
        val prevDelegate = cacheField.get(app)
        cacheField.set(app, lazyOf(streamCache))

        val controller = app.musicPlaybackController
        val song = track("wy", "svc_1001", "落叶归根", "王力宏", 300_000L)
        fun prepareControllerState(instance: Long, wantsPlay: Boolean) {
            val stateField = MusicPlaybackController::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val flow = stateField.get(controller) as MutableStateFlow<MusicPlaybackUiState>
            val wantsField = MusicPlaybackController::class.java.getDeclaredField("wantsPlayback")
            wantsField.isAccessible = true
            wantsField.setBoolean(controller, wantsPlay)
            val prepField = MusicPlaybackController::class.java.getDeclaredField("prepared")
            prepField.isAccessible = true
            prepField.setBoolean(controller, true)
            flow.value = flow.value.copy(
                instance = instance,
                queue = listOf(song),
                currentIndex = 0,
                isPlaying = false,
                isBuffering = true,
                isResolving = false,
                isOfflinePlayback = false,
                error = null,
            )
        }
        fun seedUnconfirmedBytes(key: String, url: String) {
            val ds = streamCache.factory(key, url, emptyMap()).createDataSource()
            ds.open(DataSpec.Builder().setUri("music://stream").setLength(512).build())
            ds.read(ByteArray(512), 0, 512)
            ds.close()
        }

        try {
            val player = requireNotNull(service.playerOrNull)

            // 1 & 2: Trial clip 60s blocked BEFORE confirmAudio & playWhenReady
            prepareControllerState(instance = 101L, wantsPlay = true)
            val trialKey = "trial-id-1"
            val trialUrl = "https://cdn.example.com/trial1.mp3"
            seedUnconfirmedBytes(trialKey, trialUrl)
            service.playResolvedSource(song, trialUrl, emptyMap(), trialKey, isOfflineLocalFile = false, startPositionMs = 0L, expectedDurationMs = 300_000L)
            assertFalse("Trial gate must hold playWhenReady=false before STATE_READY", player.playWhenReady)
            service.setPlayWhenReady(true)
            assertFalse("External setPlayWhenReady(true) while gated must NOT leak playback", player.playWhenReady)

            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = 60_000L, audioTrackSelected = true, fromTimeline = false)
            assertFalse("Trial clip must NOT be confirmed in cache", streamCache.hasPrefix(trialKey))
            assertNull("Trial clip must NOT be lookup-ready in cache", streamCache.lookup(trialKey))
            assertEquals("Trial clip must immediately clear ExoPlayer media items", 0, player.mediaItemCount)
            assertFalse("Trial clip must never flip playWhenReady=true", player.playWhenReady)

            // 3: Full 300s track with acceptsStart == true -> confirms cache and releases playWhenReady = true
            prepareControllerState(instance = 102L, wantsPlay = true)
            val fullKey = "full-id-2"
            val fullUrl = "https://cdn.example.com/full2.mp3"
            seedUnconfirmedBytes(fullKey, fullUrl)
            service.playResolvedSource(song, fullUrl, emptyMap(), fullKey, isOfflineLocalFile = false, startPositionMs = 0L, expectedDurationMs = 300_000L)
            assertFalse(player.playWhenReady)
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = 300_000L, audioTrackSelected = true, fromTimeline = false)
            assertTrue("Full track must confirm audio in MusicStreamCache", streamCache.hasPrefix(fullKey))
            assertTrue("Full track must flip playWhenReady=true when acceptsStart is true", player.playWhenReady)

            // 4: Full 300s track paused while buffering (acceptsStart == false) -> stays paused
            prepareControllerState(instance = 103L, wantsPlay = false)
            val pausedKey = "paused-id-3"
            val pausedUrl = "https://cdn.example.com/paused3.mp3"
            seedUnconfirmedBytes(pausedKey, pausedUrl)
            service.playResolvedSource(song, pausedUrl, emptyMap(), pausedKey, isOfflineLocalFile = false, startPositionMs = 0L, expectedDurationMs = 300_000L)
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = 300_000L, audioTrackSelected = true, fromTimeline = false)
            assertFalse("Paused during buffering must NOT auto-start playWhenReady=true", player.playWhenReady)

            // 5a: C.TIME_UNSET on STATE_READY defers confirmAudio -> later onTimelineChanged 60s intercepts
            prepareControllerState(instance = 104L, wantsPlay = true)
            val unsetTrialKey = "unset-trial-4"
            val unsetTrialUrl = "https://cdn.example.com/unset4.mp3"
            seedUnconfirmedBytes(unsetTrialKey, unsetTrialUrl)
            service.playResolvedSource(song, unsetTrialUrl, emptyMap(), unsetTrialKey, isOfflineLocalFile = false, startPositionMs = 0L, expectedDurationMs = 300_000L)
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = C.TIME_UNSET, audioTrackSelected = true, fromTimeline = false)
            assertFalse("C.TIME_UNSET must defer confirmAudio until real duration is known", streamCache.hasPrefix(unsetTrialKey))
            assertTrue("C.TIME_UNSET releases gate to prevent deadlock", player.playWhenReady)
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = 60_000L, audioTrackSelected = true, fromTimeline = true)
            assertFalse("Deferred 60s trial must invalidate cache", streamCache.hasPrefix(unsetTrialKey))
            assertEquals("Deferred 60s trial must stop media", 0, player.mediaItemCount)

            // 5b: C.TIME_UNSET on STATE_READY -> later onTimelineChanged 300s confirms cache
            prepareControllerState(instance = 105L, wantsPlay = true)
            val unsetFullKey = "unset-full-5"
            val unsetFullUrl = "https://cdn.example.com/unset5.mp3"
            seedUnconfirmedBytes(unsetFullKey, unsetFullUrl)
            service.playResolvedSource(song, unsetFullUrl, emptyMap(), unsetFullKey, isOfflineLocalFile = false, startPositionMs = 0L, expectedDurationMs = 300_000L)
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = C.TIME_UNSET, audioTrackSelected = true, fromTimeline = false)
            assertFalse(streamCache.hasPrefix(unsetFullKey))
            service.evaluateMediaReadiness(controller, Player.STATE_READY, actualDurationMs = 300_000L, audioTrackSelected = true, fromTimeline = true)
            assertTrue("Deferred 300s full duration must confirm cache", streamCache.hasPrefix(unsetFullKey))
        } finally {
            controller.clearSession()
            serviceController.destroy()
            cacheField.set(app, prevDelegate)
            simpleCache.release()
            cacheDir.deleteRecursively()
        }
    }

    /**
     * V-2.b (controller side): Cross-platform fallback lands on Migu (durationMs == 0L) while origin is 313s;
     * fast 20ms samplePosition() polling must NOT overwrite expected duration and MUST catch 60s trial;
     * also startPositionMs = 120s hitting STATE_ENDED with duration 60s must NOT skipNext!
     */
    @Test
    fun v2b_miguZeroDuration_usesImmutableOriginDuration_catchesPollAndDirectEnded() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val scripts = MemScripts().apply {
                saveScript(script("s1", "聚合S1", listOf("mg", "tx"), active = true), activate = true)
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${track.key.sourceCode}/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val mgPlatform = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.MG
                override suspend fun searchTracks(query: String, limit: Int) = listOf(
                    track("mg", "6005970TAYX", "落叶归根", "王力宏", durationMs = 0L),
                )
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offline,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                catalogService = MusicCatalogService(listOf(mgPlatform)),
                pollIntervalMs = 20L,
            )

            val origin = track("wy", "25642946", "落叶归根", "王力宏", 313_000L)
            val nextSong = track("wy", "9999", "另一首歌", "王力宏", 250_000L)
            controller.playTrack(origin, listOf(origin, nextSong))
            awaitUntil { backend.playCalls == 1 }
            assertEquals("mg", controller.state.value.fallbackPlaybackTrack?.key?.sourceCode)
            assertEquals("Expected duration must fall back to immutable origin 313s", 313_000L, backend.lastExpectedDurationMs)

            // Feed 60s via fast 20ms samplePosition polling -> caught as trial clip (terminates cleanly, never plays 60s)
            backend.durMs = 60_000L
            awaitUntil { controller.state.value.error != null }
            assertEquals("Must stay on origin song and NOT skip to nextSong", origin.key, controller.state.value.currentTrack?.key)
            assertTrue(controller.state.value.error!!.userMessage.contains("试听"))

            // Direct STATE_ENDED with 60s when startPositionMs = 120s (auto-fallback OFF) must NOT trigger skipNext
            prefs.setAutoFallbackEnabled(false)
            val scripts2 = MemScripts().apply {
                saveScript(script("s1", "主源S1", listOf("wy"), active = true), activate = true)
            }
            val provider2 = LxScriptProvider(scripts2, { sandbox }, prefs)
            val pipeline2 = DefaultAudioResolutionPipeline(scripts2, provider2, prefs)
            val backend2 = GatedTestBackend()
            val controller2 = MusicPlaybackController(
                resolutionPipeline = pipeline2,
                lyricsRepository = lyrics,
                offlineManager = offline,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend2,
                scope = scope,
                pollIntervalMs = 5_000L,
            )
            controller2.playTrack(origin, listOf(origin, nextSong))
            awaitUntil { backend2.playCalls == 1 }
            controller2.seekTo(120_000L)
            controller2.onBackendPlaybackStateChanged(isBuffering = false, ended = true, durationMs = 60_000L)
            assertEquals("Direct STATE_ENDED on 60s trial must NOT skipNext", origin.key, controller2.state.value.currentTrack?.key)
            assertNotNull(controller2.state.value.error)
            assertTrue(controller2.state.value.error!!.userMessage.contains("试听"))
        } finally {
            scope.cancel()
        }
    }

    /**
     * V-3.a: Both (1) auto-fallback OFF (no manual lock) and (2) auto-fallback ON + manual script lock S1
     * stop cleanly with explicit trial-clip guidance and ZERO cross-platform search / silent fallback.
     */
    @Test
    fun v3a_trialClip_whenAutoFallbackOffOrManualLocked_stopsWithGuidanceAndZeroFallback() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val crossSearchCalls = AtomicInteger(0)
            val txPlatform = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
                    crossSearchCalls.incrementAndGet()
                    return listOf(track("tx", "tx1", "落叶归根", "王力宏", 313_000L))
                }
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val song = track("wy", "1001", "落叶归根", "王力宏", 300_000L)

            // Subcase 1: Auto-fallback OFF, no manual lock
            val prefsOff = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(false) }
            val scripts1 = MemScripts().apply {
                saveScript(script("s1", "主源S1", listOf("wy", "tx"), active = true), activate = true)
                saveScript(script("s2", "备源S2", listOf("wy", "tx"), active = false), activate = false)
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${script.id}/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val provider1 = LxScriptProvider(scripts1, { sandbox }, prefsOff)
            val pipeline1 = DefaultAudioResolutionPipeline(scripts1, provider1, prefsOff)
            val offline1 = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider1, http, scope, resolutionPipeline = pipeline1)
            val backend1 = GatedTestBackend()
            val controller1 = MusicPlaybackController(
                pipeline1, lyrics, offline1, prefsOff, InMemoryMediaFocusCoordinator(),
                backend1, scope, catalogService = MusicCatalogService(listOf(txPlatform)), pollIntervalMs = 5_000L,
            )
            controller1.playTrack(song, listOf(song))
            awaitUntil { backend1.playCalls == 1 }
            controller1.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            delay(80L)
            assertEquals("Auto-fallback OFF must not try s2", 1, backend1.playCalls)
            assertEquals("Auto-fallback OFF must not search cross-platform", 0, crossSearchCalls.get())
            assertTrue(controller1.state.value.error?.userMessage?.contains("试听") == true)

            // Subcase 2: Auto-fallback ON + explicit manual lock S1
            val prefsOn = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val provider2 = LxScriptProvider(scripts1, { sandbox }, prefsOn)
            val pipeline2 = DefaultAudioResolutionPipeline(scripts1, provider2, prefsOn)
            val offline2 = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider2, http, scope, resolutionPipeline = pipeline2)
            val backend2 = GatedTestBackend()
            val controller2 = MusicPlaybackController(
                pipeline2, lyrics, offline2, prefsOn, InMemoryMediaFocusCoordinator(),
                backend2, scope, catalogService = MusicCatalogService(listOf(txPlatform)), pollIntervalMs = 5_000L,
            )
            controller2.playTrack(song, listOf(song))
            awaitUntil { backend2.playCalls == 1 }
            controller2.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            controller2.switchCurrentTrackScript("s1")
            awaitUntil { backend2.playCalls == 2 }
            controller2.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            delay(80L)
            assertEquals("Manual lock must not cascade to s2", 2, backend2.playCalls)
            assertEquals("Manual lock must not search cross-platform", 0, crossSearchCalls.get())
            assertTrue(controller2.state.value.error?.userMessage?.contains("试听") == true)

            // Subcase 3: Non-LX provider (Bilibili) with auto-fallback ON hits 60s trial clip ->
            // stops cleanly with trial error, ZERO LX/cross-platform fallback, ZERO TrackSourceBinding pollution.
            val prefsBili = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val biliProvider = object : io.github.red060324.kirastream.music.port.AudioSourceProvider {
                override val providerId = SourceProviderId.BILIBILI
                override val displayName = "Bilibili"
                override suspend fun supportedPlatforms() = setOf("bili")
                override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K, AudioQuality.Q128K)
                override suspend fun resolveStream(
                    track: AudioTrack,
                    preferredQuality: AudioQuality,
                    overrideScriptId: String?,
                ) = ResolvedAudioStream("https://cdn.bili.example/${track.key.trackId}.m4a", preferredQuality)
            }
            val provider3 = LxScriptProvider(scripts1, { sandbox }, prefsBili)
            val pipeline3 = DefaultAudioResolutionPipeline(
                scripts1,
                provider3,
                prefsBili,
                additionalProviders = listOf(biliProvider),
            )
            val offline3 = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider3, http, scope, resolutionPipeline = pipeline3)
            val backend3 = GatedTestBackend()
            val controller3 = MusicPlaybackController(
                pipeline3, lyrics, offline3, prefsBili, InMemoryMediaFocusCoordinator(),
                backend3, scope, catalogService = MusicCatalogService(listOf(txPlatform)), pollIntervalMs = 5_000L,
            )
            val biliSong = AudioTrack(
                key = AudioTrackKey(SourceProviderId.BILIBILI, "bili", "BV1trial0001"),
                title = "落叶归根",
                artist = "王力宏",
                durationMs = 300_000L,
            )
            controller3.playTrack(biliSong, listOf(biliSong))
            awaitUntil { backend3.playCalls == 1 }
            controller3.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            delay(80L)
            assertEquals("Non-LX Bilibili trial must not cascade to LX scripts", 1, backend3.playCalls)
            assertEquals("Non-LX Bilibili trial must not search cross-platform", 0, crossSearchCalls.get())
            assertNull("Non-LX Bilibili trial must not write TrackSourceBinding", prefsBili.getTrackSourceBinding(biliSong.key.serialized))
            assertTrue(controller3.state.value.error?.userMessage?.contains("试听") == true)
        } finally {
            scope.cancel()
        }
    }

    /**
     * V-3.b: All same-platform + up to 3 cross-platform candidates return 60s trial clips ->
     * bounded termination with error, zero infinite loop, and zero TrackSourceBinding pollution.
     */
    @Test
    fun v3b_allSourcesReturnTrialClips_terminatesBounded_withZeroBindingPollution() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefs = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val scripts = MemScripts().apply {
                saveScript(script("s1", "聚合S1", listOf("wy", "tx"), active = true), activate = true)
                saveScript(script("s2", "网易S2", listOf("wy"), active = false), activate = false)
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${script.id}/${track.key.sourceCode}/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val txPlatform = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int) = listOf(
                    track("tx", "c1", "落叶归根", "王力宏", 313_000L),
                    track("tx", "c2", "落叶归根", "王力宏", 312_000L),
                    track("tx", "c3", "落叶归根", "王力宏", 314_000L),
                    track("tx", "c4", "落叶归根", "王力宏", 311_000L),
                )
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                pipeline, lyrics, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, catalogService = MusicCatalogService(listOf(txPlatform)), pollIntervalMs = 5_000L,
            )

            val song = track("wy", "1001", "落叶归根", "王力宏", 313_000L)
            controller.playTrack(song, listOf(song))
            var handledCalls = 0
            while (controller.state.value.error == null && handledCalls < 10) {
                awaitUntil { backend.playCalls > handledCalls || controller.state.value.error != null }
                if (controller.state.value.error != null) break
                handledCalls = backend.playCalls
                controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            }
            // 2 same-platform (s1, s2) + at most 3 cross-platform (c1, c2, c3) = 5 bounded attempts
            assertEquals(5, backend.playCalls)
            assertNotNull(controller.state.value.error)
            assertNull("No trial script may pollute TrackSourceBinding", prefs.getTrackSourceBinding(song.key.serialized))
        } finally {
            scope.cancel()
        }
    }

    /**
     * V-3.c: Quality switch (128k at 42s -> FLAC):
     * 1) FLAC yields 60s trial clip -> keeps 128k preference, no false "已切换至 FLAC" notice,
     *    does NOT blacklist script, rolls back to 128k at 42s with zero cross-platform search;
     * 2) FLAC yields backend error -> same rollback without blacklisting or cross-platform search;
     * 3) FLAC yields full 300s -> commits FLAC preference and emits success notice.
     */
    @Test
    fun v3c_switchQuality_trialAndErrorRollback_preservesPrefAndScript_andFullSuccessCommitsPref() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val crossSearchCalls = AtomicInteger(0)
            val txPlatform = object : MusicCatalogPlatform {
                override val platform = MusicPlatform.TX
                override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
                    crossSearchCalls.incrementAndGet()
                    return listOf(track("tx", "tx1", "落叶归根", "王力宏", 300_000L))
                }
                override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist>()
                override suspend fun fetchPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun fetchCharts() = emptyList<io.github.red060324.kirastream.music.domain.MusicChartSummary>()
                override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
                override suspend fun fetchLyrics(track: AudioTrack) = null
            }
            val prefs = MusicPreferences(MemKv()).apply {
                setPreferredQuality(AudioQuality.Q128K)
                setAutoFallbackEnabled(true)
            }
            val scripts = MemScripts().apply {
                saveScript(script("s1", "主源S1", listOf("wy", "tx"), active = true), activate = true)
            }
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${script.id}/${quality.code}.mp3", quality)
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offline = MusicOfflineManager(MemOfflineStore(), FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                pipeline, lyrics, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, catalogService = MusicCatalogService(listOf(txPlatform)), pollIntervalMs = 5_000L,
            )

            val song = track("wy", "1001", "落叶归根", "王力宏", 300_000L)
            controller.playTrack(song, listOf(song))
            awaitUntil { backend.playCalls == 1 }
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            controller.onBackendIsPlayingChanged(true)
            backend.posMs = 42_000L

            // 1) Switch to FLAC -> yields 60s trial clip
            controller.switchQuality(AudioQuality.FLAC)
            awaitUntil { backend.playCalls == 2 }
            assertEquals("Preference must NOT be overwritten before non-trial confirmation", AudioQuality.Q128K, prefs.getPreferredQuality())
            assertFalse("Success notice must NOT appear before confirmation", controller.state.value.statusNotice?.contains("已切换至 FLAC") == true)

            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 60_000L)
            awaitUntil { backend.playCalls == 3 }
            assertEquals("Must roll back to 128k at 42s", AudioQuality.Q128K, controller.state.value.activeQuality)
            assertEquals(42_000L, backend.lastStartPosMs)
            assertEquals(AudioQuality.Q128K, prefs.getPreferredQuality())
            assertEquals("Quality switch rollback must NOT search cross-platform", 0, crossSearchCalls.get())
            assertTrue(controller.state.value.statusNotice?.contains("试听") == true)
            // Confirm rolled-back 128k works immediately (script s1 NOT blacklisted!)
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            controller.onBackendIsPlayingChanged(true)
            assertEquals("s1", controller.state.value.activeScriptId)

            // 2) Switch to FLAC -> backend HTTP 403 error -> rolls back without blacklisting or cross-platform
            backend.posMs = 42_000L
            controller.switchQuality(AudioQuality.FLAC)
            awaitUntil { backend.playCalls == 4 }
            controller.onBackendError(httpCode = 403, sourceError = true)
            awaitUntil { backend.playCalls == 5 }
            assertEquals(AudioQuality.Q128K, controller.state.value.activeQuality)
            assertEquals(AudioQuality.Q128K, prefs.getPreferredQuality())
            assertEquals(0, crossSearchCalls.get())
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            controller.onBackendIsPlayingChanged(true)

            // 3) Switch to FLAC -> full 300s confirmed -> commits FLAC preference & emits success notice
            backend.posMs = 42_000L
            controller.switchQuality(AudioQuality.FLAC)
            awaitUntil { backend.playCalls == 6 }
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 300_000L)
            assertEquals(AudioQuality.FLAC, prefs.getPreferredQuality())
            assertTrue(controller.state.value.statusNotice?.contains("已切换至 FLAC") == true)
        } finally {
            scope.cancel()
        }
    }

    /**
     * V-4.a: Completed offline local file (50s duration) bypasses trial-clip online fallback completely.
     */
    @Test
    fun v4a_offlineLocalFile_isExemptFromTrialClipFallback() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val song = track("wy", "offline_1", "本地长曲", "王力宏", 300_000L)
            val offlineStore = MemOfflineStore()
            val prefs = MusicPreferences(MemKv()).apply { setAutoFallbackEnabled(true) }
            val scripts = MemScripts()
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("m"), emptyList())
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    error("Offline must never resolve online")
                override suspend fun evictScript(scriptId: String) {}
                override fun close() {}
            }
            val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val tempOffline = MusicOfflineManager(offlineStore, FakeOfflineFiles(), provider, http, scope, resolutionPipeline = pipeline)
            val builtItem = tempOffline.buildDownloadItem(song, AudioQuality.Q320K)
            val finalName = requireNotNull(tempOffline.decodePayload(builtItem.localRef)).localFilePath.substringAfterLast('/')
            val offline = MusicOfflineManager(
                store = offlineStore,
                filePort = FakeOfflineFiles(mapOf(finalName to ("/tmp/$finalName" to 1024L))),
                sourceProvider = provider,
                httpClient = http,
                scope = scope,
                resolutionPipeline = pipeline,
            )
            offlineStore.upsert(
                builtItem.copy(
                    state = DownloadState.COMPLETED,
                    downloadedBytes = 1024L,
                    totalBytes = 1024L,
                ),
            )
            val lyrics = MusicLyricsRepository(LrclibClient(http), platformLyricsLookup = { null })
            val backend = GatedTestBackend()
            val controller = MusicPlaybackController(
                pipeline, lyrics, offline, prefs, InMemoryMediaFocusCoordinator(),
                backend, scope, pollIntervalMs = 5_000L,
            )

            controller.playTrack(song, listOf(song))
            awaitUntil { backend.playCalls == 1 }
            assertTrue(controller.state.value.isOfflinePlayback)
            controller.onBackendPlaybackStateChanged(isBuffering = false, ended = false, durationMs = 50_000L)
            delay(50L)
            assertEquals("Offline playback must stay on local file with zero online fallback", 1, backend.playCalls)
            assertNull(controller.state.value.error)
            assertEquals(50_000L, controller.state.value.durationMs)
        } finally {
            scope.cancel()
        }
    }
}
