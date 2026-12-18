package io.github.red060324.kirastream.data.remote

import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class CoverFallbackInterceptorTest {

    @Test fun previewsUseOnlySupportedWidths() {
        val raw = "https://lain.bgm.tv/pic/cover/l/f6/test.jpg"
        for (wide in listOf(false, true)) {
            val url = CoverFallbackInterceptor.preview(raw, wide)
            assertEquals("r/" + (if (wide) "800" else "400") + "/pic/cover/l/f6/test.jpg",
                CoverFallbackInterceptor.extractBangumiCoverPath(url))
            assertEquals(url, CoverFallbackInterceptor.preview(url, wide))
        }
        assertEquals(null, CoverFallbackInterceptor.extractBangumiCoverPath("https://lain.bgm.tv/r/900/pic/a"))
    }

    private class FakeChain(
        private val initialRequest: Request,
        private val responder: (Request) -> Response,
    ) : Interceptor.Chain {
        val seenUrls = mutableListOf<String>()

        override fun request(): Request = initialRequest

        override fun proceed(request: Request): Response {
            seenUrls.add(request.url.toString())
            return responder(request)
        }

        override fun connection(): Connection? = null
        override fun call(): Call = throw UnsupportedOperationException()
        override fun connectTimeoutMillis(): Int = 10_000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 15_000
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 15_000
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    private fun okResponse(req: Request, code: Int = 200): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_2)
            .code(code)
            .message("msg")
            .body("img".toResponseBody("image/jpeg".toMediaType()))
            .build()

    @Test
    fun routesBangumiCoverThroughEcsPassThroughFirst() {
        val original = "https://proxy.redverse.top/img/pic/cover/l/f6/0f/604826_2XWRN.jpg"
        val expectedEcs = "http://121.41.28.41:8080/api/v1/img/pic/cover/l/f6/0f/604826_2XWRN.jpg"
        val chain = FakeChain(Request.Builder().url(original).build()) { req ->
            okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor(apiBaseUrlProvider = { "http://121.41.28.41:8080/" }).intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(expectedEcs), chain.seenUrls)
    }

    @Test
    fun fallsBackToOriginalProxyWhenEcsFails() {
        val original = "https://proxy.redverse.top/img/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val expectedEcs = "http://121.41.28.41:8080/api/v1/img/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val chain = FakeChain(Request.Builder().url(original).build()) { req ->
            if (req.url.toString() == expectedEcs) throw IOException("ecs down")
            okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor(apiBaseUrlProvider = { "http://121.41.28.41:8080" }).intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(expectedEcs, original), chain.seenUrls)
    }

    @Test
    fun fallsBackToDirectBangumiWhenNoEcsConfigured() {
        val primary = "https://proxy.redverse.top/img/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val expectedDirect = "https://lain.bgm.tv/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val chain = FakeChain(Request.Builder().url(primary).build()) { req ->
            if (req.url.toString() == primary) okResponse(req, 502) else okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor().intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(primary, expectedDirect), chain.seenUrls)
    }
}
