package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class RuleFailureTest {
    private val host = "https://example.invalid/"
    private val api = KazumiRule(
        name = "untrusted", baseURL = host, searchMode = "api",
        searchApiConfig = ApiSearchConfig(request = ApiRequestConfig(url = host)),
    )
    private fun engine(code: Int, body: String) = KazumiRuleEngine(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(code).message("response")
                .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }.build(),
    )

    @Test fun parserFailuresCannotBecomeSuccessfulEmptyResponses() = runBlocking {
        assertTrue(engine(200, "{").search(api, "a").isFailure)
        assertTrue(engine(200, """{"data":[]}""").search(api, "a").getOrThrow().isEmpty())
        val bad = api.copy(searchMode = "xpath", searchURL = host, searchList = "//[")
        assertTrue(engine(200,"<html/>").search(bad,"a").isFailure)
        assertThrows(IllegalArgumentException::class.java) { ApiRuleExtractor.parseChapters("{", ApiChapterConfig(), host) }
        val server = engine(408,"not-json")
        assertTrue(server.search(api,"a").isFailure)
        assertTrue(server.diagnosticsFlow.value.single().summary.contains("HTTP 408"))
    }

    private val config = kotlinx.serialization.json.Json.parseToJsonElement(
        """{"enabled":true,"captchaDetectType":2,"captchaDetectValue":"shared.js","captchaButton":"//button[@id='verify']"}"""
    )
    private val rule = KazumiRule(name="A", baseURL=host, searchURL=host+"?q=@keyword",
        searchList="//li", searchName="//a", searchResult="//a", antiCrawlerConfig=config)

    @Test fun challengeIsDistinctFromEmptyAndFailure() = runBlocking {
        val common = "<script src='shared.js'></script>"
        val challenge = common + "<button id='verify'>Verify</button>"
        for (code in listOf(200,403)) {
            for (source in listOf(rule,rule.copy(usePost=true),api.copy(antiCrawlerConfig=config))) {
                val client = engine(code,challenge)
                val r = searchAliases(listOf("first","alias","base"), {true}) { client.search(source,it) }!!
                assertTrue(r.failure is VerificationRequired)
                assertEquals(1,client.diagnosticsFlow.value.size)
            }
        }
        assertEquals("show",engine(200,common+"<li><a href='/a'>show</a></li>").search(rule,"a").getOrThrow().single().title)
        assertTrue(engine(200,common).search(rule,"a").getOrThrow().isEmpty())
        assertTrue(engine(200,challenge).search(rule.copy(antiCrawlerConfig=null),"a").isSuccess)
        val denied = engine(403,common).search(rule,"a").exceptionOrNull()
        assertTrue(denied != null && denied !is VerificationRequired)
        assertTrue(engine(200,"""{"notice":"shared.js","data":[]}""").search(api.copy(antiCrawlerConfig=config),"a").isSuccess)
    }

    @Test fun originalMethodSessionAndParametersSurviveRecovery() = runBlocking {
        val sources = listOf(
            rule.copy(usePost=true),
            api.copy(searchApiConfig=ApiSearchConfig(request=ApiRequestConfig(url=host+"?q=@keyword"))),
        )
        for (source in sources) {
            val jar = WebViewCookieJar()
            val url = okhttp3.Request.Builder().url(host).build().url
            jar.saveFromResponse(url, listOf(okhttp3.Cookie.parse(url, "session=fixture")!!))
            val client = KazumiRuleEngine(OkHttpClient.Builder().cookieJar(jar).addNetworkInterceptor {
                error("Unexpected network")
            }.addInterceptor { chain ->
                val req = chain.request()
                assertEquals("FixtureUA", req.header("User-Agent"))
                assertEquals("fixture",jar.loadForRequest(req.url).single().value)
                if (source.usePost) {
                    assertEquals("POST",req.method)
                    assertEquals("q=word",okio.Buffer().apply { req.body!!.writeTo(this) }.readUtf8())
                } else {
                    assertEquals("GET",req.method)
                    assertEquals("word",req.url.queryParameter("q"))
                }
                val body = if (source.usePost) "<li><a href='/item'>word</a></li>"
                    else """{"data":[{"name":"word","url":"/item"}]}"""
                Response.Builder().request(req).code(200).message("ok").protocol(Protocol.HTTP_1_1)
                    .body(body.toResponseBody()).build()
            }.build())
            var clock = 12000L
            val result = searchAliases(listOf("word"), {true}, {clock}) {
                clock += 240
                client.search(source.copy(userAgent="FixtureUA"),it)
            }!!
            assertNull(result.failure)
            assertEquals(240L,result.elapsedMs)
            assertEquals(1,client.diagnosticsFlow.value.size)
        }
    }
}
