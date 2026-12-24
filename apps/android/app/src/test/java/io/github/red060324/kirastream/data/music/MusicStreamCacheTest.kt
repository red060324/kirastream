package io.github.red060324.kirastream.data.music

import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicStreamCacheTest {
    private val uri = "https://media.invalid/song"
    private lateinit var lastCall: okhttp3.Call
    private val calls = mutableListOf<Request>()
    private val bytes = ByteArray(600000) { (it % 251).toByte() }
    private var control = "public, immutable, max-age=3600"
    private var tag = "\"original\""
    private var age = "0"
    private var redirect = false
    private val replacement = ByteArray(bytes.size) { 91 }
    private var ignoreRange = false
    private var misalign = false
    private lateinit var disk: SimpleCache
    private lateinit var cache: MusicStreamCache
    private lateinit var db: StandaloneDatabaseProvider

    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = StandaloneDatabaseProvider(app)
        disk = SimpleCache(kotlin.io.path.createTempDirectory().toFile(), NoOpCacheEvictor(), db)
        cache = MusicStreamCache(disk, OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            calls.add(req)
            lastCall = chain.call()
            val response = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("audio")
                .header("Cache-Control", control).header("Age", age)
            if (tag.isNotEmpty()) response.header("ETag", tag)
            if (redirect && req.url.host == "media.invalid") {
                return@addInterceptor response.code(302).header("Location", "https://other.invalid/song")
                    .body(ByteArray(0).toResponseBody()).build()
            }
            val range = req.header("Range")?.takeUnless { ignoreRange }
            val start = range?.substringAfter("=")?.substringBefore("-")?.toInt() ?: 0
            val end = minOf(bytes.lastIndex, range?.substringAfter("-")?.toIntOrNull() ?: bytes.lastIndex)
            if (range != null) {
                val first = if (misalign) start + 1 else start
                response.header("Content-Range", "bytes $first-$end/${bytes.size}")
            }
            response.code(if (range == null) 200 else 206)
                .body((if (req.url.host == "other.invalid") replacement else bytes)
                    .copyOfRange(start, end + 1).toResponseBody()).build()
        }.build())
    }

    @After fun cleanup() {
        disk.release()
        db.close()
    }

    private fun read(
        factory: DataSource.Factory = cache.factory("A", uri, emptyMap()),
        start: Long = 0,
        size: Long = -1,
    ): ByteArray {
        val source = factory.createDataSource()
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri("music://test").setPosition(start).setLength(size).build())
            val buffer = ByteArray(4096)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == -1) break
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            source.close()
        }
    }

    @Test fun linkDeadlineOverridesLongerHttpFreshness() {
        assertArrayEquals(bytes, read())
        cache.confirmAudio("A")
        assertNotNull(cache.lookup("A"))
        cache.factory("A", uri, emptyMap(), expires = System.currentTimeMillis() - 1)
        assertNull(cache.lookup("A"))
    }

    @Test fun completeReplayRequiresConfirmationAndNeverUsesNetwork() {
        assertArrayEquals(bytes, read())
        assertNull(cache.lookup("A"))
        cache.confirmAudio("A")
        assertNotNull(cache.lookup("A"))
        assertNull(cache.lookup("other"))
        assertArrayEquals(bytes, read(cache.factory("A", "", emptyMap())))
        assertEquals(1, calls.size)
        assertFalse(disk.keys.single().contains("media.invalid"))
        cache.invalidate("A")
        assertNull(cache.lookup("A"))
    }

    @Test fun confirmedPrefixResolvesOnlyOnFirstHole() {
        read(size = 16384)
        cache.confirmAudio("A")
        assertTrue(cache.hasPrefix("A"))
        var count = 0
        val factory = cache.factory("A", "", emptyMap()) {
            count++
            ResolvedAudioStream(uri, AudioQuality.Q320K)
        }
        assertArrayEquals(bytes.copyOfRange(0, 8192), read(factory, size = 8192))
        assertEquals(0, count)
        assertArrayEquals(bytes, read(factory))
        assertEquals(1, count)
        assertEquals("bytes=16384-599999", calls.last().header("Range"))
    }

    @Test fun boundedPreloadAndHoleRepairReadOnlyMissingBytes() = runBlocking {
        cache.preload("A", uri, emptyMap())
        assertEquals(524288L, disk.cacheSpace)
        assertEquals("bytes=0-524287", calls.single().header("Range"))
        read(start = 550000)
        assertArrayEquals(bytes, read())
        assertEquals("bytes=524288-549999", calls.last().header("Range"))
        assertEquals(tag, calls.last().header("If-Range"))
        assertEquals(3, calls.size)
    }

    @Test fun incompleteCacheCannotMixVersionsOrAppendIgnoredOrShiftedRanges() {
        for (mode in listOf("redirect", "tag", "misaligned", "ignored")) {
            redirect = false
            tag = "\"original\""
            misalign = false
            ignoreRange = false
            cache.invalidate("A")
            read(size = 16384)
            when (mode) {
                "redirect" -> redirect = true
                "tag" -> tag = "\"new\""
                "misaligned" -> misalign = true
                "ignored" -> ignoreRange = true
            }
            assertThrows(MusicStreamVersionException::class.java) { read() }
            assertEquals("bytes=16384-599999", calls.last().header("Range"))
            misalign = false
            assertArrayEquals(if (redirect) replacement else bytes, read())
        }
    }

    @Test fun expiredPrivateWeakOrNoStoreNeverWriteAndRedirectStripsCredentials() {
        for (invalid in listOf("private", "no-store", "public, max-age=10", "public, immutable")) {
            control = invalid
            read()
            if (control == "no-store") assertFalse(cache.allowsLinkReuse("A"))
        }
        control = "public, immutable, max-age=3600"
        age = "3600"
        read()
        age = "0"
        tag = "W/\"original\""
        read()
        tag = "\"original\""
        redirect = true
        read(cache.factory("A", uri, mapOf("Cookie" to "secret", "X-Token" to "token")))
        assertNull(calls.last().header("Cookie"))
        assertNull(calls.last().header("X-Token"))
        assertEquals(0L, disk.cacheSpace)
    }

    @Test fun weakOrMissingTagCannotJoinConsecutiveRequestsOnOneFactory() {
        for (initial in listOf("W/\"a\"", "")) {
            tag = initial
            val factory = cache.factory("A", uri, emptyMap())
            assertArrayEquals(bytes.copyOf(16384), read(factory, size = 16384))
            if (initial.isNotEmpty()) tag = "W/\"b\""
            assertThrows(MusicStreamVersionException::class.java) { read(factory, start = 16384) }
            assertEquals(0L, disk.cacheSpace)
        }
    }

    @Test fun independentSeekDoesNotJoinThePreviousUnvalidatedRange() {
        tag = "W/\"a\""
        val factory = cache.factory("A", uri, emptyMap())
        read(factory, size = 16384)
        assertArrayEquals(bytes.copyOfRange(50000, 55000), read(factory, 50000, 5000))
        assertThrows(MusicStreamVersionException::class.java) { read(factory, start = 55000) }
    }

    @Test fun earlyCloseCancelsAndRejectsContinuationAtActualByteOffset() {
        tag = ""
        val factory = cache.factory("A", uri, emptyMap())
        val source = factory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri("music://test").build())
            assertEquals(256, source.read(ByteArray(256), 0, 256))
        } finally {
            source.close()
        }
        assertTrue(lastCall.isCanceled())
        assertThrows(MusicStreamVersionException::class.java) { read(factory, start = 256) }
        assertEquals(1, calls.size)
    }

    @Test fun evictedAfterLookupDoesNotFetchOrLoop() {
        read()
        cache.confirmAudio("A")
        val key = requireNotNull(cache.lookup("A"))
        val factory = cache.factory("A", "", emptyMap())
        disk.removeResource(key)
        assertThrows(MusicStreamVersionException::class.java) { read(factory) }
        assertNull(cache.lookup("A"))
        assertEquals(1, calls.size)
        assertArrayEquals(bytes, read())
        assertEquals(2, calls.size)
    }

    @Test fun cancellingPreloadCancelsBlockingCall() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            repeat(200) {
                if (chain.call().isCanceled()) {
                    cancelled.countDown()
                    throw java.io.IOException("cancelled")
                }
                Thread.sleep(10)
            }
            throw java.io.IOException("timeout")
        }.build()
        val job = launch(Dispatchers.IO) { MusicStreamCache(disk, client).preload("A", uri, emptyMap()) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(0L, cancelled.count)
        assertEquals(0L, disk.cacheSpace)
    }
}
