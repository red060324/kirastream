package io.github.red060324.kirastream.desktop.shared

import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.desktop.shared.offline.AnimeOfflineEnqueueResult
import io.github.red060324.kirastream.desktop.shared.offline.DesktopAnimeOfflineManager
import io.github.red060324.kirastream.desktop.shared.offline.LocalOfflineAnimeFileResult
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicPlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopSnifferResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopTransientCacheCleanupResult
import io.github.red060324.kirastream.desktop.shared.port.DesktopWebViewSnifferPort
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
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
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopAnimeOfflineAndMusicGuardTest {

    private fun allowPortValidator(port: Int): UpstreamAddressValidator = object : UpstreamAddressValidator {
        override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getLoopbackAddress())
        override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) = Unit
        override fun validateUrl(url: HttpUrl, proxyPort: Int) {
            if (url.port != port) throw IllegalArgumentException("Disallowed port ${url.port}")
        }
    }

    @Test
    fun `V-7a DesktopAnimeOfflineManager 206 resume 200 rewrite premature EOF domain reconciliation HLS and useWebview rejection and corruption detection`() =
        runBlocking {
            val tmp = Files.createTempDirectory("kira-anime-offline-")
            val dirs = object : DesktopAppDirsPort {
                override val appDataRoot: Path = tmp.resolve("data")
                override val cacheRoot: Path = tmp.resolve("cache")
            }
            val paths = DesktopStoragePaths(dirs).apply {
                ensureDomainDirectories(AnimeDomainId)
                ensureDomainDirectories(MusicDomainId)
            }
            val payload206 = ByteArray(16_384) { i -> ((i * 29 + 3) and 0xFF).toByte() }
            val payload200 = ByteArray(10_240) { i -> ((i * 11 + 5) and 0xFF).toByte() }

            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/ep206.mp4") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range == "bytes=4096-") {
                    ex.responseHeaders.add("Content-Range", "bytes 4096-${payload206.lastIndex}/${payload206.size}")
                    ex.sendResponseHeaders(206, (payload206.size - 4096).toLong())
                    ex.responseBody.use { it.write(payload206, 4096, payload206.size - 4096) }
                } else {
                    ex.sendResponseHeaders(200, payload206.size.toLong())
                    ex.responseBody.use { it.write(payload206) }
                }
            }
            server.createContext("/ep200.mp4") { ex ->
                ex.sendResponseHeaders(200, payload200.size.toLong())
                ex.responseBody.use { it.write(payload200) }
            }
            server.createContext("/ep_eof.mp4") { ex ->
                // Declare 16384 bytes but close stream after 2048 bytes (premature EOF)
                ex.sendResponseHeaders(200, 16_384L)
                ex.responseBody.use { it.write(ByteArray(2048) { 0x11 }) }
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"
            val db = DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val manager = DesktopAnimeOfflineManager(
                paths = paths,
                store = db.offlineDownloadStore,
                scope = scope,
                addressValidator = allowPortValidator(server.address.port),
            )
            try {
                // 1. Pre-seed transient DOWNLOADING rows in BOTH domains + orphan .part -> reconcile touches ONLY anime!
                Files.createDirectories(manager.episodesDir)
                val orphanPart = manager.episodesDir.resolve("orphan.mp4.part")
                Files.write(orphanPart, ByteArray(128))
                db.offlineDownloadStore.upsert(
                    OfflineDownloadItem(
                        id = "anime:stale:1",
                        domainId = AnimeDomainId,
                        groupId = "stale",
                        groupTitle = "Stale",
                        itemKey = "1",
                        title = "EP1",
                        state = DownloadState.DOWNLOADING,
                    ),
                )
                db.offlineDownloadStore.upsert(
                    OfflineDownloadItem(
                        id = "music:active:1",
                        domainId = MusicDomainId,
                        groupId = "wy",
                        groupTitle = "WY",
                        itemKey = "1",
                        title = "Song1",
                        state = DownloadState.DOWNLOADING,
                    ),
                )
                manager.reconcileOnStartup()
                assertEquals(DownloadState.PAUSED, db.offlineDownloadStore.findById("anime:stale:1")?.state)
                assertEquals(DownloadState.DOWNLOADING, db.offlineDownloadStore.findById("music:active:1")?.state)
                assertFalse("Orphan anime .part must be swept", Files.exists(orphanPart))

                // 2. Explicit non-destructive rejection of .m3u8 and useWebview=true community pages
                val hlsRes = manager.enqueueDirectEpisode(
                    bgmId = 101L,
                    groupTitle = "Frieren",
                    episodeId = "hls1",
                    episodeIndex = 1,
                    episodeTitle = "EP1",
                    streamUrl = "$base/master.m3u8",
                    isHls = true,
                )
                assertTrue(hlsRes is AnimeOfflineEnqueueResult.RejectedUnsupported)

                val wvRes = manager.enqueueDirectEpisode(
                    bgmId = 101L,
                    groupTitle = "Frieren",
                    episodeId = "wv1",
                    episodeIndex = 2,
                    episodeTitle = "EP2",
                    streamUrl = "$base/watch/ep2",
                    requiresWebviewSniffing = true,
                )
                assertTrue(wvRes is AnimeOfflineEnqueueResult.RejectedUnsupported)

                // 3. HTTP 206 resume from pre-seeded 4096-byte .part
                val part206 = manager.episodesDir.resolve("ep_101_r206.mp4.part")
                Files.write(part206, payload206.copyOfRange(0, 4096))
                val r206 = manager.enqueueDirectEpisode(
                    bgmId = 101L,
                    groupTitle = "Frieren",
                    episodeId = "r206",
                    episodeIndex = 3,
                    episodeTitle = "EP3",
                    streamUrl = "$base/ep206.mp4",
                )
                assertTrue(r206 is AnimeOfflineEnqueueResult.Enqueued)
                val id206 = (r206 as AnimeOfflineEnqueueResult.Enqueued).itemId

                // 4. Upstream 200 truncate-rewrite over stale .part
                val part200 = manager.episodesDir.resolve("ep_101_r200.mp4.part")
                Files.write(part200, ByteArray(1024) { 0x55 })
                val r200 = manager.enqueueDirectEpisode(
                    bgmId = 101L,
                    groupTitle = "Frieren",
                    episodeId = "r200",
                    episodeIndex = 4,
                    episodeTitle = "EP4",
                    streamUrl = "$base/ep200.mp4",
                )
                val id200 = (r200 as AnimeOfflineEnqueueResult.Enqueued).itemId

                // 5. Premature EOF -> MUST fail, never COMPLETED!
                val rEof = manager.enqueueDirectEpisode(
                    bgmId = 101L,
                    groupTitle = "Frieren",
                    episodeId = "reof",
                    episodeIndex = 5,
                    episodeTitle = "EP5",
                    streamUrl = "$base/ep_eof.mp4",
                )
                val idEof = (rEof as AnimeOfflineEnqueueResult.Enqueued).itemId

                repeat(80) {
                    val s206 = db.offlineDownloadStore.findById(id206)?.state
                    val s200 = db.offlineDownloadStore.findById(id200)?.state
                    val sEof = db.offlineDownloadStore.findById(idEof)?.state
                    if (s206 == DownloadState.COMPLETED && s200 == DownloadState.COMPLETED && sEof == DownloadState.FAILED) {
                        return@repeat
                    }
                    delay(50L)
                }
                assertEquals(DownloadState.COMPLETED, db.offlineDownloadStore.findById(id206)?.state)
                assertEquals(DownloadState.COMPLETED, db.offlineDownloadStore.findById(id200)?.state)
                assertEquals(DownloadState.FAILED, db.offlineDownloadStore.findById(idEof)?.state)

                val ready206 = manager.resolveCompletedLocalFile(id206) as LocalOfflineAnimeFileResult.Ready
                assertEquals(sha256(payload206), sha256(Files.readAllBytes(ready206.filePath)))
                val ready200 = manager.resolveCompletedLocalFile(id200) as LocalOfflineAnimeFileResult.Ready
                assertEquals(sha256(payload200), sha256(Files.readAllBytes(ready200.filePath)))

                // 6. Externally delete completed offline file -> returns dedicated MissingOrCorrupted recovery result
                Files.delete(ready206.filePath)
                val corrupted = manager.resolveCompletedLocalFile(id206)
                assertTrue("Expected MissingOrCorrupted, got $corrupted", corrupted is LocalOfflineAnimeFileResult.MissingOrCorrupted)
            } finally {
                manager.close()
                scope.cancel()
                db.close()
                server.stop(0)
                tmp.toFile().deleteRecursively()
            }
        }

    @Test
    fun `V-2a and V-7a music corrupted offline recovery offline quality switch protection clearSession and sniffer cache sweep`() =
        runBlocking {
            val tmp = Files.createTempDirectory("kira-music-guard-")
            val dirs = object : DesktopAppDirsPort {
                override val appDataRoot: Path = tmp.resolve("data")
                override val cacheRoot: Path = tmp.resolve("cache")
            }
            val paths = DesktopStoragePaths(dirs).apply {
                ensureDomainDirectories(AnimeDomainId)
                ensureDomainDirectories(MusicDomainId)
            }
            val db = DesktopLocalDatabase(paths.databaseFile, paths.sqliteNativeDir)
            val streamCache = DomainStreamCache(paths)
            val proxy = DesktopLocalMediaProxy(streamCache, listOf(paths.offlineRoot, paths.cacheRoot))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val onlineCalls = AtomicInteger(0)
            val failSwitch = AtomicBoolean(true)

            val provider = object : AudioSourceProvider {
                override val providerId = SourceProviderId.LX_SCRIPT
                override val displayName = "Stub"
                override suspend fun supportedPlatforms() = setOf("wy")
                override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K, AudioQuality.FLAC)
                override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                    onlineCalls.incrementAndGet()
                    if (preferredQuality == AudioQuality.FLAC && failSwitch.get()) {
                        throw IllegalStateException("HTTP 403 Forbidden")
                    }
                    return ResolvedAudioStream("https://93.184.216.34/${track.key.trackId}.mp3", preferredQuality)
                }
            }
            val audio = object : DesktopAudioPlayerPort {
                override val state = MutableStateFlow(DesktopPlayerSnapshot())
                override fun load(url: String, autoPlay: Boolean) {
                    state.value = state.value.copy(state = if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED)
                }
                override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
                override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
                override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
                override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
                override fun stop() { state.value = DesktopPlayerSnapshot() }
                override fun release() = stop()
            }
            val ctrl = DesktopMusicPlaybackController(
                audioPlayer = audio,
                proxy = proxy,
                sourceProvider = provider,
                offlineStore = db.offlineDownloadStore,
                offlineMusicDir = paths.offlineDir(MusicDomainId),
                focusCoordinator = InMemoryMediaFocusCoordinator(),
                mediaSession = null,
                scope = scope,
            )

            try {
                // 1. Deleted offline music file MUST show dedicated recovery prompt and NEVER fall back online
                val missingTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "del1"), "Deleted Song", "A")
                db.offlineDownloadStore.upsert(
                    OfflineDownloadItem(
                        id = "music:del1",
                        domainId = MusicDomainId,
                        groupId = "wy",
                        groupTitle = "网易云",
                        itemKey = missingTrack.key.serialized,
                        title = missingTrack.title,
                        state = DownloadState.COMPLETED,
                        localRef = Json.encodeToString(MusicOfflinePayload(missingTrack, AudioQuality.Q320K, "tracks/nonexistent.mp3")),
                    ),
                )
                ctrl.playFromQueue(listOf(missingTrack), 0)
                delay(120L)
                assertEquals("Must NOT fall back online when offline file is missing", 0, onlineCalls.get())
                assertEquals("music:del1", ctrl.uiState.value.offlineCorruptedItemId)

                // 2. Valid offline music: switchQuality shows read-only hint and keeps playing
                val okTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ok1"), "Local Song", "B")
                val okFile = paths.offlineDir(MusicDomainId).resolve("tracks/ok1.mp3")
                Files.createDirectories(okFile.parent)
                Files.write(okFile, ByteArray(1024) { 0x22 })
                db.offlineDownloadStore.upsert(
                    OfflineDownloadItem(
                        id = "music:ok1",
                        domainId = MusicDomainId,
                        groupId = "wy",
                        groupTitle = "网易云",
                        itemKey = okTrack.key.serialized,
                        title = okTrack.title,
                        state = DownloadState.COMPLETED,
                        localRef = Json.encodeToString(MusicOfflinePayload(okTrack, AudioQuality.Q320K, "tracks/ok1.mp3")),
                    ),
                )
                ctrl.playFromQueue(listOf(okTrack), 0)
                delay(120L)
                assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
                ctrl.switchQuality(AudioQuality.FLAC)
                assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
                assertTrue(ctrl.uiState.value.statusNotice?.contains("离线") == true)

                // 3. Online music: failed quality switch keeps current audio playing uninterrupted + clearSession clears queue
                val onlineTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "on1"), "Online Song", "C")
                ctrl.playFromQueue(listOf(onlineTrack), 0)
                delay(120L)
                assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
                ctrl.switchQuality(AudioQuality.FLAC)
                delay(120L)
                assertEquals("Online quality switch failure must keep playback alive", DesktopPlaybackState.PLAYING, audio.state.value.state)
                assertTrue(ctrl.uiState.value.statusNotice?.contains("保持原音频") == true)

                ctrl.pause()
                ctrl.clearSession()
                assertNull(ctrl.uiState.value.currentTrack)
                assertEquals(DesktopPlaybackState.IDLE, audio.state.value.state)

                // 4. DesktopCookieStore same-origin isolation
                val cookies = DesktopCookieStore(paths.appDataRoot.resolve("cookies.json"))
                cookies.saveSetCookies("https://a.example.test/watch", listOf("sid=123; Path=/; HttpOnly"))
                assertEquals("sid=123", cookies.loadCookieHeader("https://a.example.test/seg.ts"))
                assertNull(cookies.loadCookieHeader("https://b.example.test/seg.ts"))

                // 5. META_COVER_CACHE cleanup invokes sniffer idle-cache hook and reports PartialFailure if locked
                val stubSniffer = object : DesktopWebViewSnifferPort {
                    override suspend fun sniff(pageUrl: String, headers: Map<String, String>, timeoutMs: Long, adBlockerEnabled: Boolean, useLegacyParser: Boolean): DesktopSnifferResult =
                        DesktopSnifferResult.HelperFailure("unused")
                    override suspend fun clearIdleTransientCache(): DesktopTransientCacheCleanupResult =
                        DesktopTransientCacheCleanupResult(freedBytes = 2048L, remainingBytes = 512L, skippedFiles = 1)
                    override fun close() = Unit
                }
                val storageMgr = DesktopDomainStorageManager(
                    paths = paths,
                    prefs = DesktopKeyValueStore(paths.settingsFile),
                    streamCache = streamCache,
                    bindings = mapOf(
                        AnimeDomainId to DesktopDomainStorageBinding(
                            registration = AnimeStorageRegistration,
                            webViewSniffer = stubSniffer,
                        ),
                    ),
                )
                val clearRes = storageMgr.clearTemporaryCache(AnimeDomainId, StorageTier.META_COVER_CACHE)
                assertTrue("Locked sniffer cache dir should return PartialFailure without crashing", clearRes is ClearCacheResult.PartialFailure)
                assertTrue((clearRes as ClearCacheResult.PartialFailure).freedBytes >= 2048L)
            } finally {
                scope.cancel()
                proxy.close()
                db.close()
                tmp.toFile().deleteRecursively()
            }
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
