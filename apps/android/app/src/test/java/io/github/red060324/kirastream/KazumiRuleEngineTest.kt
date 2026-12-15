package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.rule.ApiChapterConfig
import io.github.red060324.kirastream.data.rule.ApiRuleExtractor
import io.github.red060324.kirastream.data.rule.ApiSearchConfig
import io.github.red060324.kirastream.data.rule.KazumiHtmlExtractor
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleCatalogParser
import io.github.red060324.kirastream.data.rule.KazumiRuleParser
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
import io.github.red060324.kirastream.data.rule.RuleCatalogItem
import io.github.red060324.kirastream.data.rule.RuleInstallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        // Repo URL validation (rejects github.com webpage, accepts raw/proxy URLs)
        assertNotNull(KazumiRuleCatalogParser.validateRepoUrl("https://github.com/org/repo"))
        assertNotNull(KazumiRuleCatalogParser.validateRepoUrl("https://rules.example.org/index.json?foo=1"))
        assertNull(KazumiRuleCatalogParser.validateRepoUrl("https://raw.githubusercontent.com/org/repo/main/index.json"))

        // Multi-mirror automatic failover chain (gh-proxy -> ghfast -> direct)
        val rawGh = "https://raw.githubusercontent.com/red060324/kirastream-rules/main/index.json"
        val failover = KazumiRuleCatalogParser.resolveIndexCandidateUrls(rawGh, useMirror = true)
        assertEquals(
            listOf(
                "https://gh-proxy.org/$rawGh",
                "https://ghfast.top/$rawGh",
                rawGh,
            ),
            failover,
        )
        assertEquals(listOf(rawGh), KazumiRuleCatalogParser.resolveIndexCandidateUrls(rawGh, useMirror = false))
    }

    @Test
    fun `ApiRuleExtractor parses JSON API search and both nested and delimited chapter formats`() {
        val searchJson = """{"data":[{"id":"42","title":"葬送的芙莉莲"}]}"""
        val searchCfg = ApiSearchConfig(
            listPath = "$.data[*]",
            namePath = "$.title",
            sourcePath = "$.id",
            sourceTemplate = "/detail/@source",
        )
        val hits = ApiRuleExtractor.parseSearch(searchJson, searchCfg, "ApiDemo", "https://api.example.org")
        assertEquals(1, hits.size)
        assertEquals("葬送的芙莉莲", hits[0].title)
        assertEquals("https://api.example.org/detail/42", hits[0].detailUrl)

        val d = "$"
        val delimitedJson =
            """{"from":"线路A${d}${d}${d}线路B","url":"第1集${d}/play/1.m3u8#第2集${d}/play/2.m3u8${d}${d}${d}HD1${d}/play/hd1.m3u8"}"""
        val delimitedCfg = ApiChapterConfig(
            format = "delimited",
            roadNamesPath = "$.from",
            roadEpisodesPath = "$.url",
        )
        val roads = ApiRuleExtractor.parseChapters(delimitedJson, delimitedCfg, "https://api.example.org")
        assertEquals(2, roads.size)
        assertEquals("线路A", roads[0].name)
        assertEquals(2, roads[0].episodes.size)
        assertEquals("https://api.example.org/play/1.m3u8", roads[0].episodes[0].url)

        val apiRuleJson = """
            {
              "name": "PureApiRule",
              "baseURL": "https://api.example.org",
              "searchMode": "api",
              "chapterMode": "api",
              "searchApiConfig": {"request": {"url": "https://api.example.org/search?q=@keyword"}},
              "chapterApiConfig": {"request": {"url": "https://api.example.org/ep?id=@source"}}
            }
        """.trimIndent()
        val parsed = KazumiRuleParser.parseMany(apiRuleJson)
        assertEquals(1, parsed.size)
        assertEquals("api", parsed[0].searchMode)
        assertEquals("api", parsed[0].chapterMode)
    }

    @Test
    fun `Self-hosted kirastream-rules default repo, URI percent-20 encoding, keyword candidates, and pure API source ID work`() {
        val rawRepo = RecommendedKazumiRules.DEFAULT_REPO_URL
        assertEquals("https://raw.githubusercontent.com/red060324/kirastream-rules/main/index.json", rawRepo)
        assertNull(KazumiRuleCatalogParser.validateRepoUrl(rawRepo))

        val mirroredIndex = KazumiRuleCatalogParser.resolveIndexUrl(rawRepo, useMirror = true)
        assertEquals("${RecommendedKazumiRules.DEFAULT_MIRROR_PREFIX}$rawRepo", mirroredIndex)
        assertEquals(rawRepo, KazumiRuleCatalogParser.resolveIndexUrl(mirroredIndex, useMirror = false))

        val mirroredRule = KazumiRuleCatalogParser.resolveRuleFileUrl(rawRepo, "DemoRule", useMirror = true)
        assertEquals(
            "${RecommendedKazumiRules.DEFAULT_MIRROR_PREFIX}https://raw.githubusercontent.com/red060324/kirastream-rules/main/DemoRule.json",
            mirroredRule,
        )

        // Custom non-GitHub repo stays untouched even when mirror toggle is on
        val customRepo = "https://rules.example.org/main/index.json"
        assertEquals(customRepo, KazumiRuleCatalogParser.resolveIndexUrl(customRepo, useMirror = true))

        // Spaces encode as %20 (not +) and @roadNumber / @episodeNumber render cleanly
        assertEquals(
            "https://api.example.org/search/A%20B",
            ApiRuleExtractor.renderTemplate("https://api.example.org/search/@keyword", mapOf("keyword" to "A B"), urlEncode = true),
        )
        val nestedChaptersJson = """{"data":{"roads":[{"name":"主线","episodes":[{"name":"第1话","url":""}]}]}}"""
        val nestedCfg = ApiChapterConfig(
            format = "nested",
            episodePage = io.github.red060324.kirastream.data.rule.ApiEpisodePageConfig(
                url = "/play/@roadNumber-@episodeNumber.html",
            ),
        )
        val nestedRoads = ApiRuleExtractor.parseChapters(nestedChaptersJson, nestedCfg, "https://api.example.org")
        assertEquals("https://api.example.org/play/1-1.html", nestedRoads[0].episodes[0].url)

        // Smart search keyword candidate derivation strips brackets and season suffixes
        val candidates = RecommendedKazumiRules.deriveSearchCandidates(
            primaryTitle = "【我推的孩子】 第三季（仅限港澳台地区）",
            originalTitle = "【推しの子】 第3期",
            aliases = listOf("我推的孩子"),
        )
        assertEquals("我推的孩子 第三季", candidates.first())
        assertEquals(true, candidates.contains("我推的孩子"))

        // Verify pure API rule (chapterMode == "api" with empty sourceTemplate) preserves raw vod_id
        val pureApiSearchCfg = ApiSearchConfig(
            listPath = "$.info.rows[*]",
            namePath = "$.vod_name",
            sourcePath = "$.vod_id",
            sourceTemplate = "",
        )
        val searchJson = """{"info":{"rows":[{"vod_id":9981,"vod_name":"葬送的芙莉莲"}]}}"""
        val hits = ApiRuleExtractor.parseSearch(
            rawJson = searchJson,
            config = pureApiSearchCfg,
            ruleName = "PureApiSample",
            baseUrl = "https://api.example.org",
            resolveAsUrl = false,
        )
        assertEquals(1, hits.size)
        assertEquals("9981", hits[0].detailUrl)
    }

    @Test
    fun `KazumiHtmlExtractor scopes multi-branch union XPaths to road container and filters non-navigable hrefs`() {
        val dm84StyleRule = KazumiRule(
            name = "DM84Style",
            baseURL = "https://dm84.top/",
            searchURL = "https://dm84.top/s----------.html?wd=@keyword",
            searchList = "//ul[@class='v_list']/li",
            searchName = "//a[@class='title']",
            searchResult = "//a[@class='title']",
            chapterRoads = "//div[@id='play_list']/ul",
            chapterResult = "//a[text()='1']/parent::li/a | //a[text()='1']/parent::li/following-sibling::li/a | //a[text()='1']/parent::li/preceding-sibling::li/a | //li/a",
        )

        val html = """
            <html><body>
              <ul class="top_nav">
                <li><a href="/">首页</a></li>
                <li><a href="/guoman/">国漫</a></li>
                <li><a href="/riman/">日漫</a></li>
              </ul>
              <div id="play_list">
                <ul class="empty_road">
                  <li><a href="javascript:void(0)">查看更多</a></li>
                </ul>
                <ul class="play_ul">
                  <li><a href="/p/4925-1-1.html">1</a></li>
                  <li><a href="/p/4925-1-2.html">2</a></li>
                  <li><a href="/p/4925-1-3.html">3</a></li>
                  <li><a href="javascript:showMore()">查看更多</a></li>
                  <li><a href="#more">展开</a></li>
                  <li><a>无链接占位</a></li>
                </ul>
              </div>
              <ul class="footer_links">
                <li><a href="javascript:;">查看更多</a></li>
              </ul>
            </body></html>
        """.trimIndent()

        val roads = KazumiHtmlExtractor.parseChapterRoads(html, dm84StyleRule)
        assertEquals(1, roads.size)
        assertEquals("线路 1", roads[0].name)
        assertEquals(listOf("1", "2", "3"), roads[0].episodes.map { it.title })
        assertEquals(
            listOf(
                "https://dm84.top/p/4925-1-1.html",
                "https://dm84.top/p/4925-1-2.html",
                "https://dm84.top/p/4925-1-3.html",
            ),
            roads[0].episodes.map { it.url },
        )
    }
}
