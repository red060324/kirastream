package io.github.red060324.kirastream.data.rule

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges OkHttp requests in [KazumiRuleEngine] with Android's system [CookieManager]
 * so cookies obtained inside the in-app verification WebView are immediately shared
 * with rule search & playlist HTTP calls. Falls back gracefully to an in-memory store
 * during local JVM unit tests where Android framework classes are stubbed.
 */
class WebViewCookieJar : CookieJar {
    private val jvmFallback = ConcurrentHashMap<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val urlStr = url.toString()
            cookies.forEach { cookie ->
                runCatching { cm.setCookie(urlStr, cookie.toString()) }
            }
            runCatching { cm.flush() }
        } else {
            jvmFallback[url.host] = cookies
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val cookieHeader = runCatching { cm.getCookie(url.toString()) }.getOrNull()
            if (cookieHeader.isNullOrBlank()) return emptyList()
            return cookieHeader.split(";")
                .mapNotNull { segment ->
                    val trimmed = segment.trim()
                    if (trimmed.isEmpty()) null else Cookie.parse(url, trimmed)
                }
        }
        return jvmFallback[url.host].orEmpty()
    }
}
