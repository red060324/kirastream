package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.media.MediaFingerprintCalculator
import io.github.red060324.kirastream.data.media.computeMd5First16M
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class MediaFingerprintCalculatorJvmTest {
    @Test
    fun computeMd5First16M_inputStreamOverloadMatchesAndDoesNotCloseCallerStream() {
        var closed = false
        val stream = object : FilterInputStream(ByteArrayInputStream("kirastream".toByteArray())) {
            override fun close() {
                closed = true
                super.close()
            }
        }

        val hash = MediaFingerprintCalculator.computeMd5First16M(stream)
        assertEquals("387b1304edc60673b109f7426f5e1840", hash)
        assertFalse(closed, "InputStream overload must not close the caller's stream")
    }
}
