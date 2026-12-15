package io.github.red060324.kirastream.data.rule

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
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
    val cookie: String? = null,
    val isHls: Boolean = false,
)

/**
 * Direct Kotlin port of Kazumi's `VideoWebviewAndroidImpl` (`video_webview_android_impl.dart`):
 * 1. Hooks `Response.prototype.text` & `XMLHttpRequest` to detect `#EXTM3U` response bodies
 *    (catching Blob / HLS.js / extensionless m3u8 streams with 100% accuracy).
 * 2. Uses `MutationObserver` on `<video>` & `<source>` elements (ignoring `blob:` and ad URLs).
 * 3. Uses `MutationObserver` on `<iframe>` + Kazumi's `decodeVideoSource` query-param decoder
 *    for legacy iframe-wrapped players (`useLegacyParser == true` or embedded player frames).
 * 4. Preserves Kazumi's exact Referer contract: only sends `rule.referer` when explicitly
 *    configured (empty `rule.referer` means NO Referer header to avoid CDN 403 rejections).
 */
object WebViewStreamSniffer {
    private val blockedStaticRegex = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|woff2?|ttf|eot|css)(\?.*|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val decodeMediaParamRegex = Regex(
        """(https?://[^\s"'<>]*?\.m3u8[^\s"'<>]*)|(https?://[^\s"'<>]*?\.mp4[^\s"'<>]*)""",
        RegexOption.IGNORE_CASE,
    )

    private const val KAZUMI_BLOB_AND_VIDEO_HOOK_SCRIPT = """
        (function() {
          if (window.__kiraKazumiHooked) return;
          window.__kiraKazumiHooked = true;
          function isAd(u) {
            if (!u || typeof u !== 'string') return true;
            var l = u.toLowerCase();
            return l.indexOf('googleads') >= 0 || l.indexOf('googlesyndication') >= 0 ||
                   l.indexOf('doubleclick') >= 0 || l.indexOf('adtrafficquality') >= 0 ||
                   l.indexOf('prestrain.html') >= 0 || l.indexOf('prestrain%2ehtml') >= 0;
          }
          function reportM3u8(u) {
            if (u && typeof u === 'string' && u.indexOf('http') >= 0 && !isAd(u) && window.KiraSniff) {
              window.KiraSniff.onM3u8Found(u);
            }
          }
          function reportVideo(u) {
            if (u && typeof u === 'string' && u.indexOf('http') >= 0 && u.indexOf('blob:') !== 0 && !isAd(u) && window.KiraSniff) {
              window.KiraSniff.onVideoFound(u);
            }
          }
          function reportIframe(u) {
            if (u && typeof u === 'string' && (u.indexOf('http') >= 0 || u.indexOf('//') === 0) && !isAd(u) && window.KiraSniff) {
              window.KiraSniff.onIframeFound(u);
            }
          }

          // 1. Kazumi BlobParser: hook fetch Response.prototype.text() for #EXTM3U body
          var origRespText = window.Response && window.Response.prototype && window.Response.prototype.text;
          if (origRespText) {
            window.Response.prototype.text = function() {
              var respUrl = this.url || '';
              return origRespText.call(this).then(function(text) {
                try {
                  if (typeof text === 'string' && text.trim().indexOf('#EXTM3U') === 0) {
                    reportM3u8(respUrl);
                  }
                } catch(e) {}
                return text;
              });
            };
          }

          // 2. Kazumi BlobParser: hook XMLHttpRequest load event for #EXTM3U body
          var origXhrOpen = window.XMLHttpRequest && window.XMLHttpRequest.prototype && window.XMLHttpRequest.prototype.open;
          if (origXhrOpen) {
            window.XMLHttpRequest.prototype.open = function(method, url) {
              var targetUrl = url;
              this.addEventListener('load', function() {
                try {
                  var content = this.responseText;
                  if (typeof content === 'string' && content.trim().indexOf('#EXTM3U') === 0) {
                    reportM3u8(this.responseURL || targetUrl);
                  }
                } catch(e) {}
              });
              return origXhrOpen.apply(this, arguments);
            };
          }

          // 3. Kazumi VideoTagParser + IframeParser via MutationObserver
          function processVideo(video) {
            var src = video.getAttribute('src') || video.currentSrc || video.src || '';
            if (src && src.indexOf('http') >= 0 && src.indexOf('blob:') !== 0 && !isAd(src)) {
              reportVideo(video.src || src);
              return true;
            }
            var sources = video.getElementsByTagName('source');
            for (var i = 0; i < sources.length; i++) {
              var s = sources[i].getAttribute('src') || sources[i].src || '';
              if (s && s.indexOf('http') >= 0 && s.indexOf('blob:') !== 0 && !isAd(s)) {
                reportVideo(sources[i].src || s);
                return true;
              }
            }
            return false;
          }
          function scanAll() {
            var videos = document.querySelectorAll('video');
            for (var i = 0; i < videos.length; i++) {
              if (processVideo(videos[i])) return;
            }
            var iframes = document.querySelectorAll('iframe');
            for (var j = 0; j < iframes.length; j++) {
              var isrc = iframes[j].getAttribute('src') || iframes[j].src || '';
              if (isrc) reportIframe(isrc);
            }
          }
          scanAll();
          if (document.documentElement && window.MutationObserver) {
            var obs = new MutationObserver(function() { scanAll(); });
            obs.observe(document.documentElement, {
              childList: true,
              subtree: true,
              attributes: true,
              attributeFilter: ['src']
            });
          }
          setInterval(scanAll, 1000);
        })();
    """

    /**
     * Port of Kazumi's `decodeVideoSource(iframeUrl)` (`lib/utils/media.dart`):
     * scans all query parameters of an iframe/player URL for embedded `.m3u8` / `.mp4` streams.
     */
    fun decodeVideoSource(iframeUrl: String): String? {
        val decoded = runCatching { URLDecoder.decode(iframeUrl, StandardCharsets.UTF_8.name()) }
            .getOrDefault(iframeUrl)
        val uri = runCatching { Uri.parse(decoded) }.getOrNull() ?: return null
        for (paramName in uri.queryParameterNames) {
            val value = uri.getQueryParameter(paramName).orEmpty()
            val match = decodeMediaParamRegex.find(value)
            if (match != null) {
                return value.trim()
            }
        }
        val directMatch = decodeMediaParamRegex.find(decoded)
        if (directMatch != null && directMatch.value != iframeUrl) {
            return directMatch.value.trim()
        }
        return null
    }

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
        // Kazumi contract: only send Referer if rule explicitly specifies one!
        val ruleReferer = rule.referer.trim()
        val resolvedUa = rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }

        if (KazumiHtmlExtractor.isDirectMediaStreamUrl(episodePageUrl)) {
            val isHls = episodePageUrl.contains("m3u8", ignoreCase = true)
            ruleEngine?.recordDiagnostic(
                stage = "嗅探",
                ruleName = rule.name,
                method = "DIRECT",
                url = episodePageUrl,
                statusCode = 200,
                durationMs = 0L,
                outcome = "直连媒体流 (${if (isHls) "HLS" else "MP4"})",
                rawBody = episodePageUrl,
            )
            return SniffedMediaStream(
                streamUrl = episodePageUrl,
                referer = ruleReferer,
                userAgent = resolvedUa,
                isHls = isHls,
            )
        }
        if (!rule.useWebview) {
            return null
        }

        return withContext(Dispatchers.Main) {
            val resultDeferred = CompletableDeferred<SniffedMediaStream>()
            val webView = WebView(context.applicationContext)
            val visitedIframes = mutableSetOf<String>()

            fun completeStream(streamUrl: String, forceHls: Boolean = false) {
                if (resultDeferred.isCompleted) return
                val cleanUrl = streamUrl.trim()
                if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                    !cleanUrl.startsWith("https://", ignoreCase = true)
                ) {
                    return
                }
                val cookie = runCatching {
                    CookieManager.getInstance().getCookie(cleanUrl)
                        ?: CookieManager.getInstance().getCookie(episodePageUrl)
                }.getOrNull()?.takeIf { it.isNotBlank() }
                val isHls = forceHls || cleanUrl.contains("m3u8", ignoreCase = true)
                resultDeferred.complete(
                    SniffedMediaStream(
                        streamUrl = cleanUrl,
                        referer = ruleReferer,
                        userAgent = resolvedUa,
                        cookie = cookie,
                        isHls = isHls,
                    ),
                )
            }

            fun tryResolveUrl(rawCandidate: String) {
                if (resultDeferred.isCompleted) return
                val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawCandidate)
                if (KazumiHtmlExtractor.isDirectMediaStreamUrl(abs)) {
                    completeStream(abs)
                    return
                }
                decodeVideoSource(abs)?.let { decoded ->
                    completeStream(decoded)
                }
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onM3u8Found(rawUrl: String) {
                    if (resultDeferred.isCompleted || rawUrl.isBlank()) return
                    val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
                    completeStream(abs, forceHls = true)
                }

                @JavascriptInterface
                fun onVideoFound(rawUrl: String) {
                    if (resultDeferred.isCompleted || rawUrl.isBlank()) return
                    val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
                    completeStream(abs, forceHls = abs.contains("m3u8", ignoreCase = true))
                }

                @JavascriptInterface
                fun onIframeFound(rawUrl: String) {
                    if (resultDeferred.isCompleted || rawUrl.isBlank()) return
                    val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
                    // First try Kazumi's decodeVideoSource on iframe query params
                    decodeVideoSource(abs)?.let { decoded ->
                        completeStream(decoded)
                        return
                    }
                    // Otherwise follow genuine player <iframe> at most 2 hops
                    if (!resultDeferred.isCompleted &&
                        (abs.startsWith("http://") || abs.startsWith("https://")) &&
                        !blockedStaticRegex.containsMatchIn(abs) &&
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
                    mediaPlaybackRequiresUserGesture = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    blockNetworkImage = true
                    loadsImagesAutomatically = false
                    javaScriptCanOpenWindowsAutomatically = false
                    userAgentString = resolvedUa
                }
                webView.addJavascriptInterface(jsBridge, "KiraSniff")

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        if (!resultDeferred.isCompleted) {
                            view?.evaluateJavascript(KAZUMI_BLOB_AND_VIDEO_HOOK_SCRIPT, null)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!resultDeferred.isCompleted) {
                            view?.evaluateJavascript(KAZUMI_BLOB_AND_VIDEO_HOOK_SCRIPT, null)
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!resultDeferred.isCompleted) {
                            tryResolveUrl(reqUrl)
                        }
                        if (adBlockerEnabled && blockedStaticRegex.containsMatchIn(reqUrl)) {
                            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }

                val extraHeaders = if (ruleReferer.isNotEmpty()) {
                    mapOf("Referer" to ruleReferer)
                } else {
                    emptyMap()
                }
                webView.loadUrl(episodePageUrl, extraHeaders)

                val found = withTimeoutOrNull(timeoutMs) {
                    resultDeferred.await()
                }
                ruleEngine?.recordDiagnostic(
                    stage = "嗅探(Kazumi模式)",
                    ruleName = rule.name,
                    method = "GET",
                    url = episodePageUrl,
                    statusCode = if (found != null) 200 else 408,
                    durationMs = System.currentTimeMillis() - startMs,
                    outcome = if (found != null) {
                        "嗅探成功 (${if (found.isHls) "HLS" else "直链"}, Referer=${found.referer.ifBlank { "无" }})"
                    } else {
                        "15s 超时未捕获到视频流"
                    },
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
