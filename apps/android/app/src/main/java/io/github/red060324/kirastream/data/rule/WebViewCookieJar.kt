package io.github.red060324.kirastream.data.rule

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges OkHttp requests in [KazumiRuleEngine] with Android's system [CookieManager]
 * and binds verified User-Agents per host (matching Kazumi's `PluginCookieManager`:
 * Cloudflare clearance cookies are bound to the exact User-Agent that solved the challenge).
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

    companion object {
        private val verifiedHostUa = ConcurrentHashMap<String, String>()

        fun recordVerifiedUserAgent(rawUrl: String, userAgent: String) {
            val host = rawUrl.toHttpUrlOrNull()?.host?.lowercase() ?: return
            if (userAgent.isNotBlank()) {
                verifiedHostUa[host] = userAgent
            }
        }

        fun getVerifiedUserAgent(rawUrl: String): String? {
            val host = rawUrl.toHttpUrlOrNull()?.host?.lowercase() ?: return null
            return verifiedHostUa[host]
        }
    }
}
