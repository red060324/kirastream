package io.github.red060324.kirastream.desktop.shared.proxy

import okhttp3.HttpUrl

sealed interface ProxyUpstreamFailure {
    data object NonAudio : ProxyUpstreamFailure
    data class HttpStatus(val code: Int) : ProxyUpstreamFailure
    data object SsrfBlocked : ProxyUpstreamFailure
    data class NetworkError(val message: String) : ProxyUpstreamFailure
}

/** Pass only the previous hop's surviving headers, even when a playlist returns to its initial host. */
internal fun forwardedMediaHeaders(from: HttpUrl, to: HttpUrl, headers: Map<String, String>): Map<String, String> {
    if (from.isHttps && !to.isHttps) throw SsrfBlockedException("禁止媒体地址降级至 HTTP")
    if (from.scheme == to.scheme && !UpstreamAddressValidator.isCrossOrigin(from, to)) return headers
    if (!from.isHttps || !to.isHttps) return emptyMap()
    return headers.filterKeys { it.equals("Referer", true) || it.equals("User-Agent", true) }
}

internal data class UpstreamRange(val start: Long, val end: Long, val total: Long) {
    val isComplete get() = start == 0L && total > 0L && end == total - 1L

    companion object {
        private val syntax = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        fun parse(raw: String): UpstreamRange? {
            val (a, b, c) = syntax.matchEntire(raw.trim())?.destructured ?: return null
            val start = a.toLongOrNull() ?: return null
            val end = b.toLongOrNull() ?: return null
            val total = if (c == "*") -1L else c.toLongOrNull() ?: return null
            if (end < start || (total >= 0 && end >= total)) return null
            return UpstreamRange(start, end, total)
        }
    }
}
