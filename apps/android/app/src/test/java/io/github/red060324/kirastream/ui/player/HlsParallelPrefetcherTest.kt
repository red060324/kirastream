package io.github.red060324.kirastream.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsParallelPrefetcherTest {

    @Test
    fun parseMasterPlaylist_selectsHighestBandwidthVariant() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080
            1080p/index.m3u8
        """.trimIndent()

        val parsed = HlsParallelPrefetcher.parseM3u8Playlist("https://cdn.example.com/anime/master.m3u8", m3u8)
        assertTrue(parsed is ParsedM3u8.Master)
        assertEquals(
            "https://cdn.example.com/anime/1080p/index.m3u8",
            (parsed as ParsedM3u8.Master).bestVariantUrl,
        )
    }

    @Test
    fun parseMediaPlaylist_resolvesRelativeAndAbsoluteSegments() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:5.0,
            seg_000.ts
            #EXTINF:5.5,
            /chunks/seg_001.ts
            #EXTINF:4.5,
            https://other.cdn.com/seg_002.ts
        """.trimIndent()

        val parsed = HlsParallelPrefetcher.parseM3u8Playlist("https://cdn.example.com/v1/ep1/index.m3u8", m3u8)
        assertTrue(parsed is ParsedM3u8.Media)
        val segs = (parsed as ParsedM3u8.Media).segments
        assertEquals(3, segs.size)
        assertEquals("https://cdn.example.com/v1/ep1/seg_000.ts", segs[0].url)
        assertEquals(0L, segs[0].startTimeMs)
        assertEquals(5_000L, segs[0].durationMs)

        assertEquals("https://cdn.example.com/chunks/seg_001.ts", segs[1].url)
        assertEquals(5_000L, segs[1].startTimeMs)
        assertEquals(5_500L, segs[1].durationMs)

        assertEquals("https://other.cdn.com/seg_002.ts", segs[2].url)
        assertEquals(10_500L, segs[2].startTimeMs)
    }

    @Test
    fun jumpSevenMinutesSkipsOldWindow() {
        val segments = (0..200).map { HlsSegmentEntry(it, "$it.ts", it * 5000L, 5000L) }
        assertEquals(86, HlsParallelPrefetcher.selectPrefetchWindow(segments, 420000L, false).first().index)
        assertEquals(2, HlsParallelPrefetcher.selectPrefetchWindow(segments, 0L, true).first().index)
    }

    @Test
    fun selectPrefetchWindow_skipsCurrentSegmentAndCapsByDurationAndCount() {
        // 20 segments of 6s each (= 120s total)
        val segments = (0 until 20).map { i ->
            HlsSegmentEntry(
                index = i,
                url = "https://cdn.example.com/seg_$i.ts",
                startTimeMs = i * 6_000L,
                durationMs = 6_000L,
            )
        }

        // At 13s we are inside segment index 2 (12s..18s).
        // Skip both index 2 (playing) and index 3 (next up for ExoPlayer), start at index 4.
        // Wi-Fi target = 45s -> 8 segments (8 * 6s = 48s >= 45s), indices 4..11.
        val wifiTargets = HlsParallelPrefetcher.selectPrefetchWindow(segments, positionMs = 13_000L, isMetered = false)
        assertEquals(8, wifiTargets.size)
        assertEquals(4, wifiTargets.first().index)
        assertEquals(11, wifiTargets.last().index)

        // Metered target = 25s (max 5 segments) -> 5 * 6s = 30s >= 25s -> indices 4..8.
        val meteredTargets = HlsParallelPrefetcher.selectPrefetchWindow(segments, positionMs = 13_000L, isMetered = true)
        assertEquals(5, meteredTargets.size)
        assertEquals(4, meteredTargets.first().index)
        assertEquals(8, meteredTargets.last().index)
    }
}
