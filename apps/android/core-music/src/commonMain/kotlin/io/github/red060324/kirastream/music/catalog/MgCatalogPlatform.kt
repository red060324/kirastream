package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.arr
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.discoverArray
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.invalidDiscover
import io.github.red060324.kirastream.music.catalog.CatalogJsonSupport.asObj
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
import kotlinx.serialization.json.JsonObject

class MgCatalogPlatform(
    private val httpClient: HttpClient,
) : MusicCatalogPlatform {
    override val platform: MusicPlatform = MusicPlatform.MG

    private val mgHeaders = mapOf(
        "Referer" to "https://music.migu.cn/",
        "Channel" to "0146921",
    )

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query, limit, 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val safeLimit = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)
        val url = "https://pd.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do?text=${query.encodeURLParameter()}&pageNo=$safePage&pageSize=$safeLimit&searchSwitch=%7B%22song%22%3A1%7D"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        val songs = root.obj("songResultData")?.arr("result").orEmpty()
        return songs.mapNotNull { it.asObj()?.let(::parseSong) }
    }

    override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit, 1)

    override suspend fun fetchDiscoverPlaylists(limit: Int, page: Int): List<MusicDiscoverPlaylist> {
        val safeLimit = limit.coerceIn(1, 30)
        val safePage = page.coerceAtLeast(1)
        val url = "https://app.c.nf.migu.cn/pc/bmw/page-data/playlist-square-recommend/v1.0?templateVersion=2&pageNo=1"
        val root = CatalogJsonSupport.getJsonObject(httpClient, url, mgHeaders)
        if ("code" in root && root.str("code") !in setOf("000000", "0", "200")) invalidDiscover()
        val topContents = root.obj("data").discoverArray("contents")
        val seenIds = linkedSetOf<String>()
        val collected = mutableListOf<MusicDiscoverPlaylist>()
        collectDiscoverItems(topContents, depth = 0, maxItems = MAX_DISCOVER_POOL, seenIds = seenIds, out = collected)
        if (topContents.isNotEmpty() && collected.isEmpty()) invalidDiscover()
        val fromIndex = (safePage - 1) * safeLimit
        if (fromIndex >= collected.size) return emptyList()
        return collected.subList(fromIndex, minOf(fromIndex + safeLimit, collected.size)).toList()
    }

    private fun collectDiscoverItems(
        nodes: JsonArray,
        depth: Int,
        maxItems: Int,
        seenIds: MutableSet<String>,
        out: MutableList<MusicDiscoverPlaylist>,
    ) {
        if (depth > MAX_DISCOVER_DEPTH || out.size >= maxItems) return
        for (el in nodes) {
            if (out.size >= maxItems) break
            val o = el.asObj() ?: continue
            val children = o["contents"] as? JsonArray
            if (children != null && children.isNotEmpty()) {
                collectDiscoverItems(children, depth + 1, maxItems, seenIds, out)
                continue
            }
            if (o.str("resType") != "2021") continue
            val id = o.str("resId").ifBlank { o.str("playListId") }
            if (id.isBlank()) continue
            if (!seenIds.add(id)) continue
            val name = o.str("txt").ifBlank { o.str("playListName") }.ifBlank { o.str("title") }
            if (name.isBlank()) continue
            out += MusicDiscoverPlaylist(
                id = id,
                sourceCode = platform.code,
                name = name,
                coverUrl = normalizeHttpsUrl(o.str("img").ifBlank { o.str("image") }),
                author = o.obj("logEvent")?.str("boxName").orEmpty(),
                description = o.str("txt2"),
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
        val encodedId = playlistId.encodeURLParameter()
        val page1Url = "https://app.c.nf.migu.cn/MIGUM3.0/resource/playlist/song/v2.0?pageNo=1&pageSize=$PLAYLIST_PAGE_SIZE&playlistId=$encodedId"
        val page1Root = CatalogJsonSupport.getJsonObject(httpClient, page1Url, mgHeaders)
        val page1Data = page1Root.obj("data") ?: page1Root
        val totalCount = page1Data.longVal("totalCount")
        val tracks = page1Data.arr("songList")
            .ifEmpty { page1Root.arr("contentList") }
            .mapNotNull { it.asObj()?.let(::parseSong) }
            .toMutableList()

        if (totalCount > PLAYLIST_PAGE_SIZE && tracks.size < MAX_PLAYLIST_TRACKS) {
            try {
                val page2Url = "https://app.c.nf.migu.cn/MIGUM3.0/resource/playlist/song/v2.0?pageNo=2&pageSize=$PLAYLIST_PAGE_SIZE&playlistId=$encodedId"
                val page2Root = CatalogJsonSupport.getJsonObject(httpClient, page2Url, mgHeaders)
                val page2List = (page2Root.obj("data") ?: page2Root).arr("songList")
                val existingKeys = tracks.mapTo(hashSetOf()) { it.key.serialized }
                for (el in page2List) {
                    if (tracks.size >= MAX_PLAYLIST_TRACKS) break
                    val parsed = el.asObj()?.let(::parseSong) ?: continue
                    if (existingKeys.add(parsed.key.serialized)) {
                        tracks += parsed
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Gracefully retain page 1 tracks when secondary page fails
            }
        }

        var name = ""
        var coverUrl = ""
        try {
            val metaUrl = "https://c.musicapp.migu.cn/MIGUM3.0/resource/playlist/v2.0?playlistId=$encodedId"
            val metaRoot = CatalogJsonSupport.getJsonObject(httpClient, metaUrl, mgHeaders)
            val metaData = metaRoot.obj("data")
            if (metaData != null) {
                name = metaData.str("title")
                val img = metaData.obj("imgItem")?.str("img").orEmpty()
                    .ifBlank { metaData.str("originalImgUrl") }
                coverUrl = normalizeHttpsUrl(img)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Gracefully degrade metadata when songs already succeeded
        }

        return ExternalPlaylistDetail(
            sourceCode = platform.code,
            playlistId = playlistId,
            name = name.ifBlank { "咪咕歌单 $playlistId" },
            coverUrl = coverUrl.ifBlank { tracks.firstOrNull()?.coverUrl.orEmpty() },
            tracks = tracks.take(MAX_PLAYLIST_TRACKS),
        )
    }

    override suspend fun fetchLyrics(track: AudioTrack): LyricsDocument? {
        val cachedUrl = normalizeHttpsUrl(track.extra["lyricUrl"].orEmpty())
        if (cachedUrl.startsWith("https://") || cachedUrl.startsWith("http://")) {
            val lrc = CatalogJsonSupport.getText(httpClient, cachedUrl, mgHeaders)
            if (lrc.isNotBlank()) {
                return LrcParser.parse(syncedLrc = lrc, sourceLabel = "咪咕")
            }
        }
        val copyrightId = track.extra["copyrightId"].orEmpty().ifBlank { track.key.trackId }
        val infoUrl = "https://c.musicapp.migu.cn/MIGUM2.0/v1.0/content/resourceinfo.do?copyrightId=${copyrightId.encodeURLParameter()}&resourceType=2"
        val infoRoot = CatalogJsonSupport.getJsonObject(httpClient, infoUrl, mgHeaders)
        val res0 = infoRoot.arr("resource").firstOrNull()?.asObj() ?: return null
        val lrcUrl = normalizeHttpsUrl(res0.str("lrcUrl").ifBlank { res0.str("lyricUrl") })
        if (!lrcUrl.startsWith("https://") && !lrcUrl.startsWith("http://")) return null
        val lrc = CatalogJsonSupport.getText(httpClient, lrcUrl, mgHeaders)
        if (lrc.isBlank()) return null
        return LrcParser.parse(syncedLrc = lrc, sourceLabel = "咪咕")
    }

    private fun parseSong(o: JsonObject): AudioTrack? {
        val copyrightId = o.str("copyrightId").ifBlank { o.str("id") }.ifBlank { return null }
        val title = o.str("name").ifBlank { o.str("songName") }.ifBlank { return null }
        val singers = o.arr("singers")
            .ifEmpty { o.arr("singerList") }
            .mapNotNull { it.asObj()?.str("name")?.takeIf(String::isNotBlank) }
            .joinToString(" / ")
            .ifBlank { o.str("singer") }
        val albumObj = o.arr("albums").firstOrNull()?.asObj()
        val albumName = albumObj?.str("name").orEmpty().ifBlank { o.str("album") }
        val albumId = albumObj?.str("id").orEmpty().ifBlank { o.str("albumId") }
        val img = o.arr("imgItems").firstOrNull()?.asObj()?.str("img").orEmpty()
            .ifBlank { o.str("img1") }
            .ifBlank { o.str("img2") }
            .ifBlank { o.str("img3") }
            .ifBlank { o.str("img") }
        val lyricUrl = normalizeHttpsUrl(o.str("lyricUrl").ifBlank { o.str("lrcUrl") })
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
        private const val MAX_DISCOVER_DEPTH: Int = 8
        private const val MAX_DISCOVER_POOL: Int = 300
        private const val PLAYLIST_PAGE_SIZE: Int = 50
        private const val MAX_PLAYLIST_TRACKS: Int = 100

        val DEFAULT_MG_CHARTS: List<MusicChartSummary> = listOf(
            MusicChartSummary("27553319", "mg", "尖叫新歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("27186466", "mg", "尖叫热歌榜", updateFrequency = "每天更新"),
            MusicChartSummary("23189800", "mg", "咪咕音乐榜", updateFrequency = "每周更新"),
        )
    }
}
