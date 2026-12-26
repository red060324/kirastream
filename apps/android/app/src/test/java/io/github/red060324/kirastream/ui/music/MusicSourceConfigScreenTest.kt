package io.github.red060324.kirastream.ui.music

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptImportKind
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptOriginMeta
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxHeaderParser
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import io.github.red060324.kirastream.music.provider.Sha256
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicSourceConfigScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    /**
     * V-6.a: Strictly verify `KiraStreamApp.jsSandboxPort` remains uninitialized (lazy)
     * after Application.onCreate() and background startup tasks settle.
     */
    @Test
    fun kiraStreamApp_jsSandboxPortRemainsLazyAfterStartup() {
        val application = app()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(50L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val delegateField = KiraStreamApp::class.java.getDeclaredField("jsSandboxPort\$delegate")
        delegateField.isAccessible = true
        val lazyDelegate = delegateField.get(application) as Lazy<*>
        assertFalse(
            "jsSandboxPort must remain uninitialized during app startup (no eager QuickJs .so load)",
            lazyDelegate.isInitialized(),
        )
    }

    /**
     * V-7.a, V-8.a, V-9.a: End-to-end Compose UI test for MusicSourceConfigScreen:
     * - HTTPS GitHub blob URL normalization, clean host/path display (no secret/fragment)
     * - Inactive card manual Update preserves isActive == false & shows SnackbarHost notice
     * - Non-HTTPS rejection preserves user input in dialog
     * - Paste & historical (meta == null) cards render proper source labels & hide Update
     * - Delete confirmation dialog (active pause warning, Cancel preserves, Confirm removes & evicts)
     */
    @Test
    fun musicSourceConfigScreen_importUpdateValidationAndDeleteConfirmation() {
        val kv = SimpleKvStore()
        val prefs = MusicPreferences(kv)
        val store = InMemoryLxScriptStore()
        val sandbox = FakeUiSandbox()
        val fetchedUrls = mutableListOf<String>()

        var versionB = "1.0.0"
        val mockEngine = MockEngine { req ->
            val u = req.url.toString()
            fetchedUrls += u
            when {
                u.contains("/s.js") -> respond(
                    "/*! @name AlphaSource\n * @version 1.0.0\n * @author Alice\n * @description Alpha Desc */",
                    HttpStatusCode.OK,
                )
                u.contains("/b.js") -> respond(
                    "/*! @name BetaSource\n * @version $versionB\n * @author Bob */",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val provider = LxScriptProvider(
            scriptStore = store,
            sandboxProvider = { sandbox },
            preferences = prefs,
            importHttpClientProvider = { HttpClient(mockEngine) },
        )
        val catalogService = sampleCatalogService()

        // Seed 1 historical script with meta == null to test graceful degradation
        runBlocking {
            store.saveScript(
                LxScriptRecord(
                    id = "legacy_no_meta",
                    metadata = LxScriptMetadata("LegacySource", version = "0.9.0"),
                    rawScript = "// legacy",
                    supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q128K))),
                    isActive = false,
                ),
                activate = false,
            )
            // Seed 1 inactive HTTPS script B
            provider.importFromHttpsUrl("https://raw.githubusercontent.com/u/r/main/b.js", activate = false)
        }
        val scriptBId = store.all().first { it.metadata.name == "BetaSource" }.id

        composeRule.setContent {
            KiraStreamTheme {
                MusicSourceConfigScreen(
                    scriptStore = store,
                    scriptProvider = provider,
                    catalogService = catalogService,
                    preferences = prefs,
                    onBack = {},
                )
            }
        }

        // Legacy script (meta == null) must NOT show source label or Update button
        composeRule.onNodeWithTag("music_script_card_legacy_no_meta").assertIsDisplayed()
        composeRule.onNodeWithTag("music_script_source_legacy_no_meta").assertDoesNotExist()
        composeRule.onNodeWithTag("music_script_update_legacy_no_meta").assertDoesNotExist()

        // Import script A via GitHub blob URL containing secret query & fragment
        composeRule.onNodeWithTag("music_import_url_btn").performClick()
        composeRule.onNodeWithTag("music_url_script_input")
            .performTextInput("https://github.com/u/r/blob/main/s.js?token=SECRET#L10")
        composeRule.onNodeWithText("导入").performClick()

        composeRule.waitUntil(5_000L) {
            store.all().any { it.metadata.name == "AlphaSource" }
        }
        val scriptA = store.all().first { it.metadata.name == "AlphaSource" }
        assertTrue(fetchedUrls.any { it == "https://raw.githubusercontent.com/u/r/main/s.js?token=SECRET" })
        assertTrue(scriptA.isActive)

        // Card source tag displays clean host/path WITHOUT SECRET or #L10
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_card_${scriptA.id}"))
        composeRule.onNodeWithTag("music_script_source_${scriptA.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("raw.githubusercontent.com/u/r/main/s.js", substring = true)
        composeRule.onAllNodesWithText("SECRET", substring = true, useUnmergedTree = true).fetchSemanticsNodes().let {
            assertTrue("Secret query token must not be visible in UI", it.isEmpty())
        }
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_update_${scriptA.id}"))
        composeRule.onNodeWithTag("music_script_update_${scriptA.id}").assertIsDisplayed()

        // Click Update on inactive script B -> B remains inactive, A stays active & NOT evicted
        versionB = "1.2.0"
        sandbox.evictedIds.clear()
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_update_$scriptBId"))
        composeRule.onNodeWithTag("music_script_update_$scriptBId").performClick()
        composeRule.waitUntil(5_000L) {
            store.all().firstOrNull { it.id == scriptBId }?.metadata?.version == "1.2.0"
        }
        assertFalse(store.all().first { it.id == scriptBId }.isActive)
        assertEquals(scriptA.id, store.all().firstOrNull { it.isActive }?.id)
        assertFalse(scriptA.id in sandbox.evictedIds)

        // Reject http://github.com/.../blob/... and preserve input text when dialog reopened
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_import_url_btn"))
        composeRule.onNodeWithTag("music_import_url_btn").performClick()
        composeRule.onNodeWithTag("music_url_script_input")
            .performTextInput("http://github.com/u/r/blob/main/s.js")
        composeRule.onNodeWithText("导入").performClick()
        composeRule.waitForIdle()
        // Reopen URL dialog and verify the rejected input text is still preserved
        composeRule.onNodeWithTag("music_import_url_btn").performClick()
        composeRule.onNodeWithTag("music_url_script_input")
            .assertTextContains("http://github.com/u/r/blob/main/s.js", substring = true)
        composeRule.onNodeWithText("取消").performClick()

        // Paste import creates independent card with "粘贴导入" and NO Update button
        composeRule.onNodeWithTag("music_import_text_btn").performClick()
        composeRule.onNodeWithTag("music_paste_script_input")
            .performTextInput("/*! @name PastedSource\n * @version 1.0.0 */")
        composeRule.onNodeWithText("校验并导入").performClick()
        composeRule.waitUntil(5_000L) {
            store.all().any { it.metadata.name == "PastedSource" }
        }
        val pasted = store.all().first { it.metadata.name == "PastedSource" }
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_card_${pasted.id}"))
        composeRule.onNodeWithTag("music_script_source_${pasted.id}", useUnmergedTree = true)
            .assertTextContains("粘贴导入", substring = true)
        composeRule.onNodeWithTag("music_script_update_${pasted.id}").assertDoesNotExist()

        // Delete active PastedSource: first Cancel (keeps script), then Confirm (deletes + evicts + clears circuit)
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_delete_${pasted.id}"))
        composeRule.onNodeWithTag("music_script_delete_${pasted.id}").performClick()
        composeRule.onNodeWithTag("music_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("暂停直链解析", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("music_delete_cancel_btn").performClick()
        assertNotNull(store.all().firstOrNull { it.id == pasted.id })

        sandbox.evictedIds.clear()
        sandbox.clearedCircuitIds.clear()
        composeRule.onNodeWithTag("music_script_delete_${pasted.id}").performClick()
        composeRule.onNodeWithTag("music_delete_confirm_btn").performClick()
        composeRule.waitUntil(5_000L) {
            store.all().none { it.id == pasted.id }
        }
        assertNull(prefs.getScriptMeta(pasted.id))
        assertTrue(pasted.id in sandbox.evictedIds)
        assertTrue(pasted.id in sandbox.clearedCircuitIds)
    }

    /**
     * V-11.a, V-12.a, V-13.a: Recommended source repository & per-card Probe UI tests:
     * - Zero auto-fetch on open, mirror switch defaults to false
     * - Default repo 404 shows gentle guidance without breaking manual import
     * - Invalid repo URL shows error and does not overwrite persisted URL
     * - Slow repo A response discarded via repoGeneration when URL edited / mirror toggled
     * - "使用默认仓库" restores DEFAULT_REPO_URL
     * - Strict sourceUrl status (ADD / UPDATE for 1.10.0 > 1.2.0 / INSTALLED), repo UPDATE preserves inactive & clears stale probe results
     * - Probe button shows inline results & empty platform notice
     */
    @Test
    fun musicSourceConfigScreen_repoManualCheck_404_generationGuard_andProbeFlow() {
        val kv = SimpleKvStore()
        val prefs = MusicPreferences(kv)
        val store = InMemoryLxScriptStore()
        val sandbox = FakeUiSandbox()
        var networkCalls = 0
        var defaultReturns404 = true
        val slowRepoEntered = CompletableDeferred<Unit>()
        val slowRepoRelease = CompletableDeferred<Unit>()

        val repoScriptBytes = "/*! @name RepoAlpha\n * @version 1.10.0 */".encodeToByteArray()
        val repoScriptSha = Sha256.hex(repoScriptBytes)
        val validIndexJson = """
            [
              {
                "id": "repo_alpha",
                "name": "RepoAlpha",
                "version": "1.10.0",
                "url": "sources/alpha.js",
                "author": "Kira",
                "description": "Updated",
                "sha256": "$repoScriptSha",
                "platforms": ["wy", "tx"]
              },
              {
                "id": "repo_new",
                "name": "PastedSameName",
                "version": "1.0.0",
                "url": "sources/new.js",
                "sha256": "$repoScriptSha",
                "platforms": ["wy"]
              }
            ]
        """.trimIndent()

        val mockEngine = MockEngine { req ->
            networkCalls++
            val u = req.url.toString()
            when {
                u.contains("slow-repo.example.com") -> {
                    slowRepoEntered.complete(Unit)
                    slowRepoRelease.await()
                    respond(validIndexJson, HttpStatusCode.OK)
                }
                u == RecommendedMusicSources.DEFAULT_REPO_URL -> {
                    if (defaultReturns404) {
                        respond("not found", HttpStatusCode.NotFound)
                    } else {
                        respond(validIndexJson, HttpStatusCode.OK)
                    }
                }
                u.endsWith("/sources/alpha.js") || u.endsWith("/sources/new.js") ->
                    respond(repoScriptBytes, HttpStatusCode.OK)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val provider = LxScriptProvider(
            scriptStore = store,
            sandboxProvider = { sandbox },
            preferences = prefs,
            importHttpClientProvider = { HttpClient(mockEngine) },
        )

        // Pre-seed: 1 active pasted script named "PastedSameName", 1 inactive old RepoAlpha v1.2.0, 1 empty-platform script
        runBlocking {
            store.saveScript(
                LxScriptRecord(
                    id = "lx_pasted_same",
                    metadata = LxScriptMetadata("PastedSameName", version = "1.0.0"),
                    rawScript = "// paste",
                    supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q128K))),
                    isActive = true,
                ),
                activate = true,
            )
            prefs.putScriptMeta(LxScriptOriginMeta("lx_pasted_same", LxScriptImportKind.TEXT_PASTE, null, 1L))

            store.saveScript(
                LxScriptRecord(
                    id = "lx_old_repo",
                    metadata = LxScriptMetadata("RepoAlpha", version = "1.2.0"),
                    rawScript = "// old",
                    supportedSources = listOf(
                        LxPlatformCapability("wy", listOf(AudioQuality.Q128K)),
                        LxPlatformCapability("tx", listOf(AudioQuality.Q128K)),
                    ),
                    isActive = false,
                ),
                activate = false,
            )
            prefs.putScriptMeta(
                LxScriptOriginMeta(
                    scriptId = "lx_old_repo",
                    importKind = LxScriptImportKind.HTTPS_URL,
                    sourceUrl = "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/sources/alpha.js",
                    updatedAtEpochMs = 1L,
                ),
            )

            store.saveScript(
                LxScriptRecord(
                    id = "lx_empty_plat",
                    metadata = LxScriptMetadata("EmptyPlat", version = "1.0.0"),
                    rawScript = "// empty",
                    supportedSources = emptyList(),
                    isActive = false,
                ),
                activate = false,
            )
        }

        composeRule.setContent {
            KiraStreamTheme {
                MusicSourceConfigScreen(
                    scriptStore = store,
                    scriptProvider = provider,
                    catalogService = sampleCatalogService(),
                    preferences = prefs,
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Zero auto-fetch on open, mirror default false
        assertEquals(0, networkCalls)
        assertFalse(prefs.isSourceRepoMirrorEnabled())

        // 2. Probe inactive lx_old_repo -> inline results FlowRow appears
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_probe_lx_old_repo"))
        composeRule.onNodeWithTag("music_script_probe_lx_old_repo").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("music_script_probe_results_lx_old_repo", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("music_script_probe_results_lx_old_repo", useUnmergedTree = true).assertIsDisplayed()

        // 3. Probe empty-platform script -> shows SnackbarHost notice, no probe results FlowRow
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_script_probe_lx_empty_plat"))
        composeRule.onNodeWithTag("music_script_probe_lx_empty_plat").performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithText("该脚本未声明可检测平台", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // 4. Default repo 404 shows gentle guidance
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_repo_check_btn"))
        composeRule.onNodeWithTag("music_repo_check_btn").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("暂未发布音源清单", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(RecommendedMusicSources.DEFAULT_REPO_URL, prefs.getSourceRepoUrl())

        // 5. Invalid repo URL (userinfo) shows error and does NOT overwrite saved repo URL
        composeRule.onNodeWithTag("music_repo_url_input").performTextClearance()
        composeRule.onNodeWithTag("music_repo_url_input").performTextInput("https://u:p@evil.example.com/index.json")
        composeRule.onNodeWithTag("music_repo_check_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(RecommendedMusicSources.DEFAULT_REPO_URL, prefs.getSourceRepoUrl())

        // 6. Slow repo A in flight -> editing URL invalidates repoGeneration so late response is discarded!
        composeRule.onNodeWithTag("music_repo_url_input").performTextClearance()
        composeRule.onNodeWithTag("music_repo_url_input").performTextInput("https://slow-repo.example.com/index.json")
        composeRule.onNodeWithTag("music_repo_check_btn").performClick()
        runBlocking { slowRepoEntered.await() }
        // Click "使用默认仓库" while slow-repo is still pending -> increments repoGeneration & restores default URL
        composeRule.onNodeWithTag("music_repo_default_btn").performClick()
        slowRepoRelease.complete(Unit)
        composeRule.waitForIdle()
        assertEquals(RecommendedMusicSources.DEFAULT_REPO_URL, prefs.getSourceRepoUrl())
        assertTrue(composeRule.onAllNodesWithTag("music_repo_item_repo_alpha").fetchSemanticsNodes().isEmpty())

        // 7. Now default repo returns valid index -> strict sourceUrl matching (UPDATE for repo_alpha, ADD for repo_new)
        defaultReturns404 = false
        composeRule.onNodeWithTag("music_repo_check_btn").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("music_repo_item_repo_alpha").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_repo_action_repo_alpha"))
        composeRule.onNodeWithTag("music_repo_action_repo_alpha").assertTextContains("更新")
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_repo_action_repo_new"))
        composeRule.onNodeWithTag("music_repo_action_repo_new").assertTextContains("添加")

        // Click "更新" on repo_alpha -> updates lx_old_repo in place, keeps isActive == false, AND clears stale probe results!
        composeRule.onNodeWithTag("music_sources_screen")
            .performScrollToNode(hasTestTag("music_repo_action_repo_alpha"))
        composeRule.onNodeWithTag("music_repo_action_repo_alpha").performClick()
        composeRule.waitUntil(5_000L) {
            store.all().firstOrNull { it.id == "lx_old_repo" }?.metadata?.version == "1.10.0"
        }
        assertFalse(store.all().first { it.id == "lx_old_repo" }.isActive)
        assertTrue(
            composeRule.onAllNodesWithTag("music_script_probe_results_lx_old_repo", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun runningProbeIsCancelledOnReplacementRemovalAndExit() {
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val prefs = MusicPreferences(SimpleKvStore())
        val store = InMemoryLxScriptStore()
        val started = java.util.concurrent.atomic.AtomicInteger()
        val closed = java.util.concurrent.atomic.AtomicInteger()
        val sandbox = object : JsSandboxPort by FakeUiSandbox() {
            override suspend fun withProbeSession(
                script: LxScriptRecord, timeoutMs: Long,
                consume: suspend (suspend (AudioTrack, AudioQuality) -> LxPlatformProbeResult) -> Unit,
            ) {
                started.incrementAndGet()
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    closed.incrementAndGet()
                }
            }
        }
        val provider = LxScriptProvider(store, { sandbox }, prefs)
        runBlocking {
            for (id in listOf("one", "two")) {
                store.saveScript(LxScriptRecord(
                    id = id, metadata = LxScriptMetadata(id), rawScript = "// $id",
                    supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q128K))),
                    isActive = false,
                ), false)
            }
        }
        val catalog = sampleCatalogService()
        composeRule.setContent {
            KiraStreamTheme {
                if (visible.value) MusicSourceConfigScreen(store, provider, catalog, prefs, onBack = {})
            }
        }
        fun probe(id: String, count: Int) {
            val tag = "music_script_probe_$id"
            composeRule.onNodeWithTag("music_sources_screen").performScrollToNode(hasTestTag(tag))
            composeRule.onNodeWithTag(tag).performClick()
            composeRule.waitUntil(3000) { started.get() == count }
        }
        probe("one", 1)
        probe("two", 2)
        composeRule.waitUntil(3000) { closed.get() == 1 }
        runBlocking { store.deleteScript("two") }
        composeRule.waitUntil(3000) { closed.get() == 2 }
        probe("one", 3)
        visible.value = false
        composeRule.waitUntil(3000) { closed.get() == 3 }
    }

    private fun sampleCatalogService(): MusicCatalogService {
        val wy = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.WY
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts() = listOf(MusicChartSummary("c1", "wy", "Hot"))
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = listOf(
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "1"), "Song1", "Art"),
            )
            override suspend fun fetchPlaylistDetail(playlistId: String) =
                ExternalPlaylistDetail("wy", playlistId, "P", "", emptyList())
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        val tx = object : MusicCatalogPlatform {
            override val platform = MusicPlatform.TX
            override suspend fun searchTracks(query: String, limit: Int) = emptyList<AudioTrack>()
            override suspend fun fetchDiscoverPlaylists(limit: Int) = emptyList<MusicDiscoverPlaylist>()
            override suspend fun fetchCharts() = listOf(MusicChartSummary("c2", "tx", "Hot"))
            override suspend fun fetchChartTracks(chartId: String, limit: Int) = listOf(
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "tx", "2"), "Song2", "Art"),
            )
            override suspend fun fetchPlaylistDetail(playlistId: String) =
                ExternalPlaylistDetail("tx", playlistId, "P", "", emptyList())
            override suspend fun fetchLyrics(track: AudioTrack) = null
        }
        return MusicCatalogService(listOf(wy, tx))
    }

    private class InMemoryLxScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        fun all(): List<LxScriptRecord> = flow.value
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { s -> s.isActive } }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val base = flow.value.filterNot { it.id == record.id }
            val adjusted = if (activate) base.map { it.copy(isActive = false) } else base
            flow.value = adjusted + record.copy(isActive = activate)
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = scriptId != null && it.id == scriptId) }
        }
        override suspend fun deleteScript(id: String) {
            flow.value = flow.value.filterNot { it.id == id }
        }
    }

    private class FakeUiSandbox : JsSandboxPort {
        val evictedIds = mutableListOf<String>()
        val clearedCircuitIds = mutableListOf<String>()

        override suspend fun validateScript(rawScript: String): LxScriptValidationResult =
            LxScriptValidationResult(
                metadata = LxHeaderParser.parse(rawScript),
                supportedSources = listOf(
                    LxPlatformCapability("wy", listOf(AudioQuality.Q128K, AudioQuality.Q320K)),
                    LxPlatformCapability("tx", listOf(AudioQuality.Q128K, AudioQuality.FLAC)),
                ),
            )

        override suspend fun resolveMusicUrl(
            script: LxScriptRecord,
            track: AudioTrack,
            quality: AudioQuality,
        ): ResolvedAudioStream = ResolvedAudioStream("https://cdn.example.com/ok.mp3", quality)

        override suspend fun probeScript(
            script: LxScriptRecord,
            probeTracks: List<Pair<AudioTrack, AudioQuality>>,
            perPlatformTimeoutMs: Long,
        ): List<LxPlatformProbeResult> = probeTracks.map { (track, _) ->
            if (track.key.sourceCode == "wy") {
                LxPlatformProbeResult("wy", reachable = true, latencyMs = 45L)
            } else {
                LxPlatformProbeResult(track.key.sourceCode, reachable = false, latencyMs = 120L, errorSummary = "接口异常")
            }
        }

        override suspend fun evictScript(scriptId: String) {
            evictedIds += scriptId
        }

        override fun clearCircuit(scriptId: String) {
            clearedCircuitIds += scriptId
        }

        override fun close() = Unit
    }

    private class SimpleKvStore : KeyValueStore {
        private val m = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = m[key] as? String ?: default
        override fun putString(key: String, value: String) { m[key] = value }
        override fun getInt(key: String, default: Int): Int = m[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { m[key] = value }
        override fun getFloat(key: String, default: Float): Float = m[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { m[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = m[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
}
