package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal object CatalogJsonSupport {
    const val DESKTOP_UA: String =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun getJsonObject(
        client: HttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): JsonObject {
        val text = getText(client, url, headers)
        return parseObjectOrThrow(text)
    }

    suspend fun postJsonObject(
        client: HttpClient,
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        contentTypeValue: ContentType = ContentType.Application.Json,
    ): JsonObject {
        val text = try {
            val hasCustomUa = headers.entries.any {
                it.key.equals(HttpHeaders.UserAgent, ignoreCase = true) && it.value.isNotBlank()
            }
            val resp = client.post(url) {
                if (!hasCustomUa) {
                    header(HttpHeaders.UserAgent, DESKTOP_UA)
                }
                contentType(contentTypeValue)
                for ((k, v) in headers) {
                    if (k.equals(HttpHeaders.UserAgent, ignoreCase = true) && v.isBlank()) continue
                    header(k, v)
                }
                setBody(body)
            }
            if (resp.status.value !in 200..299) {
                throw MusicDomainException(MusicError.NetworkFailure(resp.status.value, "HTTP ${resp.status.value}"))
            }
            resp.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "网络请求失败"), e)
        }
        return parseObjectOrThrow(text)
    }

    suspend fun getText(
        client: HttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String = try {
        val hasCustomUa = headers.entries.any {
            it.key.equals(HttpHeaders.UserAgent, ignoreCase = true) && it.value.isNotBlank()
        }
        val resp = client.get(url) {
            if (!hasCustomUa) {
                header(HttpHeaders.UserAgent, DESKTOP_UA)
            }
            for ((k, v) in headers) {
                if (k.equals(HttpHeaders.UserAgent, ignoreCase = true) && v.isBlank()) continue
                header(k, v)
            }
        }
        if (resp.status.value !in 200..299) {
            throw MusicDomainException(MusicError.NetworkFailure(resp.status.value, "HTTP ${resp.status.value}"))
        }
        resp.bodyAsText()
    } catch (e: CancellationException) {
        throw e
    } catch (e: MusicDomainException) {
        throw e
    } catch (e: Throwable) {
        throw MusicDomainException(MusicError.NetworkFailure(userMessage = "网络请求失败"), e)
    }

    fun parseObjectOrThrow(raw: String): JsonObject {
        val trimmed = raw.trim()
        val unwrapped = if (trimmed.startsWith("callback(") && trimmed.endsWith(")")) {
            trimmed.removePrefix("callback(").removeSuffix(")")
        } else {
            trimmed
        }
        if (!unwrapped.startsWith("{")) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "上游返回了非 JSON 响应"))
        }
        return try {
            json.parseToJsonElement(unwrapped) as? JsonObject
                ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "上游响应格式异常"))
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "上游 JSON 解析失败"), e)
        }
    }

    fun JsonObject?.discoverArray(key: String): JsonArray =
        this?.get(key) as? JsonArray ?: invalidDiscover()

    fun invalidDiscover(): Nothing =
        throw MusicDomainException(MusicError.NetworkFailure(userMessage = "推荐歌单数据异常"))

    fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    fun JsonObject.arr(key: String): JsonArray = (this[key] as? JsonArray) ?: JsonArray(emptyList())
    fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun JsonObject.longVal(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
    fun JsonElement.asObj(): JsonObject? = this as? JsonObject

    fun normalizeHttpsUrl(url: String): String {
        val trimmed = url.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") -> "https://${trimmed.removePrefix("http://")}"
            else -> trimmed
        }
    }

    fun formatPlayCount(count: Long): String = when {
        count <= 0L -> ""
        count >= 100_000_000L -> "${(count / 10_000_000L) / 10.0}亿"
        count >= 10_000L -> "${count / 10_000L}万"
        else -> count.toString()
    }
}
