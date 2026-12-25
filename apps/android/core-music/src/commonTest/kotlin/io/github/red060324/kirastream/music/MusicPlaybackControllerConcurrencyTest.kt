package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LrcParser
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.playback.MusicPlaybackController
import io.github.red060324.kirastream.music.playback.MusicPlayerBackend
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * V-11.b: Multi-threaded concurrency stress test for lifted commonMain MusicPlaybackController:
 * - Fires 50 concurrent alternating operations (playTrack, switchQuality, setSleepTimer, pause, clearSession)
 * - Uses controllable delayed fake sandbox & fake lyricsRepository
 * - Asserts zero concurrency exceptions/deadlocks, final state & lyrics strictly match final generation,
 *   and after clearSession() all 4 job categories (resolve, lyrics, sleepTimer, progressPoller) are inactive.
 */
class MusicPlaybackControllerConcurrencyTest {

    @Test
    fun concurrent50Ops_noStaleStreamOrLyricsOverwrite_andClearSessionStopsAllFourJobCategories(): Unit = runBlocking {
        val controllerJob = SupervisorJob()
        val controllerScope = CoroutineScope(controllerJob + Dispatchers.Default)
        try {
            val focus = InMemoryMediaFocusCoordinator()
            val backend = ThreadSafeRecordingBackend()
            val scriptStore = InMemoryLxScriptStore()
            scriptStore.saveScript(
                LxScriptRecord(
                    id = "s1",
                    metadata = LxScriptMetadata("ConcurrentSource"),
                    rawScript = "/* @name ConcurrentSource */",
                    supportedSources = listOf(
                        LxPlatformCapability(
                            "wy",
                            listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC),
                        ),
                    ),
                    isActive = true,
                ),
                activate = true,
            )

            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) =
                    LxScriptValidationResult(LxScriptMetadata("x"), emptyList())

                override suspend fun resolveMusicUrl(
                    script: LxScriptRecord,
                    track: AudioTrack,
                    quality: AudioQuality,
                ): ResolvedAudioStream {
                    // Older tracks take longer to resolve so out-of-order completion is actively provoked
                    val delayMs = if (track.key.trackId == "final_track") 5L else 35L
                    delay(delayMs)
                    return ResolvedAudioStream(
                        url = "https://cdn.example.com/${track.key.trackId}/${quality.code}.mp3",
                        quality = quality,
                    )
                }

                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }

            val prefs = MusicPreferences(ThreadSafeKvStore())
            val provider = LxScriptProvider(scriptStore, { sandbox }, prefs)
            val offlineMgr = MusicOfflineManager(
                store = InMemoryOfflineStore(),
                filePort = NoOpOfflineFilePort(),
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                scope = controllerScope,
            )
            val lyricsRepo = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { track ->
                    val delayMs = if (track.key.trackId == "final_track") 5L else 40L
                    delay(delayMs)
                    LrcParser.parse("[00:01.00]Lyrics for ${track.key.trackId}")
                },
            )

            val controller = MusicPlaybackController(
                sourceProvider = provider,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = focus,
                backend = backend,
                scope = controllerScope,
                pollIntervalMs = 20L,
            )

            // 1. Fire 50 concurrent mixed operations across Dispatchers.Default
            val tracks = (0 until 20).map { i -> sampleTrack("t_$i") }
            val tasks = (0 until 50).map { op ->
                async(Dispatchers.Default) {
                    when (op % 5) {
                        0 -> controller.playTrack(tracks[op % tracks.size], tracks)
                        1 -> controller.switchQuality(if (op % 2 == 0) AudioQuality.FLAC else AudioQuality.Q320K)
                        2 -> controller.setSleepTimer(SleepTimerPreset.MIN_15)
                        3 -> controller.pause()
                        else -> controller.clearSession()
                    }
                }
            }
            tasks.awaitAll()

            // 2. Now issue one authoritative final generation while slow prior tasks may still be unwinding
            val finalTrack = sampleTrack("final_track")
            controller.playTrack(finalTrack, listOf(finalTrack))
            controller.setSleepTimer(SleepTimerPreset.MIN_15)

            // Wait for finalTrack + its lyrics to settle and any stale coroutines to finish/cancel
            awaitCondition {
                val s = controller.state.value
                s.currentTrack?.key == finalTrack.key &&
                    s.isPlaying &&
                    !s.isResolving &&
                    !s.isLyricsLoading &&
                    s.lyrics != null
            }
            delay(80L)

            val settled = controller.state.value
            assertEquals(finalTrack.key, settled.currentTrack?.key)
            assertTrue(settled.isPlaying)
            assertEquals("Lyrics for final_track", settled.lyrics?.lines?.firstOrNull()?.text)
            assertEquals("music:lx_script:wy:final_track:${settled.activeQuality.code}", settled.lastCacheKey)

            // 3. Call clearSession() and verify ALL 4 job categories (resolve, lyrics, sleepTimer, progressPoller) stop
            controller.clearSession()
            delay(60L)

            val cleared = controller.state.value
            assertFalse(cleared.isPlaying)
            assertFalse(cleared.hasActiveTrack)
            assertNull(cleared.lyrics)
            assertEquals(SleepTimerPreset.OFF, cleared.sleepTimer.preset)

            // Only the 1 init focus-collector child job should remain active in controllerJob
            val activeChildren = controllerJob.children.count { it.isActive }
            assertEquals(
                1,
                activeChildren,
                "Expected only the 1 focus collector active after clearSession(), found $activeChildren active children",
            )
        } finally {
            controllerScope.cancel()
        }
    }

    private suspend fun awaitCondition(cond: () -> Boolean) {
        repeat(150) {
            if (cond()) return
            delay(20L)
        }
        assertTrue(cond(), "Condition timed out")
    }

    private fun sampleTrack(id: String) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", id),
        title = "Song $id",
        artist = "Artist",
        durationMs = 180_000L,
    )

    private class ThreadSafeRecordingBackend : MusicPlayerBackend {
        private val lock = PlatformLock()
        private var pos = 0L
        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            lock.withLock { pos = startPositionMs }
        }
        override fun setPlayWhenReady(play: Boolean) = Unit
        override fun seekTo(positionMs: Long) { lock.withLock { pos = positionMs } }
        override fun stopAndClear() { lock.withLock { pos = 0L } }
        override fun currentPositionMs(): Long = lock.withLock { pos += 10L; pos }
        override fun currentDurationMs(): Long = 180_000L
    }

    private class ThreadSafeKvStore : KeyValueStore {
        private val lock = PlatformLock()
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = lock.withLock { map[key] as? String ?: default }
        override fun putString(key: String, value: String) { lock.withLock { map[key] = value } }
        override fun getInt(key: String, default: Int): Int = lock.withLock { map[key] as? Int ?: default }
        override fun putInt(key: String, value: Int) { lock.withLock { map[key] = value } }
        override fun getFloat(key: String, default: Float): Float = lock.withLock { map[key] as? Float ?: default }
        override fun putFloat(key: String, value: Float) { lock.withLock { map[key] = value } }
        override fun getBoolean(key: String, default: Boolean): Boolean = lock.withLock { map[key] as? Boolean ?: default }
        override fun putBoolean(key: String, value: Boolean) { lock.withLock { map[key] = value } }
        override fun remove(key: String) { lock.withLock { map.remove(key) } }
    }

    private class InMemoryLxScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull(LxScriptRecord::isActive) }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull(LxScriptRecord::isActive)
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val base = flow.value.filterNot { it.id == record.id }.map { if (activate) it.copy(isActive = false) else it }
            flow.value = base + record.copy(isActive = activate)
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }
        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class InMemoryOfflineStore : OfflineDownloadStore {
        private val flow = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { domainId == null || it.domainId == domainId } }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String): OfflineDownloadItem? = flow.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            flow.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { flow.value = flow.value + (item.id to item) }
        override suspend fun deleteById(id: String) { flow.value = flow.value - id }
    }

    private class NoOpOfflineFilePort : MusicOfflineFilePort {
        override fun ensureTracksDir() = Unit
        override fun listPartFileNames(): List<String> = emptyList()
        override fun partLength(fileName: String): Long = 0L
        override fun finalExists(fileName: String): Boolean = false
        override fun finalLength(fileName: String): Long = 0L
        override fun absoluteFinalPath(fileName: String): String = "/noop/$fileName"
        override fun truncatePart(fileName: String) = Unit
        override fun appendPart(fileName: String, bytes: ByteArray, length: Int) = Unit
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean = true
        override fun deletePart(fileName: String) = Unit
        override fun deleteFinal(fileName: String) = Unit
    }
}
