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
        assertTrue(server.diagnosticsFlow.value.single().statusLabel.contains("HTTP 408"))
    }
}
