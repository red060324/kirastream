package io.github.red060324.kirastream

import android.app.Application
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.room.Room
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.MediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.local.SharedPreferencesKeyValueStore
import io.github.red060324.kirastream.data.local.createAndroidLocalLibraryStore
import io.github.red060324.kirastream.data.offline.AnimeOfflineManager
import io.github.red060324.kirastream.data.offline.KiraAnimeDownloadService
import io.github.red060324.kirastream.data.offline.KiraAnimeDownloaderFactory
import io.github.red060324.kirastream.data.offline.KiraLocalDatabase
import io.github.red060324.kirastream.data.offline.RealMedia3DownloadGateway
import io.github.red060324.kirastream.data.offline.RoomOfflineDownloadStore
import io.github.red060324.kirastream.data.offline.SniffPriorityCoordinator
import io.github.red060324.kirastream.data.remote.AiApi
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.CoverFallbackInterceptor
import io.github.red060324.kirastream.data.remote.DanmakuApi
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.repository.AiRepositoryImpl
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.data.repository.DanmakuRepositoryImpl
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.data.rule.AndroidRuleSnapshotStorage
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.WebViewCookieJar
import io.github.red060324.kirastream.data.rule.WebViewStreamSniffer
import io.github.red060324.kirastream.data.storage.AndroidDomainStorageManager
import io.github.red060324.kirastream.data.storage.DomainStorageBinding
import io.github.red060324.kirastream.data.storage.DomainStoragePaths
import io.github.red060324.kirastream.data.storage.DynamicLruCacheEvictor
import io.github.red060324.kirastream.data.storage.LegacyCacheCleaner
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.player.KiraMediaCache
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile

/**
 * Rebuildable network container bound strictly to the active [apiBaseUrl].
 * Process-level single-lock storage, caches, Room DB, and ImageLoaders live in [KiraStreamApp]
 * so [KiraStreamApp.reloadContainer] closes ONLY the old Ktor [HttpClient].
 */
class AppContainer(
    val apiBaseUrl: String,
    val ttlCache: CatalogTtlCache? = null,
    val deviceName: String = defaultAndroidDeviceName(),
    private val httpClientFactory: () -> HttpClient = {
        createPlatformHttpClient(connectTimeoutMs = 10_000L, socketTimeoutMs = 15_000L)
    },
) {
    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var initializedClient: HttpClient? = null

    private val sharedHttpClient: HttpClient by lazy {
        httpClientFactory().also { initializedClient = it }
    }

    private val catalogApi: CatalogApi by lazy {
        CatalogApi.create(apiBaseUrl, sharedHttpClient)
    }
    private val danmakuApi: DanmakuApi by lazy {
        DanmakuApi.create(apiBaseUrl, sharedHttpClient)
    }
    private val syncApi: SyncApi by lazy {
        SyncApi.create(apiBaseUrl, sharedHttpClient)
    }
    private val aiApi: AiApi by lazy {
        AiApi.create(apiBaseUrl, sharedHttpClient)
    }

    val catalogRepository: CatalogRepository by lazy {
        CatalogRepositoryImpl(catalogApi, ttlCache)
    }

    val danmakuRepository: DanmakuRepository by lazy {
        DanmakuRepositoryImpl(danmakuApi)
    }

    val syncRepository: SyncRepository by lazy {
        SyncRepositoryImpl(syncApi, deviceName = deviceName)
    }

    val aiRepository: AiRepository by lazy {
        AiRepositoryImpl(aiApi)
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { initializedClient?.close() }
        initializedClient = null
    }

    companion object {
        fun defaultAndroidDeviceName(): String =
            "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" }
    }
}

@OptIn(UnstableApi::class)
class KiraStreamApp : Application(), SingletonImageLoader.Factory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var keyValueStore: KeyValueStore
        private set

    lateinit var settingsStore: DeviceSettingsStore
        private set

    lateinit var ruleStore: KazumiRuleStore
        private set

    lateinit var libraryStore: LocalLibraryStore
        private set

    lateinit var storagePaths: DomainStoragePaths
        private set

    lateinit var catalogTtlCache: CatalogTtlCache
        private set

    val mediaFocusCoordinator: MediaFocusCoordinator = InMemoryMediaFocusCoordinator()

    val sniffPriorityCoordinator: SniffPriorityCoordinator = SniffPriorityCoordinator()

    val ruleEngine: KazumiRuleEngine by lazy { KazumiRuleEngine(cookieStore = WebViewCookieJar()) }

    val appUpdater: AppUpdater by lazy { AppUpdater() }

    /**
     * Process-level single-lock Media3 SQLite database provider shared across
     * [onlineAnimeCache], [offlineAnimeCache], and [DefaultDownloadIndex].
     */
    val standaloneDatabaseProvider: StandaloneDatabaseProvider by lazy {
        StandaloneDatabaseProvider(applicationContext)
    }

    val onlineAnimeCacheEvictor: DynamicLruCacheEvictor by lazy {
        val savedMb = keyValueStore.getInt(
            StreamCacheQuotaPresets.preferenceKey(AnimeDomainId),
            (StreamCacheQuotaPresets.DEFAULT_BYTES / (1024L * 1024L)).toInt(),
        )
        DynamicLruCacheEvictor(StreamCacheQuotaPresets.clampToValidBytes(savedMb.toLong() * 1024L * 1024L))
    }

    val onlineAnimeCache: SimpleCache by lazy {
        val dir = storagePaths.streamCacheDir(AnimeDomainId).apply { mkdirs() }
        SimpleCache(dir, onlineAnimeCacheEvictor, standaloneDatabaseProvider)
    }

    val offlineAnimeCache: SimpleCache by lazy {
        val dir = storagePaths.offlineDir(AnimeDomainId).apply { mkdirs() }
        SimpleCache(dir, NoOpCacheEvictor(), standaloneDatabaseProvider)
    }

    val localDatabase: KiraLocalDatabase by lazy {
        Room.databaseBuilder(
            applicationContext,
            KiraLocalDatabase::class.java,
            KiraLocalDatabase.DB_NAME,
        ).build()
    }

    val offlineDownloadStore: OfflineDownloadStore by lazy {
        RoomOfflineDownloadStore(localDatabase.offlineDownloadDao())
    }

    private val downloadExecutor by lazy { Executors.newFixedThreadPool(2) }

    val animeDownloadManager: DownloadManager by lazy {
        val index = DefaultDownloadIndex(standaloneDatabaseProvider)
        val factory = KiraAnimeDownloaderFactory(
            context = applicationContext,
            offlineCache = offlineAnimeCache,
            okHttpClient = KiraMediaCache.mediaOkHttpClient,
            executor = downloadExecutor,
        )
        DownloadManager(applicationContext, index, factory).apply {
            maxParallelDownloads = 2
            addListener(
                object : DownloadManager.Listener {
                    override fun onDownloadChanged(
                        downloadManager: DownloadManager,
                        download: Download,
                        finalException: Exception?,
                    ) {
                        animeOfflineManager.onDownloadChanged(download)
                    }

                    override fun onDownloadRemoved(
                        downloadManager: DownloadManager,
                        download: Download,
                    ) {
                        animeOfflineManager.onDownloadRemoved(download.request.id)
                    }
                },
            )
        }
    }

    val animeOfflineManager: AnimeOfflineManager by lazy {
        AnimeOfflineManager(
            store = offlineDownloadStore,
            manifestsDir = storagePaths.offlineManifestsDir(AnimeDomainId),
            sniffCoordinator = sniffPriorityCoordinator,
            sniffResolver = { req ->
                WebViewStreamSniffer.sniff(
                    context = applicationContext,
                    episodePageUrl = req.episodePageUrl,
                    rule = req.rule,
                    adBlockerEnabled = settingsStore.isAdBlockerEnabled(),
                    ruleEngine = ruleEngine,
                )
            },
            gateway = RealMedia3DownloadGateway { animeDownloadManager },
            onStartService = { KiraAnimeDownloadService.startSafely(applicationContext) },
            scope = appScope,
        )
    }

    val sharedImageMemoryCache: MemoryCache by lazy {
        MemoryCache.Builder()
            .maxSizePercent(applicationContext, 0.25)
            .build()
    }

    private val sharedImageHttpClient: OkHttpClient by lazy {
        val imageDispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .eventListenerFactory { io.github.red060324.kirastream.data.remote.HttpTiming("封面") }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(CoverFallbackInterceptor(apiBaseUrlProvider = { settingsStore.getApiBaseUrl() }))
            .build()
    }

    val animeImageLoader: ImageLoader by lazy {
        buildDomainImageLoader(AnimeDomainId, AnimeStorageRegistration.defaultCoverLimitBytes)
    }

    val musicImageLoader: ImageLoader by lazy {
        buildDomainImageLoader(MUSIC_DOMAIN_ID, StorageDomainRegistration.DEFAULT_COVER_LIMIT_BYTES)
    }

    val storageRegistrations: List<StorageDomainRegistration> = listOf(
        AnimeStorageRegistration,
        StorageDomainRegistration(
            domainId = MUSIC_DOMAIN_ID,
            displayName = "音乐",
        ),
    )

    val domainStorageManager: AndroidDomainStorageManager by lazy {
        AndroidDomainStorageManager(
            paths = storagePaths,
            prefs = keyValueStore,
            offlineStore = offlineDownloadStore,
            bindings = linkedMapOf(
                AnimeDomainId to DomainStorageBinding(
                    registration = AnimeStorageRegistration,
                    streamCache = onlineAnimeCache,
                    streamEvictor = onlineAnimeCacheEvictor,
                    catalogTtlCache = catalogTtlCache,
                    imageLoader = animeImageLoader,
                    offlineEngine = animeOfflineManager,
                ),
                MUSIC_DOMAIN_ID to DomainStorageBinding(
                    registration = storageRegistrations[1],
                    streamCache = null,
                    streamEvictor = null,
                    catalogTtlCache = null,
                    imageLoader = musicImageLoader,
                    offlineEngine = null, // M1: music offline engine arrives in M2
                ),
            ),
        )
    }

    private lateinit var _containerFlow: MutableStateFlow<AppContainer>
    val containerFlow: StateFlow<AppContainer>
        get() = _containerFlow.asStateFlow()

    val container: AppContainer
        get() = _containerFlow.value

    override fun onCreate() {
        super.onCreate()
        keyValueStore = SharedPreferencesKeyValueStore(this)
        settingsStore = DeviceSettingsStore(
            prefs = keyValueStore,
            defaultApiBaseUrl = BuildConfig.API_BASE_URL,
        )
        ruleStore = KazumiRuleStore(AndroidRuleSnapshotStorage(this))
        libraryStore = createAndroidLocalLibraryStore(this)
        storagePaths = DomainStoragePaths(filesDir = filesDir, cacheDir = cacheDir)
        catalogTtlCache = CatalogTtlCache(storagePaths.catalogTtlDir(AnimeDomainId).toOkioPath())
        _containerFlow = MutableStateFlow(AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache))

        appScope.launch {
            LegacyCacheCleaner.cleanOnceIfNeeded(cacheDir = cacheDir, prefs = keyValueStore)
            // Warm heavy disk-backed facilities off the main thread so first navigation never janks.
            runCatching { animeImageLoader }
        }
    }

    fun reloadContainer() {
        val previous = _containerFlow.value
        _containerFlow.value = AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache)
        previous.close()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = animeImageLoader

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun buildDomainImageLoader(
        domainId: DomainId,
        maxDiskBytes: Long,
    ): ImageLoader {
        val coversDir: File = storagePaths.coversCacheDir(domainId).apply { mkdirs() }
        return ImageLoader.Builder(applicationContext)
            .eventListenerFactory { io.github.red060324.kirastream.data.remote.PosterTiming() }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { sharedImageHttpClient }))
            }
            .memoryCache { sharedImageMemoryCache }
            .diskCache {
                DiskCache.Builder()
                    .directory(coversDir.toOkioPath())
                    .maxSizeBytes(maxDiskBytes)
                    .build()
            }
            .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(6))
            .crossfade(200)
            .build()
    }

    companion object {
        val MUSIC_DOMAIN_ID: DomainId = DomainId("music")
    }
}
