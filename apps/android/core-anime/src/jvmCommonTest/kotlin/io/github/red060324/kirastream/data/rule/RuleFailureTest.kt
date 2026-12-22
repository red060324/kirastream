package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.PlatformCookieStore
import io.github.red060324.kirastream.core.UrlUtils
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class InMemoryPlatformCookieStore : PlatformCookieStore {
    private val cookiesByHost = mutableMapOf<String, LinkedHashMap<String, String>>()
    private val verifiedUaByHost = mutableMapOf<String, String>()

    private fun hostOf(url: String): String =
        UrlUtils.parseStrictHttpUrl(url)?.host?.lowercase().orEmpty()

    override fun loadCookieHeader(url: String): String? {
        val map = cookiesByHost[hostOf(url)] ?: return null
        if (map.isEmpty()) return null
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    override fun saveSetCookies(url: String, setCookieHeaders: List<String>) {
        val host = hostOf(url)
        if (host.isEmpty()) return
        val map = cookiesByHost.getOrPut(host) { linkedMapOf() }
        for (raw in setCookieHeaders) {
            val pair = raw.substringBefore(";").trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                map[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
            }
        }
    }

    override fun recordVerifiedUserAgent(url: String, userAgent: String) {
        val host = hostOf(url)
        if (host.isNotEmpty() && userAgent.isNotBlank()) {
            verifiedUaByHost[host] = userAgent
        }
    }

    override fun getVerifiedUserAgent(url: String): String? =
        verifiedUaByHost[hostOf(url)]
}

class RuleFailureTest {
    private val host = "https://example.invalid/"
    private val api = KazumiRule(
        name = "untrusted",
        baseURL = host,
        searchMode = "api",
        searchApiConfig = ApiSearchConfig(request = ApiRequestConfig(url = host)),
    )

    private fun mockHttpClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ): HttpClient = HttpClient(MockEngine) {
        followRedirects = false
        install(HttpTimeout)
        engine {
            addHandler { request -> handler(request) }
        }
    }

    private fun engine(code: Int, body: String): KazumiRuleEngine = KazumiRuleEngine(
        httpClient = mockHttpClient {
            respond(body, HttpStatusCode.fromValue(code))
        },
    )

    @Test
    fun parserFailuresCannotBecomeSuccessfulEmptyResponses() = runTest {
        assertTrue(engine(200, "{").search(api, "a").isFailure)
        assertTrue(engine(200, """{"data":[]}""").search(api, "a").getOrThrow().isEmpty())
        val bad = api.copy(searchMode = "xpath", searchURL = host, searchList = "//[")
        assertTrue(engine(200, "<html/>").search(bad, "a").isFailure)
        assertFailsWith<IllegalArgumentException> { ApiRuleExtractor.parseChapters("{", ApiChapterConfig(), host) }
        val server = engine(408, "not-json")
        assertTrue(server.search(api, "a").isFailure)
        assertTrue(server.diagnosticsFlow.value.single().summary.contains("HTTP 408"))
    }

    private val config = Json.parseToJsonElement(
        """{"enabled":true,"captchaDetectType":2,"captchaDetectValue":"shared.js","captchaButton":"//button[@id='verify']"}""",
    )
    private val rule = KazumiRule(
        name = "A",
        baseURL = host,
        searchURL = host + "?q=@keyword",
        searchList = "//li",
        searchName = "//a",
        searchResult = "//a",
        antiCrawlerConfig = config,
    )

    @Test
    fun challengeIsDistinctFromEmptyAndFailure() = runTest {
        val common = "<script src='shared.js'></script>"
        val challenge = common + "<button id='verify'>Verify</button>"
        for (code in listOf(200, 403)) {
            for (source in listOf(rule, rule.copy(usePost = true), api.copy(antiCrawlerConfig = config))) {
                val client = engine(code, challenge)
                val r = searchAliases(listOf("first", "alias", "base"), { true }) { client.search(source, it) }!!
                assertTrue(r.failure is VerificationRequired)
                assertEquals(1, client.diagnosticsFlow.value.size)
            }
        }
        assertEquals("show", engine(200, common + "<li><a href='/a'>show</a></li>").search(rule, "a").getOrThrow().single().title)
        assertTrue(engine(200, common).search(rule, "a").getOrThrow().isEmpty())
        assertTrue(engine(200, challenge).search(rule.copy(antiCrawlerConfig = null), "a").isSuccess)
        val denied = engine(403, common).search(rule, "a").exceptionOrNull()
        assertTrue(denied != null && denied !is VerificationRequired)
        assertTrue(engine(200, """{"notice":"shared.js","data":[]}""").search(api.copy(antiCrawlerConfig = config), "a").isSuccess)
    }

    @Test
    fun originalMethodSessionParametersTimeoutsAndNoConnectionHeaderSurviveRecovery() = runTest {
        val sources = listOf(
            rule.copy(usePost = true),
            api.copy(searchApiConfig = ApiSearchConfig(request = ApiRequestConfig(url = host + "?q=@keyword"))),
        )
        for (source in sources) {
            val jar = InMemoryPlatformCookieStore()
            jar.saveSetCookies(host, listOf("session=fixture; Path=/"))
            val captured = mutableListOf<HttpRequestData>()
            val httpClient = mockHttpClient { req ->
                captured += req
                // V-3.b: never send restricted Connection header
                assertNull(req.headers[HttpHeaders.Connection])
                assertEquals("FixtureUA", req.headers[HttpHeaders.UserAgent])
                assertEquals("session=fixture", req.headers[HttpHeaders.Cookie])
                assertNotNull(req.headers[HttpHeaders.Referrer])
                assertNotNull(req.headers[HttpHeaders.AcceptLanguage])

                // V-4.a: both HTML and API search enforce 20_000L request + socket timeout
                val timeoutCap = req.getCapabilityOrNull(HttpTimeoutCapability)
                assertNotNull(timeoutCap)
                assertEquals(20_000L, timeoutCap.requestTimeoutMillis)
                assertEquals(20_000L, timeoutCap.socketTimeoutMillis)

                if (source.usePost) {
                    assertEquals(HttpMethod.Post, req.method)
                    assertEquals("q=word", (req.body as TextContent).text)
                } else {
                    assertEquals(HttpMethod.Get, req.method)
                    assertEquals("word", req.url.parameters["q"])
                }
                val body = if (source.usePost) "<li><a href='/item'>word</a></li>"
                else """{"data":[{"name":"word","url":"/item"}]}"""
                respond(body, HttpStatusCode.OK)
            }
            val client = KazumiRuleEngine(cookieStore = jar, httpClient = httpClient)
            var clock = 12000L
            val result = searchAliases(listOf("word"), { true }, { clock }) {
                clock += 240
                client.search(source.copy(userAgent = "FixtureUA"), it)
            }!!
            assertNull(result.failure)
            assertEquals(240L, result.elapsedMs)
            assertEquals(1, client.diagnosticsFlow.value.size)
            httpClient.close()
        }

        // V-4.a: fetchChapterRoads must NOT apply the 20_000L search timeout
        var chapterTimeout: Long? = -1L
        val chapterClient = mockHttpClient { req ->
            chapterTimeout = req.getCapabilityOrNull(HttpTimeoutCapability)?.requestTimeoutMillis
            respond("<div class='r'><a href='/ep1'>1</a></div>", HttpStatusCode.OK)
        }
        val chapterEngine = KazumiRuleEngine(httpClient = chapterClient)
        val chapterRule = rule.copy(chapterRoads = "//div[@class='r']", chapterResult = "//a")
        val roads = chapterEngine.fetchChapterRoads(chapterRule, "/detail/1").getOrThrow()
        assertEquals(1, roads.size)
        assertFalse(chapterTimeout == 20_000L)
        chapterClient.close()
    }

    @Test
    fun perHopCookiesCrossDomainRedirectIsolationAndFourLevelUaPriority() = runTest {
        val jar = InMemoryPlatformCookieStore()
        jar.saveSetCookies("https://origin.example.org/", listOf("origin_tok=secret"))
        jar.saveSetCookies("https://cdn.other.org/", listOf("cdn_tok=other"))

        // 4-level UA priority: url > rule.baseURL > rule.userAgent > default UA
        val uaRule = rule.copy(baseURL = "https://origin.example.org", userAgent = "RuleUA")
        val probeEngine = KazumiRuleEngine(cookieStore = jar, httpClient = mockHttpClient { respond("", HttpStatusCode.OK) })
        assertEquals(KazumiRuleEngine.DEFAULT_BROWSER_UA, probeEngine.resolveUserAgentFor(uaRule.copy(userAgent = ""), "https://cdn.other.org/p"))
        assertEquals("RuleUA", probeEngine.resolveUserAgentFor(uaRule, "https://cdn.other.org/p"))
        jar.recordVerifiedUserAgent("https://origin.example.org/", "BaseVerifiedUA")
        assertEquals("BaseVerifiedUA", probeEngine.resolveUserAgentFor(uaRule, "https://cdn.other.org/p"))
        jar.recordVerifiedUserAgent("https://cdn.other.org/", "HopVerifiedUA")
        assertEquals("HopVerifiedUA", probeEngine.resolveUserAgentFor(uaRule, "https://cdn.other.org/p"))

        // Per-hop Set-Cookie writeback + cross-domain 302 does NOT leak origin_tok to cdn.other.org
        val seenHops = mutableListOf<Triple<String, String?, String?>>()
        val redirectClient = mockHttpClient { req ->
            seenHops += Triple(req.url.toString(), req.headers[HttpHeaders.Cookie], req.headers[HttpHeaders.UserAgent])
            when (req.url.toString()) {
                "https://origin.example.org/search?q=frieren" -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(
                        HttpHeaders.SetCookie to listOf("fresh_origin=1; Path=/"),
                        HttpHeaders.Location to listOf("https://origin.example.org/step2"),
                    ),
                )
                "https://origin.example.org/step2" -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(
                        HttpHeaders.Location to listOf("https://cdn.other.org/final"),
                    ),
                )
                else -> respond("<li><a href='/watch/1'>Frieren</a></li>", HttpStatusCode.OK)
            }
        }

        val redirectRule = uaRule.copy(searchURL = "https://origin.example.org/search?q=@keyword")
        val redirectEngine = KazumiRuleEngine(cookieStore = jar, httpClient = redirectClient)
        val hits = redirectEngine.search(redirectRule, "frieren").getOrThrow()
        assertEquals(1, hits.size)
        assertEquals(3, seenHops.size)

        // Hop 1 (origin): has origin_tok + BaseVerifiedUA
        assertEquals("origin_tok=secret", seenHops[0].second)
        assertEquals("BaseVerifiedUA", seenHops[0].third)
        // Hop 2 (same domain origin): Set-Cookie fresh_origin=1 was written back and sent!
        assertTrue(seenHops[1].second.orEmpty().contains("fresh_origin=1"))
        // Hop 3 (cross-domain cdn.other.org): origin_tok & fresh_origin NOT leaked; uses cdn_tok + HopVerifiedUA
        assertEquals("cdn_tok=other", seenHops[2].second)
        assertFalse(seenHops[2].second.orEmpty().contains("origin_tok"))
        assertEquals("HopVerifiedUA", seenHops[2].third)
        redirectClient.close()
    }

    @Test
    fun fetchRawTextWithFallback_handlesMirrorFailoverBomStrippingAndSha256Mismatch() = runTest {
        val goodBody = "\uFEFF{\"ok\":true}"
        val goodHash = goodBody.encodeToByteArray().sha256()
        val badHash = "0".repeat(64)

        val seen = mutableListOf<String>()
        val client = mockHttpClient { req ->
            seen += req.url.toString()
            when {
                req.url.toString().contains("mirror1") -> respond("err", HttpStatusCode.BadGateway)
                req.url.toString().contains("mirror2") -> respond("corrupted", HttpStatusCode.OK)
                else -> respond(goodBody, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
            }
        }
        val eng = KazumiRuleEngine(httpClient = client)

        // Fails over mirror1 (502) -> mirror2 (sha256 mismatch) -> direct (OK + BOM stripped)
        val res = eng.fetchRawTextWithFallback(
            listOf(
                "https://mirror1.invalid/rule.json",
                "https://mirror2.invalid/rule.json",
                "https://direct.invalid/rule.json",
            ),
            expectedHash = goodHash,
        )
        assertTrue(res.isSuccess)
        assertEquals("""{"ok":true}""", res.getOrThrow())
        assertEquals(3, seen.size)

        // Rejects when all mirrors fail SHA-256 verification
        val mismatch = eng.fetchRawTextWithFallback(listOf("https://direct.invalid/rule.json"), expectedHash = badHash)
        assertTrue(mismatch.isFailure)
        client.close()
    }
}
