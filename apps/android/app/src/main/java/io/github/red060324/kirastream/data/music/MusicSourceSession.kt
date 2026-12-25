package io.github.red060324.kirastream.data.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.provider.AudioResolutionCandidate
import io.github.red060324.kirastream.music.provider.AudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

internal data class ScriptRef(val id: String, val version: String)

internal data class MusicSelection(
    val ref: ScriptRef,
    val scriptName: String,
    val quality: AudioQuality,
    val identity: String,
    val preferred: AudioQuality,
    val isFallback: Boolean = false,
    val isPrimary: Boolean = true,
    val fromTrackBinding: Boolean = false,
)

internal class StreamLinks(private val now: () -> Long = System::currentTimeMillis) {
    private val links = LinkedHashMap<String, ResolvedAudioStream>(32, 0.75f, true)

    @Synchronized fun get(key: String): ResolvedAudioStream? {
        val link = links[key] ?: return null
        if ((link.expiresAtEpochMs ?: 0) > now()) return link
        links.remove(key)
        return null
    }

    @Synchronized fun put(key: String, value: ResolvedAudioStream) {
        links.remove(key)
        if ((value.expiresAtEpochMs ?: 0) <= now() || value.headers.keys.any {
                it.equals("Cookie", true) || it.equals("Authorization", true)
            } || value.headers.any { it.key.equals("Cache-Control", true) &&
                it.value.contains("no-store", true) }) return
        links[key] = value.copy(headers = value.headers.toMap())
        if (links.size > 32) links.remove(links.keys.first())
    }

    @Synchronized fun remove(key: String) { links.remove(key) }
    @Synchronized fun clear() = links.clear()
}

/**
 * Android-side playback session wrapping [AudioResolutionPipeline] with [StreamLinks]
 * and [MusicStreamCache] bypass/identity isolation. Strictly decoupled from concrete
 * `LxScriptProvider`.
 */
internal class MusicSourceSession(
    private val pipeline: AudioResolutionPipeline,
    private val cache: (() -> MusicStreamCache)?,
) {
    val links = StreamLinks()
    @Volatile private var epoch = 0L

    @Synchronized fun changeContext() {
        epoch++
        links.clear()
        pipeline.clearFailureCache()
    }

    fun invalidate(identity: String) {
        links.remove(identity)
        cache?.invoke()?.invalidate(identity)
    }

    fun toSelection(track: AudioTrack, candidate: AudioResolutionCandidate, preferred: AudioQuality): MusicSelection {
        val ref = ScriptRef(candidate.scriptId, candidate.scriptVersion)
        val identity = listOf(
            track.key.stableCacheKey(candidate.quality),
            ref.id,
            ref.version,
            preferred.code,
            epoch.toString(),
        ).joinToString("") { "${it.length}:$it" }
        return MusicSelection(
            ref = ref,
            scriptName = candidate.scriptName,
            quality = candidate.quality,
            identity = identity,
            preferred = preferred,
            isFallback = candidate.isFallback,
            isPrimary = candidate.isPrimary,
            fromTrackBinding = candidate.fromTrackBinding,
        )
    }

    suspend fun planSelections(
        track: AudioTrack,
        preferred: AudioQuality,
        manualOverrideScriptId: String?,
        excludeScriptIds: Set<String> = emptySet(),
    ): List<MusicSelection> = withContext(Dispatchers.IO) {
        pipeline.planCandidates(
            track = track,
            preferredQuality = preferred,
            manualOverrideScriptId = manualOverrideScriptId,
            excludeScriptIds = excludeScriptIds,
        ).map { toSelection(track, it, preferred) }
    }

    suspend fun selectPinned(
        track: AudioTrack,
        preferred: AudioQuality,
        scriptId: String,
        pinnedVersion: String?,
        onSelected: (ScriptRef) -> Unit = {},
    ): MusicSelection {
        val candidate = withContext(Dispatchers.IO) {
            pipeline.selectPinnedCandidate(track, preferred, scriptId, pinnedVersion)
        }
        val selection = toSelection(track, candidate, preferred)
        onSelected(selection.ref)
        return selection
    }

    suspend fun resolve(
        track: AudioTrack,
        selection: MusicSelection,
        retry: Boolean = false,
        exact: Boolean = false,
        fillingHole: Boolean = false,
    ): ResolvedAudioStream = withContext(Dispatchers.IO) {
        val (ref, scriptName, quality, key) = selection
        if (retry) {
            links.remove(key)
            cache?.invoke()?.invalidate(key)
        } else if (!fillingHole && (cache?.invoke()?.lookup(key) != null ||
                cache?.invoke()?.hasPrefix(key) == true)) {
            return@withContext ResolvedAudioStream("", quality)
        }
        if (cache?.invoke()?.allowsLinkReuse(key) == false) links.remove(key)
        val candidate = AudioResolutionCandidate(
            scriptId = ref.id,
            scriptName = scriptName,
            scriptVersion = ref.version,
            quality = quality,
            isFallback = selection.isFallback,
            isPrimary = selection.isPrimary,
            fromTrackBinding = selection.fromTrackBinding,
        )
        val stream = links.get(key) ?: pipeline.resolveCandidate(track, candidate, exactQuality = exact)
        currentCoroutineContext().ensureActive()
        if (!pipeline.verifyScriptUnchanged(ref.id, ref.version)) {
            throw MusicDomainException(MusicError.NoActiveScript("原音源不可用，请重新选择音源"))
        }
        MusicHttpGuard.validateResolvedStreamUrl(stream.url)
        if (stream.quality != quality || stream.expiresAtEpochMs?.let { it <= System.currentTimeMillis() } == true) {
            throw MusicDomainException(MusicError.Unexpected("音源解析失败"))
        }
        links.put(key, stream)
        stream
    }

    suspend fun prefetch(track: AudioTrack, preferred: AudioQuality) {
        val (candidate, preResolved) = withContext(Dispatchers.IO) {
            val first = pipeline.peekPrimaryCandidate(track, preferred) ?: return@withContext null
            val sel = toSelection(track, first, preferred)
            if (cache?.invoke()?.lookup(sel.identity) != null) return@withContext null
            if (cache?.invoke()?.allowsLinkReuse(sel.identity) == false) links.remove(sel.identity)
            val cachedLink = links.get(sel.identity)
            if (cachedLink != null) return@withContext first to cachedLink
            pipeline.preResolveForNext(track, preferred)
        } ?: return
        val selection = toSelection(track, candidate, preferred)
        if (!pipeline.verifyScriptUnchanged(selection.ref.id, selection.ref.version)) return
        MusicHttpGuard.validateResolvedStreamUrl(preResolved.url)
        if (preResolved.quality != selection.quality ||
            preResolved.expiresAtEpochMs?.let { it <= System.currentTimeMillis() } == true
        ) return
        links.put(selection.identity, preResolved)
        withContext(Dispatchers.IO) {
            cache?.invoke()?.preload(selection.identity, preResolved.url, preResolved.headers, preResolved.expiresAtEpochMs)
        }
    }
}

internal fun unmeteredNetworks(context: Context) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(network.takeIf {
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            })
        }

        override fun onLost(network: Network) { trySend(null) }
    }
    trySend(null)
    try {
        manager.registerDefaultNetworkCallback(callback)
    } catch (_: RuntimeException) {
        close()
        return@callbackFlow
    }
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
