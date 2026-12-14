package io.github.red060324.kirastream

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.ui.navigation.KiraNavGraph
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as KiraStreamApp
        setContent {
            val appContainer by app.containerFlow.collectAsStateWithLifecycle()
            KiraStreamTheme {
                KiraNavGraph(
                    apiBaseUrl = appContainer.apiBaseUrl,
                    catalogRepository = appContainer.catalogRepository,
                    danmakuRepository = appContainer.danmakuRepository,
                    syncRepository = appContainer.syncRepository,
                    aiRepository = appContainer.aiRepository,
                    settingsStore = app.settingsStore,
                    ruleStore = app.ruleStore,
                    ruleEngine = app.ruleEngine,
                    onApiBaseUrlChanged = { app.reloadContainer() },
                )
            }
        }
    }
}
