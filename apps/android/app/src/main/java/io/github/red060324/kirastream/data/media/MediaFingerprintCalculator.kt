package io.github.red060324.kirastream.data.media

import java.io.InputStream
import java.security.MessageDigest

/**
 * Computes a lowercase 32-hex MD5 fingerprint over at most the first 16 MiB
 * of a video stream using a fixed 64 KiB buffer (constant memory even for 4GB+ MKV files).
 */
object MediaFingerprintCalculator {
    const val MAX_HASH_BYTES: Long = 16L * 1024L * 1024L
    private const val BUFFER_SIZE = 64 * 1024

    fun computeMd5First16M(input: InputStream, maxBytes: Long = MAX_HASH_BYTES): String {
        val digest = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = maxBytes

        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val n = input.read(buffer, 0, toRead)
            if (n <= 0) break
            digest.update(buffer, 0, n)
            remaining -= n
        }

        return digest.digest().joinToString(separator = "") { b -> "%02x".format(b) }
    }
}
