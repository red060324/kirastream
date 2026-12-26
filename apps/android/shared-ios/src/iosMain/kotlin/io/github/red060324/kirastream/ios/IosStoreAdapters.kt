package io.github.red060324.kirastream.ios

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.core.domain.port.DomainStoragePort
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.core.domain.port.requireTemporaryStorageTier
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistMutationResult
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val IosBridgeJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

/**
 * Pure-String CRUD delegate implemented by Swift (`SQLiteLocalStore`) for offline downloads.
 * Avoids exposing Kotlin `Flow` or nullable `@JvmInline value class DomainId?` across Obj-C.
 */
interface IosOfflineDownloadCrudDelegate {
    fun loadAllItemsJson(): String
    fun upsertItemJson(itemJson: String)
    fun deleteById(id: String)
}

class IosOfflineDownloadStoreAdapter(
    private val delegate: IosOfflineDownloadCrudDelegate,
) : OfflineDownloadStore {
    private val lock = PlatformLock()
    private val itemsFlow = MutableStateFlow(loadSnapshot())

    private fun loadSnapshot(): List<OfflineDownloadItem> {
        val raw = delegate.loadAllItemsJson()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            IosBridgeJson.decodeFromString<List<OfflineDownloadItem>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun refreshLocked() {
        itemsFlow.value = loadSnapshot()
    }

    override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
        itemsFlow.map { items ->
            if (domainId == null) items else items.filter { it.domainId == domainId }
        }

    override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
        itemsFlow.map { items ->
            items.filter { it.domainId == domainId && it.groupId == groupId }
        }

    override suspend fun findById(id: String): OfflineDownloadItem? =
        itemsFlow.value.firstOrNull { it.id == id }

    override suspend fun findByItemKey(
        domainId: DomainId,
        groupId: String,
        itemKey: String,
    ): OfflineDownloadItem? =
        itemsFlow.value.firstOrNull {
            it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey
        }

    override suspend fun upsert(item: OfflineDownloadItem) {
        lock.withLock {
            delegate.upsertItemJson(IosBridgeJson.encodeToString(item))
            refreshLocked()
        }
    }

    override suspend fun deleteById(id: String) {
        deleteByIdSync(id)
    }

    fun loadItemsJson(domainId: String? = null): String {
        val snapshot = lock.withLock { itemsFlow.value }
        val filtered = if (domainId.isNullOrBlank()) {
            snapshot
        } else {
            snapshot.filter { it.domainId.value == domainId }
        }
        return IosBridgeJson.encodeToString(filtered)
    }

    fun findItemJsonById(id: String): String? {
        val found = lock.withLock { itemsFlow.value.firstOrNull { it.id == id } } ?: return null
        return IosBridgeJson.encodeToString(found)
    }

    fun upsertItemJson(itemJson: String): Boolean = runCatching {
        val decoded = IosBridgeJson.decodeFromString<OfflineDownloadItem>(itemJson)
        lock.withLock {
            delegate.upsertItemJson(IosBridgeJson.encodeToString(decoded))
            refreshLocked()
        }
    }.isSuccess

    fun deleteByIdSync(id: String) {
        lock.withLock {
            delegate.deleteById(id)
            refreshLocked()
        }
    }
}

/**
 * Pure-String CRUD delegate implemented by Swift (`SQLiteLocalStore`) for 3-tier music playlists.
 */
interface IosMusicPlaylistCrudDelegate {
    fun loadAllPlaylistsJson(): String
    fun ensureSystemFavorites()
    fun savePlaylistJson(playlistJson: String)
    fun deletePlaylist(playlistId: String)
    fun addTrackJson(playlistId: String, trackJson: String)
    fun removeTrack(playlistId: String, trackKeySerialized: String)
}

class IosMusicPlaylistStoreAdapter(
    private val delegate: IosMusicPlaylistCrudDelegate,
) : MusicPlaylistStore {
    private val lock = PlatformLock()
    private val playlistsFlow = MutableStateFlow(loadSnapshot())

    private fun loadSnapshot(): List<Playlist> {
        val raw = delegate.loadAllPlaylistsJson()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            IosBridgeJson.decodeFromString<List<Playlist>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun refreshLocked() {
        playlistsFlow.value = loadSnapshot()
    }

    private fun enforce(result: PlaylistMutationResult) {
        when (result) {
            PlaylistMutationResult.Allowed -> Unit
            is PlaylistMutationResult.ReadOnlyDenied ->
                throw IllegalStateException(result.reason)
            is PlaylistMutationResult.SystemProtectedDenied ->
                throw IllegalStateException(result.reason)
            is PlaylistMutationResult.InvalidInput ->
                throw IllegalArgumentException(result.reason)
        }
    }

    override fun observePlaylists(): Flow<List<Playlist>> = playlistsFlow

    override fun observePlaylist(playlistId: String): Flow<Playlist?> =
        playlistsFlow.map { list -> list.firstOrNull { it.id == playlistId } }

    override suspend fun ensureSystemFavorites() {
        lock.withLock {
            delegate.ensureSystemFavorites()
            refreshLocked()
        }
    }

    override suspend fun getPlaylist(playlistId: String): Playlist? =
        playlistsFlow.value.firstOrNull { it.id == playlistId }

    override suspend fun createCustomPlaylist(name: String, coverUrl: String): Playlist = lock.withLock {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "歌单名称不能为空" }
        val now = currentTimeMillis()
        val playlist = Playlist(
            id = "custom_${randomUuid()}",
            name = trimmed,
            kind = PlaylistKind.CUSTOM,
            coverUrl = coverUrl,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            tracks = emptyList(),
        )
        delegate.savePlaylistJson(IosBridgeJson.encodeToString(playlist))
        refreshLocked()
        playlistsFlow.value.firstOrNull { it.id == playlist.id } ?: playlist
    }

    override suspend fun renameCustomPlaylist(playlistId: String, newName: String) {
        lock.withLock {
            val target = playlistsFlow.value.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在: $playlistId")
            enforce(PlaylistPolicy.canRename(target, newName))
            val updated = target.copy(
                name = newName.trim(),
                updatedAtEpochMs = currentTimeMillis(),
            )
            delegate.savePlaylistJson(IosBridgeJson.encodeToString(updated))
            refreshLocked()
        }
    }

    override suspend fun deletePlaylist(playlistId: String) {
        lock.withLock {
            val target = playlistsFlow.value.firstOrNull { it.id == playlistId }
                ?: if (playlistId == PlaylistPolicy.SYSTEM_FAVORITES_ID) {
                    throw IllegalStateException("默认红心歌单不可删除")
                } else {
                    return@withLock
                }
            enforce(PlaylistPolicy.canDelete(target))
            delegate.deletePlaylist(playlistId)
            refreshLocked()
        }
    }

    override suspend fun addTrack(playlistId: String, track: AudioTrack) {
        lock.withLock {
            if (playlistId == PlaylistPolicy.SYSTEM_FAVORITES_ID) {
                delegate.ensureSystemFavorites()
                refreshLocked()
            }
            val target = playlistsFlow.value.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在: $playlistId")
            enforce(PlaylistPolicy.canAddTrack(target))
            delegate.addTrackJson(playlistId, IosBridgeJson.encodeToString(track))
            refreshLocked()
        }
    }

    override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) {
        lock.withLock {
            val target = playlistsFlow.value.firstOrNull { it.id == playlistId } ?: return@withLock
            enforce(PlaylistPolicy.canRemoveTrack(target))
            delegate.removeTrack(playlistId, trackKey.serialized)
            refreshLocked()
        }
    }

    override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean {
        val fav = playlistsFlow.value.firstOrNull { it.id == PlaylistPolicy.SYSTEM_FAVORITES_ID }
            ?: return false
        return fav.tracks.any { it.key == trackKey }
    }

    override fun observeFavoriteTrackKeys(): Flow<Set<String>> =
        playlistsFlow.map { list ->
            list.firstOrNull { it.id == PlaylistPolicy.SYSTEM_FAVORITES_ID }
                ?.tracks
                ?.map { it.key.serialized }
                ?.toSet()
                .orEmpty()
        }

    override suspend fun toggleFavorite(track: AudioTrack): Boolean = lock.withLock {
        delegate.ensureSystemFavorites()
        refreshLocked()
        val fav = playlistsFlow.value.firstOrNull { it.id == PlaylistPolicy.SYSTEM_FAVORITES_ID }
        val exists = fav?.tracks?.any { it.key == track.key } == true
        if (exists) {
            delegate.removeTrack(PlaylistPolicy.SYSTEM_FAVORITES_ID, track.key.serialized)
        } else {
            delegate.addTrackJson(PlaylistPolicy.SYSTEM_FAVORITES_ID, IosBridgeJson.encodeToString(track))
        }
        refreshLocked()
        !exists
    }

    override suspend fun importOrRefreshReadOnly(
        sourceCode: String,
        externalPlaylistId: String,
        externalUrl: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist = lock.withLock {
        require(tracks.isNotEmpty()) { "导入歌单为空，已拒绝覆盖" }
        val existing = playlistsFlow.value.firstOrNull {
            it.kind == PlaylistKind.IMPORTED_READONLY &&
                it.sourceCode == sourceCode &&
                it.externalPlaylistId == externalPlaylistId
        }
        val playlist = Playlist(
            id = existing?.id ?: "imported:${sourceCode}:${externalPlaylistId}",
            name = name.trim().ifBlank { existing?.name ?: "导入歌单" },
            kind = PlaylistKind.IMPORTED_READONLY,
            coverUrl = coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
            sourceCode = sourceCode,
            externalPlaylistId = externalPlaylistId,
            externalUrl = externalUrl,
            lastSyncedAtEpochMs = syncedAtEpochMs,
            createdAtEpochMs = existing?.createdAtEpochMs ?: syncedAtEpochMs,
            updatedAtEpochMs = syncedAtEpochMs,
            tracks = tracks,
        )
        delegate.savePlaylistJson(IosBridgeJson.encodeToString(playlist))
        refreshLocked()
        playlistsFlow.value.firstOrNull { it.id == playlist.id } ?: playlist
    }

    override suspend fun refreshImportedPlaylist(
        playlistId: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist = lock.withLock {
        val target = playlistsFlow.value.firstOrNull { it.id == playlistId }
            ?: throw IllegalArgumentException("导入歌单不存在: $playlistId")
        enforce(PlaylistPolicy.canRefresh(target))
        require(tracks.isNotEmpty()) { "刷新结果为空，保留旧歌单快照" }
        val updated = target.copy(
            name = name.trim().ifBlank { target.name },
            coverUrl = coverUrl.ifBlank { target.coverUrl },
            lastSyncedAtEpochMs = syncedAtEpochMs,
            updatedAtEpochMs = syncedAtEpochMs,
            tracks = tracks,
        )
        delegate.savePlaylistJson(IosBridgeJson.encodeToString(updated))
        refreshLocked()
        playlistsFlow.value.firstOrNull { it.id == updated.id } ?: updated
    }

    override suspend fun forkImportedAsCustom(playlistId: String, customName: String?): Playlist = lock.withLock {
        val source = playlistsFlow.value.firstOrNull { it.id == playlistId }
            ?: throw IllegalArgumentException("歌单不存在: $playlistId")
        enforce(PlaylistPolicy.canForkAsCustom(source))
        val forked = PlaylistPolicy.createForkedPlaylist(
            source = source,
            newId = "custom_${randomUuid()}",
            nowEpochMs = currentTimeMillis(),
            customName = customName,
        )
        delegate.savePlaylistJson(IosBridgeJson.encodeToString(forked))
        refreshLocked()
        playlistsFlow.value.firstOrNull { it.id == forked.id } ?: forked
    }
}

/**
 * Pure-String CRUD delegate implemented by Swift (`SQLiteLocalStore`) for LX music scripts.
 */
interface IosLxScriptCrudDelegate {
    fun loadAllScriptsJson(): String
    fun saveScriptJson(scriptJson: String, activate: Boolean)
    fun setActiveScript(scriptId: String?)
    fun deleteScript(scriptId: String)
}

class IosLxScriptStoreAdapter(
    private val delegate: IosLxScriptCrudDelegate,
) : LxScriptStore {
    private val lock = PlatformLock()
    private val scriptsFlow = MutableStateFlow(loadSnapshot())

    private fun loadSnapshot(): List<LxScriptRecord> {
        val raw = delegate.loadAllScriptsJson()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            IosBridgeJson.decodeFromString<List<LxScriptRecord>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun refreshLocked() {
        scriptsFlow.value = loadSnapshot()
    }

    override fun observeScripts(): Flow<List<LxScriptRecord>> = scriptsFlow

    override fun observeActiveScript(): Flow<LxScriptRecord?> =
        scriptsFlow.map { list -> list.firstOrNull(LxScriptRecord::isActive) }

    override suspend fun getScripts(): List<LxScriptRecord> = scriptsFlow.value

    override suspend fun getActiveScript(): LxScriptRecord? =
        scriptsFlow.value.firstOrNull(LxScriptRecord::isActive)

    override suspend fun getScriptById(id: String): LxScriptRecord? =
        scriptsFlow.value.firstOrNull { it.id == id }

    override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
        lock.withLock {
            delegate.saveScriptJson(IosBridgeJson.encodeToString(record), activate)
            refreshLocked()
        }
    }

    override suspend fun setActiveScript(scriptId: String?) {
        lock.withLock {
            delegate.setActiveScript(scriptId)
            refreshLocked()
        }
    }

    override suspend fun deleteScript(scriptId: String) {
        lock.withLock {
            delegate.deleteScript(scriptId)
            refreshLocked()
        }
    }
}

@Serializable
private data class IosClearCacheOutcomeDto(
    val status: String = "CLEARED",
    val freedBytes: Long = 0L,
    val remainingBytes: Long = 0L,
    val reason: String = "",
)

/**
 * Pure-String delegate implemented by Swift (`DomainStorageLayout`) for per-domain storage metrics & cleanup.
 */
interface IosDomainStorageDelegate {
    fun inspectUsageJson(domainId: String): String
    fun clearTemporaryCache(domainId: String, tierName: String): Long
    fun clearTemporaryCacheResultJson(domainId: String, tierName: String): String
    fun getStreamQuotaBytes(domainId: String): Long
    fun updateStreamQuotaBytes(domainId: String, maxBytes: Long)
}

class IosDomainStoragePortAdapter(
    private val delegate: IosDomainStorageDelegate,
) : DomainStoragePort {
    override suspend fun inspectUsage(domainId: DomainId): DomainStorageUsage {
        val raw = delegate.inspectUsageJson(domainId.value)
        return runCatching {
            IosBridgeJson.decodeFromString<DomainStorageUsage>(raw)
        }.getOrElse {
            DomainStorageUsage(domainId = domainId)
        }
    }

    override suspend fun clearTemporaryCache(domainId: DomainId, tier: StorageTier): ClearCacheResult {
        requireTemporaryStorageTier(tier)
        val rawJson = runCatching {
            delegate.clearTemporaryCacheResultJson(domainId.value, tier.name)
        }.getOrDefault("")
        if (rawJson.isNotBlank()) {
            val dto = runCatching {
                IosBridgeJson.decodeFromString<IosClearCacheOutcomeDto>(rawJson)
            }.getOrNull()
            if (dto != null) {
                val freed = dto.freedBytes.coerceAtLeast(0L)
                return if (dto.status.equals("PARTIAL_FAILURE", ignoreCase = true)) {
                    ClearCacheResult.PartialFailure(
                        freedBytes = freed,
                        remainingBytes = dto.remainingBytes.coerceAtLeast(0L),
                        reason = dto.reason.ifBlank { "部分缓存文件正在使用中，已跳过" },
                    )
                } else {
                    ClearCacheResult.Cleared(freedBytes = freed)
                }
            }
        }
        val freed = delegate.clearTemporaryCache(domainId.value, tier.name).coerceAtLeast(0L)
        return ClearCacheResult.Cleared(freedBytes = freed)
    }

    override suspend fun getStreamQuotaBytes(domainId: DomainId): Long =
        StreamCacheQuotaPresets.clampToValidBytes(delegate.getStreamQuotaBytes(domainId.value))

    override suspend fun updateStreamQuotaBytes(domainId: DomainId, maxBytes: Long) {
        val clamped = StreamCacheQuotaPresets.clampToValidBytes(maxBytes)
        delegate.updateStreamQuotaBytes(domainId.value, clamped)
    }
}
