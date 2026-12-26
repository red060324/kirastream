package io.github.red060324.kirastream.data.music

import io.github.red060324.kirastream.music.provider.AudioResponseGuard
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import java.io.IOException
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8

private val rangePattern = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
private val strongTag = Regex(""""[!#-~]+"""")
private val managed = setOf("range", "if-range", "host", "connection", "content-length", "transfer-encoding", "accept-encoding", "proxy-authorization")
private val safeCrossOriginHttpsHeaders = setOf("referer", "user-agent")
private val allowedRedirectCodes = setOf(301, 302, 303, 307, 308)

internal data class MusicStreamRequest(val uri: String, val headers: Map<String, String>) {
    override fun toString() = "MusicStreamRequest"

    fun execute(http: OkHttpClient, start: Long, end: Long, tag: String?, onCall: (Call) -> Unit): Response {
        val initialRaw = uri.trim()
        if (initialRaw.isEmpty() || initialRaw.length > MusicHttpGuard.MAX_URL_LENGTH) {
            throw IOException("无效音频地址")
        }
        var url = initialRaw.toHttpUrlOrNull() ?: throw IOException("无效音频地址")
        var crossOriginRedirect = false
        var allowHttpsSafeHeaders = true
        for (hop in 0..MusicHttpGuard.MAX_REDIRECTS) {
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw IOException("地址包含凭据")
            val request = try {
                Request.Builder().url(url).apply {
                    headers.forEach { (key, value) ->
                        val lower = key.lowercase()
                        if (lower in managed) return@forEach
                        val permitted = when {
                            !crossOriginRedirect -> true
                            allowHttpsSafeHeaders -> lower in safeCrossOriginHttpsHeaders
                            else -> false
                        }
                        if (permitted) header(key, value)
                    }
                    header("Accept-Encoding", "identity")
                    if (start > 0 || end < Long.MAX_VALUE) {
                        val last = if (end == Long.MAX_VALUE) "" else (end - 1).toString()
                        header("Range", "bytes=$start-$last")
                        if (tag != null) header("If-Range", tag)
                    }
                }.build()
            } catch (_: IllegalArgumentException) {
                throw IOException("无效音频请求")
            }
            val reply = http.newCall(request).also(onCall).execute()
            if (reply.code !in allowedRedirectCodes) {
                if (reply.code in listOf(200, 206)) {
                    if (AudioResponseGuard.isRejectedContentType(reply.header("Content-Type"))) {
                        reply.close()
                        throw MusicStreamNonAudioException("音源返回非音频内容")
                    }
                    return reply
                }
                reply.close()
                throw MusicStreamHttpException(reply.code)
            }
            val location = reply.use { it.header("Location")?.trim()?.takeIf(String::isNotEmpty) }
                ?: throw IOException("无效重定向")
            if (hop == MusicHttpGuard.MAX_REDIRECTS) throw IOException("重定向次数过多")
            val next = url.resolve(location) ?: throw IOException("无效重定向")
            if (next.toString().length > MusicHttpGuard.MAX_URL_LENGTH) throw IOException("无效重定向")
            if (next.username.isNotEmpty() || next.password.isNotEmpty()) throw IOException("地址包含凭据")
            if (url.isHttps && !next.isHttps) throw IOException("禁止降级重定向")
            val sameOrigin = url.scheme.equals(next.scheme, ignoreCase = true) &&
                url.host.equals(next.host, ignoreCase = true) &&
                url.port == next.port
            if (!sameOrigin) {
                crossOriginRedirect = true
                allowHttpsSafeHeaders = allowHttpsSafeHeaders && url.isHttps && next.isHttps
            } else if (crossOriginRedirect) {
                allowHttpsSafeHeaders = allowHttpsSafeHeaders && url.isHttps && next.isHttps
            }
            url = next
        }
        throw IOException("重定向次数过多")
    }
}

internal class MusicStreamVersion(
    private val finalUrl: String,
    val etag: String?,
    val total: Long,
    val end: Long,
    val until: Long,
) {
    fun fresh() = System.nanoTime() < until
    fun matches(other: MusicStreamVersion) =
        etag != null && etag == other.etag && finalUrl == other.finalUrl && total == other.total

    fun permitsIndependentSeek(other: MusicStreamVersion) =
        etag == null && other.etag == null && finalUrl == other.finalUrl && total == other.total
}

internal fun Response.inspectMusicRange(start: Long, limit: Long, original: MusicStreamRequest): MusicStreamVersion {
    fun reject(): Nothing = throw MusicStreamVersionException()
    if (!header("Content-Encoding", "identity").equals("identity", true)) reject()
    val length = body?.contentLength() ?: reject()
    val total: Long
    val end: Long
    if (code == 206) {
        val parts = rangePattern.matchEntire(headers("Content-Range").singleOrNull() ?: reject())?.groupValues ?: reject()
        val first = parts[1].toLongOrNull() ?: reject()
        val last = parts[2].toLongOrNull() ?: reject()
        total = parts[3].toLongOrNull() ?: reject()
        if (first != start || last < first || last >= total || last >= limit) reject()
        end = last + 1
        if (length >= 0 && length != end - first) reject()
    } else {
        if (start != 0L || length == 0L || header("Content-Range") != null) reject()
        total = if (length < 0) Long.MAX_VALUE else length
        end = total
    }
    val tag = headers("ETag").singleOrNull()?.takeIf(strongTag::matches)
    val public = cacheControl.isPublic && cacheControl.immutable && !cacheControl.noCache &&
        !cacheControl.noStore && !cacheControl.isPrivate && header("Set-Cookie") == null &&
        header("Vary") == null && request.url.query == null && original.uri.toHttpUrlOrNull()?.query == null &&
        original.headers.keys.all { it.equals("User-Agent", true) || it.equals("Accept", true) }
    val age = header("Age")?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: Long.MAX_VALUE } ?: 0
    val apparentAge = headers.getDate("Date")?.let { (System.currentTimeMillis() - it.time).coerceAtLeast(0) } ?: 0
    val lifetime = cacheControl.maxAgeSeconds.toLong().coerceAtLeast(0) * 1000
    val remaining = lifetime - maxOf(apparentAge, age.coerceAtMost(Int.MAX_VALUE.toLong()) * 1000) -
        (receivedResponseAtMillis - sentRequestAtMillis).coerceAtLeast(0)
    val until = if (public && tag != null && total < Long.MAX_VALUE && remaining > 0 &&
        (code == 200 || length >= 0)) System.nanoTime() + remaining * 1_000_000 else Long.MIN_VALUE
    return MusicStreamVersion(request.url.toString().encodeUtf8().sha256().hex(), tag, total, end, until)
}
