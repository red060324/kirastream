package io.github.red060324.kirastream.data.music

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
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
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.port.MusicSearchSource
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.ui.music.MusicSearchStateHolder
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@OptIn(UnstableApi::class)
class M3StreamControllerSnapshotTest {

    private fun app(): Application = ApplicationProvider.getApplicationContext()

    private class Kv : KeyValueStore {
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

    private class MemScripts : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { r -> r.isActive } }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val list = flow.value.map { if (activate) it.copy(isActive = false) else it }.toMutableList()
            val idx = list.indexOfFirst { it.id == record.id }
            val saved = record.copy(isActive = activate)
            if (idx >= 0) list[idx] = saved else list += saved
            flow.value = list
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }
        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class MemOfflineStore : OfflineDownloadStore {
        private val items = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> = items.map { m ->
            m.values.filter { domainId == null || it.domainId == domainId }
        }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> = items.map { m ->
            m.values.filter { it.domainId == domainId && it.groupId == groupId }
        }
        override suspend fun findById(id: String): OfflineDownloadItem? = items.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            items.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { items.value = items.value + (item.id to item) }
        override suspend fun deleteById(id: String) { items.value = items.value - id }
    }

    private class MemFilePort : MusicOfflineFilePort {
        val parts = mutableMapOf<String, ByteArray>()
        val finals = mutableMapOf<String, ByteArray>()
        override fun ensureTracksDir() = Unit
        override fun partLength(partFileName: String): Long = parts[partFileName]?.size?.toLong() ?: 0L
        override fun finalLength(finalFileName: String): Long = finals[finalFileName]?.size?.toLong() ?: 0L
        override fun finalExists(finalFileName: String): Boolean = finalFileName in finals
        override fun absoluteFinalPath(finalFileName: String): String = "/mem/$finalFileName"
        override fun appendPart(partFileName: String, buffer: ByteArray, length: Int) {
            val prev = parts[partFileName] ?: ByteArray(0)
            parts[partFileName] = prev + buffer.copyOf(length)
        }
        override fun truncatePart(partFileName: String) { parts[partFileName] = ByteArray(0) }
        override fun deletePart(partFileName: String) { parts.remove(partFileName) }
        override fun deleteFinal(finalFileName: String) { finals.remove(finalFileName) }
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
            val b = parts.remove(partFileName) ?: return false
            finals[finalFileName] = b
            return true
        }
        override fun listPartFileNames(): List<String> = parts.keys.toList()
    }

    private class FakeBackend : MusicPlayerBackend {
        var lastUri: String = ""
        var lastOffline: Boolean = false
        var lastStartPos: Long = 0L
        var position: Long = 0L
        var duration: Long = 180_000L
        var running: Boolean = false
        var mediaLoaded: Boolean = false
        var playCalls: Int = 0

        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            playCalls++
            lastUri = uri
            lastOffline = isOfflineLocalFile
            lastStartPos = startPositionMs
            position = startPositionMs
            mediaLoaded = true
            running = true
        }

        override fun setPlayWhenReady(play: Boolean) { running = play }
        override fun seekTo(positionMs: Long) { position = positionMs }
        override fun stopAndClear() { running = false; mediaLoaded = false }
        override fun currentPositionMs(): Long = position
        override fun currentDurationMs(): Long = duration
        override fun hasMedia(): Boolean = mediaLoaded
        override fun isRunning(): Boolean = running
    }

    private fun biliTrack(id: String = "BV1test", extra: Map<String, String> = mapOf("bvid" to id)) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.BILIBILI, "bili", id),
        title = "Idol",
        artist = "YOASOBI",
        coverUrl = "https://i1.hdslb.com/cover.jpg",
        durationMs = 200_000L,
        extra = extra,
    )

    private fun wyTrack(id: String = "w1") = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", id),
        title = "晴天",
        artist = "周杰伦",
        coverUrl = "https://p1.music.126.net/a.jpg",
        durationMs = 210_000L,
    )

    private fun stubSandbox(): JsSandboxPort = object : JsSandboxPort {
        override suspend fun validateScript(rawScript: String) =
            LxScriptValidationResult(LxScriptMetadata("LX"), emptyList())
        override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
            ResolvedAudioStream("https://lx.example/${track.key.trackId}.mp3", quality)
        override suspend fun evictScript(scriptId: String) = Unit
        override fun close() = Unit
    }

    private fun emptyLyricsRepo(): MusicLyricsRepository = MusicLyricsRepository(
        lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), appVersion = "1.8.0"),
        platformLyricsLookup = { null },
        diskCache = null,
    )

    @Test
    fun `V-2a controller Bilibili switchQuality FLAC rejected, Q128K preserves position, failure does not pollute LX, unknown provider returns safe message`() = runBlocking {
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        scripts.saveScript(
            LxScriptRecord(
                id = "lx_primary",
                metadata = LxScriptMetadata("PrimaryLX"),
                rawScript = "/*lx*/",
                supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
                isActive = true,
            ),
            activate = true,
        )
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)

        var failBili = false
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q128K, AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                if (failBili) throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 音频暂时受限"))
                val id = if (preferredQuality == AudioQuality.Q128K) "30232" else "30280"
                return ResolvedAudioStream(
                    url = "https://upos.bilivideo.com/$id.m4s",
                    quality = preferredQuality,
                    headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to "UA"),
                    expiresAtEpochMs = System.currentTimeMillis() + 600_000L,
                )
            }
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val offline = MusicOfflineManager(MemOfflineStore(), MemFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), CoroutineScope(SupervisorJob() + Dispatchers.IO), resolutionPipeline = pipeline)
        val backend = FakeBackend()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = backend,
            scope = scope,
        )

        val track = biliTrack("BV1switch")
        controller.playTrack(track)
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(10) }
        assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
        assertTrue(backend.lastUri.contains("30280"))

        // Switch to FLAC & FLAC_24BIT -> explicit notice, keeps Q320K & isPlaying == true
        backend.position = 42_000L
        controller.switchQuality(AudioQuality.FLAC)
        withTimeout(3_000L) { while (controller.state.value.isResolving || controller.state.value.statusNotice == null) delay(10) }
        assertTrue(controller.state.value.statusNotice!!.contains("切换音质失败"))
        assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
        assertTrue(controller.state.value.isPlaying)

        controller.switchQuality(AudioQuality.FLAC_24BIT)
        withTimeout(3_000L) { while (controller.state.value.isResolving || controller.state.value.statusNotice == null) delay(10) }
        assertTrue(controller.state.value.statusNotice!!.contains("切换音质失败"))
        assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
        assertTrue(controller.state.value.isPlaying)

        // Switch to Q128K -> hits 30232 stream and preserves 42_000ms playback position
        controller.switchQuality(AudioQuality.Q128K)
        withTimeout(3_000L) { while (controller.state.value.activeQuality != AudioQuality.Q128K) delay(10) }
        assertTrue(backend.lastUri.contains("30232"))
        assertEquals(42_000L, backend.lastStartPos)

        // Bilibili failure never sets activeScriptId to lx_primary and never writes track binding
        failBili = true
        controller.playTrack(biliTrack("BV1fail"))
        withTimeout(3_000L) { while (controller.state.value.error == null) delay(10) }
        assertFalse(controller.state.value.activeScriptId == "lx_primary")
        assertTrue(prefs.getAllTrackSourceBindings().isEmpty())

        // Unregistered unknown_provider -> safeError preserves "当前音源不可用"
        val unknownTrack = AudioTrack(AudioTrackKey(SourceProviderId("unknown_provider"), "unk", "u1"), "Unknown", "Artist")
        controller.playTrack(unknownTrack)
        withTimeout(3_000L) { while (controller.state.value.error == null) delay(10) }
        assertEquals("当前音源不可用", controller.state.value.error?.userMessage)

        scope.cancel()
    }

    @Test
    fun `V-3a MusicSourceSession prefetch with pre-warmed StreamLinks triggers zero Bilibili API and zero CDN preload`(): Unit = runBlocking {
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val apiCalls = AtomicInteger(0)
        val cdnCalls = AtomicInteger(0)

        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                apiCalls.incrementAndGet()
                return ResolvedAudioStream(
                    url = "https://upos.bilivideo.com/pre.m4s",
                    quality = AudioQuality.Q320K,
                    expiresAtEpochMs = System.currentTimeMillis() + 600_000L,
                )
            }
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val tmpDir = Files.createTempDirectory("m3-prefetch-cache").toFile()
        val simpleCache = SimpleCache(tmpDir, NoOpCacheEvictor(), StandaloneDatabaseProvider(app()))
        val http = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                cdnCalls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/mp4")
                    .body(ByteArray(128).toResponseBody("audio/mp4".toMediaTypeOrNull()))
                    .build()
            }.build()
        val cache = MusicStreamCache(simpleCache, http)
        val session = MusicSourceSession(pipeline, { cache })

        val track = biliTrack("BV1prefetch")
        // Pre-warm StreamLinks manually to prove peekPrimaryCandidate == null blocks bypass
        val cand = pipeline.planCandidates(track, AudioQuality.Q320K).single()
        val sel = session.toSelection(track, cand, AudioQuality.Q320K)
        session.links.put(
            sel.identity,
            ResolvedAudioStream("https://upos.bilivideo.com/pre.m4s", AudioQuality.Q320K, expiresAtEpochMs = System.currentTimeMillis() + 600_000L),
        )

        session.prefetch(track, AudioQuality.Q320K)
        assertEquals(0, apiCalls.get())
        assertEquals(0, cdnCalls.get())

        simpleCache.release()
        tmpDir.deleteRecursively()
    }

    @Test
    fun `V-7a OkHttp MusicStreamRequest cross-host HTTPS 302 sticky allowlist A-B-A and offline playback zero online resolve`() = runBlocking {
        val observed = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        val payload = ByteArray(256) { (it and 0xff).toByte() }
        val http = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request()
                val hdrs = req.headers.names().associate { it.lowercase() to (req.header(it) ?: "") }
                observed += req.url.toString() to hdrs
                when (req.url.toString()) {
                    "https://upos.bilivideo.com/a" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://edge.yirujs.com/b")
                        .body(ByteArray(0).toResponseBody()).build()
                    "https://edge.yirujs.com/b" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://upos.bilivideo.com/c")
                        .body(ByteArray(0).toResponseBody()).build()
                    "https://upos.bilivideo.com/c" -> {
                        if (req.header("Referer") != "https://www.bilibili.com/" || req.header("User-Agent").isNullOrBlank()) {
                            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                                .body(ByteArray(0).toResponseBody()).build()
                        } else {
                            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                                .header("Content-Type", "video/mp4")
                                .header("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                                .header("ETag", "\"etag-bili-1\"")
                                .body(payload.toResponseBody("video/mp4".toMediaTypeOrNull())).build()
                        }
                    }
                    else -> error("unexpected url ${req.url}")
                }
            }.build()

        val req = MusicStreamRequest(
            uri = "https://upos.bilivideo.com/a",
            headers = mapOf(
                "ReFeReR" to "https://www.bilibili.com/",
                "uSeR-AgEnT" to "Mozilla/5.0",
                "Authorization" to "Bearer secret",
                "Cookie" to "buvid3=secret",
                "X-Token" to "tok",
            ),
        )
        req.execute(http, 0L, payload.size.toLong(), null) {}.use { resp ->
            assertEquals(206, resp.code)
            assertArrayEquals(payload, resp.body!!.bytes())
        }
        assertEquals(3, observed.size)
        // Hop 2 (edge.yirujs.com) and Hop 3 (back to upos.bilivideo.com) must ONLY carry Referer & User-Agent
        for (hopIdx in listOf(1, 2)) {
            val h = observed[hopIdx].second
            assertEquals("https://www.bilibili.com/", h["referer"])
            assertEquals("Mozilla/5.0", h["user-agent"])
            assertNull(h["authorization"])
            assertNull(h["cookie"])
            assertNull(h["x-token"])
        }

        // Offline playback second play: isOfflinePlayback == true & online resolve count == 0
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val onlineResolveCount = AtomicInteger(0)
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override fun sourceDisplayName(sourceCode: String) = "Bilibili"
            override fun preferredFileExtension(quality: AudioQuality) = "m4a"
            override fun preferredMimeType(quality: AudioQuality) = "audio/mp4"
            override fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality) = AudioQuality.Q320K
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                onlineResolveCount.incrementAndGet()
                return ResolvedAudioStream("https://upos.bilivideo.com/offline.m4s", AudioQuality.Q320K)
            }
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val offStore = MemOfflineStore()
        val offFiles = MemFilePort()
        val offScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val offMgr = MusicOfflineManager(
            store = offStore,
            filePort = offFiles,
            sourceProvider = lxProvider,
            httpClient = HttpClient(MockEngine {
                respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "audio/mp4"))
            }),
            scope = offScope,
            resolutionPipeline = pipeline,
        )
        val track = biliTrack("BV1local")
        offMgr.enqueueTrack(track, AudioQuality.FLAC)
        withTimeout(3_000L) {
            while (offStore.findById(MusicOfflineManager.itemIdFor(track.key))?.state != DownloadState.COMPLETED) delay(15)
        }
        assertEquals(1, onlineResolveCount.get())

        val backend = FakeBackend()
        val ctrlScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offMgr,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = backend,
            scope = ctrlScope,
        )
        controller.playTrack(track)
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(10) }
        assertTrue(controller.state.value.isOfflinePlayback)
        assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
        assertEquals(1, onlineResolveCount.get()) // zero new online resolve!

        ctrlScope.cancel()
        offScope.cancel()
    }

    @Test
    fun `V-8a OkHttp redirect rejections, Seek edge1-to-edge2 MusicStreamVersionException, and bounded controller versionChanged recovery`() = runBlocking {
        fun executeWith(uri: String, interceptor: (okhttp3.Interceptor.Chain) -> Response): Result<Response> {
            val client = OkHttpClient.Builder().followRedirects(false).addInterceptor(interceptor).build()
            return runCatching {
                MusicStreamRequest(
                    uri,
                    mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to "UA", "Cookie" to "k=v"),
                ).execute(client, 0L, 1024L, null) {}
            }
        }

        // 1. https -> http downgrade
        assertTrue(executeWith("https://a.example/s") { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "http://b.example/s").body(ByteArray(0).toResponseBody()).build()
        }.isFailure)

        // 2. 6-hop loop
        var hops = 0
        assertTrue(executeWith("https://a.example/0") { chain ->
            hops++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "https://a.example/$hops").body(ByteArray(0).toResponseBody()).build()
        }.isFailure)

        // 3. file:// redirect
        assertTrue(executeWith("https://a.example/s") { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "file:///etc/passwd").body(ByteArray(0).toResponseBody()).build()
        }.isFailure)

        // 4. userinfo in redirect Location
        assertTrue(executeWith("https://a.example/s") { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "https://user:pass@b.example/s").body(ByteArray(0).toResponseBody()).build()
        }.isFailure)

        // 5. missing Location
        assertTrue(executeWith("https://a.example/s") { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .body(ByteArray(0).toResponseBody()).build()
        }.isFailure)

        // 6. http -> http cross-origin strips ALL headers (including Referer & User-Agent)
        var httpCrossReferer: String? = "unexpected"
        var httpCrossUa: String? = "unexpected"
        executeWith("http://a.example/s") { chain ->
            val req = chain.request()
            if (req.url.host == "a.example") {
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                    .header("Location", "http://b.example/s").body(ByteArray(0).toResponseBody()).build()
            } else {
                httpCrossReferer = req.header("Referer")
                httpCrossUa = req.header("User-Agent")
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "audio/mp4")
                    .body(ByteArray(64).toResponseBody("audio/mp4".toMediaTypeOrNull())).build()
            }
        }.getOrThrow().close()
        assertNull(httpCrossReferer)
        assertNull(httpCrossUa)

        // 7. Post-302 fake 200 text/html throws MusicStreamNonAudioException
        val fake200 = executeWith("https://a.example/s") { chain ->
            val req = chain.request()
            if (req.url.host == "a.example") {
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                    .header("Location", "https://b.example/s").body(ByteArray(0).toResponseBody()).build()
            } else {
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "text/html")
                    .body("<html>403</html>".toResponseBody("text/html".toMediaTypeOrNull())).build()
            }
        }
        assertTrue(fake200.exceptionOrNull() is MusicStreamNonAudioException)

        // 8. Real MusicStreamCache: initial 302->edge1, Seek 302->edge2 triggers MusicStreamVersionException
        //    and KiraMusicService.loadErrorHandlingPolicy() returns C.TIME_UNSET
        val tmpDir = Files.createTempDirectory("m3-seek-version").toFile()
        val simpleCache = SimpleCache(tmpDir, NoOpCacheEvictor(), StandaloneDatabaseProvider(app()))
        val rangeCalls = AtomicInteger(0)
        val audioTotal = 128 * 1024
        val versionHttp = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req = chain.request()
            when (req.url.host) {
                "upos.bilivideo.com" -> {
                    val targetHost = if (rangeCalls.incrementAndGet() == 1) "edge1.yirujs.com" else "edge2.yirujs.com"
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://$targetHost/media.m4s").body(ByteArray(0).toResponseBody()).build()
                }
                "edge1.yirujs.com", "edge2.yirujs.com" -> {
                    val range = req.header("Range").orEmpty()
                    val m = Regex("bytes=(\\d+)-(\\d*)").matchEntire(range)
                    val start = m?.groupValues?.get(1)?.toLong() ?: 0L
                    val end = m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toLong() ?: (audioTotal - 1).toLong()
                    val len = (end - start + 1).toInt()
                    val tag = if (req.url.host == "edge1.yirujs.com") "\"e1\"" else "\"e2\""
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                        .header("Content-Type", "video/mp4")
                        .header("Content-Range", "bytes $start-$end/$audioTotal")
                        .header("ETag", tag)
                        .body(ByteArray(len) { 0x33 }.toResponseBody("video/mp4".toMediaTypeOrNull())).build()
                }
                else -> error("unexpected host ${req.url.host}")
            }
        }.build()
        val streamCache = MusicStreamCache(simpleCache, versionHttp)
        val dsFactory = streamCache.factory(
            identity = "bili:seek-key",
            uri = "https://upos.bilivideo.com/track.m4s",
            headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to "UA"),
        )
        val ds = dsFactory.createDataSource()
        // First read at offset 0 -> edge1
        ds.open(DataSpec.Builder().setUri("https://upos.bilivideo.com/track.m4s").setPosition(0).setLength(1024).build())
        val buf = ByteArray(1024)
        assertTrue(ds.read(buf, 0, buf.size) > 0)
        ds.close()
        // Seek far ahead (outside cached span) -> edge2 with different host/etag -> MusicStreamVersionException
        var threwVersion = false
        try {
            ds.open(DataSpec.Builder().setUri("https://upos.bilivideo.com/track.m4s").setPosition(65536).setLength(1024).build())
            ds.read(buf, 0, buf.size)
        } catch (_: MusicStreamVersionException) {
            threwVersion = true
        } finally {
            runCatching { ds.close() }
        }
        assertTrue(threwVersion)

        val loadPolicy = KiraMusicService.loadErrorHandlingPolicy()
        val dummyLoadInfo = LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(1L, DataSpec.Builder().setUri("https://upos.bilivideo.com/track.m4s").build(), 0L),
            MediaLoadData(C.DATA_TYPE_MEDIA),
            MusicStreamVersionException(),
            1,
        )
        assertEquals(C.TIME_UNSET, loadPolicy.getRetryDelayMsFor(dummyLoadInfo))
        simpleCache.release()
        tmpDir.deleteRecursively()

        // 9. Controller bounded versionChanged recovery:
        //    first recovery succeeds (resolveCount == 2), immediate consecutive without seekTo stops (resolveCount == 2),
        //    explicit seekTo resets consecutive counter up to total cap 3 (resolveCount reaches 4, 4th versionChanged fails)
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val resolveCount = AtomicInteger(0)
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                val n = resolveCount.incrementAndGet()
                return ResolvedAudioStream(
                    url = "https://upos.bilivideo.com/v$n.m4s",
                    quality = AudioQuality.Q320K,
                    headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to "UA"),
                    expiresAtEpochMs = System.currentTimeMillis() + 600_000L,
                )
            }
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val offline = MusicOfflineManager(MemOfflineStore(), MemFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), CoroutineScope(SupervisorJob() + Dispatchers.IO), resolutionPipeline = pipeline)
        val backend = FakeBackend()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = backend,
            scope = scope,
        )

        val track = biliTrack("BV1ver")
        controller.playTrack(track)
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(10) }
        assertEquals(1, resolveCount.get())

        // 1st versionChanged after seek -> recovers at 55_000ms (total=1, resolveCount=2)
        controller.seekTo(55_000L)
        controller.onBackendError(versionChanged = true)
        withTimeout(3_000L) { while (resolveCount.get() < 2 || !controller.state.value.isPlaying) delay(10) }
        assertEquals(2, resolveCount.get())
        assertEquals(55_000L, backend.lastStartPos)
        assertTrue(controller.state.value.isPlaying)

        // Immediate 2nd versionChanged WITHOUT new seekTo -> terminates cleanly, resolveCount stays 2
        controller.onBackendError(versionChanged = true)
        withTimeout(3_000L) { while (controller.state.value.error == null) delay(10) }
        assertEquals(2, resolveCount.get())
        assertFalse(controller.state.value.isPlaying)

        // Fresh play -> verify total cap 3 across multiple explicit seeks
        resolveCount.set(0)
        controller.playTrack(biliTrack("BV1cap"))
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(10) }
        assertEquals(1, resolveCount.get())

        for (i in 1..3) {
            controller.seekTo(10_000L * i)
            controller.onBackendError(versionChanged = true)
            withTimeout(3_000L) { while (resolveCount.get() < i + 1 || !controller.state.value.isPlaying) delay(10) }
            assertEquals(i + 1, resolveCount.get())
            assertEquals(10_000L * i, backend.lastStartPos)
        }
        // 4th seek + versionChanged exceeds total cap 3 -> stops without resolving again
        controller.seekTo(45_000L)
        controller.onBackendError(versionChanged = true)
        withTimeout(3_000L) { while (controller.state.value.error == null) delay(10) }
        assertEquals(4, resolveCount.get())
        assertFalse(controller.state.value.isPlaying)

        scope.cancel()
    }

    @Test
    fun `V-9a MusicQueueSnapshot sanitizes on write, restores mixed and legacy v1, fails closed on tampered JSON, and handles unregistered provider`(): Unit = runBlocking {
        val dir = Files.createTempDirectory("m3-queue-snap").toFile()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = MusicQueueStore(dir, ioScope)

        val dirtyBili = AudioTrack(
            key = AudioTrackKey(SourceProviderId.BILIBILI, "bili", "BV1snap"),
            title = "BiliSnap",
            artist = "UP",
            coverUrl = "https://i1.hdslb.com/a.jpg?token=SECRET#frag",
            durationMs = 150_000L,
            extra = mapOf("bvid" to "BV1snap", "cid" to "123456", "Cookie" to "buvid3=LEAK"),
        )
        val cleanWy = wyTrack("wy1")
        val stateToSave = MusicPlaybackUiState(
            queue = listOf(cleanWy, dirtyBili),
            currentIndex = 1,
            positionMs = 66_000L,
            durationMs = 150_000L,
            playMode = PlayMode.SHUFFLE,
            activeQuality = AudioQuality.Q320K,
            activeScriptId = "provider:bilibili",
            scriptVersion = "builtin:v1",
        )
        store.save(stateToSave)
        val snapFile = File(dir, "music-queue-v1.json")
        withTimeout(3_000L) { while (!snapFile.exists()) delay(15) }
        val rawDisk = snapFile.readText()
        assertFalse(rawDisk.contains("SECRET"))
        assertFalse(rawDisk.contains("LEAK"))
        assertFalse(rawDisk.contains("Cookie"))

        val restored = store.restore()
        assertNotNull(restored)
        assertEquals(2, restored!!.queue.size)
        assertEquals(1, restored.currentIndex)
        assertEquals(66_000L, restored.positionMs)
        assertEquals("", restored.queue[1].coverUrl) // ?@# cover stripped on write
        assertEquals(mapOf("bvid" to "BV1snap", "cid" to "123456"), restored.queue[1].extra)

        // Resume from restored snapshot via controller.retryCurrentTrack() preserves 66_000ms
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val lxProvider = LxScriptProvider(scripts, { stubSandbox() }, prefs)
        val biliProvider = object : AudioSourceProvider {
            override val providerId = SourceProviderId.BILIBILI
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
                ResolvedAudioStream("https://upos.bilivideo.com/resumed.m4s", AudioQuality.Q320K)
        }
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val offline = MusicOfflineManager(MemOfflineStore(), MemFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), ioScope, resolutionPipeline = pipeline)
        val backend = FakeBackend()
        val ctrlScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = backend,
            scope = ctrlScope,
            queueStore = store,
        )
        withTimeout(3_000L) { while (!controller.state.value.hasActiveTrack) delay(15) }
        controller.retryCurrentTrack()
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(15) }
        assertEquals(66_000L, backend.lastStartPos)
        ctrlScope.cancel()

        // Legacy v1 LX_SCRIPT-only JSON restores cleanly (use isolated dir so prior store's async writer never races)
        val legacyDir = Files.createTempDirectory("m3-queue-legacy").toFile()
        val legacyStore = MusicQueueStore(legacyDir, ioScope)
        val legacySnapFile = File(legacyDir, "music-queue-v1.json")
        val legacyJson = """
            {"version":1,"queue":[{"key":{"providerId":"lx_script","sourceCode":"wy","trackId":"w1"},"title":"T","artist":"A","coverUrl":"https://p1.music.126.net/a.jpg","durationMs":100000,"extra":{"songmid":"abc"}}],"index":0,"trackKey":"lx_script:wy:w1","position":12000,"mode":"SEQUENTIAL","quality":"Q320K","scriptId":"s1","scriptVersion":"v1"}
        """.trimIndent()
        legacySnapFile.writeText(legacyJson)
        val legacyRestored = legacyStore.restore()
        assertNotNull(legacyRestored)
        assertEquals(12_000L, legacyRestored!!.positionMs)

        // Tampered JSONs MUST fail-closed (return null)
        val badProviderJson = legacyJson.replace("\"lx_script\"", "\"../evil\"").replace("lx_script:wy:w1", "../evil:wy:w1")
        legacySnapFile.writeText(badProviderJson)
        assertNull(legacyStore.restore())

        val upperProviderJson = legacyJson.replace("\"lx_script\"", "\"UPPER\"").replace("lx_script:wy:w1", "UPPER:wy:w1")
        legacySnapFile.writeText(upperProviderJson)
        assertNull(legacyStore.restore())

        val spaceSourceJson = legacyJson.replace("\"wy\"", "\"bili bad\"").replace("lx_script:wy:w1", "lx_script:bili bad:w1")
        legacySnapFile.writeText(spaceSourceJson)
        assertNull(legacyStore.restore())

        val dirtyCoverJson = legacyJson.replace("https://p1.music.126.net/a.jpg", "https://p1.music.126.net/a.jpg?leak=1")
        legacySnapFile.writeText(dirtyCoverJson)
        assertNull(legacyStore.restore())

        // Snapshot with unregistered valid providerId restores without crash, playing returns "当前音源不可用"
        val unregisteredJson = """
            {"version":1,"queue":[{"key":{"providerId":"removed_src","sourceCode":"rem","trackId":"r1"},"title":"Old","artist":"A","coverUrl":"","durationMs":100000,"extra":{}}],"index":0,"trackKey":"removed_src:rem:r1","position":5000,"mode":"SEQUENTIAL","quality":"Q320K","scriptId":"provider:removed_src","scriptVersion":"builtin:v1"}
        """.trimIndent()
        legacySnapFile.writeText(unregisteredJson)
        val unregRestored = legacyStore.restore()
        assertNotNull(unregRestored)

        val ctrlScope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller2 = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = FakeBackend(),
            scope = ctrlScope2,
            queueStore = legacyStore,
        )
        withTimeout(3_000L) { while (!controller2.state.value.hasActiveTrack) delay(15) }
        controller2.retryCurrentTrack()
        withTimeout(3_000L) { while (controller2.state.value.error == null) delay(15) }
        assertEquals("当前音源不可用", controller2.state.value.error?.userMessage)

        ctrlScope2.cancel()
        ioScope.cancel()
        dir.deleteRecursively()
        legacyDir.deleteRecursively()
    }

    @Test
    fun `V-11a KiraStreamApp registers BilibiliAudioProvider while keeping jsSandboxPort strictly lazy`() {
        val kiraApp = app() as KiraStreamApp
        // Verify Bilibili is wired into catalog and resolution pipeline
        val searchCodes = kiraApp.musicCatalogService.availableSearchSources().map { it.sourceCode }
        assertTrue("bili" in searchCodes)
        assertNotNull(kiraApp.audioResolutionPipeline.providerFor(SourceProviderId.BILIBILI))

        // Verify jsSandboxPort lazy delegate has NOT been initialized
        val delegateField = KiraStreamApp::class.java.getDeclaredField("jsSandboxPort\$delegate")
        delegateField.isAccessible = true
        val lazyDelegate = delegateField.get(kiraApp) as Lazy<*>
        assertFalse("jsSandboxPort must remain strictly lazy during startup and Bilibili wiring", lazyDelegate.isInitialized())
    }

    @Test
    fun `V-3a controller coexistence online fake-200 fallback and LX total failure with v181 cross-platform never invokes Bilibili, plus Bilibili searchSourcePage pagination`(): Unit = runBlocking {
        val prefs = MusicPreferences(Kv())
        val scripts = MemScripts()
        val sA = LxScriptRecord(
            id = "sA",
            metadata = LxScriptMetadata("SourceA"),
            rawScript = "/*A*/",
            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            isActive = true,
        )
        val sB = LxScriptRecord(
            id = "sB",
            metadata = LxScriptMetadata("SourceB"),
            rawScript = "/*B*/",
            supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            isActive = false,
        )
        scripts.saveScript(sA, activate = true)
        scripts.saveScript(sB, activate = false)

        var failAllLx = false
        val lxCalls = mutableListOf<String>()
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("LX"), emptyList())
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                lxCalls += script.id
                if (failAllLx) throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${script.id} failed"))
                return ResolvedAudioStream("https://lx.example/${script.id}/${track.key.trackId}.mp3", quality)
            }
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val lxProvider = LxScriptProvider(scripts, { sandbox }, prefs)

        val biliResolveCalls = AtomicInteger(0)
        val biliSearchCalls = AtomicInteger(0)
        val biliProvider = object : AudioSourceProvider, MusicSearchSource {
            override val providerId = SourceProviderId.BILIBILI
            override val sourceCode = "bili"
            override val displayName = "Bilibili"
            override suspend fun supportedPlatforms() = setOf("bili")
            override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
            override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                biliResolveCalls.incrementAndGet()
                return ResolvedAudioStream("https://upos.bilivideo.com/b.m4s", AudioQuality.Q320K)
            }
            override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> = searchTracks(query, limit, 1)
            override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
                biliSearchCalls.incrementAndGet()
                val start = (page - 1) * limit + 1
                return (start until start + limit).map { i -> biliTrack("BV1p${page}_$i") }
            }
        }
        val emptyWyPlatform = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts() = emptyList<MusicChartSummary>()
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchPlaylistDetail(playlistId: String) = ExternalPlaylistDetail("wy", playlistId, "", "", emptyList())
            override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? = null
        }
        val catalog = MusicCatalogService(platforms = listOf(emptyWyPlatform), extraSearchSources = listOf(biliProvider))
        val pipeline = DefaultAudioResolutionPipeline(scripts, lxProvider, prefs, additionalProviders = listOf(biliProvider))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val offline = MusicOfflineManager(MemOfflineStore(), MemFilePort(), lxProvider, HttpClient(MockEngine { respond("") }), scope, resolutionPipeline = pipeline)
        val backend = FakeBackend()
        val controller = MusicPlaybackController(
            resolutionPipeline = pipeline,
            lyricsRepository = emptyLyricsRepo(),
            offlineManager = offline,
            preferences = prefs,
            mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
            backend = backend,
            scope = scope,
            catalogService = catalog,
        )

        // 1. Online fake-200 on sA -> falls back to sB cleanly, Bilibili resolve/search == 0
        controller.playTrack(wyTrack("w_fake200"))
        withTimeout(3_000L) { while (!controller.state.value.isPlaying) delay(10) }
        assertEquals("sA", controller.state.value.activeScriptId)
        controller.onBackendError(nonAudio = true)
        withTimeout(3_000L) { while (controller.state.value.activeScriptId != "sB" || !controller.state.value.isPlaying) delay(10) }
        assertTrue(controller.state.value.isPlaying)
        assertEquals(0, biliResolveCalls.get())
        assertEquals(0, biliSearchCalls.get())

        // 2. Total LX failure with v1.8.1 cross-platform autoFallback ON -> sA/sB each tried once, Bilibili NEVER invoked!
        failAllLx = true
        lxCalls.clear()
        controller.playTrack(wyTrack("w_allfail"))
        withTimeout(3_000L) { while (controller.state.value.error == null) delay(10) }
        assertEquals(listOf("sA", "sB"), lxCalls)
        assertEquals(0, biliResolveCalls.get())
        assertEquals(0, biliSearchCalls.get())

        // 3. Open-source MusicSearchStateHolder pagination for Bilibili (page 1 -> loadNextPage page 2)
        val holder = MusicSearchStateHolder(catalogService = catalog, scope = scope, pageSize = 5)
        holder.submitSearch("YOASOBI")
        withTimeout(3_000L) { while (holder.uiState.value.isInitialSearching) delay(10) }
        assertEquals(5, holder.uiState.value.sources["bili"]?.tracks?.size)
        assertEquals(true, holder.uiState.value.sources["bili"]?.hasMore)
        holder.loadNextPage("bili")
        withTimeout(3_000L) { while ((holder.uiState.value.sources["bili"]?.tracks?.size ?: 0) < 10) delay(10) }
        assertEquals(10, holder.uiState.value.sources["bili"]?.tracks?.size)
        assertEquals(2, holder.uiState.value.sources["bili"]?.page)

        scope.cancel()
    }
}
