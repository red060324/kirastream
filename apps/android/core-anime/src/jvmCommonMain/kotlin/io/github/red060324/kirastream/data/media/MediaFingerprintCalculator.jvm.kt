package io.github.red060324.kirastream.data.media

import okio.source
import java.io.InputStream

/**
 * JVM/Android compatibility overload preserving the original contract that does NOT close [input].
 */
fun MediaFingerprintCalculator.computeMd5First16M(
    input: InputStream,
    maxBytes: Long = MediaFingerprintCalculator.MAX_HASH_BYTES,
): String = computeMd5First16M(input.source(), maxBytes)
