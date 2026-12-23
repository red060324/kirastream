package io.github.red060324.kirastream.data.storage

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicLong

/**
 * Deadlock-free runtime-adjustable LRU [CacheEvictor] for Media3 [SimpleCache].
 *
 * Lock-order invariant:
 * - [evictorLock] ONLY guards [leastRecentlyUsed] and [currentSize] for O(log N) operations.
 * - NEVER call any [Cache] method while holding [evictorLock], eliminating AB-BA deadlocks
 *   against [SimpleCache]'s internal `synchronized` monitor.
 * - Tracks an `attempted` set per eviction pass so active locked spans cannot cause infinite loops.
 */
@OptIn(UnstableApi::class)
class DynamicLruCacheEvictor(
    initialMaxBytes: Long,
) : CacheEvictor {
    private val maxBytes = AtomicLong(initialMaxBytes.coerceAtLeast(0L))
    private val evictorLock = Any()

    private val leastRecentlyUsed = TreeSet<CacheSpan> { lhs, rhs ->
        val tsCmp = lhs.lastTouchTimestamp.compareTo(rhs.lastTouchTimestamp)
        if (tsCmp != 0) tsCmp else lhs.compareTo(rhs)
    }

    private var currentSize: Long = 0L

    fun currentMaxBytes(): Long = maxBytes.get()

    fun currentSizeBytes(): Long = synchronized(evictorLock) { currentSize }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        val needed = if (length == C.LENGTH_UNSET.toLong() || length < 0L) 0L else length
        evictCache(cache, needed)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(evictorLock) {
            if (leastRecentlyUsed.add(span)) {
                currentSize += span.length.coerceAtLeast(0L)
            }
        }
        evictCache(cache, 0L)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(evictorLock) {
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length.coerceAtLeast(0L)).coerceAtLeast(0L)
            }
        }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(evictorLock) {
            if (leastRecentlyUsed.remove(oldSpan)) {
                currentSize = (currentSize - oldSpan.length.coerceAtLeast(0L)).coerceAtLeast(0L)
            }
            if (leastRecentlyUsed.add(newSpan)) {
                currentSize += newSpan.length.coerceAtLeast(0L)
            }
        }
        evictCache(cache, 0L)
    }

    fun updateMaxBytes(cache: Cache, newMaxBytes: Long) {
        maxBytes.set(newMaxBytes.coerceAtLeast(0L))
        evictCache(cache, 0L)
    }

    fun clearAll(cache: Cache) {
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        for (key in keys) {
            runCatching { cache.removeResource(key) }
        }
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        val attempted = HashSet<CacheSpan>()
        while (true) {
            val candidate: CacheSpan? = synchronized(evictorLock) {
                val limit = maxBytes.get()
                if (currentSize + requiredSpace <= limit || leastRecentlyUsed.isEmpty()) {
                    null
                } else {
                    leastRecentlyUsed.firstOrNull { it !in attempted }
                }
            }
            if (candidate == null) {
                break
            }
            attempted.add(candidate)
            runCatching { cache.removeSpan(candidate) }
        }
    }
}
