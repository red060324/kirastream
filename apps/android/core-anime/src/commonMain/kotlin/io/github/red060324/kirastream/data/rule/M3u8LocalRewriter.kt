package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.currentTimeMillis
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path

/**
 * Rewrites relative segment/key URIs in POST/Blob `.m3u8` playlists to absolute URLs
 * and saves a local `.m3u8` file with RFC 8089 `file:///` URI encoding.
 */
object M3u8LocalRewriter {
    private val uriAttrRegex = Regex("""URI="([^"]*)"""")

    fun absolutizeUris(content: String, baseUrl: String): String {
        val cleanBase = baseUrl.trim()
        val parsedBase = UrlUtils.parseStrictHttpUrl(cleanBase)

        fun resolveRef(ref: String): String {
            val trimmed = ref.trim()
            if (trimmed.isEmpty()) return ref
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            if (trimmed.startsWith("//")) {
                val scheme = parsedBase?.scheme?.takeIf { it.isNotBlank() } ?: "https"
                return "$scheme:$trimmed"
            }
            if (parsedBase != null) {
                return UrlUtils.resolveRelativeUrl(cleanBase, trimmed)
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

    fun writeLocalPlaylist(
        cacheRootDir: Path,
        rawM3u8Body: String,
        baseUrl: String,
        fileSystem: FileSystem = FileSystem.SYSTEM,
    ): String {
        val dir = cacheRootDir / "kira_sniffed_playlists"
        fileSystem.createDirectories(dir)
        // Evict stale playlists older than 6 hours
        val cutoff = currentTimeMillis() - 6L * 3600_000L
        fileSystem.listOrNull(dir)?.forEach { path ->
            val meta = fileSystem.metadataOrNull(path)
            val lastMod = meta?.lastModifiedAtMillis
            if (meta?.isRegularFile == true && lastMod != null && lastMod < cutoff) {
                runCatching { fileSystem.delete(path, mustExist = false) }
            }
        }
        val rewritten = absolutizeUris(rawM3u8Body, baseUrl)
        val hash = rewritten.encodeUtf8().md5().hex()
        val outFile = dir / "kira_$hash.m3u8"
        fileSystem.write(outFile) { writeUtf8(rewritten) }
        return UrlUtils.pathToFileUri(outFile)
    }
}
