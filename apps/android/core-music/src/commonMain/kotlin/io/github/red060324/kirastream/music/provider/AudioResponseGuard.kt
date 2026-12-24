package io.github.red060324.kirastream.music.provider

/**
 * Pure functional-core guard that detects fake-200 non-audio responses (HTML/JSON/XML error pages)
 * in-place without issuing extra HTTP round-trips.
 *
 * Rules:
 * 1. [isRejectedContentType] applies to all HTTP 200/206 responses (any byte offset): explicitly
 *    rejects `text/` media types, `application/json`, `application/xml`, and `application/xhtml+xml`.
 *    Valid `audio/`, `video/`, `application/octet-stream`, and blank Content-Types are NOT
 *    rejected by header alone.
 * 2. [isTextPayloadSignature] MUST ONLY be called at logical byte offset `0` when
 *    [requiresMagicSniff] is true (blank or `application/octet-stream`), skipping optional UTF-8
 *    BOM and leading ASCII whitespace before matching non-audio text/markup/JSON signatures.
 */
object AudioResponseGuard {
    const val MAX_MAGIC_SNIFF_BYTES: Int = 64

    private val REJECTED_EXACT_TYPES: Set<String> = setOf(
        "application/json",
        "application/xml",
        "application/xhtml+xml",
    )

    private val REJECTED_PREFIXES: List<String> = listOf(
        "<!doctype",
        "<html",
        "<?xml",
        "{\"code\"",
        "{\"msg\"",
        "{\"error\"",
        "{\"status\"",
    )

    fun normalizeMimeType(contentType: String?): String =
        contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    fun isRejectedContentType(contentType: String?): Boolean {
        val mime = normalizeMimeType(contentType)
        if (mime.isEmpty()) return false
        return mime.startsWith("text/") || mime in REJECTED_EXACT_TYPES
    }

    fun requiresMagicSniff(contentType: String?): Boolean {
        val mime = normalizeMimeType(contentType)
        return mime.isEmpty() || mime == "application/octet-stream"
    }

    fun isTextPayloadSignature(prefix: ByteArray, length: Int = prefix.size): Boolean {
        val limit = length.coerceIn(0, prefix.size)
        if (limit == 0) return false
        var pos = 0
        // Skip optional UTF-8 BOM (EF BB BF)
        if (limit >= 3 &&
            (prefix[0].toInt() and 0xFF) == 0xEF &&
            (prefix[1].toInt() and 0xFF) == 0xBB &&
            (prefix[2].toInt() and 0xFF) == 0xBF
        ) {
            pos = 3
        }
        // Skip leading ASCII whitespace
        while (pos < limit) {
            val b = prefix[pos].toInt() and 0xFF
            if (b == 0x20 || b == 0x09 || b == 0x0D || b == 0x0A) {
                pos++
            } else {
                break
            }
        }
        val remaining = limit - pos
        if (remaining < 5) return false

        for (sig in REJECTED_PREFIXES) {
            if (remaining < sig.length) continue
            var matched = true
            for (i in sig.indices) {
                var c = prefix[pos + i].toInt() and 0xFF
                if (c in 'A'.code..'Z'.code) c += 32
                if (c != sig[i].code) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }
}
