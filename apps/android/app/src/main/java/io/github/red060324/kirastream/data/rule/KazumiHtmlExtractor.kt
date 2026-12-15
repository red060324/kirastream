package io.github.red060324.kirastream.data.rule

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import java.net.URI

data class RuleSearchHit(
    val ruleName: String,
    val title: String,
    val detailUrl: String,
)

data class RuleEpisode(
    val title: String,
    val url: String,
)

data class RuleChapterRoad(
    val name: String,
    val episodes: List<RuleEpisode>,
)

/**
 * Pure JVM-testable HTML5 + XPath evaluator compatible with Kazumi community rules.
 */
object KazumiHtmlExtractor {
    private val mediaExtRegex = Regex("""\.(m3u8|mp4|flv|mkv)(\?.*|#.*|$)""", RegexOption.IGNORE_CASE)
    private val ignoredAssetRegex = Regex("""\.(js|css|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|html?)(\?.*|$)""", RegexOption.IGNORE_CASE)

    fun isDirectMediaStreamUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val pathOnly = trimmed.substringBefore('?').substringBefore('#')
        if (ignoredAssetRegex.containsMatchIn(pathOnly)) return false
        return mediaExtRegex.containsMatchIn(pathOnly)
    }

    fun parseSearchResults(html: String, rule: KazumiRule): List<RuleSearchHit> {
        val doc = Jsoup.parse(html, rule.baseURL)
        val items = runCatching { doc.selectXpath(normalizeRootXpath(rule.searchList)) }
            .getOrElse { Elements() }

        return items.mapNotNull { item ->
            val title = extractString(item, rule.searchName).trim()
            val rawHref = extractHrefOrString(item, rule.searchResult).trim()
            val fullUrl = resolveUrl(rule.baseURL, rawHref)
            if (title.isEmpty() || fullUrl.isEmpty()) {
                null
            } else {
                RuleSearchHit(ruleName = rule.name, title = title, detailUrl = fullUrl)
            }
        }
    }

    fun parseChapterRoads(html: String, rule: KazumiRule): List<RuleChapterRoad> {
        val doc = Jsoup.parse(html, rule.baseURL)
        val roadContainers: List<Element> = if (rule.chapterRoads.isNotBlank()) {
            runCatching { doc.selectXpath(normalizeRootXpath(rule.chapterRoads)) }
                .getOrElse { Elements() }
        } else {
            listOf(doc)
        }

        val roads = mutableListOf<RuleChapterRoad>()
        roadContainers.forEachIndexed { idx, container ->
            val epSelector = if (container === doc) {
                normalizeRootXpath(rule.chapterResult)
            } else {
                normalizeScopedXpath(rule.chapterResult)
            }
            val cleanElemXpath = stripTerminalAccessor(epSelector)
            val epNodes = runCatching { container.selectXpath(cleanElemXpath) }
                .getOrElse { Elements() }

            val episodes = epNodes.mapIndexedNotNull { epIdx, node ->
                val rawHref = node.attr("href").ifBlank { extractHrefOrString(node, ".") }
                val fullUrl = resolveUrl(rule.baseURL, rawHref)
                if (fullUrl.isBlank()) {
                    null
                } else {
                    val label = node.text().trim().ifBlank {
                        node.attr("title").trim().ifBlank { "第 ${epIdx + 1} 话" }
                    }
                    RuleEpisode(title = label, url = fullUrl)
                }
            }
            if (episodes.isNotEmpty()) {
                roads.add(RuleChapterRoad(name = "线路 ${idx + 1}", episodes = episodes))
            }
        }
        return roads
    }

    fun resolveUrl(baseUrl: String, href: String): String {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            if (trimmed.startsWith("http://", ignoreCase = true) &&
                baseUrl.startsWith("https://", ignoreCase = true)
            ) {
                val baseHost = runCatching { URI(baseUrl).host }.getOrNull()
                val targetHost = runCatching { URI(trimmed).host }.getOrNull()
                if (!baseHost.isNullOrBlank() && baseHost.equals(targetHost, ignoreCase = true)) {
                    return "https://" + trimmed.substring(7)
                }
            }
            return trimmed
        }
        if (trimmed.startsWith("//")) {
            val scheme = if (baseUrl.startsWith("http://", ignoreCase = true)) "http:" else "https:"
            return "$scheme$trimmed"
        }
        val cleanBase = baseUrl.trimEnd('/')
        return runCatching {
            URI("$cleanBase/").resolve(trimmed).toString()
        }.getOrElse {
            if (trimmed.startsWith("/")) "$cleanBase$trimmed" else "$cleanBase/$trimmed"
        }
    }

    private fun extractString(scope: Element, rawXpath: String): String {
        if (rawXpath.isBlank()) return scope.text()
        val scoped = normalizeScopedXpath(rawXpath)
        val attrMatch = Regex("""^(.*)/@([a-zA-Z0-9_-]+)$""").find(scoped)
        if (attrMatch != null) {
            val elemPath = attrMatch.groupValues[1].ifBlank { "." }
            val attrName = attrMatch.groupValues[2]
            val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
            return target?.attr(attrName).orEmpty()
        }
        val elemPath = stripTerminalAccessor(scoped).ifBlank { "." }
        val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
        return target?.text().orEmpty()
    }

    private fun extractHrefOrString(scope: Element, rawXpath: String): String {
        val scoped = normalizeScopedXpath(rawXpath)
        val attrMatch = Regex("""^(.*)/@([a-zA-Z0-9_-]+)$""").find(scoped)
        if (attrMatch != null) {
            val elemPath = attrMatch.groupValues[1].ifBlank { "." }
            val attrName = attrMatch.groupValues[2]
            val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
            return target?.attr(attrName).orEmpty()
        }
        val elemPath = stripTerminalAccessor(scoped).ifBlank { "." }
        val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
        return target?.attr("href")?.takeIf { it.isNotBlank() } ?: target?.text().orEmpty()
    }

    private fun normalizeRootXpath(xpath: String): String =
        stripTerminalAccessor(xpath.trim())

    private fun normalizeScopedXpath(xpath: String): String {
        val t = xpath.trim()
        return when {
            t.startsWith(".//") || t.startsWith("./") || t == "." -> t
            t.startsWith("//") -> ".$t"
            t.startsWith("/") -> ".$t"
            else -> ".//$t"
        }
    }

    private fun stripTerminalAccessor(xpath: String): String {
        var out = xpath.trim()
        if (out.endsWith("/text()")) {
            out = out.removeSuffix("/text()")
        } else {
            val m = Regex("""^(.*)/@[a-zA-Z0-9_-]+$""").find(out)
            if (m != null) {
                out = m.groupValues[1]
            }
        }
        return out.ifBlank { "." }
    }
}
