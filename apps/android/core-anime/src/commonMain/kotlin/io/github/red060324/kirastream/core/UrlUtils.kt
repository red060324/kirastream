package io.github.red060324.kirastream.core

import okio.Path

data class ParsedHttpUrl(
    val scheme: String,
    val userInfo: String?,
    val host: String,
    val port: Int?,
    val rawPath: String,
    val rawQuery: String?,
    val rawFragment: String?,
) {
    val effectivePort: Int
        get() = port ?: if (scheme == "https") 443 else 80

    val authorityHostPort: String
        get() {
            val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val defaultPort = if (scheme == "https") 443 else 80
            return if (port == null || port == defaultPort) formattedHost else "$formattedHost:$port"
        }

    fun canonicalWithoutFragment(): String {
        val normPath = rawPath.ifEmpty { "/" }
        val q = if (rawQuery != null) "?$rawQuery" else ""
        val userPart = if (!userInfo.isNullOrEmpty()) "$userInfo@" else ""
        return "$scheme://$userPart$authorityHostPort$normPath$q"
    }
}

object UrlUtils {
    private val HEX = "0123456789ABCDEF".toCharArray()

    fun parseStrictHttpUrl(raw: String): ParsedHttpUrl? {
        val input = raw.trim()
        if (input.isEmpty()) return null
        if (input.any { it <= ' ' || it == '\u007F' }) return null

        val schemeEnd = input.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = input.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null

        val afterScheme = input.substring(schemeEnd + 3)
        if (afterScheme.isEmpty()) return null

        val fragIdx = afterScheme.indexOf('#')
        val beforeFrag = if (fragIdx >= 0) afterScheme.substring(0, fragIdx) else afterScheme
        val rawFragment = if (fragIdx >= 0) afterScheme.substring(fragIdx + 1) else null

        val queryIdx = beforeFrag.indexOf('?')
        val beforeQuery = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag
        val rawQuery = if (queryIdx >= 0) beforeFrag.substring(queryIdx + 1) else null

        val pathIdx = beforeQuery.indexOf('/')
        val authority = if (pathIdx >= 0) beforeQuery.substring(0, pathIdx) else beforeQuery
        val rawPath = if (pathIdx >= 0) beforeQuery.substring(pathIdx) else ""
        if (authority.isEmpty()) return null

        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx) else null
        val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1) else authority
        if (hostPort.isEmpty()) return null

        val host: String
        val port: Int?
        if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            val ipv6 = hostPort.substring(1, closeBracket)
            if (!isValidIpv6Literal(ipv6)) return null
            host = "[$ipv6]".lowercase()
            val rest = hostPort.substring(closeBracket + 1)
            port = parseOptionalPort(rest) ?: return null
        } else {
            if (hostPort.contains('[') || hostPort.contains(']')) return null
            val colonIdx = hostPort.indexOf(':')
            if (colonIdx >= 0) {
                if (hostPort.indexOf(':', colonIdx + 1) >= 0) return null
                host = hostPort.substring(0, colonIdx).lowercase()
                port = parseOptionalPort(hostPort.substring(colonIdx)) ?: return null
            } else {
                host = hostPort.lowercase()
                port = null
            }
            if (!isValidRegName(host)) return null
        }

        val normalizedPort = if (port == -1) null else port
        return ParsedHttpUrl(
            scheme = scheme,
            userInfo = userInfo,
            host = host,
            port = normalizedPort,
            rawPath = rawPath,
            rawQuery = rawQuery,
            rawFragment = rawFragment,
        )
    }

    private fun parseOptionalPort(rest: String): Int? {
        if (rest.isEmpty()) return -1
        if (!rest.startsWith(":")) return null
        val portStr = rest.substring(1)
        if (portStr.isEmpty() || portStr.any { !it.isDigit() }) return null
        val value = portStr.toIntOrNull() ?: return null
        return if (value in 1..65535) value else null
    }

    private fun isValidIpv6Literal(ipv6: String): Boolean {
        if (ipv6.isEmpty() || !ipv6.contains(':')) return false
        return ipv6.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }

    private fun isValidRegName(host: String): Boolean {
        if (host.isEmpty() || host.startsWith(".") || host.contains("..")) return false
        return host.all {
            it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' || it == '_' || it == '%' || it.code >= 128
        }
    }

    fun resolveRelativeUrl(baseUrl: String, ref: String): String {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val base = parseStrictHttpUrl(baseUrl)
        if (trimmed.startsWith("//")) {
            val scheme = base?.scheme ?: if (baseUrl.trim().startsWith("http://", ignoreCase = true)) "http" else "https"
            return "$scheme:$trimmed"
        }
        if (base == null) {
            val cleanBase = baseUrl.trim().trimEnd('/')
            return if (trimmed.startsWith("/")) "$cleanBase$trimmed" else "$cleanBase/$trimmed"
        }

        val origin = "${base.scheme}://${if (!base.userInfo.isNullOrEmpty()) "${base.userInfo}@" else ""}${base.authorityHostPort}"
        val fragIdx = trimmed.indexOf('#')
        val beforeFrag = if (fragIdx >= 0) trimmed.substring(0, fragIdx) else trimmed
        val fragPart = if (fragIdx >= 0) trimmed.substring(fragIdx) else ""

        val queryIdx = beforeFrag.indexOf('?')
        val refPath = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag
        val queryPart = if (queryIdx >= 0) beforeFrag.substring(queryIdx) else ""

        val mergedPath = when {
            refPath.isEmpty() -> {
                val basePath = base.rawPath.ifEmpty { "/" }
                if (queryPart.isNotEmpty()) basePath else basePath + (if (base.rawQuery != null) "?${base.rawQuery}" else "")
            }
            refPath.startsWith("/") -> removeDotSegments(refPath)
            else -> {
                val basePath = base.rawPath.ifEmpty { "/" }
                val baseDir = basePath.substringBeforeLast('/', "")
                removeDotSegments("$baseDir/$refPath")
            }
        }
        return if (refPath.isEmpty() && queryPart.isEmpty()) {
            "$origin$mergedPath$fragPart"
        } else {
            "$origin$mergedPath$queryPart$fragPart"
        }
    }

    private fun removeDotSegments(path: String): String {
        val input = path
        val output = mutableListOf<String>()
        val trailingSlash = input.endsWith("/") || input.endsWith("/.") || input.endsWith("/..") || input == "." || input == ".."
        for (segment in input.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (output.isNotEmpty()) output.removeAt(output.lastIndex)
                else -> output.add(segment)
            }
        }
        if (output.isEmpty()) return "/"
        val joined = "/" + output.joinToString("/")
        return if (trailingSlash) "$joined/" else joined
    }

    fun percentEncodeComponent(raw: String): String {
        val bytes = raw.encodeToByteArray()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            val isUnreserved = (ch in 'a'.code..'z'.code) ||
                (ch in 'A'.code..'Z'.code) ||
                (ch in '0'.code..'9'.code) ||
                ch == '-'.code || ch == '_'.code || ch == '.'.code || ch == '*'.code
            if (isUnreserved) {
                sb.append(ch.toChar())
            } else {
                sb.append('%')
                sb.append(HEX[(ch ushr 4) and 0x0F])
                sb.append(HEX[ch and 0x0F])
            }
        }
        return sb.toString()
    }

    fun percentDecodeComponent(raw: String, plusAsSpace: Boolean = true): String {
        val out = ByteArray(raw.length * 3)
        var outIdx = 0
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '+' && plusAsSpace -> {
                    out[outIdx++] = ' '.code.toByte()
                    i++
                }
                c == '%' && i + 2 < raw.length -> {
                    val hi = hexDigit(raw[i + 1])
                    val lo = hexDigit(raw[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        out[outIdx++] = ((hi shl 4) or lo).toByte()
                        i += 3
                    } else {
                        val enc = c.toString().encodeToByteArray()
                        enc.copyInto(out, outIdx)
                        outIdx += enc.size
                        i++
                    }
                }
                else -> {
                    val enc = c.toString().encodeToByteArray()
                    enc.copyInto(out, outIdx)
                    outIdx += enc.size
                    i++
                }
            }
        }
        return out.decodeToString(0, outIdx)
    }

    /**
     * Converts an Okio [Path] into an RFC 8089 `file:///` URI with UTF-8 percent-encoding
     * for spaces and non-ASCII characters and Windows drive-letter normalization.
     */
    fun pathToFileUri(path: Path): String {
        val normalized = path.toString().replace('\\', '/')
        val withLeadingSlash = when {
            normalized.startsWith("/") -> normalized
            normalized.length >= 2 && normalized[1] == ':' -> "/$normalized"
            else -> "/$normalized"
        }
        val encoded = withLeadingSlash.split('/').joinToString("/") { segment ->
            if (segment.isEmpty()) {
                ""
            } else if (segment.length == 2 && segment[0].isLetter() && segment[1] == ':') {
                segment
            } else {
                encodePathSegment(segment)
            }
        }
        return "file://$encoded"
    }

    private fun encodePathSegment(segment: String): String {
        val bytes = segment.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            val safe = (ch in 'a'.code..'z'.code) ||
                (ch in 'A'.code..'Z'.code) ||
                (ch in '0'.code..'9'.code) ||
                ch == '-'.code || ch == '_'.code || ch == '.'.code || ch == '~'.code
            if (safe) {
                sb.append(ch.toChar())
            } else {
                sb.append('%')
                sb.append(HEX[(ch ushr 4) and 0x0F])
                sb.append(HEX[ch and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
