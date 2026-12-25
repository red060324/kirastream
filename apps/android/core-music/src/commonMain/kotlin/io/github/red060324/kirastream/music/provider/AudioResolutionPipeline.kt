package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.domain.TrackSourceBinding
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Computes a platform-agnostic Base64(SHA-256) version hash for an LX script body,
 * byte-for-byte identical to Android's legacy `ScriptRef.of` snapshot encoding.
 */
@OptIn(ExperimentalEncodingApi::class)
fun scriptVersionHash(rawScript: String): String =
    Base64.encode(Sha256.digest(rawScript.encodeToByteArray()))

data class AudioResolutionCandidate(
    val scriptId: String,
    val scriptName: String,
    val scriptVersion: String,
    val quality: AudioQuality,
    val isFallback: Boolean,
    val isPrimary: Boolean,
    val fromTrackBinding: Boolean,
)

data class AudioResolutionResult(
    val candidate: AudioResolutionCandidate,
    val stream: ResolvedAudioStream,
    val attemptedScriptIds: List<String>,
)

/**
 * Multi-platform KMP audio resolution pipeline in `:core-music` `commonMain`.
 * Centralizes same-platform multi-script priority ordering, short-term failure caching,
 * transparent fallback, single-track version-tagged binding persistence, and read-only
 * background pre-resolution while decoupling controllers from concrete `LxScriptProvider`.
 */
interface AudioResolutionPipeline {
    fun isAutoFallbackEnabled(): Boolean

    fun providerFor(providerId: SourceProviderId): AudioSourceProvider? = null

    fun sourceDisplayName(sourceCode: String): String =
        MusicPlatform.fromCode(sourceCode)?.displayName ?: sourceCode

    suspend fun planCandidates(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        manualOverrideScriptId: String? = null,
        excludeScriptIds: Set<String> = emptySet(),
    ): List<AudioResolutionCandidate>

    suspend fun selectPinnedCandidate(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        scriptId: String,
        pinnedVersion: String? = null,
    ): AudioResolutionCandidate

    suspend fun resolveCandidate(
        track: AudioTrack,
        candidate: AudioResolutionCandidate,
        exactQuality: Boolean = false,
    ): ResolvedAudioStream

    suspend fun verifyScriptUnchanged(scriptId: String, expectedVersion: String): Boolean

    suspend fun activePrimaryScriptRef(): Pair<String, String>?

    /** Strictly read-only peek of the first candidate for background preload cache checks. */
    suspend fun peekPrimaryCandidate(
        track: AudioTrack,
        preferredQuality: AudioQuality,
    ): AudioResolutionCandidate?

    /** Strictly read-only background pre-resolution: never cascades fallback, never writes cache/binding. */
    suspend fun preResolveForNext(
        track: AudioTrack,
        preferredQuality: AudioQuality,
    ): Pair<AudioResolutionCandidate, ResolvedAudioStream>?

    fun reportStreamFailure(
        trackKey: AudioTrackKey,
        scriptId: String,
        scriptVersion: String,
        nonAudio: Boolean = false,
    )

    fun recordTrackBinding(
        trackKey: AudioTrackKey,
        scriptId: String,
        scriptVersion: String,
    )

    fun clearFailureCache()

    suspend fun effectiveSupportedPlatforms(): Set<String>

    suspend fun canPlayTrack(track: AudioTrack): Boolean

    fun observeSourceChanges(): Flow<Unit>

    fun notifyConfigChanged()
}

class DefaultAudioResolutionPipeline(
    private val scriptStore: LxScriptStore,
    private val scriptProvider: LxScriptProvider,
    private val preferences: MusicPreferences,
    private val failureCacheTtlMs: Long = DEFAULT_FAILURE_CACHE_TTL_MS,
    private val now: () -> Long = ::currentTimeMillis,
    additionalProviders: List<AudioSourceProvider> = emptyList(),
) : AudioResolutionPipeline {

    private data class FailureKey(
        val trackKeySerialized: String,
        val scriptId: String,
        val scriptVersion: String,
    )

    private val providersById: Map<SourceProviderId, AudioSourceProvider>
    private val failureLock = PlatformLock()
    private val failureExpirations = mutableMapOf<FailureKey, Long>()
    private val configChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    init {
        val map = linkedMapOf<SourceProviderId, AudioSourceProvider>()
        for (provider in additionalProviders) {
            require(provider.providerId != SourceProviderId.LX_SCRIPT) {
                "additionalProviders must not contain LX_SCRIPT"
            }
            require(provider.providerId !in map) {
                "Duplicate AudioSourceProvider registered for ${provider.providerId.value}"
            }
            map[provider.providerId] = provider
        }
        providersById = map
    }

    override fun isAutoFallbackEnabled(): Boolean = preferences.isAutoFallbackEnabled()

    override fun providerFor(providerId: SourceProviderId): AudioSourceProvider? =
        if (providerId == SourceProviderId.LX_SCRIPT) scriptProvider else providersById[providerId]

    override fun sourceDisplayName(sourceCode: String): String {
        MusicPlatform.fromCode(sourceCode)?.let { return it.displayName }
        for (provider in providersById.values) {
            val resolved = provider.sourceDisplayName(sourceCode)
            if (resolved != sourceCode) return resolved
        }
        return sourceCode
    }

    override fun observeSourceChanges(): Flow<Unit> = merge(
        scriptStore.observeScripts().map { Unit },
        configChanges,
    )

    override fun notifyConfigChanged() {
        clearFailureCache()
        configChanges.tryEmit(Unit)
    }

    override fun clearFailureCache() {
        failureLock.withLock {
            failureExpirations.clear()
        }
    }

    override fun reportStreamFailure(
        trackKey: AudioTrackKey,
        scriptId: String,
        scriptVersion: String,
        nonAudio: Boolean,
    ) {
        if (trackKey.providerId != SourceProviderId.LX_SCRIPT || scriptId.startsWith(BUILTIN_SCRIPT_PREFIX)) return
        if (scriptId.isBlank() || scriptVersion.isBlank()) return
        val expiresAt = now() + failureCacheTtlMs
        failureLock.withLock {
            purgeExpiredLocked(now())
            failureExpirations[FailureKey(trackKey.serialized, scriptId, scriptVersion)] = expiresAt
        }
    }

    override fun recordTrackBinding(
        trackKey: AudioTrackKey,
        scriptId: String,
        scriptVersion: String,
    ) {
        if (trackKey.providerId != SourceProviderId.LX_SCRIPT || scriptId.startsWith(BUILTIN_SCRIPT_PREFIX)) return
        if (scriptId.isBlank() || scriptVersion.isBlank()) return
        preferences.putTrackSourceBinding(
            trackKeySerialized = trackKey.serialized,
            binding = TrackSourceBinding(
                scriptId = scriptId,
                scriptVersion = scriptVersion,
                updatedAtEpochMs = now(),
            ),
        )
    }

    override suspend fun verifyScriptUnchanged(scriptId: String, expectedVersion: String): Boolean {
        if (scriptId.startsWith(BUILTIN_SCRIPT_PREFIX)) {
            val rawId = scriptId.removePrefix(BUILTIN_SCRIPT_PREFIX)
            if (rawId.isBlank()) return false
            return SourceProviderId(rawId) in providersById && expectedVersion == BUILTIN_SCRIPT_VERSION
        }
        val script = scriptStore.getScriptById(scriptId) ?: return false
        return scriptVersionHash(script.rawScript) == expectedVersion
    }

    override suspend fun activePrimaryScriptRef(): Pair<String, String>? {
        val primary = resolvePrimaryScript(scriptStore.getScripts()) ?: return null
        return primary.id to scriptVersionHash(primary.rawScript)
    }

    override suspend fun selectPinnedCandidate(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        scriptId: String,
        pinnedVersion: String?,
    ): AudioResolutionCandidate {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) {
            val provider = requireBuiltinProvider(track)
            val expectedId = builtinScriptId(provider.providerId)
            if (scriptId != expectedId) {
                throw MusicDomainException(
                    MusicError.UnsupportedPlatform(track.key.sourceCode, "原音源不可用，请重新选择音源"),
                )
            }
            if (pinnedVersion != null && pinnedVersion != BUILTIN_SCRIPT_VERSION) {
                throw MusicDomainException(
                    MusicError.UnsupportedPlatform(track.key.sourceCode, "原音源已更新，请重新选择音源"),
                )
            }
            val quality = chooseBuiltinQuality(provider, track.key.sourceCode, preferredQuality)
            return AudioResolutionCandidate(
                scriptId = expectedId,
                scriptName = provider.displayName,
                scriptVersion = BUILTIN_SCRIPT_VERSION,
                quality = quality,
                isFallback = false,
                isPrimary = true,
                fromTrackBinding = false,
            )
        }
        val script = scriptStore.getScriptById(scriptId)
            ?: throw MusicDomainException(MusicError.NoActiveScript("原音源不可用，请重新选择音源"))
        val version = scriptVersionHash(script.rawScript)
        if (pinnedVersion != null && version != pinnedVersion) {
            throw MusicDomainException(MusicError.NoActiveScript("原音源已更新，请重新选择音源"))
        }
        val quality = scriptProvider.chooseQuality(script, track, preferredQuality)
        val primaryId = resolvePrimaryScript(scriptStore.getScripts())?.id
        return AudioResolutionCandidate(
            scriptId = script.id,
            scriptName = script.metadata.name.ifBlank { "未命名音源" },
            scriptVersion = version,
            quality = quality,
            isFallback = false,
            isPrimary = script.id == primaryId,
            fromTrackBinding = false,
        )
    }

    override suspend fun planCandidates(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        manualOverrideScriptId: String?,
        excludeScriptIds: Set<String>,
    ): List<AudioResolutionCandidate> {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) {
            val provider = requireBuiltinProvider(track)
            val scriptId = builtinScriptId(provider.providerId)
            if (!manualOverrideScriptId.isNullOrBlank() && manualOverrideScriptId != scriptId) {
                throw MusicDomainException(
                    MusicError.UnsupportedPlatform(track.key.sourceCode, "当前音源不可用"),
                )
            }
            if (scriptId in excludeScriptIds) return emptyList()
            val quality = chooseBuiltinQuality(provider, track.key.sourceCode, preferredQuality)
            return listOf(
                AudioResolutionCandidate(
                    scriptId = scriptId,
                    scriptName = provider.displayName,
                    scriptVersion = BUILTIN_SCRIPT_VERSION,
                    quality = quality,
                    isFallback = false,
                    isPrimary = true,
                    fromTrackBinding = false,
                ),
            )
        }

        if (!manualOverrideScriptId.isNullOrBlank()) {
            val script = scriptStore.getScriptById(manualOverrideScriptId)
                ?: throw MusicDomainException(MusicError.NoActiveScript("指定的音源脚本不存在"))
            val version = scriptVersionHash(script.rawScript)
            // Clear only the manually targeted script's failure entry; never disturb other scripts.
            failureLock.withLock {
                failureExpirations.remove(FailureKey(track.key.serialized, script.id, version))
            }
            if (script.id in excludeScriptIds) return emptyList()
            val quality = scriptProvider.chooseQuality(script, track, preferredQuality)
            val primaryId = resolvePrimaryScript(scriptStore.getScripts())?.id
            return listOf(
                AudioResolutionCandidate(
                    scriptId = script.id,
                    scriptName = script.metadata.name.ifBlank { "未命名音源" },
                    scriptVersion = version,
                    quality = quality,
                    isFallback = false,
                    isPrimary = script.id == primaryId,
                    fromTrackBinding = false,
                ),
            )
        }

        val scripts = scriptStore.getScripts()
        if (scripts.isEmpty()) {
            throw MusicDomainException(MusicError.NoActiveScript("尚未配置音源脚本"))
        }

        val primary = resolvePrimaryScript(scripts)
            ?: throw MusicDomainException(MusicError.NoActiveScript("尚未配置音源脚本"))
        val autoFallback = preferences.isAutoFallbackEnabled()
        val sourceCode = track.key.sourceCode

        val validBound = resolveValidTrackBinding(track.key, scripts)
        val orderedScripts = buildOrderedPlatformScripts(
            scripts = scripts,
            primary = primary,
            validBound = validBound,
            sourceCode = sourceCode,
            autoFallback = autoFallback,
        )

        if (orderedScripts.isEmpty()) {
            throw MusicDomainException(
                MusicError.UnsupportedPlatform(
                    sourceCode = sourceCode,
                    userMessage = "当前音源不支持该平台",
                ),
            )
        }

        val remainingScripts = orderedScripts.filterNot { it.id in excludeScriptIds }
        if (remainingScripts.isEmpty()) return emptyList()

        val candidates = mutableListOf<AudioResolutionCandidate>()
        var lastQualityError: MusicDomainException? = null
        for (script in remainingScripts) {
            val quality = try {
                scriptProvider.chooseQuality(script, track, preferredQuality)
            } catch (e: MusicDomainException) {
                lastQualityError = e
                continue
            }
            val version = scriptVersionHash(script.rawScript)
            val isPrimary = script.id == primary.id
            val fromBinding = validBound?.id == script.id
            candidates += AudioResolutionCandidate(
                scriptId = script.id,
                scriptName = script.metadata.name.ifBlank { "未命名音源" },
                scriptVersion = version,
                quality = quality,
                isFallback = !isPrimary && !fromBinding,
                isPrimary = isPrimary,
                fromTrackBinding = fromBinding,
            )
        }

        if (candidates.isEmpty()) {
            throw lastQualityError ?: MusicDomainException(MusicError.UnsupportedQuality(preferredQuality))
        }

        val currentNow = now()
        val nonFailed = failureLock.withLock {
            purgeExpiredLocked(currentNow)
            val healthy = candidates.filterNot { c ->
                val exp = failureExpirations[FailureKey(track.key.serialized, c.scriptId, c.scriptVersion)]
                exp != null && exp > currentNow
            }
            if (healthy.isNotEmpty()) {
                healthy
            } else {
                // All non-excluded candidates are currently cached as failed: clear this track's
                // entries for those candidates to guarantee a fresh fallback pass.
                for (c in candidates) {
                    failureExpirations.remove(FailureKey(track.key.serialized, c.scriptId, c.scriptVersion))
                }
                candidates
            }
        }
        return nonFailed
    }

    override suspend fun resolveCandidate(
        track: AudioTrack,
        candidate: AudioResolutionCandidate,
        exactQuality: Boolean,
    ): ResolvedAudioStream {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) {
            val provider = requireBuiltinProvider(track)
            return try {
                if (exactQuality) {
                    provider.resolveStreamExactQuality(track, candidate.quality)
                } else {
                    provider.resolveStream(track, candidate.quality)
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
        return try {
            if (exactQuality) {
                scriptProvider.resolveStreamExactQuality(track, candidate.quality, candidate.scriptId)
            } else {
                scriptProvider.resolveStream(track, candidate.quality, candidate.scriptId)
            }
        } catch (e: CancellationException) {
            // Never record cancellation in failure cache.
            throw e
        }
    }

    override suspend fun peekPrimaryCandidate(
        track: AudioTrack,
        preferredQuality: AudioQuality,
    ): AudioResolutionCandidate? {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) return null
        val scripts = scriptStore.getScripts()
        if (scripts.isEmpty()) return null
        val primary = resolvePrimaryScript(scripts) ?: return null
        val validBound = resolveValidTrackBinding(track.key, scripts, pruneStale = false)
        val chosen = when {
            validBound != null && validBound.supportsPlatform(track.key.sourceCode) -> validBound
            primary.supportsPlatform(track.key.sourceCode) -> primary
            else -> return null
        }
        val quality = runCatching { scriptProvider.chooseQuality(chosen, track, preferredQuality) }.getOrNull()
            ?: return null
        return AudioResolutionCandidate(
            scriptId = chosen.id,
            scriptName = chosen.metadata.name.ifBlank { "未命名音源" },
            scriptVersion = scriptVersionHash(chosen.rawScript),
            quality = quality,
            isFallback = false,
            isPrimary = chosen.id == primary.id,
            fromTrackBinding = validBound?.id == chosen.id,
        )
    }

    override suspend fun preResolveForNext(
        track: AudioTrack,
        preferredQuality: AudioQuality,
    ): Pair<AudioResolutionCandidate, ResolvedAudioStream>? {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) return null
        val candidate = peekPrimaryCandidate(track, preferredQuality) ?: return null
        val stream = scriptProvider.preResolveStream(track, candidate.quality, candidate.scriptId) ?: return null
        return candidate to stream
    }

    override suspend fun effectiveSupportedPlatforms(): Set<String> {
        val result = linkedSetOf<String>()
        val scripts = scriptStore.getScripts()
        if (scripts.isNotEmpty()) {
            if (preferences.isAutoFallbackEnabled()) {
                scripts.flatMapTo(result) { it.supportedPlatformCodes }
            } else {
                resolvePrimaryScript(scripts)?.supportedPlatformCodes?.let { result.addAll(it) }
            }
        }
        for (provider in providersById.values) {
            provider.supportedPlatforms().mapTo(result) { it.lowercase() }
        }
        return result
    }

    override suspend fun canPlayTrack(track: AudioTrack): Boolean {
        if (track.key.providerId != SourceProviderId.LX_SCRIPT) {
            val provider = providersById[track.key.providerId] ?: return false
            return provider.supportedPlatforms().any { it.equals(track.key.sourceCode, ignoreCase = true) }
        }
        val scripts = scriptStore.getScripts()
        if (scripts.isEmpty()) return false
        if (preferences.isAutoFallbackEnabled()) {
            return scripts.any { it.supportsPlatform(track.key.sourceCode) }
        }
        val primary = resolvePrimaryScript(scripts)
        if (primary != null && primary.supportsPlatform(track.key.sourceCode)) return true
        val validBound = resolveValidTrackBinding(track.key, scripts, pruneStale = false)
        return validBound != null && validBound.supportsPlatform(track.key.sourceCode)
    }

    private fun builtinScriptId(providerId: SourceProviderId): String =
        "$BUILTIN_SCRIPT_PREFIX${providerId.value}"

    private fun requireBuiltinProvider(track: AudioTrack): AudioSourceProvider =
        providersById[track.key.providerId]
            ?: throw MusicDomainException(
                MusicError.UnsupportedPlatform(
                    sourceCode = track.key.sourceCode,
                    userMessage = "当前音源不可用",
                ),
            )

    private suspend fun chooseBuiltinQuality(
        provider: AudioSourceProvider,
        sourceCode: String,
        preferredQuality: AudioQuality,
    ): AudioQuality {
        val supportedPlatforms = provider.supportedPlatforms()
        if (supportedPlatforms.none { it.equals(sourceCode, ignoreCase = true) }) {
            throw MusicDomainException(
                MusicError.UnsupportedPlatform(
                    sourceCode = sourceCode,
                    userMessage = "当前音源不支持该平台",
                ),
            )
        }
        val supportedQualities = provider.supportedQualities(sourceCode)
        return when {
            supportedQualities.isEmpty() -> preferredQuality
            preferredQuality in supportedQualities -> preferredQuality
            else -> AudioQuality.fallbackOrderFrom(preferredQuality).firstOrNull { it in supportedQualities }
                ?: throw MusicDomainException(MusicError.UnsupportedQuality(preferredQuality))
        }
    }

    private fun resolvePrimaryScript(scripts: List<LxScriptRecord>): LxScriptRecord? {
        if (scripts.isEmpty()) return null
        return scripts.firstOrNull { it.isActive }
            ?: preferences.getActiveScriptId()?.let { id -> scripts.firstOrNull { it.id == id } }
            ?: scripts.first()
    }

    private fun resolveValidTrackBinding(
        trackKey: AudioTrackKey,
        scripts: List<LxScriptRecord>,
        pruneStale: Boolean = true,
    ): LxScriptRecord? {
        val binding = preferences.getTrackSourceBinding(trackKey.serialized) ?: return null
        val script = scripts.firstOrNull { it.id == binding.scriptId }
        if (script == null ||
            !script.supportsPlatform(trackKey.sourceCode) ||
            scriptVersionHash(script.rawScript) != binding.scriptVersion
        ) {
            if (pruneStale) {
                preferences.removeTrackSourceBinding(trackKey.serialized)
            }
            return null
        }
        return script
    }

    private fun buildOrderedPlatformScripts(
        scripts: List<LxScriptRecord>,
        primary: LxScriptRecord,
        validBound: LxScriptRecord?,
        sourceCode: String,
        autoFallback: Boolean,
    ): List<LxScriptRecord> {
        val result = mutableListOf<LxScriptRecord>()
        val seen = hashSetOf<String>()

        fun addIfEligible(script: LxScriptRecord?) {
            if (script != null && script.supportsPlatform(sourceCode) && seen.add(script.id)) {
                result += script
            }
        }

        if (!autoFallback) {
            if (validBound != null) {
                addIfEligible(validBound)
            } else {
                addIfEligible(primary)
            }
            return result
        }

        addIfEligible(validBound)
        addIfEligible(primary)

        val byId = scripts.associateBy { it.id }
        for (orderedId in preferences.getScriptPriorityOrder()) {
            addIfEligible(byId[orderedId])
        }
        val remaining = scripts
            .filter { it.id !in seen && it.supportsPlatform(sourceCode) }
            .sortedWith(compareByDescending<LxScriptRecord> { it.updatedAtEpochMs }.thenBy { it.id })
        for (script in remaining) {
            addIfEligible(script)
        }
        return result
    }

    private fun purgeExpiredLocked(currentNow: Long) {
        val iterator = failureExpirations.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= currentNow) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_FAILURE_CACHE_TTL_MS: Long = 5L * 60L * 1_000L
        const val BUILTIN_SCRIPT_PREFIX: String = "provider:"
        const val BUILTIN_SCRIPT_VERSION: String = "builtin:v1"
    }
}
