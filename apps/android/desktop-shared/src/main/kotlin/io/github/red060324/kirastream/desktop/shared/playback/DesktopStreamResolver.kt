package io.github.red060324.kirastream.desktop.shared.playback

import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.provider.AudioResolutionCandidate
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.CrossPlatformTrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

internal class DamagedDownload(val itemId: String) : Exception("离线文件已丢失或损坏，请重新下载")

internal data class DesktopSelection(
    val track: AudioTrack,
    val quality: AudioQuality,
    val url: String,
    val candidate: AudioResolutionCandidate? = null,
    val manual: Boolean = false,
) {
    val offline get() = url.startsWith("file:")
    val mediaId get() = url.substringAfterLast('/').substringBefore('.')
}

internal class DesktopStreamResolver(
    private val provider: AudioSourceProvider,
    private val pipeline: AudioResolutionPipeline?,
    private val catalog: MusicCatalogService?,
    private val proxy: DesktopLocalMediaProxy,
    private val store: OfflineDownloadStore,
    private val offlineRoot: Path,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun local(track: AudioTrack): DesktopSelection? {
        val item = store.findByItemKey(MusicDomainId, track.key.sourceCode, track.key.serialized)
            ?.takeIf { it.state == DownloadState.COMPLETED } ?: return null
        try {
            val payload = json.decodeFromString<MusicOfflinePayload>(item.localRef)
            require(payload.track.key == track.key && payload.localFilePath.isNotBlank())
            val file = UpstreamAddressValidator.validateLocalFile(
                offlineRoot.resolve(payload.localFilePath).normalize(), listOf(offlineRoot),
            )
            val length = Files.size(file)
            val expected = item.totalBytes.takeIf { it > 0 } ?: item.downloadedBytes
            require(length > 0 && (expected <= 0 || length == expected))
            return DesktopSelection(track, payload.quality, file.toUri().toASCIIString())
        } catch (_: Exception) {
            throw DamagedDownload(item.id)
        }
    }

    suspend fun alternatives(track: AudioTrack): List<AudioTrack> {
        if (pipeline == null || catalog == null || track.key.providerId != SourceProviderId.LX_SCRIPT) return emptyList()
        val platforms = (pipeline.effectiveSupportedPlatforms() - track.key.sourceCode).mapNotNull(MusicPlatform::fromCode)
        if (platforms.isEmpty()) return emptyList()
        val found = withTimeoutOrNull(6_000) {
            catalog.searchAcrossPlatforms(CrossPlatformTrackMatcher.buildSearchQuery(track), platforms, 10)
        } ?: return emptyList()
        return CrossPlatformTrackMatcher.rankCandidates(track, found.flatMap { it.tracks })
    }

    /** Pinned resolution never silently substitutes a different song, version or quality. */
    suspend fun pinned(selection: DesktopSelection, quality: AudioQuality, exact: Boolean): DesktopSelection {
        val track = selection.track
        val old = selection.candidate
        if (old == null || pipeline == null) return remote(track, provider.resolveStream(track, quality))
        val target = pipeline.selectPinnedCandidate(track, quality, old.scriptId, old.scriptVersion)
        if (exact) require(target.quality == quality)
        val stream = pipeline.resolveCandidate(track, target, exactQuality = exact)
        if (exact) require(stream.quality == quality)
        return remote(track, stream, target, selection.manual)
    }

    suspend fun resolve(
        origin: AudioTrack,
        quality: AudioQuality,
        rejected: Set<Pair<String, String>>,
        manualId: String? = null,
    ): DesktopSelection {
        if (pipeline == null) return remote(origin, provider.resolveStream(origin, quality, manualId))
        val automatic = manualId == null && origin.key.providerId == SourceProviderId.LX_SCRIPT &&
            pipeline.isAutoFallbackEnabled()
        var last: Exception? = null
        suspend fun attempt(track: AudioTrack): DesktopSelection? {
            val excluded = rejected.filter { it.first == track.key.serialized }.map { it.second }.toSet()
            val candidates = try {
                pipeline.planCandidates(track, quality, manualId, excluded)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                last = error
                return null
            }
            for (candidate in candidates) {
                currentCoroutineContext().ensureActive()
                try {
                    val stream = pipeline.resolveCandidate(track, candidate)
                    return remote(track, stream, candidate, manualId != null)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    if (!automatic) throw error
                    currentCoroutineContext().ensureActive()
                    pipeline.reportStreamFailure(track.key, candidate.scriptId, candidate.scriptVersion)
                    last = error
                }
            }
            return null
        }
        attempt(origin)?.let { return it }
        if (automatic) {
            for (track in alternatives(origin)) attempt(track)?.let { return it }
        }
        throw last ?: IllegalStateException("没有可用音源")
    }

    private fun remote(
        track: AudioTrack,
        stream: ResolvedAudioStream,
        candidate: AudioResolutionCandidate? = null,
        manual: Boolean = false,
    ): DesktopSelection {
        val ext = pipeline?.providerFor(track.key.providerId)?.preferredFileExtension(stream.quality)
            ?: stream.quality.preferredExtension
        val trackKey = track.key.stableCacheKey(stream.quality)
        // Different LX scripts can return different recordings at the same catalog quality.
        // Keep cache hits across URL refreshes, but isolate explicit switches and script updates.
        val cacheKey = if (candidate != null && track.key.providerId == SourceProviderId.LX_SCRIPT) {
            "$trackKey:lx:${candidate.scriptVersion}:${candidate.scriptId}"
        } else trackKey
        val url = proxy.registerRemoteStream(MusicDomainId, stream.url, stream.headers, cacheKey, ext)
        return DesktopSelection(track, stream.quality, url, candidate, manual)
    }
}
