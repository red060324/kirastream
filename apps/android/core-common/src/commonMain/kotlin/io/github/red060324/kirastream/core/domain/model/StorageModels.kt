package io.github.red060324.kirastream.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class StorageTier {
    USER_LIBRARY,
    OFFLINE_MEDIA,
    STREAM_CACHE,
    META_COVER_CACHE,
}

@Serializable
data class StorageDomainRegistration(
    val domainId: DomainId,
    val displayName: String,
    val defaultStreamLimitBytes: Long = StreamCacheQuotaPresets.DEFAULT_BYTES,
    val defaultCoverLimitBytes: Long = DEFAULT_COVER_LIMIT_BYTES,
) {
    init {
        require(displayName.isNotBlank()) { "displayName must not be blank" }
        require(defaultStreamLimitBytes > 0L) { "defaultStreamLimitBytes must be positive" }
        require(defaultCoverLimitBytes > 0L) { "defaultCoverLimitBytes must be positive" }
    }

    companion object {
        const val DEFAULT_COVER_LIMIT_BYTES: Long = 100L * 1024L * 1024L
    }
}

@Serializable
data class DomainStorageUsage(
    val domainId: DomainId,
    val offlineBytes: Long = 0L,
    val streamCacheBytes: Long = 0L,
    val metaCoverBytes: Long = 0L,
    val offlineItemCount: Int = 0,
) {
    val temporaryCacheBytes: Long
        get() = streamCacheBytes + metaCoverBytes

    val totalBytes: Long
        get() = offlineBytes + streamCacheBytes + metaCoverBytes
}

class ProtectedStorageTierException(
    val tier: StorageTier,
) : IllegalArgumentException("Storage tier $tier is protected and cannot be cleared as temporary cache")

object StreamCacheQuotaPresets {
    const val MB_128: Long = 128L * 1024L * 1024L
    const val MB_256: Long = 256L * 1024L * 1024L
    const val MB_512: Long = 512L * 1024L * 1024L
    const val GB_1: Long = 1024L * 1024L * 1024L

    const val DEFAULT_BYTES: Long = MB_256
    val ALL_BYTES: List<Long> = listOf(MB_128, MB_256, MB_512, GB_1)

    fun preferenceKey(domainId: DomainId): String = "stream_cache_quota_${domainId.value}"

    fun clampToValidBytes(bytes: Long): Long = if (bytes in MB_128..GB_1) bytes else DEFAULT_BYTES
}
