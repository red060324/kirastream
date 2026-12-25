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
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray

class KwCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.KW

    private val kwHeaders = mapOf(
        "Referer" to "https://www.kuwo.cn/",
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query, limit, 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val safeLimit = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)
        val pn = safePage - 1
        val url = "https://search.kuwo.cn/r.s?client=kt&all=${query.encodeURLParameter()}&pn=$pn&rn=$safeLimit&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kwHeaders)
        return root.arr("abslist").mapNotNull { it.asObj()?.let(::parseAbsSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit, 1)

    override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
        val safeLimit = limit.coerceIn(1, 30)
        val safePage = page.coerceAtLeast(1)
        val url = "https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList?loginUid=0&loginSid=0&appUid=76039576&pn=$safePage&rn=$safeLimit&order=hot"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kwHeaders)
        if ("code" in root && root.str("code") !in setOf("0", "200")) invalidDiscover()
        return root.obj("data").discoverArray("data").map { el ->
            val o = el.asObj() ?: invalidDiscover()
            val id = o.str("id").ifBlank { invalidDiscover() }
            MusicDiscoverPlaylist(
                id = id,
                sourceCode = platform.code,
                name = o.str("name"),
                coverUrl = normalizeHttpsUrl(o.str("img")),
                author = o.str("uname"),
                playCountLabel = formatPlayCount(o.longVal("listencnt")),
                trackCount = o.longVal("total").toInt(),
            )
        }
    }

    override suspend fun fetchCharts(): List<MusicChartSummary> = DEFAULT_KW_CHARTS

    override suspend fun fetchChartTracks(chartId: String, limit: Int): List<AudioTrack> {
        val url = "https://kbangserver.kuwo.cn/ksong.s?from=pc&fmt=json&pn=0&rn=${limit.coerceIn(1, 100)}&type=bang&data=content&id=${chartId.encodeURLParameter()}&show_copyright_off=0&pcmp4=1&isbang=1"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kwHeaders)
        return root.arr("musiclist").mapNotNull { it.asObj()?.let(::parseMusicListSong) }
    }

    override suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail {
        val url = "https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=${playlistId.encodeURLParameter()}&pn=0&rn=100&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=MUSIC_9.0.5.0_W1&newver=1"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, kwHeaders)
        val tracks = root.arr("musiclist").mapNotNull { it.asObj()?.let(::parseMusicListSong) }
        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = root.str("title").ifBlank { "酷我歌单 $playlistId" },
            coverUrl = normalizeHttpsUrl(root.str("pic")),
            tracks = tracks,
        )
    }

    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val rid = track.key.trackId
        val encodedRid = rid.encodeURLParameter()
        val primaryList = try {
            val primaryUrl = "https://kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=$encodedRid&httpsStatus=1"
            CatalogJsonSupport.getJsonObject(httpClient, primaryUrl, kwHeaders)
                .obj("data")?.arr("lrclist").orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            JsonArray(emptyList())
        }
        val lrcList = if (primaryList.isNotEmpty()) {
            primaryList
        } else {
            val fallbackUrl = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=$encodedRid"
            CatalogJsonSupport.getJsonObject(httpClient, fallbackUrl, kwHeaders)
                .obj("data")?.arr("lrclist").orEmpty()
        }
        if (lrcList.isEmpty()) return null
        val formatted = buildString {
            for (el in lrcList) {
                val o = el.asObj() ?: continue
                val sec = o.str("time").toDoubleOrNull() ?: continue
                val text = o.str("lineLyric").trim()
                if (text.isEmpty()) continue
                val totalMs = (sec * 1000.0).toLong().coerceAtLeast(0L)
                val min = totalMs / 60_000L
                val s = (totalMs % 60_000L) / 1000L
                val ms = totalMs % 1000L
                append('[')
                append(min.toString().padStart(2, '0'))
                append(':')
                append(s.toString().padStart(2, '0'))
                append('.')
                append(ms.toString().padStart(3, '0'))
                append(']')
                appendLine(text)
            }
        }
        return LrcParser.parse(syncedLrc = formatted, sourceLabel = "酷我")
    }

    private fun parseAbsSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val rid = o.str("MUSICRID").removePrefix("MUSIC_").ifBlank { return null }
        val title = o.str("SONGNAME").ifBlank { o.str("NAME") }.ifBlank { return null }
        val artist = o.str("ARTIST").replace("&", " / ")
        val album = o.str("ALBUM")
        val albumId = o.str("ALBUMID")
        val pic = o.str("hts_MVPIC").ifBlank { o.str("web_albumpic_short") }
        val coverUrl = when {
            pic.startsWith("http") -> normalizeHttpsUrl(pic)
            pic.isNotBlank() -> "https://img4.kuwo.cn/star/albumcover/$pic"
            else -> ""
        }
        val durationSec = o.longVal("DURATION")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, rid),
            title = title,
            artist = artist,
            album = album,
            coverUrl = coverUrl,
            durationMs = durationSec * 1000L,
            extra = buildMap {
                put("songmid", rid)
                if (albumId.isNotEmpty()) put("albumId", albumId)
            },
        )
    }

    private fun parseMusicListSong(o: kotlinx.serialization.json.JsonObject): AudioTrack? {
        val rid = o.str("id").removePrefix("MUSIC_").ifBlank { return null }
        val title = o.str("name").ifBlank { return null }
        val artist = o.str("artist").replace("&", " / ")
        val album = o.str("album")
        val albumId = o.str("albumid")
        val durationSec = o.longVal("duration")
        return AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, platform.code, rid),
            title = title,
            artist = artist,
            album = album,
            coverUrl = normalizeHttpsUrl(o.str("pic")),
            durationMs = durationSec * 1000L,
            extra = buildMap {
                put("songmid", rid)
                if (albumId.isNotEmpty()) put("albumId", albumId)
            },
        )
    }

    companion object {
        val DEFAULT_KW_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("93", "kw", "酷我飙升榜", updateFrequency = "每天更新"),
            MusicChartSummary("17", "kw", "酷我新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("16", "kw", "酷我热歌榜", updateFrequency = "每天更新"),
        )
    }
}
