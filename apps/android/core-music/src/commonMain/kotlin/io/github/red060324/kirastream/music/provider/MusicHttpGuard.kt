package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

data class GuardedHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
    val finalUrl: String,
    val statusMessage: String = "",
) {
    val bodyText: String
        get() = bodyBytes.decodeToString()
}

/**
 * Shared cookie-free HTTP guard for `lx.request`, HTTPS script import, and source repository fetches.
 * Enforces:
 * - HTTP/HTTPS only (including every manual redirect hop; rejects `file://`, `content://`, etc.)
 * - HTTP method whitelist
 * - Per-request clamped total timeout across all redirect hops via outer `withTimeout` + conditional Ktor `HttpTimeout`
 * - Streaming `bodyAsChannel()` with strict 2 MB hard cap (exempts `Content-Length` precheck ONLY for `HEAD` audio probes)
 * - Zero cookie persistence (never stores or replays `Set-Cookie`)
 * - Safe `TextContent` handling for `Content-Type`
 * - Redaction of query tokens and sensitive header values in error messages
 */
object MusicHttpGuard {
    const val MAX_BODY_BYTES: Int = 2 * 1024 * 1024
    const val MAX_URL_LENGTH: Int = 2048
    const val MAX_REDIRECTS: Int = 5
    const val MIN_REQUEST_TIMEOUT_MS: Long = 100L
    const val DEFAULT_REQUEST_TIMEOUT_MS: Long = 15_000L
    const val DEFAULT_SOCKET_TIMEOUT_MS: Long = 10_000L

    private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH", "OPTIONS")
    private val HTTP_OR_HTTPS = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val HTTPS_ONLY = Regex("^https://", RegexOption.IGNORE_CASE)
    private val SENSITIVE_QUERY_PARAM = Regex(
        """((?:^|[\s?&])(?:token|key|sign|sig|auth|secret|cookie|session|sid|access_token|ticket)\s*[:=]\s*)[^&\s,;]+""",
        RegexOption.IGNORE_CASE,
    )
    private val SENSITIVE_HEADER_INLINE = Regex(
        """((?:cookie|authorization|x-api-key|set-cookie)\s*[:=]\s*)[^\r\n,;]+""",
        RegexOption.IGNORE_CASE,
    )

    fun createCookieFreeClient(): HttpClient = createPlatformHttpClient(
        followRedirects = false,
        connectTimeoutMs = DEFAULT_SOCKET_TIMEOUT_MS,
        socketTimeoutMs = DEFAULT_SOCKET_TIMEOUT_MS,
    ) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = DEFAULT_REQUEST_TIMEOUT_MS
            connectTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
            socketTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
        }
    }

    fun validateResolvedStreamUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || !HTTP_OR_HTTPS.containsMatchIn(trimmed)) {
            throw MusicDomainException(
                MusicError.SecurityViolation("音源返回了不合规的播放地址"),
            )
        }
        return trimmed
    }

    fun validateHttpUrl(rawUrl: String, requireHttps: Boolean = false): String {
        val trimmed = rawUrl.trim()
        val regex = if (requireHttps) HTTPS_ONLY else HTTP_OR_HTTPS
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || !regex.containsMatchIn(trimmed)) {
            throw MusicDomainException(
                MusicError.SecurityViolation(
                    if (requireHttps) "仅允许通过 HTTPS 链接导入脚本" else "仅允许访问 HTTP/HTTPS 地址",
                ),
            )
        }
        return trimmed
    }

    fun redactSecrets(message: String?): String {
        if (message.isNullOrBlank()) return ""
        val step1 = SENSITIVE_QUERY_PARAM.replace(message, "$1***")
        return SENSITIVE_HEADER_INLINE.replace(step1, "$1***")
    }

    suspend fun execute(
        client: HttpClient,
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        requireHttps: Boolean = false,
        maxBytes: Int = MAX_BODY_BYTES,
        timeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
    ): GuardedHttpResponse {
        val normalizedMethod = method.trim().ifBlank { "GET" }.uppercase()
        if (normalizedMethod !in ALLOWED_METHODS) {
            throw MusicDomainException(MusicError.SecurityViolation("不允许的 HTTP 请求方法"))
        }
        val clampedTimeoutMs = timeoutMs.coerceIn(MIN_REQUEST_TIMEOUT_MS, DEFAULT_REQUEST_TIMEOUT_MS)
        val hasHttpTimeoutPlugin = client.pluginOrNull(HttpTimeout) != null

        var currentUrl = validateHttpUrl(url, requireHttps = requireHttps)
        var currentMethod = HttpMethod.parse(normalizedMethod)
        var currentBody = body

        val rawContentType = headers.entries
            .firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        return try {
            withTimeout(clampedTimeoutMs) {
                for (hop in 0..MAX_REDIRECTS) {
                    val result = try {
                        client.prepareRequest(currentUrl) {
                            this.method = currentMethod
                            if (hasHttpTimeoutPlugin) {
                                timeout {
                                    requestTimeoutMillis = clampedTimeoutMs
                                    socketTimeoutMillis = minOf(clampedTimeoutMs, DEFAULT_SOCKET_TIMEOUT_MS)
                                }
                            }
                            for ((k, v) in headers) {
                                if (k.equals(HttpHeaders.Host, ignoreCase = true) ||
                                    k.equals(HttpHeaders.ContentLength, ignoreCase = true) ||
                                    k.equals(HttpHeaders.ContentType, ignoreCase = true)
                                ) {
                                    continue
                                }
                                header(k, v)
                            }
                            if (currentBody != null && currentMethod != HttpMethod.Get && currentMethod != HttpMethod.Head) {
                                val resolvedCt = rawContentType?.let { ct ->
                                    runCatching { ContentType.parse(ct) }.getOrNull()
                                } ?: ContentType.Text.Plain
                                setBody(TextContent(currentBody!!, resolvedCt))
                            }
                        }.execute { response ->
                            val status = response.status.value
                            val statusDesc = response.status.description
                            val respHeaders = linkedMapOf<String, String>()
                            response.headers.forEach { name, values ->
                                if (!name.equals(HttpHeaders.SetCookie, ignoreCase = true)) {
                                    respHeaders[name.lowercase()] = values.joinToString(", ")
                                }
                            }

                            if (status in REDIRECT_STATUSES) {
                                val location = response.headers[HttpHeaders.Location]?.trim().orEmpty()
                                if (location.isEmpty()) {
                                    throw MusicDomainException(MusicError.NetworkFailure(status, "重定向缺少目标地址"))
                                }
                                val nextUrl = resolveRedirectUrl(currentUrl, location)
                                validateHttpUrl(nextUrl, requireHttps = requireHttps)
                                return@execute HopOutcome.Redirect(nextUrl, status)
                            }

                            if (currentMethod != HttpMethod.Head) {
                                val declaredLen = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                                if (declaredLen != null && declaredLen > maxBytes.toLong()) {
                                    throw MusicDomainException(
                                        MusicError.SecurityViolation("响应体积超过 2MB 安全上限"),
                                    )
                                }
                            }

                            val channel = response.bodyAsChannel()
                            val chunks = mutableListOf<ByteArray>()
                            var total = 0
                            val buf = ByteArray(8192)
                            while (true) {
                                val read = channel.readAvailable(buf, 0, buf.size)
                                if (read < 0) break
                                if (read == 0) continue
                                total += read
                                if (total > maxBytes) {
                                    throw MusicDomainException(
                                        MusicError.SecurityViolation("响应体积超过 2MB 安全上限"),
                                    )
                                }
                                chunks += buf.copyOf(read)
                            }
                            val merged = ByteArray(total)
                            var offset = 0
                            for (chunk in chunks) {
                                chunk.copyInto(merged, destinationOffset = offset)
                                offset += chunk.size
                            }
                            HopOutcome.Done(
                                GuardedHttpResponse(
                                    statusCode = status,
                                    headers = respHeaders,
                                    bodyBytes = merged,
                                    finalUrl = currentUrl,
                                    statusMessage = statusDesc,
                                ),
                            )
                        }
                    } catch (e: TimeoutCancellationException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: MusicDomainException) {
                        throw e
                    } catch (e: Throwable) {
                        val safe = redactSecrets(e.message)
                        throw MusicDomainException(
                            MusicError.NetworkFailure(
                                userMessage = if (safe.isNotBlank()) "网络请求失败: $safe" else "网络请求失败",
                            ),
                            cause = e,
                        )
                    }

                    when (result) {
                        is HopOutcome.Done -> return@withTimeout result.response
                        is HopOutcome.Redirect -> {
                            if (hop == MAX_REDIRECTS) {
                                throw MusicDomainException(MusicError.SecurityViolation("重定向次数过多"))
                            }
                            currentUrl = result.nextUrl
                            if (result.statusCode == 303 ||
                                ((result.statusCode == 301 || result.statusCode == 302) && currentMethod == HttpMethod.Post)
                            ) {
                                currentMethod = HttpMethod.Get
                                currentBody = null
                            }
                        }
                    }
                }
                throw MusicDomainException(MusicError.SecurityViolation("重定向次数过多"))
            }
        } catch (e: TimeoutCancellationException) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "网络请求超时"), e)
        }
    }

    private fun resolveRedirectUrl(baseUrl: String, location: String): String {
        if (location.contains("://")) {
            return location
        }
        return try {
            val base = Url(baseUrl)
            URLBuilder(base).takeFrom(location).buildString()
        } catch (_: Throwable) {
            location
        }
    }

    private sealed interface HopOutcome {
        data class Done(val response: GuardedHttpResponse) : HopOutcome
        data class Redirect(val nextUrl: String, val statusCode: Int) : HopOutcome
    }

    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
}

/**
 * Pure Kotlin SHA-256 (FIPS 180-4) safe across Android, Desktop JVM, and iOS commonMain.
 */
object Sha256 {
    private val K = intArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
        0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
        0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
        0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
        0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
        0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
        0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
        0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
    )

    private const val HEX = "0123456789abcdef"

    fun hex(input: String): String = hex(input.encodeToByteArray())

    fun hex(data: ByteArray): String {
        val digest = digest(data)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }
    }

    fun digest(data: ByteArray): ByteArray {
        val bitLen = data.size.toLong() * 8L
        val paddedLen = ((data.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedLen)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
        }

        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19

        val w = IntArray(64)
        var offset = 0
        while (offset < paddedLen) {
            for (i in 0 until 16) {
                val idx = offset + i * 4
                w[i] = ((padded[idx].toInt() and 0xFF) shl 24) or
                    ((padded[idx + 1].toInt() and 0xFF) shl 16) or
                    ((padded[idx + 2].toInt() and 0xFF) shl 8) or
                    (padded[idx + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }

            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7

            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj

                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }

            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            offset += 64
        }

        val out = ByteArray(32)
        val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in 0 until 8) {
            val v = hs[i]
            out[i * 4] = ((v ushr 24) and 0xFF).toByte()
            out[i * 4 + 1] = ((v ushr 16) and 0xFF).toByte()
            out[i * 4 + 2] = ((v ushr 8) and 0xFF).toByte()
            out[i * 4 + 3] = (v and 0xFF).toByte()
        }
        return out
    }
}
