package io.github.red060324.kirastream.core

expect fun currentTimeMillis(): Long

expect fun monotonicTimeMillis(): Long

expect fun formatClockTime(epochMillis: Long = currentTimeMillis()): String

expect fun normalizeNfkc(text: String): String

expect fun randomUuid(): String

expect fun randomBytes(size: Int): ByteArray

expect class PlatformLock() {
    fun <T> withLock(block: () -> T): T
}
