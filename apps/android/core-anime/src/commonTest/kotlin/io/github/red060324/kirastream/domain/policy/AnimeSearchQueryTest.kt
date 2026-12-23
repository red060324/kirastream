package io.github.red060324.kirastream.domain.policy

import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.domain.model.AnimeStorageRegistration
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnimeSearchQueryTest {

    @Test
    fun parsesTagSyntaxWithCaseAndFullWidthColons() {
        assertEquals(AnimeSearchQuery(keyword = "", tag = "科幻"), AnimeSearchQuery.parse("tag:科幻"))
        assertEquals(AnimeSearchQuery(keyword = "", tag = "科幻"), AnimeSearchQuery.parse("tag：科幻"))
        assertEquals(AnimeSearchQuery(keyword = "", tag = "科幻"), AnimeSearchQuery.parse("TAG:科幻"))
        assertEquals(AnimeSearchQuery(keyword = "青春", tag = "校园"), AnimeSearchQuery.parse("tag:校园 青春"))
        assertEquals(AnimeSearchQuery(keyword = "", tag = "日常"), AnimeSearchQuery.parse("  tag:日常  "))
        assertEquals(AnimeSearchQuery(keyword = "", tag = ""), AnimeSearchQuery.parse("tag:"))
        assertEquals(AnimeSearchQuery(keyword = "", tag = ""), AnimeSearchQuery.parse("tag：   "))
        assertEquals(AnimeSearchQuery(keyword = "进击的巨人", tag = ""), AnimeSearchQuery.parse("进击的巨人"))
        assertTrue(AnimeSearchQuery.parse("   ").isEmpty)
        assertEquals("tag:科幻", AnimeSearchQuery.formatTagQuery(" 科幻 "))
    }

    @Test
    fun animeDomainRegistrationAndOfflinePayloadRoundTrip() {
        assertEquals("anime", AnimeDomainId.value)
        assertEquals(AnimeDomainId, AnimeStorageRegistration.domainId)
        val payload = AnimeOfflinePayload(
            bgmId = 428735L,
            episodeId = "bgm:428735:ep:5",
            episodeIndex = 4,
            episodeTitle = "第 5 话",
            requestUri = "https://cdn.example.com/ep5.m3u8",
            customCacheKey = "anime:428735:bgm:428735:ep:5",
            isHls = true,
            headers = mapOf("Referer" to "https://site.example.com/"),
        )
        val decoded = KtorApiJson.decodeFromString<AnimeOfflinePayload>(KtorApiJson.encodeToString(payload))
        assertEquals(payload, decoded)
    }
}
