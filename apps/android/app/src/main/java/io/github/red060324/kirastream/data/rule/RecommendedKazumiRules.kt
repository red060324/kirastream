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

    /**
     * Generates prioritized clean search keywords from displayTitle, originalTitle, and Bangumi aliases
     * so rules don't fail with 0 results due to season suffixes or region brackets.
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
        val out = LinkedHashSet<String>()
        for (raw in rawPool) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            val noBrackets = cleanBrackets(t)
            if (noBrackets.isNotEmpty() && noBrackets != t) {
                out.add(noBrackets)
            }
            val stripped = seasonSuffixRegex.replace(noBrackets.ifEmpty { t }, "").trim()
            val punctStripped = stripped.trimEnd('!', '！', '?', '？', '.', '。', '♪', '☆', '★', '~', '～').trim()
            out.add(t)
            if (stripped.length >= 2) {
                out.add(stripped)
            }
            if (punctStripped.length >= 2) {
                out.add(punctStripped)
            }
            val firstSeg = (noBrackets.ifEmpty { t })
                .split(' ', '　', ':', '：', '-', '－', '～', '~')
                .firstOrNull()
                ?.trim()
                .orEmpty()
            if (firstSeg.length >= 2) {
                out.add(firstSeg)
            }
        }
        // Put cleaned non-bracket title first if primaryTitle had bracket noise like "【...】" or "（仅限...）"
        val cleanPrimary = cleanBrackets(primaryTitle)
        val ordered = LinkedHashSet<String>()
        if (cleanPrimary.length >= 2) ordered.add(cleanPrimary)
        val basePrimary = seasonSuffixRegex.replace(cleanPrimary, "").trim()
        if (basePrimary.length >= 2) ordered.add(basePrimary)
        ordered.addAll(out)
        return ordered.toList()
    }
}
