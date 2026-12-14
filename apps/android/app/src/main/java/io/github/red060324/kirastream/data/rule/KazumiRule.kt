package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets
import java.util.Base64

@Serializable
data class KazumiRule(
    val api: String = "1",
    val type: String = "anime",
    val name: String,
    val version: String = "1.0",
    val useWebview: Boolean = true,
    val usePost: Boolean = false,
    val userAgent: String = "",
    val referer: String = "",
    val baseURL: String,
    val searchURL: String,
    val searchList: String,
    val searchName: String,
    val searchResult: String,
    val chapterRoads: String = "",
    val chapterResult: String,
)

/**
 * Parses Kazumi-compatible JSON rules from single JSON objects, JSON arrays,
 * or Base64 / kazumi:// encoded rule strings shared in the open-source community.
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

    private fun decodeIfBase64OrScheme(input: String): String {
        if (input.startsWith("{") || input.startsWith("[")) return input
        val payload = input.removePrefix("kazumi://").trim()
        return runCatching {
            val bytes = Base64.getDecoder().decode(payload)
            String(bytes, StandardCharsets.UTF_8).trim()
        }.getOrDefault(input)
    }

    private fun parseObject(obj: JsonObject): KazumiRule? {
        val name = obj.str("name")
        val baseURL = obj.str("baseURL")
        val searchURL = obj.str("searchURL")
        val searchList = obj.str("searchList")
        val searchName = obj.str("searchName")
        val searchResult = obj.str("searchResult")
        val chapterResult = obj.str("chapterResult")

        if (name.isBlank() || baseURL.isBlank() || searchURL.isBlank() ||
            searchList.isBlank() || searchResult.isBlank() || chapterResult.isBlank()
        ) {
            return null
        }

        return KazumiRule(
            api = obj.str("api").ifBlank { "1" },
            type = obj.str("type").ifBlank { "anime" },
            name = name,
            version = obj.str("version").ifBlank { "1.0" },
            useWebview = obj.bool("useWebview", default = true),
            usePost = obj.bool("usePost", default = false),
            userAgent = obj.str("userAgent"),
            referer = obj.str("referer"),
            baseURL = baseURL.trimEnd('/'),
            searchURL = searchURL,
            searchList = searchList,
            searchName = searchName,
            searchResult = searchResult,
            chapterRoads = obj.str("chapterRoads"),
            chapterResult = chapterResult,
        )
    }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.content?.trim().orEmpty()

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
