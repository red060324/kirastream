package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.arr
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.discoverArray
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.invalidDiscover
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.asObj
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.formatPlayCount
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.longVal
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.normalizeHttpsUrl
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.obj
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.str
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LrcParser
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.domain.MusicDomainException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.encodeURLParameter

class WyCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.WY

    private val wyHeaders = mapOf(
        "Referer" to "https://music.163.com/",
        "Origin" to "https://music.163.com",
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query, limit, 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val safeLimit = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)
        val offset = (safePage - 1) * safeLimit
        val form = "s=${query.encodeURLParameter()}&type=1&offset=$offset&limit=$safeLimit"
        val root = CatalogJsonSupport.postJsonObject(
            client = httpClient,
            url = "https://music.163.com/api/cloudsearch/pc",
            body = form,
            headers = wyHeaders,
            contentTypeValue = ContentType.Application.FormUrlEncoded,
        )
        val songs = root.obj("result")?.arr("songs").orEmpty()
        return songs.mapNotNull { it.asObj()?.let(::parseSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit, 1)

    override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
        val safeLimit = limit.coerceIn(1, 30)
        val safePage = page.coerceAtLeast(1)
        val offset = (safePage - 1) * safeLimit
        val url = "https://music.163.com/api/playlist/list?cat=%E5%85%A8%E9%83%A8&order=hot&limit=$safeLimit&offset=$offset"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, wyHeaders)
        if ("code" in root && root.str("code") != "200") invalidDiscover()
        return root.discoverArray("playlists").map { el ->
            val o = el.asObj() ?: invalidDiscover()
            val id = o.str("id").ifBlank { invalidDiscover() }
            MusicDiscoverPlaylist(
                id = id,
                sourceCode = platform.code,
                name = o.str("name"),
                coverUrl = normalizeHttpsUrl(o.str("coverImgUrl")),
                author = o.obj("creator")?.str("nickname").orEmpty(),
                playCountLabel = formatPlayCount(o.longVal("playCount")),
                trackCount = o.longVal("trackCount").toInt(),
                description = o.str("description"),
            )
        }
    }

    override suspend fun fetchCharts(): List<MusicChartSummary> {
        val root = CatalogJsonSupport.getJsonObject(
            client = httpClient,
            url = "https://music.163.com/api/toplist",
            headers = wyHeaders,
        )
        val list = root.arr("list").mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o.str("id").ifBlank { return@mapNotNull null }
            MusicChartSummary(
                id = id,
                sourceCode = platform.code,
                name = o.str("name"),
                coverUrl = normalizeHttpsUrl(o.str("coverImgUrl")),
                updateFrequency = o.str("updateFrequency"),
            )
        }
        return list.ifEmpty { DEFAULT_WY_CHARTS }
    }

    override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> =
        fetchPlaylistSample(chartId, limit)

    override suspend fun fetchPlaylistSample(playlistId: String, limit: Int): List<AudioTrack> =
        loadPlaylist(playlistId, limit.coerceIn(1, PAGE_SIZE)).tracks

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail =
        loadPlaylist(playlistId, sampleLimit = null)

    private suspend fun loadPlaylist(playlistId: String, sampleLimit: Int?): ExternalPlaylistDetail {
        val url = "https://music.163.com/api/v6/playlist/detail?id=${playlistId.encodeURLParameter()}&n=${sampleLimit ?: PAGE_SIZE}"
        var root = CatalogJsonSupport.getJsonObject(httpClient, url, wyHeaders)
        fun playlist() = root.obj("playlist") ?: root.obj("result") ?: root
        val first = playlist()
        val total = first.str("trackCount").toIntOrNull()
        val ids = linkedSetOf<String>()
        val songs = mutableMapOf<String, AudioTrack>()
        var status = PlaylistCompleteness.COMPLETE
        var offset = 0

        fun collectSongs(page: JsonArray, requested: List<String>? = null) {
            for (item in page) {
                val song = item.asObj()?.let(::parseSong) ?: continue
                val id = song.key.trackId
                if (requested == null || id in requested) songs.getOrPut(id) { song }
            }
        }

        try {
            while (true) {
                val page = playlist()
                if ("code" in root && root.str("code") != "200") {
                    status = if (root.str("code") in setOf("401", "403", "502")) {
                        PlaylistCompleteness.RESTRICTED
                    } else PlaylistCompleteness.INCOMPLETE
                    break
                }
                if (("id" in page && page.str("id") != playlistId) ||
                    ("trackCount" in page && page.str("trackCount").toIntOrNull() != total)
                ) {
                    status = PlaylistCompleteness.INCOMPLETE
                    break
                }
                if (("tracks" !in page && "trackIds" !in page) ||
                    ("tracks" in page && page["tracks"] !is JsonArray) ||
                    ("trackIds" in page && page["trackIds"] !is JsonArray)
                ) {
                    status = PlaylistCompleteness.INCOMPLETE
                    break
                }
                val previousSize = ids.size
                val tracks = page.arr("tracks")
                collectSongs(tracks)
                val ordered = page.arr("trackIds").ifEmpty { tracks }
                for (entry in ordered) {
                    val id = entry.asObj()?.str("id")
                    if (id?.toLongOrNull() == null) status = PlaylistCompleteness.INCOMPLETE
                    else ids.add(id)
                    if (ids.size == sampleLimit) break
                }
                offset += ordered.size
                if (sampleLimit != null) break
                val flags = listOf(root, page).filter { "more" in it }.map { it.str("more") }
                if (flags.any { it != "true" && it != "false" } || flags.distinct().size > 1) {
                    status = PlaylistCompleteness.INCOMPLETE
                    break
                }
                val more = flags.firstOrNull() == "true"
                if (ids.size == total) {
                    if (more) status = PlaylistCompleteness.INCOMPLETE
                    break
                }
                if (!more || ids.size == previousSize || total == null || ids.size > total || offset >= MAX_ENTRIES) {
                    status = PlaylistCompleteness.INCOMPLETE
                    break
                }
                root = CatalogJsonSupport.getJsonObject(httpClient, "$url&offset=$offset", wyHeaders)
            }

            // Only request identifiers actually advertised by the playlist, in bounded serial batches.
            for (batch in ids.filterNot(songs::containsKey).chunked(PAGE_SIZE)) {
                val query = batch.joinToString(",", "[", "]").encodeURLParameter()
                val response = CatalogJsonSupport.getJsonObject(
                    httpClient, "https://music.163.com/api/song/detail?ids=$query", wyHeaders,
                )
                if ("code" in response && response.str("code") != "200" || response["songs"] !is JsonArray) {
                    status = if (response.str("code") in setOf("401", "403")) {
                        PlaylistCompleteness.RESTRICTED
                    } else PlaylistCompleteness.INCOMPLETE
                    break
                }
                collectSongs(response.arr("songs"), batch)
                if (!songs.keys.containsAll(batch) && status == PlaylistCompleteness.COMPLETE) {
                    status = PlaylistCompleteness.RESTRICTED
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: MusicDomainException) {
            status = PlaylistCompleteness.INCOMPLETE
        }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = first.str("name").ifBlank { "网易云歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(first.str("coverImgUrl")),
            tracks = ids.mapNotNull(songs::get),
            completeness = status,
        )
    }

    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val id = track.key.trackId
        val url = "https://music.163.com/api/song/lyric?id=${id.encodeURLParameter()}&lv=-1&tv=-1"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, wyHeaders)
        val lrc = root.obj("lrc")?.str("lyric").orEmpty()
        val tlyric = root.obj("tlyric")?.str("lyric").orEmpty()
        if (lrc.isBlank()) return null
        return LrcParser.parse(
            syncedLrc = lrc,
            translatedLrc = tlyric.takeIf { it.isNotBlank() },
            sourceLabel = "网易云",
        )
    }

    private fun parseSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val id = o.str("id").ifBlank { return null }
        val title = o.str("name").ifBlank { return null }
        val artists = (o.arr("ar").ifEmpty { o.arr("artists") })
            .mapNotNull { it.asObj()?.str("name")?.takeIf(String::isNotBlank) }
            .joinToString(" / ")
        val albumObj = o.obj("al") ?: o.obj("album")
        val albumName = albumObj?.str("name").orEmpty()
        val albumId = albumObj?.str("id").orEmpty()
        val coverUrl = normalizeHttpsUrl(albumObj?.str("picUrl").orEmpty())
        val durationMs = o.longVal("dt").takeIf { it > 0L } ?: o.longVal("duration")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, id),
            title = title,
            artist = artists,
            album = albumName,
            coverUrl = coverUrl,
            durationMs = durationMs,
            extra = buildMap {
                put("songmid", id)
                if (albumId.isNotEmpty()) put("albumId", albumId)
            },
        )
    }

    companion object {
        private const val PAGE_SIZE = 100
        private const val MAX_ENTRIES = 100_000
        val DEFAULT_WY_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("19723756", "wy", "飙升榜", updateFrequency = "每天更新"),
            MusicChartSummary("3779629", "wy", "新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("3778678", "wy", "热歌榜", updateFrequency = "每周四更新"),
            MusicChartSummary("71385702", "wy", "ACG 音乐榜", updateFrequency = "每周四更新"),
        )
    }
}
