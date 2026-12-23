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
import io.ktor.http.encodeURLParameter

class MgCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.MG

    private val mgHeaders = mapOf(
        "Referer" to "https://music.migu.cn/",
        "Channel" to "0146921",
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> {
        val url = "https://pd.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do?text=${query.encodeURLParameter()}&pageNo=1&pageSize=${limit.coerceIn(1, 50)}&searchSwitch=%7B%22song%22%3A1%7D"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val songs = root.obj("songResultData")?.arr("result").orEmpty()
        return songs.mapNotNull { it.asObj()?.let(::parseSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> {
        val url = "https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/queryPlaylist.do?pageNo=1&pageSize=${limit.coerceIn(1, 30)}"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val items = root.arr("playlist").ifEmpty { root.obj("data")?.arr("contentItemList").orEmpty() }
        return items.mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o.str("playListId").ifBlank { o.str("id") }.ifBlank { return@mapNotNull null }
            MusicDiscoverPlaylist(
                id = id,
                sourceCode = platform.code,
                name = o.str("playListName").ifBlank { o.str("title") },
                coverUrl = normalizeHttpsUrl(o.str("image")),
                author = o.str("createName"),
                playCountLabel = formatPlayCount(o.longVal("playCount")),
                trackCount = o.longVal("contentCount").toInt(),
            )
        }
    }

    override suspend fun fetchCharts(): List<MusicChartSummary> = DEFAULT_MG_CHARTS

    override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> {
        val url = "https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/querycontentbyId.do?columnId=${chartId.encodeURLParameter()}"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val contents = root.obj("columnInfo")?.arr("contents").orEmpty()
        return contents.take(limit.coerceIn(1, 100)).mapNotNull { el ->
            val info = el.asObj()?.obj("objectInfo") ?: return@mapNotNull null
            parseSong(info)
        }
    }

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail {
        val url = "https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/queryPlaylistInfo.do?playListId=${playlistId.encodeURLParameter()}"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val tracks = root.arr("contentList").mapNotNull { it.asObj()?.let(::parseSong) }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = root.str("playListName").ifBlank { "咪咕歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(root.str("image")),
            tracks = tracks,
        )
    }

    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val lyricUrl = track.extra["lyricUrl"].orEmpty()
        if (lyricUrl.startsWith("http")) {
            val lrc = CatalogJsonSupport.getText(httpClient, lyricUrl, mgHeaders)
            if (lrc.isNotBlank()) {
                return LrcParser.parse(syncedLrc = lrc, sourceLabel = "咪咕")
            }
        }
        val copyrightId = track.extra["copyrightId"].orEmpty().ifBlank { track.key.trackId }
        val url = "https://music.migu.cn/v3/api/music/audioPlayer/getLyric?copyrightId=${copyrightId.encodeURLParameter()}"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val lrc = root.str("lyric")
        if (lrc.isBlank()) return null
        return LrcParser.parse(syncedLrc = lrc, sourceLabel = "咪咕")
    }

    private fun parseSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val copyrightId = o.str("copyrightId").ifBlank { o.str("id") }.ifBlank { return null }
        val title = o.str("name").ifBlank { o.str("songName") }.ifBlank { return null }
        val singers = o.arr("singers")
            .mapNotNull { it.asObj()?.str("name")?.takeIf(String::isNotBlank) }
            .joinToString(" / ")
            .ifBlank { o.str("singer") }
        val albumObj = o.arr("albums").firstOrNull()?.asObj()
        val albumName = albumObj?.str("name").orEmpty().ifBlank { o.str("album") }
        val albumId = albumObj?.str("id").orEmpty().ifBlank { o.str("albumId") }
        val img = o.arr("imgItems").firstOrNull()?.asObj()?.str("img").orEmpty()
            .ifBlank { o.str("img") }
        val lyricUrl = o.str("lyricUrl")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, copyrightId),
            title = title,
            artist = singers,
            album = albumName,
            coverUrl = normalizeHttpsUrl(img),
            durationMs = o.longVal("duration") * 1000L,
            extra = buildMap {
                put("copyrightId", copyrightId)
                put("songmid", copyrightId)
                if (albumId.isNotEmpty()) put("albumId", albumId)
                if (lyricUrl.isNotEmpty()) put("lyricUrl", lyricUrl)
            },
        )
    }

    companion object {
        val DEFAULT_MG_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("27553319", "mg", "尖叫新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("27186466", "mg", "尖叫热歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("23189800", "mg", "咪咕音乐榜", updateFrequency = "每周更新"),
        )
    }
}
