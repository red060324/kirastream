package io.github.red060324.kirastream

import android.app.Application
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

class KiraStreamApp : Application() {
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
}
