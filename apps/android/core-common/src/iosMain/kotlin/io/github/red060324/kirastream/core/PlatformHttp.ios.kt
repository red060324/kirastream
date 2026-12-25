package io.github.red060324.kirastream.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.plugins.HttpTimeout
import platform.Foundation.NSHTTPCookieAcceptPolicy
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData

actual fun createPlatformHttpClient(
    wsPingIntervalMs: Long?,
    followRedirects: Boolean,
    connectTimeoutMs: Long,
    socketTimeoutMs: Long,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(Darwin) {
    this.followRedirects = followRedirects
    engine {
        configureSession {
            // Enforce strict cookie-free and cache-free Darwin sessions so MusicHttpGuard
            // never leaks Set-Cookie headers or accumulates unmanaged Library/Caches files.
            setHTTPShouldSetCookies(false)
            setHTTPCookieAcceptPolicy(NSHTTPCookieAcceptPolicy.NSHTTPCookieAcceptPolicyNever)
            setHTTPCookieStorage(null)
            setURLCache(null)
            setRequestCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
        }
    }
    // Note: wsPingIntervalMs is honored by Ktor Darwin WebSockets plugin's pingIntervalMillis
    // via NSURLSessionWebSocketTask.sendPingWithPongReceiveHandler.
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

actual fun isNetworkTimeoutException(t: Throwable): Boolean {
    if (isCommonTimeoutException(t)) return true
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is DarwinHttpRequestException) {
            val origin = cur.origin
            if (origin.domain == NSURLErrorDomain && origin.code == NSURLErrorTimedOut) {
                return true
            }
        }
        cur = cur.cause
    }
    return false
}
