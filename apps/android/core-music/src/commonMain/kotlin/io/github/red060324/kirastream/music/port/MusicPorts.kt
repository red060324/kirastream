package io.github.red060324.kirastream.music.port

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow

interface AudioSourceProvider {
    val providerId: SourceProviderId
    val displayName: String

    suspend fun supportedPlatforms(): Set<String>
    suspend fun supportedQualities(sourceCode: String): List<AudioQuality>

    suspend fun resolveStream(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        overrideScriptId: String? = null,
    ): ResolvedAudioStream

    suspend fun resolveLyrics(track: AudioTrack): LyricsDocument? = null
}

data class LxScriptValidationResult(
    val metadata: LxScriptMetadata,
    val supportedSources: List<LxPlatformCapability>,
)

interface JsSandboxPort {
    suspend fun validateScript(rawScript: String): LxScriptValidationResult

    suspend fun resolveMusicUrl(
        script: LxScriptRecord,
        track: AudioTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream

    suspend fun evictScript(scriptId: String)

    fun close()
}

interface MusicCryptoPort {
    fun md5Hex(data: ByteArray): String
    fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray
    fun rsaEncrypt(data: ByteArray, publicKeyPem: String): ByteArray
    fun zlibInflate(data: ByteArray): ByteArray
    fun zlibDeflate(data: ByteArray): ByteArray
}

expect fun createPlatformMusicCrypto(): MusicCryptoPort

interface SingleThreadJsDispatcher {
    val dispatcher: CoroutineDispatcher
    fun close()
}

expect fun createSingleThreadJsDispatcher(name: String): SingleThreadJsDispatcher

interface MusicPlaylistStore {
    fun observePlaylists(): Flow<List<Playlist>>
    fun observePlaylist(playlistId: String): Flow<Playlist?>
    suspend fun ensureSystemFavorites()
    suspend fun getPlaylist(playlistId: String): Playlist?
    suspend fun createCustomPlaylist(name: String, coverUrl: String = ""): Playlist
    suspend fun renameCustomPlaylist(playlistId: String, newName: String)
    suspend fun deletePlaylist(playlistId: String)
    suspend fun addTrack(playlistId: String, track: AudioTrack)
    suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey)
    suspend fun isFavorite(trackKey: AudioTrackKey): Boolean
    fun observeFavoriteTrackKeys(): Flow<Set<String>>
    suspend fun toggleFavorite(track: AudioTrack): Boolean
    suspend fun importOrRefreshReadOnly(
        sourceCode: String,
        externalPlaylistId: String,
        externalUrl: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist

    suspend fun refreshImportedPlaylist(
        playlistId: String,
        name: String,
        coverUrl: String,
        tracks: List<AudioTrack>,
        syncedAtEpochMs: Long,
    ): Playlist

    suspend fun forkImportedAsCustom(playlistId: String, customName: String? = null): Playlist
}

interface LxScriptStore {
    fun observeScripts(): Flow<List<LxScriptRecord>>
    fun observeActiveScript(): Flow<LxScriptRecord?>
    suspend fun getScripts(): List<LxScriptRecord>
    suspend fun getActiveScript(): LxScriptRecord?
    suspend fun getScriptById(id: String): LxScriptRecord?
    suspend fun saveScript(record: LxScriptRecord, activate: Boolean = false)
    suspend fun setActiveScript(scriptId: String?)
    suspend fun deleteScript(scriptId: String)
}

interface LyricsDiskCache {
    suspend fun read(cacheKey: String): LyricsDocument?
    suspend fun write(cacheKey: String, document: LyricsDocument)
}

/**
 * Music domain preferences backed by the shared [KeyValueStore].
 * Strictly restricted to the three `music_*` keys; never touches any legacy anime/app key.
 */
class MusicPreferences(
    private val store: KeyValueStore,
) {
    fun getPreferredQuality(): AudioQuality =
        AudioQuality.fromCode(store.getString(KEY_PREFERRED_QUALITY)) ?: AudioQuality.Q320K

    fun setPreferredQuality(quality: AudioQuality) {
        store.putString(KEY_PREFERRED_QUALITY, quality.code)
    }

    fun getPlayMode(): PlayMode {
        val raw = store.getString(KEY_PLAY_MODE) ?: return PlayMode.SEQUENTIAL
        return PlayMode.entries.firstOrNull { it.name == raw } ?: PlayMode.SEQUENTIAL
    }

    fun setPlayMode(mode: PlayMode) {
        store.putString(KEY_PLAY_MODE, mode.name)
    }

    fun getActiveScriptId(): String? =
        store.getString(KEY_ACTIVE_SCRIPT_ID)?.takeIf { it.isNotBlank() }

    fun setActiveScriptId(scriptId: String?) {
        if (scriptId.isNullOrBlank()) {
            store.remove(KEY_ACTIVE_SCRIPT_ID)
        } else {
            store.putString(KEY_ACTIVE_SCRIPT_ID, scriptId)
        }
    }

    companion object {
        const val KEY_PREFERRED_QUALITY: String = "music_preferred_quality"
        const val KEY_PLAY_MODE: String = "music_play_mode"
        const val KEY_ACTIVE_SCRIPT_ID: String = "music_active_script_id"
    }
}
