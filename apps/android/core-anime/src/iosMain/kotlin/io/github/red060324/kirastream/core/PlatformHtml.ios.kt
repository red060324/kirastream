package io.github.red060324.kirastream.core

/**
 * Narrow injectable HTML/XPath backend port for iOS.
 * Keeps `:core-anime` free of custom iOS-SDK CInterop so no-Xcode klib compilation succeeds,
 * while allowing the Swift shell (`KiraIOSCore` / system `libxml2`) to provide full runtime parsing.
 */
interface IosHtmlParserBackend {
    fun parse(html: String, baseUri: String): HtmlNode
}

actual object HtmlXpathEngine {
    private val lock = PlatformLock()
    private var backend: IosHtmlParserBackend? = null

    fun registerBackend(parser: IosHtmlParserBackend?) {
        lock.withLock {
            backend = parser
        }
    }

    actual fun parse(html: String, baseUri: String): HtmlNode {
        val parser = lock.withLock { backend }
            ?: throw UnsupportedOperationException("iOS HtmlParserBackend is not registered")
        return parser.parse(html, baseUri)
    }
}
