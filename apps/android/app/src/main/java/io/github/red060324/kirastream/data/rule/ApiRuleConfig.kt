package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@Serializable
data class ApiRequestConfig(
    val method: String = "GET",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val query: Map<String, String> = emptyMap(),
    val bodyType: String = "none", // "none" | "json" | "form"
    val body: String = "",
)

@Serializable
data class ApiSearchConfig(
    val request: ApiRequestConfig = ApiRequestConfig(),
    val listPath: String = "$.data[*]",
    val namePath: String = "$.name",
    val sourcePath: String = "$.url",
    val sourceTemplate: String = "",
)

@Serializable
data class ApiEpisodePageConfig(
    val url: String = "",
    val query: Map<String, String> = emptyMap(),
)

@Serializable
data class ApiChapterConfig(
    val request: ApiRequestConfig = ApiRequestConfig(),
    val format: String = "nested", // "nested" | "delimited"
    val roadsPath: String = "$.data.roads[*]",
    val roadNamePath: String = "$.name",
    val episodesPath: String = "$.episodes[*]",
    val episodeNamePath: String = "$.name",
    val episodeUrlPath: String = "$.url",
    val roadNamesPath: String = "",
    val roadEpisodesPath: String = "",
    val roadSeparator: String = "$$$",
    val episodeSeparator: String = "#",
    val fieldSeparator: String = "$",
    val variables: Map<String, String> = emptyMap(),
    val episodePage: ApiEpisodePageConfig? = null,
)

/**
 * Pure Kotlin evaluator for Kazumi's RestrictedJsonPath syntax: `$.a.b[0][*]['key']`.
 */
object RestrictedJsonPath {
    fun read(root: JsonElement, expression: String): List<JsonElement> {
        val expr = expression.trim()
        if (expr.isEmpty() || !expr.startsWith("$")) return emptyList()
        var current = listOf(root)
        var i = 1
        while (i < expr.length && current.isNotEmpty()) {
            when (expr[i]) {
                '.' -> {
                    i++
                    val start = i
                    while (i < expr.length && expr[i] != '.' && expr[i] != '[') {
                        i++
                    }
                    val key = expr.substring(start, i)
                    if (key.isEmpty()) return emptyList()
                    current = current.mapNotNull { el ->
                        (el as? JsonObject)?.get(key)?.takeIf { it !is JsonNull }
                    }
                }
                '[' -> {
                    val end = expr.indexOf(']', i + 1)
                    if (end < 0) return emptyList()
                    val token = expr.substring(i + 1, end).trim()
                    i = end + 1
                    current = when {
                        token == "*" -> current.flatMap { el ->
                            when (el) {
                                is JsonArray -> el.toList()
                                is JsonObject -> el.values.toList()
                                else -> emptyList()
                            }
                        }
                        token.toIntOrNull() != null -> {
                            val idx = token.toInt()
                            current.mapNotNull { el ->
                                (el as? JsonArray)?.getOrNull(idx)?.takeIf { it !is JsonNull }
                            }
                        }
                        (token.startsWith("'") && token.endsWith("'")) ||
                            (token.startsWith("\"") && token.endsWith("\"")) -> {
                            val key = token.substring(1, token.length - 1)
                            current.mapNotNull { el ->
                                (el as? JsonObject)?.get(key)?.takeIf { it !is JsonNull }
                            }
                        }
                        else -> emptyList()
                    }
                }
                else -> return emptyList()
            }
        }
        return current
    }

    fun readFirstString(root: JsonElement, expression: String): String {
        if (expression.isBlank()) return ""
        val first = read(root, expression).firstOrNull() ?: return ""
        return when (first) {
            is JsonPrimitive -> first.content.trim()
            else -> first.toString().trim()
        }
    }
}

/**
 * Pure JVM-testable parser for Kazumi JSON API rules (`searchMode == "api"` / `chapterMode == "api"`).
 */
object ApiRuleExtractor {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun encodeUriComponent(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun renderTemplate(template: String, vars: Map<String, String>, urlEncode: Boolean = false): String {
        var result = template
        // Replace longer variable names first so @episodeIndex1 / @episodeNumber don't partially match @episodeIndex
        vars.entries
            .sortedByDescending { it.key.length }
            .forEach { (k, v) ->
                val replacement = if (urlEncode) encodeUriComponent(v) else v
                result = result.replace("@$k", replacement)
            }
        return result
    }

    fun parseSearch(
        rawJson: String,
        config: ApiSearchConfig,
        ruleName: String,
        baseUrl: String,
        resolveAsUrl: Boolean = true,
    ): List<RuleSearchHit> {
        val doc = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val nodes = RestrictedJsonPath.read(doc, config.listPath)
        return nodes.mapNotNull { node ->
            val title = RestrictedJsonPath.readFirstString(node, config.namePath)
            val rawSource = RestrictedJsonPath.readFirstString(node, config.sourcePath)
            if (title.isBlank() || rawSource.isBlank()) return@mapNotNull null

            val resolvedSource = if (config.sourceTemplate.isNotBlank()) {
                val encoded = encodeUriComponent(rawSource)
                config.sourceTemplate.replace("@source", encoded)
            } else {
                rawSource
            }
            val detailUrl = if (!resolveAsUrl && config.sourceTemplate.isBlank()) {
                resolvedSource
            } else {
                KazumiHtmlExtractor.resolveUrl(baseUrl, resolvedSource)
            }
            if (detailUrl.isBlank()) null else RuleSearchHit(ruleName, title, detailUrl)
        }
    }

    fun parseChapters(
        rawJson: String,
        config: ApiChapterConfig,
        baseUrl: String,
    ): List<RuleChapterRoad> {
        val doc = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val extraVars = mutableMapOf<String, String>()
        config.variables.forEach { (k, path) ->
            extraVars[k] = RestrictedJsonPath.readFirstString(doc, path)
        }

        return if (config.format.equals("delimited", ignoreCase = true)) {
            parseDelimitedChapters(doc, config, baseUrl, extraVars)
        } else {
            parseNestedChapters(doc, config, baseUrl, extraVars)
        }
    }

    private fun parseNestedChapters(
        doc: JsonElement,
        config: ApiChapterConfig,
        baseUrl: String,
        extraVars: Map<String, String>,
    ): List<RuleChapterRoad> {
        val roadNodes = if (config.roadsPath.isNotBlank()) {
            RestrictedJsonPath.read(doc, config.roadsPath)
        } else {
            listOf(doc)
        }
        val roads = mutableListOf<RuleChapterRoad>()
        roadNodes.forEachIndexed { rIdx, roadNode ->
            val roadName = RestrictedJsonPath.readFirstString(roadNode, config.roadNamePath)
                .ifBlank { "线路 ${rIdx + 1}" }
            val epNodes = if (config.episodesPath.isNotBlank()) {
                RestrictedJsonPath.read(roadNode, config.episodesPath)
            } else {
                listOf(roadNode)
            }
            val episodes = epNodes.mapIndexedNotNull { epIdx, epNode ->
                val epName = RestrictedJsonPath.readFirstString(epNode, config.episodeNamePath)
                    .ifBlank { "第 ${epIdx + 1} 话" }
                val rawUrl = if (config.episodePage != null && config.episodePage.url.isNotBlank()) {
                    val vars = extraVars + mapOf(
                        "roadIndex" to rIdx.toString(),
                        "roadNumber" to (rIdx + 1).toString(),
                        "roadIndex1" to (rIdx + 1).toString(),
                        "episodeIndex" to epIdx.toString(),
                        "episodeNumber" to (epIdx + 1).toString(),
                        "episodeIndex1" to (epIdx + 1).toString(),
                        "episodeUrl" to RestrictedJsonPath.readFirstString(epNode, config.episodeUrlPath),
                    )
                    buildEpisodePageUrl(config.episodePage, vars)
                } else {
                    RestrictedJsonPath.readFirstString(epNode, config.episodeUrlPath)
                }
                val fullUrl = KazumiHtmlExtractor.resolveUrl(baseUrl, rawUrl)
                if (fullUrl.isBlank()) null else RuleEpisode(title = epName, url = fullUrl)
            }
            if (episodes.isNotEmpty()) {
                roads.add(RuleChapterRoad(name = roadName, episodes = episodes))
            }
        }
        return roads
    }

    private fun parseDelimitedChapters(
        doc: JsonElement,
        config: ApiChapterConfig,
        baseUrl: String,
        extraVars: Map<String, String>,
    ): List<RuleChapterRoad> {
        val roadSep = config.roadSeparator.ifEmpty { "$$$" }
        val epSep = config.episodeSeparator.ifEmpty { "#" }
        val fieldSep = config.fieldSeparator.ifEmpty { "$" }

        val rawNames = RestrictedJsonPath.readFirstString(doc, config.roadNamesPath)
        val rawLists = RestrictedJsonPath.readFirstString(doc, config.roadEpisodesPath)
        if (rawLists.isBlank()) return emptyList()

        val roadNameParts = if (rawNames.isNotBlank()) rawNames.split(roadSep) else emptyList()
        val roadListParts = rawLists.split(roadSep)

        val roads = mutableListOf<RuleChapterRoad>()
        roadListParts.forEachIndexed { rIdx, roadStr ->
            val roadName = roadNameParts.getOrNull(rIdx)?.trim().orEmpty().ifBlank { "线路 ${rIdx + 1}" }
            val episodes = roadStr.split(epSep).mapIndexedNotNull { epIdx, entry ->
                val trimmed = entry.trim()
                if (trimmed.isEmpty()) return@mapIndexedNotNull null
                val parts = trimmed.split(fieldSep)
                val epName = parts.getOrNull(0)?.trim().orEmpty().ifBlank { "第 ${epIdx + 1} 话" }
                val rawUrlPart = parts.getOrNull(1)?.trim().orEmpty()
                val rawUrl = if (config.episodePage != null && config.episodePage.url.isNotBlank()) {
                    val vars = extraVars + mapOf(
                        "roadIndex" to rIdx.toString(),
                        "roadNumber" to (rIdx + 1).toString(),
                        "roadIndex1" to (rIdx + 1).toString(),
                        "episodeIndex" to epIdx.toString(),
                        "episodeNumber" to (epIdx + 1).toString(),
                        "episodeIndex1" to (epIdx + 1).toString(),
                        "episodeUrl" to rawUrlPart,
                    )
                    buildEpisodePageUrl(config.episodePage, vars)
                } else {
                    rawUrlPart
                }
                val fullUrl = KazumiHtmlExtractor.resolveUrl(baseUrl, rawUrl)
                if (fullUrl.isBlank()) null else RuleEpisode(title = epName, url = fullUrl)
            }
            if (episodes.isNotEmpty()) {
                roads.add(RuleChapterRoad(name = roadName, episodes = episodes))
            }
        }
        return roads
    }

    private fun buildEpisodePageUrl(page: ApiEpisodePageConfig, vars: Map<String, String>): String {
        val base = renderTemplate(page.url, vars, urlEncode = false)
        if (page.query.isEmpty()) return base
        val sep = if (base.contains("?")) "&" else "?"
        val qs = page.query.entries.joinToString("&") { (k, v) ->
            val rendered = renderTemplate(v, vars, urlEncode = false)
            "${encodeUriComponent(k)}=${encodeUriComponent(rendered)}"
        }
        return "$base$sep$qs"
    }
}
