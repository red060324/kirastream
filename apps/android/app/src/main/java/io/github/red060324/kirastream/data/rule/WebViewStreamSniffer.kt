package io.github.red060324.kirastream.data.rule

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
 * Top-level public JS bridge class kept explicitly in ProGuard/R8 so Android WebView reflection
 * always exposes `@JavascriptInterface` methods in minified Release APKs across all frames.
 */
class KiraSniffJsBridge(
    private val episodePageUrl: String,
    private val onM3u8Callback: (String) -> Unit,
    private val onVideoCallback: (String) -> Unit,
    private val onIframeCallback: (String) -> Unit,
) {
    @JavascriptInterface
    fun onM3u8Found(rawUrl: String) {
        if (rawUrl.isBlank()) return
        val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
        onM3u8Callback(abs)
    }

    @JavascriptInterface
    fun onVideoFound(rawUrl: String) {
        if (rawUrl.isBlank()) return
        val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
        onVideoCallback(abs)
    }

    @JavascriptInterface
    fun onIframeFound(rawUrl: String) {
        if (rawUrl.isBlank()) return
        val abs = KazumiHtmlExtractor.resolveUrl(episodePageUrl, rawUrl)
        onIframeCallback(abs)
    }
}

/**
 * Direct Kotlin port of Kazumi's `VideoWebviewAndroidImpl` (`video_webview_android_impl.dart`):
 * 1. 0ms fast-path for direct `.m3u8`/`.mp4` URLs and query-encoded player URLs (`decodeVideoSource`).
 * 2. Injects `KAZUMI_BLOB_AND_VIDEO_HOOK_SCRIPT` at `DOCUMENT_START` across ALL frames (`*`, both main
 *    document and cross-origin child `<iframe>`s) via `WebViewCompat.addDocumentStartJavaScript`,
 *    preserving `window.parent.MacPlayer` for MacCMS sites (`mgnacg`, `DM84`, `moonci`, `AGE`).
 * 3. Hooks `Response.prototype.text` & `XMLHttpRequest` for `#EXTM3U` bodies, observes `<video>`,
 *    `<source>`, `<iframe>`, and decrypted `window.MacPlayer.PlayUrl`.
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
            if (u && typeof u === 'string' && (u.indexOf('http') === 0 || u.indexOf('//') === 0 || u.indexOf('/') === 0) && !isAd(u) && window.KiraSniff) {
              window.KiraSniff.onM3u8Found(u);
            }
          }
          function reportVideo(u) {
            if (u && typeof u === 'string' && u.indexOf('blob:') !== 0 && (u.indexOf('http') === 0 || u.indexOf('//') === 0) && !isAd(u) && window.KiraSniff) {
              window.KiraSniff.onVideoFound(u);
            }
          }
          function reportIframe(u) {
            if (u && typeof u === 'string' && (u.indexOf('http') >= 0 || u.indexOf('//') === 0 || u.indexOf('/') === 0) && !isAd(u) && window.KiraSniff) {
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
                    reportM3u8(respUrl || window.location.href);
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
                  if (!this.responseType || this.responseType === '' || this.responseType === 'text') {
                    var content = this.responseText;
                    if (typeof content === 'string' && content.trim().indexOf('#EXTM3U') === 0) {
                      reportM3u8(this.responseURL || targetUrl);
                    }
                  }
                } catch(e) {}
              });
              return origXhrOpen.apply(this, arguments);
            };
          }

          // 3. Kazumi VideoTagParser + MacCMS PlayUrl + IframeParser
          function processVideo(video) {
            var src = video.currentSrc || video.src || video.getAttribute('src') || '';
            if (src && src.indexOf('http') === 0 && src.indexOf('blob:') !== 0 && !isAd(src)) {
              reportVideo(src);
              return true;
            }
            var sources = video.getElementsByTagName('source');
            for (var i = 0; i < sources.length; i++) {
              var s = sources[i].src || sources[i].getAttribute('src') || '';
              if (s && s.indexOf('http') === 0 && s.indexOf('blob:') !== 0 && !isAd(s)) {
                reportVideo(s);
                return true;
              }
            }
            return false;
          }
          function scanAll() {
            try {
              if (window.MacPlayer && typeof window.MacPlayer.PlayUrl === 'string') {
                var mp = window.MacPlayer.PlayUrl.trim();
                if ((mp.indexOf('http://') === 0 || mp.indexOf('https://') === 0) &&
                    (mp.indexOf('.m3u8') > 0 || mp.indexOf('.mp4') > 0)) {
                  reportVideo(mp);
                  return;
                }
              }
            } catch(e) {}
            var videos = document.querySelectorAll('video');
            for (var i = 0; i < videos.length; i++) {
              if (processVideo(videos[i])) return;
            }
            var iframes = document.querySelectorAll('iframe');
            for (var j = 0; j < iframes.length; j++) {
              var isrc = iframes[j].src || iframes[j].getAttribute('src') || '';
              if (isrc) reportIframe(isrc);
            }
          }
          scanAll();
          function attachObserver() {
            if (document.documentElement && window.MutationObserver && !window.__kiraObsAttached) {
              window.__kiraObsAttached = true;
              var obs = new MutationObserver(function() { scanAll(); });
              obs.observe(document.documentElement, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['src']
              });
            }
          }
          attachObserver();
          document.addEventListener('DOMContentLoaded', function() { attachObserver(); scanAll(); });
          setInterval(scanAll, 600);
        })();
    """

    /**
     * Port of Kazumi's `decodeVideoSource(iframeUrl)` (`lib/utils/media.dart`):
     * parses query parameters FIRST before whole-URL decoding so embedded `&` tokens stay intact.
     */
    fun decodeVideoSource(iframeUrl: String): String? {
        val rawUri = runCatching { Uri.parse(iframeUrl) }.getOrNull()
        if (rawUri != null && !rawUri.isOpaque) {
            for (paramName in runCatching { rawUri.queryParameterNames }.getOrDefault(emptySet())) {
                val value = runCatching { rawUri.getQueryParameter(paramName) }.getOrNull().orEmpty().trim()
                if (KazumiHtmlExtractor.isDirectMediaStreamUrl(value)) {
                    return value
                }
                val match = decodeMediaParamRegex.find(value)
                if (match != null) {
                    return match.value.trim()
                }
            }
        }
        val decoded = runCatching { URLDecoder.decode(iframeUrl, StandardCharsets.UTF_8.name()) }
            .getOrDefault(iframeUrl)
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
        val ruleReferer = rule.referer.trim()
        val resolvedUa = rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }

        // 0ms Fast-Path #1: Direct .m3u8 / .mp4 media URL
        if (KazumiHtmlExtractor.isDirectMediaStreamUrl(episodePageUrl)) {
            val isHls = episodePageUrl.contains("m3u8", ignoreCase = true)
            ruleEngine?.recordDiagnostic(
                stage = "嗅探(直连)",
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

        // 0ms Fast-Path #2: Player wrapper URL with direct stream in query parameter (e.g. giriGiriLove atom.php?url=...m3u8)
        decodeVideoSource(episodePageUrl)?.let { decodedStream ->
            val isHls = decodedStream.contains("m3u8", ignoreCase = true)
            ruleEngine?.recordDiagnostic(
                stage = "嗅探(参数秒解)",
                ruleName = rule.name,
                method = "DECODE",
                url = episodePageUrl,
                statusCode = 200,
                durationMs = System.currentTimeMillis() - startMs,
                outcome = "0ms 参数秒解 (${if (isHls) "HLS" else "MP4"})",
                rawBody = decodedStream,
            )
            return SniffedMediaStream(
                streamUrl = decodedStream,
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

            val jsBridge = KiraSniffJsBridge(
                episodePageUrl = episodePageUrl,
                onM3u8Callback = { abs -> completeStream(abs, forceHls = true) },
                onVideoCallback = { abs -> completeStream(abs, forceHls = abs.contains("m3u8", ignoreCase = true)) },
                onIframeCallback = { abs ->
                    // Never destroy parent window (breaks MacCMS parent.MacPlayer); only decode embedded stream params
                    decodeVideoSource(abs)?.let { decoded ->
                        completeStream(decoded)
                    }
                },
            )

            try {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    blockNetworkImage = true
                    loadsImagesAutomatically = false
                    javaScriptCanOpenWindowsAutomatically = false
                    userAgentString = resolvedUa
                }
                webView.addJavascriptInterface(jsBridge, "KiraSniff")

                // Inject into ALL frames (main page + cross-origin player iframes) at DOCUMENT_START!
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    runCatching {
                        WebViewCompat.addDocumentStartJavaScript(
                            webView,
                            KAZUMI_BLOB_AND_VIDEO_HOOK_SCRIPT,
                            setOf("*"),
                        )
                    }
                }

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

                    @SuppressLint("WebViewClientOnReceivedSslError")
                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?,
                    ) {
                        // Match Kazumi VideoWebviewAndroidImpl: third-party anime player iframes often
                        // have incomplete intermediate CA chains; proceed only inside isolated headless sniffer.
                        handler?.proceed()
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
