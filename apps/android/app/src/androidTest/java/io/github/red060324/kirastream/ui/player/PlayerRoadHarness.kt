package io.github.red060324.kirastream.ui.player

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.MainActivity
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import java.io.File

abstract class PlayerRoadHarness {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    internal val fixture = RoadFixture()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val activity get() = ui.activity
    val app get() = activity.application as KiraStreamApp
    val timings = FeatureTimings()
    private val historyFile by lazy { File(app.cacheDir, "road-${System.nanoTime()}.json") }
    val history by lazy { LocalLibraryStore(historyFile.toOkioPath()) }
    private var mounted by mutableStateOf(false)
    private var peerPayload by mutableStateOf<PlaybackLaunchPayload?>(null)
    val players get() = (activity.window.decorView as ViewGroup).descendants
        .filterIsInstance<PlayerView>().mapNotNull { it.player as? ExoPlayer }.toList()
    val player get() = players.first()

    fun joinPeer() {
        main {
            peerPayload = PlaybackLaunchPayload(
                bgmId = 42, episodeId = 4205, streamUrl = "${fixture.url}peer/5.mp4",
                title = "同伴", watchRoomCode = "ABCDEF",
            )
        }
    }

    fun show(payload: PlaybackLaunchPayload = fixture.launch(), auto: Boolean = true) {
        val measurement = timings.begin(Feature.VIDEO)
        val source = fixture.source(AndroidPlayerSource(activity, app, payload, true, null))
        ui.runOnUiThread {
            mounted = true
            activity.setContent {
                KiraStreamTheme {
                    if (mounted) Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) {
                            PlayerScreen(
                                payload = payload, startMeasurement = measurement, apiBaseUrl = fixture.url,
                                profileId = "local", danmakuRepository = fixture, syncRepository = fixture,
                                libraryStore = history, autoPlayNext = auto, source = source, onBack = { mounted = false },
                            )
                        }
                        peerPayload?.let { other ->
                            // Render both screens. Keep the host's tap targets unambiguous to Compose tests.
                            Box(Modifier.weight(0.6f).clearAndSetSemantics {}) {
                                PlayerScreen(
                                    payload = other, apiBaseUrl = fixture.url, profileId = "other",
                                    danmakuRepository = fixture, syncRepository = fixture, onBack = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        await("first lookup") { fixture.lookups.isNotEmpty() }
    }

    fun unmount() {
        ui.runOnUiThread { mounted = false }
        ui.waitForIdle()
    }

    @After fun tearDown() {
        try {
            unmount()
        } finally {
            fixture.close()
            historyFile.delete()
        }
    }

    fun await(label: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) {
                capture("failure")
                error("$label timed out, resolves=${fixture.resolves}, http=${fixture.requests}, online=${fixture.online}")
            }
            ui.mainClock.advanceTimeBy(48)
            SystemClock.sleep(45)
        }
    }

    fun <T> main(action: () -> T): T = ui.runOnUiThread(action)
    fun ready(id: String) {
        await("ready $id") {
            fixture.resolves.lastOrNull() == id && main {
                player.playbackState == Player.STATE_READY && player.currentPosition > 100 &&
                    player.currentMediaItem?.localConfiguration?.uri?.path?.startsWith("/$id/") == true
            }
        }
    }

    fun hasText(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    fun hasIcon(text: String) = ui.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    fun text(value: String) = ui.onNodeWithText(value)
    fun icon(value: String) = ui.onNodeWithContentDescription(value)
    fun tap(value: String) = text(value).performClick()
    fun switchTo(target: Int = 1, size: Int = fixture.b.size) {
        icon("切换线路").performClick()
        tap("线路 ${target + 1} · $size 集")
    }
    fun back() = instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
    fun landscape() = main { activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    fun controls() {
        if (!hasIcon("下一集")) {
            ui.onNode(hasClickAction() and SemanticsMatcher("toggle") {
                it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }
                    ?.label == "切换播放控件"
            }).performClick()
        }
    }

    fun full() {
        controls()
        icon("全屏").performClick()
        await("landscape") { landscape() }
    }

    fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("roadCapture") != "true") return
        if (name != "failure" && !main { activity.isInPictureInPictureMode }) {
            // Wait for the counter refresh and the next SurfaceFlinger frame. An assertion
            // on Compose semantics alone can pass before the new screen is presented.
            ui.mainClock.advanceTimeBy(290)
            ui.waitForIdle()
            instrumentation.waitForIdleSync()
            SystemClock.sleep(100)
        }
        val folder = File(app.filesDir, "road-checks").apply { mkdirs() }
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(folder, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }
}
