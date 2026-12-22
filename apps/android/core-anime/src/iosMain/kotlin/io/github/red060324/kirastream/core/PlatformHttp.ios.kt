package io.github.red060324.kirastream.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout

actual fun createPlatformHttpClient(
    wsPingIntervalMs: Long?,
    followRedirects: Boolean,
    connectTimeoutMs: Long,
    socketTimeoutMs: Long,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(Darwin) {
    this.followRedirects = followRedirects
    install(HttpTimeout) {
        connectTimeoutMillis = connectTimeoutMs
        socketTimeoutMillis = socketTimeoutMs
    }
    block()
}

actual fun isWebSocketHandshakeNotFound(t: Throwable): Boolean {
    if (isCommonWebSocketNotFound(t)) return true
    var cur: Throwable? = t
    while (cur != null) {
        val msg = cur.message.orEmpty()
        if (msg.contains("404") || msg.contains("Not Found", ignoreCase = true)) return true
        cur = cur.cause
    }
    return false
}

actual fun isNetworkTimeoutException(t: Throwable): Boolean = isCommonTimeoutException(t)
