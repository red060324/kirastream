package io.github.red060324.kirastream.data.rule

import android.webkit.CookieManager
import io.github.red060324.kirastream.core.PlatformCookieStore
import io.github.red060324.kirastream.core.UrlUtils
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges HTTP requests in [KazumiRuleEngine] with Android's system [CookieManager]
 * and binds verified User-Agents per host (Cloudflare clearance cookies are bound to
 * the exact User-Agent that solved the challenge).
 */
class WebViewCookieJar : CookieJar, PlatformCookieStore {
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
            jvmFallback[url.host.lowercase()] = cookies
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
        return jvmFallback[url.host.lowercase()].orEmpty()
    }

    override fun loadCookieHeader(url: String): String? {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            return runCatching { cm.getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val stored = jvmFallback[httpUrl.host.lowercase()].orEmpty()
        if (stored.isEmpty()) return null
        return stored.joinToString("; ") { "${it.name}=${it.value}" }
    }

    override fun saveSetCookies(url: String, setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            setCookieHeaders.forEach { header ->
                runCatching { cm.setCookie(url, header) }
            }
            runCatching { cm.flush() }
            return
        }
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val parsed = setCookieHeaders.mapNotNull { Cookie.parse(httpUrl, it) }
        if (parsed.isNotEmpty()) {
            val key = httpUrl.host.lowercase()
            val merged = LinkedHashMap<String, Cookie>()
            jvmFallback[key].orEmpty().forEach { merged[it.name] = it }
            parsed.forEach { merged[it.name] = it }
            jvmFallback[key] = merged.values.toList()
        }
    }

    override fun getVerifiedUserAgent(url: String): String? = Companion.getVerifiedUserAgent(url)

    override fun recordVerifiedUserAgent(url: String, userAgent: String) =
        Companion.recordVerifiedUserAgent(url, userAgent)

    companion object {
        private val verifiedHostUa = ConcurrentHashMap<String, String>()

        fun recordVerifiedUserAgent(rawUrl: String, userAgent: String) {
            val host = UrlUtils.parseStrictHttpUrl(rawUrl)?.host ?: return
            if (userAgent.isNotBlank()) {
                verifiedHostUa[host] = userAgent
            }
        }

        fun getVerifiedUserAgent(rawUrl: String): String? {
            val host = UrlUtils.parseStrictHttpUrl(rawUrl)?.host ?: return null
            return verifiedHostUa[host]
        }

        internal fun clearVerifiedUserAgentsForTest() {
            verifiedHostUa.clear()
        }
    }
}
