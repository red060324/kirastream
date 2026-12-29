package io.github.red060324.kirastream.ios

import io.github.red060324.kirastream.core.HtmlXpathEngine
import io.github.red060324.kirastream.core.IosHtmlParserBackend
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.PlatformCookieStore
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DomainStorageUsage
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettings
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalFavoriteItem
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.data.remote.AiApi
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.DanmakuApi
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.repository.AiRepositoryImpl
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.data.repository.DanmakuRepositoryImpl
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.data.rule.ApiRuleExtractor
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleSearchHit
import io.github.red060324.kirastream.data.rule.RuleSnapshotStorage
import io.github.red060324.kirastream.data.rule.VerificationRequired
import io.github.red060324.kirastream.data.rule.sameQueryPage
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.policy.AnimeSearchQuery
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.PopularPage
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistLinkParser
import io.github.red060324.kirastream.music.catalog.KgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.KwCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.catalog.TxCatalogPlatform
import io.github.red060324.kirastream.music.catalog.WyCatalogPlatform
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MiniPlayerControlsMode
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityPolicy
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSearchResult
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.domain.OstSearchQuerySanitizer
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.playback.MusicPlaybackController
import io.github.red060324.kirastream.music.playback.MusicPlaybackUiState
import io.github.red060324.kirastream.music.playback.MusicPlayerBackend
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LyricsDiskCache
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

enum class IosMiniPlayerMode {
    HIDDEN,
    COLLAPSED_HANDLE,
    PLAYING_PAUSE,
    PAUSED_PLAY_AND_CLOSE_X,
}

enum class IosRuleSearchStatus {
    SUCCESS,
    VERIFICATION_REQUIRED,
    ERROR,
}

data class IosRuleSearchOutcome(
    val status: IosRuleSearchStatus,
    val hits: List<RuleSearchHit> = emptyList(),
    val errorMessage: String? = null,
)

/**
 * Rebuildable network container scoped strictly to the active [apiBaseUrl].
 * Reloading it closes ONLY its Ktor [HttpClient], leaving SQLite, [MusicPlaybackController],
 * [MusicOfflineManager], [MediaFocusCoordinator], and [LocalLibraryStore] completely intact.
 */
class IosNetworkContainer(
    val apiBaseUrl: String,
    private val ttlCache: CatalogTtlCache,
    private val deviceName: String,
) {
    private val lock = PlatformLock()
    private var closed: Boolean = false
    private var initializedClient: HttpClient? = null

    private val sharedHttpClient: HttpClient by lazy {
        createPlatformHttpClient(
            connectTimeoutMs = 10_000L,
            socketTimeoutMs = 15_000L,
        ).also { client ->
            lock.withLock { initializedClient = client }
        }
    }

    val catalogRepository: CatalogRepository by lazy {
        CatalogRepositoryImpl(CatalogApi.create(apiBaseUrl, sharedHttpClient), ttlCache)
    }

    val danmakuRepository: DanmakuRepository by lazy {
        DanmakuRepositoryImpl(DanmakuApi.create(apiBaseUrl, sharedHttpClient))
    }

    val syncRepository: SyncRepository by lazy {
        SyncRepositoryImpl(SyncApi.create(apiBaseUrl, sharedHttpClient), deviceName = deviceName)
    }

    val aiRepository: AiRepository by lazy {
        AiRepositoryImpl(AiApi.create(apiBaseUrl, sharedHttpClient))
    }

    fun close() {
        val clientToClose = lock.withLock {
            if (closed) return@withLock null
            closed = true
            val c = initializedClient
            initializedClient = null
            c
        }
        runCatching { clientToClose?.close() }
    }
}

/**
 * Single iOS shell entry point exported by `:shared-ios` (`KiraStreamKit.xcframework`).
 *
 * Architectural boundaries:
 * - Accepts pure [String] filesystem paths from Swift (never exposes `okio.Path`).
 * - Owns process-level singletons and separates [reloadNetworkContainer] so changing
 *   `apiBaseUrl` never tears down local stores or interrupts background music playback.
 */
class IosAppFacade(
    val keyValueStore: KeyValueStore,
    ruleSnapshotStorage: RuleSnapshotStorage,
    htmlParserBackend: IosHtmlParserBackend,
    val cookieStore: PlatformCookieStore,
    offlineDelegate: IosOfflineDownloadCrudDelegate,
    playlistDelegate: IosMusicPlaylistCrudDelegate,
    lxScriptDelegate: IosLxScriptCrudDelegate,
    storageDelegate: IosDomainStorageDelegate,
    lyricsDiskCache: LyricsDiskCache,
    musicPlayerBackend: MusicPlayerBackend,
    libraryJsonPath: String,
    catalogCacheDirPath: String,
    musicOfflineRootDirPath: String,
    defaultApiBaseUrl: String = DeviceSettingsStore.FALLBACK_API_BASE_URL,
    private val deviceName: String = "iOS",
    appVersion: String = "1.7.0",
) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val containerLock = PlatformLock()

    init {
        HtmlXpathEngine.registerBackend(htmlParserBackend)
    }

    val animeDomainIdValue: String = AnimeDomainId.value
    val musicDomainIdValue: String = MusicDomainId.value

    val settingsStore: DeviceSettingsStore = DeviceSettingsStore(
        prefs = keyValueStore,
        defaultApiBaseUrl = defaultApiBaseUrl,
    )

    val ruleStore: KazumiRuleStore = KazumiRuleStore(ruleSnapshotStorage)

    val ruleEngine: KazumiRuleEngine = KazumiRuleEngine(cookieStore = cookieStore)

    val libraryStore: LocalLibraryStore = LocalLibraryStore(
        storagePath = libraryJsonPath.toPath(),
    )

    val catalogTtlCache: CatalogTtlCache = CatalogTtlCache(
        cacheRoot = catalogCacheDirPath.toPath(),
    )

    val mediaFocusCoordinator: MediaFocusCoordinator = InMemoryMediaFocusCoordinator()

    val offlineDownloadStore: IosOfflineDownloadStoreAdapter = IosOfflineDownloadStoreAdapter(offlineDelegate)

    val musicPlaylistStore: IosMusicPlaylistStoreAdapter = IosMusicPlaylistStoreAdapter(playlistDelegate)

    val lxScriptStore: IosLxScriptStoreAdapter = IosLxScriptStoreAdapter(lxScriptDelegate)

    val domainStoragePort: IosDomainStoragePortAdapter = IosDomainStoragePortAdapter(storageDelegate)

    val musicPreferences: MusicPreferences = MusicPreferences(keyValueStore)

    private val musicCatalogHttpClient: HttpClient by lazy {
        createPlatformHttpClient(connectTimeoutMs = 10_000L, socketTimeoutMs = 15_000L)
    }

    val musicCatalogService: MusicCatalogService by lazy {
        MusicCatalogService(
            listOf(
                WyCatalogPlatform(musicCatalogHttpClient),
                TxCatalogPlatform(musicCatalogHttpClient),
                KwCatalogPlatform(musicCatalogHttpClient),
                KgCatalogPlatform(musicCatalogHttpClient),
                MgCatalogPlatform(musicCatalogHttpClient),
            ),
        )
    }

    private val jsSandboxPort: JsSandboxPort by lazy {
        QuickJsSandboxAdapter()
    }

    val lxScriptProvider: LxScriptProvider = LxScriptProvider(
        scriptStore = lxScriptStore,
        sandboxProvider = { jsSandboxPort },
        preferences = musicPreferences,
    )

    val musicLyricsRepository: MusicLyricsRepository = MusicLyricsRepository(
        lrclibClient = LrclibClient(
            httpClient = musicCatalogHttpClient,
            appVersion = appVersion,
        ),
        platformLyricsLookup = { track -> musicCatalogService.fetchPlatformLyrics(track) },
        diskCache = lyricsDiskCache,
    )

    val musicOfflineManager: MusicOfflineManager = MusicOfflineManager(
        store = offlineDownloadStore,
        filePort = createPlatformMusicOfflineFilePort(musicOfflineRootDirPath),
        sourceProvider = lxScriptProvider,
        httpClient = MusicHttpGuard.createCookieFreeClient(),
        scope = appScope,
    )

    val musicPlaybackController: MusicPlaybackController = MusicPlaybackController(
        sourceProvider = lxScriptProvider,
        lyricsRepository = musicLyricsRepository,
        offlineManager = musicOfflineManager,
        preferences = musicPreferences,
        mediaFocusCoordinator = mediaFocusCoordinator,
        backend = musicPlayerBackend,
        scope = appScope,
    )

    private var _networkContainer: IosNetworkContainer = IosNetworkContainer(
        apiBaseUrl = settingsStore.getApiBaseUrl(),
        ttlCache = catalogTtlCache,
        deviceName = deviceName,
    )

    val networkContainer: IosNetworkContainer
        get() = containerLock.withLock { _networkContainer }

    val catalogRepository: CatalogRepository
        get() = networkContainer.catalogRepository

    val danmakuRepository: DanmakuRepository
        get() = networkContainer.danmakuRepository

    val syncRepository: SyncRepository
        get() = networkContainer.syncRepository

    val aiRepository: AiRepository
        get() = networkContainer.aiRepository

    /**
     * Rebuilds ONLY the network HTTP client & API repositories for [apiBaseUrl].
     * Never recreates SQLite stores, [musicPlaybackController], [musicOfflineManager],
     * [mediaFocusCoordinator], or [libraryStore].
     */
    fun reloadNetworkContainer(apiBaseUrl: String): IosNetworkContainer {
        val trimmed = apiBaseUrl.trim().ifBlank { settingsStore.getApiBaseUrl() }
        val normalized = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        val next = IosNetworkContainer(
            apiBaseUrl = normalized,
            ttlCache = catalogTtlCache,
            deviceName = deviceName,
        )
        val previous = containerLock.withLock {
            val old = _networkContainer
            _networkContainer = next
            old
        }
        previous.close()
        return next
    }

    /**
     * Cold-start idempotent initialization: ensures `"system:favorites"` exists and reconciles
     * stale `music`-domain `DOWNLOADING` rows + orphan `.part` files without touching other domains.
     */
    fun bootstrapAsync() {
        appScope.launch {
            runCatching { musicPlaylistStore.ensureSystemFavorites() }
            runCatching { musicOfflineManager.ensureReconciled() }
        }
    }

    // MARK: - Swift-ergonomic Anime Catalog & Rule Wrappers

    private fun <T> unwrapCatalog(result: CatalogResult<T>): T = when (result) {
        is CatalogResult.Success -> result.data
        is CatalogResult.Failure -> throw IllegalStateException(result.error.message)
    }

    @Throws(Throwable::class)
    suspend fun fetchPopular(
        sort: String,
        tag: String,
        limit: Int,
        offset: Int,
        forceRefresh: Boolean,
    ): PopularPage = unwrapCatalog(catalogRepository.getPopular(sort, tag, limit, offset, forceRefresh))

    @Throws(Throwable::class)
    suspend fun fetchCalendar(forceRefresh: Boolean): List<CalendarDay> =
        unwrapCatalog(catalogRepository.getCalendar(forceRefresh))

    @Throws(Throwable::class)
    suspend fun searchAnimes(rawInput: String, limit: Int): List<AnimeSummary> {
        val parsed = AnimeSearchQuery.parse(rawInput)
        if (parsed.isEmpty) return emptyList()
        return unwrapCatalog(catalogRepository.searchAnimes(parsed.keyword, limit, parsed.tag))
    }

    fun formatTagQuery(tag: String): String = AnimeSearchQuery.formatTagQuery(tag)

    @Throws(Throwable::class)
    suspend fun fetchAnimeDetail(bgmId: Long, forceRefresh: Boolean): AnimeDetail =
        unwrapCatalog(catalogRepository.getAnimeDetail(bgmId, forceRefresh))

    @Throws(Throwable::class)
    suspend fun fetchAnimeRelations(bgmId: Long, forceRefresh: Boolean): List<RelatedSubject> =
        unwrapCatalog(catalogRepository.getAnimeRelations(bgmId, forceRefresh))

    @Throws(Throwable::class)
    suspend fun fetchAnimeCharacters(bgmId: Long, forceRefresh: Boolean): List<AnimeCharacter> =
        unwrapCatalog(catalogRepository.getAnimeCharacters(bgmId, forceRefresh))

    @Throws(Throwable::class)
    suspend fun searchRuleCandidates(rule: KazumiRule, keyword: String): List<RuleSearchHit> =
        ruleEngine.search(rule, keyword).getOrThrow()

    @Throws(Throwable::class)
    suspend fun searchRuleCandidatesResult(rule: KazumiRule, keyword: String): IosRuleSearchOutcome {
        val result = ruleEngine.search(rule, keyword)
        val hits = result.getOrNull()
        if (hits != null) {
            return IosRuleSearchOutcome(status = IosRuleSearchStatus.SUCCESS, hits = hits)
        }
        val err = result.exceptionOrNull()
        if (err is CancellationException) throw err
        if (err is VerificationRequired) {
            return IosRuleSearchOutcome(
                status = IosRuleSearchStatus.VERIFICATION_REQUIRED,
                errorMessage = err.message ?: "需要网站验证",
            )
        }
        return IosRuleSearchOutcome(
            status = IosRuleSearchStatus.ERROR,
            errorMessage = err?.message ?: "规则检索失败",
        )
    }

    fun buildVerificationTargetUrl(rule: KazumiRule, keyword: String): String =
        if (rule.searchMode == "api" || rule.searchURL.isBlank()) {
            rule.baseURL
        } else {
            rule.searchURL.replace("@keyword", ApiRuleExtractor.encodeUriComponent(keyword.trim()))
        }

    fun canAutoHarvestVerification(rule: KazumiRule): Boolean =
        !rule.usePost && rule.searchMode != "api" && rule.searchURL.contains("@keyword")

    fun isSameQueryPage(expected: String, actual: String): Boolean =
        sameQueryPage(expected, actual)

    fun tryParseHarvestedSearch(rule: KazumiRule, html: String): List<RuleSearchHit>? =
        ruleEngine.tryParseHarvestedSearch(rule, html)

    fun resolveUserAgentFor(rule: KazumiRule, url: String): String =
        ruleEngine.resolveUserAgentFor(rule, url)

    fun recordVerifiedUserAgent(url: String, userAgent: String) {
        cookieStore.recordVerifiedUserAgent(url, userAgent)
    }

    fun findRuleByName(ruleName: String): KazumiRule? =
        ruleStore.getRules().firstOrNull { it.name == ruleName }

    fun loadOfflineItemsJson(domainId: String? = null): String =
        offlineDownloadStore.loadItemsJson(domainId)

    fun findOfflineItemJson(id: String): String? =
        offlineDownloadStore.findItemJsonById(id)

    fun upsertOfflineItemJson(itemJson: String): Boolean =
        offlineDownloadStore.upsertItemJson(itemJson)

    fun deleteOfflineItemSync(id: String) {
        offlineDownloadStore.deleteByIdSync(id)
    }

    fun isExclusiveForegroundActiveNow(): Boolean =
        mediaFocusCoordinator.isExclusiveForegroundActive.value

    fun requestExclusiveForeground(ownerId: String) {
        mediaFocusCoordinator.requestExclusiveForeground(ownerId)
    }

    fun releaseExclusiveForeground(ownerId: String): Boolean =
        mediaFocusCoordinator.release(ownerId)

    @Throws(Throwable::class)
    suspend fun loadRuleChapters(rule: KazumiRule, detailUrl: String): List<RuleChapterRoad> =
        ruleEngine.fetchChapterRoads(rule, detailUrl).getOrThrow()

    // MARK: - Swift-ergonomic Music Catalog, OST Sanitizer & LX Source Wrappers

    @Throws(Throwable::class)
    suspend fun searchMusicAcrossPlatforms(query: String, limitPerPlatform: Int): List<MusicSearchResult> =
        musicCatalogService.searchAcrossPlatforms(
            query = query,
            targetPlatforms = MusicPlatform.entries,
            limitPerPlatform = limitPerPlatform,
        )

    /**
     * Shell-bridged OST search helper that strictly delegates query sanitization to
     * `:core-music`'s [OstSearchQuerySanitizer] (preserving zero `:core-anime` -> `:core-music` coupling).
     */
    @Throws(Throwable::class)
    suspend fun searchOstCandidates(rawTitle: String, fallbackAnimeTitle: String): List<AudioTrack> {
        val candidates = OstSearchQuerySanitizer.sanitizeCandidates(rawTitle, fallbackAnimeTitle)
        val seen = linkedMapOf<String, AudioTrack>()
        for (query in candidates) {
            val results = musicCatalogService.searchAcrossPlatforms(
                query = query,
                targetPlatforms = MusicPlatform.entries,
                limitPerPlatform = 6,
            )
            for (res in results) {
                for (track in res.tracks) {
                    if (track.key.serialized !in seen) {
                        seen[track.key.serialized] = track
                    }
                }
            }
            if (seen.size >= 12) break
        }
        return seen.values.toList()
    }

    @Throws(Throwable::class)
    suspend fun fetchMusicDiscoverPlaylists(platform: MusicPlatform, limit: Int): List<MusicDiscoverPlaylist> =
        musicCatalogService.fetchDiscoverPlaylists(platform, limit)

    @Throws(Throwable::class)
    suspend fun fetchMusicCharts(platform: MusicPlatform): List<MusicChartSummary> =
        musicCatalogService.fetchCharts(platform)

    @Throws(Throwable::class)
    suspend fun fetchMusicChartTracks(platform: MusicPlatform, chartId: String, limit: Int): List<AudioTrack> =
        musicCatalogService.fetchChartTracks(platform, chartId, limit)

    @Throws(Throwable::class)
    suspend fun fetchExternalPlaylistDetail(platform: MusicPlatform, playlistId: String): ExternalPlaylistDetail =
        musicCatalogService.fetchExternalPlaylist(platform, playlistId)

    @Throws(Throwable::class)
    suspend fun importExternalPlaylist(rawInput: String, fallbackPlatform: MusicPlatform?): Playlist {
        val parsed = ExternalPlaylistLinkParser.parse(rawInput, fallbackPlatform)
            ?: throw IllegalArgumentException("无法识别歌单链接或 ID")
        val detail: ExternalPlaylistDetail = musicCatalogService.fetchExternalPlaylist(parsed.platform, parsed.playlistId)
        return musicPlaylistStore.importOrRefreshReadOnly(
            sourceCode = detail.sourceCode,
            externalPlaylistId = detail.playlistId,
            externalUrl = parsed.canonicalUrl,
            name = detail.name,
            coverUrl = detail.coverUrl,
            tracks = detail.tracks,
            syncedAtEpochMs = currentTimeMillis(),
        )
    }

    @Throws(Throwable::class)
    suspend fun refreshImportedPlaylistById(playlistId: String): Playlist {
        val existing = musicPlaylistStore.getPlaylist(playlistId)
            ?: throw IllegalArgumentException("导入歌单不存在")
        val platform = existing.sourceCode?.let { MusicPlatform.fromCode(it) }
            ?: throw IllegalArgumentException("不支持的歌单平台")
        val extId = existing.externalPlaylistId
            ?: throw IllegalArgumentException("缺少外部歌单 ID")
        val detail = musicCatalogService.fetchExternalPlaylist(platform, extId)
        return musicPlaylistStore.refreshImportedPlaylist(
            playlistId = playlistId,
            name = detail.name,
            coverUrl = detail.coverUrl,
            tracks = detail.tracks,
            syncedAtEpochMs = currentTimeMillis(),
        )
    }

    @Throws(Throwable::class)
    suspend fun fetchRecommendedMusicCatalog(repoUrl: String, useMirror: Boolean): List<MusicSourceCatalogItem> =
        lxScriptProvider.fetchSourceCatalog(repoUrl, useMirror)

    @Throws(Throwable::class)
    suspend fun installCatalogMusicSource(
        item: MusicSourceCatalogItem,
        repoUrl: String,
        useMirror: Boolean,
        activateForNew: Boolean,
    ): LxScriptRecord = lxScriptProvider.installFromCatalogItem(item, repoUrl, useMirror, activateForNew)

    @Throws(Throwable::class)
    suspend fun probeMusicScript(scriptId: String): List<LxPlatformProbeResult> =
        lxScriptProvider.probeScript(scriptId, musicCatalogService)

    @Throws(Throwable::class)
    suspend fun importLxScriptText(rawScript: String, activate: Boolean): LxScriptRecord =
        lxScriptProvider.importFromText(rawScript, activate)

    @Throws(Throwable::class)
    suspend fun importLxScriptUrl(url: String, activate: Boolean): LxScriptRecord =
        lxScriptProvider.importFromHttpsUrl(url, activate)

    @Throws(Throwable::class)
    suspend fun enqueueMusicOfflineDownload(track: AudioTrack, quality: AudioQuality): Boolean =
        musicOfflineManager.enqueueTrack(track, quality)

    @Throws(Throwable::class)
    suspend fun redownloadMusicOffline(itemId: String): Boolean =
        musicOfflineManager.redownload(itemId)

    @Throws(Throwable::class)
    suspend fun inspectDomainStorageUsage(domainId: String): DomainStorageUsage =
        domainStoragePort.inspectUsage(DomainId(domainId))

    @Throws(Throwable::class)
    suspend fun clearDomainTemporaryCache(domainId: String, tier: StorageTier): ClearCacheResult =
        domainStoragePort.clearTemporaryCache(DomainId(domainId), tier)

    @Throws(Throwable::class)
    suspend fun getDomainStreamQuota(domainId: String): Long =
        domainStoragePort.getStreamQuotaBytes(DomainId(domainId))

    @Throws(Throwable::class)
    suspend fun updateDomainStreamQuota(domainId: String, maxBytes: Long) =
        domainStoragePort.updateStreamQuotaBytes(DomainId(domainId), maxBytes)

    fun evaluateMiniPlayerMode(
        route: String?,
        hasActiveTrack: Boolean,
        isPlaying: Boolean,
        dismissedWhilePlaying: Boolean,
        isExclusiveForegroundActive: Boolean,
    ): IosMiniPlayerMode = when (
        val state = MiniPlayerVisibilityPolicy.evaluate(
            route = route,
            hasActiveTrack = hasActiveTrack,
            isPlaying = isPlaying,
            dismissedWhilePlaying = dismissedWhilePlaying,
            isExclusiveForegroundActive = isExclusiveForegroundActive,
        )
    ) {
        MiniPlayerVisibilityState.Hidden -> IosMiniPlayerMode.HIDDEN
        MiniPlayerVisibilityState.CollapsedHandle -> IosMiniPlayerMode.COLLAPSED_HANDLE
        is MiniPlayerVisibilityState.Expanded -> when (state.controls) {
            MiniPlayerControlsMode.PLAYING_PAUSE -> IosMiniPlayerMode.PLAYING_PAUSE
            MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X -> IosMiniPlayerMode.PAUSED_PLAY_AND_CLOSE_X
        }
    }

    // MARK: - Convenience main-queue watchers for SwiftUI shells

    fun watchPlaybackState(onEach: (MusicPlaybackUiState) -> Unit): CancellableHandle =
        musicPlaybackController.state.asWatcher().watch(onEach)

    fun watchSettings(onEach: (DeviceSettings) -> Unit): CancellableHandle =
        settingsStore.settingsFlow.asWatcher().watch(onEach)

    fun watchRules(onEach: (List<KazumiRule>) -> Unit): CancellableHandle =
        ruleStore.rulesFlow.asWatcher().watch(onEach)

    fun watchWatchHistory(onEach: (List<LocalWatchRecord>) -> Unit): CancellableHandle =
        libraryStore.historyFlow.asWatcher().watch(onEach)

    fun watchAnimeFavorites(onEach: (List<LocalFavoriteItem>) -> Unit): CancellableHandle =
        libraryStore.favoritesFlow.asWatcher().watch(onEach)

    fun watchPlaylists(onEach: (List<Playlist>) -> Unit): CancellableHandle =
        musicPlaylistStore.observePlaylists().asWatcher().watch(onEach)

    fun watchFavoriteTrackKeys(onEach: (Set<String>) -> Unit): CancellableHandle =
        musicPlaylistStore.observeFavoriteTrackKeys().asWatcher().watch(onEach)

    fun watchLxScripts(onEach: (List<LxScriptRecord>) -> Unit): CancellableHandle =
        lxScriptStore.observeScripts().asWatcher().watch(onEach)

    fun watchMusicOfflineDownloads(onEach: (List<OfflineDownloadItem>) -> Unit): CancellableHandle =
        offlineDownloadStore.observeAll(MusicDomainId).asWatcher().watch(onEach)

    fun watchAnimeOfflineDownloads(onEach: (List<OfflineDownloadItem>) -> Unit): CancellableHandle =
        offlineDownloadStore.observeAll(AnimeDomainId).asWatcher().watch(onEach)

    fun watchExclusiveForeground(onEach: (Boolean) -> Unit): CancellableHandle =
        mediaFocusCoordinator.isExclusiveForegroundActive.asWatcher().watch(onEach)

    fun close() {
        containerLock.withLock { _networkContainer }.close()
        runCatching { ruleEngine.close() }
        appScope.cancel()
    }
}
