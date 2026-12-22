package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.HtmlXpathEngine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Rule expressions are data. Accept a bounded subset, never execute rule scripts.
fun requiresVerification(rule: KazumiRule, html: String): Boolean {
    val config = rule.antiCrawlerConfig as? JsonObject ?: return false
    fun field(key: String) = (config[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    if (field("enabled") != "true" || html.length > 524288 || html.trimStart().firstOrNull() != '<') return false
    val marker = field("captchaDetectValue")
    if (marker.length !in 1..160) return false
    val page by lazy { HtmlXpathEngine.parse(html) }
    fun selector(expr: String): Boolean {
        if (expr.length !in 3..160 || !Regex("""//[a-zA-Z*][a-zA-Z0-9]*(\[@[\w-]+=['"][\w .:-]+['"]])?""").matches(expr)) return false
        return runCatching {
            page.selectXpath(expr).any { !it.hasAncestorMatching("[hidden], [type=hidden], template") }
        }.getOrDefault(false)
    }
    val matched = when (field("captchaDetectType")) {
        "1" -> selector(marker)
        "2" -> html.contains(marker)
        "3" -> marker.none { it in "(){}+*?\\" } && runCatching { Regex(marker).containsMatchIn(html) }.getOrDefault(false)
        else -> false
    }
    if (!matched) return false
    val signal = Regex("captcha|smart-verify|人机验证|点击验证|验证码|verify you are human", RegexOption.IGNORE_CASE)
    val interactive = selector(field("captchaButton")) || selector(field("captchaInput")) ||
        page.selectCss("button, input, iframe").any {
            !it.hasAncestorMatching("[hidden], [type=hidden], template") &&
                signal.containsMatchIn(it.id() + " " + it.attr("name") + " " + it.attr("placeholder") + " " + it.text())
        }
    if (!interactive && !page.text().contains(Regex("请完成人机验证|请完成安全验证|verify you are human", RegexOption.IGNORE_CASE))) return false
    // Some templates include the verification widget even in ordinary search results.
    return rule.searchMode == "api" || rule.searchList.isBlank() ||
        runCatching { KazumiHtmlExtractor.parseSearchResults(html, rule).isEmpty() }.getOrDefault(false)
}
