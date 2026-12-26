package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptImportKind
import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxUrlNormalizer
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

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
        val script = requireScript(overrideScriptId)
        return sandboxProvider().resolveMusicUrl(script, track, chooseQuality(script, track, preferredQuality))
    }

    suspend fun selectedScript(overrideScriptId: String?): LxScriptRecord? =
        if (overrideScriptId.isNullOrBlank()) scriptStore.getActiveScript()
        else scriptStore.getScriptById(overrideScriptId)

    private suspend fun requireScript(id: String?) = selectedScript(id)
        ?: throw MusicDomainException(
            MusicError.NoActiveScript(if (id.isNullOrBlank()) "尚未配置音源脚本" else "指定的音源脚本不存在"),
        )

    private val background = Mutex()

    suspend fun preResolveStream(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        overrideScriptId: String?,
    ): ResolvedAudioStream? {
        if (!background.tryLock()) return null
        try {
            val script = selectedScript(overrideScriptId) ?: return null
            val quality = chooseQuality(script, track, preferredQuality)
            val stream = sandboxProvider().preResolveMusicUrl(script, track, quality) ?: return null
            currentCoroutineContext().ensureActive()
            return stream.takeIf { selectedScript(overrideScriptId) == script }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            background.unlock()
        }
    }

    fun observeScripts() = scriptStore.observeScripts()

    fun chooseQuality(
        script: LxScriptRecord,
        track: AudioTrack,
        preferredQuality: AudioQuality,
    ): AudioQuality {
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

        return qualityToUse
    }

    override suspend fun resolveStreamExactQuality(
        track: AudioTrack,
        exactQuality: AudioQuality,
        overrideScriptId: String?,
    ): ResolvedAudioStream {
        val script = requireScript(overrideScriptId)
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

    suspend fun importFromText(
        rawScript: String,
        activate: Boolean = true,
        importKind: LxScriptImportKind = LxScriptImportKind.TEXT_PASTE,
    ): LxScriptRecord {
        val validation = sandboxProvider().validateScript(rawScript)
        val prevActive = scriptStore.getActiveScript()
        val now = currentTimeMillis()
        val record = LxScriptRecord(
            id = "lx_${randomUuid()}",
            metadata = validation.metadata,
            rawScript = rawScript,
            supportedSources = validation.supportedSources,
            isActive = activate,
            updatedAtEpochMs = now,
        )
        val meta = LxScriptOriginMeta(
            scriptId = record.id,
            importKind = importKind,
            sourceUrl = null,
            updatedAtEpochMs = now,
        )
        preferences.putScriptMeta(meta)
        try {
            scriptStore.saveScript(record, activate = activate)
        } catch (e: Throwable) {
            preferences.removeScriptMeta(record.id)
            throw e
        }
        if (activate) {
            preferences.setActiveScriptId(record.id)
            if (prevActive != null && prevActive.id != record.id) {
                runCatching { sandboxProvider().evictScript(prevActive.id) }
            }
        }
        return record
    }

    suspend fun importFromHttpsUrl(url: String, activate: Boolean = true): LxScriptRecord {
        val normalizedUrl = LxUrlNormalizer.normalizeScriptHttpsUrl(url)
        val rawScript = downloadHttpsScriptBytes(normalizedUrl).decodeToString()
        val validation = sandboxProvider().validateScript(rawScript)

        val existingId = preferences.findScriptIdBySourceUrl(normalizedUrl)
        val existing = existingId?.let { scriptStore.getScriptById(it) }
        val prevActive = scriptStore.getActiveScript()
        val now = currentTimeMillis()

        if (existing != null) {
            val targetActive = existing.isActive || activate
            val updated = LxScriptRecord(
                id = existing.id,
                metadata = validation.metadata,
                rawScript = rawScript,
                supportedSources = validation.supportedSources,
                isActive = targetActive,
                updatedAtEpochMs = now,
            )
            val prevMeta = preferences.getScriptMeta(existing.id)
            val newMeta = LxScriptOriginMeta(
                scriptId = existing.id,
                importKind = LxScriptImportKind.HTTPS_URL,
                sourceUrl = normalizedUrl,
                updatedAtEpochMs = now,
            )
            preferences.putScriptMeta(newMeta)
            try {
                scriptStore.saveScript(updated, activate = targetActive)
            } catch (e: Throwable) {
                if (prevMeta != null) preferences.putScriptMeta(prevMeta) else preferences.removeScriptMeta(existing.id)
                throw e
            }
            if (targetActive) {
                preferences.setActiveScriptId(existing.id)
            }
            runCatching { sandboxProvider().evictScript(existing.id) }
            runCatching { sandboxProvider().clearCircuit(existing.id) }
            if (targetActive && prevActive != null && prevActive.id != existing.id) {
                runCatching { sandboxProvider().evictScript(prevActive.id) }
            }
            return updated
        }

        val record = LxScriptRecord(
            id = "lx_${randomUuid()}",
            metadata = validation.metadata,
            rawScript = rawScript,
            supportedSources = validation.supportedSources,
            isActive = activate,
            updatedAtEpochMs = now,
        )
        val meta = LxScriptOriginMeta(
            scriptId = record.id,
            importKind = LxScriptImportKind.HTTPS_URL,
            sourceUrl = normalizedUrl,
            updatedAtEpochMs = now,
        )
        preferences.putScriptMeta(meta)
        try {
            scriptStore.saveScript(record, activate = activate)
        } catch (e: Throwable) {
            preferences.removeScriptMeta(record.id)
            throw e
        }
        if (activate) {
            preferences.setActiveScriptId(record.id)
            if (prevActive != null && prevActive.id != record.id) {
                runCatching { sandboxProvider().evictScript(prevActive.id) }
            }
        }
        return record
    }

    /**
     * Re-fetches and validates an HTTPS-sourced script in place, preserving its `scriptId` and
     * latest `isActive` state. Returns `null` silently if the script was deleted while updating.
     */
    suspend fun updateScriptInPlace(scriptId: String): LxScriptRecord? {
        val meta = preferences.getScriptMeta(scriptId)
        val sourceUrl = meta?.sourceUrl?.takeIf { it.isNotBlank() }
            ?: throw MusicDomainException(MusicError.ScriptInvalid("该音源未记录 HTTPS 来源，无法在线更新"))
        val normalizedUrl = LxUrlNormalizer.normalizeScriptHttpsUrl(sourceUrl)
        val rawScript = downloadHttpsScriptBytes(normalizedUrl).decodeToString()
        val validation = sandboxProvider().validateScript(rawScript)

        // Re-check existence and latest active state before saving to prevent resurrecting deleted scripts
        val latest = scriptStore.getScriptById(scriptId) ?: return null
        val now = currentTimeMillis()
        val updated = LxScriptRecord(
            id = latest.id,
            metadata = validation.metadata,
            rawScript = rawScript,
            supportedSources = validation.supportedSources,
            isActive = latest.isActive,
            updatedAtEpochMs = now,
        )
        val newMeta = LxScriptOriginMeta(
            scriptId = latest.id,
            importKind = LxScriptImportKind.HTTPS_URL,
            sourceUrl = normalizedUrl,
            updatedAtEpochMs = now,
        )
        preferences.putScriptMeta(newMeta)
        try {
            scriptStore.saveScript(updated, activate = latest.isActive)
        } catch (e: Throwable) {
            preferences.putScriptMeta(meta)
            throw e
        }
        runCatching { sandboxProvider().evictScript(latest.id) }
        runCatching { sandboxProvider().clearCircuit(latest.id) }
        return updated
    }

    suspend fun fetchSourceCatalog(
        repoUrl: String,
        useMirror: Boolean = false,
    ): List<MusicSourceCatalogItem> {
        val normalizedRepoUrl = MusicSourceCatalogParser.validateAndNormalizeRepoUrl(repoUrl)
        val candidates = MusicSourceCatalogParser.buildCandidateUrls(normalizedRepoUrl, useMirror)
        val resp = fetchWithFallback(candidates)
        return MusicSourceCatalogParser.parseIndex(resp.bodyText, normalizedRepoUrl)
    }

    suspend fun installFromCatalogItem(
        item: MusicSourceCatalogItem,
        repoUrl: String,
        useMirror: Boolean = false,
        activateForNew: Boolean = true,
    ): LxScriptRecord {
        val normalizedItemUrl = LxUrlNormalizer.normalizeScriptHttpsUrl(
            MusicSourceCatalogParser.stripMirrorPrefix(item.url),
        )
        val expectedSha = item.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val requireSha256 = useMirror ||
            expectedSha != null ||
            MusicSourceCatalogParser.isDefaultRepo(repoUrl) ||
            MusicSourceCatalogParser.isDefaultRepo(normalizedItemUrl)
        if (requireSha256 && expectedSha == null) {
            throw MusicDomainException(
                MusicError.SecurityViolation("通过镜像或默认仓库安装可执行脚本必须提供有效 sha256 校验值"),
            )
        }

        val candidates = MusicSourceCatalogParser.buildCandidateUrls(normalizedItemUrl, useMirror)
        val resp = fetchWithFallback(
            candidates = candidates,
            expectedSha256 = if (requireSha256) expectedSha else null,
            requireShaOnMirror = true,
        )
        val rawScript = resp.bodyText
        val validation = sandboxProvider().validateScript(rawScript)

        val existingId = preferences.findScriptIdBySourceUrl(normalizedItemUrl)
        val existing = existingId?.let { scriptStore.getScriptById(it) }
        val now = currentTimeMillis()

        if (existing != null) {
            // Repository UPDATE strictly preserves the existing script's latest isActive state
            val latest = scriptStore.getScriptById(existing.id) ?: existing
            val updated = LxScriptRecord(
                id = latest.id,
                metadata = validation.metadata,
                rawScript = rawScript,
                supportedSources = validation.supportedSources,
                isActive = latest.isActive,
                updatedAtEpochMs = now,
            )
            val prevMeta = preferences.getScriptMeta(latest.id)
            val newMeta = LxScriptOriginMeta(
                scriptId = latest.id,
                importKind = LxScriptImportKind.HTTPS_URL,
                sourceUrl = normalizedItemUrl,
                updatedAtEpochMs = now,
            )
            preferences.putScriptMeta(newMeta)
            try {
                scriptStore.saveScript(updated, activate = latest.isActive)
            } catch (e: Throwable) {
                if (prevMeta != null) preferences.putScriptMeta(prevMeta) else preferences.removeScriptMeta(latest.id)
                throw e
            }
            runCatching { sandboxProvider().evictScript(latest.id) }
            runCatching { sandboxProvider().clearCircuit(latest.id) }
            return updated
        }

        val prevActive = scriptStore.getActiveScript()
        val record = LxScriptRecord(
            id = "lx_${randomUuid()}",
            metadata = validation.metadata,
            rawScript = rawScript,
            supportedSources = validation.supportedSources,
            isActive = activateForNew,
            updatedAtEpochMs = now,
        )
        val meta = LxScriptOriginMeta(
            scriptId = record.id,
            importKind = LxScriptImportKind.HTTPS_URL,
            sourceUrl = normalizedItemUrl,
            updatedAtEpochMs = now,
        )
        preferences.putScriptMeta(meta)
        try {
            scriptStore.saveScript(record, activate = activateForNew)
        } catch (e: Throwable) {
            preferences.removeScriptMeta(record.id)
            throw e
        }
        if (activateForNew) {
            preferences.setActiveScriptId(record.id)
            if (prevActive != null && prevActive.id != record.id) {
                runCatching { sandboxProvider().evictScript(prevActive.id) }
            }
        }
        return record
    }

    private data class Sample(val track: AudioTrack, val fetched: TimeSource.Monotonic.ValueTimeMark)
    private data class SampleAttempt(val track: AudioTrack?)
    private val samples = mutableMapOf<MusicPlatform, Sample>()
    private var sampleCatalog: MusicCatalogService? = null

    /** Progress follows completion order. The batch result keeps declaration order. */
    suspend fun probeScript(
        scriptId: String,
        catalogService: MusicCatalogService,
        perPlatformTimeoutMs: Long = JsSandboxPort.DEFAULT_PROBE_TIMEOUT_MS,
        catalogSampleTimeoutMs: Long = DEFAULT_CATALOG_SAMPLE_TIMEOUT_MS,
        onResult: (LxPlatformProbeResult) -> Unit = {},
    ): List<LxPlatformProbeResult> = background.withLock {
        val script = requireScript(scriptId)
        val platforms = script.supportedSources.mapNotNull { MusicPlatform.fromCode(it.sourceCode) }.distinct()
        if (platforms.isEmpty()) return@withLock emptyList()
        if (sampleCatalog !== catalogService) {
            samples.clear()
            sampleCatalog = catalogService
        }
        val snapshot = samples.toMap()
        val permits = Semaphore(3)
        val serial = Mutex()
        val results = mutableMapOf<MusicPlatform, LxPlatformProbeResult>()
        sandboxProvider().withProbeSession(script, perPlatformTimeoutMs) { probe ->
            coroutineScope {
                platforms.map { platform ->
                    async {
                        val cached = snapshot[platform]?.takeIf { it.fetched.elapsedNow().inWholeSeconds < 60 }
                        val attempt = cached?.let { SampleAttempt(it.track) } ?: permits.withPermit {
                            withTimeoutOrNull(catalogSampleTimeoutMs) {
                                SampleAttempt(samplePublicTrack(catalogService, platform))
                            }
                        }
                        val track = attempt?.track?.takeIf { it.key.sourceCode == platform.code }
                        serial.withLock {
                            currentCoroutineContext().ensureActive()
                            val result = if (track == null) {
                                val error = if (attempt == null) "目录取样超时" else "目录取样失败"
                                LxPlatformProbeResult(platform.code, false, 0L, error)
                            } else {
                                val qualities = script.qualitiesFor(platform.code)
                                val quality = qualities.firstOrNull { it == AudioQuality.Q128K }
                                    ?: qualities.firstOrNull() ?: AudioQuality.Q128K
                                probe(track, quality)
                            }
                            if (scriptStore.getScriptById(scriptId) != script) throw CancellationException("音源已变更")
                            currentCoroutineContext().ensureActive()
                            if (!result.reachable || track == null) {
                                samples.remove(platform)
                            } else if (cached == null) {
                                samples[platform] = Sample(track, TimeSource.Monotonic.markNow())
                            }
                            results[platform] = result
                            onResult(result)
                        }
                    }
                }.awaitAll()
            }
        }
        platforms.map { results.getValue(it) }
    }

    private suspend fun samplePublicTrack(
        catalogService: MusicCatalogService,
        platform: MusicPlatform,
    ): AudioTrack? {
        val charts = try {
            catalogService.fetchCharts(platform)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        val firstChartId = charts.firstOrNull()?.id
        if (!firstChartId.isNullOrBlank()) {
            val chartTrack = try {
                catalogService.fetchChartTracks(platform, firstChartId, limit = 3).firstOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (chartTrack != null) return chartTrack
        }
        val discoverId = try {
            catalogService.fetchDiscoverPlaylists(platform, limit = 3).firstOrNull()?.id
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (!discoverId.isNullOrBlank()) {
            return try {
                catalogService.fetchPlaylistSample(platform, discoverId, limit = 3).firstOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
        return null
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
        preferences.removeScriptMeta(scriptId)
        preferences.removeFromScriptPriorityOrder(scriptId)
        preferences.removeTrackSourceBindingsForScript(scriptId)
        if (active?.id == scriptId) {
            val remaining = scriptStore.getScripts()
            if (remaining.isEmpty()) {
                preferences.setActiveScriptId(null)
            } else {
                val order = preferences.getScriptPriorityOrder()
                val nextPrimary = order.firstNotNullOfOrNull { id -> remaining.firstOrNull { it.id == id } }
                    ?: remaining.first()
                scriptStore.setActiveScript(nextPrimary.id)
                preferences.setActiveScriptId(nextPrimary.id)
            }
        }
        runCatching { sandboxProvider().evictScript(scriptId) }
        runCatching { sandboxProvider().clearCircuit(scriptId) }
    }

    private suspend fun downloadHttpsScriptBytes(normalizedUrl: String): ByteArray {
        val client = importHttpClientProvider()
        return try {
            val resp = MusicHttpGuard.execute(
                client = client,
                url = normalizedUrl,
                method = "GET",
                requireHttps = true,
            )
            if (resp.statusCode !in 200..299) {
                throw MusicDomainException(MusicError.NetworkFailure(resp.statusCode, "下载脚本失败 (HTTP ${resp.statusCode})"))
            }
            resp.bodyBytes
        } catch (e: CancellationException) {
            throw e
        } finally {
            client.close()
        }
    }

    private suspend fun fetchWithFallback(
        candidates: List<String>,
        expectedSha256: String? = null,
        requireShaOnMirror: Boolean = false,
    ): GuardedHttpResponse {
        if (candidates.isEmpty()) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "缺少有效下载地址"))
        }
        val client = importHttpClientProvider()
        var lastError: Throwable? = null
        try {
            for (candidate in candidates) {
                val isMirror = MusicSourceCatalogParser.isMirrorProxyUrl(candidate)
                if (requireShaOnMirror && isMirror && expectedSha256.isNullOrBlank()) {
                    throw MusicDomainException(
                        MusicError.SecurityViolation("通过镜像下载可执行脚本必须提供有效 sha256 校验值"),
                    )
                }
                val resp = try {
                    MusicHttpGuard.execute(
                        client = client,
                        url = candidate,
                        method = "GET",
                        requireHttps = true,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MusicDomainException) {
                    if (e.error is MusicError.SecurityViolation) throw e
                    lastError = e
                    continue
                } catch (e: Throwable) {
                    lastError = e
                    continue
                }

                if (resp.statusCode !in 200..299) {
                    lastError = MusicDomainException(
                        MusicError.NetworkFailure(resp.statusCode, "请求失败 (HTTP ${resp.statusCode})"),
                    )
                    continue
                }

                if (expectedSha256 != null) {
                    val actualSha = Sha256.hex(resp.bodyBytes)
                    if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                        // NEVER fall back silently when a 2xx response fails SHA-256 verification!
                        throw MusicDomainException(
                            MusicError.SecurityViolation("音源脚本 sha256 校验失败，已拒绝安装"),
                        )
                    }
                }
                return resp
            }
        } finally {
            client.close()
        }
        val err = lastError
        if (err is MusicDomainException) throw err
        throw MusicDomainException(
            MusicError.NetworkFailure(userMessage = MusicHttpGuard.redactSecrets(err?.message).ifBlank { "网络请求失败" }),
            err,
        )
    }

    companion object {
        const val DEFAULT_CATALOG_SAMPLE_TIMEOUT_MS: Long = 5_000L
    }
}
