package io.github.red060324.kirastream.ui.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class ParallelRangeDataSourceTest {

    @Test fun repeatedSeeksCancelStalePrefetch() {
        val stale = java.util.concurrent.CountDownLatch(1)
        val cancelled = java.util.concurrent.CountDownLatch(1)
        val starts = java.util.concurrent.ConcurrentLinkedQueue<Long>()
        val client = buildClient { chain ->
            val start = chain.request().header("Range")!!.substringAfter("=").substringBefore("-").toLong()
            starts.add(start)
            if (start == 4L) {
                stale.countDown()
                repeat(200) {
                    if (chain.call().isCanceled()) {
                        cancelled.countDown()
                        throw IOException("cancelled")
                    }
                    Thread.sleep(10)
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("partial").header("Content-Range", "bytes $start-${start+3}/200000000")
                .body(ByteArray(4) { start.toByte() }.toResponseBody()).build()
        }
        val ds = ParallelRangeDataSource(client, "test", chunkSizeBytes = 4, windowChunks = 2, onBytesDownloaded = {})
        try {
            ds.openUrl("https://test.invalid/video")
            assertTrue(stale.await(3, java.util.concurrent.TimeUnit.SECONDS))
            for (pos in listOf(105000000L, 8L, 105000004L)) {
                ds.openUrl("https://test.invalid/video", pos, 4)
                val b = ByteArray(4)
                assertEquals(4, ds.read(b,0,4))
                assertEquals(pos.toByte(), b[0])
            }
            assertTrue(cancelled.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf(0L,4L,105000000L,8L,105000004L), starts.toList())
        } finally { ds.close() }
    }

    @Test fun rejectsWrongOffsetAndIgnoredRange() {
        for (status in listOf(200, 206, 416)) {
            val ds = ParallelRangeDataSource(buildClient { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("reply").header("Content-Range", "bytes 0-3/8")
                    .body(ByteArray(4).toResponseBody()).build()
            }, "test", onBytesDownloaded = {})
            try {
                ds.openUrl("https://test.invalid/x", 4)
                org.junit.Assert.fail("accepted $status")
            } catch (_: IOException) { } finally { ds.close() }
        }
    }

    @Test fun openDoesNotConsumeTheFirstChunk() {
        var consumed = false
        val ds = ParallelRangeDataSource(buildClient { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range", "bytes 4-7/8")
                .body(byteArrayOf(1,2,3,4).toResponseBody()).build()
        }, "test", onBytesDownloaded = { consumed = true })
        ds.openUrl("https://test.invalid/x", 4)
        assertTrue(!consumed)
        assertEquals(1, ds.read(ByteArray(1),0,1))
        assertTrue(consumed)
        ds.close()
    }

    private fun buildClient(interceptor: Interceptor): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(interceptor).build()

    @Test
    fun readsParallelChunksAndSkipsIntermediateBytesOnSeek() {
        val totalBytes = ByteArray(10_000) { (it % 251).toByte() }
        val requestedRanges = mutableListOf<String>()

        val client = buildClient { chain ->
            val req = chain.request()
            val rangeHeader = req.header("Range").orEmpty()
            synchronized(requestedRanges) { requestedRanges.add(rangeHeader) }
            val match = Regex("""bytes=(\d+)-(\d+)""").find(rangeHeader)!!
            val start = match.groupValues[1].toInt()
            val end = match.groupValues[2].toInt().coerceAtMost(totalBytes.size - 1)
            val slice = totalBytes.copyOfRange(start, end + 1)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_2)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${totalBytes.size}")
                .body(slice.toResponseBody("video/mp4".toMediaType()))
                .build()
        }

        val ds = ParallelRangeDataSource(
            httpClient = client,
            userAgent = "TestUA",
            chunkSizeBytes = 1024,
            windowChunks = 3,
            onBytesDownloaded = {},
        )

        // Seek directly to byte 5000 (must NOT request bytes 0..4999!)
        val openedLen = ds.openUrl("https://cdn.example/movie.mp4", startPos = 5000L)
        assertEquals(5000L, openedLen)

        val out = ByteArray(5000)
        var readTotal = 0
        while (readTotal < out.size) {
            val n = ds.read(out, readTotal, minOf(777, out.size - readTotal))
            if (n == C.RESULT_END_OF_INPUT) break
            readTotal += n
        }
        ds.close()

        assertEquals(5000, readTotal)
        assertArrayEquals(totalBytes.copyOfRange(5000, 10_000), out)
        assertTrue("First Range must start at 5000, got $requestedRanges", requestedRanges.first().startsWith("bytes=5000-"))
        assertTrue("Must not request bytes before 5000: $requestedRanges", requestedRanges.none { it.startsWith("bytes=0-") })
    }

    @Test
    fun fallsBackCleanlyWhenOriginReturns200WithoutRangeSupport() {
        val payload = "full-non-range-mp4-stream".toByteArray()
        val client = buildClient { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(payload.toResponseBody("video/mp4".toMediaType()))
                .build()
        }

        val ds = ParallelRangeDataSource(
            httpClient = client,
            userAgent = "TestUA",
            chunkSizeBytes = 1024,
            onBytesDownloaded = {},
        )
        ds.openUrl("https://cdn.example/no-range.mp4")
        val buf = ByteArray(64)
        val n = ds.read(buf, 0, buf.size)
        ds.close()

        assertEquals(payload.size, n)
        assertArrayEquals(payload, buf.copyOf(n))
    }
}
