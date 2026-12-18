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
    fun fallsBackToDirectBangumiOriginalUrlOnProxy5xx() {
        val primary = "https://proxy.redverse.top/img/pic/cover/l/f6/0f/604826_2XWRN.jpg"
        val expectedFallback = "https://lain.bgm.tv/pic/cover/l/f6/0f/604826_2XWRN.jpg"
        val chain = FakeChain(Request.Builder().url(primary).build()) { req ->
            if (req.url.toString() == primary) okResponse(req, 502) else okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor().intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(primary, expectedFallback), chain.seenUrls)
    }

    @Test
    fun fallsBackToDirectBangumiOriginalUrlOnProxyIOException() {
        val primary = "https://proxy.redverse.top/img/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val expectedFallback = "https://lain.bgm.tv/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val chain = FakeChain(Request.Builder().url(primary).build()) { req ->
            if (req.url.toString() == primary) throw IOException("timeout")
            okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor().intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(primary, expectedFallback), chain.seenUrls)
    }

    @Test
    fun passesThroughImmediatelyOnPrimary200() {
        val primary = "https://proxy.redverse.top/img/pic/cover/l/0b/24/515759_qA1Zc.jpg"
        val chain = FakeChain(Request.Builder().url(primary).build()) { req ->
            okResponse(req, 200)
        }

        val resp = CoverFallbackInterceptor().intercept(chain)
        assertEquals(200, resp.code)
        assertEquals(listOf(primary), chain.seenUrls)
    }
}
