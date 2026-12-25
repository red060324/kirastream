package io.github.red060324.kirastream.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * V-6.a (KMP side): Verifies HtmlXpathEngine throws UnsupportedOperationException when unregistered
 * and delegates cleanly once an IosHtmlParserBackend is registered.
 */
class PlatformHtmlIosTest {

    @Test
    fun htmlXpathEngine_unregisteredThrows_andRegisteredDelegates() {
        HtmlXpathEngine.registerBackend(null)
        try {
            assertFailsWith<UnsupportedOperationException> {
                HtmlXpathEngine.parse("<html><body>ok</body></html>", "https://example.com")
            }

            val stubNode = object : HtmlNode {
                override fun text(): String = "stub-parsed"
                override fun attr(name: String): String = ""
                override fun id(): String = ""
                override fun selectXpath(xpath: String): List<HtmlNode> = emptyList()
                override fun selectCss(css: String): List<HtmlNode> = emptyList()
                override fun hasAncestorMatching(css: String): Boolean = false
                override fun isolate(baseUri: String): HtmlNode = this
            }

            var capturedBaseUri = ""
            HtmlXpathEngine.registerBackend(
                object : IosHtmlParserBackend {
                    override fun parse(html: String, baseUri: String): HtmlNode {
                        capturedBaseUri = baseUri
                        return stubNode
                    }
                },
            )

            val parsed = HtmlXpathEngine.parse("<div>hi</div>", "https://anime.example.com")
            assertEquals("stub-parsed", parsed.text())
            assertEquals("https://anime.example.com", capturedBaseUri)
        } finally {
            HtmlXpathEngine.registerBackend(null)
        }
    }
}
