package io.github.red060324.kirastream.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private class JsoupHtmlNode(private val element: Element) : HtmlNode {
    override fun text(): String = element.text()

    override fun attr(name: String): String = element.attr(name)

    override fun id(): String = element.id()

    override fun selectXpath(xpath: String): List<HtmlNode> =
        element.selectXpath(xpath).map(::JsoupHtmlNode)

    override fun selectCss(css: String): List<HtmlNode> =
        element.select(css).map(::JsoupHtmlNode)

    override fun hasAncestorMatching(css: String): Boolean =
        element.closest(css) != null

    override fun isolate(baseUri: String): HtmlNode {
        if (element is Document) return this
        val isolatedDoc = Document(baseUri)
        val cloned = element.clone()
        isolatedDoc.appendChild(cloned)
        return JsoupHtmlNode(cloned)
    }
}

actual object HtmlXpathEngine {
    actual fun parse(html: String, baseUri: String): HtmlNode =
        JsoupHtmlNode(if (baseUri.isEmpty()) Jsoup.parse(html) else Jsoup.parse(html, baseUri))
}
