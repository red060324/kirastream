package io.github.red060324.kirastream.ui.player

import android.os.SystemClock
import androidx.compose.ui.test.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test

class PlayerRoadEntryTest : PlayerRoadHarness() {
    @Test fun dropdownMovesToActualEpisodeNotOldRow() {
        show()
        ready("0/4")
        capture("before")
        switchTo()
        ready("1/5")
        text("EP5 · 本地测试").assertIsDisplayed()
        assertFalse(landscape())
        assertFalse(hasText("取消"))
        assertEquals(listOf("0/4", "1/5"), fixture.resolves)
        assertTrue("bucket:4205" in fixture.online)
        capture("after")
        await("local save", 8_000) { history.historyFlow.value.firstOrNull()?.roadIndex == 1 }
        val saved = history.historyFlow.value.first()
        assertEquals(5, saved.episodeIndex)
        assertEquals("EP5", saved.episodeTitle)
        await("cloud save", 12_000) { fixture.saved.isNotEmpty() }
        assertEquals(4205L, fixture.saved.last().episodeId)
        assertTrue(fixture.saved.last().positionMs > 0)
    }

    @Test fun missingAndDuplicatesPreserveSelectionUntilExplicitClick() {
        val choices = listOf("EP5", "第5集", "EP6")
        show(fixture.launch(listOf(fixture.a, fixture.a.take(3), choices)))
        ready("0/4")
        val before = main { player.currentPosition }
        switchTo(size = 3)
        await("missing picker") { hasText("切换到线路 2") }
        text("当前 · 线路 1 · 第5集").assertIsDisplayed()
        text("已下载的剧集优先播放离线版本").assertIsDisplayed()
        capture("missing")
        SystemClock.sleep(500)
        tap("取消")
        assertTrue(main { player.isPlaying && player.currentPosition > before })
        assertEquals(listOf("0/4"), fixture.resolves)
        switchTo(2, 3)
        await("duplicate picker") { hasText("切换到线路 3") }
        capture("duplicate")
        ui.onNode(androidx.compose.ui.test.hasText("第5集") and hasAnyAncestor(isDialog())).performClick()
        ready("2/1")
        assertEquals(listOf("0/4", "2/1"), fixture.resolves)
        controls()
        icon("下一集").performClick()
        ready("2/2")
        assertEquals(4206L, fixture.lookups.last())
        assertTrue("heat:4206" in fixture.online)
    }

    @Test fun fullscreenErrorRetainsFullscreenAndRequestsOnlyTheMatchingRow() {
        val block = CompletableDeferred<Unit>()
        fixture.beforeResolve = { if (it == "0/4") block.await() }
        fixture.failed += "0/4"
        show()
        full()
        main { block.complete(Unit) }
        await("error card") { hasText("切换下一线路") }
        tap("切换下一线路")
        ready("1/5")
        assertTrue(landscape())
        controls()
        text("星空漫游 · EP5").assertIsDisplayed()
        assertEquals(listOf("0/4", "1/5"), fixture.resolves)
        capture("fullscreen")
    }
}
