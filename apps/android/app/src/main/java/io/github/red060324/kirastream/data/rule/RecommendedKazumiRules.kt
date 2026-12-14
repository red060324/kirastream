package io.github.red060324.kirastream.data.rule

data class RecommendedRuleMeta(
    val name: String,
    val badge: String,
    val summary: String,
    val defaultSelected: Boolean,
    val priority: Int,
)

/**
 * Pure metadata & ranking hints for Kazumi-compatible remote `index.json` catalogs.
 * Contains NO third-party site URLs or bundled scraper JSONs — all rules are fetched
 * dynamically from the user-configured remote repository (matching Kazumi's clean client design).
 */
object RecommendedKazumiRules {
    const val DEFAULT_REPO_URL =
        "https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json"
    const val DEFAULT_MIRROR_PREFIX = "https://gh-proxy.org/"

    val presets: List<RecommendedRuleMeta> = listOf(
        RecommendedRuleMeta(
            name = "giriGiriLove",
            badge = "推荐 · 高画质主力",
            summary = "新番画质高、纯 API 响应快",
            defaultSelected = true,
            priority = 1,
        ),
        RecommendedRuleMeta(
            name = "AGE",
            badge = "推荐 · 片库最全",
            summary = "老番与完结番覆盖广，多线路稳定",
            defaultSelected = true,
            priority = 2,
        ),
        RecommendedRuleMeta(
            name = "DM84",
            badge = "推荐 · 稳定高速",
            summary = "维护活跃，适合日常追更与切源",
            defaultSelected = true,
            priority = 3,
        ),
        RecommendedRuleMeta(
            name = "LMM",
            badge = "推荐 · 高频维护",
            summary = "多线路补充，新老番覆盖均衡",
            defaultSelected = true,
            priority = 4,
        ),
        RecommendedRuleMeta(
            name = "mgnacg",
            badge = "备选 · 混合源",
            summary = "API 搜索 + XPath 选集，画质补充",
            defaultSelected = false,
            priority = 5,
        ),
        RecommendedRuleMeta(
            name = "moonci",
            badge = "备选 · 混合源",
            summary = "API 搜索 + XPath 选集，冷门分流补充",
            defaultSelected = false,
            priority = 6,
        ),
    )

    private val metaByLowerName: Map<String, RecommendedRuleMeta> =
        presets.associateBy { it.name.lowercase() }

    fun findMeta(ruleName: String): RecommendedRuleMeta? =
        metaByLowerName[ruleName.trim().lowercase()]

    fun isRecommended(ruleName: String): Boolean = findMeta(ruleName) != null

    /**
     * Sorts remote catalog items so recommended rules appear first in curated priority order,
     * followed by the remaining catalog items in their original order.
     */
    fun sortCatalogWithRecommendedFirst(items: List<RuleCatalogItem>): List<RuleCatalogItem> =
        items.sortedWith(
            compareBy<RuleCatalogItem> { findMeta(it.name)?.priority ?: Int.MAX_VALUE },
        )

    /**
     * Returns default-selected rule names present in the fetched remote catalog.
     * Falls back to the first 4 items if none of the curated names exist in a custom repo.
     */
    fun defaultSelectedNames(items: List<RuleCatalogItem>): Set<String> {
        val curated = items
            .filter { findMeta(it.name)?.defaultSelected == true }
            .map { it.name }
            .toSet()
        if (curated.isNotEmpty()) return curated
        return items.take(4).map { it.name }.toSet()
    }
}
