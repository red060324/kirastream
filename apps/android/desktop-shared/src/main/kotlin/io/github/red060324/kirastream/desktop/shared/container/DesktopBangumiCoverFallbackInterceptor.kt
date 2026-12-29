package io.github.red060324.kirastream.desktop.shared.container

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Resolve the configured endpoint per request so an API switch needs no image-loader restart. */
internal class DesktopBangumiCoverFallbackInterceptor(private val apiUrl: () -> String) : Interceptor {
    private val version = System.getProperty("jpackage.app-version")
        ?.takeIf { it.matches(Regex("[0-9]+(?:[.][0-9]+){1,3}")) } ?: "1.8.0"

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request().newBuilder()
            .header("User-Agent", "kirastream/kirastream-desktop/$version (https://github.com/red060324/kirastream)")
            .build()
        val url = request.url
        val path = when (url.host) {
            "proxy.redverse.top" -> url.encodedPath.removePrefix("/img/")
            "lain.bgm.tv" -> url.encodedPath.removePrefix("/")
            else -> return chain.proceed(request)
        }
        if (!url.isHttps || url.port != 443 || url.query != null || ".." in path || !cover.matches(path)) {
            return chain.proceed(request)
        }
        val endpoint = apiUrl().trimEnd('/')
        val proxied = request.newBuilder()
            .removeHeader("Cookie").removeHeader("Authorization").removeHeader("Proxy-Authorization")
            .url("$endpoint/api/v1/img/$path")
            .build()
        try {
            val response = chain.proceed(proxied)
            if (response.code !in setOf(408, 429) && response.code < 500) return response
            response.close()
        } catch (failure: IOException) {
            if (chain.call().isCanceled()) throw failure
        }
        return chain.proceed(request)
    }

    private companion object {
        val cover = Regex("""(?:r/(?:400|800)/)?pic/(?:[\w-]+/)*[\w.-]+""")
    }
}
