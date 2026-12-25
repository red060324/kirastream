package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Gate every catalog write before entering the store's atomic snapshot replacement. */
suspend fun MusicPlaylistStore.syncExternalPlaylist(
    detail: ExternalPlaylistDetail,
    syncedAtEpochMs: Long,
    externalUrl: String = "${detail.sourceCode}:${detail.playlistId}",
    existingPlaylistId: String? = null,
): Playlist {
    currentCoroutineContext().ensureActive()
    detail.requireComplete()
    return if (existingPlaylistId == null) {
        importOrRefreshReadOnly(
            detail.sourceCode, detail.playlistId, externalUrl,
            detail.name, detail.coverUrl, detail.tracks, syncedAtEpochMs,
        )
    } else {
        refreshImportedPlaylist(existingPlaylistId, detail.name, detail.coverUrl, detail.tracks, syncedAtEpochMs)
    }
}
