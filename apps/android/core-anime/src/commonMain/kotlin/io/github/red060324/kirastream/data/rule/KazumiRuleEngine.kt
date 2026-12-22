package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.NoOpPlatformCookieStore
import io.github.red060324.kirastream.core.PlatformCookieStore
import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.core.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException

class KazumiRuleEngine(
    private val cookieStore: PlatformCookieStore = NoOpPlatformCookieStore,
    httpClient: HttpClient? = null,
) {
    private val ownsClient: Boolean = httpClient == null
    private val client: HttpClient = httpClient ?: createPlatformHttpClient(
        followRedirects = false,
        connectTimeoutMs = 8_000L,
        socketTimeoutMs = 10_000L,
    )

    val diagnostics = DiagnosticTimeline()
    val diagnosticsFlow = diagnostics.entries

    fun clearDiagnostics() = diagnostics.clear()

    fun resolveUserAgentFor(rule: KazumiRule, url: String): String {
        cookieStore.getVerifiedUserAgent(url)?.let { return it }
        cookieStore.getVerifiedUserAgent(rule.baseURL)?.let { return it }
        return rule.userAgent.ifBlank { DEFAULT_BROWSER_UA }
    }

    fun tryParseHarvestedSearch(rule: KazumiRule, pageHtml: String): List<RuleSearchHit>? {
        if (pageHtml.isBlank() || rule.searchMode == "api" || rule.usePost || requiresVerification(rule, pageHtml)) return null
        val hits = runCatching { KazumiHtmlExtractor.parseSearchResults(pageHtml, rule) }.getOrNull()
        return hits?.takeIf { it.isNotEmpty() }
    }

    suspend fun search(rule: KazumiRule, keyword: String): Result<List<RuleSearchHit>> =
        withContext(Dispatchers.IO) {
            val startMs = currentTimeMillis()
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
                        rule.name,
                        if (hits.isEmpty()) DiagnosticEvent.Empty else DiagnosticEvent.Hits,
                        started,
                        statusCode,
                        currentTimeMillis() - startMs,
                    )
                    hits
                } else {
                    val encodedKw = ApiRuleExtractor.encodeUriComponent(keyword.trim())
                    val isFormPost = rule.usePost && rule.searchURL.contains("?")
                    val endpoint = if (isFormPost) {
                        rule.searchURL.substringBefore("?")
                    } else {
                        rule.searchURL.replace("@keyword", encodedKw)
                    }
                    val formBody = if (isFormPost) {
                        rule.searchURL.substringAfter("?").replace("@keyword", encodedKw)
                    } else {
                        null
                    }
                    val headers = linkedMapOf(
                        HttpHeaders.UserAgent to resolveUserAgentFor(rule, endpoint),
                        HttpHeaders.AcceptLanguage to DEFAULT_ACCEPT_LANGUAGE,
                        HttpHeaders.Referrer to rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" },
                    )

                    val resp = sendWithPerHopCookiesAndRedirects(
                        initialUrl = endpoint,
                        initialMethod = if (isFormPost) HttpMethod.Post else HttpMethod.Get,
                        headers = headers,
                        body = formBody,
                        bodyContentType = if (isFormPost) ContentType.Application.FormUrlEncoded else null,
                        timeoutMs = SEARCH_TIMEOUT_MS,
                        useCookies = true,
                        uaRule = rule,
                    )
                    statusCode = resp.status.value
                    val rawBody = resp.bodyAsText()
                    if (requiresVerification(rule, rawBody)) throw VerificationRequired()
                    if (statusCode !in 200..299) error("HTTP $statusCode")
                    val hits = KazumiHtmlExtractor.parseSearchResults(rawBody, rule)
                    diagnostics.record(
                        rule.name,
                        if (hits.isEmpty()) DiagnosticEvent.Empty else DiagnosticEvent.Hits,
                        started,
                        statusCode,
                        currentTimeMillis() - startMs,
                    )
                    hits
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                diagnostics.record(
                    rule.name,
                    when {
                        err is VerificationRequired -> DiagnosticEvent.Challenge
                        statusCode == 0 && err is IOException -> DiagnosticEvent.ConnectionFailed
                        else -> DiagnosticEvent.SearchError
                    },
                    started,
                    statusCode,
                    currentTimeMillis() - startMs,
                )
            }
        }

    suspend fun fetchChapterRoads(
        rule: KazumiRule,
        detailUrl: String,
        operation: DiagnosticOperation = diagnostics.begin(),
    ): Result<List<RuleChapterRoad>> =
        withContext(Dispatchers.IO) {
            val startMs = currentTimeMillis()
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
                        rule.name,
                        if (roads.any { it.episodes.isNotEmpty() }) DiagnosticEvent.Chapters else DiagnosticEvent.NoChapters,
                        operation,
                        statusCode,
                        currentTimeMillis() - startMs,
                    )
                    roads
                } else {
                    val normalizedDetailUrl = KazumiHtmlExtractor.resolveUrl(rule.baseURL, detailUrl)
                    val headers = linkedMapOf(
                        HttpHeaders.UserAgent to resolveUserAgentFor(rule, normalizedDetailUrl),
                        HttpHeaders.AcceptLanguage to DEFAULT_ACCEPT_LANGUAGE,
                        HttpHeaders.Referrer to rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" },
                    )
                    val resp = sendWithPerHopCookiesAndRedirects(
                        initialUrl = normalizedDetailUrl,
                        initialMethod = HttpMethod.Get,
                        headers = headers,
                        timeoutMs = null,
                        useCookies = true,
                        uaRule = rule,
                    )
                    statusCode = resp.status.value
                    val rawBody = resp.bodyAsText()
                    if (statusCode !in 200..299) error("HTTP $statusCode")
                    val roads = KazumiHtmlExtractor.parseChapterRoads(rawBody, rule)
                    diagnostics.record(
                        rule.name,
                        if (roads.any { it.episodes.isNotEmpty() }) DiagnosticEvent.Chapters else DiagnosticEvent.NoChapters,
                        operation,
                        statusCode,
                        currentTimeMillis() - startMs,
                    )
                    roads
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                diagnostics.record(
                    rule.name,
                    DiagnosticEvent.ChapterError,
                    operation,
                    statusCode,
                    currentTimeMillis() - startMs,
                )
            }
        }

    private suspend fun executeApiRequestDetailed(
        reqCfg: ApiRequestConfig,
        vars: Map<String, String>,
        rule: KazumiRule,
        onResponse: (Int) -> Unit,
    ): Triple<String, Int, String> {
        val renderedUrl = ApiRuleExtractor.renderTemplate(reqCfg.url, vars, urlEncode = true)
        UrlUtils.parseStrictHttpUrl(renderedUrl) ?: error("无效 API URL: $renderedUrl")

        val finalUrl = buildUrlWithQuery(renderedUrl, reqCfg.query, vars)
        val headers = linkedMapOf(
            HttpHeaders.UserAgent to resolveUserAgentFor(rule, finalUrl),
            HttpHeaders.AcceptLanguage to DEFAULT_ACCEPT_LANGUAGE,
            HttpHeaders.Referrer to rule.referer.ifBlank { "${rule.baseURL.trimEnd('/')}/" },
        )
        reqCfg.headers.forEach { (k, v) ->
            if (!k.equals(HttpHeaders.Connection, ignoreCase = true) && !k.equals(HttpHeaders.Cookie, ignoreCase = true)) {
                headers[k] = ApiRuleExtractor.renderTemplate(v, vars, urlEncode = false)
            }
        }

        val isPost = reqCfg.method.equals("POST", ignoreCase = true)
        val renderedBody = if (isPost) ApiRuleExtractor.renderTemplate(reqCfg.body, vars, urlEncode = false) else null
        val contentType = if (isPost) {
            if (reqCfg.bodyType == "json") ContentType.Application.Json else ContentType.Application.FormUrlEncoded
        } else {
            null
        }
        val searchTimeout = if ("keyword" in vars) SEARCH_TIMEOUT_MS else null

        val hasCustomApiUa = reqCfg.headers.keys.any { it.equals(HttpHeaders.UserAgent, ignoreCase = true) }
        val resp = sendWithPerHopCookiesAndRedirects(
            initialUrl = finalUrl,
            initialMethod = if (isPost) HttpMethod.Post else HttpMethod.Get,
            headers = headers,
            body = renderedBody,
            bodyContentType = contentType,
            timeoutMs = searchTimeout,
            useCookies = true,
            uaRule = if (hasCustomApiUa) null else rule,
        )
        val code = resp.status.value
        onResponse(code)
        val body = resp.bodyAsText()
        if ("keyword" in vars && requiresVerification(rule, body)) throw VerificationRequired()
        if (code !in 200..299) error("API HTTP $code")
        return Triple(finalUrl, code, body)
    }

    private fun buildUrlWithQuery(
        baseUrl: String,
        query: Map<String, String>,
        vars: Map<String, String>,
    ): String {
        if (query.isEmpty()) return baseUrl
        val sep = if (baseUrl.contains("?")) "&" else "?"
        val encoded = query.entries.joinToString("&") { (k, v) ->
            val rendered = ApiRuleExtractor.renderTemplate(v, vars, urlEncode = false)
            "${UrlUtils.percentEncodeComponent(k)}=${UrlUtils.percentEncodeComponent(rendered)}"
        }
        return "$baseUrl$sep$encoded"
    }

    private suspend fun sendWithPerHopCookiesAndRedirects(
        initialUrl: String,
        initialMethod: HttpMethod,
        headers: Map<String, String>,
        body: String? = null,
        bodyContentType: ContentType? = null,
        timeoutMs: Long? = null,
        useCookies: Boolean = true,
        uaRule: KazumiRule? = null,
    ): HttpResponse {
        var currentUrl = initialUrl
        var currentMethod = initialMethod
        var currentBody = body
        var currentContentType = bodyContentType

        for (hop in 0 until MAX_REDIRECTS) {
            val resp = client.request(currentUrl) {
                method = currentMethod
                if (timeoutMs != null) {
                    timeout {
                        requestTimeoutMillis = timeoutMs
                        socketTimeoutMillis = timeoutMs
                    }
                }
                headers.forEach { (k, v) ->
                    if (!k.equals(HttpHeaders.Connection, ignoreCase = true) &&
                        !k.equals(HttpHeaders.Cookie, ignoreCase = true) &&
                        !(uaRule != null && k.equals(HttpHeaders.UserAgent, ignoreCase = true))
                    ) {
                        header(k, v)
                    }
                }
                if (uaRule != null) {
                    header(HttpHeaders.UserAgent, resolveUserAgentFor(uaRule, currentUrl))
                }
                if (useCookies) {
                    this.headers.remove(HttpHeaders.Cookie)
                    val hopCookie = cookieStore.loadCookieHeader(currentUrl)
                    if (!hopCookie.isNullOrBlank()) {
                        header(HttpHeaders.Cookie, hopCookie)
                    }
                }
                if (currentBody != null && currentMethod == HttpMethod.Post) {
                    if (currentContentType != null) contentType(currentContentType)
                    setBody(currentBody)
                }
            }

            if (useCookies) {
                val setCookies = resp.headers.getAll(HttpHeaders.SetCookie).orEmpty()
                if (setCookies.isNotEmpty()) {
                    cookieStore.saveSetCookies(currentUrl, setCookies)
                }
            }

            val code = resp.status.value
            val location = resp.headers[HttpHeaders.Location]
            if (code in REDIRECT_CODES && !location.isNullOrBlank()) {
                val nextUrl = UrlUtils.resolveRelativeUrl(currentUrl, location)
                if (nextUrl.isNotBlank()) {
                    if (code == 301 || code == 302 || code == 303) {
                        if (currentMethod == HttpMethod.Post) {
                            currentMethod = HttpMethod.Get
                            currentBody = null
                            currentContentType = null
                        }
                    }
                    currentUrl = nextUrl
                    continue
                }
            }
            return resp
        }
        throw IOException("Too many redirects ($MAX_REDIRECTS)")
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
        return Result.failure(lastError ?: IOException("all mirror candidates failed"))
    }

    suspend fun fetchRawText(url: String, expectedHash: String? = null): Result<String> =
        withContext(Dispatchers.IO) {
            val startMs = currentTimeMillis()
            val started = diagnostics.begin()
            var code = 0
            runCatching {
                val resp = sendWithPerHopCookiesAndRedirects(
                    initialUrl = url.trim(),
                    initialMethod = HttpMethod.Get,
                    headers = mapOf(HttpHeaders.UserAgent to DEFAULT_BROWSER_UA),
                    timeoutMs = null,
                    useCookies = false,
                )
                code = resp.status.value
                if (code !in 200..299) throw IOException("HTTP $code")
                val bytes = resp.bodyAsBytes()
                require(expectedHash == null || bytes.sha256() == expectedHash) { "文件校验失败" }
                bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                diagnostics.record(
                    "",
                    DiagnosticEvent.RepositoryError,
                    started,
                    code,
                    currentTimeMillis() - startMs,
                )
            }
        }

    fun close() {
        if (ownsClient) {
            runCatching { client.close() }
        }
    }

    companion object {
        const val SEARCH_TIMEOUT_MS = 20_000L
        private const val MAX_REDIRECTS = 10
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        // Matches Kazumi's `userAgentsList` (Desktop Chrome 141): ensures sites serve Desktop HTML5
        // markup and players rather than WAP mobile redirects that break XPath selectors.
        const val DEFAULT_BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        const val DEFAULT_ACCEPT_LANGUAGE =
            "zh-CN,zh;q=0.9,en;q=0.8,en-GB;q=0.7,en-US;q=0.6"
    }
}
