package io.github.red060324.kirastream.data.music

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistMutationResult
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName = "music_playlists")
data class MusicPlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val coverUrl: String,
    val sourceCode: String?,
    val externalPlaylistId: String?,
    val externalUrl: String?,
    val lastSyncedAtEpochMs: Long?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "music_playlist_tracks",
    primaryKeys = ["playlistId", "trackKey"],
    foreignKeys = [
        ForeignKey(
            entity = MusicPlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["playlistId", "position"]),
    ],
)
data class MusicPlaylistTrackEntity(
    val playlistId: String,
    val trackKey: String,
    val position: Int,
    val providerId: String,
    val sourceCode: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val durationMs: Long,
    val extraJson: String,
    val addedAtEpochMs: Long,
)

@Entity(tableName = "music_lx_scripts")
data class MusicLxScriptEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val version: String,
    val author: String,
    val homepage: String,
    val rawScript: String,
    val supportedSourcesJson: String,
    val isActive: Boolean,
    val updatedAtEpochMs: Long,
)

@Dao
interface MusicPlaylistDao {
    @Query("SELECT * FROM music_playlists ORDER BY CASE WHEN id = 'system:favorites' THEN 0 ELSE 1 END, updatedAtEpochMs DESC")
    fun observeAllPlaylists(): Flow<List<MusicPlaylistEntity>>

    @Query("SELECT * FROM music_playlists WHERE id = :playlistId LIMIT 1")
    fun observePlaylist(playlistId: String): Flow<MusicPlaylistEntity?>

    @Query("SELECT * FROM music_playlist_tracks ORDER BY playlistId ASC, position ASC")
    fun observeAllTracks(): Flow<List<MusicPlaylistTrackEntity>>

    @Query("SELECT * FROM music_playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    fun observeTracksForPlaylist(playlistId: String): Flow<List<MusicPlaylistTrackEntity>>

    @Query("SELECT trackKey FROM music_playlist_tracks WHERE playlistId = 'system:favorites'")
    fun observeFavoriteTrackKeys(): Flow<List<String>>

    @Query("SELECT * FROM music_playlists WHERE id = :playlistId LIMIT 1")
    suspend fun findPlaylistById(playlistId: String): MusicPlaylistEntity?

    @Query("SELECT * FROM music_playlists WHERE kind = 'IMPORTED_READONLY' AND sourceCode = :sourceCode AND externalPlaylistId = :externalId LIMIT 1")
    suspend fun findImportedPlaylist(sourceCode: String, externalId: String): MusicPlaylistEntity?

    @Query("SELECT * FROM music_playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun getTracksForPlaylist(playlistId: String): List<MusicPlaylistTrackEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM music_playlist_tracks WHERE playlistId = :playlistId")
    suspend fun getMaxPosition(playlistId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM music_playlist_tracks WHERE playlistId = :playlistId AND trackKey = :trackKey)")
    suspend fun containsTrack(playlistId: String, trackKey: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistIgnore(entity: MusicPlaylistEntity)

    @Upsert
    suspend fun upsertPlaylist(entity: MusicPlaylistEntity)

    @Query("UPDATE music_playlists SET name = :newName, updatedAtEpochMs = :updatedAt WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: String, newName: String, updatedAt: Long)

    @Query("UPDATE music_playlists SET updatedAtEpochMs = :updatedAt, coverUrl = CASE WHEN coverUrl = '' THEN :fallbackCover ELSE coverUrl END WHERE id = :playlistId")
    suspend fun touchPlaylist(playlistId: String, updatedAt: Long, fallbackCover: String)

    @Query("DELETE FROM music_playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Upsert
    suspend fun upsertTrack(entity: MusicPlaylistTrackEntity)

    @Upsert
    suspend fun upsertTracks(entities: List<MusicPlaylistTrackEntity>)

    @Query("DELETE FROM music_playlist_tracks WHERE playlistId = :playlistId AND trackKey = :trackKey")
    suspend fun deleteTrack(playlistId: String, trackKey: String)

    @Query("DELETE FROM music_playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteAllTracksForPlaylist(playlistId: String)

    @Transaction
    suspend fun replaceImportedPlaylistTracks(
        updatedPlaylist: MusicPlaylistEntity,
        newTracks: List<MusicPlaylistTrackEntity>,
    ) {
        upsertPlaylist(updatedPlaylist)
        deleteAllTracksForPlaylist(updatedPlaylist.id)
        if (newTracks.isNotEmpty()) {
            upsertTracks(newTracks)
        }
    }

    @Transaction
    suspend fun insertForkedPlaylist(
        forked: MusicPlaylistEntity,
        tracks: List<MusicPlaylistTrackEntity>,
    ) {
        upsertPlaylist(forked)
        if (tracks.isNotEmpty()) {
            upsertTracks(tracks)
        }
    }
}

@Dao
interface MusicLxScriptDao {
    @Query("SELECT * FROM music_lx_scripts ORDER BY isActive DESC, updatedAtEpochMs DESC")
    fun observeAll(): Flow<List<MusicLxScriptEntity>>

    @Query("SELECT * FROM music_lx_scripts WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<MusicLxScriptEntity?>

    @Query("SELECT * FROM music_lx_scripts ORDER BY isActive DESC, updatedAtEpochMs DESC")
    suspend fun getAll(): List<MusicLxScriptEntity>

    @Query("SELECT * FROM music_lx_scripts WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): MusicLxScriptEntity?

    @Query("SELECT * FROM music_lx_scripts WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MusicLxScriptEntity?

    @Upsert
    suspend fun upsert(entity: MusicLxScriptEntity)

    @Query("UPDATE music_lx_scripts SET isActive = 0")
    suspend fun clearAllActive()

    @Query("UPDATE music_lx_scripts SET isActive = 1 WHERE id = :id")
    suspend fun markActive(id: String)

    @Query("DELETE FROM music_lx_scripts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Transaction
    suspend fun saveAndOptionallyActivate(entity: MusicLxScriptEntity, activate: Boolean) {
        if (activate) {
            clearAllActive()
            upsert(entity.copy(isActive = true))
        } else {
            upsert(entity.copy(isActive = false))
        }
    }

    @Transaction
    suspend fun setSingleActive(scriptId: String?) {
        clearAllActive()
        if (!scriptId.isNullOrBlank()) {
            markActive(scriptId)
        }
    }
}

class RoomMusicPlaylistStore(
    private val dao: MusicPlaylistDao,
) : MusicPlaylistStore {

    private val json = Json { ignoreUnknownKeys = true }

    override fun observePlaylists(): Flow<List<Playlist>> =
        combine(dao.observeAllPlaylists(), dao.observeAllTracks()) { playlists, allTracks ->
            val tracksByPlaylist = allTracks.groupBy { it.playlistId }
            playlists.map { pl ->
                pl.toDomain(tracksByPlaylist[pl.id].orEmpty().map { it.toDomain(json) })
            }
        }

    override fun observePlaylist(playlistId: String): Flow<Playlist?> =
        combine(dao.observePlaylist(playlistId), dao.observeTracksForPlaylist(playlistId)) { pl, tracks ->
            pl?.toDomain(tracks.map { it.toDomain(json) })
        }

    override suspend fun ensureSystemFavorites() {
        val now = currentTimeMillis()
        dao.insertPlaylistIgnore(
            MusicPlaylistEntity(
                id = PlaylistPolicy.SYSTEM_FAVORITES_ID,
                name = PlaylistPolicy.SYSTEM_FAVORITES_NAME,
                kind = PlaylistKind.FAVORITES.name,
                coverUrl = "",
                sourceCode = null,
                externalPlaylistId = null,
                externalUrl = null,
                lastSyncedAtEpochMs = null,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            ),
        )
    }

    override suspend fun getPlaylist(playlistId: String): Playlist? {
        if (playlistId == PlaylistPolicy.SYSTEM_FAVORITES_ID) {
            ensureSystemFavorites()
        }
        val entity = dao.findPlaylistById(playlistId) ?: return null
        val tracks = dao.getTracksForPlaylist(playlistId).map { it.toDomain(json) }
        return entity.toDomain(tracks)
    }

    override suspend fun createCustomPlaylist(name: String, coverUrl: String): Playlist {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "歌单名称不能为空" }
        ensureSystemFavorites()
        val now = currentTimeMillis()
        val entity = MusicPlaylistEntity(
            id = "pl_${randomUuid()}",
            name = clean,
            kind = PlaylistKind.CUSTOM.name,
            coverUrl = coverUrl,
            sourceCode = null,
            externalPlaylistId = null,
            externalUrl = null,
            lastSyncedAtEpochMs = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        dao.upsertPlaylist(entity)
        return entity.toDomain(emptyList())
    }

    override suspend fun renameCustomPlaylist(playlistId: String, newName: String) {
        val playlist = getPlaylist(playlistId) ?: throw IllegalArgumentException("歌单不存在")
        requireAllowed(PlaylistPolicy.canRename(playlist, newName))
        dao.renamePlaylist(playlistId, newName.trim(), currentTimeMillis())
    }

    override suspend fun deletePlaylist(playlistId: String) {
        val playlist = getPlaylist(playlistId) ?: return
        requireAllowed(PlaylistPolicy.canDelete(playlist))
        dao.deletePlaylist(playlistId)
    }

    override suspend fun addTrack(playlistId: String, track: AudioTrack) {
        val playlist = getPlaylist(playlistId) ?: throw IllegalArgumentException("歌单不存在")
        requireAllowed(PlaylistPolicy.canAddTrack(playlist))
        val now = currentTimeMillis()
        val nextPos = dao.getMaxPosition(playlistId) + 1
        dao.upsertTrack(track.toEntity(playlistId, nextPos, now, json))
        dao.touchPlaylist(playlistId, now, track.coverUrl)
    }

    override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) {
        val playlist = getPlaylist(playlistId) ?: return
        requireAllowed(PlaylistPolicy.canRemoveTrack(playlist))
        dao.deleteTrack(playlistId, trackKey.serialized)
        dao.touchPlaylist(playlistId, currentTimeMillis(), "")
    }

    override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean {
        ensureSystemFavorites()
        return dao.containsTrack(PlaylistPolicy.SYSTEM_FAVORITES_ID, trackKey.serialized)
    }

    override fun observeFavoriteTrackKeys(): Flow<Set<String>> =
        dao.observeFavoriteTrackKeys().map { it.toSet() }

    override suspend fun toggleFavorite(track: AudioTrack): Boolean {
        ensureSystemFavorites()
        val favId = PlaylistPolicy.SYSTEM_FAVORITES_ID
        return if (dao.containsTrack(favId, track.key.serialized)) {
            dao.deleteTrack(favId, track.key.serialized)
            dao.touchPlaylist(favId, currentTimeMillis(), "")
            false
        } else {
            addTrack(favId, track)
            true
        }
    }

    override suspend fun importOrRefreshReadOnly(
        sourceCode: String,
        externalPlaylistId: String,
        externalUrl: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist {
        ensureSystemFavorites()
        val existing = dao.findImportedPlaylist(sourceCode, externalPlaylistId)
        if (existing != null) {
            return refreshImportedPlaylist(
                playlistId = existing.id,
                name = name,
                coverUrl = coverUrl,
                tracks = tracks,
                syncedAtEpochMs = syncedAtEpochMs,
            )
        }
        val id = "imp_${randomUuid()}"
        val entity = MusicPlaylistEntity(
            id = id,
            name = name.ifBlank { "导入歌单 $externalPlaylistId" },
            kind = PlaylistKind.IMPORTED_READONLY.name,
            coverUrl = coverUrl.ifBlank { tracks.firstOrNull()?.coverUrl.orEmpty() },
            sourceCode = sourceCode,
            externalPlaylistId = externalPlaylistId,
            externalUrl = externalUrl,
            lastSyncedAtEpochMs = syncedAtEpochMs,
            createdAtEpochMs = syncedAtEpochMs,
            updatedAtEpochMs = syncedAtEpochMs,
        )
        val trackEntities = tracks.distinctBy { it.key.serialized }.mapIndexed { idx, t ->
            t.toEntity(id, idx, syncedAtEpochMs, json)
        }
        dao.replaceImportedPlaylistTracks(entity, trackEntities)
        return entity.toDomain(tracks.distinctBy { it.key.serialized })
    }

    override suspend fun refreshImportedPlaylist(
        playlistId: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist {
        val existing = getPlaylist(playlistId) ?: throw IllegalArgumentException("歌单不存在")
        requireAllowed(PlaylistPolicy.canRefresh(existing))
        // Protect existing snapshot against abnormal upstream empty response
        if (tracks.isEmpty() && existing.tracks.isNotEmpty()) {
            throw IllegalStateException("上游歌单返回异常空列表，已保留上次同步快照")
        }
        val distinctTracks = tracks.distinctBy { it.key.serialized }
        val updatedEntity = MusicPlaylistEntity(
            id = existing.id,
            name = name.ifBlank { existing.name },
            kind = PlaylistKind.IMPORTED_READONLY.name,
            coverUrl = coverUrl.ifBlank { existing.coverUrl },
            sourceCode = existing.sourceCode,
            externalPlaylistId = existing.externalPlaylistId,
            externalUrl = existing.externalUrl,
            lastSyncedAtEpochMs = syncedAtEpochMs,
            createdAtEpochMs = existing.createdAtEpochMs,
            updatedAtEpochMs = syncedAtEpochMs,
        )
        val trackEntities = distinctTracks.mapIndexed { idx, t ->
            t.toEntity(existing.id, idx, syncedAtEpochMs, json)
        }
        dao.replaceImportedPlaylistTracks(updatedEntity, trackEntities)
        return updatedEntity.toDomain(distinctTracks)
    }

    override suspend fun forkImportedAsCustom(playlistId: String, customName: String?): Playlist {
        val source = getPlaylist(playlistId) ?: throw IllegalArgumentException("歌单不存在")
        requireAllowed(PlaylistPolicy.canForkAsCustom(source))
        val now = currentTimeMillis()
        val forked = PlaylistPolicy.createForkedPlaylist(
            source = source,
            newId = "pl_${randomUuid()}",
            nowEpochMs = now,
            customName = customName,
        )
        val entity = MusicPlaylistEntity(
            id = forked.id,
            name = forked.name,
            kind = PlaylistKind.CUSTOM.name,
            coverUrl = forked.coverUrl,
            sourceCode = null,
            externalPlaylistId = null,
            externalUrl = null,
            lastSyncedAtEpochMs = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        val trackEntities = forked.tracks.mapIndexed { idx, t ->
            t.toEntity(forked.id, idx, now, json)
        }
        dao.insertForkedPlaylist(entity, trackEntities)
        return forked
    }

    private fun requireAllowed(result: PlaylistMutationResult) {
        when (result) {
            PlaylistMutationResult.Allowed -> Unit
            is PlaylistMutationResult.ReadOnlyDenied -> throw IllegalStateException(result.reason)
            is PlaylistMutationResult.SystemProtectedDenied -> throw IllegalStateException(result.reason)
            is PlaylistMutationResult.InvalidInput -> throw IllegalArgumentException(result.reason)
        }
    }
}

class RoomLxScriptStore(
    private val dao: MusicLxScriptDao,
) : LxScriptStore {

    private val json = Json { ignoreUnknownKeys = true }

    override fun observeScripts(): Flow<List<LxScriptRecord>> =
        dao.observeAll().map { list -> list.map { it.toDomain(json) } }

    override fun observeActiveScript(): Flow<LxScriptRecord?> =
        dao.observeActive().map { it?.toDomain(json) }

    override suspend fun getScripts(): List<LxScriptRecord> =
        dao.getAll().map { it.toDomain(json) }

    override suspend fun getActiveScript(): LxScriptRecord? =
        dao.getActive()?.toDomain(json)

    override suspend fun getScriptById(id: String): LxScriptRecord? =
        dao.findById(id)?.toDomain(json)

    override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
        dao.saveAndOptionallyActivate(record.toEntity(json), activate = activate)
    }

    override suspend fun setActiveScript(scriptId: String?) {
        dao.setSingleActive(scriptId)
    }

    override suspend fun deleteScript(scriptId: String) {
        dao.deleteById(scriptId)
    }
}

private fun MusicPlaylistEntity.toDomain(tracks: List<AudioTrack>): Playlist = Playlist(
    id = id,
    name = name,
    kind = runCatching { PlaylistKind.valueOf(kind) }.getOrDefault(PlaylistKind.CUSTOM),
    coverUrl = coverUrl,
    sourceCode = sourceCode,
    externalPlaylistId = externalPlaylistId,
    externalUrl = externalUrl,
    lastSyncedAtEpochMs = lastSyncedAtEpochMs,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
    tracks = tracks,
)

private fun MusicPlaylistTrackEntity.toDomain(json: Json): AudioTrack {
    val parsedExtra = runCatching { json.decodeFromString<Map<String, String>>(extraJson) }
        .getOrDefault(emptyMap())
    return AudioTrack(
        key = AudioTrackKey(
            providerId = SourceProviderId(providerId),
            sourceCode = sourceCode,
            trackId = trackId,
        ),
        title = title,
        artist = artist,
        album = album,
        coverUrl = coverUrl,
        durationMs = durationMs,
        extra = parsedExtra,
    )
}

private fun AudioTrack.toEntity(
    playlistId: String,
    position: Int,
    addedAtEpochMs: Long,
    json: Json,
): MusicPlaylistTrackEntity = MusicPlaylistTrackEntity(
    playlistId = playlistId,
    trackKey = key.serialized,
    position = position,
    providerId = key.providerId.value,
    sourceCode = key.sourceCode,
    trackId = key.trackId,
    title = title,
    artist = artist,
    album = album,
    coverUrl = coverUrl,
    durationMs = durationMs,
    extraJson = json.encodeToString(extra),
    addedAtEpochMs = addedAtEpochMs,
)

private fun MusicLxScriptEntity.toDomain(json: Json): LxScriptRecord {
    val caps = runCatching { json.decodeFromString<List<LxPlatformCapability>>(supportedSourcesJson) }
        .getOrDefault(emptyList())
    return LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(
            name = name,
            description = description,
            version = version,
            author = author,
            homepage = homepage,
        ),
        rawScript = rawScript,
        supportedSources = caps,
        isActive = isActive,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}

private fun LxScriptRecord.toEntity(json: Json): MusicLxScriptEntity = MusicLxScriptEntity(
    id = id,
    name = metadata.name,
    description = metadata.description,
    version = metadata.version,
    author = metadata.author,
    homepage = metadata.homepage,
    rawScript = rawScript,
    supportedSourcesJson = json.encodeToString(supportedSources),
    isActive = isActive,
    updatedAtEpochMs = updatedAtEpochMs,
)
