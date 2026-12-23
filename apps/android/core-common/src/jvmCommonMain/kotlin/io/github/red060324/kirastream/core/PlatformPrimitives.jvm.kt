package io.github.red060324.kirastream.core

import java.security.SecureRandom
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val secureRandom = SecureRandom()

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun monotonicTimeMillis(): Long = System.nanoTime() / 1_000_000L

actual fun formatClockTime(epochMillis: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    return formatter.format(Date(epochMillis))
}

actual fun normalizeNfkc(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC)

actual fun randomUuid(): String = UUID.randomUUID().toString()

actual fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

actual class PlatformLock {
    private val monitor = Any()
    actual fun <T> withLock(block: () -> T): T = synchronized(monitor, block)
}
