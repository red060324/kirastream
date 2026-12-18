package io.github.red060324.kirastream.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * OkHttp interceptor for Coil cover image requests.
 *
 * Keeps original Bangumi `large` cover paths untouched, routes `proxy.redverse.top/img/<path>`
 * through our stateless Hangzhou ECS pass-through (`<apiBaseUrl>/api/v1/img/<path>`) for reliable
 * Mainland China mobile/Wi-Fi delivery, and automatically falls back to `proxy.redverse.top/img/<path>`
 * if ECS is unreachable.
 */
class CoverFallbackInterceptor(
    private val apiBaseUrlProvider: () -> String = { "" },
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val url = original.url.toString()
        val coverPath = extractBangumiCoverPath(url) ?: return chain.proceed(original)

        val apiBase = apiBaseUrlProvider().trim().trimEnd('/')
        val ecsUrl = if (apiBase.startsWith("http://") || apiBase.startsWith("https://")) {
            "$apiBase/api/v1/img/$coverPath"
        } else {
            null
        }

        if (ecsUrl != null) {
            val ecsReq = original.newBuilder().url(ecsUrl).build()
            var ecsErr: IOException? = null
            val ecsResp = try {
                chain.proceed(ecsReq)
            } catch (e: IOException) {
                ecsErr = e
                null
            }
            if (ecsResp != null && !shouldFallbackStatus(ecsResp.code)) {
                return ecsResp
            }
            ecsResp?.close()
            // Fallback to original Cloudflare proxy if ECS pass-through fails
            return try {
                chain.proceed(original)
            } catch (fallbackErr: IOException) {
                throw ecsErr ?: fallbackErr
            }
        }

        // No ECS configured: fall back from Cloudflare proxy to direct Bangumi
        val fallbackUrl = BGM_IMG_HTTPS + coverPath
        var primaryException: IOException? = null
        val primaryResponse = try {
            chain.proceed(original)
        } catch (e: IOException) {
            primaryException = e
            null
        }

        if (primaryResponse != null && !shouldFallbackStatus(primaryResponse.code)) {
            return primaryResponse
        }
        primaryResponse?.close()

        val fallbackRequest = original.newBuilder().url(fallbackUrl).build()
        return try {
            chain.proceed(fallbackRequest)
        } catch (fallbackErr: IOException) {
            throw primaryException ?: fallbackErr
        }
    }

    companion object {
        private const val REDVERSE_IMG_PROXY = "https://proxy.redverse.top/img/"
        private const val BGM_IMG_HTTPS = "https://lain.bgm.tv/"

        fun extractBangumiCoverPath(url: String): String? {
            val path = when {
                url.startsWith(REDVERSE_IMG_PROXY) -> url.removePrefix(REDVERSE_IMG_PROXY)
                url.startsWith(BGM_IMG_HTTPS) -> url.removePrefix(BGM_IMG_HTTPS)
                else -> return null
            }
            return path.takeIf { !it.contains("..") && allowed.matches(it) }
        }

        private val allowed = Regex("""(r/(400|800)/)?pic/([a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+""")

        fun preview(url: String, wide: Boolean): String {
            val path = extractBangumiCoverPath(url) ?: return url
            if (path.startsWith("r/")) return url
            return REDVERSE_IMG_PROXY + (if (wide) "r/800/" else "r/400/") + path
        }

        private fun shouldFallbackStatus(code: Int): Boolean =
            code == 408 || code == 429 || code >= 500
    }
}
