package io.github.red060324.kirastream.ui.detail

import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.red060324.kirastream.data.rule.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
internal fun VerificationDialog(
    rule: KazumiRule,
    word: String,
    engine: KazumiRuleEngine,
    finish: (List<RuleSearchHit>?, String) -> Unit,
    dismiss: () -> Unit,
) {
    val targetUrl = remember(rule, word) {
        if (rule.searchMode == "api" || rule.searchURL.isBlank()) rule.baseURL
        else rule.searchURL.replace("@keyword", ApiRuleExtractor.encodeUriComponent(word))
    }
    val ua = engine.resolveUserAgentFor(rule, targetUrl)
    var page by remember { mutableStateOf<WebView?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var closed by remember { mutableStateOf(false) }

    fun close(hits: List<RuleSearchHit>?) {
        if (closed) return
        closed = true
        finish(hits, targetUrl)
    }
    fun cancel() {
        if (!closed) {
            closed = true
            dismiss()
        }
    }
    // Only a parseable, same-query GET result can complete without a tap.
    // A challenge can update its DOM without triggering another navigation.
    LaunchedEffect(page, revision, loading, error) {
        val view = page ?: return@LaunchedEffect
        val version = revision
        if (loading) {
            delay(15_000)
            if (loading && version == revision) {
                error = "网页加载超时，请重试"
                loading = false
                view.stopLoading()
            }
            return@LaunchedEffect
        }
        if (rule.usePost || rule.searchMode == "api" || !rule.searchURL.contains("@keyword")) return@LaunchedEffect
        while (!closed && version == revision && error == null) {
            if (!sameQueryPage(targetUrl, view.url.orEmpty())) {
                delay(1200)
                continue
            }
            val encoded = suspendCancellableCoroutine<String?> { continuation ->
                view.evaluateJavascript(
                    "(() => { const html = document.documentElement?.outerHTML; return html?.length <= 524288 ? html : null })()",
                ) { continuation.resume(it) }
            }
            val hits = withContext(Dispatchers.Default) {
                val html = runCatching { Json.decodeFromString<String>(encoded ?: "null") }.getOrNull()
                html?.let { engine.tryParseHarvestedSearch(rule, it) }
            }
            if (!hits.isNullOrEmpty() && version == revision && !loading && error == null &&
                sameQueryPage(targetUrl, view.url.orEmpty())) {
                close(hits)
                return@LaunchedEffect
            }
            delay(1200)
        }
    }
    AlertDialog(
        onDismissRequest = ::cancel,
        title = { Text("网站验证 · ${rule.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(error ?: if (loading) "加载中…" else "请在网页中完成验证。未自动返回时，可重新检索。",
                    style = MaterialTheme.typography.bodySmall)
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                    factory = { context ->
                        WebView(context).apply {
                            page = this
                            CookieManager.getInstance().setAcceptCookie(true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.userAgentString = ua
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    revision++
                                    loading = true
                                    error = null
                                }
                                override fun onPageFinished(view: WebView, url: String?) {
                                    if (view.url == url) loading = false
                                }
                                override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                                    if (request.isForMainFrame) {
                                        error = "网页加载失败，请重试"
                                        loading = false
                                    }
                                }
                            }
                            loadUrl(targetUrl)
                        }
                    },
                    onRelease = { view ->
                        closed = true
                        page = null
                        view.webViewClient = WebViewClient()
                        view.stopLoading()
                        view.destroy()
                    },
                )
            }
        },
        confirmButton = {
            if (error != null) {
                TextButton(onClick = { page?.loadUrl(targetUrl) }) { Text("重新加载") }
            } else {
                Button(enabled = !loading && !closed, onClick = { close(null) }) { Text("我已完成，重新检索") }
            }
        },
        dismissButton = { TextButton(onClick = ::cancel) { Text("取消") } },
    )
}
