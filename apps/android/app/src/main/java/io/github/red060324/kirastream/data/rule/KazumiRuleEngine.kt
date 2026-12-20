package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class RuleDiagnosticEntry(
    val time: String,
    val stage: String, // "搜索" | "选集" | "嗅探" | "仓库"
    val ruleName: String,
    val method: String,
    val url: String,
    val statusCode: Int,
    val durationMs: Long,
    val outcome: String,
    val snippet: String = "",
) {
    val statusLabel: String
        get() = if (statusCode in 100..599) "HTTP $statusCode" else "本地"
}

class KazumiRuleEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(WebViewCookieJar())
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    private val _diagnosticsFlow = MutableStateFlow<List<RuleDiagnosticEntry>>(emptyList())
    val diagnosticsFlow: StateFlow<List<RuleDiagnosticEntry>> = _diagnosticsFlow.asStateFlow()

    fun recordDiagnostic(
        stage: String,
        ruleName: String,
        method: String,
        url: String,
        statusCode: Int,
        durationMs: Long,
        outcome: String,
        rawBody: String = "",
    ) {
        val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val cleanedSnippet = rawBody
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(220)
        val entry = RuleDiagnosticEntry(
            time = nowStr,
            stage = stage,
            ruleName = ruleName,
            method = method,
            url = url,
            statusCode = statusCode,
            durationMs = durationMs,
            outcome = outcome,
            snippet = cleanedSnippet,
        )
        _diagnosticsFlow.update { prev ->
            (listOf(entry) + prev).take(40)
        }
    }

    fun clearDiagnostics() {
        _diagnosticsFlow.value = emptyList()
    }

    private fun resolveUserAgentFor(rule: KazumiRule, url: String): String {
        WebViewCookieJar.getVerifiedUserAgent(url)?.let { return it }
        WebViewCookieJar.getVerifiedUserAgent(rule.baseURL)?.let { return it }
        return rule.userAgent.ifBlank { DEFAULT_BROWSER_UA }
    }

    fun tryParseHarvestedSearch(rule: KazumiRule, pageHtml: String): List<RuleSearchHit>? {
        if (pageHtml.isBlank() || rule.searchMode == "api" || rule.usePost) return null
        val hits = runCatching { KazumiHtmlExtractor.parseSearchResults(pageHtml, rule) }.getOrNull()
        return hits?.takeIf { it.isNotEmpty() }
    }

    suspend fun search(rule: KazumiRule, keyword: String): Result<List<RuleSearchHit>> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            var targetUrl = rule.baseURL
            var method = if (rule.usePost) "POST" else "GET"
            var statusCode = 0
            var rawBody = ""

            runCatching {
                if (rule.searchMode == "api" && rule.searchApiConfig != null) {
                    method = rule.searchApiConfig.request.method.uppercase()
                    val (url, code, body) = executeApiRequestDetailed(
                        reqCfg = rule.searchApiConfig.request,
                        vars = mapOf("keyword" to keyword.trim()),
                        rule = rule,
                    )
                    targetUrl = url
                    statusCode = code
                    rawBody = body
                    val hits = ApiRuleExtractor.parseSearch(
                        rawJson = body,
                        config = rule.searchApiConfig,
                        ruleName = rule.name,
                        baseUrl = rule.baseURL,
                        resolveAsUrl = rule.chapterMode != "api",
                    )
                    recordDiagnostic(
                        stage = "搜索(API)",
                        ruleName = rule.name,
                        method = method,
                        url = targetUrl,
                        statusCode = statusCode,
                        durationMs = System.currentTimeMillis() - startMs,
                        outcome = buildOutcomeHint(hits.size, rawBody),
                        rawBody = rawBody,
                    )
                    hits
                } else {
                    val encodedKw = ApiRuleExtractor.encodeUriComponent(keyword.trim())
                    val candidateUrl = if (rule.usePost && rule.searchURL.contains("?")) {
                        rule.searchURL.substringBefore("?")
                    } else {
                        rule.searchURL.replace("@keyword", encodedKw)
                    }
                    val reqBuilder = Request.Builder()
                        .header("User-Agent", resolveUserAgentFor(rule, candidateUrl))
                        .header("Accept-Language", DEFAULT_ACCEPT_LANGUAGE)
                        .header("Connection", "keep-alive")
                        .header("Referer", rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" })

                    if (rule.usePost && rule.searchURL.contains("?")) {
                        val endpoint = rule.searchURL.substringBefore("?")
                        val formBody = rule.searchURL.substringAfter("?").replace("@keyword", encodedKw)
                        targetUrl = endpoint
                        method = "POST"
                        reqBuilder.url(endpoint)
                            .post(formBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    } else {
                        targetUrl = rule.searchURL.replace("@keyword", encodedKw)
                        method = "GET"
                        reqBuilder.url(targetUrl).get()
                    }

                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        statusCode = resp.code
                        rawBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val hits = KazumiHtmlExtractor.parseSearchResults(rawBody, rule)
                        recordDiagnostic(
                            stage = "搜索(XPath)",
                            ruleName = rule.name,
                            method = method,
                            url = targetUrl,
                            statusCode = statusCode,
                            durationMs = System.currentTimeMillis() - startMs,
                            outcome = buildOutcomeHint(hits.size, rawBody),
                            rawBody = rawBody,
                        )
                        hits
                    }
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (err is ApiResponseFailure) statusCode = err.status
                recordDiagnostic(
                    stage = "搜索",
                    ruleName = rule.name,
                    method = method,
                    url = targetUrl,
                    statusCode = statusCode,
                    durationMs = System.currentTimeMillis() - startMs,
                    outcome = "失败: ${err.message ?: err.javaClass.simpleName}",
                    rawBody = rawBody,
                )
            }
        }

    suspend fun fetchChapterRoads(rule: KazumiRule, detailUrl: String): Result<List<RuleChapterRoad>> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            var targetUrl = detailUrl
            var method = "GET"
            var statusCode = 0
            var rawBody = ""

            runCatching {
                if (rule.chapterMode == "api" && rule.chapterApiConfig != null) {
                    method = rule.chapterApiConfig.request.method.uppercase()
                    val (url, code, body) = executeApiRequestDetailed(
                        reqCfg = rule.chapterApiConfig.request,
                        vars = mapOf("source" to detailUrl, "url" to detailUrl),
                        rule = rule,
                    )
                    targetUrl = url
                    statusCode = code
                    rawBody = body
                    val roads = ApiRuleExtractor.parseChapters(body, rule.chapterApiConfig, rule.baseURL)
                    val epTotal = roads.sumOf { it.episodes.size }
                    recordDiagnostic(
                        stage = "选集(API)",
                        ruleName = rule.name,
                        method = method,
                        url = targetUrl,
                        statusCode = statusCode,
                        durationMs = System.currentTimeMillis() - startMs,
                        outcome = "解析到 ${roads.size} 条线路 / 共 $epTotal 集",
                        rawBody = rawBody,
                    )
                    roads
                } else {
                    val normalizedDetailUrl = KazumiHtmlExtractor.resolveUrl(rule.baseURL, detailUrl)
                    targetUrl = normalizedDetailUrl
                    val req = Request.Builder()
                        .url(normalizedDetailUrl)
                        .header("User-Agent", resolveUserAgentFor(rule, normalizedDetailUrl))
                        .header("Accept-Language", DEFAULT_ACCEPT_LANGUAGE)
                        .header("Connection", "keep-alive")
                        .header("Referer", rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" })
                        .get()
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        statusCode = resp.code
                        rawBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val roads = KazumiHtmlExtractor.parseChapterRoads(rawBody, rule)
                        val epTotal = roads.sumOf { it.episodes.size }
                        recordDiagnostic(
                            stage = "选集(XPath)",
                            ruleName = rule.name,
                            method = "GET",
                            url = detailUrl,
                            statusCode = statusCode,
                            durationMs = System.currentTimeMillis() - startMs,
                            outcome = "解析到 ${roads.size} 条线路 / 共 $epTotal 集",
                            rawBody = rawBody,
                        )
                        roads
                    }
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (err is ApiResponseFailure) statusCode = err.status
                recordDiagnostic(
                    stage = "选集",
                    ruleName = rule.name,
                    method = method,
                    url = targetUrl,
                    statusCode = statusCode,
                    durationMs = System.currentTimeMillis() - startMs,
                    outcome = "失败: ${err.message ?: err.javaClass.simpleName}",
                    rawBody = rawBody,
                )
            }
        }

    private fun buildOutcomeHint(hitCount: Int, rawBody: String): String {
        if (hitCount > 0) return "命中 $hitCount 条"
        val lower = rawBody.lowercase()
        return when {
            lower.contains("cf-turnstile") || lower.contains("just a moment") || lower.contains("cloudflare") ->
                "0 条（疑似触发 Cloudflare 人机验证，可点「浏览器打开」确认）"
            lower.contains("验证码") || lower.contains("captcha") || lower.contains("访问过于频繁") ->
                "0 条（站点要求输入验证码或触发反爬频率限制）"
            rawBody.isBlank() ->
                "0 条（站点返回空响应）"
            else ->
                "0 条（可尝试点击上方简称/改词重搜）"
        }
    }

    private class ApiResponseFailure(val status: Int) : java.io.IOException("API HTTP $status")

    private fun executeApiRequestDetailed(
        reqCfg: ApiRequestConfig,
        vars: Map<String, String>,
        rule: KazumiRule,
    ): Triple<String, Int, String> {
        val renderedUrl = ApiRuleExtractor.renderTemplate(reqCfg.url, vars, urlEncode = true)
        val httpUrlBuilder = (renderedUrl.toHttpUrlOrNull() ?: error("无效 API URL: $renderedUrl")).newBuilder()
        reqCfg.query.forEach { (k, v) ->
            httpUrlBuilder.addQueryParameter(k, ApiRuleExtractor.renderTemplate(v, vars, urlEncode = false))
        }
        val finalUrl = httpUrlBuilder.build()

        val reqBuilder = Request.Builder()
            .url(finalUrl)
            .header("User-Agent", resolveUserAgentFor(rule, finalUrl.toString()))
            .header("Accept-Language", DEFAULT_ACCEPT_LANGUAGE)
            .header("Connection", "keep-alive")
            .header("Referer", rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" })
        reqCfg.headers.forEach { (k, v) ->
            reqBuilder.header(k, ApiRuleExtractor.renderTemplate(v, vars, urlEncode = false))
        }

        if (reqCfg.method.equals("POST", ignoreCase = true)) {
            val renderedBody = ApiRuleExtractor.renderTemplate(reqCfg.body, vars, urlEncode = false)
            val mediaType = if (reqCfg.bodyType == "json") {
                "application/json; charset=utf-8".toMediaType()
            } else {
                "application/x-www-form-urlencoded".toMediaType()
            }
            reqBuilder.post(renderedBody.toRequestBody(mediaType))
        } else {
            reqBuilder.get()
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiResponseFailure(resp.code)
            return Triple(finalUrl.toString(), resp.code, body)
        }
    }

    suspend fun fetchRawTextWithFallback(urls: List<String>): Result<String> {
        val candidates = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (candidates.isEmpty()) return Result.failure(IllegalArgumentException("empty URL list"))
        var lastError: Throwable? = null
        for (url in candidates) {
            val res = fetchRawText(url)
            if (res.isSuccess && !res.getOrNull().isNullOrBlank()) {
                return res
            }
            lastError = res.exceptionOrNull()
        }
        return Result.failure(lastError ?: IllegalStateException("all mirror candidates failed"))
    }

    suspend fun fetchRawText(url: String): Result<String> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            var code = 0
            runCatching {
                val req = Request.Builder()
                    .url(url.trim())
                    .header("User-Agent", DEFAULT_BROWSER_UA)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    code = resp.code
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }.onFailure { err ->
                recordDiagnostic(
                    stage = "仓库",
                    ruleName = "RemoteRepo",
                    method = "GET",
                    url = url.trim(),
                    statusCode = code,
                    durationMs = System.currentTimeMillis() - startMs,
                    outcome = "拉取失败: ${err.message}",
                )
            }
        }

    companion object {
        // Matches Kazumi's `userAgentsList` (Desktop Chrome 141): ensures sites serve Desktop HTML5
        // markup and players rather than WAP mobile redirects that break XPath selectors.
        const val DEFAULT_BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        const val DEFAULT_ACCEPT_LANGUAGE =
            "zh-CN,zh;q=0.9,en;q=0.8,en-GB;q=0.7,en-US;q=0.6"
    }
}
