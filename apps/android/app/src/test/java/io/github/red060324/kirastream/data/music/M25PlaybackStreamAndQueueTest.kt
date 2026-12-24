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
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.scriptVersionHash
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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class M25PlaybackStreamAndQueueTest {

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

    private class EmptyOfflineStore : OfflineDownloadStore {
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> = MutableStateFlow(emptyList())
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> = MutableStateFlow(emptyList())
        override suspend fun findById(id: String): OfflineDownloadItem? = null
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? = null
        override suspend fun upsert(item: OfflineDownloadItem) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class NoopFilePort : MusicOfflineFilePort {
        override fun ensureTracksDir() = Unit
        override fun partLength(partFileName: String): Long = 0L
        override fun truncatePart(partFileName: String) = Unit
        override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) = Unit
        override fun deletePart(partFileName: String) = Unit
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean = false
        override fun finalExists(finalFileName: String): Boolean = false
        override fun finalLength(finalFileName: String): Long = 0L
        override fun deleteFinal(finalFileName: String) = Unit
        override fun absoluteFinalPath(finalFileName: String): String = ""
        override fun listPartFileNames(): List<String> = emptyList()
    }

    private class FakeBackend : MusicPlayerBackend {
        val playedTracks = CopyOnWriteArrayList<AudioTrack>()
        @Volatile var lastStartPos = 0L
        @Volatile var positionMs = 0L
        @Volatile var playing = false
        @Volatile var hasMediaFlag = false

        override fun playMedia(
            track: AudioTrack, uri: String, headers: Map<String, String>,
            customCacheKey: String?, isOfflineLocalFile: Boolean, startPositionMs: Long,
        ) {
            playedTracks += track
            lastStartPos = startPositionMs
            positionMs = startPositionMs
            hasMediaFlag = true
            playing = true
        }
        override fun setPlayWhenReady(play: Boolean) { playing = play }
        override fun seekTo(positionMs: Long) { this.positionMs = positionMs }
        override fun stopAndClear() { playing = false; hasMediaFlag = false }
        override fun currentPositionMs(): Long = positionMs
        override fun currentDurationMs(): Long = 180_000L
        override fun hasMedia(): Boolean = hasMediaFlag
        override fun isRunning(): Boolean = playing
    }

    private fun track(id: String, source: String = "wy") = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = "Song $id",
        artist = "Artist",
        durationMs = 180_000L,
    )

    private fun script(id: String, name: String, raw: String = "//$id", active: Boolean = false) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name, version = "1.0.0"),
        rawScript = raw,
        supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC))),
        isActive = active,
    )

    private suspend fun await(cond: () -> Boolean) = withTimeout(5_000L) {
        while (!cond()) delay(10)
    }

    /** V-1.a / V-2.a / V-3.a: In-place fake-200 guard on playback stream + byte-exact peek + cause-chain C.TIME_UNSET. */
    @Test
    fun streamCache_guardsFake200_preservesExactBytes_allowsOffset206_andSkipsExoRetries() {
        val root = Files.createTempDirectory("m25_stream_").toFile()
        val db = StandaloneDatabaseProvider(app())
        val cache = SimpleCache(File(root, "cache"), NoOpCacheEvictor(), db)
        val audioBytes = ByteArray(256) { idx -> if (idx < 3) "ID3"[idx].code.toByte() else (idx and 0xFF).toByte() }
        val offsetChunk = "<!DOCTYPE html>binary-mid-frame".encodeToByteArray()
        val requestCount = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount.incrementAndGet()
                val req = chain.request()
                val path = req.url.encodedPath
                when (path) {
                    "/good-mp3" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Type", "audio/mpeg")
                        .body(audioBytes.toResponseBody("audio/mpeg".toMediaTypeOrNull())).build()
                    "/good-octet" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Type", "application/octet-stream")
                        .body(audioBytes.toResponseBody("application/octet-stream".toMediaTypeOrNull())).build()
                    "/good-blank" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(audioBytes.toResponseBody(null)).build()
                    "/good-offset206" -> {
                        val total = 100 + offsetChunk.size
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                            .header("Content-Type", "application/octet-stream")
                            .header("Content-Range", "bytes 100-${total - 1}/$total")
                            .body(offsetChunk.toResponseBody("application/octet-stream".toMediaTypeOrNull())).build()
                    }
                    "/fake-json" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Type", "application/json;charset=UTF-8")
                        .body("""{"code":404,"msg":"vip"}""".toResponseBody("application/json".toMediaTypeOrNull())).build()
                    "/fake-html" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Type", "TEXT/HTML; charset=utf-8")
                        .body("<html>404</html>".toResponseBody("text/html".toMediaTypeOrNull())).build()
                    "/fake-bom-octet" -> {
                        val payload = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  <!doctype html>".encodeToByteArray()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .header("Content-Type", "application/octet-stream")
                            .body(payload.toResponseBody("application/octet-stream".toMediaTypeOrNull())).build()
                    }
                    "/downgrade" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "http://music.163.com/404")
                        .body(ByteArray(0).toResponseBody(null)).build()
                    else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("NotFound")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        try {
            val streamCache = MusicStreamCache(cache, client)
            fun readAll(uri: String, start: Long = 0L): ByteArray {
                val ds = streamCache.factory("id:$uri:$start", uri, emptyMap()).createDataSource()
                try {
                    ds.open(DataSpec.Builder().setUri("music://stream").setPosition(start).build())
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(32)
                    while (true) {
                        val n = ds.read(buf, 0, buf.size)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    return out.toByteArray()
                } finally {
                    ds.close()
                }
            }

            // V-1.a: Valid audio/*, octet-stream (64B peek), blank Content-Type -> 1 HTTP call each & byte-exact!
            for (path in listOf("/good-mp3", "/good-octet", "/good-blank")) {
                requestCount.set(0)
                val actual = readAll("https://cdn.example.com$path")
                assertEquals("Zero extra RTT for $path", 1, requestCount.get())
                assertArrayEquals("Byte-exact read for $path", audioBytes, actual)
            }
            // Offset > 0 with <!DOCTYPE binary bytes allowed
            requestCount.set(0)
            assertArrayEquals(offsetChunk, readAll("https://cdn.example.com/good-offset206", start = 100L))
            assertEquals(1, requestCount.get())

            // V-2.a: Fake-200 JSON / HTML / BOM-octet-stream -> MusicStreamNonAudioException, 0 cache bytes, 1 HTTP call
            for (path in listOf("/fake-json", "/fake-html", "/fake-bom-octet")) {
                requestCount.set(0)
                val err = runCatching { readAll("https://cdn.example.com$path") }.exceptionOrNull()
                assertTrue("Expected MusicStreamNonAudioException for $path, got $err", err is MusicStreamNonAudioException)
                assertEquals(1, requestCount.get())
            }
            assertEquals(0L, cache.cacheSpace)

            // V-3.a: https -> http downgrade redirect still blocked
            val downgradeErr = runCatching { readAll("https://cdn.example.com/downgrade") }.exceptionOrNull()
            assertTrue(downgradeErr is IOException && downgradeErr !is MusicStreamNonAudioException)

            // V-2.a: LoadErrorHandlingPolicy walks cause chain and returns C.TIME_UNSET for direct & wrapped non-audio
            val policy = KiraMusicService.loadErrorHandlingPolicy()
            val dummyLoadEvent = LoadEventInfo(1L, DataSpec(android.net.Uri.parse("music://stream")), 0L)
            val dummyMedia = MediaLoadData(C.DATA_TYPE_MEDIA)
            val directInfo = LoadErrorHandlingPolicy.LoadErrorInfo(dummyLoadEvent, dummyMedia, MusicStreamNonAudioException(), 1)
            val wrapped = IOException("loader", RuntimeException(MusicStreamNonAudioException()))
            val wrappedInfo = LoadErrorHandlingPolicy.LoadErrorInfo(dummyLoadEvent, dummyMedia, wrapped, 1)
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(directInfo))
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(wrappedInfo))
        } finally {
            cache.release()
            root.deleteRecursively()
        }
    }

    /** V-4.a / V-5.a / V-6.a: 3-source A->B->C non-audio fallback, binding, manual override, retry & legacy hash. */
    @Test
    fun controller_threeSourceFallback_nonAudioRecovery_manualSwitchBinding_andLegacySnapshot() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("m25_ctrl_").toFile()
        try {
            val prefs = MusicPreferences(Kv())
            val scripts = MemScripts()
            val sA = script("sA", "主源A", raw = "//A", active = true)
            val sB = script("sB", "备源B", raw = "//B", active = false)
            val sC = script("sC", "星海C", raw = "//C", active = false)
            scripts.saveScript(sA, activate = true)
            scripts.saveScript(sB, activate = false)
            scripts.saveScript(sC, activate = false)
            prefs.setScriptPriorityOrder(listOf("sA", "sB", "sC"))

            val resolved = CopyOnWriteArrayList<String>()
            var failA = true
            var failC = false
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolved += script.id
                    if (script.id == "sA" && failA) throw MusicDomainException(MusicError.ScriptTimeout())
                    if (script.id == "sC" && failC) throw MusicDomainException(MusicError.ScriptTimeout())
                    return ResolvedAudioStream("https://cdn.example.com/${script.id}/${track.key.trackId}.mp3", quality)
                }
                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(
                store = EmptyOfflineStore(),
                filePort = NoopFilePort(),
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                scope = scope,
                resolutionPipeline = pipeline,
            )
            val lyrics = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { null },
            )
            val backend = FakeBackend()
            val queueStore = MusicQueueStore(dir, scope)
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = queueStore,
            )

            // 1) A fails resolution -> B starts -> ExoPlayer reports fake-200 nonAudio -> seamlessly falls back to C!
            val t1 = track("vip_1")
            controller.playTrack(t1)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sB" }
            controller.onBackendError(nonAudio = true)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sC" }
            assertEquals(listOf("sA", "sB", "sC"), resolved)
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("星海C"))
            assertEquals("sC", prefs.getTrackSourceBinding(t1.key.serialized)?.scriptId)

            // 2) Second play of t1 hits bound C directly (zero A/B calls, no fallback notice!)
            resolved.clear()
            controller.playTrack(t1)
            await { controller.state.value.isPlaying && resolved.size == 1 }
            assertEquals(listOf("sC"), resolved)
            assertNull(controller.state.value.statusNotice)

            // 3) All candidates returning nonAudio terminates cleanly without looping
            val t2 = track("all_bad")
            failA = false
            failC = false
            resolved.clear()
            controller.playTrack(t2)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sA" }
            controller.onBackendError(nonAudio = true)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sB" }
            controller.onBackendError(nonAudio = true)
            await { controller.state.value.isPlaying && controller.state.value.activeScriptId == "sC" }
            controller.onBackendError(nonAudio = true)
            await { !controller.state.value.isResolving && controller.state.value.error != null }
            assertEquals(listOf("sA", "sB", "sC"), resolved)
            assertTrue(controller.state.value.error is MusicError.NetworkFailure)

            // 4) Manual switchCurrentTrackScript(sA) failing with nonAudio NEVER falls back; succeeding updates TrackSourceBinding without changing primary!
            resolved.clear()
            controller.switchCurrentTrackScript("sA")
            await { controller.state.value.isPlaying && controller.state.value.manualOverrideScriptId == "sA" }
            assertEquals("sA", prefs.getTrackSourceBinding(t2.key.serialized)?.scriptId)
            assertEquals("sA", scripts.getActiveScript()?.id)
            controller.onBackendError(nonAudio = true)
            await { !controller.state.value.isResolving && controller.state.value.error != null }
            assertEquals(listOf("sA"), resolved)

            // 5) Legacy v1 Base64(SHA-256) scriptVersion parity check
            val legacyDigest = java.security.MessageDigest.getInstance("SHA-256").digest("//C".encodeToByteArray())
            val legacyBase64 = android.util.Base64.encodeToString(legacyDigest, android.util.Base64.NO_WRAP)
            assertEquals(legacyBase64, scriptVersionHash("//C"))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    /** V-12.a / V-13.a + REV-22: Unified queue semantics, duplicate rows, SHUFFLE playNext, removeFromQueue calibration & legacy v1 snapshot. */
    @Test
    fun controller_unifiedQueueSemantics_shufflePlayNext_removeCalibration_andRawLegacyV1Snapshot() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("m25_queue_").toFile()
        try {
            val prefs = MusicPreferences(Kv())
            val scripts = MemScripts()
            scripts.saveScript(script("s1", "源1", active = true), activate = true)
            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) = error("unused")
                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                    ResolvedAudioStream("https://cdn.example.com/${track.key.trackId}.mp3", quality)
                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }
            val provider = LxScriptProvider(scripts, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
            val offlineMgr = MusicOfflineManager(
                store = EmptyOfflineStore(),
                filePort = NoopFilePort(),
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                scope = scope,
                resolutionPipeline = pipeline,
            )
            val lyrics = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { null },
            )
            val backend = FakeBackend()
            val queueStore = MusicQueueStore(dir, scope)
            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyrics,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = InMemoryMediaFocusCoordinator(),
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                queueStore = queueStore,
            )

            val tA = track("A"); val tB = track("B"); val tC = track("C")
            val tN = track("N"); val tS = track("S"); val tX = track("X"); val tY = track("Y")
            val tD = track("D"); val tE = track("E")

            // 1) Play from playlist:1 index 1 (B), seek 42s, insert Play Next N -> [A, *B*, N, C]
            controller.playFromContext("playlist:1", listOf(tA, tB, tC), 1)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tB }
            controller.seekTo(42_000L)
            controller.playNext(tN)
            val notice1 = controller.state.value.statusNoticeEvent
            assertNotNull(notice1)
            assertEquals("已添加到下一首播放", notice1!!.message)
            assertEquals(listOf(tA, tB, tN, tC), controller.state.value.queue)
            assertEquals("playlist:1", controller.state.value.queueContextId)

            // Tapping current track B in same playlist:1 does NOT reset 42s
            controller.playFromContext("playlist:1", listOf(tA, tB, tC), 1)
            assertEquals(42_000L, controller.state.value.positionMs)
            // Pausing B then tapping B resumes from 42s without resetting to 0
            controller.pause()
            controller.playFromContext("playlist:1", listOf(tA, tB, tC), 1)
            await { controller.state.value.isPlaying }
            assertEquals(42_000L, controller.state.value.positionMs)

            // Tapping C in same playlist:1 preserves inserted N and switches to C from 0s
            controller.playFromContext("playlist:1", listOf(tA, tB, tC), 2)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tC }
            assertEquals(listOf(tA, tB, tN, tC), controller.state.value.queue)
            assertEquals(0L, controller.state.value.positionMs)

            // 2) Search/OST single-track insert S preserves playlist:1 queue & context
            controller.playSingleInsert(tS)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tS }
            assertEquals(listOf(tA, tB, tN, tC, tS), controller.state.value.queue)
            assertEquals("playlist:1", controller.state.value.queueContextId)

            // 3) Play Next on current track S emits notice without re-inserting
            controller.playNext(tS)
            assertEquals("正在播放当前曲目", controller.state.value.statusNotice)
            assertEquals(5, controller.state.value.queue.size)

            // 4) SHUFFLE mode: consecutive playNext(X), playNext(Y) (LIFO) + dedup of track A before currentIndex!
            controller.setPlayMode(PlayMode.SHUFFLE)
            controller.playNext(tX)
            val nX = controller.state.value.statusNoticeEvent!!
            controller.playNext(tY)
            val nY = controller.state.value.statusNoticeEvent!!
            assertNotEquals("Consecutive identical notice texts must increment event ID", nX.id, nY.id)
            // Deduplicating A (which was BEFORE currentIndex) adjusts currentIndex cleanly!
            controller.playNext(tA)
            assertEquals(3, controller.pendingPlayNextCount)
            val curIdx = controller.state.value.currentIndex
            assertEquals(tS, controller.state.value.queue[curIdx])
            assertEquals(listOf(tA, tY, tX), controller.state.value.queue.subList(curIdx + 1, curIdx + 4))

            // REV-22: Removing Y from pending Play Next block calibrates pendingPlayNextCount 3 -> 2
            controller.removeFromQueue(curIdx + 2)
            assertEquals(2, controller.pendingPlayNextCount)
            // In SHUFFLE mode, skipNext/onTrackEnded strictly consumes A then X!
            controller.onTrackEnded()
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tA }
            assertEquals(1, controller.pendingPlayNextCount)
            controller.skipNext(manual = true)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tX }
            assertEquals(0, controller.pendingPlayNextCount)

            // 5) Different playlist P2 / playAllFromContext replaces queue & updates queueContextId
            controller.playFromContext("playlist:2", listOf(tD, tE), 1)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tE }
            assertEquals(listOf(tD, tE), controller.state.value.queue)
            assertEquals("playlist:2", controller.state.value.queueContextId)
            controller.playAllFromContext("playlist:1", listOf(tA, tB))
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tA }
            assertEquals("playlist:1", controller.state.value.queueContextId)

            // 6) PlaybackQueueSheet playQueueIndex keeps context & tapping current index does NOT reset position
            controller.seekTo(15_000L)
            controller.playQueueIndex(0)
            assertEquals(15_000L, controller.state.value.positionMs)
            assertEquals("playlist:1", controller.state.value.queueContextId)

            // 7) Duplicate tracks [A, B, A] in same online context: playing row 0 (A) then tapping row 2 (A) jumps to index 2!
            controller.playFromContext("online:wy:dup", listOf(tA, tB, tA), 0)
            await { controller.state.value.isPlaying && controller.state.value.currentIndex == 0 }
            controller.playFromContext("online:wy:dup", listOf(tA, tB, tA), 2)
            await { controller.state.value.isPlaying && controller.state.value.currentIndex == 2 }

            // 8) Empty queue playNext & playSingleInsert start playback cleanly
            controller.clearSession()
            controller.playNext(tX)
            await { controller.state.value.isPlaying && controller.state.value.currentTrack == tX }

            // 9) Raw legacy v1 JSON literal (NO queueContextId key) restores cleanly + bidirectional sanitization!
            // Use an isolated directory so the active controller's async MusicQueueStore writer from step 8 cannot race.
            val legacyDir = Files.createTempDirectory("m25_legacy_").toFile()
            try {
                val legacyStore = MusicQueueStore(legacyDir, scope)
                val legacyV1Json = """
                    {
                      "version": 1,
                      "queue": [{
                        "key": {"providerId": "lx_script", "sourceCode": "wy", "trackId": "A"},
                        "title": "Song A",
                        "artist": "Artist",
                        "album": "",
                        "coverUrl": "",
                        "durationMs": 180000,
                        "extra": {}
                      }],
                      "index": 0,
                      "trackKey": "lx_script:wy:A",
                      "position": 42000,
                      "mode": "SEQUENTIAL",
                      "quality": "Q320K",
                      "scriptId": "s1",
                      "scriptVersion": "${scriptVersionHash("//s1")}"
                    }
                """.trimIndent()
                File(legacyDir, "music-queue-v1.json").writeText(legacyV1Json)
                val restoredLegacy = legacyStore.restore()
                assertNotNull(restoredLegacy)
                assertNull(restoredLegacy!!.queueContextId)
                assertEquals(42_000L, restoredLegacy.positionMs)

                // Dirty queueContextId containing secret query is stripped on BOTH write and read
                val dirtyState = restoredLegacy.copy(queueContextId = "playlist:1?token=SECRET#frag")
                assertNull(MusicQueueSnapshot.from(dirtyState).queueContextId)
                val dirtyJson = legacyV1Json.replace(
                    "\"scriptVersion\":",
                    "\"queueContextId\": \"https://evil.com/x?a=1\", \"scriptVersion\":",
                )
                File(legacyDir, "music-queue-v1.json").writeText(dirtyJson)
                val restoredDirty = legacyStore.restore()
                assertNotNull(restoredDirty)
                assertNull(restoredDirty!!.queueContextId)
            } finally {
                legacyDir.deleteRecursively()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
