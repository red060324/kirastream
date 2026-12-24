package io.github.red060324.kirastream.data.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.security.MessageDigest

internal data class ScriptRef(val id: String, val version: String) {
    companion object {
        fun of(script: LxScriptRecord): ScriptRef {
            val bytes = MessageDigest.getInstance("SHA-256").digest(script.rawScript.encodeToByteArray())
            return ScriptRef(script.id, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        }
    }
}

internal data class MusicSelection(val ref: ScriptRef, val quality: AudioQuality, val identity: String, val preferred: AudioQuality)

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

internal class MusicSourceSession(
    private val provider: LxScriptProvider,
    private val cache: (() -> MusicStreamCache)?,
) {
    val links = StreamLinks()
    @Volatile private var epoch = 0L

    @Synchronized fun changeContext() {
        epoch++
        links.clear()
    }

    suspend fun select(
        track: AudioTrack, preferred: AudioQuality, id: String?, version: String?,
        onSelected: (ScriptRef) -> Unit = {},
    ): MusicSelection {
        val (script, ref) = withContext(Dispatchers.IO) {
            val script = provider.selectedScript(id) ?: throw MusicDomainException(MusicError.NoActiveScript())
            val ref = ScriptRef.of(script)
            if (version != null && ref.version != version) {
                throw MusicDomainException(MusicError.NoActiveScript("原音源已更新，请重新选择音源"))
            }
            script to ref
        }
        onSelected(ref)
        val quality = provider.chooseQuality(script, track, preferred)
        val identity = listOf(track.key.stableCacheKey(quality), ref.id, ref.version, preferred.code, epoch.toString())
                .joinToString("") { "${it.length}:$it" }
        return MusicSelection(ref, quality, identity, preferred)
    }

    suspend fun resolve(
        track: AudioTrack, selection: MusicSelection, retry: Boolean = false,
        background: Boolean = false, exact: Boolean = false, fillingHole: Boolean = false,
    ): ResolvedAudioStream? = withContext(Dispatchers.IO) {
        val (ref, quality, key) = selection
        if (retry) {
            links.remove(key)
            cache?.invoke()?.invalidate(key)
        } else if (!fillingHole && (cache?.invoke()?.lookup(key) != null ||
                !background && cache?.invoke()?.hasPrefix(key) == true)) {
            return@withContext ResolvedAudioStream("", quality)
        }
        if (cache?.invoke()?.allowsLinkReuse(key) == false) links.remove(key)
        val stream = links.get(key) ?: when {
            background -> provider.preResolveStream(track, quality, ref.id) ?: return@withContext null
            exact -> provider.resolveStreamExactQuality(track, quality, ref.id)
            else -> provider.resolveStream(track, quality, ref.id)
        }
        currentCoroutineContext().ensureActive()
        if (provider.selectedScript(ref.id)?.let(ScriptRef::of) != ref) {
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
        val selection = select(track, preferred, null, null)
        val stream = resolve(track, selection, background = true) ?: return
        withContext(Dispatchers.IO) { cache?.invoke()?.preload(selection.identity, stream.url, stream.headers, stream.expiresAtEpochMs) }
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
