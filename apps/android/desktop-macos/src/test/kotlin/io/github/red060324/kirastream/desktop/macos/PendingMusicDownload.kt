package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Keep a real app-owned offline job suspended on the body, with a partial file on disk. */
internal class PendingMusicDownload : AutoCloseable {
    private val body = ByteChannel(autoFlush = true)
    private val track = AudioTrack(
        AudioTrackKey(SourceProviderId.BILIBILI, "bili", "BV1Test"),
        "Shutdown", "Fixture", extra = mapOf("cid" to "1"),
    )
    val client = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val json = when {
            path.endsWith("/spi") -> """{"code":0,"data":{"b_3":"fixture","b_4":"fixture4"}}"""
            path.endsWith("/nav") -> """{"code":0,"data":{"wbi_img":{"img_url":"https://fixture.test/${"7".repeat(32)}.png","sub_url":"https://fixture.test/${"a".repeat(32)}.png"}}}"""
            path.endsWith("/playurl") -> """{"code":0,"data":{"dash":{"audio":[{"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"https://cdn.bilivideo.com/part.m4s"}]}}}"""
            path == "/part.m4s" -> {
                body.writeFully(ByteArray(1024) { 0x42 })
                return@MockEngine respond(body, headers = headersOf(HttpHeaders.ContentType, "audio/mp4"))
            }
            else -> error("Unexpected request for $path")
        }
        respond(json, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }) { install(HttpTimeout) }

    fun begin(app: DesktopAppContainer) = runBlocking {
        check(app.musicOfflineManager.enqueueTrack(track, AudioQuality.Q320K))
        withTimeout(5_000) {
            val files = app.musicOfflineFilePort
            while (files.listPartFileNames().none { files.partLength(it) == 1024L }) delay(10)
        }
    }

    fun isPending(app: DesktopAppContainer) = runBlocking {
        !body.isClosedForRead &&
            app.musicOfflineManager.findItemForTrack(track.key)?.state == DownloadState.DOWNLOADING
    }

    override fun close() {
        body.close()
        client.close()
    }
}
