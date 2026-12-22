package io.github.red060324.kirastream.core

interface HtmlNode {
    fun text(): String
    fun attr(name: String): String
    fun id(): String
    fun selectXpath(xpath: String): List<HtmlNode>
    fun selectCss(css: String): List<HtmlNode>
    fun hasAncestorMatching(css: String): Boolean
    fun isolate(baseUri: String): HtmlNode
}

expect object HtmlXpathEngine {
    fun parse(html: String, baseUri: String = ""): HtmlNode
}
