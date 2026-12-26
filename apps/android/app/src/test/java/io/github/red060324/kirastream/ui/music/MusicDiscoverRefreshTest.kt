package io.github.red060324.kirastream.ui.music

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.onParent
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.music.catalog.MusicCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicDiscoverRefreshTest {
    @get:Rule val ui = createComposeRule()

    private class Adapter(
        override val platform: MusicPlatform,
        private val response: suspend (Int) -> String?,
    ) : MusicCatalogPlatform {
        private var calls = 0
        override suspend fun fetchDiscoverPlaylists(limit: Int): List<MusicDiscoverPlaylist> {
            val id = response(++calls) ?: return emptyList()
            return listOf(MusicDiscoverPlaylist(id, platform.code, id))
        }

        override suspend fun searchTracks(query: String, limit: Int) = error("Unexpected search")
        override suspend fun fetchCharts() = error("Unexpected charts")
        override suspend fun fetchChartTracks(chartId: String, limit: Int) = error("Unexpected chart")
        override suspend fun fetchPlaylistDetail(playlistId: String) = error("Unexpected playlist")
        override suspend fun fetchLyrics(track: AudioTrack) = error("Unexpected lyrics")
    }

    @Test
    fun refreshAndOpenNewCardOnEveryPlatform() {
        val service = MusicCatalogService(MusicPlatform.entries.map { p ->
            Adapter(p) { call -> "list-${p.code}-$call" }
        })
        var opened = ""
        ui.setContent {
            KiraStreamTheme {
                MusicHubScreen(service, {}, {}, { code, id -> opened = "$code:$id" }, { _, _ -> })
            }
        }
        var previous = MusicPlatform.WY
        MusicPlatform.entries.forEachIndexed { index, platform ->
            ui.onNodeWithTag("music_hub_platform_${previous.code}").onParent().performScrollToIndex(index)
            val code = platform.code
            ui.onNodeWithTag("music_hub_platform_$code").performClick()
            ui.onNodeWithText("list-$code-1").assertIsDisplayed()
            ui.onNodeWithTag("music_discover_refresh").performClick()
            ui.onNodeWithText("list-$code-1").assertDoesNotExist()
            ui.onNodeWithTag("music_discover_card_${code}_list-$code-2").performClick()
            assertEquals("$code:list-$code-2", opened)
            previous = platform
        }
    }

    @Test
    fun lateResultFailureRetryAndEmpty() {
        val late = CompletableDeferred<String>()
        val wy = Adapter(MusicPlatform.WY) { withContext(NonCancellable) { late.await() } }
        val tx = Adapter(MusicPlatform.TX) {
            when (it) {
                1, 3 -> error("offline")
                2 -> "first"
                4 -> "second"
                else -> null
            }
        }
        var opened = ""
        val service = MusicCatalogService(listOf(wy, tx))
        ui.setContent {
            KiraStreamTheme {
                MusicHubScreen(service, {}, {}, { code, id -> opened = "$code:$id" }, { _, _ -> })
            }
        }
        ui.onNodeWithTag("music_hub_platform_tx").performClick()
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("first").assertIsDisplayed()
        ui.runOnIdle { late.complete("late") }
        ui.onNodeWithText("late").assertDoesNotExist()
        ui.onNodeWithTag("music_discover_refresh").performClick()
        ui.onNodeWithText("first").assertIsDisplayed()
        ui.onNodeWithText("刷新失败，显示上次结果 · 点击重试").performClick()
        ui.onNodeWithTag("music_discover_card_tx_second").performClick()
        assertEquals("tx:second", opened)
        ui.onNodeWithTag("music_discover_refresh").performClick()
        ui.onNodeWithText("暂无推荐歌单").assertIsDisplayed()
        ui.onNodeWithText("second").assertDoesNotExist()
    }
}
