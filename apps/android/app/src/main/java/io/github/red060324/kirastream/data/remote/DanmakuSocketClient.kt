package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.domain.model.DanmakuItem
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Lifecycle-managed OkHttp WebSocket client for real-time episode danmaku rooms.
 * Always invoke close() inside PlayerScreen DisposableEffect.onDispose.
 */
class DanmakuSocketClient(
    private val apiBaseUrl: String,
    private val episodeId: Long,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private val _incoming = MutableSharedFlow<DanmakuItem>(extraBufferCapacity = 64)
    val incoming: SharedFlow<DanmakuItem> = _incoming.asSharedFlow()

    private val _syncEvents = MutableSharedFlow<WsSyncControlDto>(extraBufferCapacity = 32)
    val syncEvents: SharedFlow<WsSyncControlDto> = _syncEvents.asSharedFlow()

    private val _onlineCount = MutableStateFlow(1)
    val onlineCount: StateFlow<Int> = _onlineCount.asStateFlow()

    private var webSocket: WebSocket? = null

    fun connect() {
        val wsBase = apiBaseUrl
            .trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val request = Request.Builder()
            .url("$wsBase/api/v1/ws/danmaku/$episodeId")
            .build()

        webSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = runCatching { json.decodeFromString<WsDanmakuFrameDto>(text) }.getOrNull()
                        ?: return
                    when (frame.type) {
                        "danmaku" -> frame.payload?.toDomain()?.let { _incoming.tryEmit(it) }
                        "room_stats" -> frame.onlineCount?.let { _onlineCount.value = it }
                        "sync_state" -> frame.sync?.let { _syncEvents.tryEmit(it) }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // Graceful degradation: live room failure never blocks video playback.
                }
            },
        )
    }

    fun sendSyncControl(action: String, positionMs: Long, sender: String) {
        val frame = WsDanmakuFrameDto(
            type = "sync_state",
            sync = WsSyncControlDto(
                action = action,
                positionMs = positionMs.coerceAtLeast(0L),
                sender = sender,
            ),
        )
        runCatching {
            webSocket?.send(json.encodeToString(frame))
        }
    }

    fun close() {
        webSocket?.close(1000, "player disposed")
        webSocket = null
        client.dispatcher.executorService.shutdown()
    }
}
