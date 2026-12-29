@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.desktop.shared.ui.music.*
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistLinkParser
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class DesktopCatalogTest {
    @get:Rule val dir = TemporaryFolder()
    private val root get() = dir.root.toPath()
    private val http = DesktopCatalogFixture()

    @Test
    fun `V-1b discovery deduplicates pages wraps at end opens all charts and blocks incomplete imports`() {
        DesktopTestApp(root, http.client).use { f ->
            val nav = DesktopShellNavigationState(DesktopTab.MUSIC)
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                waitTag("music_setup_banner")
                waitTag("music_discover_1")
                assertTrue(http.requests.none { it.contains("bilibili.com") || it.contains("github") })
                click("music_more")
                waitTag("music_discover_2")
                onAllNodesWithTag("music_discover_1").assertCountEquals(1)
                click("music_discover_2")
                waitTag("preview_incomplete")
                onNodeWithTag("preview_import").assertIsNotEnabled()
                click("page_back")
                click("music_next_batch")
                awaitUI("wrap to first page") {
                    onAllNodesWithTag("music_discover_2").fetchSemanticsNodes().isEmpty()
                }
                waitTag("music_discover_1")
                for ((code, item) in listOf("tx" to "110", "kw" to "kw_1", "kg" to "kg_1", "mg" to "mg_1")) {
                    click("music_platform_$code")
                    waitTag("music_discover_$item")
                    if (code == "mg") {
                        onNodeWithTag("music_collections").performScrollToIndex(18)
                        waitForIdle()
                    }
                    if (onAllNodesWithTag("music_more").fetchSemanticsNodes().isNotEmpty()) click("music_more")
                    waitTag("music_discover_" + when (code) {
                        "tx" -> "128"
                        "mg" -> "mg_19"
                        else -> "${code}_2"
                    })
                }
                click("music_platform_wy")
                click("music_charts")
                waitTag("music_chart_3")
                for (i in 1..3) {
                    click("music_chart_$i")
                    waitTag("preview_0")
                    onNodeWithTag("playlist_play_all").assertIsDisplayed()
                    assertEquals(i.toString(), (nav.page as DesktopPage.Preview).id)
                    click("page_back")
                }
                click("banner_dismiss")
                click("music_discover")
                onNodeWithTag("music_setup_banner").assertDoesNotExist()
            }
        }
    }

    @Test
    fun `V-1b six sources page independently page two survives Bilibili player and Esc without an LX script`() {
        DesktopTestApp(root, http.client).use { f ->
            val nav = DesktopShellNavigationState(DesktopTab.MUSIC)
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                click("music_open_search")
                onNodeWithTag("music_search_input").performTextReplacement("fresh")
                click("music_search_button")
                for (code in listOf("wy", "tx", "kw", "kg", "mg", "bili")) {
                    click("search_source_$code")
                    waitTag("search_${code}_0")
                    if (code == "bili") onNodeWithTag("music_setup_banner").assertDoesNotExist()
                    else waitTag("music_setup_banner")
                    click("search_more")
                    waitTag("search_${code}_1")
                    onNodeWithTag("search_${code}_2").assertDoesNotExist()
                }
                assertTrue(http.peakSearch.get() > 1)
                click("search_bili_0")
                awaitUI("Bilibili playback") { f.audio.loads.isNotEmpty() }
                assertEquals("bili", f.app.musicController.uiState.value.currentTrack?.key?.sourceCode)
                assertTrue((f.scripts as TestScripts).attempts.isEmpty())
                click("mini_bar_cover")
                waitTag("player_art")
                waitTag("lyric_1")
                val song = checkNotNull(f.app.musicController.uiState.value.currentTrack)
                assertNotNull(runBlocking { f.app.lyricsCache.read(song.key.serialized) })
                shortcut(Key.Escape)
                onNodeWithTag("music_search_input").assertTextContains("fresh")
                onNodeWithTag("search_source_bili").assertIsSelected()
                onNodeWithTag("search_bili_1").assertIsDisplayed()
                click("search_bili_1_next")
                assertEquals(1, f.app.musicController.uiState.value.pendingPlayNextCount)
                click("search_bili_1")
                assertEquals(2, f.app.musicController.uiState.value.queue.size)
                assertEquals("BVdemo2", f.app.musicController.uiState.value.currentTrack?.key?.trackId)
            }
        }
    }

    @Test
    fun `V-4a old search cancelled and one 500 has isolated retry without affecting other sources`() {
        http.rejectKw = true
        DesktopTestApp(root, http.client).use { f ->
            val nav = DesktopShellNavigationState(DesktopTab.MUSIC)
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                click("music_open_search")
                onNodeWithTag("music_search_input").performTextReplacement("slow")
                click("music_search_button")
                awaitUI("old query started") { http.requests.any { "slow" in it } }
                onNodeWithTag("music_search_input").performTextReplacement("fast")
                click("music_search_button")
                waitTag("search_wy_0")
                onNodeWithText("新结果 WY-0").assertIsDisplayed()
                for (code in listOf("tx", "mg", "kg", "bili")) {
                    click("search_source_$code")
                    waitTag("search_${code}_0")
                }
                click("search_source_kw")
                waitTag("search_error_kw")
                onNodeWithText("secret", substring = true).assertDoesNotExist()
                http.rejectKw = false
                onNodeWithText("重试").performClick()
                waitTag("search_kw_0")
                click("search_source_wy")
                onNodeWithText("旧结果", substring = true).assertDoesNotExist()
                onNodeWithText("新结果 WY-0").assertIsDisplayed()
            }
        }
    }

    @Test
    fun `V-2a five real adapters import idempotently readonly and favorites policies survive failed refresh and delete`() =
        runBlocking {
            DesktopTestApp(root, http.client).use { f ->
                val app = f.app
                val store = app.database.musicPlaylistStore
                val links = listOf(
                    "https://music.163.com/#/playlist?id=170",
                    "https://y.qq.com/n/ryqq/playlist/170",
                    "https://www.kuwo.cn/playlist_detail/170",
                    "https://www.kugou.com/yy/special/single/170.html",
                    "https://music.migu.cn/v3/music/playlist/170",
                )
                val imported = links.map { url ->
                    val ref = checkNotNull(ExternalPlaylistLinkParser.parse(url))
                    val detail = app.musicCatalogService.fetchExternalPlaylist(ref.platform, ref.playlistId)
                    val list = app.saveReadOnly(detail, ref.canonicalUrl)
                    assertEquals(list.id, app.saveReadOnly(detail, url).id)
                    assertEquals(1, list.trackCount)
                    assertTrue(list.isReadOnly)
                    assertTrue(runCatching { store.addTrack(list.id, song("denied")) }.isFailure)
                    assertTrue(runCatching { store.removeTrack(list.id, list.tracks.first().key) }.isFailure)
                    assertTrue(runCatching { store.renameCustomPlaylist(list.id, "denied") }.isFailure)
                    list
                }
                assertEquals(6, store.observePlaylists().first().size)
                val heart = PlaylistPolicy.SYSTEM_FAVORITES_ID
                assertTrue(runCatching { store.renameCustomPlaylist(heart, "denied") }.isFailure)
                assertTrue(runCatching { store.deletePlaylist(heart) }.isFailure)
                val list = checkNotNull(store.getPlaylist(imported.first().id))
                for (response in listOf(500, 204)) {
                    http.playlistFailure = response
                    assertTrue(runCatching { app.refreshPlaylist(list) }.isFailure)
                    assertEquals(list, store.getPlaylist(list.id))
                }
                assertTrue(runCatching {
                    store.refreshImportedPlaylist(list.id, "empty", "", emptyList(), 0L)
                }.isFailure)
                val custom = store.forkImportedAsCustom(list.id)
                val track = list.tracks.first()
                assertTrue(store.toggleFavorite(track))
                val download = app.musicOfflineManager.buildDownloadItem(track, AudioQuality.Q320K)
                    .copy(state = DownloadState.PAUSED)
                app.database.offlineDownloadStore.upsert(download)
                store.deletePlaylist(custom.id)
                store.deletePlaylist(list.id)
                assertTrue(store.isFavorite(track.key))
                assertNotNull(app.database.offlineDownloadStore.findById(download.id))
            }
        }

    @Test
    fun `V-12a both offline formats reconcile file integrity and bypass network on playback`() = runBlocking {
        DesktopTestApp(root, http.client).use { f ->
            val app = f.app
            val bili = app.musicCatalogService.searchSourcePage("bili", "fixture").tracks.single()
            val manager = app.musicOfflineManager
            suspend fun completed(track: AudioTrack) = withTimeout(8_000) {
                app.database.offlineDownloadStore.observeAll(MusicDomainId).first { items ->
                    items.any { it.itemKey == track.key.serialized && it.state in listOf(DownloadState.FAILED, DownloadState.COMPLETED) }
                }.single { it.itemKey == track.key.serialized }.also { assertEquals(it.errorReason, DownloadState.COMPLETED, it.state) }
            }
            assertTrue(manager.enqueueTrack(bili, AudioQuality.FLAC))
            val item = completed(bili)
            val payload = checkNotNull(manager.decodePayload(item.localRef))
            assertEquals(AudioQuality.Q320K, payload.quality)
            assertTrue(payload.localFilePath.endsWith(".m4a"))
            assertTrue(http.streamHeaders.single().keys.none { it == "cookie" || it == "authorization" })
            assertFalse(http.streamHeaders.single().values.any { it.contains("TEST_BUVID") })
            assertTrue((f.scripts as TestScripts).attempts.isEmpty())
            app.install("primary", primary = true)
            val lx = song("downloadable")
            assertTrue(manager.enqueueTrack(lx, AudioQuality.Q320K))
            val second = completed(lx)
            assertTrue(checkNotNull(manager.decodePayload(second.localRef)).localFilePath.endsWith(".mp3"))
            val file = app.paths.offlineDir(MusicDomainId).resolve(payload.localFilePath)
            assertTrue(Files.size(file) > 1024)
            Files.write(file, byteArrayOf(0))
            assertFalse(manager.isLocalFileIntact(item))
            assertTrue(manager.redownload(item.id))
            assertTrue(manager.isLocalFileIntact(completed(bili)))
            assertEquals(2, http.requests.count { "fixture.m4s" in it })
            http.online = false
            http.requests.clear()
            f.scripts.attempts.clear()
            app.musicController.playFromQueue(listOf(bili, lx), 0)
            until { f.audio.loads.size == 1 }
            app.musicController.next()
            until { f.audio.loads.size == 2 }
            assertTrue(f.audio.loads.all { it.first.startsWith("file://") })
            assertTrue(f.scripts.attempts.isEmpty() && http.requests.isEmpty())
        }
    }
}
