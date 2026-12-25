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
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.encodeURLParameter
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class KgCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.KG

    private val kgHeaders = mapOf(
        "Referer" to "https://www.kugou.com/",
    )

    private val kgMobileHeaders = mapOf(
        "Referer" to "https://m.kugou.com/",
        HttpHeaders.UserAgent to MOBILE_UA,
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query, limit, 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val safeLimit = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)
        val url = "https://songsearch.kugou.com/song_search_v2?keyword=${query.encodeURLParameter()}&page=$safePage&pagesize=$safeLimit&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&privilege_filter=0"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kgHeaders)
        val lists = root.obj("data")?.arr("lists").orEmpty()
        return lists.mapNotNull { it.asObj()?.let(::parseSearchSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit, 1)

    override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
        val safeLimit = limit.coerceIn(1, 30)
        val safePage = page.coerceAtLeast(1)
        val url = "https://m.kugou.com/plist/index?json=true&page=$safePage"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kgMobileHeaders)
        if ("status" in root && root.str("status") != "1") invalidDiscover()
        val list = root.obj("plist")?.obj("list").discoverArray("info")
        return list.take(safeLimit).map { el ->
            val o = el.asObj() ?: invalidDiscover()
            val id = o.str("specialid").ifBlank { invalidDiscover() }
            MusicDiscoverPlaylist(
                id = id,
                sourceCode = platform.code,
                name = o.str("specialname"),
                coverUrl = normalizeHttpsUrl(o.str("imgurl").replace("{size}", "400")),
                author = o.str("username"),
                playCountLabel = formatPlayCount(o.longVal("playcount")),
                trackCount = o.longVal("songcount").toInt(),
            )
        }
    }

    override suspend fun fetchCharts(): List<MusicChartSummary> = DEFAULT_KG_CHARTS

    override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> {
        val url = "https://m.kugou.com/rank/info/?rankid=${chartId.encodeURLParameter()}&page=1&json=true"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kgMobileHeaders)
        val list = root.obj("songs")?.arr("list").orEmpty()
        return list.take(limit.coerceIn(1, 100)).mapNotNull { it.asObj()?.let(::parseMobileSong) }
    }

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail {
        val url = "https://m.kugou.com/plist/list/${playlistId.encodeURLParameter()}/?json=true"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kgMobileHeaders)
        val info = root.obj("info")?.obj("list")
        val songs = root.obj("list")?.obj("list")?.arr("info").orEmpty()
            .mapNotNull { it.asObj()?.let(::parseMobileSong) }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = info?.str("specialname").orEmpty().ifBlank { "酷狗歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(info?.str("imgurl").orEmpty().replace("{size}", "400")),
            tracks = songs,
        )
    }

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val hash = track.extra["hash"].orEmpty().ifBlank { track.key.trackId }
        val searchUrl = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${track.title.encodeURLParameter()}&duration=${track.durationMs}&hash=${hash.encodeURLParameter()}"
        val searchRoot = CatalogJsonSupport.getJsonObject(httpClient, searchUrl, kgHeaders)
        val candidate = searchRoot.arr("candidates").firstOrNull()?.asObj() ?: return null
        val id = candidate.str("id")
        val accessKey = candidate.str("accesskey")
        if (id.isBlank() || accessKey.isBlank()) return null
        val dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id=${id.encodeURLParameter()}&accesskey=${accessKey.encodeURLParameter()}&fmt=lrc&charset=utf8"
        val dlRoot = CatalogJsonSupport.getJsonObject(httpClient, dlUrl, kgHeaders)
        val b64 = dlRoot.str("content")
        if (b64.isBlank()) return null
        val lrc = runCatching { Base64.decode(b64).decodeToString() }.getOrNull().orEmpty()
        return LrcParser.parse(syncedLrc = lrc, sourceLabel = "酷狗")
    }

    private fun parseSearchSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val hash = validHash(o.str("FileHash")) ?: validHash(o.str("SQFileHash")) ?: return null
        val hqHash = validHash(o.str("HQFileHash"))
        val sqHash = validHash(o.str("SQFileHash"))
        val resHash = validHash(o.str("ResFileHash"))
        val title = o.str("SongName").replace("<em>", "").replace("</em>", "").ifBlank { return null }
        val artist = o.str("SingerName").replace("<em>", "").replace("</em>", "")
        val album = o.str("AlbumName").replace("<em>", "").replace("</em>", "")
        val albumId = o.str("AlbumID")
        val durationSec = o.longVal("Duration")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, hash),
            title = title,
            artist = artist,
            album = album,
            coverUrl = normalizeHttpsUrl(o.str("Image").replace("{size}", "400")),
            durationMs = durationSec * 1000L,
            extra = buildMap {
                put("hash", hash)
                put("songmid", hash)
                if (hqHash != null) put("hqHash", hqHash)
                if (sqHash != null) put("sqHash", sqHash)
                if (resHash != null) put("resHash", resHash)
                if (albumId.isNotEmpty()) put("albumId", albumId)
            },
        )
    }

    private fun parseMobileSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val hash = validHash(o.str("hash")) ?: return null
        val filename = o.str("filename")
        val parts = filename.split(" - ", limit = 2)
        val artist = if (parts.size == 2) parts[0].trim() else ""
        val title = if (parts.size == 2) parts[1].trim() else filename.ifBlank { return null }
        val albumId = o.str("album_id")
        val durationSec = o.longVal("duration")
        val unionCover = o.obj("trans_param")?.str("union_cover").orEmpty()
        val coverUrl = if (unionCover.isNotBlank()) {
            normalizeHttpsUrl(unionCover.replace("{size}", "400"))
        } else {
            ""
        }
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, hash),
            title = title,
            artist = artist,
            album = o.str("remark"),
            coverUrl = coverUrl,
            durationMs = durationSec * 1000L,
            extra = buildMap {
                put("hash", hash)
                put("songmid", hash)
                if (albumId.isNotEmpty()) put("albumId", albumId)
            },
        )
    }

    private fun validHash(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        if (clean.all { it == '0' }) return null
        return clean
    }

    companion object {
        const val MOBILE_UA: String =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        val DEFAULT_KG_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("6666", "kg", "酷狗飙升榜", updateFrequency = "每天更新"),
            MusicChartSummary("8888", "kg", "酷狗 TOP500", updateFrequency = "每天更新"),
            MusicChartSummary("59703", "kg", "蜂鸟流行榜", updateFrequency = "每周更新"),
        )
    }
}
