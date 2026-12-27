package io.github.red060324.kirastream.desktop.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Deterministic HTTP payloads exercise the actual five catalog adapters and built-in Bilibili provider. */
internal class DesktopCatalogFixture {
    val requests = CopyOnWriteArrayList<String>()
    val streamHeaders = CopyOnWriteArrayList<Map<String, String>>()
    val peakSearch = AtomicInteger(0)
    private val searching = AtomicInteger()
    @Volatile var rejectKw = false
    @Volatile var playlistFailure = 0
    @Volatile var online = true
    @Volatile var lyricDelay = 0L
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    val client = HttpClient(MockEngine { request -> handle(request) }) { install(HttpTimeout) }

    private suspend fun MockRequestHandleScope.handle(request: HttpRequestData): HttpResponseData {
        val url = request.url
        val path = url.encodedPath
        val body = (request.body as? TextContent)?.text.orEmpty()
        val submitted = url.toString() + body
        requests += submitted
        if (!online) return respond("offline", HttpStatusCode.ServiceUnavailable)
        fun p(key: String) = url.parameters[key]?.toIntOrNull() ?: 1
        fun number(field: String) = Regex("""$field(\d+)""").find(body)?.groupValues?.get(1)?.toInt() ?: 0
        val isSearch = "search" in submitted.lowercase() || "page_num" in body || "kuwo.cn/r.s" in submitted
        if (isSearch) {
            peakSearch.accumulateAndGet(searching.incrementAndGet(), ::maxOf)
            try {
                delay(if ("slow" in submitted) 300L else 20L)
            } finally {
                searching.decrementAndGet()
            }
        }
        val page = p("page")
        val hash = page.toString().padStart(32, 'a')
        val name = if ("slow" in submitted) "旧结果" else "新结果"
        val response = when {
            "cloudsearch/pc" in path -> {
                val offset = number("offset=")
                val song = """{"id":${offset + 1},"name":"$name WY-$offset","ar":[{"name":"Artist"}],"dt":200000}"""
                """{"code":200,"result":{"songs":[$song,$song]}}"""
            }
            path.endsWith("/playlist/list") -> {
                val offset = url.parameters["offset"]?.toIntOrNull() ?: 0
                val entries = when (offset) {
                    0 -> """{"id":1,"name":"WY-A"},{"id":1,"name":"WY-A"}"""
                    18 -> """{"id":1,"name":"WY-A"},{"id":2,"name":"WY-B"}"""
                    else -> ""
                }
                """{"code":200,"playlists":[$entries]}"""
            }
            path.endsWith("/toplist") -> """{"list":[{"id":1,"name":"榜一"},{"id":2,"name":"榜二"},{"id":3,"name":"榜三"}]}"""
            path.endsWith("/playlist/detail") -> {
                val id = url.parameters["id"]
                when {
                    playlistFailure == 500 -> return respond("outage", HttpStatusCode.InternalServerError)
                    playlistFailure == 204 -> """{"playlist":{"trackCount":0,"tracks":[]}}"""
                    id == "2" -> """{"playlist":{"name":"WY-B","trackCount":1,"tracks":[{"id":2,"name":"未完成"}],"more":true}}"""
                    else -> """{"code":200,"playlist":{"name":"WY-$id","trackCount":1,"tracks":[{"id":101,"name":"WY 曲目","ar":[{"name":"歌手"}]}]}}"""
                }
            }
            "musicu.fcg" in path && "page_num" in body -> {
                val n = number("page_num\":")
                """{"req":{"data":{"body":{"song":{"list":[{"mid":"tx$n","name":"TX-$n","singer":[{"name":"Artist"}],"interval":200}]}}}}}"""
            }
            "musicu.fcg" in path -> {
                val n = number("sin\":")
                """{"code":0,"playlist":{"code":0,"data":{"v_playlist":[{"tid":"${110+n}","title":"TX-$n"}]}}}"""
            }
            "getcdinfo" in path -> """{"cdlist":[{"dissname":"TX 列表","songlist":[{"mid":"tx","name":"TX 曲目"}]}]}"""
            url.host == "search.kuwo.cn" -> {
                if (rejectKw) return respond("secret", HttpStatusCode.InternalServerError)
                val n = p("pn")
                """{"abslist":[{"MUSICRID":"MUSIC_kw_$n","SONGNAME":"KW-$n","ARTIST":"Artist","DURATION":"200"}]}"""
            }
            "getRcmPlayList" in path -> """{"code":200,"data":{"data":[{"id":"kw_${p("pn")}","name":"KW-${p("pn")}"}]}}"""
            "pl.svc" in path -> """{"title":"KW 列表","musiclist":[{"id":10,"name":"KW 曲目"}]}"""
            "song_search_v2" in path -> """{"data":{"lists":[{"FileHash":"$hash","SongName":"KG-$page","SingerName":"Artist","Duration":200}]}}"""
            "plist/index" in path -> """{"status":1,"plist":{"list":{"info":[{"specialid":"kg_$page","specialname":"KG-$page"}]}}}"""
            "plist/list" in path -> """{"info":{"list":{"specialname":"KG 列表"}},"list":{"list":{"info":[{"hash":"$hash","filename":"Artist - KG 曲目"}]}}}"""
            "search_all.do" in path -> {
                val n = p("pageNo")
                """{"songResultData":{"result":[{"copyrightId":"mg_$n","name":"MG-$n","singers":[{"name":"Artist"}],"duration":200}]}}"""
            }
            "playlist-square-recommend" in path -> {
                val rows = (1..22).joinToString(",") { """{"resType":"2021","resId":"mg_$it","txt":"MG-$it"}""" }
                """{"code":"000000","data":{"contents":[{"contents":[$rows]}]}}"""
            }
            "resource/playlist/song" in path -> """{"data":{"totalCount":1,"songList":[{"copyrightId":"mg_1","name":"MG 曲目"}]}}"""
            path.endsWith("/spi") -> """{"code":0,"data":{"b_3":"TEST_BUVID","b_4":"TEST_BUVID4"}}"""
            path.endsWith("/nav") -> """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
            path.endsWith("/search/type") -> """{"code":0,"data":{"result":[{"bvid":"BVdemo$page","title":"B站-$page","author":"UP","duration":"03:20"}]}}"""
            path.endsWith("/view") -> """{"code":0,"data":{"cid":111,"pages":[{"cid":111,"page":1}]}}"""
            path.endsWith("/playurl") -> """{"code":0,"data":{"dash":{"audio":[{"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"https://cdn.bilivideo.com/fixture.m4s?deadline=2000000000"}]}}}"""
            url.host == "lrclib.net" -> {
                delay(lyricDelay)
                """{"trackName":"B站-1","artistName":"UP","duration":200,"syncedLyrics":"[00:00.00]测试行一\n[00:12.00]测试行二"}"""
            }
            path.endsWith(".m4s") || path.endsWith(".mp3") -> {
                streamHeaders += request.headers.entries().associate { it.key.lowercase() to it.value.joinToString() }
                val bytes = ByteArray(96 * 1024) { (it and 127).toByte() }
                return respond(bytes, headers = headersOf(
                    HttpHeaders.ContentType to listOf(if (path.endsWith(".m4s")) "audio/mp4" else "audio/mpeg"),
                    HttpHeaders.ContentLength to listOf(bytes.size.toString()),
                ))
            }
            else -> return respond("{}", HttpStatusCode.NotFound)
        }
        return respond(response, headers = json)
    }
}
