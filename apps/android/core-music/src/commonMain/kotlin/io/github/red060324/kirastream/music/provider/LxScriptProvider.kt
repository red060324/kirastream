package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException

/**
 * Phase 1 LX Music `.js` script provider.
 * Strictly resolves against the track's own platform using the active (or explicitly overridden) script;
 * NEVER performs silent cross-source substitution.
 */
class LxScriptProvider(
    private val scriptStore: LxScriptStore,
    private val sandboxProvider: () -> JsSandboxPort,
    private val preferences: MusicPreferences,
    private val importHttpClientProvider: () -> HttpClient = MusicHttpGuard::createCookieFreeClient,
) : AudioSourceProvider {

    override val providerId: SourceProviderId = SourceProviderId.LX_SCRIPT
    override val displayName: String = "洛雪音源"

    override suspend fun supportedPlatforms(): Set<String> =
        scriptStore.getActiveScript()?.supportedPlatformCodes.orEmpty()

    override suspend fun supportedQualities(sourceCode: String): List<AudioQuality> =
        scriptStore.getActiveScript()?.qualitiesFor(sourceCode).orEmpty()

    override suspend fun resolveStream(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        overrideScriptId: String?,
    ): ResolvedAudioStream {
        val script = if (!overrideScriptId.isNullOrBlank()) {
            scriptStore.getScriptById(overrideScriptId)
                ?: throw MusicDomainException(MusicError.NoActiveScript("指定的音源脚本不存在"))
        } else {
            scriptStore.getActiveScript()
                ?: throw MusicDomainException(MusicError.NoActiveScript("尚未配置音源脚本"))
        }

        if (!script.supportsPlatform(track.key.sourceCode)) {
            throw MusicDomainException(
                MusicError.UnsupportedPlatform(
                    sourceCode = track.key.sourceCode,
                    userMessage = "当前音源不支持该平台",
                ),
            )
        }

        val supportedQualities = script.qualitiesFor(track.key.sourceCode)
        val qualityToUse = when {
            supportedQualities.isEmpty() -> preferredQuality
            preferredQuality in supportedQualities -> preferredQuality
            else -> AudioQuality.fallbackOrderFrom(preferredQuality).firstOrNull { it in supportedQualities }
                ?: throw MusicDomainException(MusicError.UnsupportedQuality(preferredQuality))
        }

        return sandboxProvider().resolveMusicUrl(
            script = script,
            track = track,
            quality = qualityToUse,
        )
    }

    suspend fun resolveStreamExactQuality(
        track: AudioTrack,
        exactQuality: AudioQuality,
        overrideScriptId: String? = null,
    ): ResolvedAudioStream {
        val script = if (!overrideScriptId.isNullOrBlank()) {
            scriptStore.getScriptById(overrideScriptId)
                ?: throw MusicDomainException(MusicError.NoActiveScript("指定的音源脚本不存在"))
        } else {
            scriptStore.getActiveScript()
                ?: throw MusicDomainException(MusicError.NoActiveScript("尚未配置音源脚本"))
        }
        if (!script.supportsPlatform(track.key.sourceCode)) {
            throw MusicDomainException(MusicError.UnsupportedPlatform(track.key.sourceCode))
        }
        val supported = script.qualitiesFor(track.key.sourceCode)
        if (supported.isNotEmpty() && exactQuality !in supported) {
            throw MusicDomainException(MusicError.UnsupportedQuality(exactQuality))
        }
        return sandboxProvider().resolveMusicUrl(
            script = script,
            track = track,
            quality = exactQuality,
        )
    }

    suspend fun importFromText(rawScript: String, activate: Boolean = true): LxScriptRecord {
        val validation = sandboxProvider().validateScript(rawScript)
        val record = LxScriptRecord(
            id = "lx_${randomUuid()}",
            metadata = validation.metadata,
            rawScript = rawScript,
            supportedSources = validation.supportedSources,
            isActive = activate,
            updatedAtEpochMs = currentTimeMillis(),
        )
        scriptStore.saveScript(record, activate = activate)
        if (activate) {
            preferences.setActiveScriptId(record.id)
        }
        return record
    }

    suspend fun importFromHttpsUrl(url: String, activate: Boolean = true): LxScriptRecord {
        val validatedUrl = MusicHttpGuard.validateHttpUrl(url, requireHttps = true)
        val client = importHttpClientProvider()
        val rawScript = try {
            val resp = MusicHttpGuard.execute(
                client = client,
                url = validatedUrl,
                method = "GET",
                requireHttps = true,
            )
            if (resp.statusCode !in 200..299) {
                throw MusicDomainException(MusicError.NetworkFailure(resp.statusCode, "下载脚本失败 (HTTP ${resp.statusCode})"))
            }
            resp.bodyText
        } catch (e: CancellationException) {
            throw e
        } finally {
            client.close()
        }
        return importFromText(rawScript, activate = activate)
    }

    suspend fun activateScript(scriptId: String) {
        val prev = scriptStore.getActiveScript()
        scriptStore.setActiveScript(scriptId)
        preferences.setActiveScriptId(scriptId)
        if (prev != null && prev.id != scriptId) {
            runCatching { sandboxProvider().evictScript(prev.id) }
        }
    }

    suspend fun deleteScript(scriptId: String) {
        val active = scriptStore.getActiveScript()
        scriptStore.deleteScript(scriptId)
        if (active?.id == scriptId) {
            preferences.setActiveScriptId(null)
            runCatching { sandboxProvider().evictScript(scriptId) }
        }
    }
}
