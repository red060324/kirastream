package io.github.red060324.kirastream

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.ui.navigation.KiraNavGraph
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingWatchRoomFlow = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        extractWatchRoomFromIntent(intent)

        val app = application as KiraStreamApp
        setContent {
            val appContainer by app.containerFlow.collectAsStateWithLifecycle()
            val settings by app.settingsStore.settingsFlow.collectAsStateWithLifecycle()
            val pendingRoomCode by pendingWatchRoomFlow.collectAsStateWithLifecycle()
            KiraStreamTheme(
                themeMode = settings.themeMode,
                themeSeed = settings.themeSeed,
                dynamicColor = settings.useDynamicColor,
                pureBlack = settings.pureBlackDarkTheme,
            ) {
                KiraNavGraph(
                    apiBaseUrl = appContainer.apiBaseUrl,
                    catalogRepository = appContainer.catalogRepository,
                    danmakuRepository = appContainer.danmakuRepository,
                    syncRepository = appContainer.syncRepository,
                    aiRepository = appContainer.aiRepository,
                    settingsStore = app.settingsStore,
                    ruleStore = app.ruleStore,
                    libraryStore = app.libraryStore,
                    catalogTtlCache = app.catalogTtlCache,
                    ruleEngine = app.ruleEngine,
                    appUpdater = app.appUpdater,
                    pendingWatchRoomCode = pendingRoomCode,
                    onConsumeWatchRoomCode = { pendingWatchRoomFlow.value = null },
                    onApiBaseUrlChanged = { app.reloadContainer() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractWatchRoomFromIntent(intent)
    }

    private fun extractWatchRoomFromIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme.equals("kirastream", ignoreCase = true) &&
            uri.host.equals("watch", ignoreCase = true)
        ) {
            val room = uri.getQueryParameter("room")?.trim()?.uppercase()
            if (!room.isNullOrEmpty()) {
                pendingWatchRoomFlow.value = room
            }
        }
    }
}
