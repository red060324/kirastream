package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.policy.RoadMatch
import io.github.red060324.kirastream.domain.policy.matchRoadEpisode
import io.github.red060324.kirastream.domain.policy.nextPlayableRoad
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class RoadSelectionTest {
    private val regular = (1..8).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") }
    private val catalog = regular + regular.first().copy(bgmEpId = 91, episodeType = 1, title = "Extra")
    private val a = (1..7).map { "第${it}集" }
    private val b = listOf("SP1", "EP1", "EP2", "EP3", "EP4", "EP5", "EP7", "EP6")

    private fun match(
        target: List<String>,
        source: List<String> = a,
        index: Int = 4,
        entries: List<EpisodeItem> = catalog,
        subject: Long = 42,
    ) = matchRoadEpisode(subject, entries, source, index, target)

    @Test fun followsTheEpisodeAcrossAnInsertedSpecialAndReordering() {
        assertEquals(RoadMatch.Same(4), match(a))
        assertEquals(RoadMatch.Same(5), match(b))
        assertEquals(RoadMatch.Same(7), match(b, index = 5))
        assertEquals(RoadMatch.Same(0), match(listOf("Story 5")))
        assertEquals(RoadMatch.Same(1), match(listOf("第1集", "SP1"), b, 0))
        assertEquals(RoadMatch.Same(1), match(b, index = 0))
        assertIs<RoadMatch.Choose>(match(listOf("SP5")))
    }

    @Test fun missingOrUnconfirmedLabelsNeverFallBackToPosition() {
        listOf(a.take(3), a.take(4) + "EP6", listOf("第 5 话"), listOf(" EP5 Story 4 ")).forEach {
            assertIs<RoadMatch.Choose>(match(it))
        }
        assertIs<RoadMatch.Choose>(match(b, entries = emptyList()))
        assertIs<RoadMatch.Choose>(match(b, subject = 0))
        assertIs<RoadMatch.Choose>(match(b, index = 99))
        assertIs<RoadMatch.Choose>(match(b, listOf(" 第 5 话 "), 0))
        assertIs<RoadMatch.Choose>(match(listOf("other"), listOf("other"), 0))
        assertEquals(RoadMatch.Unavailable, match(emptyList()))
    }

    @Test fun duplicateEntriesIncludingSyntheticTitlesCountOnBothRoads() {
        for (alias in listOf("第5集", "EP5", "Story 5", " 第 5 话 ")) {
            assertIs<RoadMatch.Choose>(match(b + alias))
            assertIs<RoadMatch.Choose>(match(b, a + alias))
        }
        assertIs<RoadMatch.Choose>(match(listOf("EP5", "第5集", "EP6")))
    }

    @Test fun compositeLabelsCannotIdentifyOneEpisodeOnEitherRoad() {
        val ambiguous = listOf(
            "EP5 / EP6", "第5集 第6集", "EP5-EP6", "第5集 / SP1", "EP5 第6集", "EP 5 (SP1)",
            "EP5 / EP6.mp4", "EP5-EP6.mkv", "EP5 - EP6.", "EP5 / 特别篇第1集",
            "5 / EP6", "#5 - #6", "EP5-6", "第5集～第6集",
        )
        for (label in ambiguous) {
            assertIs<RoadMatch.Choose>(match(listOf(label)), label)
            assertIs<RoadMatch.Choose>(match(a, listOf(label), 0), label)
        }
        for (alias in listOf("EP4 / EP5", "SP1 / EP5", "第4集 第5集", "EP4-5", "EP4 / EP5.mp4")) {
            assertIs<RoadMatch.Choose>(match(b + alias), alias)
            assertIs<RoadMatch.Choose>(match(b, a + alias), alias)
        }
        for (label in listOf("EP5", "EP5 Story 5", "第5集 1080P", "EP5 2024", "EP5 - 1080P", "EP5 - 4K")) {
            assertEquals(RoadMatch.Same(0), match(listOf(label, "EP3 / EP4")), label)
        }
    }

    @Test fun numberedSpecialWithAPrefixIsOnlyOneMarker() {
        for (special in listOf("特别篇第1集", "特別篇 第1話", "SP 第1集", "SP EP1", "SP #1")) {
            val target = listOf("EP1", special)
            assertEquals(RoadMatch.Same(0), match(target, index = 0), special)
            assertEquals(RoadMatch.Same(1), match(target, b, 0), special)
        }
    }

    @Test fun catalogConflictsAreNotResolvedByASingleTitleOrLegacyKey() {
        val labels = listOf("EP5 Story 5")
        val conflicts = listOf(
            regular + regular[5].copy(sortNumber = 5.0),
            regular + regular[5].copy(epNumber = 5.0),
            regular + regular[5].copy(bgmEpId = 5),
            regular + regular[4],
            listOf(regular[4].copy(bgmEpId = 0)),
        )
        conflicts.forEach { assertIs<RoadMatch.Choose>(match(labels, labels, 0, it)) }
        val ambiguous = regular.map { if (it.bgmEpId == 6L) it.copy(sortNumber = 5.0) else it }
        assertIs<RoadMatch.Choose>(match(labels, labels, 0, ambiguous))
        val anonymous = listOf(regular.first().copy(bgmEpId = 100_000_000, episodeType = 1))
        assertIs<RoadMatch.Choose>(match(listOf("SP1"), listOf("SP1"), 0, anonymous))
    }

    @Test fun navigationSkipsEmptyAlternativesAndWrapsOnlyOnce() {
        assertNull(nextPlayableRoad(0, emptyList()))
        assertNull(nextPlayableRoad(0, listOf(4)))
        assertNull(nextPlayableRoad(0, listOf(4, 0)))
        assertEquals(0, nextPlayableRoad(1, listOf(8, 7, 0)))
        assertEquals(2, nextPlayableRoad(0, listOf(7, 0, 8, 8)))
    }

    @Test fun longReversedCatalogUsesRealRowAndSupportsCancellation() {
        val entries = (1..1000).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") }
        val titles = entries.map { "EP${it.bgmEpId}" }
        assertEquals(RoadMatch.Same(2), match(titles.reversed(), titles, 997, entries))
        var checks = 0
        kotlin.test.assertFailsWith<kotlin.coroutines.cancellation.CancellationException> {
            matchRoadEpisode(42, entries, titles, 997, titles.reversed()) {
                if (++checks == 5) throw kotlin.coroutines.cancellation.CancellationException("superseded")
            }
        }
    }
}
