package io.github.red060324.kirastream.ui.detail

import io.github.red060324.kirastream.data.rule.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SourceTimingTest {
    @Test fun aliasesAndReplacement() = runTest {
        var now = 0L
        val hit = RuleSearchHit("A", "title", "detail")
        val words = mutableListOf<String>()
        val first = searchAliases(listOf("title","alias"), { true }, { now }) {
            words.add(it)
            if (it == "title") { now += 900; Result.success(emptyList()) }
            else { now += 20; Result.success(listOf(hit)) }
        }
        assertEquals(920L, first?.elapsedMs)
        assertEquals(listOf("title","alias"), words)
        var active = true
        assertNull(searchAliases(listOf("title"), { active }) {
            active = false
            Result.success(listOf(hit))
        })
        assertNull(searchAliases(listOf("new"), { true }) { Result.success(emptyList()) }?.elapsedMs)
        assertNull(searchAliases(listOf("new"), { true }) { Result.failure(Exception()) }?.elapsedMs)
    }

    @Test fun tieUsesInstallationOrder() {
        val installed = listOf("A","B","C","D","E","F")
        val states = linkedMapOf(
            "B" to (SourceSearchStatus.SUCCESS to 320L),
            "A" to (SourceSearchStatus.SUCCESS to 320L),
            "C" to (SourceSearchStatus.SUCCESS to null),
            "D" to (SourceSearchStatus.ERROR to null),
            "E" to (SourceSearchStatus.NO_RESULT to null),
            "F" to (SourceSearchStatus.PENDING to null)
        )
        assertEquals(listOf("A","B","C","F","E","D"), rankSources(installed) { states.getValue(it) })
        states["B"] = SourceSearchStatus.SUCCESS to 100L
        assertEquals("B", rankSources(installed) { states.getValue(it) }.first())
        assertEquals("A", installed.first())
    }

    @Test fun incrementalMatchesPrecedeFasterCandidates() {
        val names = listOf("A","B","C","D","E","F","G")
        val states = mutableMapOf<String,Pair<SourceSearchStatus,Long?>>(
            "C" to (SourceSearchStatus.CANDIDATE to 90L),
            "E" to (SourceSearchStatus.CHALLENGE to null),
            "F" to (SourceSearchStatus.NO_RESULT to null),
            "G" to (SourceSearchStatus.ERROR to null),
        )
        fun order() = rankSources(names) { states[it] ?: (SourceSearchStatus.PENDING to null) }
        assertEquals("C",order().first())
        states["B"] = SourceSearchStatus.SUCCESS to 300L
        assertEquals("B",order().first())
        states["A"] = SourceSearchStatus.SUCCESS to 450L
        assertEquals(listOf("B","A","C","D","E","F","G"),order())
        states["A"] = SourceSearchStatus.SUCCESS to 200L
        assertEquals(names,order())
        states["C"] = SourceSearchStatus.CANDIDATE to null
        assertEquals(names,order())
    }
}
