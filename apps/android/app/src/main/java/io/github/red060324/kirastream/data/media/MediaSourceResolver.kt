package io.github.red060324.kirastream.data.media

import java.nio.charset.StandardCharsets
import java.util.Base64

data class ResolvedMediaSource(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Validates user-provided WebDAV / local SAF URIs and prepares HTTP Basic Auth headers
 * for direct Media3 DefaultHttpDataSource playback (zero cloud server relaying).
 */
object MediaSourceResolver {
    fun resolve(
        rawUri: String,
        username: String = "",
        password: String = "",
    ): ResolvedMediaSource? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return null

        val lower = trimmed.lowercase()
        val isHttp = lower.startsWith("https://") || lower.startsWith("http://")
        val isLocal = lower.startsWith("content://") || lower.startsWith("file://")
        if (!isHttp && !isLocal) return null

        val headers = if (isHttp && username.isNotBlank()) {
            val token = Base64.getEncoder()
                .encodeToString("$username:$password".toByteArray(StandardCharsets.UTF_8))
            mapOf("Authorization" to "Basic $token")
        } else {
            emptyMap()
        }

        return ResolvedMediaSource(uri = trimmed, headers = headers)
    }
}
