package io.github.red060324.kirastream

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.local.SharedPreferencesKeyValueStore
import io.github.red060324.kirastream.data.local.createAndroidCatalogTtlCache
import io.github.red060324.kirastream.data.local.createAndroidLocalLibraryStore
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
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile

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

class KiraStreamApp : Application(), SingletonImageLoader.Factory {
    lateinit var settingsStore: DeviceSettingsStore
        private set

    lateinit var ruleStore: KazumiRuleStore
        private set

    lateinit var libraryStore: LocalLibraryStore
        private set

    lateinit var catalogTtlCache: CatalogTtlCache
        private set

    val ruleEngine: KazumiRuleEngine by lazy { KazumiRuleEngine(cookieStore = WebViewCookieJar()) }

    val appUpdater: AppUpdater by lazy { AppUpdater() }

    private lateinit var _containerFlow: MutableStateFlow<AppContainer>
    val containerFlow: StateFlow<AppContainer>
        get() = _containerFlow.asStateFlow()

    val container: AppContainer
        get() = _containerFlow.value

    override fun onCreate() {
        super.onCreate()
        settingsStore = DeviceSettingsStore(
            prefs = SharedPreferencesKeyValueStore(this),
            defaultApiBaseUrl = BuildConfig.API_BASE_URL,
        )
        ruleStore = KazumiRuleStore(AndroidRuleSnapshotStorage(this))
        libraryStore = createAndroidLocalLibraryStore(this)
        catalogTtlCache = createAndroidCatalogTtlCache(this)
        _containerFlow = MutableStateFlow(AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache))
    }

    fun reloadContainer() {
        val previous = _containerFlow.value
        _containerFlow.value = AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache)
        previous.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val imageDispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        }
        val imageHttpClient = OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .eventListenerFactory { io.github.red060324.kirastream.data.remote.HttpTiming("封面") }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(CoverFallbackInterceptor(apiBaseUrlProvider = { settingsStore.getApiBaseUrl() }))
            .build()

        return ImageLoader.Builder(context)
            .eventListenerFactory { io.github.red060324.kirastream.data.remote.PosterTiming() }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { imageHttpClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "kira_image_cache").toOkioPath())
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(6))
            .crossfade(200)
            .build()
    }
}
