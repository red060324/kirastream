package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.media.MediaFingerprintCalculator
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaFingerprintCalculatorTest {
    @Test
    fun computeMd5First16M_matchesStandardEmptyAndSmallStreams() {
        val emptyHash = MediaFingerprintCalculator.computeMd5First16M(Buffer())
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", emptyHash)

        val helloHash = MediaFingerprintCalculator.computeMd5First16M(
            Buffer().writeUtf8("kirastream"),
        )
        assertEquals(32, helloHash.length)
        assertEquals("387b1304edc60673b109f7426f5e1840", helloHash)
    }

    @Test
    fun computeMd5First16M_truncatesStrictlyAtLimit() {
        val prefix = ByteArray(1024) { 0x2A }
        val extended = prefix + ByteArray(512) { 0x7F }

        val hashA = MediaFingerprintCalculator.computeMd5First16M(Buffer().write(prefix), maxBytes = 1024L)
        val hashB = MediaFingerprintCalculator.computeMd5First16M(Buffer().write(extended), maxBytes = 1024L)
        assertEquals(hashA, hashB)
    }
}
