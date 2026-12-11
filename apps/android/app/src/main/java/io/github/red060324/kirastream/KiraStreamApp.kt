package io.github.red060324.kirastream

import android.app.Application
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.repository.CatalogRepositoryImpl
import io.github.red060324.kirastream.domain.repository.CatalogRepository

class AppContainer(apiBaseUrl: String) {
    private val catalogApi: CatalogApi by lazy {
        CatalogApi.create(apiBaseUrl)
    }

    val catalogRepository: CatalogRepository by lazy {
        CatalogRepositoryImpl(catalogApi)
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
