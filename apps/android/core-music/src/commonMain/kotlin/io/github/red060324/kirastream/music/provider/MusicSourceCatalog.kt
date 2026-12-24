package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.port.LxUrlNormalizer
import io.ktor.http.Url
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Self-hosted KiraStream music source repository defaults.
 * Zero hardcoded third-party streaming site names or external piracy source repositories.
 */
object RecommendedMusicSources {
    const val DEFAULT_REPO_URL: String =
        "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json"
    const val DEFAULT_REPO_PREFIX: String =
        "https://raw.githubusercontent.com/red060324/kirastream-rules/"

    val MIRROR_PREFIXES: List<String> = listOf(
        "https://gh-proxy.org/",
        "https://ghfast.top/",
    )
}

enum class MusicSourceInstallStatus {
    ADD,
    UPDATE,
    INSTALLED,
}

/**
 * Vendor-neutral standard JSON music source repository parser and security validator.
 * Enforces HTTPS-only, path-traversal protection for relative paths, mirror prefix stripping,
 * case-insensitive 64-hex SHA-256 validation, numeric version comparison, and strict
 * normalized-`sourceUrl` matching against locally installed scripts.
 */
object MusicSourceCatalogParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val SHA256_HEX_REGEX = Regex("^[a-f0-9]{64}$")

    fun stripMirrorPrefix(url: String): String {
        var current = url.trim()
        for (prefix in RecommendedMusicSources.MIRROR_PREFIXES) {
            if (current.startsWith(prefix, ignoreCase = true)) {
                current = current.substring(prefix.length)
                break
            }
        }
        return current
    }

    fun isMirrorProxyUrl(url: String): Boolean {
        val trimmed = url.trim()
        return RecommendedMusicSources.MIRROR_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    fun isDefaultRepo(url: String): Boolean {
        val raw = stripMirrorPrefix(url)
        return raw.startsWith(RecommendedMusicSources.DEFAULT_REPO_PREFIX, ignoreCase = true)
    }

    fun validateAndNormalizeRepoUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址不能为空"))
        }
        if (trimmed.any { it <= ' ' || it == '\u007F' }) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址包含非法空白或控制字符"))
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址仅支持 HTTPS 链接"))
        }
        val stripped = stripMirrorPrefix(trimmed)
        val parsed = runCatching { Url(stripped) }.getOrNull()
            ?: throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址格式无效"))
        if (parsed.host.isBlank()) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址缺少有效域名"))
        }
        if (parsed.user != null || parsed.password != null || stripped.substringAfter("://").substringBefore('/').contains('@')) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址不能包含用户名或密码"))
        }

        val normalized = LxUrlNormalizer.normalizeScriptHttpsUrl(stripped)
        val normalizedParsed = runCatching { Url(normalized) }.getOrNull()
            ?: throw MusicDomainException(MusicError.SecurityViolation("音源仓库地址格式无效"))
        if (normalizedParsed.host.equals("github.com", ignoreCase = true)) {
            throw MusicDomainException(MusicError.SecurityViolation("请使用 raw 或 GitHub blob 文件链接，不要使用仓库主页地址"))
        }
        if (normalizedParsed.encodedQuery.isNotEmpty()) {
            throw MusicDomainException(MusicError.SecurityViolation("音源仓库索引地址不能包含查询参数"))
        }
        return if (normalized.endsWith(".json", ignoreCase = true)) {
            normalized
        } else {
            "${normalized.trimEnd('/')}/index.json"
        }
    }

    fun buildCandidateUrls(rawUrl: String, useMirror: Boolean): List<String> {
        val stripped = stripMirrorPrefix(rawUrl)
        if (stripped.isEmpty()) return emptyList()
        val isGitHubRaw = stripped.startsWith("https://raw.githubusercontent.com/", ignoreCase = true)
        if (!useMirror || !isGitHubRaw) {
            return listOf(stripped)
        }
        return (RecommendedMusicSources.MIRROR_PREFIXES.map { "$it$stripped" } + stripped).distinct()
    }

    fun parseIndex(rawJson: String, repoUrl: String): List<MusicSourceCatalogItem> {
        val normalizedRepoUrl = validateAndNormalizeRepoUrl(repoUrl)
        val repoBaseDir = extractRepoBaseDir(normalizedRepoUrl)

        val element = runCatching { json.parseToJsonElement(rawJson.trim()) }.getOrNull()
            ?: throw MusicDomainException(MusicError.ScriptInvalid("音源仓库索引 JSON 解析失败"))
        val array = element as? JsonArray
            ?: throw MusicDomainException(MusicError.ScriptInvalid("音源仓库索引必须是 JSON 数组"))

        val seenIds = hashSetOf<String>()
        val items = mutableListOf<MusicSourceCatalogItem>()
        for (entry in array) {
            val obj = entry as? JsonObject
                ?: throw MusicDomainException(MusicError.ScriptInvalid("音源仓库索引条目格式无效"))
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty() || !seenIds.add(id.lowercase())) {
                throw MusicDomainException(MusicError.SecurityViolation("音源仓库索引存在空或重复的 id"))
            }
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val version = (obj["version"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val rawItemUrl = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty() || version.isEmpty() || rawItemUrl.isEmpty()) {
                throw MusicDomainException(MusicError.ScriptInvalid("音源仓库条目缺少必填字段 (name/version/url)"))
            }

            val resolvedUrl = resolveItemUrl(rawItemUrl, repoBaseDir)
            val rawSha = (obj["sha256"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            val validatedSha = if (rawSha.isNullOrEmpty()) {
                null
            } else {
                if (!SHA256_HEX_REGEX.matches(rawSha)) {
                    throw MusicDomainException(MusicError.SecurityViolation("音源条目「$name」的 sha256 格式无效"))
                }
                rawSha
            }
            val author = (obj["author"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val description = (obj["description"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val platforms = (obj["platforms"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
                ?.filter { it in MusicPlatform.ALL_CODES }
                ?.distinct()
                .orEmpty()

            items += MusicSourceCatalogItem(
                id = id,
                name = name,
                version = version,
                url = resolvedUrl,
                author = author,
                description = description,
                sha256 = validatedSha,
                platforms = platforms,
            )
        }
        return items
    }

    private fun extractRepoBaseDir(normalizedRepoUrl: String): String {
        val parsed = Url(normalizedRepoUrl)
        val scheme = parsed.protocol.name.lowercase()
        val host = parsed.host.lowercase()
        val portPart = if (parsed.specifiedPort != 0 && parsed.specifiedPort != parsed.protocol.defaultPort) {
            ":${parsed.specifiedPort}"
        } else {
            ""
        }
        val path = parsed.encodedPath
        val lastSlash = path.lastIndexOf('/')
        val dirPath = if (lastSlash > 0) path.substring(0, lastSlash) else ""
        return "$scheme://$host$portPart$dirPath".trimEnd('/')
    }

    private fun resolveItemUrl(rawItemUrl: String, repoBaseDir: String): String {
        if (rawItemUrl.any { it <= ' ' || it == '\u007F' } || rawItemUrl.contains('\\')) {
            throw MusicDomainException(MusicError.SecurityViolation("音源脚本地址包含非法字符"))
        }
        if (rawItemUrl.startsWith("//")) {
            throw MusicDomainException(MusicError.SecurityViolation("不允许协议相对地址: $rawItemUrl"))
        }
        if (rawItemUrl.contains("://")) {
            if (!rawItemUrl.startsWith("https://", ignoreCase = true)) {
                throw MusicDomainException(MusicError.SecurityViolation("音源脚本地址仅允许 HTTPS 协议"))
            }
            val stripped = stripMirrorPrefix(rawItemUrl)
            return LxUrlNormalizer.normalizeScriptHttpsUrl(stripped)
        }
        // Strict relative path resolution within repoBaseDir
        if (rawItemUrl.startsWith("/")) {
            throw MusicDomainException(MusicError.SecurityViolation("相对脚本路径不允许以 / 开头"))
        }
        val segments = rawItemUrl.substringBefore('#').substringBefore('?').split('/')
        if (segments.any { seg ->
                seg.isEmpty() ||
                    seg == "." ||
                    seg == ".." ||
                    seg.contains("%2e", ignoreCase = true) ||
                    seg.contains("%2f", ignoreCase = true) ||
                    seg.contains("%5c", ignoreCase = true)
            }
        ) {
            throw MusicDomainException(MusicError.SecurityViolation("相对脚本路径包含非法目录穿越片段"))
        }
        val joined = "$repoBaseDir/$rawItemUrl"
        val normalized = LxUrlNormalizer.normalizeScriptHttpsUrl(joined)
        if (!normalized.startsWith("$repoBaseDir/", ignoreCase = true)) {
            throw MusicDomainException(MusicError.SecurityViolation("相对脚本路径超出仓库目录边界"))
        }
        return normalized
    }

    fun compareVersions(remote: String, local: String): Int {
        val rClean = remote.trim().removePrefix("v").removePrefix("V")
        val lClean = local.trim().removePrefix("v").removePrefix("V")
        if (rClean == lClean) return 0
        val rParts = rClean.split('.', '-', '_')
        val lParts = lClean.split('.', '-', '_')
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rp = rParts.getOrNull(i).orEmpty()
            val lp = lParts.getOrNull(i).orEmpty()
            val rNum = rp.toLongOrNull()
            val lNum = lp.toLongOrNull()
            val cmp = when {
                rNum != null && lNum != null -> rNum.compareTo(lNum)
                else -> rp.compareTo(lp)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    /**
     * Strictly matches catalog items to locally installed scripts by normalized `sourceUrl`
     * (NEVER by script `name`, preventing cross-source overwrite or mislabeling manual pastes).
     */
    fun computeStatus(
        item: MusicSourceCatalogItem,
        installedScripts: List<LxScriptRecord>,
        scriptMetaMap: Map<String, LxScriptOriginMeta>,
    ): MusicSourceInstallStatus {
        val matched = findMatchedInstalledScript(item, installedScripts, scriptMetaMap)
            ?: return MusicSourceInstallStatus.ADD
        return if (compareVersions(item.version, matched.metadata.version) > 0) {
            MusicSourceInstallStatus.UPDATE
        } else {
            MusicSourceInstallStatus.INSTALLED
        }
    }

    fun findMatchedInstalledScript(
        item: MusicSourceCatalogItem,
        installedScripts: List<LxScriptRecord>,
        scriptMetaMap: Map<String, LxScriptOriginMeta>,
    ): LxScriptRecord? {
        val targetUrl = runCatching { LxUrlNormalizer.normalizeScriptHttpsUrl(item.url) }
            .getOrDefault(item.url)
        val matchedId = scriptMetaMap.values
            .firstOrNull { it.sourceUrl != null && it.sourceUrl == targetUrl }
            ?.scriptId
            ?: return null
        return installedScripts.firstOrNull { it.id == matchedId }
    }
}
