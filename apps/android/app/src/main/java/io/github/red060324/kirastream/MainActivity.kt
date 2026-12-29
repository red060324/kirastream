package io.github.red060324.kirastream

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.music.KiraMusicService
import io.github.red060324.kirastream.diagnostics.ActivityStart
import io.github.red060324.kirastream.ui.navigation.KiraNavGraph
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingWatchRoomFlow = MutableStateFlow<String?>(null)
    private val pendingMusicRestoreSeqFlow = MutableStateFlow(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        val startedMs = android.os.SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        val app = application as KiraStreamApp
        val start = ActivityStart(
            startedMs,
            launcher = intent?.action == Intent.ACTION_MAIN && intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true &&
                pendingMusicRestoreSeqFlow.value == 0L && pendingWatchRoomFlow.value == null,
            restored = savedInstanceState != null,
        )
        setContent {
            val appContainer by app.containerFlow.collectAsStateWithLifecycle()
            val settings by app.settingsStore.settingsFlow.collectAsStateWithLifecycle()
            val pendingRoomCode by pendingWatchRoomFlow.collectAsStateWithLifecycle()
            val pendingMusicRestoreSeq by pendingMusicRestoreSeqFlow.collectAsStateWithLifecycle()
            KiraStreamTheme(
                themeMode = settings.themeMode,
                themeSeed = settings.themeSeed,
                dynamicColor = settings.useDynamicColor,
                pureBlack = settings.pureBlackDarkTheme,
            ) {
                KiraNavGraph(
                    activityStart = start,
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
                    pendingMusicRestoreSeq = pendingMusicRestoreSeq,
                    onConsumeMusicRestore = { pendingMusicRestoreSeqFlow.value = 0L },
                    onApiBaseUrlChanged = { app.reloadContainer() },
                )
            }
        }
    }

    override fun onStop() {
        (application as KiraStreamApp).musicPlaybackController.savePosition()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(KiraMusicService.EXTRA_RESTORE_MUSIC_PLAYER, false) ||
            intent.action == KiraMusicService.ACTION_RESTORE_MUSIC_PLAYER
        ) {
            pendingMusicRestoreSeqFlow.value = System.nanoTime()
            intent.removeExtra(KiraMusicService.EXTRA_RESTORE_MUSIC_PLAYER)
        }
        val uri = intent.data ?: return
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
