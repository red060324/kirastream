package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.core.RemoteHttpException
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

internal val KtorApiJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

internal fun createSharedApiHttpClient(
    connectTimeoutMs: Long = 10_000L,
    socketTimeoutMs: Long = 15_000L,
): HttpClient = createPlatformHttpClient(
    connectTimeoutMs = connectTimeoutMs,
    socketTimeoutMs = socketTimeoutMs,
) {
    install(ContentNegotiation) {
        json(KtorApiJson)
    }
}

internal suspend inline fun <reified T> HttpResponse.decodeBodyOrThrow(): T {
    val code = status.value
    if (code !in 200..299) {
        throw RemoteHttpException(statusCode = code, message = "HTTP $code")
    }
    return KtorApiJson.decodeFromString(bodyAsText())
}
