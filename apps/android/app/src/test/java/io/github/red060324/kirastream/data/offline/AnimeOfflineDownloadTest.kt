package io.github.red060324.kirastream.data.offline

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.SniffedMediaStream
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.player.OfflinePlaybackPolicy
import io.github.red060324.kirastream.ui.player.PlaybackExecutionRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = KiraStreamApp::class)
class AnimeOfflineDownloadTest {

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    private fun sampleRule() = KazumiRule(
        name = "OfflineTestRule",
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

    private class LoopbackHttpServer(
        private val routes: Map<String, Pair<String, ByteArray>>,
    ) : AutoCloseable {
        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort
        val capturedHeaders = CopyOnWriteArrayList<Map<String, String>>()
        @Volatile private var running = true
        private val thread = Thread {
            while (running) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                try {
                    val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                    val requestLine = reader.readLine() ?: continue
                    val path = requestLine.split(" ").getOrNull(1) ?: "/"
                    val headers = linkedMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                        }
                    }
                    capturedHeaders.add(headers)
                    val (contentType, body) = routes[path] ?: ("text/plain" to "not found".encodeToByteArray())
                    val status = if (routes.containsKey(path)) "200 OK" else "404 Not Found"
                    val out = client.getOutputStream()
                    val headerStr = "HTTP/1.1 $status\r\n" +
                        "Content-Type: $contentType\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(headerStr.encodeToByteArray())
                    out.write(body)
                    out.flush()
                } finally {
                    runCatching { client.close() }
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
            runCatching { thread.join(500) }
        }
    }

    /**
     * V-13.a & V-13.b:
     * - Real Room inMemoryDatabase + KiraAnimeDownloaderFactory + DefaultDataSource + offline SimpleCache + loopback HTTP server
     * - Verifies custom Referer/User-Agent/Cookie headers on MP4 download
     * - Verifies persisted file:/// rewritten m3u8 survives deleting cacheDir/kira_sniffed_playlists/
     * - Verifies idempotent duplicate enqueue
     * - Verifies real pure-offline read-only CacheDataSource (upstream==null, sink==null) reads back actual MP4 & HLS bytes
     * - Verifies OfflinePlaybackPolicy routes BOTH (rule!=null) & (rule==null) to PureOffline and writes accurate Episode 5 history
     */
    @Test
    fun realRoom_customHeaders_persistedFileManifest_andPureOfflineReadWriteLoop() = runBlocking {
        val root = Files.createTempDirectory("kira_v13_").toFile()
        val offlineCacheDir = File(root, "files/offline/anime").apply { mkdirs() }
        val manifestsDir = File(offlineCacheDir, "manifests").apply { mkdirs() }
        val sniffCacheDir = File(root, "cache/kira_sniffed_playlists").apply { mkdirs() }

        val mp4Payload = ByteArray(4096) { ((it * 31) % 251).toByte() }
        val tsPayload = ByteArray(2048) { ((it * 17 + 5) % 241).toByte() }

        val server = LoopbackHttpServer(
            routes = mapOf(
                "/video/ep5.mp4" to ("video/mp4" to mp4Payload),
                "/hls/seg0.ts" to ("video/mp2t" to tsPayload),
            ),
        )
        val dbProvider = StandaloneDatabaseProvider(app())
        val offlineCache = SimpleCache(offlineCacheDir, NoOpCacheEvictor(), dbProvider)
        val roomDb = Room.inMemoryDatabaseBuilder(app(), KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())

        try {
            val downloaderFactory = KiraAnimeDownloaderFactory(
                context = app(),
                offlineCache = offlineCache,
                okHttpClient = OkHttpClient(),
            )

            // 1) MP4 download with custom Referer / User-Agent / Cookie headers
            val mp4Id = AnimeOfflineManager.buildDownloadId(400602L, "5")
            val mp4Url = "http://127.0.0.1:${server.port}/video/ep5.mp4"
            val mp4PayloadModel = AnimeOfflinePayload(
                bgmId = 400602L,
                episodeId = "5",
                episodeIndex = 4,
                episodeTitle = "第 5 话 旅途",
                ruleName = "OfflineTestRule",
                requestUri = mp4Url,
                customCacheKey = mp4Id,
                isHls = false,
                mimeType = MimeTypes.VIDEO_MP4,
                headers = mapOf(
                    "Referer" to "https://player.example.com/ep5",
                    "User-Agent" to "KiraCustomTestUA/1.0",
                    "Cookie" to "session=abc123",
                ),
            )
            val mp4Req = DownloadRequest.Builder(mp4Id, Uri.parse(mp4Url))
                .setCustomCacheKey(mp4Id)
                .setMimeType(MimeTypes.VIDEO_MP4)
                .setData(KtorApiJson.encodeToString(mp4PayloadModel).encodeToByteArray())
                .build()
            downloaderFactory.createDownloader(mp4Req).download(null)

            assertTrue("Loopback server must have received MP4 request", server.capturedHeaders.isNotEmpty())
            val mp4Headers = server.capturedHeaders.first()
            assertEquals("https://player.example.com/ep5", mp4Headers["referer"])
            assertEquals("KiraCustomTestUA/1.0", mp4Headers["user-agent"])
            assertEquals("session=abc123", mp4Headers["cookie"])

            // 2) Local file:/// rewritten m3u8 copied to filesDir/offline/anime/manifests/
            val segUrl = "http://127.0.0.1:${server.port}/hls/seg0.ts"
            val tempManifest = File(sniffCacheDir, "rewritten_ep6.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-TARGETDURATION:4
                    #EXT-X-MEDIA-SEQUENCE:0
                    #EXTINF:4.0,
                    $segUrl
                    #EXT-X-ENDLIST
                    """.trimIndent(),
                )
            }
            val rawFileUri = UrlUtils.pathToFileUri(tempManifest.toOkioPath())
            val hlsId = AnimeOfflineManager.buildDownloadId(400602L, "6")
            val (persistedUri, persistedPath) = AnimeOfflineManager.persistLocalManifestIfNeeded(
                rawUri = rawFileUri,
                downloadId = hlsId,
                manifestsDir = manifestsDir,
            )
            assertTrue(persistedUri.startsWith("file:///"))
            assertTrue(File(persistedPath).isFile)

            // Immediately delete cacheDir/kira_sniffed_playlists/ to prove offline download is independent!
            assertTrue(sniffCacheDir.deleteRecursively())
            assertFalse(tempManifest.exists())

            val hlsPayloadModel = AnimeOfflinePayload(
                bgmId = 400602L,
                episodeId = "6",
                episodeIndex = 5,
                episodeTitle = "第 6 话 村庄",
                ruleName = "OfflineTestRule",
                requestUri = persistedUri,
                customCacheKey = hlsId,
                isHls = true,
                mimeType = MimeTypes.APPLICATION_M3U8,
                manifestPath = persistedPath,
                headers = mapOf("Referer" to "https://hls.example.com/ep6"),
            )
            val hlsReq = DownloadRequest.Builder(hlsId, Uri.parse(persistedUri))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setData(KtorApiJson.encodeToString(hlsPayloadModel).encodeToByteArray())
                .build()
            downloaderFactory.createDownloader(hlsReq).download(null)

            // 3) Real Room store persistence + idempotent dedup
            val completedMp4Item = OfflineDownloadItem(
                id = mp4Id,
                domainId = AnimeDomainId,
                groupId = "400602",
                groupTitle = "葬送的芙莉莲",
                itemKey = "5",
                title = "第 5 话 旅途",
                state = DownloadState.COMPLETED,
                downloadedBytes = mp4Payload.size.toLong(),
                totalBytes = mp4Payload.size.toLong(),
                localRef = KtorApiJson.encodeToString(mp4PayloadModel),
            )
            store.upsert(completedMp4Item)

            val gateway = RecordingGateway()
            val mgrScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val manager = AnimeOfflineManager(
                store = store,
                manifestsDir = manifestsDir,
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { CandidateResult.PageFailure },
                gateway = gateway,
                scope = mgrScope,
            )
            val dupAdded = manager.enqueueEpisodes(
                listOf(
                    AnimeEpisodeDownloadRequest(
                        bgmId = 400602L,
                        animeTitle = "葬送的芙莉莲",
                        coverUrl = "",
                        episodeId = "5",
                        episodeIndex = 4,
                        episodeTitle = "第 5 话 旅途",
                        episodePageUrl = "https://anime.example.com/ep5",
                        rule = sampleRule(),
                        detailUrl = "https://anime.example.com/d/400602",
                    ),
                ),
            )
            assertEquals("Duplicate completed episode must be deduplicated", 0, dupAdded)
            assertEquals(1, store.observeAll(AnimeDomainId).first().size)
            mgrScope.cancel()

            // 4) V-13.b: Pure-offline read-only CacheDataSource (upstream==null, sink==null) reads back real bytes
            // Shut down loopback server first to prove 100% network-free offline read!
            server.close()

            val pureOfflineFactory = OfflinePlaybackPolicy.buildPureOfflineDataSourceFactory(offlineCache)
            val mp4Reader = pureOfflineFactory.createDataSource()
            val mp4Buf = ByteArray(mp4Payload.size)
            mp4Reader.open(DataSpec.Builder().setUri(mp4Url).setKey(mp4Id).build())
            var readTotal = 0
            while (readTotal < mp4Buf.size) {
                val n = mp4Reader.read(mp4Buf, readTotal, mp4Buf.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            mp4Reader.close()
            assertEquals(mp4Payload.size, readTotal)
            assertArrayEquals(mp4Payload, mp4Buf)

            val hlsSegReader = pureOfflineFactory.createDataSource()
            val tsBuf = ByteArray(tsPayload.size)
            hlsSegReader.open(DataSpec.Builder().setUri(segUrl).build())
            var tsReadTotal = 0
            while (tsReadTotal < tsBuf.size) {
                val n = hlsSegReader.read(tsBuf, tsReadTotal, tsBuf.size - tsReadTotal)
                if (n <= 0) break
                tsReadTotal += n
            }
            hlsSegReader.close()
            assertEquals(tsPayload.size, tsReadTotal)
            assertArrayEquals(tsPayload, tsBuf)

            // 5) V-13.b: OfflinePlaybackPolicy prioritizes PureOffline for BOTH (rule!=null) & (rule==null)
            // and writes accurate Episode 5 watch history
            val launchPayload = PlaybackLaunchPayload(
                bgmId = 400602L,
                episodeId = 5L,
                title = "葬送的芙莉莲",
                initialEpisodeIndex = 4,
            )
            val routeWithRule = OfflinePlaybackPolicy.resolveRoute(
                launchPayload = launchPayload,
                hasActiveRuleEpisode = true,
                completedOfflineItem = completedMp4Item,
            )
            val routeWithoutRule = OfflinePlaybackPolicy.resolveRoute(
                launchPayload = launchPayload,
                hasActiveRuleEpisode = false,
                completedOfflineItem = completedMp4Item,
            )
            assertTrue(routeWithRule is PlaybackExecutionRoute.PureOffline)
            assertTrue(routeWithoutRule is PlaybackExecutionRoute.PureOffline)

            val (histIndex, histTitle) = OfflinePlaybackPolicy.resolveWatchHistoryEpisode(
                activeOfflinePayload = (routeWithoutRule as PlaybackExecutionRoute.PureOffline).payload,
                launchPayload = launchPayload,
                selectedEpisodeIndex = 0,
                activeRoadEpisodeTitle = null,
            )
            assertEquals(4, histIndex)
            assertEquals("第 5 话 旅途", histTitle)
        } finally {
            server.close()
            offlineCache.release()
            roomDb.close()
            root.deleteRecursively()
        }
    }

    /**
     * V-14.a: Foreground preemption of background sniffing (RESOLVING -> QUEUED),
     * dataSync timeout & pause/resume, ForegroundServiceStartNotAllowedException & denied notification fallback,
     * and AndroidManifest.xml dataSync & permission verification.
     */
    @Test
    fun sniffPreemption_timeoutPauseResume_serviceSafeguards_andManifestPermissions() = runBlocking {
        val root = Files.createTempDirectory("kira_v14a_").toFile()
        val roomDb = Room.inMemoryDatabaseBuilder(app(), KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
        val coordinator = SniffPriorityCoordinator()
        val gateway = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val bgStarted = CompletableDeferred<Unit>()
        val bgHold = CompletableDeferred<CandidateResult>()
        val manager = AnimeOfflineManager(
            store = store,
            manifestsDir = File(root, "manifests"),
            sniffCoordinator = coordinator,
            sniffResolver = {
                bgStarted.complete(Unit)
                bgHold.await()
            },
            gateway = gateway,
            scope = scope,
        )
        try {
            val req = AnimeEpisodeDownloadRequest(
                bgmId = 100L,
                animeTitle = "测试番",
                coverUrl = "",
                episodeId = "1",
                episodeIndex = 0,
                episodeTitle = "第 1 话",
                episodePageUrl = "https://anime.example.com/ep1",
                rule = sampleRule(),
                detailUrl = "https://anime.example.com/d/100",
            )
            val id = AnimeOfflineManager.buildDownloadId(100L, "1")
            // Insert directly as QUEUED and run single resolve in background
            manager.enqueueEpisodes(listOf(req))
            bgStarted.await()

            // Wait briefly until state is RESOLVING
            var attempts = 0
            while (store.findById(id)?.state != DownloadState.RESOLVING && attempts++ < 50) {
                Thread.sleep(10L)
            }
            assertEquals(DownloadState.RESOLVING, store.findById(id)?.state)

            // Foreground playback preempts background sniffing immediately and holds lock while verifying RESOLVING -> QUEUED
            val fgResult = coordinator.runForeground {
                var waitAttempts = 0
                while (store.findById(id)?.state != DownloadState.QUEUED && waitAttempts++ < 80) {
                    Thread.sleep(10L)
                }
                assertEquals(DownloadState.QUEUED, store.findById(id)?.state)
                "foreground_ok"
            }
            assertEquals("foreground_ok", fgResult)

            // Trigger Android 15 dataSync timeout -> transitions to PAUSED & sets notice
            manager.onForegroundDataSyncTimeout()
            assertTrue(gateway.pauseAllCalled.get())
            assertNotNull(manager.serviceNotice.value)
            attempts = 0
            while (store.findById(id)?.state != DownloadState.PAUSED && attempts++ < 50) {
                Thread.sleep(10L)
            }
            assertEquals(DownloadState.PAUSED, store.findById(id)?.state)

            // Pause / Resume on a DOWNLOADING item
            val dlPayload = AnimeOfflinePayload(
                bgmId = 100L,
                episodeId = "2",
                episodeIndex = 1,
                episodeTitle = "第 2 话",
                requestUri = "https://cdn.example.com/ep2.mp4",
                customCacheKey = "anime:100:2",
                isHls = false,
            )
            store.upsert(
                OfflineDownloadItem(
                    id = "anime:100:2",
                    domainId = AnimeDomainId,
                    groupId = "100",
                    groupTitle = "测试番",
                    itemKey = "2",
                    title = "第 2 话",
                    state = DownloadState.DOWNLOADING,
                    localRef = KtorApiJson.encodeToString(dlPayload),
                ),
            )
            manager.pause("anime:100:2")
            assertEquals(DownloadState.PAUSED, store.findById("anime:100:2")?.state)
            assertTrue(gateway.paused.contains("anime:100:2"))

            manager.resume("anime:100:2")
            assertEquals(DownloadState.DOWNLOADING, store.findById("anime:100:2")?.state)
            assertTrue(gateway.resumed.contains("anime:100:2"))

            // KiraAnimeDownloadService.startSafely safeguards:
            // 1) Denied POST_NOTIFICATIONS on SDK 35 -> StartedWithoutNotificationPermission
            val deniedStatus = KiraAnimeDownloadService.startSafely(app(), starter = {})
            assertEquals(DownloadServiceStartStatus.StartedWithoutNotificationPermission, deniedStatus)

            // 2) Simulated ForegroundServiceStartNotAllowedException -> ForegroundRestricted
            val restrictedStatus = KiraAnimeDownloadService.startSafely(
                app(),
                starter = { throw RuntimeException("ForegroundServiceStartNotAllowedException") },
            )
            assertTrue(restrictedStatus is DownloadServiceStartStatus.ForegroundRestricted)

            // Verify merged AndroidManifest.xml declares permissions & foregroundServiceType="dataSync"
            val pm = app().packageManager
            val pkgInfo = pm.getPackageInfo(
                app().packageName,
                PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
            )
            val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
            assertTrue(perms.contains(android.Manifest.permission.FOREGROUND_SERVICE))
            assertTrue(perms.contains(android.Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC))
            assertTrue(perms.contains(android.Manifest.permission.POST_NOTIFICATIONS))

            val downloadSvc = pkgInfo.services?.firstOrNull {
                it.name == KiraAnimeDownloadService::class.java.name
            }
            assertNotNull("KiraAnimeDownloadService must be declared in AndroidManifest.xml", downloadSvc)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                assertTrue(
                    "KiraAnimeDownloadService must declare foregroundServiceType=dataSync",
                    (downloadSvc!!.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) != 0,
                )
            }
        } finally {
            scope.cancel()
            roomDb.close()
            root.deleteRecursively()
        }
    }

    /**
     * V-15.a & V-15.b:
     * - Batch 2 episodes: ep1 fails (sanitized reason) without blocking ep2; ep1 retry recovers
     * - Completed delete waits for onDownloadRemoved before wiping manifest & Room row
     * - In-progress delete cancels suspended sniff with barrier -> zero Room rows, zero DownloadManager submits, zero manifests
     * - Offline corrupted playback error constant verified
     */
    @Test
    fun batchPartialFailure_asyncCompletedDelete_andInProgressDeleteRaceBarrier() = runBlocking {
        val root = Files.createTempDirectory("kira_v15_").toFile()
        val manifestsDir = File(root, "manifests").apply { mkdirs() }
        val roomDb = Room.inMemoryDatabaseBuilder(app(), KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
        val gateway = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        var ep1ShouldFail = true
        val manager = AnimeOfflineManager(
            store = store,
            manifestsDir = manifestsDir,
            sniffCoordinator = SniffPriorityCoordinator(),
            sniffResolver = { req ->
                if (req.episodeId == "1" && ep1ShouldFail) {
                    throw IllegalStateException("Cloudflare 403 challenge at https://secret.example.com/token?x=1")
                } else {
                    CandidateResult.Found(
                        SniffedMediaStream(
                            streamUrl = "https://cdn.example.com/ep${req.episodeId}.mp4",
                            isHls = false,
                            referer = "https://anime.example.com",
                            userAgent = "TestUA",
                        ),
                    )
                }
            },
            gateway = gateway,
            scope = scope,
        )

        try {
            val req1 = AnimeEpisodeDownloadRequest(
                bgmId = 200L, animeTitle = "批量测试番", coverUrl = "",
                episodeId = "1", episodeIndex = 0, episodeTitle = "第 1 话",
                episodePageUrl = "https://anime.example.com/1", rule = sampleRule(), detailUrl = "https://anime.example.com/d",
            )
            val req2 = req1.copy(episodeId = "2", episodeIndex = 1, episodeTitle = "第 2 话", episodePageUrl = "https://anime.example.com/2")
            assertEquals(2, manager.enqueueEpisodes(listOf(req1, req2)))

            val id1 = AnimeOfflineManager.buildDownloadId(200L, "1")
            val id2 = AnimeOfflineManager.buildDownloadId(200L, "2")

            var tries = 0
            while ((store.findById(id1)?.state != DownloadState.FAILED || store.findById(id2)?.state != DownloadState.DOWNLOADING) && tries++ < 80) {
                Thread.sleep(15L)
            }
            val item1 = store.findById(id1)!!
            assertEquals(DownloadState.FAILED, item1.state)
            assertFalse("Error reason must sanitize raw URL", item1.errorReason.orEmpty().contains("secret.example.com"))
            assertEquals(DownloadState.DOWNLOADING, store.findById(id2)?.state)
            assertTrue(gateway.added.any { it.id == id2 })

            // Retry ep1 after re-enqueuing healthy resolver
            ep1ShouldFail = false
            assertEquals(1, manager.enqueueEpisodes(listOf(req1)))
            tries = 0
            while (store.findById(id1)?.state != DownloadState.DOWNLOADING && tries++ < 80) {
                Thread.sleep(15L)
            }
            assertEquals(DownloadState.DOWNLOADING, store.findById(id1)?.state)

            // Async completed delete waits for onDownloadRemoved
            val manifestFile = File(manifestsDir, "anime_200_2.m3u8").apply { writeText("#EXTM3U") }
            val completedPayload = AnimeOfflinePayload(
                bgmId = 200L, episodeId = "2", episodeIndex = 1, episodeTitle = "第 2 话",
                requestUri = "file:///${manifestFile.absolutePath}",
                customCacheKey = id2, isHls = true, manifestPath = manifestFile.absolutePath,
            )
            store.upsert(
                store.findById(id2)!!.copy(
                    state = DownloadState.COMPLETED,
                    localRef = KtorApiJson.encodeToString(completedPayload),
                ),
            )
            manager.remove(id2)
            assertTrue("Gateway removeDownload must be triggered", gateway.removed.contains(id2))
            assertNotNull("Room row must wait for onDownloadRemoved before deletion", store.findById(id2))
            assertTrue("Manifest must wait for onDownloadRemoved before deletion", manifestFile.exists())

            manager.onDownloadRemoved(id2)
            tries = 0
            while (store.findById(id2) != null && tries++ < 50) {
                Thread.sleep(15L)
            }
            assertNull(store.findById(id2))
            assertFalse("Manifest must be deleted after onDownloadRemoved", manifestFile.exists())

            // V-15.b: In-progress delete during suspended RESOLVING sniff -> zero zombie writes
            val sniffEntered = CompletableDeferred<Unit>()
            val releaseSniff = CompletableDeferred<CandidateResult>()
            val raceGateway = RecordingGateway()
            val raceManifests = File(root, "race_manifests").apply { mkdirs() }
            val raceManager = AnimeOfflineManager(
                store = store,
                manifestsDir = raceManifests,
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = {
                    sniffEntered.complete(Unit)
                    releaseSniff.await()
                },
                gateway = raceGateway,
                scope = scope,
            )
            val req3 = req1.copy(bgmId = 300L, episodeId = "9", episodeIndex = 8, episodeTitle = "第 9 话")
            val id3 = AnimeOfflineManager.buildDownloadId(300L, "9")
            raceManager.enqueueEpisodes(listOf(req3))
            sniffEntered.await()

            raceManager.remove(id3)
            releaseSniff.complete(
                CandidateResult.Found(
                    SniffedMediaStream(
                        streamUrl = "https://cdn.example.com/late.mp4",
                        isHls = false,
                        referer = "https://anime.example.com",
                        userAgent = "LateUA",
                    ),
                ),
            )
            Thread.sleep(80L)

            assertNull("Deleted resolving task must NOT be resurrected in Room", store.findById(id3))
            assertEquals("Deleted resolving task must NOT be submitted to Media3", 0, raceGateway.added.size)
            assertEquals("No manifest residue allowed", 0, raceManifests.listFiles().orEmpty().size)

            // Verify dedicated offline error recovery message
            assertTrue(OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE.contains("离线缓存文件不可用或已损坏"))
            assertTrue(OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE.contains("重新下载"))
        } finally {
            scope.cancel()
            roomDb.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun lazyDownloadGateway_doesNotInitDownloadManagerWhenOnlyObservingRoom() = runBlocking {
        val roomDb = Room.inMemoryDatabaseBuilder(app(), KiraLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomOfflineDownloadStore(roomDb.offlineDownloadDao())
        val initCalled = AtomicBoolean(false)
        val lazyGateway = RealMedia3DownloadGateway {
            initCalled.set(true)
            error("DownloadManager must not be initialized when DetailScreen only observes Room")
        }
        try {
            val manager = AnimeOfflineManager(
                store = store,
                manifestsDir = Files.createTempDirectory("kira_lazy_gw_").toFile(),
                sniffCoordinator = SniffPriorityCoordinator(),
                sniffResolver = { CandidateResult.PageFailure },
                gateway = lazyGateway,
            )
            val items = manager.observeAnimeDownloads(400602L).first()
            assertTrue(items.isEmpty())
            assertFalse("DownloadManager/SimpleCache must stay uninitialized during DetailScreen Room observe", initCalled.get())
        } finally {
            roomDb.close()
        }
    }
}
