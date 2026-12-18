package io.github.red060324.kirastream.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * OkHttp interceptor for Coil cover image requests.
 *
 * Keeps original Bangumi `large` cover URLs untouched, and when the Cloudflare Worker
 * accelerator (`proxy.redverse.top/img/<path>`) times out or returns 5xx/408/429,
 * falls back directly to `https://lain.bgm.tv/<path>`.
 */
class CoverFallbackInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val url = original.url.toString()
        val fallbackUrl = deriveFallbackUrl(url) ?: return chain.proceed(original)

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

        val fallbackRequest = original.newBuilder()
            .url(fallbackUrl)
            .build()

        return try {
            chain.proceed(fallbackRequest)
        } catch (fallbackErr: IOException) {
            throw primaryException ?: fallbackErr
        }
    }

    companion object {
        private const val REDVERSE_IMG_PROXY = "https://proxy.redverse.top/img/"
        private const val BGM_IMG_HTTPS = "https://lain.bgm.tv/"

        fun deriveFallbackUrl(url: String): String? {
            if (!url.startsWith(REDVERSE_IMG_PROXY)) return null
            val path = url.removePrefix(REDVERSE_IMG_PROXY)
            if (path.isBlank()) return null
            return BGM_IMG_HTTPS + path
        }

        private fun shouldFallbackStatus(code: Int): Boolean =
            code == 408 || code == 429 || code >= 500
    }
}
