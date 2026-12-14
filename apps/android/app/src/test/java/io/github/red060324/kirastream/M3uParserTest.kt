package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.media.M3uParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    @Test
    fun `parse extracts EXTINF titles, groups, and stream URLs`() {
        val sample = """
            #EXTM3U
            #EXTINF:-1 group-title="自建片库",第一集 开端
            https://example.com/ep01.mp4
            #EXTINF:-1,第二集 旅途
            http://192.168.1.5:5244/d/anime/ep02.mkv
            # comment line ignored
            invalid-non-url
        """.trimIndent()

        val items = M3uParser.parse(sample)
        assertEquals(2, items.size)
        assertEquals("第一集 开端", items[0].title)
        assertEquals("自建片库", items[0].group)
        assertEquals("https://example.com/ep01.mp4", items[0].url)

        assertEquals("第二集 旅途", items[1].title)
        assertEquals("默认分组", items[1].group)
    }

    @Test
    fun `default CC playlist parses cleanly`() {
        val items = M3uParser.parse(M3uParser.DEFAULT_CC_PLAYLIST)
        assertEquals(3, items.size)
        assertTrue(items.all { it.url.startsWith("https://") })
    }
}
