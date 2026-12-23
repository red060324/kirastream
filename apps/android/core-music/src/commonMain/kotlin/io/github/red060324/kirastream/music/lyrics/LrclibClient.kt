package io.github.red060324.kirastream.music.lyrics

import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LrcParser
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.port.LyricsDiskCache
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class LrclibRecordDto(
    val id: Long = 0L,
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
)

class LrclibClient(
    private val httpClient: HttpClient,
    private val appVersion: String = "1.6.0",
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    val userAgent: String
        get() = "kirastream/kirastream-desktop/$appVersion (https://github.com/red060324/kirastream)"

    suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val cleanTitle = track.title.trim()
        val cleanArtist = track.artist.trim()
        if (cleanTitle.isEmpty()) return null
        val durationSec = (track.durationMs / 1000L).takeIf { it > 0L }

        val exact = tryGetExact(cleanTitle, cleanArtist, track.album.trim(), durationSec)
        if (exact != null) return toDocument(exact)

        val candidates = trySearch(cleanTitle, cleanArtist)
        if (candidates.isEmpty()) return null
        val best = pickBestMatch(candidates, durationSec) ?: return null
        return toDocument(best)
    }

    private suspend fun tryGetExact(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Long?,
    ): LrclibRecordDto? {
        return try {
            val response = httpClient.get("$baseUrl/api/get") {
                header(HttpHeaders.UserAgent, userAgent)
                parameter("track_name", trackName)
                if (artistName.isNotEmpty()) parameter("artist_name", artistName)
                if (albumName.isNotEmpty()) parameter("album_name", albumName)
                if (durationSec != null) parameter("duration", durationSec)
            }
            if (response.status.value != 200) return null
            json.decodeFromString<LrclibRecordDto>(response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun trySearch(
        trackName: String,
        artistName: String,
    ): List<LrclibRecordDto> {
        return try {
            val response = httpClient.get("$baseUrl/api/search") {
                header(HttpHeaders.UserAgent, userAgent)
                parameter("track_name", trackName)
                if (artistName.isNotEmpty()) parameter("artist_name", artistName)
            }
            if (response.status.value != 200) return emptyList()
            json.decodeFromString<List<LrclibRecordDto>>(response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun pickBestMatch(
        candidates: List<LrclibRecordDto>,
        targetDurationSec: Long?,
    ): LrclibRecordDto? {
        if (candidates.isEmpty()) return null
        val filtered = if (targetDurationSec != null) {
            val withinTol = candidates.filter { dto ->
                val d = dto.duration ?: return@filter false
                abs(d - targetDurationSec.toDouble()) <= DURATION_TOLERANCE_SEC
            }
            withinTol.ifEmpty { candidates }
        } else {
            candidates
        }
        return filtered.firstOrNull { !it.syncedLyrics.isNullOrBlank() }
            ?: filtered.firstOrNull { it.instrumental }
            ?: filtered.firstOrNull { !it.plainLyrics.isNullOrBlank() }
            ?: filtered.firstOrNull()
    }

    private fun toDocument(dto: LrclibRecordDto): LyricsDocument =
        LrcParser.parse(
            syncedLrc = dto.syncedLyrics,
            plainFallback = dto.plainLyrics,
            isInstrumental = dto.instrumental,
            sourceLabel = "LRCLIB",
        )

    companion object {
        const val DEFAULT_BASE_URL: String = "https://lrclib.net"
        const val DURATION_TOLERANCE_SEC: Double = 8.0
    }
}

class MusicLyricsRepository(
    private val lrclibClient: LrclibClient,
    private val platformLyricsLookup: suspend (AudioTrack) -> LyricsDocument?,
    private val diskCache: LyricsDiskCache? = null,
) {
    suspend fun loadLyrics(track: AudioTrack): LyricsDocument? {
        val cacheKey = track.key.serialized
        diskCache?.read(cacheKey)?.let { cached ->
            if (cached.hasSyncedLines || cached.isInstrumental || !cached.plainText.isNullOrBlank()) {
                return cached
            }
        }

        val platformDoc = try {
            platformLyricsLookup(track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (platformDoc != null && (platformDoc.hasSyncedLines || platformDoc.isInstrumental)) {
            diskCache?.write(cacheKey, platformDoc)
            return platformDoc
        }

        val lrclibDoc = try {
            lrclibClient.fetchLyrics(track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val finalDoc = lrclibDoc ?: platformDoc
        if (finalDoc != null) {
            diskCache?.write(cacheKey, finalDoc)
        }
        return finalDoc
    }
}
