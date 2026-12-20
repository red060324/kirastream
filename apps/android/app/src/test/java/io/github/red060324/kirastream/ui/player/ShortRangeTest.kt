package io.github.red060324.kirastream.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Pipe
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class ShortRangeTest {
    private val url = "https://test.invalid/sample"
    private val sample = ByteArray(95_737) { ((it * 37 + it / 257) % 251).toByte() }

    private fun source(chunkSize: Int = 2 * 1024 * 1024, respond: (Response.Builder, Int, Int) -> Response)
        : ParallelRangeDataSource {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val (from, to) = req.header("Range")!!.substringAfter('=').split('-').map { it.toInt() }
            respond(Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("partial"), from, to)
        }).build()
        return ParallelRangeDataSource(client, "test", chunkSizeBytes = chunkSize, onBytesDownloaded = {})
    }

    private fun ParallelRangeDataSource.readAll(initial: ByteArray = byteArrayOf()): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        output.write(initial)
        val work = ByteArray(1801)
        while (true) {
            val n = read(work, 3, 1798)
            if (n == -1) break
            assertTrue(n > 0)
            output.write(work, 3, n)
        }
        return output.toByteArray()
    }

    @Test fun streamsFirstBatchBeforeSecondArrivesAndFollowsActualEnds() {
        for (status in listOf(200, 206)) {
            val starts = ConcurrentLinkedQueue<Int>()
            val pipe = Pipe(sample.size.toLong())
            val pool = Executors.newSingleThreadExecutor()
            val ds = source { reply, from, to ->
                starts.add(from)
                val end = minOf(to, sample.lastIndex, if (status == 200) sample.lastIndex else from + 16_383)
                if (status == 206) reply.header("Content-Range", "bytes $from-$end/${sample.size}")
                val body = if (from == 0) pipe.source.buffer().asResponseBody(contentLength = end + 1L)
                    else sample.copyOfRange(from, end + 1).toResponseBody()
                reply.code(status).body(body).build()
            }
            try {
                val first = ByteArray(8192)
                pipe.sink.write(Buffer().write(sample, 0, first.size), first.size.toLong())
                val n = pool.submit<Int> {
                    assertEquals(sample.size.toLong(), ds.openUrl(url))
                    ds.read(first, 0, first.size)
                }.get(3, TimeUnit.SECONDS)
                assertEquals(first.size, n)
                assertArrayEquals(sample.copyOf(first.size), first)
                val remaining = (if (status == 200) sample.size else 16_384) - first.size
                pipe.sink.write(Buffer().write(sample, first.size, remaining), remaining.toLong())
                pipe.sink.close()
                assertArrayEquals(sample, ds.readAll(first))
                val expected = if (status == 200) listOf(0) else listOf(0, 16384, 32768, 49152, 65536, 81920)
                assertEquals(expected, starts.toList())
            } finally {
                pipe.cancel()
                ds.close()
                pool.shutdownNow()
            }
        }
    }

    @Test fun prefetchFillsShortPartsWithinEachBoundedChunk() {
        val ranges = ConcurrentLinkedQueue<IntRange>()
        val ds = source(4096) { reply, from, to ->
            val end = minOf(to, from + 1499)
            ranges.add(from..to)
            reply.header("Content-Range", "bytes $from-$end/${sample.size}")
                .body(sample.copyOfRange(from, end + 1).toResponseBody()).build()
        }
        try {
            assertEquals(9000L, ds.openUrl(url, 70001, 9000))
            assertArrayEquals(sample.copyOfRange(70001, 79001), ds.readAll())
            assertEquals(listOf(70001..74096, 71501..74096, 73001..74096,
                74097..78192, 75597..78192, 77097..78192, 78193..79000), ranges.sortedBy { it.first })
        } finally { ds.close() }
    }

    @Test fun rejectsAndClosesFaultyContinuationOrPrefetch() {
        for (size in listOf(32_768, 16_384)) {
            for (fault in listOf("offset", "pastEnd", "total", "tag", "short", "empty", "stalled", "length", "overlong", "416", "200")) {
                val closed = AtomicInteger()
                val starts = ConcurrentLinkedQueue<Int>()
                val ds = source(size) { reply, from, _ ->
                    starts.add(from)
                    val defect = if (from == 0) "" else fault
                    val start = if (defect == "offset") from - 1 else from
                    val end = when (defect) {
                        "pastEnd" -> 32768
                        "empty" -> from - 1
                        else -> from + 16383
                    }
                    val total = if (defect == "total") 32769 else 32768
                    val count = when (defect) {
                        "short" -> 8192
                        "overlong" -> 16385
                        else -> 16384
                    }
                    val body = object : ForwardingSource(Buffer().write(sample, from, count)) {
                        private var stalled = false
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            if (defect != "stalled") return super.read(sink, byteCount)
                            assertFalse("repeated a zero-byte read", stalled)
                            stalled = true
                            return 0
                        }
                        override fun close() {
                            closed.incrementAndGet()
                            super.close()
                        }
                    }.buffer().asResponseBody(contentLength = if (defect == "overlong") -1 else 16384)
                    if (defect == "length") reply.header("Content-Length", "8192")
                    reply.code(defect.toIntOrNull() ?: 206)
                        .header("Content-Range", "bytes $start-$end/$total")
                        .header("ETag", if (defect == "tag") "\"b\"" else "\"a\"")
                        .body(body).build()
                }
                val key = "$size/$fault"
                try {
                    val out = ByteArray(32768)
                    var received = 0
                    assertThrows(key, IOException::class.java) {
                        ds.openUrl(url)
                        while (received < out.size) {
                            val n = ds.read(out, received, out.size - received)
                            if (n < 0) break
                            received += n
                        }
                    }
                    val maxReceived = when {
                        size == 16384 -> 16384
                        fault == "short" -> 24576
                        fault == "overlong" -> 32767
                        else -> 16384
                    }
                    assertTrue(key, received <= maxReceived)
                    assertArrayEquals(key, sample.copyOf(received), out.copyOf(received))
                    assertEquals(key, listOf(0, 16384), starts.toList())
                    assertEquals(key, 2, closed.get())
                } finally { ds.close() }
            }
        }
    }

    @Test fun lateForegroundReadCannotCompleteAfterReopen() {
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val ds = source { reply, from, _ ->
            val end = from + 3
            val data = Buffer().write(sample, from, 4)
            val body = if (from == 4) object : ForwardingSource(data) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    waiting.countDown()
                    assertTrue(release.await(3, TimeUnit.SECONDS))
                    return super.read(sink, byteCount)
                }
                override fun close() { closed.countDown() }
            }.buffer().asResponseBody(contentLength = 4) else data.asResponseBody(contentLength = 4)
            reply.header("Content-Range", "bytes $from-$end/${sample.size}").body(body).build()
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            ds.openUrl(url, 4, 4)
            val stale = pool.submit { assertThrows(IOException::class.java) { ds.readAll() } }
            assertTrue(waiting.await(3, TimeUnit.SECONDS))
            ds.openUrl(url, 70001, 4)
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertArrayEquals(sample.copyOfRange(70001, 70005), ds.readAll())
            release.countDown()
            stale.get(3, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            ds.close()
            pool.shutdownNow()
        }
    }
}
