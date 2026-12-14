package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class RuleCatalogItem(
    val name: String,
    val version: String,
    val useNativePlayer: Boolean,
    val author: String,
    val lastUpdate: Long,
)

enum class RuleInstallStatus {
    INSTALL,
    INSTALLED,
    UPDATE,
}

/**
 * Parses Kazumi-compatible `index.json` rule repository catalogs and resolves
 * per-rule `<name>.json` download URLs and install/update status.
 */
object KazumiRuleCatalogParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseIndex(rawJson: String): List<RuleCatalogItem> {
        val root = runCatching { json.parseToJsonElement(rawJson.trim()) }.getOrNull()
            as? JsonArray ?: return emptyList()

        return root.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val version = (obj["version"] as? JsonPrimitive)?.content?.trim().orEmpty().ifBlank { "1.0" }
            val nativePlayer = runCatching {
                obj["useNativePlayer"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) ?: true
            }.getOrDefault(true)
            val author = (obj["author"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val lastUpdate = runCatching {
                obj["lastUpdate"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)

            RuleCatalogItem(
                name = name,
                version = version,
                useNativePlayer = nativePlayer,
                author = author,
                lastUpdate = lastUpdate,
            )
        }
    }

    /**
     * Modeled after Kazumi's RulesRepositoryConfig: validates repository URLs and rejects
     * common mistakes such as pasting a `github.com` web page instead of a raw URL.
     * Returns null when valid, or a user-facing Chinese error message when invalid.
     */
    fun validateRepoUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return "规则仓库地址不能为空"
        val uri = runCatching { URI(value) }.getOrNull()
            ?: return "规则仓库地址格式无效，请检查是否包含非法字符"
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return "规则仓库地址必须是有效的 HTTP 或 HTTPS URL"
        }
        if (uri.host.isNullOrBlank()) {
            return "规则仓库地址缺少有效域名"
        }
        if (!uri.userInfo.isNullOrEmpty()) {
            return "规则仓库地址不能包含用户名或密码"
        }
        if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
            return "规则仓库地址不能包含查询参数或锚点片段"
        }
        if (uri.host.equals("github.com", ignoreCase = true)) {
            return "请使用 raw 文件地址（如 raw.githubusercontent.com 或镜像），不要使用 github.com 网页地址"
        }
        return null
    }

    fun resolveIndexUrl(repoUrl: String): String {
        val trimmed = repoUrl.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.endsWith(".json", ignoreCase = true)) {
            trimmed
        } else {
            "${trimmed.trimEnd('/')}/index.json"
        }
    }

    fun resolveRuleFileUrl(repoUrl: String, ruleName: String): String {
        val trimmed = repoUrl.trim()
        val baseDir = if (trimmed.endsWith(".json", ignoreCase = true)) {
            trimmed.substringBeforeLast('/')
        } else {
            trimmed.trimEnd('/')
        }
        val encodedName = URLEncoder.encode(ruleName.trim(), StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "$baseDir/$encodedName.json"
    }

    fun computeStatus(item: RuleCatalogItem, installed: List<KazumiRule>): RuleInstallStatus {
        val existing = installed.firstOrNull { it.name.equals(item.name, ignoreCase = true) }
            ?: return RuleInstallStatus.INSTALL
        return if (compareVersions(item.version, existing.version) > 0) {
            RuleInstallStatus.UPDATE
        } else {
            RuleInstallStatus.INSTALLED
        }
    }

    private fun compareVersions(remote: String, local: String): Int {
        val rParts = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val lParts = local.split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r.compareTo(l)
        }
        return 0
    }
}
