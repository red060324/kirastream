package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.json.*
import java.security.MessageDigest

internal fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256")
    .digest(this).joinToString("") { "%02x".format(it) }

internal fun sourceId(url: String): String {
    val normalized = KazumiRuleCatalogParser.resolveIndexUrl(url)
    val raw = KazumiRuleCatalogParser.MIRROR_PREFIXES.fold(normalized) { value, prefix -> value.removePrefix(prefix) }
    return raw.toByteArray().sha256()
}

internal val numericVersion = Regex("[0-9]+([.][0-9]+)*")
internal fun versionOrder(a: String, b: String): Int? {
    if (!numericVersion.matches(a) || !numericVersion.matches(b)) return null
    val left = a.split('.')
    val right = b.split('.')
    repeat(maxOf(left.size, right.size)) { i ->
        val x = left.getOrNull(i)?.trimStart('0').orEmpty()
        val y = right.getOrNull(i)?.trimStart('0').orEmpty()
        val diff = if (x.length == y.length) x.compareTo(y) else x.length.compareTo(y.length)
        if (diff != 0) return diff
    }
    return 0
}

internal data class RuleDirectory(val url: String, val mirror: Boolean, val items: List<RuleCatalogItem>) {
    val origin = sourceId(url)
}

internal fun directory(raw: String, url: String, mirror: Boolean): RuleDirectory {
    val array = Json.parseToJsonElement(raw).jsonArray
    val parsed = KazumiRuleCatalogParser.parseIndex(raw)
    require(array.size == parsed.size)
    val names = mutableSetOf<String>()
    val verify = sourceId(url) == sourceId(RecommendedKazumiRules.DEFAULT_REPO_URL) ||
        array.any { "sha256" in it.jsonObject }
    return RuleDirectory(url, mirror, parsed.mapIndexed { i, item ->
        val row = array[i].jsonObject
        require(names.add(item.name.lowercase()) && item.name.none { it in "/\\?#" })
        require(row["name"]?.jsonPrimitive?.content == item.name)
        require(row["version"]?.jsonPrimitive?.content == item.version && numericVersion.matches(item.version))
        val hash = row["sha256"]?.jsonPrimitive?.content
        if (verify) require(hash != null && hash.matches(Regex("[a-f0-9]{64}")))
        item.copy(sha256 = hash)
    })
}

internal fun verifiedRule(raw: String, item: RuleCatalogItem): KazumiRule {
    val row = Json.parseToJsonElement(raw).jsonObject
    require(row["name"]?.jsonPrimitive?.content == item.name && row["version"]?.jsonPrimitive?.content == item.version)
    val rule = KazumiRuleParser.parseMany(raw).single()
    require(rule.name == item.name && rule.version == item.version)
    require(listOf(rule.searchMode, rule.chapterMode).all { it == "api" || it == "xpath" })
    require(KazumiRuleParser.parseMany(KazumiRuleParser.encodeMany(listOf(rule))).single() == rule)
    return rule
}

internal suspend fun RuleDirectory.download(engine: KazumiRuleEngine, item: RuleCatalogItem): KazumiRule {
    require(item in items)
    val urls = KazumiRuleCatalogParser.resolveRuleFileCandidateUrls(url, item.name, mirror)
    return verifiedRule(engine.fetchRawTextWithFallback(urls, item.sha256).getOrThrow(), item)
}
