package io.github.red060324.kirastream.domain.policy

/**
 * Pure parser for anime search input supporting `tag:<label>` / `tag：<label>` / `TAG:<label>`
 * and optional trailing keywords (`tag:校园 青春`).
 */
data class AnimeSearchQuery(
    val keyword: String,
    val tag: String,
) {
    val isEmpty: Boolean
        get() = keyword.isBlank() && tag.isBlank()

    companion object {
        fun parse(raw: String): AnimeSearchQuery {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return AnimeSearchQuery(keyword = "", tag = "")

            val prefixMatch = TAG_PREFIX_REGEX.find(trimmed) ?: return AnimeSearchQuery(
                keyword = trimmed,
                tag = "",
            )
            val rest = trimmed.substring(prefixMatch.range.last + 1).trimStart()
            if (rest.isEmpty()) {
                return AnimeSearchQuery(keyword = "", tag = "")
            }
            val splitIdx = rest.indexOfFirst { it.isWhitespace() }
            return if (splitIdx < 0) {
                AnimeSearchQuery(keyword = "", tag = rest)
            } else {
                val tag = rest.substring(0, splitIdx).trim()
                val keyword = rest.substring(splitIdx + 1).trim()
                AnimeSearchQuery(keyword = keyword, tag = tag)
            }
        }

        fun formatTagQuery(tag: String): String = "tag:${tag.trim()}"

        private val TAG_PREFIX_REGEX = Regex("^tag[:：]", RegexOption.IGNORE_CASE)
    }
}
