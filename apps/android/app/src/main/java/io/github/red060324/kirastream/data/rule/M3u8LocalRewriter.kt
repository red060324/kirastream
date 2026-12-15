package io.github.red060324.kirastream.data.rule

import java.io.File
import java.net.URI
import java.security.MessageDigest

/**
 * Direct Kotlin port of Kazumi's `M3u8Parser.absolutizeUris` & `VideoWebviewController.notifySniffedSource`:
 * Playlists fetched via POST or constructed in-memory as JS Blobs cannot be re-fetched via GET by
 * ExoPlayer. Rewriting relative segment/key URIs to absolute URLs and saving a local `.m3u8` file
 * lets ExoPlayer read the manifest locally and stream segments over HTTP/2 directly.
 */
object M3u8LocalRewriter {
    private val uriAttrRegex = Regex("""URI="([^"]*)"""")

    fun absolutizeUris(content: String, baseUrl: String): String {
        val cleanBase = baseUrl.trim()
        val baseUri = runCatching { URI(cleanBase) }.getOrNull()

        fun resolveRef(ref: String): String {
            val trimmed = ref.trim()
            if (trimmed.isEmpty()) return ref
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            if (trimmed.startsWith("//")) {
                val scheme = baseUri?.scheme?.takeIf { it.isNotBlank() } ?: "https"
                return "$scheme:$trimmed"
            }
            if (baseUri != null && baseUri.host != null) {
                if (trimmed.startsWith("/")) {
                    val portPart = if (baseUri.port > 0) ":${baseUri.port}" else ""
                    return "${baseUri.scheme ?: "https"}://${baseUri.host}$portPart$trimmed"
                }
                val resolved = runCatching { baseUri.resolve(trimmed).toString() }.getOrNull()
                if (!resolved.isNullOrBlank()) return resolved
            }
            val slashIdx = cleanBase.substringBefore('?').lastIndexOf('/')
            return if (slashIdx > 8) {
                cleanBase.substring(0, slashIdx + 1) + trimmed
            } else {
                KazumiHtmlExtractor.resolveUrl(cleanBase, trimmed)
            }
        }

        return content.lineSequence().map { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                !trimmed.startsWith("#") -> resolveRef(trimmed)
                else -> uriAttrRegex.replace(line) { match ->
                    val rawRef = match.groupValues[1]
                    """URI="${resolveRef(rawRef)}""""
                }
            }
        }.joinToString("\n")
    }

    fun writeLocalPlaylist(cacheRootDir: File, rawM3u8Body: String, baseUrl: String): String {
        val dir = File(cacheRootDir, "kira_sniffed_playlists").apply { mkdirs() }
        // Evict stale playlists older than 6 hours
        val cutoff = System.currentTimeMillis() - 6L * 3600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
        val rewritten = absolutizeUris(rawM3u8Body, baseUrl)
        val hash = md5Hex(rewritten)
        val outFile = File(dir, "kira_$hash.m3u8")
        outFile.writeText(rewritten, Charsets.UTF_8)
        return outFile.toURI().toString()
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
