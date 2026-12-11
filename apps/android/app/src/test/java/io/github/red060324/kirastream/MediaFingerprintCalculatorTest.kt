package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.media.MediaFingerprintCalculator
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class MediaFingerprintCalculatorTest {
    @Test
    fun computeMd5First16M_matchesStandardEmptyAndSmallStreams() {
        val emptyHash = MediaFingerprintCalculator.computeMd5First16M(ByteArrayInputStream(ByteArray(0)))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", emptyHash)

        val helloHash = MediaFingerprintCalculator.computeMd5First16M(
            ByteArrayInputStream("kirastream".toByteArray()),
        )
        assertEquals(32, helloHash.length)
    }

    @Test
    fun computeMd5First16M_truncatesStrictlyAtLimit() {
        val prefix = ByteArray(1024) { 0x2A }
        val extended = prefix + ByteArray(512) { 0x7F }

        val hashA = MediaFingerprintCalculator.computeMd5First16M(ByteArrayInputStream(prefix), maxBytes = 1024L)
        val hashB = MediaFingerprintCalculator.computeMd5First16M(ByteArrayInputStream(extended), maxBytes = 1024L)
        assertEquals(hashA, hashB)
    }
}
