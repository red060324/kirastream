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
import io.ktor.http.encodeURLParameter
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class TxCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.TX

    private val txHeaders = mapOf(
        "Referer" to "https://y.qq.com/",
        "Origin" to "https://y.qq.com",
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query, limit, 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val safeLimit = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", "19")
                put("cv", "1859")
                put("uin", "0")
            })
            put("req", buildJsonObject {
                put("method", "DoSearchForQQMusicDesktop")
                put("module", "music.search.SearchCgiService")
                put("param", buildJsonObject {
                    put("grp", 1)
                    put("num_per_page", safeLimit)
                    put("page_num", safePage)
                    put("query", query)
                    put("search_type", 0)
                })
            })
        }.toString()
        val root = CatalogJsonSupport.postJsonObject(
            client = httpClient,
            url = "https://u.y.qq.com/cgi-bin/musicu.fcg",
            body = payload,
            headers = txHeaders,
        )
        val list = root.obj("req")?.obj("data")?.obj("body")?.obj("song")?.arr("list").orEmpty()
        return list.mapNotNull { it.asObj()?.let(::parseSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit, 1)

    override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
        val safeLimit = limit.coerceIn(1, 30)
        val safePage = page.coerceAtLeast(1)
        val sin = (safePage - 1) * safeLimit
        val payload = buildJsonObject {
            put("comm", buildJsonObject { put("cv", 1602); put("ct", 20) })
            put("playlist", buildJsonObject {
                put("method", "get_playlist_by_tag")
                put("module", "playlist.PlayListPlazaServer")
                put("param", buildJsonObject {
                    put("id", 10000000)
                    put("sin", sin)
                    put("size", safeLimit)
                    put("order", 5)
                    put("is_parent", 0)
                })
            })
        }.toString()
        val root = CatalogJsonSupport.postJsonObject(
            client = httpClient,
            url = "https://u.y.qq.com/cgi-bin/musicu.fcg",
            body = payload,
            headers = txHeaders,
        )
        if (listOfNotNull(root, root.obj("playlist")).any { "code" in it && it.str("code") != "0" }) invalidDiscover()
        val list = root.obj("playlist")?.obj("data").discoverArray("v_playlist")
        return list.map { el ->
            val o = el.asObj() ?: invalidDiscover()
            val tid = o.str("tid").ifBlank { invalidDiscover() }
            MusicDiscoverPlaylist(
                id = tid,
                sourceCode = platform.code,
                name = o.str("title"),
                coverUrl = normalizeHttpsUrl(o.str("cover_url_medium").ifBlank { o.str("cover_url_small") }),
                author = o.obj("creator_info")?.str("nick").orEmpty(),
                playCountLabel = formatPlayCount(o.longVal("access_num")),
                trackCount = o.longVal("song_num").toInt(),
            )
        }
    }

    override suspend fun fetchCharts(): List<MusicChartSummary> = DEFAULT_TX_CHARTS

    override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> {
        val topId = chartId.toIntOrNull() ?: 26
        val payload = buildJsonObject {
            put("comm", buildJsonObject { put("cv", 1602); put("ct", 20) })
            put("toplist", buildJsonObject {
                put("module", "musicToplist.ToplistInfoServer")
                put("method", "GetDetail")
                put("param", buildJsonObject {
                    put("topid", topId)
                    put("num", limit.coerceIn(1, 100))
                    put("offset", 0)
                })
            })
        }.toString()
        val root = CatalogJsonSupport.postJsonObject(
            client = httpClient,
            url = "https://u.y.qq.com/cgi-bin/musicu.fcg",
            body = payload,
            headers = txHeaders,
        )
        val songs = root.obj("toplist")?.obj("data")?.arr("songInfoList").orEmpty()
        return songs.mapNotNull { it.asObj()?.let(::parseSong) }
    }

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail {
        val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&disstid=${playlistId.encodeURLParameter()}&format=json"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, txHeaders)
        val cd = root.arr("cdlist").firstOrNull()?.asObj() ?: root
        val songs = cd.arr("songlist").mapNotNull { it.asObj()?.let(::parseSong) }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = cd.str("dissname").ifBlank { "QQ音乐歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(cd.str("logo")),
            tracks = songs,
        )
    }

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val songmid = track.extra["songmid"].orEmpty().ifBlank { track.key.trackId }
        val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${songmid.encodeURLParameter()}&format=json&nobase64=0"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, txHeaders)
        val lyricB64 = root.str("lyric")
        if (lyricB64.isBlank()) return null
        val mainLrc = runCatching { Base64.decode(lyricB64).decodeToString() }.getOrNull().orEmpty()
        val transB64 = root.str("trans")
        val transLrc = if (transB64.isNotBlank()) {
            runCatching { Base64.decode(transB64).decodeToString() }.getOrNull()
        } else {
            null
        }
        return LrcParser.parse(syncedLrc = mainLrc, translatedLrc = transLrc, sourceLabel = "QQ音乐")
    }

    private fun parseSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val mid = o.str("mid").ifBlank { o.str("songmid") }.ifBlank { return null }
        val title = o.str("name").ifBlank { o.str("songname") }.ifBlank { return null }
        val singers = o.arr("singer")
            .mapNotNull { it.asObj()?.str("name")?.takeIf(String::isNotBlank) }
            .joinToString(" / ")
        val albumObj = o.obj("album")
        val albumMid = albumObj?.str("mid").orEmpty().ifBlank { o.str("albummid") }
        val albumName = albumObj?.str("name").orEmpty().ifBlank { o.str("albumname") }
        val mediaMid = o.obj("file")?.str("media_mid").orEmpty()
            .ifBlank { o.str("strMediaMid") }
            .ifBlank { mid }
        val coverUrl = if (albumMid.isNotEmpty()) {
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg"
        } else {
            ""
        }
        val durationSec = o.longVal("interval")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, mid),
            title = title,
            artist = singers,
            album = albumName,
            coverUrl = coverUrl,
            durationMs = durationSec * 1000L,
            extra = buildMap {
                put("songmid", mid)
                put("strMediaMid", mediaMid)
                if (albumMid.isNotEmpty()) put("albumMid", albumMid)
            },
        )
    }

    companion object {
        val DEFAULT_TX_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("62", "tx", "飙升榜", updateFrequency = "每天更新"),
            MusicChartSummary("26", "tx", "热歌榜", updateFrequency = "每周四更新"),
            MusicChartSummary("27", "tx", "新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("72", "tx", "动漫音乐榜", updateFrequency = "每周更新"),
        )
    }
}
