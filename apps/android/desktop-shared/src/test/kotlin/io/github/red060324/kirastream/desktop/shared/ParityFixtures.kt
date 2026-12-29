package io.github.red060324.kirastream.desktop.shared

import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import java.net.InetAddress
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

internal fun tempPorts(root: Path) = DesktopPlatformPorts(
    appDirs = object : DesktopAppDirsPort {
        override val appDataRoot = root.resolve("app data")
        override val cacheRoot = root.resolve("cache")
    },
    nativeMediaHost = object : DesktopNativeMediaHost {
        override val libmpvPath = root.resolve("unused")
        override fun ensureCLocale() = Unit
    },
)

internal fun localOnly(vararg ports: Int) = object : UpstreamAddressValidator {
    override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
    override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) {
        require(address.isLoopbackAddress)
    }
    override fun validateUrl(url: HttpUrl, proxyPort: Int) {
        require(url.port in ports && url.port != proxyPort)
    }
}

internal fun song(id: String, source: String = "wy") =
    AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id), id, "Artist", durationMs = 240_000)

internal suspend fun until(test: () -> Boolean) {
    withTimeout(5_000) { while (!test()) delay(5) }
}

internal class ControlledAudio : DesktopAudioPlayerPort {
    override val state = MutableStateFlow(DesktopPlayerSnapshot())
    val loads = CopyOnWriteArrayList<Pair<String, Long>>()
    override fun load(url: String, autoPlay: Boolean) = load(url, autoPlay, 0L)
    override fun load(url: String, autoPlay: Boolean, startPositionMs: Long) {
        loads += url to startPositionMs
        state.value = DesktopPlayerSnapshot(
            if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED,
            startPositionMs, 240_000, loadGeneration = loads.size.toLong(),
        )
    }
    fun event(value: DesktopPlaybackState) { state.value = state.value.copy(state = value) }
    override fun play() = event(DesktopPlaybackState.PLAYING)
    override fun pause() = event(DesktopPlaybackState.PAUSED)
    override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
    override fun stop() { state.value = DesktopPlayerSnapshot() }
    override fun release() = stop()
}

internal class TestScripts(private val base: String) : JsSandboxPort {
    val attempts = CopyOnWriteArrayList<String>()
    var failing = emptySet<String>()
    override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
        require(rawScript.startsWith("valid"))
        return LxScriptValidationResult(LxScriptMetadata(rawScript), listOf(LxPlatformCapability("wy", AudioQuality.entries)))
    }
    override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
        attempts += "${track.key.sourceCode}:${script.id}:${quality.code}"
        check(script.id !in failing)
        return ResolvedAudioStream("$base/${script.id}.mp3?token=PRIVATE", quality, mapOf("Cookie" to "SECRET"))
    }
    override suspend fun evictScript(scriptId: String) = Unit
    override fun close() = Unit
}

internal suspend fun DesktopAppContainer.install(id: String, source: String = "wy", primary: Boolean = false) {
    database.lxScriptStore.saveScript(
        LxScriptRecord(
            id, LxScriptMetadata(id), "valid $id",
            listOf(LxPlatformCapability(source, listOf(AudioQuality.Q320K, AudioQuality.Q128K))), primary, 1L,
        ), primary,
    )
    if (primary) musicPreferences.setActiveScriptId(id)
}

internal fun noNetworkClient() = HttpClient(MockEngine { respond("{}", HttpStatusCode.NotFound) }) {
    install(HttpTimeout)
}

internal class ControlledVideo : io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort {
    override val state = MutableStateFlow(DesktopPlayerSnapshot())
    override val currentFrame = MutableStateFlow<io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame?>(null)
    override fun load(url: String, autoPlay: Boolean) { if (autoPlay) play() else pause() }
    override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
    override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
    override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
    override fun setPlaybackRate(rate: Float) { state.value = state.value.copy(playbackRate = rate) }
    override fun stop() { state.value = DesktopPlayerSnapshot() }
    override fun release() = stop()
}

internal class DesktopTestApp(
    root: Path,
    val music: HttpClient = noNetworkClient(),
    val scripts: JsSandboxPort = TestScripts("https://93.184.216.34"),
    ports: DesktopPlatformPorts = tempPorts(root),
    api: () -> HttpClient = ::noNetworkClient,
    imports: () -> HttpClient = ::noNetworkClient,
) : AutoCloseable {
    val audio = ControlledAudio()
    val video = ControlledVideo()
    val app = DesktopAppContainer(
        ports, apiHttpClientFactory = api, audioPlayerOverride = audio, videoPlayerOverride = video,
        musicHttpClientOverride = music, jsSandboxOverride = scripts, lxImportHttpClientFactory = imports,
    )
    override fun close() {
        app.shutdown()
        music.close()
    }
}
