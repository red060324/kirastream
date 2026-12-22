package io.github.red060324.kirastream.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.websocket.WebSocketException

class RemoteHttpException(
    val statusCode: Int,
    override val message: String = "HTTP $statusCode",
    cause: Throwable? = null,
) : Exception(message, cause)

class RuleStorageException(
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

expect fun createPlatformHttpClient(
    wsPingIntervalMs: Long? = null,
    followRedirects: Boolean = true,
    connectTimeoutMs: Long = 10_000L,
    socketTimeoutMs: Long = 10_000L,
    block: HttpClientConfig<*>.() -> Unit = {},
): HttpClient

expect fun isWebSocketHandshakeNotFound(t: Throwable): Boolean

expect fun isNetworkTimeoutException(t: Throwable): Boolean

internal fun isCommonWebSocketNotFound(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
        when (cur) {
            is RemoteHttpException -> if (cur.statusCode == 404) return true
            is ResponseException -> if (cur.response.status.value == 404) return true
            is WebSocketException -> {
                val msg = cur.message.orEmpty()
                if (msg.contains("404") || msg.contains("Not Found", ignoreCase = true)) return true
            }
        }
        cur = cur.cause
    }
    return false
}

internal fun isCommonTimeoutException(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is HttpRequestTimeoutException ||
            cur is ConnectTimeoutException ||
            cur is SocketTimeoutException
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}
