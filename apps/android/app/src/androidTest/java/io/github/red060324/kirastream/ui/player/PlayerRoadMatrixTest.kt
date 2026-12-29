package io.github.red060324.kirastream.ui.player

import androidx.compose.ui.test.*
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Exercise the same inputs through each production UI entry, never by invoking selection directly. */
@RunWith(Parameterized::class)
class PlayerRoadMatrixTest(private val entry: Entry) : PlayerRoadHarness() {
    enum class Entry { DROPDOWN, PORTRAIT_ERROR, FULLSCREEN_ERROR }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun entries() = Entry.entries.map { arrayOf(it) }
    }

    private val ambiguous = listOf("EP5", "第5集", "EP6")
    private val fullscreen = entry == Entry.FULLSCREEN_ERROR

    private fun switchFromA(
        b: List<String>, a: List<String> = fixture.a, initial: Int = 4, pending: Long = 0,
        catalog: List<EpisodeItem>? = null,
    ) {
        val first = "0/$initial"
        val gate = CompletableDeferred<Unit>()
        if (entry != Entry.DROPDOWN) {
            fixture.failed += first
            fixture.beforeResolve = { if (it == first) gate.await() }
        } else if (pending > 0) {
            // Keep the startup target unconfirmed even through the normal dropdown.
            fixture.beforeResolve = { if (it == first) gate.await() }
        }
        val payload = fixture.launch(listOf(a, b), initial)
        show(payload.copy(initialPositionMs = pending, catalogEpisodes = catalog ?: payload.catalogEpisodes))
        await("first row") { fixture.resolves.contains(first) }
        if (entry == Entry.DROPDOWN) {
            if (pending == 0L) ready(first)
            switchTo(size = b.size)
        } else {
            if (fullscreen) full()
            main { gate.complete(Unit) }
            await("error") { hasText("切换下一线路") }
            tap("切换下一线路")
        }
    }

    private fun assertTarget(title: String, index: Int, checkRecords: Boolean = false) {
        ready("1/$index")
        assertEquals(fullscreen, landscape())
        if (fullscreen) controls()
        text(if (fullscreen) "星空漫游 · $title" else "$title · 本地测试").assertIsDisplayed()
        assertFalse(hasText("切换到线路 2"))
        assertEquals(listOf("0/4", "1/$index"), fixture.resolves)
        if (checkRecords) {
            val key = if (title == "EP6") 4206L else 4205L
            await("target comments") { "bucket:$key" in fixture.online && "heat:$key" in fixture.online }
            assertEquals(key, fixture.lookups.last())
            capture("${entry.name.lowercase()}-$title")
            ui.mainClock.advanceTimeBy(10_100)
            await("target progress") { fixture.saved.any { it.episodeId == key } }
            val record = history.historyFlow.value.first()
            assertEquals(1, record.roadIndex)
            assertEquals(index, record.episodeIndex)
            assertEquals(title, record.episodeTitle)
            assertTrue(fixture.saved.all { it.episodeId == key && it.positionMs > 0L })
        }
    }

    private fun assertWaiting(current: String = "第5集", key: Long? = 4205L) {
        await("manual picker") { hasText("切换到线路 2") }
        text("当前 · 线路 1 · $current").assertIsDisplayed()
        assertEquals(listOf("0/4"), fixture.resolves)
        assertEquals(1, fixture.lookups.size)
        if (key != null) assertEquals(key, fixture.lookups.single())
        assertTrue(fixture.requests.none { it.startsWith("/1/") })
        assertTrue(fixture.saved.isEmpty())
    }

    private fun choose(label: String) {
        ui.onNode(androidx.compose.ui.test.hasText(label) and hasAnyAncestor(isDialog()))
            .performScrollTo().performClick()
    }

    // The overlay uses a Canvas. Distinct pinned labels expose the previous episode
    // in captured video frames as well as in request logs.
    private fun labelComments() {
        fixture.beforeBucket = { id ->
            val label = "EP${id - 4200}"
            val color = if (id == 4205L) "#FF57D2" else "#39FF9C"
            listOf(DanmakuItem(id, id, 0, 0, DanmakuMode.TOP, color, "弹幕 · $label", "local"))
        }
    }

    @Test fun uniqueReordered() {
        labelComments()
        switchFromA(fixture.b)
        assertTarget("EP5", 5, checkRecords = true)
    }

    @Test fun sameOrder() {
        switchFromA(fixture.a)
        assertTarget("第5集", 4)
    }

    @Test fun sameOrderWithDifferentName() {
        switchFromA((1..7).map { "EP$it" })
        assertTarget("EP5", 4)
    }

    @Test fun specialStaysSpecial() {
        switchFromA(fixture.b, fixture.a.take(4) + "SP1")
        assertTarget("SP1", 0)
        assertTrue(main { player.currentMediaItem?.localConfiguration?.uri?.lastPathSegment == "sp1.mp4" })
    }

    @Test fun shortRoadWaits() {
        switchFromA(fixture.a.take(3))
        assertWaiting()
        tap("取消")
        assertEquals(fullscreen, landscape())
        assertEquals(listOf("0/4"), fixture.resolves)
    }

    @Test fun missingWithOccupiedOldIndexWaits() {
        switchFromA(fixture.a.take(4) + "EP6")
        assertWaiting()
        tap("取消")
        assertEquals(listOf("0/4"), fixture.resolves)
    }

    private fun requiresChoice(
        target: List<String>, origin: List<String> = fixture.a, catalog: List<EpisodeItem>? = null,
    ) {
        switchFromA(target, origin, catalog = catalog)
        assertWaiting(origin[4], key = null)
        tap("取消")
        ui.waitForIdle()
        assertEquals(fullscreen, landscape())
        assertEquals(listOf("0/4"), fixture.resolves)
        assertEquals(1, fixture.lookups.size)
    }

    @Test fun generatedTitle() = requiresChoice(listOf("第 5 话"))
    @Test fun generatedSource() = requiresChoice(fixture.b, fixture.a.take(4) + "第 5 话")
    @Test fun noCatalog() = requiresChoice(fixture.b, catalog = emptyList())
    @Test fun anonymousTitles() = requiresChoice(listOf("未知"), fixture.a.take(4) + "未知")
    @Test fun duplicateSource() = requiresChoice(fixture.b, fixture.a + "EP5")
    @Test fun specialIsNotRegular() = requiresChoice(listOf("SP5"))
    @Test fun generatedAndTrustedTarget() = requiresChoice(listOf("EP5", "第 5 话"))
    @Test fun generatedAndTrustedSource() = requiresChoice(fixture.b, fixture.a.take(4) + listOf("EP5", "第 5 话"))
    @Test fun twoExplicitNumbers() = requiresChoice(listOf("EP5 / EP6"))
    @Test fun secondMentionOfTarget() = requiresChoice(listOf("EP5", "SP1 / EP5"))

    @Test fun catalogSortConflictEvenWithMatchingNames() {
        val conflicting = fixture.launch().catalogEpisodes.map {
            if (it.bgmEpId == 6L) it.copy(sortNumber = 5.0) else it
        }
        val titles = fixture.a.take(4) + "EP5 Story 5"
        requiresChoice(titles, titles, conflicting)
    }

    @Test fun secondDuplicateHasNoInheritedSeek() {
        switchFromA(ambiguous, pending = 420_000)
        assertWaiting()
        choose("第5集")
        assertTarget("第5集", 1)
        assertTrue(main { player.currentPosition < 20_000 })
        assertFalse(hasText("已为你续播至上次进度"))
    }

    @Test fun explicitOtherEpisodeUsesItsOwnData() {
        labelComments()
        switchFromA(ambiguous)
        assertWaiting()
        choose("EP6")
        assertTarget("EP6", 2, checkRecords = true)
    }
}
