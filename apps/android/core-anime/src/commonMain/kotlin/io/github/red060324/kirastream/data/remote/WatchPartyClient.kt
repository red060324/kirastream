package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.core.isWebSocketHandshakeNotFound
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile

@Serializable
data class WatchPartyChatMessageDto(
    val id: Long = 0L,
    val kind: String = "user", // "user" | "system"
    val sender: String = "",
    val content: String = "",
    val createdAt: String = "",
)

@Serializable
data class WatchPartyRoomViewDto(
    val roomCode: String = "",
    val hostName: String = "",
    val episodeId: Long = 0L,
    val title: String = "",
    val streamUrl: String = "",
    val referer: String = "",
    val userAgent: String = "",
    val positionMs: Long = 0L,
    val isPlaying: Boolean = true,
    val memberCount: Int = 1,
    val members: List<String> = emptyList(),
)

@Serializable
data class CreateWatchPartyRequestDto(
    val hostName: String,
    val episodeId: Long,
    val title: String,
    val streamUrl: String,
    val referer: String = "",
    val userAgent: String = "",
    val positionMs: Long = 0L,
    val isPlaying: Boolean = true,
)

@Serializable
data class CreateWatchPartyResponseDto(
    val roomCode: String,
    val deepLink: String = "",
    val shareUrl: String = "",
    val shareText: String = "",
    val room: WatchPartyRoomViewDto = WatchPartyRoomViewDto(),
)

@Serializable
private data class WatchPartyInboundDto(
    val type: String,
    val content: String = "",
    val action: String = "",
    val positionMs: Long = 0L,
)

@Serializable
private data class WatchPartyOutboundDto(
    val type: String = "",
    val room: WatchPartyRoomViewDto? = null,
    val messages: List<WatchPartyChatMessageDto> = emptyList(),
    val chat: WatchPartyChatMessageDto? = null,
    val sync: WsSyncControlDto? = null,
    val onlineCount: Int? = null,
    val members: List<String> = emptyList(),
)

/**
 * HTTP + WebSocket client for private shareable Watch Party rooms (synchronized playback + real-time chat).
 */
class WatchPartyClient(
    private val apiBaseUrl: String,
    private val clientId: String = "",
    httpClientFactory: (() -> HttpClient)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    internal val httpClient: HttpClient = httpClientFactory?.invoke() ?: createPlatformHttpClient(
        wsPingIntervalMs = PING_INTERVAL_MS,
        connectTimeoutMs = 10_000L,
        socketTimeoutMs = 10_000L,
    ) {
        install(WebSockets) {
            pingIntervalMillis = PING_INTERVAL_MS
        }
    }

    private val _messages = MutableStateFlow<List<WatchPartyChatMessageDto>>(emptyList())
    val messages: StateFlow<List<WatchPartyChatMessageDto>> = _messages.asStateFlow()

    private val _members = MutableStateFlow<List<String>>(emptyList())
    val members: StateFlow<List<String>> = _members.asStateFlow()

    private val _onlineCount = MutableStateFlow(0)
    val onlineCount: StateFlow<Int> = _onlineCount.asStateFlow()

    private val _connectedRoomCode = MutableStateFlow<String?>(null)
    val connectedRoomCode: StateFlow<String?> = _connectedRoomCode.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()

    private val _syncEvents = MutableSharedFlow<WsSyncControlDto>(extraBufferCapacity = 32)
    val syncEvents: SharedFlow<WsSyncControlDto> = _syncEvents.asSharedFlow()

    private val _initialRoomState = MutableSharedFlow<WatchPartyRoomViewDto>(extraBufferCapacity = 4)
    val initialRoomState: SharedFlow<WatchPartyRoomViewDto> = _initialRoomState.asSharedFlow()

    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socketJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile
    private var outbound: Channel<String>? = null

    @Volatile
    private var socketGeneration: Long = 0L

    @Volatile
    private var activeRoomCode: String? = null

    @Volatile
    private var activeNickname: String = "番友"

    @Volatile
    private var socketOpen: Boolean = false

    @Volatile
    private var manualLeave: Boolean = false

    @Volatile
    private var isShutdown: Boolean = false

    private var reconnectAttempt: Int = 0

    suspend fun createRoom(req: CreateWatchPartyRequestDto): Result<CreateWatchPartyResponseDto> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = apiBaseUrl.trimEnd('/')
                val resp = httpClient.post("$base/api/v1/watch-party/rooms") {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(req))
                }
                val raw = resp.bodyAsText()
                if (resp.status.value !in 200..299) error("创建房间失败 (HTTP ${resp.status.value})")
                json.decodeFromString<CreateWatchPartyResponseDto>(raw)
            }
        }

    fun connectRoom(roomCode: String, nickname: String) {
        if (isShutdown) return
        val normalizedCode = roomCode.trim().uppercase()
        if (normalizedCode.isEmpty()) return

        reconnectJob?.cancel()
        socketJob?.cancel()
        outbound?.close()
        outbound = null
        socketOpen = false

        manualLeave = false
        reconnectAttempt = 0
        activeRoomCode = normalizedCode
        activeNickname = nickname.trim().ifBlank { "番友" }
        _connectedRoomCode.value = normalizedCode
        _isReconnecting.value = false
        openSocket(normalizedCode, activeNickname)
    }

    /**
     * Called on Activity ON_RESUME (e.g., returning from share sheet).
     * Immediately reconnects to the active room without waiting for backoff timer.
     */
    fun reconnectIfNeeded() {
        if (isShutdown) return
        val code = activeRoomCode ?: return
        if (manualLeave || socketOpen) return
        reconnectJob?.cancel()
        reconnectAttempt = 0
        _isReconnecting.value = true
        openSocket(code, activeNickname)
    }

    private fun openSocket(normalizedCode: String, nickname: String) {
        if (isShutdown) return
        val wsBase = apiBaseUrl
            .trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val encodedUser = UrlUtils.percentEncodeComponent(nickname)
        val clientIdParam = clientId.trim().takeIf { it.isNotEmpty() }?.let { cid ->
            "&clientId=${UrlUtils.percentEncodeComponent(cid)}"
        }.orEmpty()
        val url = "$wsBase/api/v1/watch-party/ws?room=$normalizedCode&user=$encodedUser$clientIdParam"

        val gen = ++socketGeneration
        val channel = Channel<String>(capacity = 64)
        outbound = channel
        socketJob?.cancel()
        socketJob = clientScope.launch {
            try {
                httpClient.webSocket(urlString = url) {
                    if (gen != socketGeneration || isShutdown) {
                        runCatching { close(CloseReason(CloseReason.Codes.NORMAL, "superseded")) }
                        return@webSocket
                    }
                    socketOpen = true
                    reconnectAttempt = 0
                    _isReconnecting.value = false

                    val senderJob = launch {
                        for (payload in channel) {
                            send(Frame.Text(payload))
                        }
                    }
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                val parsed = runCatching {
                                    json.decodeFromString<WatchPartyOutboundDto>(frame.readText())
                                }.getOrNull() ?: continue
                                handleFrame(parsed)
                            }
                        }
                    } finally {
                        senderJob.cancel()
                        runCatching { close(CloseReason(CloseReason.Codes.NORMAL, "leave watch party")) }
                    }
                }
                if (gen == socketGeneration) {
                    socketOpen = false
                    if (!manualLeave && !isShutdown && activeRoomCode == normalizedCode) {
                        scheduleReconnect(normalizedCode)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen != socketGeneration) return@launch
                socketOpen = false
                if (isWebSocketHandshakeNotFound(t)) {
                    // Room genuinely expired or was destroyed.
                    activeRoomCode = null
                    _connectedRoomCode.value = null
                    _isReconnecting.value = false
                    return@launch
                }
                if (!manualLeave && !isShutdown && activeRoomCode == normalizedCode) {
                    scheduleReconnect(normalizedCode)
                }
            } finally {
                if (gen == socketGeneration) {
                    socketOpen = false
                    channel.close()
                }
            }
        }
    }

    private fun handleFrame(frame: WatchPartyOutboundDto) {
        when (frame.type) {
            "room_state" -> {
                _messages.value = frame.messages
                _members.value = frame.members
                frame.onlineCount?.let { _onlineCount.value = it }
                frame.room?.let { _initialRoomState.tryEmit(it) }
            }
            "chat" -> {
                frame.chat?.let { msg ->
                    _messages.update { prev -> (prev + msg).takeLast(80) }
                }
            }
            "presence" -> {
                frame.onlineCount?.let { _onlineCount.value = it }
                if (frame.members.isNotEmpty()) {
                    _members.value = frame.members
                }
            }
            "sync" -> {
                frame.sync?.let { _syncEvents.tryEmit(it) }
            }
        }
    }

    private fun scheduleReconnect(code: String) {
        _isReconnecting.value = true
        reconnectJob?.cancel()
        val delayMs = (1_000L shl reconnectAttempt.coerceAtMost(3)).coerceAtMost(10_000L)
        reconnectAttempt++
        reconnectJob = clientScope.launch {
            delay(delayMs)
            if (!manualLeave && !isShutdown && activeRoomCode == code && !socketOpen) {
                openSocket(code, activeNickname)
            }
        }
    }

    fun sendChat(content: String) {
        if (isShutdown || manualLeave) return
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val payload = json.encodeToString(WatchPartyInboundDto(type = "chat", content = trimmed))
        runCatching { outbound?.trySend(payload) }
    }

    fun sendSync(action: String, positionMs: Long) {
        if (isShutdown || manualLeave) return
        val payload = json.encodeToString(
            WatchPartyInboundDto(
                type = "sync",
                action = action,
                positionMs = positionMs.coerceAtLeast(0L),
            ),
        )
        runCatching { outbound?.trySend(payload) }
    }

    fun disconnectRoom() {
        val prevCode = activeRoomCode
        val wasSocketOpen = socketOpen
        val prevChannel = outbound
        val prevSocketJob = socketJob

        manualLeave = true
        activeRoomCode = null
        socketOpen = false
        socketGeneration++
        reconnectJob?.cancel()
        reconnectJob = null
        outbound = null
        socketJob = null

        _connectedRoomCode.value = null
        _isReconnecting.value = false
        _messages.value = emptyList()
        _members.value = emptyList()
        _onlineCount.value = 0

        if (prevCode != null && !isShutdown) {
            clientScope.launch {
                sendLeaveBestEffort(prevCode, wasSocketOpen, prevChannel, prevSocketJob)
            }
        } else {
            runCatching { prevChannel?.close() }
            prevSocketJob?.cancel()
        }
    }

    /**
     * Non-blocking idempotent shutdown safe to invoke from UI main-thread `DisposableEffect.onDispose`.
     * Never uses `runBlocking`; dispatches bounded best-effort leave + `httpClient.close()` on IO.
     */
    fun shutdown() {
        if (isShutdown) return
        val prevCode = activeRoomCode
        val wasSocketOpen = socketOpen
        val prevChannel = outbound
        val prevSocketJob = socketJob

        isShutdown = true
        manualLeave = true
        activeRoomCode = null
        socketOpen = false
        socketGeneration++
        reconnectJob?.cancel()
        reconnectJob = null
        outbound = null
        socketJob = null

        _connectedRoomCode.value = null
        _isReconnecting.value = false
        _messages.value = emptyList()
        _members.value = emptyList()
        _onlineCount.value = 0

        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        cleanupScope.launch {
            try {
                if (prevCode != null) {
                    withTimeoutOrNull(250L) {
                        sendLeaveBestEffort(prevCode, wasSocketOpen, prevChannel, prevSocketJob)
                    }
                } else {
                    runCatching { prevChannel?.close() }
                    prevSocketJob?.cancel()
                }
            } finally {
                prevSocketJob?.cancel()
                clientScope.cancel()
                runCatching { httpClient.close() }
                cleanupScope.cancel()
            }
        }
    }

    private suspend fun sendLeaveBestEffort(
        prevCode: String,
        wasSocketOpen: Boolean,
        prevChannel: Channel<String>?,
        prevSocketJob: Job?,
    ) {
        if (wasSocketOpen && prevChannel != null) {
            runCatching {
                prevChannel.trySend(json.encodeToString(WatchPartyInboundDto(type = "leave")))
                delay(50L)
            }
        } else {
            runCatching {
                val base = apiBaseUrl.trimEnd('/')
                httpClient.post("$base/api/v1/watch-party/rooms/$prevCode/leave")
            }
        }
        runCatching { prevChannel?.close() }
        prevSocketJob?.cancel()
    }

    companion object {
        const val PING_INTERVAL_MS = 30_000L
        private val sharedJson = Json { ignoreUnknownKeys = true }

        suspend fun fetchRoom(
            apiBaseUrl: String,
            roomCode: String,
            client: HttpClient? = null,
        ): Result<WatchPartyRoomViewDto> = withContext(Dispatchers.IO) {
            runCatching {
                val code = roomCode.trim().uppercase()
                require(code.isNotEmpty()) { "请输入 6 位房间号" }
                val base = apiBaseUrl.trimEnd('/')
                val ownsClient = client == null
                val http = client ?: createPlatformHttpClient(
                    connectTimeoutMs = 8_000L,
                    socketTimeoutMs = 8_000L,
                )
                try {
                    val resp = http.get("$base/api/v1/watch-party/rooms/$code")
                    val raw = resp.bodyAsText()
                    if (resp.status.value == 404) error("房间 $code 不存在或已过期")
                    if (resp.status.value !in 200..299) error("查询房间失败 (HTTP ${resp.status.value})")
                    sharedJson.decodeFromString<WatchPartyRoomViewDto>(raw)
                } finally {
                    if (ownsClient) runCatching { http.close() }
                }
            }
        }
    }
}
