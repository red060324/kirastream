package io.github.red060324.kirastream

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.remote.CoverFallbackInterceptor
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.data.remote.AiApi
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.DanmakuApi
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.repository.AiRepositoryImpl
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.data.repository.DanmakuRepositoryImpl
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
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

class AppContainer(
    val apiBaseUrl: String,
    val ttlCache: CatalogTtlCache? = null,
) {
    private val catalogApi: CatalogApi by lazy {
        CatalogApi.create(apiBaseUrl)
    }
    private val danmakuApi: DanmakuApi by lazy {
        DanmakuApi.create(apiBaseUrl)
    }
    private val syncApi: SyncApi by lazy {
        SyncApi.create(apiBaseUrl)
    }
    private val aiApi: AiApi by lazy {
        AiApi.create(apiBaseUrl)
    }

    val catalogRepository: CatalogRepository by lazy {
        CatalogRepositoryImpl(catalogApi, ttlCache)
    }

    val danmakuRepository: DanmakuRepository by lazy {
        DanmakuRepositoryImpl(danmakuApi)
    }

    val syncRepository: SyncRepository by lazy {
        SyncRepositoryImpl(syncApi)
    }

    val aiRepository: AiRepository by lazy {
        AiRepositoryImpl(aiApi)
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

    val ruleEngine: KazumiRuleEngine by lazy { KazumiRuleEngine() }

    val appUpdater: AppUpdater by lazy { AppUpdater() }

    private lateinit var _containerFlow: MutableStateFlow<AppContainer>
    val containerFlow: StateFlow<AppContainer>
        get() = _containerFlow.asStateFlow()

    val container: AppContainer
        get() = _containerFlow.value

    override fun onCreate() {
        super.onCreate()
        settingsStore = DeviceSettingsStore(this)
        ruleStore = KazumiRuleStore(this)
        libraryStore = LocalLibraryStore(this)
        catalogTtlCache = CatalogTtlCache(this)
        _containerFlow = MutableStateFlow(AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache))
    }

    fun reloadContainer() {
        _containerFlow.value = AppContainer(settingsStore.getApiBaseUrl(), catalogTtlCache)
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
