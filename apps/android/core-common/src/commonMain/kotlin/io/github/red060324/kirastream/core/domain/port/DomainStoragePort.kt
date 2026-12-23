package io.github.red060324.kirastream.core.domain.port

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.ProtectedStorageTierException
import io.github.red060324.kirastream.core.domain.model.StorageTier

sealed interface ClearCacheResult {
    data class Cleared(val freedBytes: Long) : ClearCacheResult
    data class PartialFailure(
        val freedBytes: Long,
        val remainingBytes: Long,
        val reason: String,
    ) : ClearCacheResult
}

interface DomainStoragePort {
    suspend fun inspectUsage(domainId: DomainId): DomainStorageUsage

    /**
     * Clears only temporary caches ([StorageTier.STREAM_CACHE] or [StorageTier.META_COVER_CACHE]).
     * Must reject [StorageTier.USER_LIBRARY] and [StorageTier.OFFLINE_MEDIA] with [ProtectedStorageTierException].
     */
    suspend fun clearTemporaryCache(domainId: DomainId, tier: StorageTier): ClearCacheResult

    suspend fun getStreamQuotaBytes(domainId: DomainId): Long

    suspend fun updateStreamQuotaBytes(domainId: DomainId, maxBytes: Long)
}

fun requireTemporaryStorageTier(tier: StorageTier) {
    if (tier == StorageTier.USER_LIBRARY || tier == StorageTier.OFFLINE_MEDIA) {
        throw ProtectedStorageTierException(tier)
    }
}
