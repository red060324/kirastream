package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class KazumiRuleEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(WebViewCookieJar())
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    internal val diagnostics = DiagnosticTimeline()
    val diagnosticsFlow = diagnostics.entries

    fun clearDiagnostics() = diagnostics.clear()

    internal fun resolveUserAgentFor(rule: KazumiRule, url: String): String {
        WebViewCookieJar.getVerifiedUserAgent(url)?.let { return it }
        WebViewCookieJar.getVerifiedUserAgent(rule.baseURL)?.let { return it }
        return rule.userAgent.ifBlank { DEFAULT_BROWSER_UA }
    }

    fun tryParseHarvestedSearch(rule: KazumiRule, pageHtml: String): List<RuleSearchHit>? {
        if (pageHtml.isBlank() || rule.searchMode == "api" || rule.usePost || requiresVerification(rule, pageHtml)) return null
        val hits = runCatching { KazumiHtmlExtractor.parseSearchResults(pageHtml, rule) }.getOrNull()
        return hits?.takeIf { it.isNotEmpty() }
    }

    suspend fun search(rule: KazumiRule, keyword: String): Result<List<RuleSearchHit>> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val started = diagnostics.begin()
            var statusCode = 0

            runCatching {
                if (rule.searchMode == "api" && rule.searchApiConfig != null) {
                    val (_, code, body) = executeApiRequestDetailed(
                        reqCfg = rule.searchApiConfig.request,
                        vars = mapOf("keyword" to keyword.trim()),
                        rule = rule,
                        onResponse = { statusCode = it },
                    )
                    statusCode = code
                    val hits = ApiRuleExtractor.parseSearch(
                        rawJson = body,
                        config = rule.searchApiConfig,
                        ruleName = rule.name,
                        baseUrl = rule.baseURL,
                        resolveAsUrl = rule.chapterMode != "api",
                    )
                    diagnostics.record(
                        rule.name, if (hits.isEmpty()) DiagnosticEvent.Empty else DiagnosticEvent.Hits,
                        started, statusCode, System.currentTimeMillis() - startMs,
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
                        reqBuilder.url(endpoint)
                            .post(formBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    } else {
                        reqBuilder.url(candidateUrl).get()
                    }

                    httpClient.newCall(reqBuilder.build()).apply { timeout().timeout(20, TimeUnit.SECONDS) }.execute().use { resp ->
                        statusCode = resp.code
                        val rawBody = resp.body?.string().orEmpty()
                        if (requiresVerification(rule, rawBody)) throw VerificationRequired()
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val hits = KazumiHtmlExtractor.parseSearchResults(rawBody, rule)
                        diagnostics.record(
                            rule.name, if (hits.isEmpty()) DiagnosticEvent.Empty else DiagnosticEvent.Hits,
                            started, statusCode, System.currentTimeMillis() - startMs,
                        )
                        hits
                    }
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                diagnostics.record(
                    rule.name, when {
                        err is VerificationRequired -> DiagnosticEvent.Challenge
                        statusCode == 0 && err is java.io.IOException -> DiagnosticEvent.ConnectionFailed
                        else -> DiagnosticEvent.SearchError
                    },
                    started, statusCode, System.currentTimeMillis() - startMs,
                )
            }
        }

    suspend fun fetchChapterRoads(
        rule: KazumiRule,
        detailUrl: String,
        operation: DiagnosticOperation = diagnostics.begin(),
    ): Result<List<RuleChapterRoad>> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            var statusCode = 0

            runCatching {
                if (rule.chapterMode == "api" && rule.chapterApiConfig != null) {
                    val (_, code, body) = executeApiRequestDetailed(
                        reqCfg = rule.chapterApiConfig.request,
                        vars = mapOf("source" to detailUrl, "url" to detailUrl),
                        rule = rule,
                        onResponse = { statusCode = it },
                    )
                    statusCode = code
                    val roads = ApiRuleExtractor.parseChapters(body, rule.chapterApiConfig, rule.baseURL)
                    diagnostics.record(
                        rule.name, if (roads.any { it.episodes.isNotEmpty() }) DiagnosticEvent.Chapters else DiagnosticEvent.NoChapters,
                        operation, statusCode, System.currentTimeMillis() - startMs,
                    )
                    roads
                } else {
                    val normalizedDetailUrl = KazumiHtmlExtractor.resolveUrl(rule.baseURL, detailUrl)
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
                        val rawBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val roads = KazumiHtmlExtractor.parseChapterRoads(rawBody, rule)
                        diagnostics.record(
                            rule.name, if (roads.any { it.episodes.isNotEmpty() }) DiagnosticEvent.Chapters else DiagnosticEvent.NoChapters,
                            operation, statusCode, System.currentTimeMillis() - startMs,
                        )
                        roads
                    }
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                diagnostics.record(
                    rule.name, DiagnosticEvent.ChapterError,
                    operation, statusCode, System.currentTimeMillis() - startMs,
                )
            }
        }

    private fun executeApiRequestDetailed(
        reqCfg: ApiRequestConfig,
        vars: Map<String, String>,
        rule: KazumiRule,
        onResponse: (Int) -> Unit,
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

        httpClient.newCall(reqBuilder.build()).apply { if ("keyword" in vars) timeout().timeout(20, TimeUnit.SECONDS) }.execute().use { resp ->
            onResponse(resp.code)
            val body = resp.body?.string().orEmpty()
            if ("keyword" in vars && requiresVerification(rule, body)) throw VerificationRequired()
            if (!resp.isSuccessful) error("API HTTP ${resp.code}")
            return Triple(finalUrl.toString(), resp.code, body)
        }
    }

    suspend fun fetchRawTextWithFallback(urls: List<String>, expectedHash: String? = null): Result<String> {
        val candidates = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (candidates.isEmpty()) return Result.failure(IllegalArgumentException("empty URL list"))
        var lastError: Throwable? = null
        for (url in candidates) {
            val res = fetchRawText(url, expectedHash)
            if (res.isSuccess && !res.getOrNull().isNullOrBlank()) {
                return res
            }
            lastError = res.exceptionOrNull()
        }
        return Result.failure(lastError ?: java.io.IOException("all mirror candidates failed"))
    }

    suspend fun fetchRawText(url: String, expectedHash: String? = null): Result<String> =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val started = diagnostics.begin()
            var code = 0
            runCatching {
                val req = Request.Builder()
                    .url(url.trim())
                    .header("User-Agent", DEFAULT_BROWSER_UA)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    code = resp.code
                    if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                    val bytes = requireNotNull(resp.body).bytes()
                    require(expectedHash == null || bytes.sha256() == expectedHash) { "文件校验失败" }
                    bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                diagnostics.record(
                    "", DiagnosticEvent.RepositoryError,
                    started, code, System.currentTimeMillis() - startMs,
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
