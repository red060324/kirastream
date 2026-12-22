package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AntiCrawlerVerificationTest {

    private fun ruleWith(configJson: String?) = KazumiRule(
        name = "A",
        baseURL = "https://example.org",
        antiCrawlerConfig = configJson?.let { Json.parseToJsonElement(it) },
    )

    private val validConfig = """{"enabled":true,"captchaDetectType":2,"captchaDetectValue":"shared.js","captchaButton":"//button[@id='verify']"}"""
    private val matchingHtml = """<html><head><script src="/assets/shared.js"></script></head><body><button id="verify">Verify</button></body></html>"""

    @Test
    fun requiresVerification_detectsWhenScriptAndButtonExist() {
        assertTrue(requiresVerification(ruleWith(validConfig), matchingHtml))
        assertFalse(requiresVerification(ruleWith(validConfig), """<html><script src="shared.js"></script></html>"""))
        assertFalse(requiresVerification(ruleWith(validConfig), """<html><body><button id="verify">Verify</button></body></html>"""))
    }

    @Test
    fun requiresVerification_handlesDisabledInvalidJsonAndHugeHtml() {
        val disabled = """{"enabled":false,"captchaDetectType":2,"captchaDetectValue":"shared.js","captchaButton":"//button[@id='verify']"}"""
        val invalidType = """{"enabled":true,"captchaDetectType":99,"captchaDetectValue":"shared.js","captchaButton":"//button[@id='verify']"}"""
        assertFalse(requiresVerification(ruleWith(disabled), matchingHtml))
        assertFalse(requiresVerification(ruleWith(invalidType), matchingHtml))
        assertFalse(requiresVerification(ruleWith("""{"enabled":true}"""), matchingHtml))
        assertFalse(requiresVerification(ruleWith("[]"), matchingHtml))
        assertFalse(requiresVerification(ruleWith(null), matchingHtml))
        val hugeHtml = "a".repeat(524_289) + matchingHtml
        assertFalse(requiresVerification(ruleWith(validConfig), hugeHtml))
    }

    @Test
    fun sameQueryPage_ignoresFragmentDefaultPortHostCaseAndRejectsMalformedUrls() {
        assertTrue(sameQueryPage("https://example.org/search?q=1#top", "https://example.org/search?q=1#bottom"))
        assertTrue(sameQueryPage("https://example.org/search?q=1", "https://example.org/search?q=1#section"))
        assertTrue(sameQueryPage("https://EXAMPLE.ORG:443/search?q=1", "https://example.org/search?q=1"))
        assertTrue(sameQueryPage("http://Example.Org:80/a", "http://example.org/a"))
        assertFalse(sameQueryPage("https://example.org:8443/a", "https://example.org/a"))
        assertFalse(sameQueryPage("https://example.org/search?q=1", "https://example.org/search?q=2"))
        assertFalse(sameQueryPage("https://example.org/a", "https://example.org/b"))
        assertFalse(sameQueryPage("http://example.org/a", "https://example.org/a"))
        assertFalse(sameQueryPage("://malformed", "https://example.org/a"))
        assertFalse(sameQueryPage("https://example.org/a", "http://[::1"))
        assertFalse(sameQueryPage("", "https://example.org"))
    }
}
