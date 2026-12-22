package io.github.red060324.kirastream.core

/**
 * Compile-only guard for iOS targets in this refactoring stage.
 * Full iOS XPath runtime (e.g. system libxml2 / Kanna bridge) is deferred to Stage 3 with Xcode.
 */
actual object HtmlXpathEngine {
    actual fun parse(html: String, baseUri: String): HtmlNode {
        throw UnsupportedOperationException("iOS XPath runtime deferred to Stage 3")
    }
}
