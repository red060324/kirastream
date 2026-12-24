package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError

object LxHeaderParser {
    const val MAX_SCRIPT_BYTES: Int = 2 * 1024 * 1024

    private val HEADER_TAG_REGEX = Regex("""^\s*[*!]?\s*@(\w+)\s+(.*)$""")

    fun parse(rawScript: String): LxScriptMetadata {
        if (rawScript.isBlank()) {
            throw MusicDomainException(MusicError.ScriptInvalid("脚本内容为空"))
        }
        if (rawScript.encodeToByteArray().size > MAX_SCRIPT_BYTES) {
            throw MusicDomainException(MusicError.SecurityViolation("脚本体积超过 2MB 上限"))
        }

        val tags = linkedMapOf<String, String>()
        val headerBlock = extractHeaderComment(rawScript)
        for (line in headerBlock.lineSequence()) {
            val match = HEADER_TAG_REGEX.matchEntire(line) ?: continue
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2].trim()
            if (value.isNotEmpty() && key !in tags) {
                tags[key] = value
            }
        }

        val name = tags["name"]?.takeIf { it.isNotBlank() } ?: "未命名音源"
        return LxScriptMetadata(
            name = name,
            description = tags["description"].orEmpty(),
            version = tags["version"].orEmpty(),
            author = tags["author"].orEmpty(),
            homepage = tags["homepage"].orEmpty(),
        )
    }

    private fun extractHeaderComment(raw: String): String {
        val start = raw.indexOf("/*")
        if (start < 0 || start > 2048) return raw.take(2048)
        val end = raw.indexOf("*/", startIndex = start + 2)
        if (end < 0) return raw.substring(start, minOf(raw.length, start + 4096))
        return raw.substring(start + 2, end)
    }
}
