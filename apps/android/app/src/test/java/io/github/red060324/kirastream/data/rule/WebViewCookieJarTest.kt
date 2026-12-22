package io.github.red060324.kirastream.data.rule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewCookieJarTest {
    @Test
    fun platformCookieStore_handlesSaveLoadCaseInsensitiveHostAndIsolation() {
        val jar = WebViewCookieJar()
        jar.saveSetCookies(
            "https://Example.ORG/search",
            listOf("session=abc123; Path=/", "theme=dark; Path=/"),
        )

        val sameHostHeader = jar.loadCookieHeader("https://example.org/detail/1")
        assertTrue(sameHostHeader != null && sameHostHeader.contains("session=abc123") && sameHostHeader.contains("theme=dark"))

        val otherHostHeader = jar.loadCookieHeader("https://other.invalid/detail/1")
        assertNull(otherHostHeader)

        jar.recordVerifiedUserAgent("https://Example.ORG/verify", "VerifiedUA/1.0")
        assertEquals("VerifiedUA/1.0", jar.getVerifiedUserAgent("https://example.org/search"))
        assertNull(jar.getVerifiedUserAgent("https://other.invalid/search"))
    }
}
