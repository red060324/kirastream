package io.github.red060324.kirastream.data.rule

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream

data class SniffedMediaStream(
    val streamUrl: String,
    val referer: String,
    val userAgent: String,
)

/**
 * Controlled invisible Android WebView media-stream sniffer.
 * Loads an episode page, intercepts network requests until a direct .m3u8 / .mp4 stream
 * is detected, captures anti-hotlink headers, and immediately destroys the WebView.
 */
object WebViewStreamSniffer {
    private val blockedStaticRegex = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|woff2?|ttf|eot|css)(\?.*|$)""",
        RegexOption.IGNORE_CASE,
    )

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        context: Context,
        episodePageUrl: String,
        rule: KazumiRule,
        adBlockerEnabled: Boolean = true,
        timeoutMs: Long = 15_000L,
    ): SniffedMediaStream? {
        if (KazumiHtmlExtractor.isDirectMediaStreamUrl(episodePageUrl)) {
            return SniffedMediaStream(
                streamUrl = episodePageUrl,
                referer = rule.referer.ifBlank { "${rule.baseURL}/" },
                userAgent = rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA },
            )
        }
        if (!rule.useWebview) {
            return null
        }

        return withContext(Dispatchers.Main) {
            val resultDeferred = CompletableDeferred<SniffedMediaStream>()
            val webView = WebView(context.applicationContext)
            val resolvedUa = rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }

            try {
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    blockNetworkImage = true
                    javaScriptCanOpenWindowsAutomatically = false
                    userAgentString = resolvedUa
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!resultDeferred.isCompleted && KazumiHtmlExtractor.isDirectMediaStreamUrl(reqUrl)) {
                            val headers = request?.requestHeaders.orEmpty()
                            val referer = headers["Referer"]
                                ?: headers["referer"]
                                ?: episodePageUrl
                            val ua = headers["User-Agent"]
                                ?: headers["user-agent"]
                                ?: resolvedUa
                            resultDeferred.complete(
                                SniffedMediaStream(
                                    streamUrl = reqUrl,
                                    referer = referer,
                                    userAgent = ua,
                                ),
                            )
                        }
                        if (adBlockerEnabled && blockedStaticRegex.containsMatchIn(reqUrl)) {
                            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }

                val extraHeaders = mapOf("Referer" to rule.referer.ifBlank { "${rule.baseURL}/" })
                webView.loadUrl(episodePageUrl, extraHeaders)

                withTimeoutOrNull(timeoutMs) {
                    resultDeferred.await()
                }
            } finally {
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.clearHistory()
                    webView.destroy()
                }
            }
        }
    }
}
