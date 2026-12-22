package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
data class KazumiRule(
    val api: String = "1",
    val type: String = "anime",
    val name: String,
    val version: String = "1.0",
    val useWebview: Boolean = true,
    val usePost: Boolean = false,
    val useLegacyParser: Boolean = false,
    val userAgent: String = "",
    val referer: String = "",
    val baseURL: String,
    val searchURL: String = "",
    val searchList: String = "",
    val searchName: String = "",
    val searchResult: String = "",
    val chapterRoads: String = "",
    val chapterResult: String = "",
    val searchMode: String = "xpath", // "xpath" | "api"
    val chapterMode: String = "xpath", // "xpath" | "api"
    val searchApiConfig: ApiSearchConfig? = null,
    val chapterApiConfig: ApiChapterConfig? = null,
    // Opaque metadata only. The manual WebView does not execute rule scripts.
    val antiCrawlerConfig: JsonElement? = null,
)

/**
 * Parses Kazumi-compatible JSON rules (XPath, JSON API, and Hybrid modes) from
 * single JSON objects, JSON arrays, or Base64 / kazumi:// encoded strings.
 */
object KazumiRuleParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseMany(rawInput: String): List<KazumiRule> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()

        val decodedJson = decodeIfBase64OrScheme(trimmed)
        val root = runCatching { json.parseToJsonElement(decodedJson) }.getOrNull() ?: return emptyList()

        return when (root) {
            is JsonObject -> listOfNotNull(parseObject(root))
            is JsonArray -> root.mapNotNull { el -> (el as? JsonObject)?.let(::parseObject) }
            else -> emptyList()
        }
    }

    fun encodeMany(rules: List<KazumiRule>): String = json.encodeToString(rules)

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeIfBase64OrScheme(input: String): String {
        if (input.startsWith("{") || input.startsWith("[")) return input
        val payload = input.removePrefix("kazumi://").trim()
        return runCatching {
            val bytes = Base64.Default.decode(payload)
            bytes.decodeToString().trim()
        }.getOrDefault(input)
    }

    private fun parseObject(obj: JsonObject): KazumiRule? {
        val name = obj.str("name")
        val baseURL = obj.str("baseURL")
        if (name.isBlank() || baseURL.isBlank()) return null

        val searchMode = obj.str("searchMode").lowercase().ifBlank { "xpath" }
        val chapterMode = obj.str("chapterMode").lowercase().ifBlank { "xpath" }

        val searchApi = (obj["searchApiConfig"] as? JsonObject)?.let(::parseApiSearchConfig)
        val chapterApi = (obj["chapterApiConfig"] as? JsonObject)?.let(::parseApiChapterConfig)

        val searchURL = obj.str("searchURL")
        val searchList = obj.str("searchList")
        val searchName = obj.str("searchName")
        val searchResult = obj.str("searchResult")
        val chapterResult = obj.str("chapterResult")

        val searchValid = if (searchMode == "api") {
            searchApi != null && searchApi.request.url.isNotBlank()
        } else {
            searchURL.isNotBlank() && searchList.isNotBlank() && searchResult.isNotBlank()
        }
        val chapterValid = if (chapterMode == "api") {
            chapterApi != null && chapterApi.request.url.isNotBlank()
        } else {
            chapterResult.isNotBlank()
        }
        if (!searchValid || !chapterValid) return null

        return KazumiRule(
            api = obj.str("api").ifBlank { "1" },
            type = obj.str("type").ifBlank { "anime" },
            name = name,
            version = obj.str("version").ifBlank { "1.0" },
            useWebview = obj.bool("useWebview", default = true),
            usePost = obj.bool("usePost", default = false),
            useLegacyParser = obj.bool("useLegacyParser", default = false),
            userAgent = obj.str("userAgent"),
            referer = obj.str("referer"),
            baseURL = baseURL.trimEnd('/'),
            searchURL = searchURL,
            searchList = searchList,
            searchName = searchName,
            searchResult = searchResult,
            chapterRoads = obj.str("chapterRoads"),
            chapterResult = chapterResult,
            searchMode = searchMode,
            chapterMode = chapterMode,
            searchApiConfig = searchApi,
            chapterApiConfig = chapterApi,
            antiCrawlerConfig = obj["antiCrawlerConfig"],
        )
    }

    private fun parseApiRequestConfig(obj: JsonObject): ApiRequestConfig {
        val bodyEl = obj["body"]
        val bodyStr = when (bodyEl) {
            null -> ""
            is JsonPrimitive -> bodyEl.content
            else -> bodyEl.toString()
        }
        return ApiRequestConfig(
            method = obj.str("method").uppercase().ifBlank { "GET" },
            url = obj.str("url"),
            headers = (obj["headers"] as? JsonObject)?.toStringMap().orEmpty(),
            query = (obj["query"] as? JsonObject)?.toStringMap().orEmpty(),
            bodyType = obj.str("bodyType").lowercase().ifBlank { "none" },
            body = bodyStr,
        )
    }

    private fun parseApiSearchConfig(obj: JsonObject): ApiSearchConfig {
        val reqObj = obj["request"] as? JsonObject ?: JsonObject(emptyMap())
        return ApiSearchConfig(
            request = parseApiRequestConfig(reqObj),
            listPath = obj.str("listPath").ifBlank { "$.data[*]" },
            namePath = obj.str("namePath").ifBlank { "$.name" },
            sourcePath = obj.str("sourcePath").ifBlank { "$.url" },
            sourceTemplate = obj.str("sourceTemplate"),
        )
    }

    private fun parseApiChapterConfig(obj: JsonObject): ApiChapterConfig {
        val reqObj = obj["request"] as? JsonObject ?: JsonObject(emptyMap())
        val epPage = (obj["episodePage"] as? JsonObject)?.let { ep ->
            ApiEpisodePageConfig(
                url = ep.str("url"),
                query = (ep["query"] as? JsonObject)?.toStringMap().orEmpty(),
            )
        }
        return ApiChapterConfig(
            request = parseApiRequestConfig(reqObj),
            format = obj.str("format").lowercase().ifBlank { "nested" },
            roadsPath = obj.strOrNull("roadsPath") ?: "$.data.roads[*]",
            roadNamePath = obj.strOrNull("roadNamePath") ?: "$.name",
            episodesPath = obj.strOrNull("episodesPath")?.ifBlank { "$.episodes[*]" } ?: "$.episodes[*]",
            episodeNamePath = obj.strOrNull("episodeNamePath")?.ifBlank { "$.name" } ?: "$.name",
            episodeUrlPath = obj.strOrNull("episodeUrlPath") ?: "$.url",
            roadNamesPath = obj.str("roadNamesPath"),
            roadEpisodesPath = obj.str("roadEpisodesPath"),
            roadSeparator = obj.str("roadSeparator").ifBlank { "$$$" },
            episodeSeparator = obj.str("episodeSeparator").ifBlank { "#" },
            fieldSeparator = obj.str("fieldSeparator").ifBlank { "$" },
            variables = (obj["variables"] as? JsonObject)?.toStringMap().orEmpty(),
            episodePage = epPage,
        )
    }

    private fun JsonObject.toStringMap(): Map<String, String> =
        entries.associate { (k, v) ->
            k to (if (v is JsonPrimitive) v.content else v.toString())
        }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.trim()

    private fun JsonObject.bool(key: String, default: Boolean): Boolean {
        val el: JsonElement = this[key] ?: return default
        val raw = runCatching { el.jsonPrimitive.content.trim().lowercase() }.getOrNull() ?: return default
        return when (raw) {
            "true", "1" -> true
            "false", "0" -> false
            else -> default
        }
    }
}
