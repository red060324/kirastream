package io.github.red060324.kirastream.desktop.shared.container

import coil3.ImageLoader
import coil3.memory.MemoryCache
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.SettingsValidator
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.createSharedApiHttpClient
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.desktop.shared.media.LibMpvAudioPlayer
import io.github.red060324.kirastream.desktop.shared.media.LibMpvVideoPlayer
import io.github.red060324.kirastream.desktop.shared.offline.DesktopAnimeOfflineManager
import io.github.red060324.kirastream.desktop.shared.playback.DesktopAnimePlaybackController
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMediaCommandRouter
import io.github.red060324.kirastream.desktop.shared.playback.DesktopMusicPlaybackController
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import io.github.red060324.kirastream.desktop.shared.proxy.DesktopLocalMediaProxy
import io.github.red060324.kirastream.desktop.shared.proxy.UpstreamAddressValidator
import io.github.red060324.kirastream.desktop.shared.storage.DesktopCookieStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopDomainStorageBinding
import io.github.red060324.kirastream.desktop.shared.storage.DesktopDomainStorageManager
import io.github.red060324.kirastream.desktop.shared.storage.DesktopKeyValueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopLocalDatabase
import io.github.red060324.kirastream.desktop.shared.storage.DesktopLyricsDiskCache
import io.github.red060324.kirastream.desktop.shared.storage.DesktopMusicQueueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopStoragePaths
import io.github.red060324.kirastream.desktop.shared.storage.DomainStreamCache
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.music.catalog.KgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.KwCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.catalog.TxCatalogPlatform
import io.github.red060324.kirastream.music.catalog.WyCatalogPlatform
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicStorageRegistration
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.music.provider.bilibili.BilibiliAudioProvider
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Explicit constructor-wired desktop application container shared across macOS and Windows.
 *
 * Guarantees:
 * - Explicitly injects desktop `defaultApiBaseUrl` (default `"http://127.0.0.1:8080/"`, never Android `10.0.2.2`).
 * - `reloadContainer(newApiBaseUrl)` is guarded by a single lock and closes/rebuilds ONLY the Go cloud
 *   API `HttpClient` + `CatalogRepository`, never interrupting playback or recreating DB/music clients.
 * - `shutdown()` executes a strict 8-step acyclic teardown safe to run off AWT EDT:
 *   (1) stop accepting work, cancel active offline downloads & drain `appScope`
 *   (2) release dual-instance `videoPlayer` & `audioPlayer`
 *   (3) clear & release `systemMediaSession`
 *   (4) stop `localMediaProxy`
 *   (5) close `jsSandbox`
 *   (6) shutdown both domain Coil 3 `ImageLoader`s
 *   (7) `wal_checkpoint(TRUNCATE)` & close `DesktopLocalDatabase`
 *   (8) close remaining `HttpClient`s and optional platform ports.
 */
class DesktopAppContainer(
    val ports: DesktopPlatformPorts,
    private val apiHttpClientFactory: () -> HttpClient = { createSharedApiHttpClient() },
    musicHttpClientOverride: HttpClient? = null,
    audioPlayerOverride: DesktopAudioPlayerPort? = null,
    videoPlayerOverride: DesktopVideoPlayerPort? = null,
    jsSandboxOverride: JsSandboxPort? = null,
    addressValidatorOverride: UpstreamAddressValidator? = null,
    lxImportHttpClientFactory: () -> HttpClient = MusicHttpGuard::createCookieFreeClient,
) : AutoCloseable {

    private val shutdownOnce = AtomicBoolean(false)
    private val reloadLock = ReentrantLock()
    private val appJob = SupervisorJob()
    val appScope: CoroutineScope = CoroutineScope(appJob + Dispatchers.Default)

    val paths: DesktopStoragePaths = DesktopStoragePaths(ports.appDirs).apply {
        ensureDomainDirectories(AnimeDomainId)
        ensureDomainDirectories(MusicDomainId)
    }

    val keyValueStore: DesktopKeyValueStore = DesktopKeyValueStore(paths.settingsFile)

    val settingsStore: DeviceSettingsStore = DeviceSettingsStore(
        prefs = keyValueStore,
        defaultApiBaseUrl = ports.defaultApiBaseUrl,
    )

    val musicPreferences: MusicPreferences = MusicPreferences(keyValueStore)

    val database: DesktopLocalDatabase = DesktopLocalDatabase(
        dbFile = paths.databaseFile,
        sqliteTmpDir = paths.sqliteNativeDir,
    )

    val streamCache = DomainStreamCache(
        paths = paths,
        defaultQuotaBytes = mapOf(
            AnimeDomainId to AnimeStorageRegistration.defaultStreamLimitBytes,
            MusicDomainId to MusicStorageRegistration.defaultStreamLimitBytes,
        ).mapValues { (domain, default) ->
            val mb = 1024L * 1024L
            val stored = keyValueStore.getInt(StreamCacheQuotaPresets.preferenceKey(domain), (default / mb).toInt())
            StreamCacheQuotaPresets.clampToValidBytes(stored * mb)
        },
    )

    val animeCatalogTtlCache: CatalogTtlCache = CatalogTtlCache(
        cacheRoot = paths.catalogTtlDir(AnimeDomainId).toOkioPath(),
    )

    val coilOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(DesktopBangumiCoverFallbackInterceptor(settingsStore::getApiBaseUrl))
        .connectTimeout(10_000L, TimeUnit.MILLISECONDS)
        .readTimeout(15_000L, TimeUnit.MILLISECONDS)
        .build()

    val sharedImageMemoryCache: MemoryCache = DesktopDomainStorageManager.createSharedMemoryCache()

    val animeImageLoader: ImageLoader = DesktopDomainStorageManager.createDomainImageLoader(
        paths = paths,
        domainId = AnimeDomainId,
        sharedMemoryCache = sharedImageMemoryCache,
        okHttpClient = coilOkHttpClient,
        diskCacheMaxBytes = AnimeStorageRegistration.defaultCoverLimitBytes,
    )

    val musicImageLoader: ImageLoader = DesktopDomainStorageManager.createDomainImageLoader(
        paths = paths,
        domainId = MusicDomainId,
        sharedMemoryCache = sharedImageMemoryCache,
        okHttpClient = coilOkHttpClient,
        diskCacheMaxBytes = MusicStorageRegistration.defaultCoverLimitBytes,
    )

    val focusCoordinator: MediaFocusCoordinator = InMemoryMediaFocusCoordinator()

    val localMediaProxy: DesktopLocalMediaProxy = DesktopLocalMediaProxy(
        streamCache = streamCache,
        allowedLocalRoots = listOf(paths.offlineRoot, paths.cacheRoot),
        addressValidator = addressValidatorOverride,
    )

    val cookieStore: DesktopCookieStore = DesktopCookieStore(paths.appDataRoot.resolve("cookies.json"))

    val ruleStore: KazumiRuleStore = KazumiRuleStore(database.ruleSnapshotStorage)
    val ruleEngine: KazumiRuleEngine = KazumiRuleEngine(cookieStore = cookieStore)

    val animeOfflineManager: DesktopAnimeOfflineManager? = ports.animeOfflineFactory?.invoke(
        paths,
        database.offlineDownloadStore,
        addressValidatorOverride,
        appScope,
    )

    internal val musicCatalogHttpClient = musicHttpClientOverride
        ?: createPlatformHttpClient(connectTimeoutMs = 10_000L, socketTimeoutMs = 15_000L)
    internal val musicCookieFreeClient = musicHttpClientOverride ?: MusicHttpGuard.createCookieFreeClient()
    private val ownsMusicHttpClient = musicHttpClientOverride == null
    val bilibiliAudioProvider = BilibiliAudioProvider(musicCookieFreeClient)

    val musicCatalogService: MusicCatalogService = MusicCatalogService(
        platforms = listOf(
            WyCatalogPlatform(musicCatalogHttpClient),
            TxCatalogPlatform(musicCatalogHttpClient),
            KwCatalogPlatform(musicCatalogHttpClient),
            KgCatalogPlatform(musicCatalogHttpClient),
            MgCatalogPlatform(musicCatalogHttpClient),
        ),
        extraSearchSources = listOf(bilibiliAudioProvider),
    )

    val lyricsCache = DesktopLyricsDiskCache(paths.lyricsCacheDir(MusicDomainId))
    val musicLyricsRepository = MusicLyricsRepository(
        lrclibClient = LrclibClient(musicCatalogHttpClient),
        platformLyricsLookup = musicCatalogService::fetchPlatformLyrics,
        diskCache = lyricsCache,
    )

    private val sandbox = if (jsSandboxOverride == null) {
        lazy<JsSandboxPort> { QuickJsSandboxAdapter() }
    } else {
        lazyOf(jsSandboxOverride)
    }
    internal val sandboxInitialized: Boolean get() = sandbox.isInitialized()
    val jsSandbox: JsSandboxPort get() = sandbox.value

    val lxScriptProvider: LxScriptProvider = LxScriptProvider(
        scriptStore = database.lxScriptStore,
        sandboxProvider = { jsSandbox },
        preferences = musicPreferences,
        importHttpClientProvider = lxImportHttpClientFactory,
    )

    val audioResolutionPipeline = DefaultAudioResolutionPipeline(
        database.lxScriptStore, lxScriptProvider, musicPreferences,
        additionalProviders = listOf(bilibiliAudioProvider),
    )
    val oneClickRecommendedSourceUseCase = OneClickRecommendedSourceUseCase(
        database.lxScriptStore, lxScriptProvider, musicPreferences,
        onConfigChanged = audioResolutionPipeline::notifyConfigChanged,
    )
    val queueStore = DesktopMusicQueueStore(paths.appDataRoot.resolve("music_queue_v1.json"))

    val musicOfflineFilePort = createPlatformMusicOfflineFilePort(paths.offlineDir(MusicDomainId).toString())

    val musicOfflineManager: MusicOfflineManager = MusicOfflineManager(
        store = database.offlineDownloadStore,
        filePort = musicOfflineFilePort,
        sourceProvider = lxScriptProvider,
        httpClient = musicCookieFreeClient,
        resolutionPipeline = audioResolutionPipeline,
        scope = appScope,
    )

    val storageManager: DesktopDomainStorageManager = DesktopDomainStorageManager(
        paths = paths,
        prefs = keyValueStore,
        streamCache = streamCache,
        offlineStore = database.offlineDownloadStore,
        bindings = linkedMapOf(
            AnimeDomainId to DesktopDomainStorageBinding(
                registration = AnimeStorageRegistration,
                catalogTtlCache = animeCatalogTtlCache,
                imageLoader = animeImageLoader,
                offlineEngine = animeOfflineManager, // Capability by presence: null on macOS Phase 1, enabled on Windows
                webViewSniffer = ports.webViewSniffer,
            ),
            MusicDomainId to DesktopDomainStorageBinding(
                registration = MusicStorageRegistration,
                catalogTtlCache = null,
                imageLoader = musicImageLoader,
                offlineEngine = musicOfflineManager,
                webViewSniffer = null,
            ),
        ),
    )

    val audioPlayer: DesktopAudioPlayerPort = audioPlayerOverride ?: LibMpvAudioPlayer(
        host = ports.nativeMediaHost,
        audioOutputDriver = ports.audioOutputDriver,
    )

    val videoPlayer: DesktopVideoPlayerPort = videoPlayerOverride ?: LibMpvVideoPlayer(
        host = ports.nativeMediaHost,
        audioOutputDriver = ports.audioOutputDriver,
    )

    val musicController: DesktopMusicPlaybackController = DesktopMusicPlaybackController(
        audioPlayer = audioPlayer,
        proxy = localMediaProxy,
        sourceProvider = lxScriptProvider,
        offlineStore = database.offlineDownloadStore,
        offlineMusicDir = paths.offlineDir(MusicDomainId),
        focusCoordinator = focusCoordinator,
        mediaSession = ports.systemMediaSession,
        scope = appScope,
        preferredQualityProvider = musicPreferences::getPreferredQuality,
        pipeline = audioResolutionPipeline,
        catalog = musicCatalogService,
        queueStore = queueStore,
    )

    val animeController: DesktopAnimePlaybackController = DesktopAnimePlaybackController(
        videoPlayer = videoPlayer,
        proxy = localMediaProxy,
        ruleEngine = ruleEngine,
        webViewSniffer = ports.webViewSniffer,
        focusCoordinator = focusCoordinator,
        mediaSession = ports.systemMediaSession,
        scope = appScope,
        cookieStore = cookieStore,
    )

    val mediaCommandRouter: DesktopMediaCommandRouter = DesktopMediaCommandRouter(
        focusCoordinator = focusCoordinator,
        musicController = musicController,
        animeController = animeController,
    )

    @Volatile
    private var cloudApiHttpClient: HttpClient = apiHttpClientFactory()

    private val _catalogRepository: MutableStateFlow<CatalogRepository> = MutableStateFlow(
        CatalogRepositoryImpl(
            api = CatalogApi.create(settingsStore.getApiBaseUrl(), cloudApiHttpClient),
            ttlCache = animeCatalogTtlCache,
        ),
    )
    val catalogRepositoryFlow: StateFlow<CatalogRepository> = _catalogRepository.asStateFlow()

    val catalogRepository: CatalogRepository
        get() = _catalogRepository.value

    init {
        appScope.launch(Dispatchers.IO) { musicOfflineManager.ensureReconciled() }
        ports.systemMediaSession?.setCommandHandler { cmd ->
            if (!shutdownOnce.get()) {
                mediaCommandRouter.dispatch(cmd)
            }
        }
    }

    /**
     * Atomically validates and persists [rawApiBaseUrl], closing ONLY the old Go cloud API `HttpClient`
     * and rebuilding [CatalogRepository]. Never touches music direct clients, DB, caches, or active playback.
     */
    fun reloadContainer(rawApiBaseUrl: String): Result<String> = switchApi(rawApiBaseUrl, reset = false)

    fun resetApiBaseUrl(): Result<String> = switchApi(ports.defaultApiBaseUrl, reset = true)

    private fun switchApi(rawApiBaseUrl: String, reset: Boolean): Result<String> = reloadLock.withLock {
        if (shutdownOnce.get()) {
            return Result.failure(IllegalStateException("应用正在退出"))
        }
        val normalized = SettingsValidator.normalizeBaseUrl(rawApiBaseUrl)
            ?: return Result.failure(IllegalArgumentException("请输入合法的 http:// 或 https:// 后端 API 地址"))
        val uri = runCatching { java.net.URI(normalized) }.getOrNull()
        if (uri == null || uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null ||
            uri.fragment != null || (uri.port != -1 && uri.port !in 1..65535)
        ) return Result.failure(IllegalArgumentException("后端 API 地址无效"))
        val oldClient = cloudApiHttpClient
        val nextClient = runCatching { apiHttpClientFactory() }.getOrElse { return Result.failure(it) }
        val next = runCatching {
            CatalogRepositoryImpl(
                api = CatalogApi.create(normalized, nextClient),
                ttlCache = animeCatalogTtlCache,
            )
        }.getOrElse {
            nextClient.close()
            return Result.failure(it)
        }
        if (reset) settingsStore.resetApiBaseUrl() else settingsStore.setApiBaseUrl(normalized)
        cloudApiHttpClient = nextClient
        _catalogRepository.value = next
        runCatching { oldClient.close() }
        Result.success(normalized)
    }

    // The DB emits the removal before the provider finishes choosing a new primary and
    // evicting the old sandbox. Keep the local cleanup owned by the app, even if its row leaves.
    internal suspend fun deleteMusicSource(id: String) = appScope.async {
        withContext(NonCancellable) {
            lxScriptProvider.deleteScript(id)
            audioResolutionPipeline.notifyConfigChanged()
        }
    }.await()

    fun isShutdown(): Boolean = shutdownOnce.get()

    /**
     * Strict 8-step acyclic deterministic shutdown. Must be called off AWT EDT.
     */
    fun shutdown() {
        if (!shutdownOnce.compareAndSet(false, true)) return

        // 1. Stop accepting work, cancel active offline downloads & drain appScope with bounded wait
        musicController.savePositionSnapshot()
        appJob.cancel()
        runBlocking {
            withTimeoutOrNull(1_000L) {
                appJob.join()
            }
        }

        // 2. Stop and deadlock-free release dual-instance players
        runCatching { videoPlayer.stop() }
        runCatching { videoPlayer.release() }
        runCatching { audioPlayer.stop() }
        runCatching { audioPlayer.release() }

        // 3. Clear and release OS system media session (bounded non-EDT flush <= 100ms)
        ports.systemMediaSession?.let { session ->
            runCatching { session.setCommandHandler(null) }
            runCatching { session.clear(flushTimeoutMs = 100L) }
            runCatching { session.release() }
        }

        // 4. Stop NIO local media proxy
        runCatching { localMediaProxy.close() }

        // 5. Close QuickJS sandbox
        if (sandboxInitialized) runCatching { jsSandbox.close() }

        // 6. Shutdown both domain Coil 3 ImageLoaders (releases Okio journal handles)
        runCatching { storageManager.shutdownImageLoaders() }

        // 7. WAL checkpoint (TRUNCATE) & close single SQLite database
        runCatching { queueStore.flush() }
        runCatching { keyValueStore.flush() }
        runCatching { database.close() }

        // 8. Close all remaining HttpClients and optional platform ports
        reloadLock.withLock {
            runCatching { cloudApiHttpClient.close() }
        }
        if (ownsMusicHttpClient) {
            runCatching { musicCatalogHttpClient.close() }
            runCatching { musicCookieFreeClient.close() }
        }
        runCatching { ruleEngine.close() }
        runCatching { animeOfflineManager?.close() }
        runCatching { coilOkHttpClient.dispatcher.executorService.shutdown() }
        runCatching { coilOkHttpClient.connectionPool.evictAll() }
        runCatching { ports.webViewSniffer?.close() }
        runCatching { ports.tray?.release() }
        runCatching { ports.singleInstance?.release() }
        runCatching { appScope.cancel() }
    }

    override fun close() = shutdown()
}
