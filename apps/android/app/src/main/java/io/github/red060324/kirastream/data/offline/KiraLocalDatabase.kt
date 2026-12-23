package io.github.red060324.kirastream.data.offline

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.music.MusicLxScriptDao
import io.github.red060324.kirastream.data.music.MusicLxScriptEntity
import io.github.red060324.kirastream.data.music.MusicPlaylistDao
import io.github.red060324.kirastream.data.music.MusicPlaylistEntity
import io.github.red060324.kirastream.data.music.MusicPlaylistTrackEntity
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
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
    entities = [
        OfflineDownloadEntity::class,
        MusicPlaylistEntity::class,
        MusicPlaylistTrackEntity::class,
        MusicLxScriptEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class KiraLocalDatabase : RoomDatabase() {
    abstract fun offlineDownloadDao(): OfflineDownloadDao
    abstract fun musicPlaylistDao(): MusicPlaylistDao
    abstract fun musicLxScriptDao(): MusicLxScriptDao

    companion object {
        const val DB_NAME = "kira_local.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `music_playlists` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `sourceCode` TEXT,
                        `externalPlaylistId` TEXT,
                        `externalUrl` TEXT,
                        `lastSyncedAtEpochMs` INTEGER,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `music_playlist_tracks` (
                        `playlistId` TEXT NOT NULL,
                        `trackKey` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `sourceCode` TEXT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `extraJson` TEXT NOT NULL,
                        `addedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`playlistId`, `trackKey`),
                        FOREIGN KEY(`playlistId`) REFERENCES `music_playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_music_playlist_tracks_playlistId_position`
                    ON `music_playlist_tracks` (`playlistId`, `position`)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `music_lx_scripts` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `version` TEXT NOT NULL,
                        `author` TEXT NOT NULL,
                        `homepage` TEXT NOT NULL,
                        `rawScript` TEXT NOT NULL,
                        `supportedSourcesJson` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                seedSystemFavorites(db)
            }
        }

        private fun seedSystemFavorites(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()
            db.execSQL(
                """
                INSERT OR IGNORE INTO `music_playlists`
                (`id`, `name`, `kind`, `coverUrl`, `sourceCode`, `externalPlaylistId`, `externalUrl`, `lastSyncedAtEpochMs`, `createdAtEpochMs`, `updatedAtEpochMs`)
                VALUES (?, ?, ?, '', NULL, NULL, NULL, NULL, ?, ?)
                """.trimIndent(),
                arrayOf<Any>(
                    PlaylistPolicy.SYSTEM_FAVORITES_ID,
                    PlaylistPolicy.SYSTEM_FAVORITES_NAME,
                    PlaylistKind.FAVORITES.name,
                    now,
                    now,
                ),
            )
        }

        /**
         * Shared production Room builder used by [io.github.red060324.kirastream.KiraStreamApp]
         * and exercised directly by migration tests (strictly non-destructive).
         */
        fun build(
            context: Context,
            dbName: String = DB_NAME,
        ): KiraLocalDatabase = Room.databaseBuilder(
            context.applicationContext,
            KiraLocalDatabase::class.java,
            dbName,
        )
            .addMigrations(MIGRATION_1_2)
            .addCallback(
                object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        seedSystemFavorites(db)
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.execSQL("PRAGMA foreign_keys=ON")
                        seedSystemFavorites(db)
                    }
                },
            )
            .build()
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
