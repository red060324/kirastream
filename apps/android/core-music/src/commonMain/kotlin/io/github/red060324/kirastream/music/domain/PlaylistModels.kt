package io.github.red060324.kirastream.music.domain

import kotlinx.serialization.Serializable

@Serializable
enum class PlaylistKind {
    FAVORITES,
    CUSTOM,
    IMPORTED_READONLY,
}

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val kind: PlaylistKind,
    val coverUrl: String = "",
    val sourceCode: String? = null,
    val externalPlaylistId: String? = null,
    val externalUrl: String? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val tracks: List<AudioTrack> = emptyList(),
) {
    val isReadOnly: Boolean
        get() = kind == PlaylistKind.IMPORTED_READONLY

    val isSystemFavorites: Boolean
        get() = kind == PlaylistKind.FAVORITES || id == PlaylistPolicy.SYSTEM_FAVORITES_ID

    val trackCount: Int
        get() = tracks.size
}

sealed interface PlaylistMutationResult {
    data object Allowed : PlaylistMutationResult
    data class ReadOnlyDenied(val reason: String) : PlaylistMutationResult
    data class SystemProtectedDenied(val reason: String) : PlaylistMutationResult
    data class InvalidInput(val reason: String) : PlaylistMutationResult
}

object PlaylistPolicy {
    const val SYSTEM_FAVORITES_ID: String = "system:favorites"
    const val SYSTEM_FAVORITES_NAME: String = "我喜欢的音乐"

    fun canAddTrack(playlist: Playlist): PlaylistMutationResult = when (playlist.kind) {
        PlaylistKind.IMPORTED_READONLY ->
            PlaylistMutationResult.ReadOnlyDenied("导入歌单为只读同步，请先复制为自建歌单")
        PlaylistKind.FAVORITES,
        PlaylistKind.CUSTOM,
        -> PlaylistMutationResult.Allowed
    }

    fun canRemoveTrack(playlist: Playlist): PlaylistMutationResult = when (playlist.kind) {
        PlaylistKind.IMPORTED_READONLY ->
            PlaylistMutationResult.ReadOnlyDenied("导入歌单为只读同步，不可删减曲目")
        PlaylistKind.FAVORITES,
        PlaylistKind.CUSTOM,
        -> PlaylistMutationResult.Allowed
    }

    fun canReorder(playlist: Playlist): PlaylistMutationResult = when (playlist.kind) {
        PlaylistKind.IMPORTED_READONLY ->
            PlaylistMutationResult.ReadOnlyDenied("导入歌单为只读同步，不可调整顺序")
        PlaylistKind.FAVORITES,
        PlaylistKind.CUSTOM,
        -> PlaylistMutationResult.Allowed
    }

    fun canRename(playlist: Playlist, newName: String): PlaylistMutationResult {
        if (newName.trim().isEmpty()) {
            return PlaylistMutationResult.InvalidInput("歌单名称不能为空")
        }
        return when {
            playlist.isSystemFavorites ->
                PlaylistMutationResult.SystemProtectedDenied("默认红心歌单不可重命名")
            playlist.kind == PlaylistKind.IMPORTED_READONLY ->
                PlaylistMutationResult.ReadOnlyDenied("导入歌单不可重命名")
            else -> PlaylistMutationResult.Allowed
        }
    }

    fun canDelete(playlist: Playlist): PlaylistMutationResult =
        if (playlist.isSystemFavorites) {
            PlaylistMutationResult.SystemProtectedDenied("默认红心歌单不可删除")
        } else {
            PlaylistMutationResult.Allowed
        }

    fun canRefresh(playlist: Playlist): PlaylistMutationResult =
        if (playlist.kind == PlaylistKind.IMPORTED_READONLY &&
            !playlist.sourceCode.isNullOrBlank() &&
            !playlist.externalPlaylistId.isNullOrBlank()
        ) {
            PlaylistMutationResult.Allowed
        } else {
            PlaylistMutationResult.InvalidInput("仅外部导入歌单支持刷新同步")
        }

    fun canForkAsCustom(playlist: Playlist): PlaylistMutationResult =
        if (playlist.kind == PlaylistKind.IMPORTED_READONLY) {
            PlaylistMutationResult.Allowed
        } else {
            PlaylistMutationResult.InvalidInput("仅导入歌单需要复制为自建")
        }

    fun filterWritableForAddDialog(playlists: List<Playlist>): List<Playlist> =
        playlists.filter { it.kind == PlaylistKind.CUSTOM }

    fun createForkedPlaylist(
        source: Playlist,
        newId: String,
        nowEpochMs: Long,
        customName: String? = null,
    ): Playlist {
        require(source.kind == PlaylistKind.IMPORTED_READONLY) {
            "Only IMPORTED_READONLY playlist can be forked"
        }
        require(newId.isNotBlank() && newId != source.id && newId != SYSTEM_FAVORITES_ID) {
            "Forked playlist requires a distinct non-system id"
        }
        val finalName = customName?.trim()?.takeIf { it.isNotEmpty() } ?: "${source.name}（自建）"
        return Playlist(
            id = newId,
            name = finalName,
            kind = PlaylistKind.CUSTOM,
            coverUrl = source.coverUrl,
            sourceCode = null,
            externalPlaylistId = null,
            externalUrl = null,
            lastSyncedAtEpochMs = null,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
            tracks = source.tracks,
        )
    }
}
