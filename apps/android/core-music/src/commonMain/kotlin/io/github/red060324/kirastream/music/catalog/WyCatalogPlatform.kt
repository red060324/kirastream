package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.arr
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

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
        val form = "s=${query.encodeURLParameter()}&type=1&offset=0&limit=${limit.coerceIn(1, 50)}"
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

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> {
        val url = "https://music.163.com/api/playlist/list?cat=%E5%85%A8%E9%83%A8&order=hot&limit=${limit.coerceIn(1, 30)}&offset=0"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, wyHeaders)
        return root.arr("playlists").mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o.str("id").ifBlank { return@mapNotNull null }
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
        fetchPlaylistDetail(chartId).tracks.take(limit.coerceIn(1, 100))

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail {
        val url = "https://music.163.com/api/v6/playlist/detail?id=${playlistId.encodeURLParameter()}&n=100"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, wyHeaders)
        val pl = root.obj("playlist") ?: root.obj("result") ?: root
        val tracks = pl.arr("tracks").mapNotNull { it.asObj()?.let(::parseSong) }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = pl.str("name").ifBlank { "网易云歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(pl.str("coverImgUrl")),
            tracks = tracks,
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
        val DEFAULT_WY_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("19723756", "wy", "飙升榜", updateFrequency = "每天更新"),
            MusicChartSummary("3779629", "wy", "新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("3778678", "wy", "热歌榜", updateFrequency = "每周四更新"),
            MusicChartSummary("71385702", "wy", "ACG 音乐榜", updateFrequency = "每周四更新"),
        )
    }
}
