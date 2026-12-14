package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class KazumiRuleEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    suspend fun search(rule: KazumiRule, keyword: String): Result<List<RuleSearchHit>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (rule.searchMode == "api" && rule.searchApiConfig != null) {
                    val raw = executeApiRequest(
                        reqCfg = rule.searchApiConfig.request,
                        vars = mapOf("keyword" to keyword.trim()),
                        rule = rule,
                    )
                    ApiRuleExtractor.parseSearch(
                        rawJson = raw,
                        config = rule.searchApiConfig,
                        ruleName = rule.name,
                        baseUrl = rule.baseURL,
                        resolveAsUrl = rule.chapterMode != "api",
                    )
                } else {
                    val encodedKw = URLEncoder.encode(keyword.trim(), StandardCharsets.UTF_8.name())
                    val reqBuilder = Request.Builder()
                        .header("User-Agent", rule.userAgent.ifBlank { DEFAULT_BROWSER_UA })
                        .header("Referer", rule.referer.ifBlank { "${rule.baseURL}/" })

                    if (rule.usePost && rule.searchURL.contains("?")) {
                        val endpoint = rule.searchURL.substringBefore("?")
                        val formBody = rule.searchURL.substringAfter("?").replace("@keyword", encodedKw)
                        reqBuilder.url(endpoint)
                            .post(formBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    } else {
                        val targetUrl = rule.searchURL.replace("@keyword", encodedKw)
                        reqBuilder.url(targetUrl).get()
                    }

                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val html = resp.body?.string().orEmpty()
                        KazumiHtmlExtractor.parseSearchResults(html, rule)
                    }
                }
            }
        }

    suspend fun fetchChapterRoads(rule: KazumiRule, detailUrl: String): Result<List<RuleChapterRoad>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (rule.chapterMode == "api" && rule.chapterApiConfig != null) {
                    val raw = executeApiRequest(
                        reqCfg = rule.chapterApiConfig.request,
                        vars = mapOf("source" to detailUrl, "url" to detailUrl),
                        rule = rule,
                    )
                    ApiRuleExtractor.parseChapters(raw, rule.chapterApiConfig, rule.baseURL)
                } else {
                    val req = Request.Builder()
                        .url(detailUrl)
                        .header("User-Agent", rule.userAgent.ifBlank { DEFAULT_BROWSER_UA })
                        .header("Referer", rule.referer.ifBlank { "${rule.baseURL}/" })
                        .get()
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val html = resp.body?.string().orEmpty()
                        KazumiHtmlExtractor.parseChapterRoads(html, rule)
                    }
                }
            }
        }

    private fun executeApiRequest(
        reqCfg: ApiRequestConfig,
        vars: Map<String, String>,
        rule: KazumiRule,
    ): String {
        val renderedUrl = ApiRuleExtractor.renderTemplate(reqCfg.url, vars, urlEncode = true)
        val httpUrlBuilder = (renderedUrl.toHttpUrlOrNull() ?: error("无效 API URL: $renderedUrl")).newBuilder()
        reqCfg.query.forEach { (k, v) ->
            httpUrlBuilder.addQueryParameter(k, ApiRuleExtractor.renderTemplate(v, vars, urlEncode = false))
        }

        val reqBuilder = Request.Builder()
            .url(httpUrlBuilder.build())
            .header("User-Agent", rule.userAgent.ifBlank { DEFAULT_BROWSER_UA })
            .header("Referer", rule.referer.ifBlank { "${rule.baseURL}/" })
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
            if (!resp.isSuccessful) error("API HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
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
            runCatching {
                val req = Request.Builder()
                    .url(url.trim())
                    .header("User-Agent", DEFAULT_BROWSER_UA)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }
        }

    companion object {
        const val DEFAULT_BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
