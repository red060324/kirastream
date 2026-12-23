package io.github.red060324.kirastream.core.domain.port

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import kotlinx.coroutines.flow.Flow

interface OfflineDownloadStore {
    fun observeAll(domainId: DomainId? = null): Flow<List<OfflineDownloadItem>>
    fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>>
    suspend fun findById(id: String): OfflineDownloadItem?
    suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem?
    suspend fun upsert(item: OfflineDownloadItem)
    suspend fun deleteById(id: String)
}

/**
 * Optional platform offline download execution engine.
 * Domains or platforms without persistent background downloads inject `null` (Capability by Presence).
 */
interface OfflineDownloadEngine {
    val domainId: DomainId
    suspend fun enqueue(item: OfflineDownloadItem): Boolean
    suspend fun pause(id: String)
    suspend fun resume(id: String)
    suspend fun retry(id: String)
    suspend fun remove(id: String)
}
