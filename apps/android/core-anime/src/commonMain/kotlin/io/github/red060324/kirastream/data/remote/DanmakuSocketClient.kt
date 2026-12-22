package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile

/**
 * Lifecycle-managed Ktor WebSocket client for real-time episode danmaku rooms.
 * Always invoke [close] inside PlayerScreen DisposableEffect.onDispose.
 */
class DanmakuSocketClient(
    private val apiBaseUrl: String,
    private val episodeId: Long,
    httpClientFactory: (() -> HttpClient)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    internal val httpClient: HttpClient = httpClientFactory?.invoke() ?: createPlatformHttpClient(
        wsPingIntervalMs = PING_INTERVAL_MS,
        connectTimeoutMs = 10_000L,
        socketTimeoutMs = 30_000L,
    ) {
        install(WebSockets) {
            pingIntervalMillis = PING_INTERVAL_MS
        }
    }

    private val _incoming = MutableSharedFlow<DanmakuItem>(extraBufferCapacity = 64)
    val incoming: SharedFlow<DanmakuItem> = _incoming.asSharedFlow()

    private val _syncEvents = MutableSharedFlow<WsSyncControlDto>(extraBufferCapacity = 32)
    val syncEvents: SharedFlow<WsSyncControlDto> = _syncEvents.asSharedFlow()

    private val _onlineCount = MutableStateFlow(1)
    val onlineCount: StateFlow<Int> = _onlineCount.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbound = Channel<String>(capacity = 32)
    private var socketJob: Job? = null

    @Volatile
    private var closed: Boolean = false

    fun connect() {
        if (closed) return
        socketJob?.cancel()
        val wsBase = apiBaseUrl
            .trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val targetUrl = "$wsBase/api/v1/ws/danmaku/$episodeId"

        socketJob = scope.launch {
            try {
                httpClient.webSocket(urlString = targetUrl) {
                    val senderJob = launch {
                        for (payload in outbound) {
                            send(Frame.Text(payload))
                        }
                    }
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                val parsed = runCatching {
                                    json.decodeFromString<WsDanmakuFrameDto>(frame.readText())
                                }.getOrNull() ?: continue
                                when (parsed.type) {
                                    "danmaku" -> parsed.payload?.toDomain()?.let { _incoming.tryEmit(it) }
                                    "room_stats" -> parsed.onlineCount?.let { _onlineCount.value = it }
                                    "sync_state" -> parsed.sync?.let { _syncEvents.tryEmit(it) }
                                }
                            }
                        }
                    } finally {
                        senderJob.cancel()
                        runCatching { close(CloseReason(CloseReason.Codes.NORMAL, "player disposed")) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Graceful degradation: live room failure never blocks video playback.
            }
        }
    }

    fun sendSyncControl(action: String, positionMs: Long, sender: String) {
        if (closed) return
        val frame = WsDanmakuFrameDto(
            type = "sync_state",
            sync = WsSyncControlDto(
                action = action,
                positionMs = positionMs.coerceAtLeast(0L),
                sender = sender,
            ),
        )
        runCatching {
            outbound.trySend(json.encodeToString(frame))
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { outbound.close() }
        socketJob?.cancel()
        socketJob = null
        scope.cancel()
        runCatching { httpClient.close() }
    }

    companion object {
        const val PING_INTERVAL_MS = 30_000L
    }
}
