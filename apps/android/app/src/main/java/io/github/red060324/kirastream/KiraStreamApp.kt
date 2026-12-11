package io.github.red060324.kirastream

import android.app.Application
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

class AppContainer(apiBaseUrl: String) {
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
        CatalogRepositoryImpl(catalogApi)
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
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(BuildConfig.API_BASE_URL)
    }
}
