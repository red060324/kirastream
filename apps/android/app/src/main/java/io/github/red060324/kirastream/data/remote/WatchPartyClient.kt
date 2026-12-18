package io.github.red060324.kirastream.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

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
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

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
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    @Volatile
    private var activeRoomCode: String? = null
    @Volatile
    private var activeNickname: String = "番友"
    @Volatile
    private var socketOpen: Boolean = false
    @Volatile
    private var manualLeave: Boolean = false
    private var reconnectAttempt: Int = 0

    suspend fun createRoom(req: CreateWatchPartyRequestDto): Result<CreateWatchPartyResponseDto> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = apiBaseUrl.trimEnd('/')
                val body = json.encodeToString(req).toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url("$base/api/v1/watch-party/rooms")
                    .post(body)
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("创建房间失败 (HTTP ${resp.code})")
                    json.decodeFromString<CreateWatchPartyResponseDto>(raw)
                }
            }
        }

    fun connectRoom(roomCode: String, nickname: String) {
        val normalizedCode = roomCode.trim().uppercase()
        if (normalizedCode.isEmpty()) return

        reconnectJob?.cancel()
        webSocket?.close(1000, "switch room")
        webSocket = null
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
     * Called on Activity ON_RESUME (e.g., returning from QQ share sheet).
     * Immediately reconnects to the active room without waiting for backoff timer.
     */
    fun reconnectIfNeeded() {
        val code = activeRoomCode ?: return
        if (manualLeave || socketOpen) return
        reconnectJob?.cancel()
        reconnectAttempt = 0
        _isReconnecting.value = true
        openSocket(code, activeNickname)
    }

    private fun openSocket(normalizedCode: String, nickname: String) {
        val wsBase = apiBaseUrl
            .trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val encodedUser = URLEncoder.encode(nickname, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        val clientIdParam = clientId.trim().takeIf { it.isNotEmpty() }?.let { cid ->
            "&clientId=" + URLEncoder.encode(cid, StandardCharsets.UTF_8.name()).replace("+", "%20")
        }.orEmpty()
        val request = Request.Builder()
            .url("$wsBase/api/v1/watch-party/ws?room=$normalizedCode&user=$encodedUser$clientIdParam")
            .build()

        webSocket = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (ws !== webSocket) return
                    socketOpen = true
                    reconnectAttempt = 0
                    _isReconnecting.value = false
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    val frame = runCatching { json.decodeFromString<WatchPartyOutboundDto>(text) }.getOrNull()
                        ?: return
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

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (ws !== webSocket) return
                    socketOpen = false
                    if (!manualLeave && activeRoomCode == normalizedCode) {
                        scheduleReconnect(normalizedCode)
                    }
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (ws !== webSocket) return
                    socketOpen = false
                    if (response?.code == 404) {
                        // Room genuinely expired or was destroyed.
                        activeRoomCode = null
                        _connectedRoomCode.value = null
                        _isReconnecting.value = false
                        return
                    }
                    if (!manualLeave && activeRoomCode == normalizedCode) {
                        scheduleReconnect(normalizedCode)
                    }
                }
            },
        )
    }

    private fun scheduleReconnect(code: String) {
        _isReconnecting.value = true
        reconnectJob?.cancel()
        val delayMs = (1_000L shl reconnectAttempt.coerceAtMost(3)).coerceAtMost(10_000L)
        reconnectAttempt++
        reconnectJob = clientScope.launch {
            delay(delayMs)
            if (!manualLeave && activeRoomCode == code && !socketOpen) {
                openSocket(code, activeNickname)
            }
        }
    }

    fun sendChat(content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return
        val payload = json.encodeToString(WatchPartyInboundDto(type = "chat", content = trimmed))
        runCatching { webSocket?.send(payload) }
    }

    fun sendSync(action: String, positionMs: Long) {
        val payload = json.encodeToString(
            WatchPartyInboundDto(
                type = "sync",
                action = action,
                positionMs = positionMs.coerceAtLeast(0L),
            ),
        )
        runCatching { webSocket?.send(payload) }
    }

    fun disconnectRoom() {
        val prevCode = activeRoomCode
        val wasSocketOpen = socketOpen
        manualLeave = true
        activeRoomCode = null
        socketOpen = false
        reconnectJob?.cancel()
        reconnectJob = null

        if (prevCode != null) {
            runCatching {
                webSocket?.send(json.encodeToString(WatchPartyInboundDto(type = "leave")))
            }
            if (!wasSocketOpen) {
                // Best-effort HTTP explicit leave in case socket was disconnected when user tapped Leave.
                clientScope.launch {
                    runCatching {
                        val base = apiBaseUrl.trimEnd('/')
                        val emptyBody = ByteArray(0).toRequestBody(null)
                        val req = Request.Builder()
                            .url("$base/api/v1/watch-party/rooms/$prevCode/leave")
                            .post(emptyBody)
                            .build()
                        httpClient.newCall(req).execute().close()
                    }
                }
            }
        }
        webSocket?.close(1000, "leave watch party")
        webSocket = null
        _connectedRoomCode.value = null
        _isReconnecting.value = false
        _messages.value = emptyList()
        _members.value = emptyList()
        _onlineCount.value = 0
    }

    fun shutdown() {
        disconnectRoom()
        clientScope.cancel()
        httpClient.dispatcher.executorService.shutdown()
    }

    companion object {
        private val sharedJson = Json { ignoreUnknownKeys = true }
        private val sharedHttp = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        suspend fun fetchRoom(apiBaseUrl: String, roomCode: String): Result<WatchPartyRoomViewDto> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val code = roomCode.trim().uppercase()
                    require(code.isNotEmpty()) { "请输入 6 位房间号" }
                    val base = apiBaseUrl.trimEnd('/')
                    val req = Request.Builder()
                        .url("$base/api/v1/watch-party/rooms/$code")
                        .get()
                        .build()
                    sharedHttp.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.code == 404) error("房间 $code 不存在或已过期")
                        if (!resp.isSuccessful) error("查询房间失败 (HTTP ${resp.code})")
                        sharedJson.decodeFromString<WatchPartyRoomViewDto>(raw)
                    }
                }
            }
    }
}
