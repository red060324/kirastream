package io.github.red060324.kirastream.data.rule

data class RecommendedRuleMeta(
    val name: String,
    val badge: String,
    val summary: String,
    val defaultSelected: Boolean,
    val priority: Int,
)

/**
 * Self-hosted KiraStream rule repository defaults and search keyword normalizer.
 * Zero hardcoded third-party streaming site names or external rule repositories.
 */
object RecommendedKazumiRules {
    const val DEFAULT_REPO_URL =
        "https://raw.githubusercontent.com/red060324/kirastream-rules/main/index.json"
    const val DEFAULT_MIRROR_PREFIX = "https://gh-proxy.org/"

    val presets: List<RecommendedRuleMeta> = emptyList()

    fun findMeta(ruleName: String): RecommendedRuleMeta? = null

    fun isRecommended(ruleName: String): Boolean = false

    fun sortCatalogWithRecommendedFirst(items: List<RuleCatalogItem>): List<RuleCatalogItem> = items

    /**
     * Selects up to the first 6 rules in the user's configured rule repository by default.
     */
    fun defaultSelectedNames(items: List<RuleCatalogItem>): Set<String> =
        items.take(6).map { it.name }.toSet()

    private val regionParenRegex = Regex("""（[^）]*(?:仅限|港澳|台湾|中配|日配|粤配|版|字幕)[^）]*）|\([^)]*(?:仅限|Dub|Sub)[^)]*\)""", RegexOption.IGNORE_CASE)
    private val decorativeBracketsRegex = Regex("""[【】「」『』《》]""")
    private val seasonSuffixRegex = Regex(
        """(?i)\s*(第[一二三四五六七八九十0-9]+[季期部章篇]|Season\s*\d+|Part\s*\d+|Cour\s*\d+|S\d+|2nd\s*Season|3rd\s*Season).*$""",
    )

    private fun cleanBrackets(input: String): String =
        decorativeBracketsRegex.replace(regionParenRegex.replace(input, " "), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun stripTrailingPunctuation(input: String): String =
        input.trimEnd('!', '！', '?', '？', '.', '。', '♪', '☆', '★', '~', '～').trim()

    /**
     * Returns true when [text] contains CJK ideographs and no Japanese Hiragana/Katakana,
     * so Chinese site aliases (e.g. "超时空辉夜姬") are prioritized ahead of romaji/Japanese titles.
     */
    fun isChineseCandidate(text: String): Boolean {
        var hasCjk = false
        for (ch in text) {
            if (ch in '\u3040'..'\u30FF') return false
            if (ch in '\u4E00'..'\u9FFF') hasCjk = true
        }
        return hasCjk
    }

    /**
     * Generates prioritized clean search keywords from displayTitle, originalTitle, and Bangumi aliases
     * so rules don't fail with 0 results due to season suffixes, region brackets, or alternate Chinese titles.
     */
    fun deriveSearchCandidates(
        primaryTitle: String,
        originalTitle: String = "",
        aliases: List<String> = emptyList(),
    ): List<String> {
        val rawPool = buildList {
            add(primaryTitle)
            addAll(aliases)
            add(originalTitle)
        }
        val chineseOut = LinkedHashSet<String>()
        val otherOut = LinkedHashSet<String>()

        fun addVariants(raw: String, target: LinkedHashSet<String>) {
            val t = raw.trim()
            if (t.isEmpty()) return
            val noBrackets = cleanBrackets(t).ifEmpty { t }
            val stripped = seasonSuffixRegex.replace(noBrackets, "").trim()
            val punctStripped = stripTrailingPunctuation(stripped)
            if (punctStripped.length >= 2) target.add(punctStripped)
            if (stripped.length >= 2) target.add(stripped)
            if (noBrackets.length >= 2) target.add(noBrackets)
            if (t.length >= 2) target.add(t)
            val firstSeg = stripTrailingPunctuation(
                noBrackets
                    .split(' ', '　', ':', '：', '-', '－', '～', '~')
                    .firstOrNull()
                    ?.trim()
                    .orEmpty(),
            )
            if (firstSeg.length >= 2) target.add(firstSeg)
        }

        // Primary title clean variants always go first (keep season suffix first, then season-stripped base)
        val cleanPrimary = stripTrailingPunctuation(cleanBrackets(primaryTitle))
        val basePrimary = stripTrailingPunctuation(seasonSuffixRegex.replace(cleanPrimary, "").trim())
        val ordered = LinkedHashSet<String>()
        if (cleanPrimary.length >= 2) ordered.add(cleanPrimary)
        if (basePrimary.length >= 2) ordered.add(basePrimary)

        for (raw in rawPool) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (isChineseCandidate(t)) {
                addVariants(t, chineseOut)
            } else {
                addVariants(t, otherOut)
            }
        }

        ordered.addAll(chineseOut)
        ordered.addAll(otherOut)
        return ordered.toList()
    }
}
