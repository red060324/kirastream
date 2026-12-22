package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.resolveEpisode
import io.github.red060324.kirastream.domain.model.resumeIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResolvedEpisodeTest {
    private val entries = (1..101).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") }

    @Test
    fun resumeCannotJumpToAnUnrelatedEpisode() {
        assertEquals(1, resumeIndex("第2集", listOf("第3集", "EP2"), 42, entries))
        assertNull(resumeIndex("第2集", listOf("第3集", "第4集"), 42, entries))
        assertNull(resumeIndex("第2集", listOf("第2集", "第2集"), 42, entries))
        assertNull(resumeIndex("", listOf(""), 42, entries))
    }

    @Test
    fun duplicateOrConflictingNumbersDoNotShareLegacyKey() {
        val dup = listOf(entries[0], entries[1].copy(epNumber = 1.0))
        assertNotEquals(resolveEpisode(42, "Story 1", 0, dup).key, resolveEpisode(42, "Story 2", 1, dup).key)
        assertNull(resolveEpisode(42, "2 Story 1", 0, entries).episode)
    }

    @Test
    fun indexDoesNotChangeIdentity() {
        assertEquals(4204L, resolveEpisode(42, "第04集", 2, entries).key)
        assertEquals(4204L, resolveEpisode(42, "EP4", 87, entries).key)
        assertEquals(4299L, resolveEpisode(42, "99", 0, entries).key)
        assertNotEquals(4301L, resolveEpisode(42, "101", 100, entries).key)
        assertEquals(1_000_004_200_000_100L, resolveEpisode(42, "100", 99, entries).key)
        assertTrue(resolveEpisode(42, "SP1", 0, entries).key >= 8_000_000_000_000_000L)
        assertTrue(resolveEpisode(42, "第0集", 0, entries).key >= 8_000_000_000_000_000L)
    }

    @Test
    fun prefersTitleAndIsolatesAmbiguity() {
        val merged = listOf(entries[0].copy(sortNumber = 13.0), entries[12])
        assertNull(resolveEpisode(42, "13", 0, merged).episode)
        assertEquals(1L, resolveEpisode(42, "13 Story 1", 0, merged).episode?.bgmEpId)
    }
}
