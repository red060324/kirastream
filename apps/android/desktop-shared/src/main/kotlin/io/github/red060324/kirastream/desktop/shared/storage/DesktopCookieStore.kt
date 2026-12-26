package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.core.PlatformCookieStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable
private data class PersistedCookieJar(
    val cookiesByOrigin: Map<String, Map<String, String>> = emptyMap(),
    val verifiedUaByOrigin: Map<String, String> = emptyMap(),
)

/**
 * Same-origin scoped persistent [PlatformCookieStore] for desktop shells.
 *
 * Security invariants:
 * - Strictly isolates cookies by exact origin (`scheme://host[:port]`) so cookies captured
 *   from one community anime domain NEVER leak to cross-origin requests.
 * - Uses atomic temp-file + move writes under a single [ReentrantLock] with Windows file-lock fallback.
 */
class DesktopCookieStore(
    private val filePath: Path,
) : PlatformCookieStore {

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val cookiesByOrigin = linkedMapOf<String, LinkedHashMap<String, String>>()
    private val verifiedUaByOrigin = linkedMapOf<String, String>()

    init {
        lock.withLock {
            loadFromDiskLocked()
        }
    }

    override fun loadCookieHeader(url: String): String? = lock.withLock {
        val origin = originKey(url) ?: return null
        val bucket = cookiesByOrigin[origin] ?: return null
        if (bucket.isEmpty()) return null
        bucket.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    override fun saveSetCookies(url: String, setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        val origin = originKey(url) ?: return
        lock.withLock {
            val bucket = cookiesByOrigin.getOrPut(origin) { linkedMapOf() }
            var changed = false
            for (rawHeader in setCookieHeaders) {
                val pair = rawHeader.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val name = sanitizeToken(pair.substring(0, eq))
                val value = sanitizeValue(pair.substring(eq + 1))
                if (name.isEmpty()) continue
                if (bucket[name] != value) {
                    bucket[name] = value
                    changed = true
                }
            }
            if (changed) persistLocked()
        }
    }

    /**
     * Saves a `Cookie` header string (`k1=v1; k2=v2`) captured from a same-origin WebView sniffer
     * strictly under [url]'s origin key.
     */
    fun saveCookieHeader(url: String, rawCookieHeader: String?) {
        if (rawCookieHeader.isNullOrBlank()) return
        val parts = rawCookieHeader.split(';').map { it.trim() }.filter { it.contains('=') }
        if (parts.isEmpty()) return
        saveSetCookies(url, parts)
    }

    override fun getVerifiedUserAgent(url: String): String? = lock.withLock {
        val origin = originKey(url) ?: return null
        verifiedUaByOrigin[origin]
    }

    override fun recordVerifiedUserAgent(url: String, userAgent: String) {
        val origin = originKey(url) ?: return
        val cleanUa = sanitizeValue(userAgent)
        if (cleanUa.isEmpty()) return
        lock.withLock {
            if (verifiedUaByOrigin[origin] != cleanUa) {
                verifiedUaByOrigin[origin] = cleanUa
                persistLocked()
            }
        }
    }

    private fun originKey(rawUrl: String): String? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        val scheme = parsed.scheme.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = parsed.host.lowercase()
        val defaultPort = if (scheme == "https") 443 else 80
        return if (parsed.port == defaultPort) {
            "$scheme://$host"
        } else {
            "$scheme://$host:${parsed.port}"
        }
    }

    private fun sanitizeToken(raw: String): String =
        raw.replace("\r", "").replace("\n", "").trim()

    private fun sanitizeValue(raw: String): String =
        raw.replace("\r", "").replace("\n", "").trim()

    private fun loadFromDiskLocked() {
        val normalized = filePath.toAbsolutePath().normalize()
        if (!Files.isRegularFile(normalized)) return
        runCatching {
            val text = Files.readString(normalized, Charsets.UTF_8)
            val parsed = json.decodeFromString<PersistedCookieJar>(text)
            parsed.cookiesByOrigin.forEach { (origin, pairs) ->
                cookiesByOrigin[origin] = LinkedHashMap(pairs)
            }
            verifiedUaByOrigin.putAll(parsed.verifiedUaByOrigin)
        }
    }

    private fun persistLocked() {
        val normalized = filePath.toAbsolutePath().normalize()
        normalized.parent?.let { Files.createDirectories(it) }
        val payload = json.encodeToString(
            PersistedCookieJar(
                cookiesByOrigin = cookiesByOrigin.mapValues { it.value.toMap() },
                verifiedUaByOrigin = verifiedUaByOrigin.toMap(),
            ),
        )
        val tmp = normalized.resolveSibling("${normalized.fileName}.tmp")
        Files.writeString(tmp, payload, Charsets.UTF_8)
        try {
            Files.move(tmp, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Throwable) {
            try {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Throwable) {
                Files.deleteIfExists(normalized)
                Files.move(tmp, normalized)
            }
        }
    }
}
