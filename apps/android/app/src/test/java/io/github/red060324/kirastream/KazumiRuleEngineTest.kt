package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.rule.KazumiHtmlExtractor
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleCatalogParser
import io.github.red060324.kirastream.data.rule.KazumiRuleParser
import io.github.red060324.kirastream.data.rule.RuleInstallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class KazumiRuleEngineTest {

    private val sampleRule = KazumiRule(
        name = "DemoSite",
        baseURL = "https://example.org",
        searchURL = "https://example.org/search?wd=@keyword",
        searchList = "//div[@class='module-card-item']",
        searchName = "//div[@class='module-card-item-title']/a/text()",
        searchResult = "//div[@class='module-card-item-title']/a/@href",
        chapterRoads = "//div[@class='module-play-list']",
        chapterResult = "//a",
    )

    @Test
    fun `KazumiRuleParser parses single JSON, array JSON, string booleans, and Base64`() {
        val rawArray = """
            [
              {
                "api": "1",
                "name": "RuleA",
                "useWebview": "true",
                "baseURL": "https://a.example.org/",
                "searchURL": "https://a.example.org/s?q=@keyword",
                "searchList": "//li",
                "searchName": "//a/text()",
                "searchResult": "//a/@href",
                "chapterRoads": "//ul",
                "chapterResult": "//a"
              },
              {
                "name": "RuleB",
                "useWebview": false,
                "baseURL": "https://b.example.org",
                "searchURL": "https://b.example.org/s?q=@keyword",
                "searchList": "//div",
                "searchName": "//span/text()",
                "searchResult": "//a/@href",
                "chapterResult": "//a/@href"
              }
            ]
        """.trimIndent()

        val parsed = KazumiRuleParser.parseMany(rawArray)
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].useWebview)
        assertEquals("https://a.example.org", parsed[0].baseURL)
        assertFalse(parsed[1].useWebview)

        val b64 = "kazumi://" + Base64.getEncoder().encodeToString(rawArray.toByteArray(StandardCharsets.UTF_8))
        assertEquals(2, KazumiRuleParser.parseMany(b64).size)
    }

    @Test
    fun `KazumiHtmlExtractor extracts search hits and resolves relative URLs`() {
        val html = """
            <html><body>
              <div class="module-card-item">
                <div class="module-card-item-title"><a href="/bangumi/1001.html">葬送的芙莉莲</a></div>
              </div>
              <div class="module-card-item">
                <div class="module-card-item-title"><a href="https://example.org/bangumi/1002.html">芙莉莲 特别篇</a></div>
              </div>
            </body></html>
        """.trimIndent()

        val hits = KazumiHtmlExtractor.parseSearchResults(html, sampleRule)
        assertEquals(2, hits.size)
        assertEquals("葬送的芙莉莲", hits[0].title)
        assertEquals("https://example.org/bangumi/1001.html", hits[0].detailUrl)
        assertEquals("https://example.org/bangumi/1002.html", hits[1].detailUrl)
    }

    @Test
    fun `KazumiHtmlExtractor extracts multi-road episode lists`() {
        val html = """
            <html><body>
              <div class="module-play-list">
                <a href="/play/1001-1-1.html">第01集</a>
                <a href="/play/1001-1-2.html">第02集</a>
              </div>
              <div class="module-play-list">
                <a href="/play/1001-2-1.html">HD第1话</a>
              </div>
            </body></html>
        """.trimIndent()

        val roads = KazumiHtmlExtractor.parseChapterRoads(html, sampleRule)
        assertEquals(2, roads.size)
        assertEquals("线路 1", roads[0].name)
        assertEquals(2, roads[0].episodes.size)
        assertEquals("第01集", roads[0].episodes[0].title)
        assertEquals("https://example.org/play/1001-1-1.html", roads[0].episodes[0].url)
        assertEquals("线路 2", roads[1].name)
        assertEquals("HD第1话", roads[1].episodes[0].title)
    }

    @Test
    fun `isDirectMediaStreamUrl distinguishes HLS and MP4 from static web assets`() {
        assertTrue(KazumiHtmlExtractor.isDirectMediaStreamUrl("https://cdn.example.org/hls/index.m3u8?token=123"))
        assertTrue(KazumiHtmlExtractor.isDirectMediaStreamUrl("https://cdn.example.org/v/ep01.mp4"))
        assertFalse(KazumiHtmlExtractor.isDirectMediaStreamUrl("https://example.org/app.js"))
        assertFalse(KazumiHtmlExtractor.isDirectMediaStreamUrl("https://example.org/play/1001-1-1.html"))
    }

    @Test
    fun `KazumiRuleCatalogParser parses index json, resolves rule URLs, and detects updates`() {
        val indexJson = """
            [
              {"name": "DemoSite", "version": "1.2", "useNativePlayer": true, "author": "dev", "lastUpdate": 1730000000},
              {"name": "FreshRule", "version": "1.0", "useNativePlayer": true}
            ]
        """.trimIndent()

        val catalog = KazumiRuleCatalogParser.parseIndex(indexJson)
        assertEquals(2, catalog.size)
        assertEquals("https://rules.example.org/main/index.json", KazumiRuleCatalogParser.resolveIndexUrl("https://rules.example.org/main"))
        assertEquals(
            "https://rules.example.org/main/DemoSite.json",
            KazumiRuleCatalogParser.resolveRuleFileUrl("https://rules.example.org/main/index.json", "DemoSite"),
        )
        assertEquals(RuleInstallStatus.UPDATE, KazumiRuleCatalogParser.computeStatus(catalog[0], listOf(sampleRule)))
        assertEquals(RuleInstallStatus.INSTALL, KazumiRuleCatalogParser.computeStatus(catalog[1], listOf(sampleRule)))
    }
}
