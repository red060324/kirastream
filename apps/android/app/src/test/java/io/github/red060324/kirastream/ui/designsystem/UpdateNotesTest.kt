package io.github.red060324.kirastream.ui.designsystem

import org.junit.Assert.*
import org.junit.Test

class UpdateNotesTest {
    @Test fun preserveMeaningAndOrder() {
        assertEquals(listOf("甲；", "乙。", "丙", "丁"), releaseNotes("甲；乙。；丙\n\n丁"))
        assertEquals(listOf("https://example.org/a;b"), releaseNotes("https://example.org/a;b"))
        assertTrue(releaseNotes(" ；\n；").isEmpty())
        val input = (1..7).map { "第 $it 项。" }
        assertEquals(input, releaseNotes(input.joinToString("；")))
    }
}
