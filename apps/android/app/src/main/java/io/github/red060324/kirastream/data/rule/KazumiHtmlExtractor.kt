package io.github.red060324.kirastream.data.rule

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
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
            val scopedItem = isolateElementScope(item, rule.baseURL)
            val title = extractString(scopedItem, rule.searchName).trim()
            val rawHref = extractHref(scopedItem, rule.searchResult).trim()
            if (!isValidNavigableHref(rawHref)) return@mapNotNull null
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

        val terminalAttr = extractTerminalAttrName(rule.chapterResult)
        val roads = mutableListOf<RuleChapterRoad>()
        roadContainers.forEach { container ->
            val scopedContainer = isolateElementScope(container, rule.baseURL)
            val cleanElemXpath = if (scopedContainer === doc) {
                normalizeRootXpath(rule.chapterResult)
            } else {
                normalizeScopedXpath(rule.chapterResult, stripAccessor = true)
            }
            val epNodes = runCatching { scopedContainer.selectXpath(cleanElemXpath) }
                .getOrElse { Elements() }

            val episodes = mutableListOf<RuleEpisode>()
            val seenUrls = HashSet<String>()
            epNodes.forEach { node ->
                val rawHref = if (terminalAttr != null) {
                    node.attr(terminalAttr).trim()
                } else {
                    node.attr("href").trim()
                }
                if (!isValidNavigableHref(rawHref)) return@forEach
                val fullUrl = resolveUrl(rule.baseURL, rawHref)
                if (fullUrl.isBlank() || !seenUrls.add(fullUrl)) return@forEach
                val label = node.text()
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                    .ifBlank {
                        node.attr("title").trim().ifBlank { "第 ${episodes.size + 1} 话" }
                    }
                episodes.add(RuleEpisode(title = label, url = fullUrl))
            }
            if (episodes.isNotEmpty()) {
                roads.add(RuleChapterRoad(name = "线路 ${roads.size + 1}", episodes = episodes))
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

    private fun isolateElementScope(scope: Element, baseUri: String): Element {
        if (scope is Document) return scope
        val isolatedDoc = Document(baseUri)
        val cloned = scope.clone()
        isolatedDoc.appendChild(cloned)
        return cloned
    }

    internal fun isValidNavigableHref(rawHref: String): Boolean {
        val t = rawHref.trim()
        if (t.isEmpty() || t.startsWith("#")) return false
        val lower = t.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
            return false
        }
        return true
    }

    private fun extractString(scope: Element, rawXpath: String): String {
        if (rawXpath.isBlank()) return scope.text()
        val attrName = extractTerminalAttrName(rawXpath)
        val elemPath = normalizeScopedXpath(rawXpath, stripAccessor = true).ifBlank { "." }
        val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
        return if (attrName != null) {
            target?.attr(attrName).orEmpty()
        } else {
            target?.text().orEmpty()
        }
    }

    private fun extractHref(scope: Element, rawXpath: String): String {
        if (rawXpath.isBlank()) return scope.attr("href")
        val attrName = extractTerminalAttrName(rawXpath)
        val readsText = rawXpath.trim().endsWith("/text()")
        val elemPath = normalizeScopedXpath(rawXpath, stripAccessor = true).ifBlank { "." }
        val target = if (elemPath == ".") scope else runCatching { scope.selectXpath(elemPath).first() }.getOrNull()
        return when {
            attrName != null -> target?.attr(attrName).orEmpty()
            readsText -> target?.text().orEmpty()
            else -> target?.attr("href").orEmpty()
        }
    }

    private fun extractTerminalAttrName(xpath: String): String? {
        val firstBranch = splitTopLevelUnion(xpath).firstOrNull()?.trim() ?: return null
        val m = Regex("""^(.*)/@([a-zA-Z0-9_-]+)$""").find(firstBranch)
        return m?.groupValues?.get(2)
    }

    internal fun normalizeRootXpath(xpath: String): String =
        splitTopLevelUnion(xpath)
            .map { stripTerminalAccessor(it) }
            .filter { it.isNotBlank() }
            .joinToString(" | ")

    internal fun normalizeScopedXpath(xpath: String, stripAccessor: Boolean = false): String {
        return splitTopLevelUnion(xpath)
            .mapNotNull { branch ->
                val raw = if (stripAccessor) stripTerminalAccessor(branch) else branch.trim()
                val t = raw.trim()
                if (t.isEmpty()) {
                    null
                } else {
                    when {
                        t.startsWith(".//") || t.startsWith("./") || t == "." -> t
                        t.startsWith("//") -> ".$t"
                        t.startsWith("/") -> ".$t"
                        t.startsWith("(") -> t
                        else -> ".//$t"
                    }
                }
            }
            .joinToString(" | ")
    }

    internal fun splitTopLevelUnion(xpath: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var bracketDepth = 0
        var parenDepth = 0

        for (ch in xpath) {
            when {
                ch == '\'' && !inDoubleQuote -> {
                    inSingleQuote = !inSingleQuote
                    current.append(ch)
                }
                ch == '"' && !inSingleQuote -> {
                    inDoubleQuote = !inDoubleQuote
                    current.append(ch)
                }
                !inSingleQuote && !inDoubleQuote && ch == '[' -> {
                    bracketDepth++
                    current.append(ch)
                }
                !inSingleQuote && !inDoubleQuote && ch == ']' -> {
                    bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                    current.append(ch)
                }
                !inSingleQuote && !inDoubleQuote && ch == '(' -> {
                    parenDepth++
                    current.append(ch)
                }
                !inSingleQuote && !inDoubleQuote && ch == ')' -> {
                    parenDepth = (parenDepth - 1).coerceAtLeast(0)
                    current.append(ch)
                }
                !inSingleQuote && !inDoubleQuote && bracketDepth == 0 && parenDepth == 0 && ch == '|' -> {
                    parts.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        parts.add(current.toString())
        return parts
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
