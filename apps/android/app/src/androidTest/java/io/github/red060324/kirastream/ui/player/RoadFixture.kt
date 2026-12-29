package io.github.red060324.kirastream.ui.player

import androidx.test.platform.app.InstrumentationRegistry
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.DiagnosticOperation
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.WatchProgress
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Closed-loop fixture. The only HTTP traffic is to distinct, numbered, silent test clips. */
internal class RoadFixture : Closeable, DanmakuRepository, SyncRepository {
    private val server = MockWebServer()
    val requests = CopyOnWriteArrayList<String>()
    val connections = CopyOnWriteArrayList<WebSocket>()
    val connectedEpisodes = java.util.concurrent.ConcurrentHashMap<WebSocket, String>()
    val room = CopyOnWriteArrayList<WebSocket>()
    val commands = CopyOnWriteArrayList<String>()
    val resolves = CopyOnWriteArrayList<String>()
    val lookups = CopyOnWriteArrayList<Long>()
    val online = CopyOnWriteArrayList<String>()
    val saved = CopyOnWriteArrayList<WatchProgress>()
    val failed = mutableSetOf<String>()
    val forbidden = CopyOnWriteArrayList<String>()
    var beforeLookup: suspend (Long) -> Unit = {}
    var beforeResolve: suspend (String) -> Unit = {}
    var afterResolve: suspend (String) -> Unit = {}
    var beforeBucket: suspend (Long) -> List<DanmakuItem> = { emptyList() }
    var downloaded: OfflineDownloadItem? = null

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = requireNotNull(request.requestUrl).encodedPath
                requests += path
                return when {
                    path in forbidden -> MockResponse().setResponseCode(403)
                    path.startsWith("/api/v1/ws/danmaku/") -> socket(connections, path)
                    path == "/api/v1/watch-party/ws" -> socket(room)
                    path == "/api/v1/watch-party/rooms" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"roomCode":"ABCDEF","shareText":"local","room":{"roomCode":"ABCDEF"}}""")
                    path.endsWith(".m3u8") -> MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:25\n#EXTINF:24,\n5.ts\n#EXT-X-ENDLIST\n")
                    path.endsWith("/5.ts") -> MockResponse().setHeader("Content-Type", "video/mp2t")
                        .setBody(Buffer().write(clip("5.ts")))
                    path.endsWith(".mp4") -> media(request, path.substringAfterLast('/'))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val url = server.url("/").toString()
    private fun socket(clients: MutableList<WebSocket>, episodePath: String? = null) =
        MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (episodePath != null) connectedEpisodes[webSocket] = episodePath
                clients += webSocket
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = JSONObject(text)
                if (msg.optString("type") == "sync") {
                    commands += msg.optString("action")
                    val event = JSONObject().put("type", "sync").put("sync", msg.put("sender", "peer")).toString()
                    clients.filterNot { it === webSocket }.forEach { it.send(event) }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                connectedEpisodes.remove(webSocket)
                clients.remove(webSocket)
                webSocket.close(1000, null)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connectedEpisodes.remove(webSocket)
                clients.remove(webSocket)
            }
        })

    fun clip(name: String) = InstrumentationRegistry.getInstrumentation().context.assets
        .open("roads/$name").use { it.readBytes() }

    private fun media(request: RecordedRequest, name: String): MockResponse {
        val bytes = clip(name)
        val response = MockResponse().setHeader("Content-Type", "video/mp4").setHeader("Accept-Ranges", "bytes")
        val range = request.getHeader("Range")?.removePrefix("bytes=")
            ?: return response.setBody(Buffer().write(bytes))
        val start = range.substringBefore('-').toInt()
        if (start !in bytes.indices) return response.setResponseCode(416)
        val end = range.substringAfter('-').toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
        return response.setResponseCode(206).setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
            .setBody(Buffer().write(bytes, start, end - start + 1))
    }

    val a = (1..7).map { "第${it}集" }
    val b = listOf("SP1", "EP1", "EP2", "EP3", "EP4", "EP5", "EP7", "EP6")

    fun launch(
        titles: List<List<String>> = listOf(a, b),
        initial: Int = 4,
        hls: Boolean = false,
    ) = PlaybackLaunchPayload(
        bgmId = 42, title = "星空漫游", initialEpisodeIndex = initial,
        catalogEpisodes = (1..8).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") } +
            EpisodeItem(91, 1.0, "Special", "", "", "", episodeType = 1),
        rule = KazumiRule(name = "本地测试", baseURL = url, useWebview = false),
        roads = titles.mapIndexed { i, labels ->
            RuleChapterRoad("线路 ${i + 1}", labels.mapIndexed { j, label ->
                val no = label.filter { it.isDigit() }.toIntOrNull()?.takeIf { it in 1..7 } ?: 1
                val ext = if (hls && i != 0 && no == 5) "m3u8" else "mp4"
                val clip = if (label == "SP1") "sp1" else no.toString()
                RuleEpisode(label, "${url}$i/$j/$clip.$ext")
            })
        },
    )

    /** Record the inputs to the actual app adapter before it attempts resolution. */
    fun source(real: PlayerSource) = object : PlayerSource {
        override suspend fun completed(key: Long): OfflineDownloadItem? {
            lookups += key
            beforeLookup(key)
            return downloaded?.takeIf { it.itemKey == key.toString() }
        }
        override suspend fun resolve(row: RuleEpisode, operation: DiagnosticOperation?): CandidateResult {
            val id = row.url.removePrefix(url).substringBeforeLast('/')
            resolves += id
            beforeResolve(id)
            val result = if (id in failed) CandidateResult.Missing else real.resolve(row, operation)
            afterResolve(id)
            return result
        }
    }

    override suspend fun getBucket(episodeId: Long, bucket: Int, dandanEpisodeId: Long?): CatalogResult<List<DanmakuItem>> {
        online += "bucket:$episodeId"
        return CatalogResult.Success(beforeBucket(episodeId))
    }
    override suspend fun getHeatmap(episodeId: Long, durationSec: Int): CatalogResult<DanmakuHeatmap> {
        online += "heat:$episodeId"
        return CatalogResult.Success(DanmakuHeatmap(episodeId, 10, 0, emptyList()))
    }
    override suspend fun getAllEpisodeDanmakus(episodeId: Long, dandanEpisodeId: Long?): CatalogResult<List<DanmakuItem>> {
        online += "all:$episodeId"
        return CatalogResult.Success(emptyList())
    }
    override suspend fun sendDanmaku(
        episodeId: Long, timeMs: Long, content: String, mode: DanmakuMode, colorHex: String, senderName: String,
    ): CatalogResult<DanmakuItem> = error("Unexpected comment")
    override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgress? {
        online += "read:$episodeId"
        return null
    }
    override suspend fun saveProgress(
        episodeId: Long, positionMs: Long, durationMs: Long, expectedVersion: Long, profileId: String,
    ): WatchProgress {
        online += "write:$episodeId"
        return WatchProgress(profileId, episodeId, positionMs, durationMs, "test", expectedVersion + 1).also(saved::add)
    }
    override suspend fun getHistory(profileId: String, limit: Int) = emptyList<WatchProgress>()
    override fun close() {
        (connections + room).forEach { it.close(1000, "finished") }
        server.shutdown()
    }
}
