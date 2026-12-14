package io.github.red060324.kirastream.data.rule

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class SniffedMediaStream(
    val streamUrl: String,
    val referer: String,
    val userAgent: String,
)

/**
 * Controlled invisible Android WebView media-stream sniffer modeled after Kazumi's
 * VideoWebviewAndroidImpl: combines network interception (`shouldInterceptRequest`)
 * with JS Hook injection (inspecting `<video>`, `<source>`, nested `<iframe>`, `fetch`,
 * and `XMLHttpRequest`) plus static asset blocking for fast extraction.
 */
object WebViewStreamSniffer {
    private val blockedStaticRegex = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|woff2?|ttf|eot|css)(\?.*|$)""",
        RegexOption.IGNORE_CASE,
    )

    private const val JS_HOOK_SCRIPT = """
        (function() {
          if (window.__kiraHooked) return;
          window.__kiraHooked = true;
          function report(u) {
            if (typeof u === 'string' && u.length > 8 && window.KiraSniff) {
              window.KiraSniff.onCandidate(u);
            }
          }
          function scanDom() {
            document.querySelectorAll('video, source').forEach(function(el) {
              report(el.currentSrc || el.src || el.getAttribute('src') || '');
            });
            document.querySelectorAll('iframe').forEach(function(f) {
              var s = f.src || f.getAttribute('src') || '';
              if (s) report(s);
            });
          }
          var origFetch = window.fetch;
          if (origFetch) {
            window.fetch = function(input) {
              try { report(typeof input === 'string' ? input : (input && input.url)); } catch(e) {}
              return origFetch.apply(this, arguments);
            };
          }
          var origOpen = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function(m, url) {
            try { report(url); } catch(e) {}
            return origOpen.apply(this, arguments);
          };
          scanDom();
          setInterval(scanDom, 800);
        })();
    """

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        context: Context,
        episodePageUrl: String,
        rule: KazumiRule,
        adBlockerEnabled: Boolean = true,
        timeoutMs: Long = 15_000L,
        ruleEngine: KazumiRuleEngine? = null,
    ): SniffedMediaStream? {
        val startMs = System.currentTimeMillis()
        if (KazumiHtmlExtractor.isDirectMediaStreamUrl(episodePageUrl)) {
            ruleEngine?.recordDiagnostic(
                stage = "嗅探",
                ruleName = rule.name,
                method = "DIRECT",
                url = episodePageUrl,
                statusCode = 200,
                durationMs = 0L,
                outcome = "直连媒体流: $episodePageUrl",
            )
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
            val visitedIframes = mutableSetOf<String>()

            fun tryResolveMediaUrl(rawCandidate: String, referer: String, ua: String) {
                if (resultDeferred.isCompleted) return
                val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawCandidate)
                if (KazumiHtmlExtractor.isDirectMediaStreamUrl(abs)) {
                    resultDeferred.complete(SniffedMediaStream(abs, referer, ua))
                    return
                }
                // Check embedded query parameters like ?url=https%3A%2F%2F...m3u8
                if (abs.contains("url=")) {
                    val embedded = runCatching {
                        URLDecoder.decode(abs.substringAfter("url=").substringBefore("&"), StandardCharsets.UTF_8.name())
                    }.getOrDefault("")
                    if (KazumiHtmlExtractor.isDirectMediaStreamUrl(embedded)) {
                        resultDeferred.complete(SniffedMediaStream(embedded, referer, ua))
                    }
                }
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onCandidate(rawUrl: String) {
                    if (resultDeferred.isCompleted || rawUrl.isBlank()) return
                    val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
                    tryResolveMediaUrl(abs, episodePageUrl, resolvedUa)
                    // Follow nested player iframe once if it looks like an embedded player page
                    if (!resultDeferred.isCompleted &&
                        (abs.startsWith("http://") || abs.startsWith("https://")) &&
                        !blockedStaticRegex.containsMatchIn(abs) &&
                        !abs.contains("googleads") &&
                        visitedIframes.size < 2 &&
                        visitedIframes.add(abs) &&
                        abs != episodePageUrl
                    ) {
                        webView.post {
                            if (!resultDeferred.isCompleted) {
                                webView.loadUrl(abs, mapOf("Referer" to episodePageUrl))
                            }
                        }
                    }
                }
            }

            try {
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    blockNetworkImage = true
                    javaScriptCanOpenWindowsAutomatically = false
                    userAgentString = resolvedUa
                }
                webView.addJavascriptInterface(jsBridge, "KiraSniff")

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!resultDeferred.isCompleted) {
                            view?.evaluateJavascript(JS_HOOK_SCRIPT, null)
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!resultDeferred.isCompleted) {
                            val headers = request?.requestHeaders.orEmpty()
                            val referer = headers["Referer"]
                                ?: headers["referer"]
                                ?: episodePageUrl
                            val ua = headers["User-Agent"]
                                ?: headers["user-agent"]
                                ?: resolvedUa
                            tryResolveMediaUrl(reqUrl, referer, ua)
                        }
                        if (adBlockerEnabled && blockedStaticRegex.containsMatchIn(reqUrl)) {
                            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }

                val extraHeaders = mapOf("Referer" to rule.referer.ifBlank { "${rule.baseURL}/" })
                webView.loadUrl(episodePageUrl, extraHeaders)

                val found = withTimeoutOrNull(timeoutMs) {
                    resultDeferred.await()
                }
                ruleEngine?.recordDiagnostic(
                    stage = "嗅探(WebView)",
                    ruleName = rule.name,
                    method = "GET",
                    url = episodePageUrl,
                    statusCode = if (found != null) 200 else 408,
                    durationMs = System.currentTimeMillis() - startMs,
                    outcome = if (found != null) "嗅探成功" else "15s 超时未捕获到 .m3u8/.mp4 流",
                    rawBody = found?.streamUrl.orEmpty(),
                )
                found
            } finally {
                runCatching {
                    webView.removeJavascriptInterface("KiraSniff")
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.clearHistory()
                    webView.destroy()
                }
            }
        }
    }
}
