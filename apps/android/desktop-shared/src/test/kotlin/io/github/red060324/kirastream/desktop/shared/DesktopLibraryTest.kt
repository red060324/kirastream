@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.test.*
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class DesktopLibraryTest {
    @get:Rule val dir = TemporaryFolder()
    private val http = DesktopCatalogFixture()
    private val nav = DesktopShellNavigationState(DesktopTab.LIBRARY)

    @Test
    fun `V-1b three playlists use correct actions plus excludes imports and add creates a custom playlist`() {
        DesktopTestApp(dir.root.toPath(), http.client).use { f ->
            val store = f.app.database.musicPlaylistStore
            fun lists() = runBlocking { store.observePlaylists().first() }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                fun edit(action: String, text: String) {
                    click(action)
                    waitTag("playlist_edit_input")
                    onNodeWithTag("playlist_edit_input").performTextReplacement(text)
                    click("playlist_edit_confirm")
                    awaitUI("playlist saved") { onAllNodesWithTag("playlist_edit_input").fetchSemanticsNodes().isEmpty() }
                }
                edit("playlist_create", "测试列表")
                val custom = lists().single { it.name == "测试列表" }
                waitTag("playlist_${custom.id}")
                click("playlist_${custom.id}")
                waitTag("playlist_rename")
                edit("playlist_rename", "通勤")
                assertEquals("通勤", runBlocking { store.getPlaylist(custom.id)?.name })
                click("page_back")
                edit("playlist_import", "https://music.163.com/#/playlist?id=170")
                val source = lists().single { it.isReadOnly }
                val original = source.tracks.single()
                waitTag("playlist_${source.id}")
                click("playlist_${source.id}")
                waitTag("local_0")
                onNodeWithTag("playlist_rename").assertDoesNotExist()
                onNodeWithTag("local_0_remove").assertDoesNotExist()
                click("local_0_favorite")
                awaitUI("liked") { runBlocking { store.isFavorite(original.key) } }
                click("local_0_add")
                waitTag("add_to_${custom.id}")
                onNodeWithTag("add_to_${source.id}").assertDoesNotExist()
                click("add_to_${custom.id}")
                awaitUI("first add") { onAllNodesWithTag("add_new_name").fetchSemanticsNodes().isEmpty() }
                click("local_0_add")
                onNodeWithTag("add_new_name").performTextReplacement("晨间")
                click("add_new_confirm")
                awaitUI("created from plus") { onAllNodesWithTag("add_new_name").fetchSemanticsNodes().isEmpty() }
                assertEquals(original.key, lists().single { it.name == "晨间" }.tracks.single().key)
                click("playlist_fork")
                waitTag("local_0_remove")
                val forkId = (nav.page as DesktopPage.LocalPlaylist).id
                assertNotEquals(source.id, forkId)
                click("local_0_remove")
                awaitUI("empty fork") { runBlocking { store.getPlaylist(forkId)?.tracks?.isEmpty() == true } }
                click("playlist_delete")
                click("confirm_delete")
                waitTag("playlist_refresh")
                assertNull(runBlocking { store.getPlaylist(forkId) })
                click("page_back")
                waitTag("playlist_${custom.id}")
                click("playlist_${custom.id}")
                waitTag("local_0")
                assertEquals(original.key, runBlocking { store.getPlaylist(custom.id)?.tracks?.single()?.key })
                click("page_back")
                val heart = PlaylistPolicy.SYSTEM_FAVORITES_ID
                waitTag("playlist_$heart")
                click("playlist_$heart")
                waitTag("local_0_favorite")
                onNodeWithTag("playlist_rename").assertDoesNotExist()
                onNodeWithTag("playlist_delete").assertDoesNotExist()
                click("local_0_favorite")
                awaitUI("unliked") { !runBlocking { store.isFavorite(original.key) } }
                assertEquals(1, runBlocking { store.getPlaylist(source.id)?.trackCount })
            }
        }
    }

    @Test
    fun `V-1b returning from details never shows a populated count above an empty grid`() {
        DesktopTestApp(dir.root.toPath()).use { f ->
            val custom = runBlocking { f.app.database.musicPlaylistStore.createCustomPlaylist("往返") }
            val heart = PlaylistPolicy.SYSTEM_FAVORITES_ID
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app, nav) }
                repeat(8) { index ->
                    waitTag("playlist_$heart")
                    click(if (index % 2 == 0) "playlist_$heart" else "playlist_${custom.id}")
                    waitTag("playlist_tracks")
                    click("page_back")
                    awaitUI("playlist count on return") { onAllNodesWithText("2 张歌单").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("playlist_$heart").assertIsDisplayed()
                    onNodeWithTag("playlist_${custom.id}").assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun `V-13a reopened library recovers queued music from disk and waits for explicit resume`() {
        val root = dir.root.toPath()
        val partBytes = ByteArray(4096) { 0x55 }
        val saved = runBlocking {
            DesktopTestApp(root).use { f ->
                val manager = f.app.musicOfflineManager
                manager.ensureReconciled()
                f.app.install("primary", primary = true)
                val item = manager.buildDownloadItem(song("queued"), AudioQuality.Q320K)
                    .copy(state = DownloadState.QUEUED, downloadedBytes = 128, totalBytes = 16384)
                val relative = checkNotNull(manager.decodePayload(item.localRef)).localFilePath
                val part = f.app.paths.offlineDir(MusicDomainId).resolve("$relative.part")
                Files.write(part, partBytes)
                val store = f.app.database.offlineDownloadStore
                store.upsert(item)
                store.upsert(item.copy(id = "queued-video", domainId = AnimeDomainId))
                item
            }
        }
        DesktopTestApp(root, http.client).use { f ->
            val db = f.app.database.offlineDownloadStore
            val id = saved.id
            val relative = checkNotNull(f.app.musicOfflineManager.decodePayload(saved.localRef)).localFilePath
            val folder = f.app.paths.offlineDir(MusicDomainId)
            val part = folder.resolve("$relative.part")
            runDesktopComposeUiTest(width = 720, height = 700) {
                setContent { DesktopShellApp(f.app, nav) }
                click("library_offline")
                waitTag("offline_resume_$id")
                onNodeWithTag("offline_progress_$id").assertRangeInfoEquals(
                    androidx.compose.ui.semantics.ProgressBarRangeInfo(.25f, 0f..1f),
                )
                assertArrayEquals(partBytes, Files.readAllBytes(part))
                assertTrue(http.streamHeaders.isEmpty())
                click("offline_resume_$id")
                waitTag("offline_play_$id")
                assertEquals("bytes=4096-", http.streamHeaders.single()["range"])
                // The fixture ignores Range. A full 200 must replace the partial file.
                assertFalse(Files.exists(part))
                assertArrayEquals(ByteArray(96 * 1024) { (it and 127).toByte() }, Files.readAllBytes(folder.resolve(relative)))
                assertEquals(DownloadState.QUEUED, runBlocking { db.findById("queued-video")?.state })
            }
        }
    }

    @Test
    fun `V-1b V-14a progress pause resume retry offline missing file repair and deletion on the library tab`() {
        DesktopTestApp(dir.root.toPath(), http.client).use { f ->
            val manager = f.app.musicOfflineManager
            val store = f.app.database.offlineDownloadStore
            val track = song("offline")
            val item = manager.buildDownloadItem(track, AudioQuality.Q320K)
            val id = item.id
            runBlocking {
                f.app.install("primary", primary = true)
                manager.ensureReconciled()
                store.upsert(item.copy(state = DownloadState.DOWNLOADING, downloadedBytes = 4096, totalBytes = 16384))
            }
            runDesktopComposeUiTest(width = 720, height = 700) {
                setContent { DesktopShellApp(f.app, nav) }
                click("library_offline")
                waitTag("offline_progress_$id")
                onNodeWithTag("offline_progress_$id").assertRangeInfoEquals(
                    androidx.compose.ui.semantics.ProgressBarRangeInfo(.25f, 0f..1f),
                )
                click("offline_pause_$id")
                waitTag("offline_resume_$id")
                http.online = false
                click("offline_resume_$id")
                waitTag("offline_retry_$id")
                http.online = true
                click("offline_retry_$id")
                waitTag("offline_play_$id")
                val payload = checkNotNull(manager.decodePayload(item.localRef))
                val path = f.app.paths.offlineDir(MusicDomainId).resolve(payload.localFilePath)
                assertTrue(Files.size(path) > 1024)
                http.online = false
                http.requests.clear()
                (f.scripts as TestScripts).attempts.clear()
                Files.delete(path)
                click("offline_play_$id")
                waitTag("offline_redownload_$id")
                assertTrue(f.audio.loads.isEmpty() && http.requests.isEmpty() && f.scripts.attempts.isEmpty())
                http.online = true
                click("offline_redownload_$id")
                waitTag("offline_play_$id")
                assertTrue(Files.size(path) > 1024)
                http.online = false
                click("offline_play_$id")
                awaitUI("local playback") { f.audio.loads.size == 1 }
                assertTrue(f.audio.loads.single().first.startsWith("file://"))
                click("offline_delete_$id")
                waitTag("offline_music_empty")
                assertFalse(Files.exists(path))
                assertNull(runBlocking { store.findById(id) })
            }
        }
    }
}
