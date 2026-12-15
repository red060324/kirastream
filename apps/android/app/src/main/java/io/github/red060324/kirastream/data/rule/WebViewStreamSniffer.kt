package io.github.red060324.kirastream.data.rule

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class SniffedMediaStream(
    val streamUrl: String,
    val referer: String,
    val userAgent: String,
    val cookie: String? = null,
    val isHls: Boolean = false,
)

internal class ActiveSniffSession(
    val cacheDir: File,
    val episodePageUrl: String,
    val useLegacyParser: Boolean,
    val ruleReferer: String,
    val resolvedUa: String,
    val deferred: CompletableDeferred<SniffedMediaStream> = CompletableDeferred(),
)

/**
 * Top-level public JS bridge class kept explicitly in ProGuard/R8 so Android WebView reflection
 * always exposes `@JavascriptInterface` methods in minified Release APKs across all frames.
 */
class KiraSniffJsBridge {
    @Volatile
    internal var activeSession: ActiveSniffSession? = null

    @JavascriptInterface
    fun onM3u8Found(resolvedUrl: String, method: String?, body: String?) {
        val session = activeSession ?: return
        if (session.deferred.isCompleted) return
        val cleanMethod = method?.trim()?.uppercase().orEmpty().ifEmpty { "GET" }
        val cleanUrl = resolvedUrl.trim()
        val hasM3u8Body = !body.isNullOrBlank() && body.trimStart().startsWith("#EXTM3U")

        // Kazumi notifySniffedSource: non-GET or Blob playlists cannot be re-fetched by URL via GET,
        // so rewrite relative segment URIs against the manifest URL and play from a local .m3u8 copy.
        val needsLocalFile = hasM3u8Body && (
            cleanMethod != "GET" ||
                cleanUrl.startsWith("blob:", ignoreCase = true) ||
                (!cleanUrl.startsWith("http://", ignoreCase = true) && !cleanUrl.startsWith("https://", ignoreCase = true))
            )

        if (needsLocalFile && body != null) {
            val baseForSegments = if (cleanUrl.startsWith("http://", ignoreCase = true) ||
                cleanUrl.startsWith("https://", ignoreCase = true)
            ) {
                cleanUrl
            } else {
                session.episodePageUrl
            }
            val localFileUri = runCatching {
                M3u8LocalRewriter.writeLocalPlaylist(session.cacheDir, body, baseForSegments)
            }.getOrNull()
            if (!localFileUri.isNullOrBlank()) {
                WebViewStreamSniffer.completeSession(
                    session = session,
                    streamUrl = localFileUri,
                    cookieTargetUrl = baseForSegments,
                    forceHls = true,
                )
                return
            }
        }

        if (cleanUrl.startsWith("http://", ignoreCase = true) ||
            cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            WebViewStreamSniffer.completeSession(
                session = session,
                streamUrl = cleanUrl,
                cookieTargetUrl = cleanUrl,
                forceHls = true,
            )
        }
    }

    @JavascriptInterface
    fun onVideoFound(resolvedUrl: String) {
        val session = activeSession ?: return
        if (session.deferred.isCompleted || resolvedUrl.isBlank()) return
        val cleanUrl = resolvedUrl.trim()
        if (cleanUrl.startsWith("blob:", ignoreCase = true)) return
        if (cleanUrl.startsWith("http://", ignoreCase = true) ||
            cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            WebViewStreamSniffer.completeSession(
                session = session,
                streamUrl = cleanUrl,
                cookieTargetUrl = cleanUrl,
                forceHls = cleanUrl.contains("m3u8", ignoreCase = true),
            )
        }
    }

    @JavascriptInterface
    fun onIframeFound(resolvedIframeUrl: String) {
        val session = activeSession ?: return
        if (session.deferred.isCompleted || resolvedIframeUrl.isBlank()) return
        // Kazumi JSBridgeDebug: decode embedded stream URL from iframe query params without navigating main frame
        WebViewStreamSniffer.decodeVideoSource(resolvedIframeUrl)?.let { decoded ->
            WebViewStreamSniffer.completeSession(
                session = session,
                streamUrl = decoded,
                cookieTargetUrl = decoded,
                forceHls = decoded.contains("m3u8", ignoreCase = true),
            )
        }
    }
}

/**
 * 1:1 Kotlin alignment with Kazumi's `VideoWebviewAndroidImpl` + `WebViewVideoSourceService`:
 * - Reuses a single persistent headless WebView across episodes (unloading to `about:blank` immediately
 *   on resolve) with `mediaPlaybackRequiresUserGesture = true` & `LOAD_NO_CACHE` so the hidden WebView
 *   never auto-plays video in the background or steals bandwidth from ExoPlayer.
 * - Eliminates premature `shouldInterceptRequest` URL guessing and `.jpg` blocking (many anime HLS streams
 *   disguise `.ts` segments as `.jpg`!).
 * - Resolves relative URLs inside JS against each frame's own `window.location.href` (fixing cross-origin
 *   player iframes) and rewrites `POST` / `Blob` `#EXTM3U` manifests into local `.m3u8` files via
 *   [M3u8LocalRewriter].
 */
object WebViewStreamSniffer {
    private val sniffMutex = Mutex()
    private var sharedWebView: WebView? = null
    private val sharedJsBridge = KiraSniffJsBridge()

    private val decodeMediaParamRegex = Regex(
        """(https?://[^\s"'<>]*?\.m3u8[^\s"'<>]*)|(https?://[^\s"'<>]*?\.mp4[^\s"'<>]*)""",
        RegexOption.IGNORE_CASE,
    )

    private const val KAZUMI_UNIFIED_HOOK_SCRIPT = """
        (function() {
          if (window.__kiraKazumiHookedV2) return;
          window.__kiraKazumiHookedV2 = true;

          function isAd(u) {
            if (!u || typeof u !== 'string') return true;
            var l = u.toLowerCase();
            return l.indexOf('googleads') >= 0 ||
                   l.indexOf('googlesyndication') >= 0 ||
                   l.indexOf('doubleclick') >= 0 ||
                   l.indexOf('adtrafficquality') >= 0 ||
                   l.indexOf('prestrain.html') >= 0 ||
                   l.indexOf('prestrain%2ehtml') >= 0 ||
                   l.indexOf('about:blank') === 0;
          }

          function toAbs(u) {
            if (!u || typeof u !== 'string') return '';
            var trimmed = u.trim();
            if (!trimmed) return '';
            if (trimmed.indexOf('blob:') === 0) return trimmed;
            try {
              return new URL(trimmed, window.location.href).href;
            } catch (e) {
              return trimmed;
            }
          }

          function reportM3u8(rawUrl, method, text) {
            var abs = toAbs(rawUrl || window.location.href);
            if (!isAd(abs) && window.KiraSniff) {
              window.KiraSniff.onM3u8Found(abs, method || 'GET', text || '');
            }
          }

          function reportVideo(rawUrl) {
            var abs = toAbs(rawUrl);
            if (abs && abs.indexOf('http') === 0 && abs.indexOf('blob:') !== 0 && !isAd(abs) && window.KiraSniff) {
              window.KiraSniff.onVideoFound(abs);
            }
          }

          function reportIframe(rawUrl) {
            var abs = toAbs(rawUrl);
            if (abs && abs.indexOf('http') === 0 && !isAd(abs) && window.KiraSniff) {
              window.KiraSniff.onIframeFound(abs);
            }
          }

          // 1. Kazumi BlobParser: track fetch method via WeakMap + hook Response.prototype.text() for #EXTM3U
          var fetchMethods = typeof WeakMap !== 'undefined' ? new WeakMap() : null;
          var origFetch = window.fetch;
          if (origFetch && fetchMethods) {
            window.fetch = function(input, init) {
              var method = String((init && init.method) || (input && input.method) || 'GET').toUpperCase();
              return origFetch.apply(window, arguments).then(function(response) {
                try { fetchMethods.set(response, method); } catch(e) {}
                return response;
              });
            };
          }

          var origRespText = window.Response && window.Response.prototype && window.Response.prototype.text;
          if (origRespText) {
            window.Response.prototype.text = function() {
              var self = this;
              return new Promise(function(resolve, reject) {
                origRespText.call(self).then(function(text) {
                  resolve(text);
                  try {
                    if (typeof text === 'string' && text.trim().indexOf('#EXTM3U') === 0) {
                      var m = (fetchMethods && fetchMethods.get(self)) || 'GET';
                      reportM3u8(self.url || window.location.href, m, text);
                    }
                  } catch(e) {}
                }).catch(reject);
              });
            };
          }

          // 2. Kazumi BlobParser: hook XMLHttpRequest load event for #EXTM3U body
          var origXhrOpen = window.XMLHttpRequest && window.XMLHttpRequest.prototype && window.XMLHttpRequest.prototype.open;
          if (origXhrOpen) {
            window.XMLHttpRequest.prototype.open = function(method, url) {
              var reqMethod = String(method || 'GET').toUpperCase();
              var reqUrl = url;
              this.addEventListener('load', function() {
                try {
                  if (!this.responseType || this.responseType === '' || this.responseType === 'text') {
                    var content = this.responseText;
                    if (typeof content === 'string' && content.trim().indexOf('#EXTM3U') === 0) {
                      reportM3u8(this.responseURL || reqUrl, reqMethod, content);
                    }
                  }
                } catch(e) {}
              });
              return origXhrOpen.apply(this, arguments);
            };
          }

          // 3. In-memory decrypted M3U8 Blob hook (catches players that AES-decrypt M3U8 text into new Blob([m3u8]))
          var OrigBlob = window.Blob;
          if (OrigBlob) {
            var WrappedBlob = function(blobParts, options) {
              try {
                if (Array.isArray(blobParts) && blobParts.length > 0 && typeof blobParts[0] === 'string') {
                  var joined = blobParts.join('');
                  if (joined.trim().indexOf('#EXTM3U') === 0) {
                    reportM3u8(window.location.href, 'BLOB', joined);
                  }
                }
              } catch(e) {}
              return options !== undefined ? new OrigBlob(blobParts, options) : new OrigBlob(blobParts);
            };
            WrappedBlob.prototype = OrigBlob.prototype;
            window.Blob = WrappedBlob;
          }

          // 4. Kazumi VideoTagParser + MacCMS PlayUrl + Legacy IframeParser
          function processVideoElement(video) {
            if (!video) return false;
            var attrSrc = video.getAttribute && video.getAttribute('src');
            var propSrc = video.currentSrc || video.src || attrSrc || '';
            if (propSrc && propSrc.indexOf('http') === 0 && propSrc.indexOf('blob:') !== 0 && !isAd(propSrc)) {
              reportVideo(propSrc);
              return true;
            }
            var sources = video.getElementsByTagName ? video.getElementsByTagName('source') : [];
            for (var i = 0; i < sources.length; i++) {
              var s = sources[i].src || (sources[i].getAttribute && sources[i].getAttribute('src')) || '';
              if (s && s.indexOf('http') === 0 && s.indexOf('blob:') !== 0 && !isAd(s)) {
                reportVideo(s);
                return true;
              }
            }
            return false;
          }

          function scanDom() {
            try {
              if (window.MacPlayer && typeof window.MacPlayer.PlayUrl === 'string') {
                var mp = window.MacPlayer.PlayUrl.trim();
                if ((mp.indexOf('http://') === 0 || mp.indexOf('https://') === 0) &&
                    (mp.indexOf('.m3u8') > 0 || mp.indexOf('.mp4') > 0) && !isAd(mp)) {
                  reportVideo(mp);
                  return;
                }
              }
            } catch(e) {}
            var videos = document.querySelectorAll ? document.querySelectorAll('video') : [];
            for (var i = 0; i < videos.length; i++) {
              if (processVideoElement(videos[i])) return;
            }
            var iframes = document.querySelectorAll ? document.querySelectorAll('iframe') : [];
            for (var j = 0; j < iframes.length; j++) {
              var isrc = (iframes[j].getAttribute && iframes[j].getAttribute('src')) || iframes[j].src || '';
              if (isrc) reportIframe(isrc);
            }
          }

          function setupObserver() {
            scanDom();
            var root = document.documentElement || document.body;
            if (root && window.MutationObserver && !window.__kiraDomObsV2) {
              window.__kiraDomObsV2 = true;
              var obs = new MutationObserver(function() { scanDom(); });
              obs.observe(root, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['src']
              });
            }
          }

          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', setupObserver);
          } else {
            setupObserver();
          }
          setInterval(scanDom, 700);
        })();
    """

    internal fun completeSession(
        session: ActiveSniffSession,
        streamUrl: String,
        cookieTargetUrl: String,
        forceHls: Boolean,
    ) {
        if (session.deferred.isCompleted) return
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.isEmpty()) return
        val cookie = runCatching {
            CookieManager.getInstance().getCookie(cookieTargetUrl)
                ?: CookieManager.getInstance().getCookie(session.episodePageUrl)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val isHls = forceHls || cleanUrl.contains("m3u8", ignoreCase = true)
        session.deferred.complete(
            SniffedMediaStream(
                streamUrl = cleanUrl,
                referer = session.ruleReferer,
                userAgent = session.resolvedUa,
                cookie = cookie,
                isHls = isHls,
            ),
        )
    }

    /**
     * Port of Kazumi's `decodeVideoSource(iframeUrl)` (`lib/utils/media.dart`):
     * extracts embedded direct `.m3u8`/`.mp4` URLs from wrapper query parameters.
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
    private fun getOrCreateSharedWebView(appContext: Context): WebView {
        sharedWebView?.let { return it }
        val wv = WebView(appContext)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // Match Kazumi VideoWebviewAndroidImpl: MUST require user gesture so hidden WebView
            // never autoplays video in background and competes with ExoPlayer for CDN bandwidth!
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            blockNetworkImage = true
            loadsImagesAutomatically = false
            javaScriptCanOpenWindowsAutomatically = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
            userAgentString = KazumiRuleEngine.DEFAULT_BROWSER_UA
        }
        wv.addJavascriptInterface(sharedJsBridge, "KiraSniff")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    KAZUMI_UNIFIED_HOOK_SCRIPT,
                    setOf("*"),
                )
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url != null && !url.startsWith("about:blank") &&
                    sharedJsBridge.activeSession?.deferred?.isCompleted == false
                ) {
                    view?.evaluateJavascript(KAZUMI_UNIFIED_HOOK_SCRIPT, null)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && !url.startsWith("about:blank") &&
                    sharedJsBridge.activeSession?.deferred?.isCompleted == false
                ) {
                    view?.evaluateJavascript(KAZUMI_UNIFIED_HOOK_SCRIPT, null)
                }
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?,
            ) {
                handler?.proceed()
            }
        }
        sharedWebView = wv
        return wv
    }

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
        val verifiedUa = WebViewCookieJar.getVerifiedUserAgent(episodePageUrl)
            ?: WebViewCookieJar.getVerifiedUserAgent(rule.baseURL)
        val resolvedUa = verifiedUa ?: rule.userAgent.ifBlank { KazumiRuleEngine.DEFAULT_BROWSER_UA }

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

        // 0ms Fast-Path #2: Wrapper URL with direct media URL in query parameter (e.g. giriGiriLove atom.php?url=...m3u8)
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

        val appCtx = context.applicationContext
        return sniffMutex.withLock {
            withContext(Dispatchers.Main) {
                val webView = getOrCreateSharedWebView(appCtx)
                val session = ActiveSniffSession(
                    cacheDir = appCtx.cacheDir,
                    episodePageUrl = episodePageUrl,
                    useLegacyParser = rule.useLegacyParser,
                    ruleReferer = ruleReferer,
                    resolvedUa = resolvedUa,
                )
                sharedJsBridge.activeSession = session

                try {
                    // Kazumi unloadPage() before starting new episode load
                    webView.stopLoading()
                    webView.settings.userAgentString = resolvedUa

                    val extraHeaders = if (ruleReferer.isNotEmpty()) {
                        mapOf("Referer" to ruleReferer)
                    } else {
                        emptyMap()
                    }
                    webView.loadUrl(episodePageUrl, extraHeaders)

                    val found = withTimeoutOrNull(timeoutMs) {
                        session.deferred.await()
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
                    if (sharedJsBridge.activeSession === session) {
                        sharedJsBridge.activeSession = null
                    }
                    // Immediately unload to about:blank (like Kazumi unloadPage()) without destroying
                    // the WebView instance so zero background network/CPU continues and next episode is warm.
                    runCatching {
                        webView.stopLoading()
                        webView.loadUrl("about:blank")
                    }
                }
            }
        }
    }
}
