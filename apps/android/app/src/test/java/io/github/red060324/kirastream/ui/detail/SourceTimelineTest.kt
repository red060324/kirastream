package io.github.red060324.kirastream.ui.detail

import io.github.red060324.kirastream.data.rule.RuleSearchHit
import io.github.red060324.kirastream.data.rule.searchAliases
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceTimelineTest {
    @Test fun aliasFallbackAndManualSearchMeasureIndependentRounds() = runTest {
        var now = 0L
        val hit = RuleSearchHit("A", "title", "detail")
        val attempts = mutableListOf<String>()
        val first = searchAliases(listOf("title", "alias"), { true }, { now }) { word ->
            attempts.add(word)
            if (word == "title") {
                now += 900
                Result.failure(IllegalStateException())
            } else {
                now += 20
                Result.success(listOf(hit))
            }
        }!!
        val second = searchAliases(listOf("B"), { true }, { now }) { word ->
            attempts.add(word)
            now += 100
            Result.success(listOf(hit.copy(ruleName = "B")))
        }!!
        assertEquals(listOf("title", "alias", "B"), attempts)
        assertEquals(listOf(100L, 920L), rankSources(listOf(first, second)) {
            SourceSearchStatus.SUCCESS to it.elapsedMs
        }.map { it.elapsedMs })

        now += 12_000
        val retry = searchAliases(listOf("A"), { true }, { now }) {
            now += 240
            Result.success(listOf(hit))
        }
        assertEquals(240L, retry?.elapsedMs)
    }
}
