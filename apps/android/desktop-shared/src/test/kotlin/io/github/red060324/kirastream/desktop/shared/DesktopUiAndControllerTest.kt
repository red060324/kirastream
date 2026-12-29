package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopAppDirsPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopAudioPlayerPort
import io.github.red060324.kirastream.desktop.shared.port.DesktopNativeMediaHost
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlayerSnapshot
import io.github.red060324.kirastream.desktop.shared.port.DesktopRemoteCommand
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoFrame
import io.github.red060324.kirastream.desktop.shared.port.DesktopVideoPlayerPort
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellApp
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellNavigationState
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopUiAndControllerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeAudioPlayer : DesktopAudioPlayerPort {
        override val state = MutableStateFlow(DesktopPlayerSnapshot())
        val loadedUrls = CopyOnWriteArrayList<String>()
        var released = false
        override fun load(url: String, autoPlay: Boolean) {
            loadedUrls += url
            state.value = state.value.copy(
                state = if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED,
                durationMs = 180_000L,
                positionMs = 1_000L,
                errorMessage = null,
            )
        }
        override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
        override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
        override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
        override fun stop() { state.value = DesktopPlayerSnapshot() }
        override fun release() { released = true; stop() }
    }

    private class FakeVideoPlayer : DesktopVideoPlayerPort {
        override val state = MutableStateFlow(DesktopPlayerSnapshot())
        override val currentFrame: StateFlow<DesktopVideoFrame?> = MutableStateFlow(null)
        val loadedUrls = CopyOnWriteArrayList<String>()
        var released = false
        override fun load(url: String, autoPlay: Boolean) {
            loadedUrls += url
            state.value = state.value.copy(
                state = if (autoPlay) DesktopPlaybackState.PLAYING else DesktopPlaybackState.PAUSED,
                durationMs = 1_440_000L,
                positionMs = 2_000L,
                videoWidth = 1280,
                videoHeight = 720,
                errorMessage = null,
            )
        }
        override fun play() { state.value = state.value.copy(state = DesktopPlaybackState.PLAYING) }
        override fun pause() { state.value = state.value.copy(state = DesktopPlaybackState.PAUSED) }
        override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { state.value = state.value.copy(volume = volume) }
        override fun setPlaybackRate(rate: Float) { state.value = state.value.copy(playbackRate = rate) }
        override fun stop() { state.value = DesktopPlayerSnapshot() }
        override fun release() { released = true; stop() }
    }

    private class FakeJsSandbox(
        private val delayByTrackId: Map<String, Long> = emptyMap(),
    ) : JsSandboxPort {
        val resolveCalls = AtomicInteger(0)
        var closed = false
        override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
            if (!rawScript.contains("valid_lx")) {
                throw IllegalArgumentException("畸形脚本缺少有效头信息")
            }
            return LxScriptValidationResult(
                metadata = LxScriptMetadata(name = "Local Test Script", version = "1.0.0"),
                supportedSources = listOf(
                    LxPlatformCapability("wy", listOf(AudioQuality.Q320K, AudioQuality.Q128K)),
                    LxPlatformCapability("tx", listOf(AudioQuality.Q320K)),
                ),
            )
        }

        override suspend fun resolveMusicUrl(
            script: LxScriptRecord,
            track: AudioTrack,
            quality: AudioQuality,
        ): ResolvedAudioStream {
            resolveCalls.incrementAndGet()
            delayByTrackId[track.key.trackId]?.let { delay(it) }
            return ResolvedAudioStream(
                url = "https://93.184.216.34/${track.key.trackId}.mp3",
                quality = quality,
            )
        }

        override suspend fun evictScript(scriptId: String) = Unit
        override fun close() { closed = true }
    }

    private fun createTestContainer(
        root: Path,
        apiBaseHits: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        failWy: Boolean = false,
        sandbox: FakeJsSandbox = FakeJsSandbox(),
        audioPlayer: FakeAudioPlayer = FakeAudioPlayer(),
        videoPlayer: FakeVideoPlayer = FakeVideoPlayer(),
    ): DesktopAppContainer {
        val dirs = object : DesktopAppDirsPort {
            override val appDataRoot: Path = root.resolve("Application Support").resolve("KiraStream")
            override val cacheRoot: Path = root.resolve("Caches").resolve("KiraStream")
        }
        val dummyHost = object : DesktopNativeMediaHost {
            override val libmpvPath: Path = root.resolve("unused")
            override fun ensureCLocale() = Unit
        }
        val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

        val apiFactory: () -> HttpClient = {
            HttpClient(
                MockEngine { req ->
                    apiBaseHits += "${req.url.protocol.name}://${req.url.host}:${req.url.port}${req.url.encodedPath}"
                    when {
                        req.url.encodedPath.endsWith("/catalog/calendar") -> respond(
                            content = """{"days":[{"weekday":1,"weekdayCn":"星期一","items":[{"bgmId":101,"title":"Frieren","titleCn":"葬送的芙莉莲","coverUrl":"","airWeekday":1,"airDate":"2023-09-29","rating":9.1,"ratingCount":5000,"rank":1}]}]}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                        req.url.encodedPath.endsWith("/catalog/search") -> respond(
                            content = """{"items":[{"bgmId":101,"title":"Frieren","titleCn":"葬送的芙莉莲","coverUrl":"","airWeekday":1,"airDate":"2023-09-29","rating":9.1,"ratingCount":5000,"rank":1}]}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                        req.url.encodedPath.endsWith("/catalog/animes/101") -> respond(
                            content = """{"anime":{"bgmId":101,"title":"Frieren","titleCn":"葬送的芙莉莲","coverUrl":"","airWeekday":1,"airDate":"2023-09-29","rating":9.1,"ratingCount":5000,"rank":1},"summary":"奇幻旅程","tags":["奇幻","治愈"],"episodes":[{"bgmEpId":1,"epNumber":1.0,"title":"EP1","titleCn":"冒险的终点","airDate":"2023-09-29","duration":"24m"}],"officialSites":[],"demoStreamUrl":""}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                        else -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound, jsonHeaders)
                    }
                },
            ) {
                install(HttpTimeout)
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }
        }

        val musicHttp = HttpClient(
            MockEngine { req ->
                val host = req.url.host.lowercase()
                if (failWy && host.contains("163.com")) {
                    respond("Internal Server Error", HttpStatusCode.InternalServerError)
                } else if (host.contains("163.com")) {
                    // WY discover / search stub
                    respond(
                        content = """{"code":200,"playlists":[{"id":1,"name":"网易精选","creator":{"nickname":"Kira"},"coverImgUrl":"","trackCount":10}],"result":{"songs":[{"id":555,"name":"勇者","ar":[{"name":"YOASOBI"}],"al":{"name":"勇者","picUrl":""},"dt":195000},{"id":556,"name":"晴る","ar":[{"name":"ヨルシカ"}],"al":{"name":"晴る","picUrl":""},"dt":210000}]}}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders,
                    )
                } else {
                    respond(
                        content = """{"code":0,"playlist":{"code":0,"data":{"v_playlist":[{"tid":"txpl1","title":"QQ精选","cover_url_medium":"","creator_info":{"nick":"QQ"},"access_num":1000,"song_num":20}]}}}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders,
                    )
                }
            },
        ) {
            install(HttpTimeout)
        }

        return DesktopAppContainer(
            ports = DesktopPlatformPorts(
                appDirs = dirs,
                nativeMediaHost = dummyHost,
                systemMediaSession = null,
                tray = null,
                singleInstance = null,
                webViewSniffer = null,
            ),
            apiHttpClientFactory = apiFactory,
            musicHttpClientOverride = musicHttp,
            audioPlayerOverride = audioPlayer,
            videoPlayerOverride = videoPlayer,
            jsSandboxOverride = sandbox,
        )
    }

    @Test
    fun `V-1b four tabs now include source configuration and playlists but exclude Phase 2B`() {
        val root = Files.createTempDirectory("kira-ui-test-")
        val apiHits = CopyOnWriteArrayList<String>()
        val audio = FakeAudioPlayer()
        val video = FakeVideoPlayer()
        val container = createTestContainer(root, apiBaseHits = apiHits, audioPlayer = audio, videoPlayer = video)
        val nav = DesktopShellNavigationState()
        try {
            composeRule.setContent {
                DesktopShellApp(container = container, navState = nav)
            }
            composeRule.waitForIdle()

            // Only Phase 2B remains deferred. Source setup and creation now have dedicated routes.
            composeRule.onNodeWithTag("nav_tab_anime").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_tab_music").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_tab_library").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_tab_settings").assertIsDisplayed()
            fun assertPhase2BAbsent() {
                for (label in listOf("弹幕", "WKWebView", "番剧离线", "离线番剧", "WatchParty", "托盘")) {
                    assertEquals(label, 0, composeRule.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().size)
                }
            }
            assertPhase2BAbsent()

            // Select fixture Monday explicitly. The default follows the machine's local weekday.
            composeRule.onNodeWithTag("anime_day_${java.time.LocalDate.now().dayOfWeek.value}").assertIsSelected()
            composeRule.onNodeWithTag("anime_day_1").performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("葬送的芙莉莲").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("anime_item_101").performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("奇幻旅程").fetchSemanticsNodes().isNotEmpty()
            }

            val validRuleJson = """{"name":"NonWebViewRule","baseURL":"https://93.184.216.34","useWebview":false,"searchURL":"https://93.184.216.34/s?q=@keyword","searchList":"//div[@class='item']","searchName":"//a/text()","searchResult":"//a/@href","chapterRoads":"//ul","chapterResult":"//li/a/@href"}"""
            composeRule.onNodeWithTag("anime_rule_json_input").performScrollTo().performTextReplacement(validRuleJson)
            composeRule.onNodeWithTag("anime_rule_import_button").performScrollTo().performClick()
            composeRule.waitUntil(1_500) {
                composeRule.onAllNodesWithText("已导入规则：NonWebViewRule").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("anime_rule_remove_NonWebViewRule").performScrollTo().performClick()
            composeRule.waitUntil(1_500) {
                composeRule.onAllNodesWithText("已移除规则：NonWebViewRule").fetchSemanticsNodes().isNotEmpty()
            }

            // Music tab: import/activate single script, verify mini bar + download trigger + remove script
            composeRule.onNodeWithTag("nav_tab_music").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("music_open_sources").performClick()
            composeRule.onNodeWithText("推荐仓库").assertExists()
            composeRule.onNodeWithTag("import_TEXT_PASTE").performScrollTo().performClick()
            composeRule.onNodeWithTag("music_script_input").performScrollTo().performTextReplacement("// valid_lx script")
            composeRule.onNodeWithTag("music_script_import_button").performScrollTo().performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("已导入并激活：Local Test Script").fetchSemanticsNodes().isNotEmpty()
            }

            assertPhase2BAbsent()
            composeRule.onNodeWithTag("page_back").performClick()
            // Play a 2-track queue and verify mini bar prev/next + bottom bar download button
            val tracks = listOf(
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "555"), "勇者", "YOASOBI"),
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "556"), "晴る", "ヨルシカ"),
            )
            container.musicController.playFromQueue(tracks, 0)
            composeRule.waitUntil(3_000) { audio.loadedUrls.isNotEmpty() }
            // The shared sequential policy wraps at either end in Phase 2A.
            composeRule.onNodeWithTag("mini_bar_prev").assertIsEnabled().performClick()
            composeRule.waitUntil(3_000) { audio.loadedUrls.size == 2 && container.musicController.uiState.value.currentIndex == 1 }
            composeRule.onNodeWithTag("mini_bar_next").performClick()
            composeRule.waitUntil(3_000) { audio.loadedUrls.size == 3 && container.musicController.uiState.value.currentIndex == 0 }
            composeRule.onNodeWithTag("mini_bar_next").performClick()
            composeRule.waitUntil(3_000) { audio.loadedUrls.size == 4 && container.musicController.uiState.value.currentIndex == 1 }
            composeRule.onNodeWithTag("mini_bar_download").performClick()

            // Library tab: verify offline download item visible & supports delete/retry controls
            composeRule.onNodeWithTag("nav_tab_library").performClick()
            composeRule.onNodeWithText("新建歌单").assertIsDisplayed()
            composeRule.onNodeWithTag("library_offline").performClick()
            val item = container.musicOfflineManager.buildDownloadItem(tracks[1], container.musicPreferences.getPreferredQuality())
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithTag("offline_item_${item.id}").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("offline_delete_${item.id}").assertIsDisplayed()
            assertPhase2BAbsent()

            // Settings tab: verify business-agnostic anime null offline degradation message & valid API hot reload
            composeRule.onNodeWithTag("nav_tab_settings").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("settings_storage_no_offline_anime").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("settings_manage_offline_anime").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_manage_offline_music").performScrollTo().assertIsDisplayed()
            assertPhase2BAbsent()
            val database = container.database
            val musicHttp = container.musicCatalogHttpClient
            val offlineHttp = container.musicCookieFreeClient
            val controller = container.musicController
            assertEquals(null, container.ports.webViewSniffer)
            assertEquals(null, container.ports.tray)
            assertEquals(null, container.ports.singleInstance)
            assertFalse(container.storageManager.hasOfflineEngine(io.github.red060324.kirastream.domain.model.AnimeDomainId))
            assertTrue(container.storageManager.hasOfflineEngine(MusicDomainId))

            composeRule.onNodeWithTag("settings_api_input").performScrollTo().performTextReplacement("http://127.0.0.1:9090/")
            composeRule.onNodeWithTag("settings_api_save_button").performScrollTo().performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("已保存并热重载 API 地址：http://127.0.0.1:9090/").fetchSemanticsNodes().isNotEmpty()
            }
            // Active music playback must remain uninterrupted across API hot reload!
            assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
            runBlocking {
                container.catalogRepository.getCalendar(forceRefresh = true)
            }
            assertTrue("New API request must hit 9090", apiHits.any { it.contains(":9090/") })
            composeRule.onNodeWithTag("settings_api_reset").performScrollTo().performClick()
            composeRule.waitUntil(3_000) { container.settingsStore.getApiBaseUrl() == container.ports.defaultApiBaseUrl }
            assertTrue(database === container.database && controller === container.musicController)
            assertTrue(musicHttp === container.musicCatalogHttpClient && offlineHttp === container.musicCookieFreeClient)
            assertEquals(DesktopPlaybackState.PLAYING, audio.state.value.state)
        } finally {
            container.shutdown()
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-4a single-platform failure isolation malformed rule and script SSRF hint and useWebview degradation`() {
        val root = Files.createTempDirectory("kira-fail-test-")
        val audio = FakeAudioPlayer()
        val video = FakeVideoPlayer()
        val container = createTestContainer(root, failWy = true, audioPlayer = audio, videoPlayer = video)
        val nav = DesktopShellNavigationState()
        try {
            composeRule.setContent {
                DesktopShellApp(container = container, navState = nav)
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("anime_sources_open").performClick()
            // 1. Malformed anime JSON rule shows error without corrupting existing rules
            composeRule.onNodeWithTag("anime_rule_json_input").performScrollTo().performTextReplacement("{broken json")
            composeRule.onNodeWithTag("anime_rule_import_button").performScrollTo().performClick()
            composeRule.waitUntil(1_500) {
                composeRule.onAllNodesWithText("规则导入失败", substring = true).fetchSemanticsNodes().isNotEmpty()
            }

            // 2. Private IP direct URL triggers readable SSRF restricted hint
            composeRule.onNodeWithTag("anime_direct_url_input").performScrollTo().performTextReplacement("http://192.168.1.10/ep1.mp4")
            composeRule.onNodeWithTag("anime_play_direct_button").performScrollTo().performClick()
            composeRule.waitUntil(1_500) {
                composeRule.onAllNodesWithText("安全策略限制", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("anime_player_back_button").performClick()
            composeRule.waitForIdle()

            // 3. useWebview=true rule with null webViewSniffer returns clear capability degradation hint
            val webviewRule = io.github.red060324.kirastream.data.rule.KazumiRule(
                name = "WvRule",
                baseURL = "https://93.184.216.34/ep1",
                useWebview = true,
            )
            container.animeController.playWithRule("Test", "EP1", webviewRule, "https://93.184.216.34/ep1")
            composeRule.waitUntil(3_000) {
                container.animeController.uiState.value.errorMessage?.contains("useWebview=true") == true
            }
            container.animeController.exitPlayback()

            // 4. Music tab: WY HTTP 500 isolated to WY tab; malformed script preserves active script
            composeRule.onNodeWithTag("nav_tab_music").performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("网易云 加载失败", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("music_platform_tx").performClick()
            composeRule.waitUntil(1_500) {
                composeRule.onAllNodesWithText("QQ精选").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, composeRule.onAllNodesWithText("QQ音乐 加载失败", substring = true).fetchSemanticsNodes().size)

            composeRule.onNodeWithTag("music_open_sources").performClick()
            composeRule.onNodeWithText("推荐仓库").assertExists()
            composeRule.onNodeWithTag("import_TEXT_PASTE").performScrollTo().performClick()
            composeRule.onNodeWithTag("music_script_input").performScrollTo().performTextReplacement("bad_script")
            composeRule.onNodeWithTag("music_script_import_button").performScrollTo().performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("脚本无效", substring = true).fetchSemanticsNodes().isNotEmpty()
            }

            // 5. Invalid API URL rejected without disrupting active connection
            composeRule.onNodeWithTag("nav_tab_settings").performClick()
            composeRule.waitForIdle()
            val prevBase = container.settingsStore.getApiBaseUrl()
            composeRule.onNodeWithTag("settings_api_input").performScrollTo().performTextReplacement("ftp://invalid")
            composeRule.onNodeWithTag("settings_api_save_button").performScrollTo().performClick()
            composeRule.waitUntil(3_000) {
                composeRule.onAllNodesWithText("请输入合法", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(prevBase, container.settingsStore.getApiBaseUrl())
        } finally {
            container.shutdown()
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V-6b and V-8a out-of-order generation guard exclusive focus anti-mixing offline file bypass and clean shutdown`() =
        runBlocking {
            val root = Files.createTempDirectory("kira-race-test-")
            val audio = FakeAudioPlayer()
            val video = FakeVideoPlayer()
            val sandbox = FakeJsSandbox(delayByTrackId = mapOf("slow1" to 300L, "fast2" to 20L))
            val container = createTestContainer(root, sandbox = sandbox, audioPlayer = audio, videoPlayer = video)
            try {
                // Seed active script
                container.database.lxScriptStore.saveScript(
                    LxScriptRecord(
                        id = "sc1",
                        metadata = LxScriptMetadata("Test"),
                        rawScript = "// valid_lx",
                        supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
                        isActive = true,
                        updatedAtEpochMs = 1L,
                    ),
                    activate = true,
                )

                // 1. Out-of-order 300ms vs 20ms music switch -> ONLY fast2 must load!
                val tSlow = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "slow1"), "Slow", "A")
                val tFast = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "fast2"), "Fast", "B")
                container.musicController.playFromQueue(listOf(tSlow, tFast), 0)
                delay(20L)
                container.musicController.playFromQueue(listOf(tSlow, tFast), 1)
                delay(450L)
                assertEquals(1, audio.loadedUrls.size)
                assertEquals("fast2", container.musicController.uiState.value.currentTrack?.key?.trackId)

                // 2. Exclusive anime foreground pauses music & blocks external play/next/previous from resuming music!
                container.animeController.playDirectUrl("Anime", "EP1", "https://93.184.216.34/ep1.mp4")
                delay(80L)
                assertEquals(DesktopPlaybackState.PAUSED, audio.state.value.state)
                assertTrue(container.focusCoordinator.isExclusiveForegroundActive.value)

                // Dispatch NextTrack & Play while anime exclusive foreground is active -> MUST NOT resume music!
                container.mediaCommandRouter.dispatch(DesktopRemoteCommand.NextTrack)
                container.mediaCommandRouter.dispatch(DesktopRemoteCommand.PreviousTrack)
                container.mediaCommandRouter.dispatch(DesktopRemoteCommand.TogglePlayPause) // pauses anime, not music
                delay(50L)
                assertEquals(DesktopPlaybackState.PAUSED, audio.state.value.state)
                assertEquals(DesktopPlaybackState.PAUSED, video.state.value.state)

                // Exiting anime keeps music paused (no abrupt auto-resume)
                container.animeController.exitPlayback()
                delay(50L)
                assertFalse(container.focusCoordinator.isExclusiveForegroundActive.value)
                assertEquals(DesktopPlaybackState.PAUSED, audio.state.value.state)

                // 3. Offline music playback bypasses proxy, JS sandbox & stream cache with canonical file:// URI (with spaces!)
                val offlineTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "off99"), "Offline Song", "C")
                val offlineFile = container.paths.offlineDir(MusicDomainId).resolve("offline song.mp3")
                Files.write(offlineFile, ByteArray(1024) { 0x42 })
                val payloadJson = Json.encodeToString(
                    MusicOfflinePayload(track = offlineTrack, quality = AudioQuality.Q320K, localFilePath = offlineFile.toString()),
                )
                container.database.offlineDownloadStore.upsert(
                    OfflineDownloadItem(
                        id = "off-99",
                        domainId = MusicDomainId,
                        groupId = "wy",
                        groupTitle = "网易云",
                        itemKey = offlineTrack.key.serialized,
                        title = offlineTrack.title,
                        state = DownloadState.COMPLETED,
                        downloadedBytes = 1024L,
                        totalBytes = 1024L,
                        localRef = payloadJson,
                        updatedAtEpochMs = 10L,
                    ),
                )
                val proxyHitsBefore = container.localMediaProxy.requestCount()
                val sandboxCallsBefore = sandbox.resolveCalls.get()
                val streamBytesBefore = container.streamCache.usageBytes(MusicDomainId)

                container.musicController.playFromQueue(listOf(offlineTrack), 0)
                delay(100L)
                val lastUrl = audio.loadedUrls.last()
                assertTrue("Expected encoded file:// URI (Application%20Support), got $lastUrl", lastUrl.startsWith("file://") && !lastUrl.contains(" "))
                assertEquals(proxyHitsBefore, container.localMediaProxy.requestCount())
                assertEquals(sandboxCallsBefore, sandbox.resolveCalls.get())
                assertEquals(streamBytesBefore, container.streamCache.usageBytes(MusicDomainId))

                // 4. Clean deterministic shutdown
                container.shutdown()
                assertTrue(audio.released)
                assertTrue(video.released)
                assertTrue(sandbox.closed)
                assertTrue(container.database.isClosed())
                assertTrue(container.isShutdown())
            } finally {
                container.shutdown()
                root.toFile().deleteRecursively()
            }
        }
}
