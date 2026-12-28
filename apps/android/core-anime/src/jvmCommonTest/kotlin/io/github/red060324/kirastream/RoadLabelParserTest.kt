package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.rule.ApiChapterConfig
import io.github.red060324.kirastream.data.rule.ApiRuleExtractor
import io.github.red060324.kirastream.data.rule.KazumiHtmlExtractor
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.policy.RoadMatch
import io.github.red060324.kirastream.domain.policy.matchRoadEpisode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RoadLabelParserTest {
    @Test fun missingTitlesStayUntrustedAfterFilteringBadLinks() {
        val base = "https://example.invalid/"
        val entries = (1..5).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") }
        val html = (1..4).joinToString("") { "<a href='/$it'>EP$it</a>" } +
            "<a href='#'></a><a href='/5'></a>"
        val rule = KazumiRule(name = "Local", baseURL = base, chapterResult = "//a")
        val parsed = listOf(
            KazumiHtmlExtractor.parseChapterRoads(html, rule),
            ApiRuleExtractor.parseChapters(
                """{"data":{"roads":[{"episodes":[{},{},{},{},{"url":"/5"}]}]}}""",
                ApiChapterConfig(), base,
            ),
            ApiRuleExtractor.parseChapters(
                """{"links":"####$/5"}""",
                ApiChapterConfig(format = "delimited", roadEpisodesPath = "$.links"), base,
            ),
        )
        parsed.forEach { roads ->
            val labels = roads.single().episodes.map { it.title }
            assertEquals("第 5 话", labels.last())
            assertIs<RoadMatch.Choose>(matchRoadEpisode(42, entries, listOf("EP5"), 0, labels))
            assertEquals(RoadMatch.Same(labels.lastIndex),
                matchRoadEpisode(42, entries, listOf("第5集"), 0, labels.dropLast(1) + "EP5"))
        }
        assertEquals(listOf(5, 1, 1), parsed.map { it.single().episodes.size })
    }
}
