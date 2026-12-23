package io.github.red060324.kirastream.data.offline

import androidx.room.Database
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(
    tableName = "offline_downloads",
    indices = [
        Index(value = ["domainId", "state"]),
        Index(value = ["domainId", "groupId"]),
    ],
)
data class OfflineDownloadEntity(
    @PrimaryKey val id: String,
    val domainId: String,
    val groupId: String,
    val groupTitle: String,
    val itemKey: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val state: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val localRef: String,
    val errorReason: String?,
    val updatedAtEpochMs: Long,
)

fun OfflineDownloadEntity.toDomain(): OfflineDownloadItem = OfflineDownloadItem(
    id = id,
    domainId = DomainId(domainId),
    groupId = groupId,
    groupTitle = groupTitle,
    itemKey = itemKey,
    title = title,
    subtitle = subtitle,
    coverUrl = coverUrl,
    state = runCatching { DownloadState.valueOf(state) }.getOrDefault(DownloadState.FAILED),
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    localRef = localRef,
    errorReason = errorReason,
    updatedAtEpochMs = updatedAtEpochMs,
)

fun OfflineDownloadItem.toEntity(): OfflineDownloadEntity = OfflineDownloadEntity(
    id = id,
    domainId = domainId.value,
    groupId = groupId,
    groupTitle = groupTitle,
    itemKey = itemKey,
    title = title,
    subtitle = subtitle,
    coverUrl = coverUrl,
    state = state.name,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    localRef = localRef,
    errorReason = errorReason,
    updatedAtEpochMs = updatedAtEpochMs,
)

@Dao
interface OfflineDownloadDao {
    @Query("SELECT * FROM offline_downloads ORDER BY updatedAtEpochMs DESC")
    fun observeAll(): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT * FROM offline_downloads WHERE domainId = :domainId ORDER BY updatedAtEpochMs DESC")
    fun observeByDomain(domainId: String): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT * FROM offline_downloads WHERE domainId = :domainId AND groupId = :groupId ORDER BY itemKey ASC")
    fun observeByGroup(domainId: String, groupId: String): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT * FROM offline_downloads WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): OfflineDownloadEntity?

    @Query("SELECT * FROM offline_downloads WHERE domainId = :domainId AND groupId = :groupId AND itemKey = :itemKey LIMIT 1")
    suspend fun findByItemKey(domainId: String, groupId: String, itemKey: String): OfflineDownloadEntity?

    @Upsert
    suspend fun upsert(entity: OfflineDownloadEntity)

    @Query("DELETE FROM offline_downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [OfflineDownloadEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class KiraLocalDatabase : RoomDatabase() {
    abstract fun offlineDownloadDao(): OfflineDownloadDao

    companion object {
        const val DB_NAME = "kira_local.db"
    }
}

class RoomOfflineDownloadStore(
    private val dao: OfflineDownloadDao,
) : OfflineDownloadStore {
    override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> {
        val source = if (domainId == null) dao.observeAll() else dao.observeByDomain(domainId.value)
        return source.map { list -> list.map { it.toDomain() } }
    }

    override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
        dao.observeByGroup(domainId.value, groupId).map { list -> list.map { it.toDomain() } }

    override suspend fun findById(id: String): OfflineDownloadItem? =
        dao.findById(id)?.toDomain()

    override suspend fun findByItemKey(
        domainId: DomainId,
        groupId: String,
        itemKey: String,
    ): OfflineDownloadItem? = dao.findByItemKey(domainId.value, groupId, itemKey)?.toDomain()

    override suspend fun upsert(item: OfflineDownloadItem) {
        dao.upsert(item.toEntity())
    }

    override suspend fun deleteById(id: String) {
        dao.deleteById(id)
    }
}
