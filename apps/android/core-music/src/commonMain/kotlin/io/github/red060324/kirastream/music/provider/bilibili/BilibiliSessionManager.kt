package io.github.red060324.kirastream.music.provider.bilibili

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class BilibiliAnonymousSession(
    val buvid3: String,
    val buvid4: String,
    val mixinKey: String,
    val expiresAtEpochMs: Long,
) {
    val cookieHeader: String
        get() = buildString {
            if (buvid3.isNotBlank()) {
                append("buvid3=").append(buvid3)
            }
            if (buvid4.isNotBlank()) {
                if (isNotEmpty()) append("; ")
                append("buvid4=").append(buvid4)
            }
        }
}

@Serializable
internal data class BiliSpiResponse(
    val code: Int = -1,
    val data: BiliSpiData? = null,
)

@Serializable
internal data class BiliSpiData(
    @SerialName("b_3")
    val b3: String = "",
    @SerialName("b_4")
    val b4: String = "",
)

@Serializable
internal data class BiliNavResponse(
    val code: Int = -1,
    val data: BiliNavData? = null,
)

@Serializable
internal data class BiliNavData(
    @SerialName("wbi_img")
    val wbiImg: BiliWbiImg? = null,
)

@Serializable
internal data class BiliWbiImg(
    @SerialName("img_url")
    val imgUrl: String = "",
    @SerialName("sub_url")
    val subUrl: String = "",
)

/**
 * Strictly in-memory anonymous Bilibili session (`buvid3`/`buvid4` + WBI `mixinKey`).
 * - Lazy-loaded only on explicit user search/play (never on page entry).
 * - Never persisted to `KeyValueStore` or disk.
 * - Protected by [Mutex] with compare-and-refresh (`staleMixinKey`) to prevent stampedes on `-403`.
 * - Executes zero-redirect, `<= 2MB` HTTPS GET requests pinned to `api.bilibili.com`.
 */
class BilibiliSessionManager(
    private val httpClient: HttpClient,
    private val now: () -> Long = ::currentTimeMillis,
    private val sessionTtlMs: Long = DEFAULT_SESSION_TTL_MS,
    private val timeoutMs: Long = MusicHttpGuard.DEFAULT_REQUEST_TIMEOUT_MS,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var cached: BilibiliAnonymousSession? = null

    internal suspend fun getSession(staleMixinKey: String? = null): BilibiliAnonymousSession = mutex.withLock {
        val currentNow = now()
        val existing = cached
        if (existing != null &&
            currentNow < existing.expiresAtEpochMs &&
            (staleMixinKey == null || existing.mixinKey != staleMixinKey)
        ) {
            return@withLock existing
        }

        val spiText = executeApiGet(SPI_URL)
        val spiResp = runCatching { json.decodeFromString<BiliSpiResponse>(spiText) }.getOrNull()
        val buvid3 = spiResp?.data?.b3?.trim().orEmpty()
        val buvid4 = spiResp?.data?.b4?.trim().orEmpty()
        if (buvid3.isEmpty()) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 匿名会话初始化失败"))
        }

        val cookie = buildString {
            append("buvid3=").append(buvid3)
            if (buvid4.isNotEmpty()) {
                append("; buvid4=").append(buvid4)
            }
        }
        val navText = executeApiGet(NAV_URL, cookieHeader = cookie)
        val navResp = runCatching { json.decodeFromString<BiliNavResponse>(navText) }.getOrNull()
        val wbiImg = navResp?.data?.wbiImg
        val imgKey = wbiImg?.imgUrl?.let(BilibiliWbiSigner::extractKeyFromUrl).orEmpty()
        val subKey = wbiImg?.subUrl?.let(BilibiliWbiSigner::extractKeyFromUrl).orEmpty()
        val mixinKey = BilibiliWbiSigner.deriveMixinKey(imgKey, subKey)
        if (mixinKey.length < 32) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 签名参数初始化失败"))
        }

        val fresh = BilibiliAnonymousSession(
            buvid3 = buvid3,
            buvid4 = buvid4,
            mixinKey = mixinKey,
            expiresAtEpochMs = now() + sessionTtlMs,
        )
        cached = fresh
        fresh
    }

    internal suspend fun executeApiGet(
        url: String,
        cookieHeader: String? = null,
    ): String {
        val validated = validateBilibiliApiUrl(url)
        val clampedTimeout = timeoutMs.coerceIn(
            MusicHttpGuard.MIN_REQUEST_TIMEOUT_MS,
            MusicHttpGuard.DEFAULT_REQUEST_TIMEOUT_MS,
        )
        val hasHttpTimeout = httpClient.pluginOrNull(HttpTimeout) != null
        return try {
            withTimeout(clampedTimeout) {
                httpClient.prepareRequest(validated) {
                    method = HttpMethod.Get
                    if (hasHttpTimeout) {
                        timeout {
                            requestTimeoutMillis = clampedTimeout
                            socketTimeoutMillis = minOf(clampedTimeout, MusicHttpGuard.DEFAULT_SOCKET_TIMEOUT_MS)
                        }
                    }
                    header(HttpHeaders.Referrer, BILIBILI_REFERER)
                    header(HttpHeaders.UserAgent, BILIBILI_USER_AGENT)
                    if (!cookieHeader.isNullOrBlank()) {
                        header(HttpHeaders.Cookie, cookieHeader)
                    }
                }.execute { response ->
                    val status = response.status.value
                    if (status in 300..399) {
                        throw MusicDomainException(
                            MusicError.SecurityViolation("已拦截 Bilibili API 重定向请求"),
                        )
                    }
                    if (status !in 200..299) {
                        throw MusicDomainException(
                            MusicError.NetworkFailure(status, "Bilibili 接口请求失败 (HTTP $status)"),
                        )
                    }
                    val declaredLen = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (declaredLen != null && declaredLen > MusicHttpGuard.MAX_BODY_BYTES.toLong()) {
                        throw MusicDomainException(MusicError.SecurityViolation("响应体积超过 2MB 安全上限"))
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
                        if (total > MusicHttpGuard.MAX_BODY_BYTES) {
                            throw MusicDomainException(MusicError.SecurityViolation("响应体积超过 2MB 安全上限"))
                        }
                        chunks += buf.copyOf(read)
                    }
                    val merged = ByteArray(total)
                    var offset = 0
                    for (chunk in chunks) {
                        chunk.copyInto(merged, destinationOffset = offset)
                        offset += chunk.size
                    }
                    merged.decodeToString()
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 请求超时"), e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(
                MusicError.NetworkFailure(userMessage = "Bilibili 网络请求失败"),
                cause = e,
            )
        }
    }

    private fun validateBilibiliApiUrl(rawUrl: String): String {
        val validated = MusicHttpGuard.validateHttpUrl(rawUrl, requireHttps = true)
        val parsed = runCatching { Url(validated) }.getOrNull()
            ?: throw MusicDomainException(MusicError.SecurityViolation("不合法的 Bilibili 接口地址"))
        val authority = validated.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        if ('@' in authority || parsed.user != null || parsed.password != null) {
            throw MusicDomainException(MusicError.SecurityViolation("禁止在接口地址中携带凭据"))
        }
        if (!parsed.host.equals(API_HOST, ignoreCase = true)) {
            throw MusicDomainException(MusicError.SecurityViolation("仅允许访问 Bilibili 官方接口"))
        }
        return validated
    }

    companion object {
        const val API_HOST: String = "api.bilibili.com"
        const val SPI_URL: String = "https://api.bilibili.com/x/frontend/finger/spi"
        const val NAV_URL: String = "https://api.bilibili.com/x/web-interface/nav"
        const val BILIBILI_REFERER: String = "https://www.bilibili.com/"
        const val BILIBILI_USER_AGENT: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        const val DEFAULT_SESSION_TTL_MS: Long = 30L * 60L * 1_000L
    }
}
