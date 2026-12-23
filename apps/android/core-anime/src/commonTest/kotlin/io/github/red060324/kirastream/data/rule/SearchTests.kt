package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SearchAliasesTest {
    private fun hit(title: String, path: String) = RuleSearchHit("src", title, path)
    private val target = TitleTarget("星旅 第二季", "", listOf("星旅Ⅱ"))

    @Test
    fun wrongSeasonContinuesAndExactSecondTitleSortsFirst() = runTest {
        val calls = mutableListOf<String>()
        val result = searchAliases(listOf("星旅 第二季", "星旅Ⅱ"), { true }, { calls.size * 10L }, target) { kw ->
            calls += kw
            Result.success(if (kw == "星旅 第二季") listOf(hit("星旅 第一季", "/s1")) else listOf(hit("星旅Ⅱ", "/s2")))
        }
        assertNotNull(result)
        assertEquals(listOf("星旅 第二季", "星旅Ⅱ"), calls)
        assertTrue(result.matched)
        assertNull(result.failure)
        assertEquals(listOf("/s2", "/s1"), result.hits.map { it.detailUrl })
        assertEquals("星旅Ⅱ", result.keyword)
    }

    @Test
    fun errorRetainsCandidatesAndStops() = runTest {
        val err = IllegalStateException("boom")
        val calls = mutableListOf<String>()
        val result = searchAliases(listOf("星旅 第二季", "星旅Ⅱ", "星旅"), { true }, { 5L }, target) { kw ->
            calls += kw
            if (kw == "星旅 第二季") Result.success(listOf(hit("星旅 第一季", "/s1"))) else Result.failure(err)
        }
        assertNotNull(result)
        assertEquals(listOf("星旅 第二季", "星旅Ⅱ"), calls)
        assertFalse(result.matched)
        assertSame(err, result.failure)
        assertEquals(listOf("/s1"), result.hits.map { it.detailUrl })
    }

    @Test
    fun conflictingSameAddressNotMatchedAndDuplicatesDedup() = runTest {
        val result = searchAliases(listOf("星旅 第二季", "星旅Ⅱ"), { true }, { 0L }, target) { kw ->
            if (kw == "星旅 第二季") {
                Result.success(listOf(hit("星旅 第一季", "/same"), hit("星旅 第一季", "/dup")))
            } else {
                Result.success(listOf(hit("星旅Ⅱ", "/same"), hit("星旅 第一季", "/dup")))
            }
        }
        assertNotNull(result)
        assertFalse(result.matched)
        assertEquals(listOf("/same", "/dup"), result.hits.map { it.detailUrl }.distinct())
        assertEquals(1, result.hits.count { it.detailUrl == "/dup" })
    }

    @Test
    fun singleWordRetryMergesPreviousCandidates() = runTest {
        val prev = listOf(hit("星旅 剧场版", "/ova"), hit("星旅Ⅱ", "/s2"))
        val result = searchAliases(listOf("星旅"), { true }, { 12L }, target, previous = prev) {
            Result.success(listOf(hit("星旅Ⅱ", "/s2"), hit("星旅 第二季", "/s2-alt")))
        }
        assertNotNull(result)
        assertTrue(result.matched)
        assertEquals(setOf("/ova", "/s2", "/s2-alt"), result.hits.map { it.detailUrl }.toSet())
        assertEquals(3, result.hits.size)
        assertEquals("星旅", result.keyword)
    }

    @Test
    fun staleReturnsNull() = runTest {
        val current = false
        val result = searchAliases(listOf("星旅 第二季"), { current }, { 0L }, target) {
            Result.success(listOf(hit("星旅 第二季", "/s2")))
        }
        assertNull(result)
    }

    @Test
    fun qualifiersAndMeaningfulNumbers() {
        val series = TitleTarget("星旅 第二季", "Star Trip S2", listOf("星旅", "星旅Ⅱ"))
        assertTrue(TitleTarget("星旅", "Star Trip Movie", emptyList()).rank("星旅") >= 2)
        assertTrue(TitleTarget("星旅 (2020)", "", emptyList()).rank("星旅") < 2)
        assertTrue(TitleTarget("2001 Space Odyssey", "", emptyList()).rank("Space Odyssey (2001)") >= 2)
        assertTrue(TitleTarget("星旅 OVA", "", emptyList()).rank("星旅 总集篇") >= 2)
        for (title in listOf("星旅 S2", "星旅 第2季", "星旅 第二季", "Star Trip S2", "星旅Ⅱ"))
            assertTrue(series.rank(title) < 2, title)
        for (title in listOf("星旅", "星旅 第一季", "星旅 第二季 剧场版", "星旅 第二季 OVA", "星旅 第二季 总集篇"))
            assertTrue(series.rank(title) >= 2, title)
        assertTrue(TitleTarget("星旅 (2020)", "", emptyList()).rank("星旅 (2021)") >= 2)
        assertEquals(listOf("86", "Eighty Six"), TitleTarget("86", "８６", listOf("Eighty Six", "eightY  six")).words)
        assertTrue(TitleTarget("86", "", emptyList()).rank("87") >= 2)
    }

    @Test
    fun requestBudgetAndIndependentClocks() = runTest {
        val words = listOf("a", "b", "c", "d")
        val calls = mutableListOf<String>()
        val first = searchAliases(words, { true }, { calls.size * 150L }, target) {
            calls += it
            Result.success(
                when (it) {
                    "a" -> listOf(hit("其他", "a"))
                    "b" -> listOf(hit("其他", "a"), hit("其他", "b"))
                    else -> emptyList()
                },
            )
        }!!
        assertEquals(words.take(3), calls)
        assertEquals(listOf("a", "b"), first.hits.map { it.detailUrl })
        assertEquals(450L, first.elapsedMs)
        var time = 12000L
        val second = searchAliases(words, { true }, { time }, target) {
            time += 240
            Result.success(listOf(hit("星旅 S2", "a")))
        }!!
        assertTrue(second.matched)
        assertEquals(240L, second.elapsedMs)
        assertEquals("a", second.hits.single().detailUrl)
    }

    @Test
    fun normalizedQueriesAndRecoveryAreBounded() = runTest {
        val series = TitleTarget("86", "８６", listOf("Eighty Six", "eightY  six"))
        val calls = mutableListOf<String>()
        val empty = searchAliases(series.words, { true }, target = series) {
            calls += it
            Result.success(emptyList())
        }!!
        assertEquals(listOf("86", "Eighty Six"), calls)
        assertTrue(empty.hits.isEmpty())
        assertFalse(empty.matched)

        val ambiguous = rankedSearch(target, "first", listOf(hit("星旅 第一季", "a"), hit("星旅 第二季", "a")))
        val recovery = searchAliases(listOf("first"), { true }, target = target, previous = ambiguous.evidence) {
            Result.success(listOf(hit("星旅 第二季", "a")))
        }!!
        assertFalse(recovery.matched)
        assertEquals(1, recovery.hits.size)
    }

    @Test
    fun chineseAliasesAndTrailingPunctuationPrioritizedOverRomaji() = runTest {
        val kaguya = TitleTarget(
            primary = "超辉夜姬！",
            original = "超かぐや姫！",
            aliases = listOf(
                "超辉夜姬！",
                "超かぐや姫！",
                "Chou Kaguya-hime!",
                "Cosmic Princess Kaguya!",
                "超时空辉夜姬！",
                "超時空輝耀姬！",
            ),
        )
        assertEquals(listOf("超辉夜姬", "超时空辉夜姬", "超時空輝耀姬"), kaguya.words)

        // Middle punctuation (Re:, Fate/) must stay intact while only trailing punctuation is stripped
        val reZero = TitleTarget("Re:从零开始的异世界生活！", "Re:ゼロから始める異世界生活", emptyList())
        assertEquals("Re:从零开始的异世界生活", reZero.words.first())

        // When all fallback keywords return empty, UI displays the primary Chinese keyword rather than last fallback
        val calls = mutableListOf<String>()
        val noResult = searchAliases(listOf("超辉夜姬", "超かぐや姫", "Chou Kaguya-hime"), { true }, target = kaguya) { kw ->
            calls += kw
            Result.success(emptyList())
        }!!
        assertEquals(listOf("超辉夜姬", "超かぐや姫", "Chou Kaguya-hime"), calls)
        assertEquals("超辉夜姬", noResult.keyword)
    }
}
