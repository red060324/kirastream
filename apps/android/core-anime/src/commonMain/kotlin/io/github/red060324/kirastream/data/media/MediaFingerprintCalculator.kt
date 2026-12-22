package io.github.red060324.kirastream.data.media

import okio.Buffer
import okio.FileSystem
import okio.HashingSource
import okio.Path
import okio.Source
import okio.use

/**
 * Computes a lowercase 32-hex MD5 fingerprint over at most the first 16 MiB
 * of a video stream using a fixed 64 KiB buffer (constant memory even for 4GB+ MKV files).
 */
object MediaFingerprintCalculator {
    const val MAX_HASH_BYTES: Long = 16L * 1024L * 1024L
    private const val BUFFER_SIZE: Long = 64L * 1024L

    /**
     * Reads at most [maxBytes] from [source] without closing the caller-owned stream.
     */
    fun computeMd5First16M(source: Source, maxBytes: Long = MAX_HASH_BYTES): String {
        val hashing = HashingSource.md5(source)
        val scratch = Buffer()
        var remaining = maxBytes
        while (remaining > 0L) {
            val toRead = minOf(BUFFER_SIZE, remaining)
            val n = hashing.read(scratch, toRead)
            if (n <= 0L) break
            scratch.clear()
            remaining -= n
        }
        return hashing.hash.hex()
    }

    /**
     * Opens [path] via [fileSystem], hashes up to [maxBytes], and deterministically closes the file source.
     */
    fun computeMd5First16M(
        path: Path,
        fileSystem: FileSystem = FileSystem.SYSTEM,
        maxBytes: Long = MAX_HASH_BYTES,
    ): String = fileSystem.source(path).use { src ->
        computeMd5First16M(src, maxBytes)
    }
}
