package io.github.red060324.kirastream.music.port

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.domain.TrackSourceBinding
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface AudioSourceProvider {
    val providerId: SourceProviderId
    val displayName: String

    fun sourceDisplayName(sourceCode: String): String =
        MusicPlatform.fromCode(sourceCode)?.displayName ?: sourceCode

    fun preferredFileExtension(quality: AudioQuality): String = quality.preferredExtension

    fun preferredMimeType(quality: AudioQuality): String =
        if (preferredFileExtension(quality) == "flac") "audio/flac" else "audio/mpeg"

    fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality): AudioQuality = preferred

    suspend fun supportedPlatforms(): Set<String>
    suspend fun supportedQualities(sourceCode: String): List<AudioQuality>

    suspend fun resolveStream(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        overrideScriptId: String? = null,
    ): ResolvedAudioStream

    suspend fun resolveStreamExactQuality(
        track: AudioTrack,
        exactQuality: AudioQuality,
        overrideScriptId: String? = null,
    ): ResolvedAudioStream {
        val supported = supportedQualities(track.key.sourceCode)
        if (supported.isNotEmpty() && exactQuality !in supported) {
            throw MusicDomainException(MusicError.UnsupportedQuality(exactQuality))
        }
        return resolveStream(track, exactQuality, overrideScriptId)
    }

    suspend fun resolveLyrics(track: AudioTrack): LyricsDocument? = null
}

/**
 * Open search-catalog SPI for non-LX built-in or plugin music providers.
 */
interface MusicSearchSource {
    val providerId: SourceProviderId
    val sourceCode: String
    val displayName: String

    suspend fun searchTracks(query: String, limit: Int = 20): List<AudioTrack>

    suspend fun searchTracks(query: String, limit: Int = 20, page: Int): List<AudioTrack> =
        if (page <= 1) searchTracks(query, limit) else emptyList()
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

    /** Implementations without an independent worker skip speculative work. */
    suspend fun preResolveMusicUrl(
        script: LxScriptRecord,
        track: AudioTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? = null

    suspend fun withProbeSession(
        script: LxScriptRecord,
        timeoutMs: Long,
        consume: suspend (suspend (AudioTrack, AudioQuality) -> LxPlatformProbeResult) -> Unit,
    ) {
        consume { track, quality ->
            probeScript(script, listOf(track to quality), timeoutMs).singleOrNull()
                ?: LxPlatformProbeResult(track.key.sourceCode, false, 0L, "测活未返回结果")
        }
    }

    suspend fun evictScript(scriptId: String)

    fun clearCircuit(scriptId: String) {}

    suspend fun probeScript(
        script: LxScriptRecord,
        probeTracks: List<Pair<AudioTrack, AudioQuality>>,
        perPlatformTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    ): List<LxPlatformProbeResult> = emptyList()

    fun close()

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS: Long = 8_000L
    }
}

interface MusicCryptoPort {
    fun md5Hex(data: ByteArray): String
    fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray
    fun rsaEncrypt(data: ByteArray, publicKeyPem: String): ByteArray
    fun zlibInflate(data: ByteArray): ByteArray
    fun zlibDeflate(data: ByteArray): ByteArray
}

expect fun createPlatformMusicCrypto(): MusicCryptoPort

internal expect val needsJniReanchorWorkaround: Boolean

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
 * Normalizes HTTPS script URLs (strictly rejecting `http://` and non-HTTPS schemes,
 * lowercasing scheme/host, stripping `#fragment`, and converting standard GitHub
 * `/blob/` links to `raw.githubusercontent.com`) and formats clean UI display strings.
 */
object LxUrlNormalizer {
    private val GITHUB_BLOB_REGEX = Regex(
        """^https://github\.com/([^/?#]+)/([^/?#]+)/blob/(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun normalizeScriptHttpsUrl(rawUrl: String): String {
        val validated = MusicHttpGuard.validateHttpUrl(rawUrl, requireHttps = true)
        val withoutFragment = validated.substringBefore('#').trim()
        val parsed = runCatching { Url(withoutFragment) }.getOrNull()
        val canonical = if (parsed != null && parsed.host.isNotBlank()) {
            val scheme = parsed.protocol.name.lowercase()
            val host = parsed.host.lowercase()
            val portPart = if (parsed.specifiedPort != 0 && parsed.specifiedPort != parsed.protocol.defaultPort) {
                ":${parsed.specifiedPort}"
            } else {
                ""
            }
            val path = parsed.encodedPath
            val query = parsed.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
            "$scheme://$host$portPart$path$query"
        } else {
            withoutFragment
        }
        val queryStart = canonical.indexOf('?')
        val basePart = if (queryStart >= 0) canonical.substring(0, queryStart) else canonical
        val queryPart = if (queryStart >= 0) canonical.substring(queryStart) else ""
        val match = GITHUB_BLOB_REGEX.matchEntire(basePart)
        return if (match != null) {
            val owner = match.groupValues[1]
            val repo = match.groupValues[2]
            val rest = match.groupValues[3]
            "https://raw.githubusercontent.com/$owner/$repo/$rest$queryPart"
        } else {
            canonical
        }
    }

    /**
     * Strips userinfo, query parameters, and fragments for safe, concise UI display.
     */
    fun formatDisplaySource(url: String, maxLength: Int = 48): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        val parsed = runCatching { Url(clean) }.getOrNull()
        val display = if (parsed != null && parsed.host.isNotBlank()) {
            val host = parsed.host.lowercase()
            val path = parsed.encodedPath.ifBlank { "/" }
            "$host$path"
        } else {
            clean.substringAfter("://").substringAfterLast('@')
        }
        return if (display.length > maxLength && maxLength > 10) {
            val host = display.substringBefore('/')
            val file = display.substringAfterLast('/', "")
            if (file.isNotEmpty() && host.length + file.length + 5 <= maxLength) {
                "$host/…/$file"
            } else {
                display.take(maxLength - 1) + "…"
            }
        } else {
            display
        }
    }
}

/**
 * Music domain preferences backed by the shared [KeyValueStore].
 * Strictly restricted to the ten `music_*` keys; never touches any legacy anime/app key.
 * All structured metadata mutations are serialized via [PlatformLock].
 */
class MusicPreferences(
    private val store: KeyValueStore,
) {
    private val metaLock = PlatformLock()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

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

    fun getAllScriptMeta(): Map<String, LxScriptOriginMeta> = metaLock.withLock {
        readScriptMetaUnlocked()
    }

    fun getScriptMeta(scriptId: String): LxScriptOriginMeta? = metaLock.withLock {
        readScriptMetaUnlocked()[scriptId]
    }

    fun putScriptMeta(meta: LxScriptOriginMeta) = metaLock.withLock {
        val updated = readScriptMetaUnlocked().toMutableMap()
        updated[meta.scriptId] = meta
        writeScriptMetaUnlocked(updated)
    }

    fun removeScriptMeta(scriptId: String) = metaLock.withLock {
        val current = readScriptMetaUnlocked()
        if (scriptId !in current) return@withLock
        val updated = current.toMutableMap()
        updated.remove(scriptId)
        writeScriptMetaUnlocked(updated)
    }

    fun findScriptIdBySourceUrl(normalizedUrl: String): String? = metaLock.withLock {
        val target = normalizedUrl.trim()
        if (target.isEmpty()) return@withLock null
        readScriptMetaUnlocked().values
            .firstOrNull { it.sourceUrl != null && it.sourceUrl == target }
            ?.scriptId
    }

    fun getSourceRepoUrl(): String =
        store.getString(KEY_SOURCE_REPO_URL).orEmpty().trim()

    fun setSourceRepoUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            store.remove(KEY_SOURCE_REPO_URL)
        } else {
            store.putString(KEY_SOURCE_REPO_URL, trimmed)
        }
    }

    fun isSourceRepoMirrorEnabled(): Boolean =
        store.getBoolean(KEY_SOURCE_REPO_MIRROR, false)

    fun setSourceRepoMirrorEnabled(enabled: Boolean) {
        store.putBoolean(KEY_SOURCE_REPO_MIRROR, enabled)
    }

    fun isAutoFallbackEnabled(): Boolean =
        store.getBoolean(KEY_AUTO_FALLBACK_ENABLED, true)

    fun setAutoFallbackEnabled(enabled: Boolean) {
        store.putBoolean(KEY_AUTO_FALLBACK_ENABLED, enabled)
    }

    fun isFullScreenCoverEnabled(): Boolean =
        store.getBoolean(KEY_FULL_SCREEN_COVER_ENABLED, false)

    fun setFullScreenCoverEnabled(enabled: Boolean) {
        store.putBoolean(KEY_FULL_SCREEN_COVER_ENABLED, enabled)
    }

    fun getScriptPriorityOrder(): List<String> = metaLock.withLock {
        readScriptOrderUnlocked()
    }

    fun setScriptPriorityOrder(order: List<String>) = metaLock.withLock {
        val cleaned = order.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        writeScriptOrderUnlocked(cleaned)
    }

    fun removeFromScriptPriorityOrder(scriptId: String) = metaLock.withLock {
        val current = readScriptOrderUnlocked()
        if (scriptId !in current) return@withLock
        writeScriptOrderUnlocked(current.filterNot { it == scriptId })
    }

    fun getAllTrackSourceBindings(): Map<String, TrackSourceBinding> = metaLock.withLock {
        readTrackBindingsUnlocked()
    }

    fun getTrackSourceBinding(trackKeySerialized: String): TrackSourceBinding? = metaLock.withLock {
        readTrackBindingsUnlocked()[trackKeySerialized]
    }

    fun putTrackSourceBinding(trackKeySerialized: String, binding: TrackSourceBinding) = metaLock.withLock {
        if (trackKeySerialized.isBlank() || binding.scriptId.isBlank()) return@withLock
        val updated = readTrackBindingsUnlocked().toMutableMap()
        updated[trackKeySerialized] = binding
        if (updated.size > MAX_TRACK_SOURCE_OVERRIDES) {
            val trimmed = updated.entries
                .sortedWith(compareByDescending<Map.Entry<String, TrackSourceBinding>> { it.value.updatedAtEpochMs }.thenBy { it.key })
                .take(MAX_TRACK_SOURCE_OVERRIDES)
                .associate { it.key to it.value }
            writeTrackBindingsUnlocked(trimmed)
        } else {
            writeTrackBindingsUnlocked(updated)
        }
    }

    fun removeTrackSourceBinding(trackKeySerialized: String) = metaLock.withLock {
        val current = readTrackBindingsUnlocked()
        if (trackKeySerialized !in current) return@withLock
        val updated = current.toMutableMap()
        updated.remove(trackKeySerialized)
        writeTrackBindingsUnlocked(updated)
    }

    fun removeTrackSourceBindingsForScript(scriptId: String) = metaLock.withLock {
        val current = readTrackBindingsUnlocked()
        if (current.values.none { it.scriptId == scriptId }) return@withLock
        val filtered = current.filterValues { it.scriptId != scriptId }
        writeTrackBindingsUnlocked(filtered)
    }

    private fun readScriptOrderUnlocked(): List<String> {
        val raw = store.getString(KEY_SCRIPT_ORDER_JSON) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun writeScriptOrderUnlocked(order: List<String>) {
        if (order.isEmpty()) {
            store.remove(KEY_SCRIPT_ORDER_JSON)
        } else {
            store.putString(KEY_SCRIPT_ORDER_JSON, json.encodeToString(order))
        }
    }

    private fun readTrackBindingsUnlocked(): Map<String, TrackSourceBinding> {
        val raw = store.getString(KEY_TRACK_SOURCE_OVERRIDES_JSON) ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, TrackSourceBinding>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun writeTrackBindingsUnlocked(map: Map<String, TrackSourceBinding>) {
        if (map.isEmpty()) {
            store.remove(KEY_TRACK_SOURCE_OVERRIDES_JSON)
        } else {
            store.putString(KEY_TRACK_SOURCE_OVERRIDES_JSON, json.encodeToString(map))
        }
    }

    private fun readScriptMetaUnlocked(): Map<String, LxScriptOriginMeta> {
        val raw = store.getString(KEY_SCRIPT_META_JSON) ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, LxScriptOriginMeta>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun writeScriptMetaUnlocked(map: Map<String, LxScriptOriginMeta>) {
        if (map.isEmpty()) {
            store.remove(KEY_SCRIPT_META_JSON)
        } else {
            store.putString(KEY_SCRIPT_META_JSON, json.encodeToString(map))
        }
    }

    companion object {
        const val KEY_PREFERRED_QUALITY: String = "music_preferred_quality"
        const val KEY_PLAY_MODE: String = "music_play_mode"
        const val KEY_ACTIVE_SCRIPT_ID: String = "music_active_script_id"
        const val KEY_SCRIPT_META_JSON: String = "music_script_meta_json"
        const val KEY_SOURCE_REPO_URL: String = "music_source_repo_url"
        const val KEY_SOURCE_REPO_MIRROR: String = "music_source_repo_mirror"
        const val KEY_SCRIPT_ORDER_JSON: String = "music_script_order_json"
        const val KEY_AUTO_FALLBACK_ENABLED: String = "music_auto_fallback_enabled"
        const val KEY_TRACK_SOURCE_OVERRIDES_JSON: String = "music_track_source_overrides_json"
        const val KEY_FULL_SCREEN_COVER_ENABLED: String = "music_full_screen_cover_enabled"

        const val MAX_TRACK_SOURCE_OVERRIDES: Int = 200

        val ALL_KEYS: Set<String> = setOf(
            KEY_PREFERRED_QUALITY,
            KEY_PLAY_MODE,
            KEY_ACTIVE_SCRIPT_ID,
            KEY_SCRIPT_META_JSON,
            KEY_SOURCE_REPO_URL,
            KEY_SOURCE_REPO_MIRROR,
            KEY_SCRIPT_ORDER_JSON,
            KEY_AUTO_FALLBACK_ENABLED,
            KEY_TRACK_SOURCE_OVERRIDES_JSON,
            KEY_FULL_SCREEN_COVER_ENABLED,
        )
    }
}
