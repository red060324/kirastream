package io.github.red060324.kirastream.ui.player

import androidx.annotation.OptIn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.ContentMetadataMutations
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class PlayerRoadOfflineTest : PlayerRoadHarness() {
    private val cacheKey = "road-fixture-${System.nanoTime()}"
    private val localUri get() = "${fixture.url}offline/5.mp4"

    private fun store(title: String = "第5集", row: Int = 4, source: String = "", damaged: Boolean = false) {
        val bytes = if (damaged) ByteArray(128) else fixture.clip("5.mp4")
        val cache = app.offlineAnimeCache
        val length = bytes.size.toLong()
        val span = cache.startReadWrite(cacheKey, 0, length)
        try {
            val file = cache.startFile(cacheKey, 0, length)
            file.writeBytes(bytes)
            cache.commitFile(file, length)
            val metadata = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(metadata, length)
            cache.applyContentMetadataMutations(cacheKey, metadata)
        } finally {
            cache.releaseHoleSpan(span)
        }
        val offline = AnimeOfflinePayload(
            42, "4205", row, title, episodePageUrl = source, requestUri = localUri,
            customCacheKey = cacheKey, isHls = false,
        )
        fixture.downloaded = OfflineDownloadItem(
            cacheKey, AnimeDomainId, "42", "本地测试", "4205", title, state = DownloadState.COMPLETED,
            localRef = KtorApiJson.encodeToString(offline),
        )
    }

    @After fun clearCache() {
        unmount()
        app.offlineAnimeCache.removeResource(cacheKey)
    }

    private fun readyOffline() {
        await("offline cache") {
            main { player.currentMediaItem?.localConfiguration?.customCacheKey == cacheKey &&
                player.playbackState == Player.STATE_READY && player.currentPosition > 100 }
        }
    }

    private fun verifyDuplicate(title: String, row: Int, source: Int?) {
        val payload = fixture.launch(listOf(fixture.a, listOf("EP5", "第5集", "EP6")), initial = 3)
        store(title, row, source?.let { payload.roads[1].episodes[it].url }.orEmpty())
        show(payload)
        ready("0/3")
        switchTo(size = 3)
        await("picker") { hasText("切换到线路 2") }
        text("已下载的剧集优先播放离线版本").assertIsDisplayed()
        ui.onNode(androidx.compose.ui.test.hasText("第5集") and hasAnyAncestor(isDialog())).performClick()
        readyOffline()
        text("第5集 · 本地测试").assertIsDisplayed()
        capture("offline-$row")
        await("offline history") { history.historyFlow.value.firstOrNull()?.roadIndex == 1 }
        val saved = history.historyFlow.value.first()
        assertEquals(title, saved.episodeTitle)
        assertEquals(row, saved.episodeIndex)
        assertEquals(listOf("0/3"), fixture.resolves)
        assertFalse(fixture.requests.any { it.contains("offline") || it.startsWith("/1/") || it.endsWith("4205") })
        assertFalse(fixture.online.any { it.endsWith("4205") })
        controls()
        icon("下一集").performClick()
        ready("1/2")
        assertEquals(listOf("0/3", "1/2"), fixture.resolves)
        assertEquals(4206L, fixture.lookups.last())
    }

    @Test fun duplicateFromFirstRow() = verifyDuplicate("EP5", 0, 0)
    @Test fun duplicateFromSecondRow() = verifyDuplicate("第5集", 1, 1)
    @Test fun duplicateWithoutSource() = verifyDuplicate("第5集本地版", 4, null)

    private enum class Download { MISSING, VALID, DAMAGED, INVALID_METADATA, BLANK_URI }

    private fun delayed(download: Download) {
        val gate = CompletableDeferred<Unit>()
        fixture.beforeLookup = { if (it == 4205L) gate.await() }
        val payload = fixture.launch(listOf(fixture.a, listOf("EP5", "第5集")), initial = 3, hls = true)
        show(payload)
        ready("0/3")
        await("old danmaku socket") { fixture.connectedEpisodes.containsValue("/api/v1/ws/danmaku/4204") }
        switchTo(size = 2)
        await("picker") { hasText("切换到线路 2") }
        tap("EP5")
        await("pending") { fixture.lookups.last() == 4205L }
        fun assertNoTarget() {
            assertFalse(fixture.online.any { it.endsWith("4205") })
            assertFalse(fixture.requests.any { it.startsWith("/1/") || it.contains("offline") || it.endsWith("4205") })
            assertEquals(listOf("0/3"), fixture.resolves)
            assertFalse(fixture.saved.any { it.episodeId == 4205L })
        }
        ui.mainClock.advanceTimeBy(10_100)
        assertNoTarget()
        if (download != Download.MISSING) {
            store(damaged = download == Download.DAMAGED)
            val item = requireNotNull(fixture.downloaded)
            fixture.downloaded = when (download) {
                Download.INVALID_METADATA -> item.copy(localRef = "{")
                Download.BLANK_URI -> item.copy(localRef = item.localRef.replace(localUri, ""))
                else -> item
            }
        }
        main { gate.complete(Unit) }
        if (download == Download.MISSING) {
            ready("1/0")
            await("HLS, prefetch, socket and cloud", 16_000) {
                fixture.requests.count { it.endsWith(".m3u8") } >= 2 &&
                    fixture.requests.any { it.endsWith("/5.ts") } && fixture.connectedEpisodes.values.toList() == listOf("/api/v1/ws/danmaku/4205") &&
                    fixture.saved.any { it.episodeId == 4205L }
            }
            for (op in listOf("all", "read", "heat", "bucket", "write")) {
                assertTrue("$op missing", "$op:4205" in fixture.online)
            }
            return
        }
        if (download != Download.VALID) {
            await("dedicated offline error") { hasText(OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE) }
            text("切换下一线路").assertDoesNotExist()
            if (download == Download.DAMAGED) capture("offline-error")
            tap("重试")
            await("offline retry") { fixture.lookups.count { it == 4205L } == 2 &&
                hasText(OfflinePlaybackPolicy.OFFLINE_PLAYBACK_ERROR_MESSAGE) }
        } else readyOffline()
        ui.mainClock.advanceTimeBy(10_100)
        assertNoTarget()
    }

    @Test fun blockedLookupThenHit() = delayed(Download.VALID)
    @Test fun damagedDownloadCannotFallback() = delayed(Download.DAMAGED)
    @Test fun unreadableMetadataCannotFallback() = delayed(Download.INVALID_METADATA)
    @Test fun blankRequestUriCannotFallback() = delayed(Download.BLANK_URI)
    @Test fun blockedLookupThenOnlineHls() = delayed(Download.MISSING)

    @Test fun switchingOnlineToOfflineWithSameKeyClosesLiveConnection() {
        val gate = CompletableDeferred<Unit>()
        val bucket = CompletableDeferred<Unit>()
        fixture.beforeBucket = {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { bucket.await() }
            listOf(io.github.red060324.kirastream.domain.model.DanmakuItem(
                7, 4205, 1500, 0, io.github.red060324.kirastream.domain.model.DanmakuMode.TOP,
                "#FFFFFF", "STALE", "local",
            ))
        }
        show()
        ready("0/4")
        await("socket") { fixture.connections.size == 1 && fixture.online.contains("bucket:4205") }
        val calls = fixture.online.toList()
        store()
        fixture.beforeLookup = { gate.await() }
        switchTo()
        await("old socket closed") { fixture.lookups.size == 2 && fixture.connections.isEmpty() }
        main { gate.complete(Unit) }
        main { bucket.complete(Unit) }
        readyOffline()
        await("offline playback") { main { player.currentPosition > 1700 } }
        capture("offline-same")
        assertEquals(calls, fixture.online)
        assertEquals(1, fixture.requests.count { it.endsWith("/4205") })
        assertTrue(fixture.connections.isEmpty())
        assertEquals(listOf("0/4"), fixture.resolves)
        assertFalse(fixture.requests.any { it.contains("offline") || it.startsWith("/1/") })
    }

    @Test fun noRoadsInDirectAndLibraryPlayback() {
        val direct = PlaybackLaunchPayload(bgmId = 42, episodeId = 4205, streamUrl = "${fixture.url}direct/5.mp4")
        show(direct)
        await("direct") { main { player.isPlaying } }
        icon("切换线路").assertDoesNotExist()
        icon("更多").performClick()
        tap("重试当前集")
        await("retry direct") { fixture.lookups.size == 2 && main { player.isPlaying } }
        unmount()
        store()
        fixture.downloaded = null
        show(direct.copy(isOfflinePlayback = true, streamUrl = localUri, offlineCacheKey = cacheKey))
        readyOffline()
        icon("切换线路").assertDoesNotExist()
        icon("更多").performClick()
        tap("重试当前集")
        await("retry local") { fixture.lookups.size == 4 }
        readyOffline()
        assertTrue(fixture.resolves.isEmpty())
        assertFalse(fixture.requests.any { it.contains("offline") })
    }
}
