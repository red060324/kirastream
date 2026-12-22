package io.github.red060324.kirastream.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import okhttp3.CookieJar
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

actual fun createPlatformHttpClient(
    wsPingIntervalMs: Long?,
    followRedirects: Boolean,
    connectTimeoutMs: Long,
    socketTimeoutMs: Long,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(OkHttp) {
    this.followRedirects = followRedirects
    engine {
        config {
            connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            readTimeout(socketTimeoutMs, TimeUnit.MILLISECONDS)
            writeTimeout(socketTimeoutMs, TimeUnit.MILLISECONDS)
            followRedirects(followRedirects)
            followSslRedirects(followRedirects)
            cookieJar(CookieJar.NO_COOKIES)
            if (wsPingIntervalMs != null && wsPingIntervalMs > 0L) {
                pingInterval(wsPingIntervalMs, TimeUnit.MILLISECONDS)
            }
        }
    }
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
        if (cur is ProtocolException) {
            val msg = cur.message.orEmpty()
            if (msg.contains("404") || msg.contains("Not Found", ignoreCase = true)) {
                return true
            }
        }
        cur = cur.cause
    }
    return false
}

actual fun isNetworkTimeoutException(t: Throwable): Boolean {
    if (isCommonTimeoutException(t)) return true
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is SocketTimeoutException) return true
        cur = cur.cause
    }
    return false
}
