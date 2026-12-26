package io.github.red060324.kirastream.data.music

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.platform.app.InstrumentationRegistry
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.SourceProviderId
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Deterministic Android 16 AVD verification (V-10.a / S-10):
 * proves real Media3 ExoPlayer + [KiraMusicService.buildMediaSource] + [MusicStreamCache]
 * decodes, plays, and seeks standard DASH fMP4 (`audio/mp4`, `mp4a.40.2`) across an HTTP 302
 * redirect (with Referer + User-Agent enforcement) as well as a local offline `.m4a` file.
 */
@OptIn(UnstableApi::class)
class M3BilibiliFmp4PlaybackTest {

    private class LoopbackFmp4Server(private val payload: ByteArray) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val port: Int = serverSocket.localPort
        val redirectCount = AtomicInteger(0)
        val edgeCount = AtomicInteger(0)
        val rejectedRefererCount = AtomicInteger(0)

        private val worker = thread(isDaemon = true, name = "m3-fmp4-loopback") {
            while (running.get()) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                thread(isDaemon = true) {
                    sock.use { client ->
                        try {
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine() ?: return@use
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            val headers = mutableMapOf<String, String>()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                val colon = line.indexOf(':')
                                if (colon > 0) {
                                    headers[line.substring(0, colon).trim().lowercase()] =
                                        line.substring(colon + 1).trim()
                                }
                            }
                            val out = client.getOutputStream()
                            when {
                                path.startsWith("/origin") -> {
                                    redirectCount.incrementAndGet()
                                    val resp = "HTTP/1.1 302 Found\r\n" +
                                        "Location: http://127.0.0.1:$port/edge/audio.m4s\r\n" +
                                        "Content-Length: 0\r\n" +
                                        "Connection: close\r\n\r\n"
                                    out.write(resp.toByteArray())
                                    out.flush()
                                }
                                path.startsWith("/edge") -> {
                                    edgeCount.incrementAndGet()
                                    if (headers["referer"] != "https://www.bilibili.com/" ||
                                        headers["user-agent"].isNullOrBlank()
                                    ) {
                                        rejectedRefererCount.incrementAndGet()
                                        val resp = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        out.write(resp.toByteArray())
                                        out.flush()
                                        return@use
                                    }
                                    val rangeHeader = headers["range"]
                                    val match = rangeHeader?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) }
                                    if (match != null) {
                                        val start = match.groupValues[1].toLong().toInt().coerceIn(0, payload.lastIndex)
                                        val end = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLong()?.toInt()
                                            ?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                                        val len = (end - start + 1).coerceAtLeast(0)
                                        val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                                            "Content-Type: video/mp4\r\n" +
                                            "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                            "Content-Length: $len\r\n" +
                                            "ETag: \"bili-fmp4-v1\"\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "Connection: close\r\n\r\n"
                                        out.write(hdr.toByteArray())
                                        out.write(payload, start, len)
                                        out.flush()
                                    } else {
                                        val hdr = "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: video/mp4\r\n" +
                                            "Content-Length: ${payload.size}\r\n" +
                                            "ETag: \"bili-fmp4-v1\"\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "Connection: close\r\n\r\n"
                                        out.write(hdr.toByteArray())
                                        out.write(payload)
                                        out.flush()
                                    }
                                }
                                else -> {
                                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.flush()
                                }
                            }
                        } catch (_: Throwable) {
                            // Ignore closed client sockets during player seek/teardown.
                        }
                    }
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            worker.join(1_000L)
        }
    }

    @Test
    fun v10a_exoPlayerPlaysAndSeeksDashFmp4Via302AndLocalM4aWithZeroPlaybackException() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val fmp4Bytes = testContext.assets.open("sample_bili_fmp4.m4s").use { it.readBytes() }
        val m4aBytes = testContext.assets.open("sample_bili_offline.m4a").use { it.readBytes() }
        assertTrue("fMP4 fixture must be non-empty", fmp4Bytes.size > 1024)
        assertTrue("m4a fixture must be non-empty", m4aBytes.size > 1024)

        val cacheDir = File(appContext.cacheDir, "m3-avd-fmp4-cache-${System.nanoTime()}").apply { mkdirs() }
        val offlineFile = File(appContext.cacheDir, "m3-avd-offline-${System.nanoTime()}.m4a").apply {
            writeBytes(m4aBytes)
        }
        val simpleCache = SimpleCache(cacheDir, NoOpCacheEvictor(), StandaloneDatabaseProvider(appContext))
        val streamCache = MusicStreamCache(simpleCache, OkHttpClient())
        val track = AudioTrack(
            key = AudioTrackKey(SourceProviderId.BILIBILI, "bili", "BV1avdfmp4"),
            title = "AVD fMP4 Sample",
            artist = "Bilibili",
            durationMs = 4_060L,
            extra = mapOf("bvid" to "BV1avdfmp4"),
        )

        val timings = FeatureTimings()
        fun observe(player: ExoPlayer, expectedId: String): CountDownLatch {
            val advancement = CountDownLatch(1)
            val sample = timings.begin(Feature.AUDIO)!!
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                    if (!eventTime.belongsToAudioItem(expectedId)) return
                    sample.finish(OperationResult.SUCCESS)
                    player.removeAnalyticsListener(this)
                    advancement.countDown()
                }
            })
            return advancement
        }

        val mainHandler = Handler(Looper.getMainLooper())
        val exceptions = CopyOnWriteArrayList<PlaybackException>()
        var playerRef: ExoPlayer? = null

        try {
            LoopbackFmp4Server(fmp4Bytes).use { server ->
                val readyLatch = CountDownLatch(1)
                val seekReadyLatch = CountDownLatch(1)
                val seeking = AtomicBoolean(false)
                lateinit var advanced: CountDownLatch

                mainHandler.post {
                    val player = ExoPlayer.Builder(appContext).build()
                    playerRef = player
                    advanced = observe(player, "avd-fmp4-1")
                    player.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_READY) {
                                if (seeking.get()) {
                                    seekReadyLatch.countDown()
                                } else {
                                    readyLatch.countDown()
                                }
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            exceptions += error
                            readyLatch.countDown()
                            seekReadyLatch.countDown()
                        }
                    })
                    val mediaSource = KiraMusicService.buildMediaSource(
                        context = appContext,
                        track = track,
                        uri = "http://127.0.0.1:${server.port}/origin/audio.m4s",
                        headers = mapOf(
                            "Referer" to "https://www.bilibili.com/",
                            "User-Agent" to "Mozilla/5.0",
                        ),
                        customCacheKey = "avd-fmp4-key",
                        isOfflineLocalFile = false,
                        streams = streamCache,
                        mediaId = "avd-fmp4-1",
                        expires = System.currentTimeMillis() + 600_000L,
                        onHole = null,
                    )
                    player.setMediaSource(mediaSource, 0L)
                    player.prepare()
                    player.playWhenReady = true
                }

                assertTrue("fMP4 timed out waiting for STATE_READY", readyLatch.await(15, TimeUnit.SECONDS))
                assertTrue("Unexpected PlaybackException on fMP4: $exceptions", exceptions.isEmpty())
                assertTrue("Matching audio period on fMP4", advanced.await(5, TimeUnit.SECONDS))

                var audioSelected = false
                var durationMs = 0L
                val checkLatch = CountDownLatch(1)
                mainHandler.post {
                    val p = playerRef!!
                    audioSelected = p.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                    durationMs = p.duration
                    checkLatch.countDown()
                }
                assertTrue(checkLatch.await(5, TimeUnit.SECONDS))
                assertTrue("Expected C.TRACK_TYPE_AUDIO to be selected", audioSelected)
                assertTrue("Expected duration > 0ms, got $durationMs", durationMs > 0L)

                // Let playback advance so currentPosition > 0
                Thread.sleep(600L)
                var posBeforeSeek = 0L
                val posLatch = CountDownLatch(1)
                mainHandler.post {
                    posBeforeSeek = playerRef!!.currentPosition
                    seeking.set(true)
                    playerRef!!.seekTo(2_000L)
                    posLatch.countDown()
                }
                assertTrue(posLatch.await(5, TimeUnit.SECONDS))
                assertTrue("Expected currentPosition > 0 after playback, got $posBeforeSeek", posBeforeSeek > 0L)

                assertTrue("fMP4 timed out waiting for STATE_READY after seek", seekReadyLatch.await(15, TimeUnit.SECONDS))
                assertTrue("Unexpected PlaybackException after seek: $exceptions", exceptions.isEmpty())

                var posAfterSeek = 0L
                val afterSeekLatch = CountDownLatch(1)
                mainHandler.post {
                    posAfterSeek = playerRef!!.currentPosition
                    afterSeekLatch.countDown()
                }
                assertTrue(afterSeekLatch.await(5, TimeUnit.SECONDS))
                assertTrue("Expected seek position near 2000ms, got $posAfterSeek", posAfterSeek in 1_500L..3_800L)
                assertTrue("Expected >=1 HTTP 302 redirect", server.redirectCount.get() >= 1)
                assertTrue("Expected >=1 edge hit", server.edgeCount.get() >= 1)
                assertEquals("Expected 0 Referer rejections", 0, server.rejectedRefererCount.get())
            }

            // Part 2: Local offline .m4a via KiraMusicService.buildMediaSource(..., isOfflineLocalFile = true)
            val offlineReadyLatch = CountDownLatch(1)
            lateinit var localAdvanced: CountDownLatch
            mainHandler.post {
                val p = playerRef!!
                p.stop()
                p.clearMediaItems()
                localAdvanced = observe(p, "avd-offline-m4a")
                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            offlineReadyLatch.countDown()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        exceptions += error
                        offlineReadyLatch.countDown()
                    }
                })
                val offlineSource = KiraMusicService.buildMediaSource(
                    context = appContext,
                    track = track,
                    uri = offlineFile.absolutePath,
                    headers = emptyMap(),
                    customCacheKey = null,
                    isOfflineLocalFile = true,
                    streams = null,
                    mediaId = "avd-offline-m4a",
                    expires = null,
                    onHole = null,
                )
                p.setMediaSource(offlineSource, 0L)
                p.prepare()
                p.playWhenReady = true
            }
            assertTrue("Local .m4a timed out waiting for STATE_READY", offlineReadyLatch.await(15, TimeUnit.SECONDS))
            assertTrue("Unexpected PlaybackException on local .m4a: $exceptions", exceptions.isEmpty())

            assertTrue("Matching audio period offline", localAdvanced.await(5, TimeUnit.SECONDS))
            assertEquals(2, timings.snapshot().size)
            android.util.Log.i("KiraStreamTest", "Local audio callbacks, newest first: ${timings.snapshot()}")
            var offlineAudioSelected = false
            var offlineDuration = 0L
            val offlineCheck = CountDownLatch(1)
            mainHandler.post {
                val p = playerRef!!
                offlineAudioSelected = p.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                offlineDuration = p.duration
                p.release()
                playerRef = null
                offlineCheck.countDown()
            }
            assertTrue(offlineCheck.await(5, TimeUnit.SECONDS))
            assertTrue("Expected offline .m4a audio track selected", offlineAudioSelected)
            assertTrue("Expected offline .m4a duration > 0, got $offlineDuration", offlineDuration > 0L)
        } finally {
            val cleanupLatch = CountDownLatch(1)
            mainHandler.post {
                runCatching { playerRef?.release() }
                playerRef = null
                cleanupLatch.countDown()
            }
            cleanupLatch.await(5, TimeUnit.SECONDS)
            runCatching { simpleCache.release() }
            cacheDir.deleteRecursively()
            offlineFile.delete()
        }
    }
}
