package io.github.red060324.kirastream.data.rule

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecommendedKazumiRulesTest {

    @Test
    fun chineseAliasPrioritizedAheadOfEnglishAndJapanese() {
        val candidates = RecommendedKazumiRules.deriveSearchCandidates(
            primaryTitle = "超辉夜姬！",
            originalTitle = "超かぐや姫！",
            aliases = listOf("Chou Kaguya-hime!", "Cosmic Princess Kaguya!", "超时空辉夜姬！"),
        )

        val primaryIdx = candidates.indexOf("超辉夜姬")
        val cnAliasIdx = candidates.indexOf("超时空辉夜姬")
        val enAliasIdx = candidates.indexOf("Chou Kaguya-hime")
        val jpOrigIdx = candidates.indexOf("超かぐや姫")

        assertTrue(primaryIdx == 0, "Primary clean title must be first: $candidates")
        assertTrue(cnAliasIdx > 0, "Chinese alias must exist: $candidates")
        assertTrue(cnAliasIdx < enAliasIdx, "Chinese alias must precede English alias: $candidates")
        assertTrue(cnAliasIdx < jpOrigIdx, "Chinese alias must precede Japanese title: $candidates")
    }

    @Test
    fun isChineseCandidateRejectsJapaneseKanaAndLatin() {
        assertTrue(RecommendedKazumiRules.isChineseCandidate("超时空辉夜姬！"))
        assertFalse(RecommendedKazumiRules.isChineseCandidate("超かぐや姫！"))
        assertFalse(RecommendedKazumiRules.isChineseCandidate("Cosmic Princess Kaguya!"))
    }
}
