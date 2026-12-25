package io.github.red060324.kirastream.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSString
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.precomposedStringWithCompatibilityMapping
import platform.posix.CLOCK_REALTIME
import platform.posix.arc4random_buf
import platform.posix.clock_gettime
import platform.posix.timespec

@OptIn(ExperimentalForeignApi::class)
actual fun currentTimeMillis(): Long = memScoped {
    val ts = alloc<timespec>()
    clock_gettime(CLOCK_REALTIME.toUInt(), ts.ptr)
    ts.tv_sec * 1_000L + ts.tv_nsec / 1_000_000L
}

actual fun monotonicTimeMillis(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

actual fun formatClockTime(epochMillis: Long): String {
    val formatter = NSDateFormatter().apply {
        dateFormat = "HH:mm:ss"
        locale = NSLocale("en_US_POSIX")
    }
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
}

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun normalizeNfkc(text: String): String =
    (text as NSString).precomposedStringWithCompatibilityMapping

actual fun randomUuid(): String = NSUUID().UUIDString

@OptIn(ExperimentalForeignApi::class)
actual fun randomBytes(size: Int): ByteArray {
    if (size <= 0) return ByteArray(0)
    val bytes = ByteArray(size)
    bytes.usePinned { pinned ->
        arc4random_buf(pinned.addressOf(0), size.toULong())
    }
    return bytes
}

actual class PlatformLock {
    private val lock = NSRecursiveLock()
    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }
}
