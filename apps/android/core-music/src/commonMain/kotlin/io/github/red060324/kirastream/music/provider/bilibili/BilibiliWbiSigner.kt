package io.github.red060324.kirastream.music.provider.bilibili

import io.github.red060324.kirastream.music.provider.Md5
import io.ktor.http.Url

/**
 * Pure-function helpers for Bilibili WBI signing (RFC 3986 `%20` encoding + RFC 1321 MD5),
 * title HTML sanitization, cover URL normalization, duration parsing, and conservative stream expiry.
 */
object BilibiliWbiSigner {
    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    private const val FILTERED_WBI_CHARS = "!'()*"
    private const val UPPER_HEX = "0123456789ABCDEF"

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val DECIMAL_ENTITY_REGEX = Regex("&#(\\d{1,7});")
    private val HEX_ENTITY_REGEX = Regex("&#[xX]([0-9a-fA-F]{1,6});")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

    const val EXPIRY_SAFETY_MARGIN_MS: Long = 5L * 60L * 1_000L
    const val MAX_STREAM_TTL_MS: Long = 30L * 60L * 1_000L
    const val MIN_STREAM_TTL_MS: Long = 60L * 1_000L

    fun extractKeyFromUrl(url: String): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        val fileName = clean.substringAfterLast('/', "")
        return fileName.substringBeforeLast('.', fileName)
    }

    fun deriveMixinKey(imgKey: String, subKey: String): String {
        val raw = imgKey + subKey
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(32)
        for (idx in MIXIN_KEY_ENC_TAB) {
            if (idx < raw.length) {
                sb.append(raw[idx])
                if (sb.length == 32) break
            }
        }
        return sb.toString()
    }

    /**
     * Strict RFC 3986 percent-encoding: unreserved `[A-Za-z0-9-_.~]` kept literal,
     * spaces encoded as `%20` (never `+`), uppercase hexadecimal digits.
     */
    fun encodeRfc3986(value: String): String {
        val bytes = value.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xff
            val unreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(UPPER_HEX[c ushr 4])
                sb.append(UPPER_HEX[c and 0x0f])
            }
        }
        return sb.toString()
    }

    /**
     * Signs WBI parameters and returns the exact encoded query string (including `wts` and `w_rid`)
     * to be appended verbatim to the request URL.
     */
    fun signQuery(
        params: Map<String, String>,
        mixinKey: String,
        wtsSeconds: Long,
    ): String {
        val allParams = LinkedHashMap<String, String>(params.size + 1)
        for ((k, v) in params) {
            allParams[k] = v.filterNot { it in FILTERED_WBI_CHARS }
        }
        allParams["wts"] = wtsSeconds.toString()

        val sortedKeys = allParams.keys.sorted()
        val encodedQuery = buildString {
            for (i in sortedKeys.indices) {
                if (i > 0) append('&')
                val key = sortedKeys[i]
                val value = allParams.getValue(key)
                append(encodeRfc3986(key))
                append('=')
                append(encodeRfc3986(value))
            }
        }
        val wRid = Md5.hex((encodedQuery + mixinKey).encodeToByteArray())
        return "$encodedQuery&w_rid=$wRid"
    }

    /**
     * Strips search highlight HTML tags and decodes HTML entities, intentionally decoding `&amp;`
     * last to prevent double-unescaping sequences such as `&amp;lt;`.
     */
    fun cleanTitle(raw: String): String {
        if (raw.isEmpty()) return ""
        val withoutTags = HTML_TAG_REGEX.replace(raw, "")
        val decodedNamed = withoutTags
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        val decodedDecimal = DECIMAL_ENTITY_REGEX.replace(decodedNamed) { match ->
            val cp = match.groupValues[1].toIntOrNull()
            decodeCodePointOrOriginal(cp, match.value)
        }
        val decodedHex = HEX_ENTITY_REGEX.replace(decodedDecimal) { match ->
            val cp = match.groupValues[1].toIntOrNull(16)
            decodeCodePointOrOriginal(cp, match.value)
        }
        val decodedAmp = decodedHex.replace("&amp;", "&")
        return MULTI_WHITESPACE_REGEX.replace(decodedAmp, " ").trim()
    }

    fun normalizeCoverUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val stripped = trimmed.substringBefore('#').substringBefore('?').trim()
        return when {
            stripped.startsWith("//") -> "https:$stripped"
            stripped.startsWith("http://", ignoreCase = true) -> "https://${stripped.substring(7)}"
            stripped.startsWith("https://", ignoreCase = true) -> "https://${stripped.substring(8)}"
            else -> ""
        }
    }

    fun parseDurationMs(raw: String?): Long {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return 0L
        if (':' !in clean) {
            return clean.toLongOrNull()?.coerceAtLeast(0L)?.times(1_000L) ?: 0L
        }
        val parts = clean.split(':')
        if (parts.size !in 2..3) return 0L
        var totalSeconds = 0L
        for (part in parts) {
            val value = part.trim().toLongOrNull() ?: return 0L
            if (value < 0L) return 0L
            totalSeconds = totalSeconds * 60L + value
        }
        return totalSeconds * 1_000L
    }

    fun computeExpiresAtEpochMs(streamUrl: String, nowMs: Long): Long {
        val maxCap = nowMs + MAX_STREAM_TTL_MS
        val minFloor = nowMs + MIN_STREAM_TTL_MS
        val deadlineSec = runCatching { Url(streamUrl).parameters["deadline"]?.toLongOrNull() }.getOrNull()
            ?: extractDeadlineFromRawQuery(streamUrl)
        if (deadlineSec == null || deadlineSec <= 0L) {
            return maxCap
        }
        val conservative = minOf(deadlineSec * 1_000L - EXPIRY_SAFETY_MARGIN_MS, maxCap)
        return maxOf(conservative, minFloor)
    }

    private fun extractDeadlineFromRawQuery(url: String): Long? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == "deadline") {
                return pair.substring(eq + 1).toLongOrNull()
            }
        }
        return null
    }

    private fun decodeCodePointOrOriginal(codePoint: Int?, original: String): String {
        if (codePoint == null || codePoint < 0x20 || codePoint > 0x10FFFF) return original
        return if (codePoint <= 0xFFFF) {
            codePoint.toChar().toString()
        } else {
            val adjusted = codePoint - 0x10000
            val high = (0xD800 + (adjusted ushr 10)).toChar()
            val low = (0xDC00 + (adjusted and 0x3FF)).toChar()
            charArrayOf(high, low).concatToString()
        }
    }
}
