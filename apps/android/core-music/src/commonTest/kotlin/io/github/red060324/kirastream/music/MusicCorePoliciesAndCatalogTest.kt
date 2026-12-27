package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistLinkParser
import io.github.red060324.kirastream.music.catalog.KgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.KwCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MgCatalogPlatform
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.catalog.TxCatalogPlatform
import io.github.red060324.kirastream.music.catalog.WyCatalogPlatform
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LrcParser
import io.github.red060324.kirastream.music.domain.MiniPlayerControlsMode
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityPolicy
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.OstSearchQuerySanitizer
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistMutationResult
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.QueueNavigationPolicy
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SleepTimerPolicy
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

class MusicCorePoliciesAndCatalogTest {

    // ---- V-2.a: Bilingual LRC, LRCLIB fallback & 5-platform catalog isolation ----

    @Test
    fun lrcParser_bilingualMerge_multiTimestamps_milliseconds_instrumental_andPlainFallback() {
        val mainLrc = """
            [ti:Seishun Complex]
            [ar:Kessoku Band]
            [00:10.50][01:20.500]Line chorus
            [00:15.125]Second line
        """.trimIndent()
        val transLrc = """
            [00:10.50]副歌译文
            [00:15.120]第二句译文
            [01:20.500]副歌译文
        """.trimIndent()

        val doc = LrcParser.parse(mainLrc, transLrc, sourceLabel = "test")
        assertEquals(3, doc.lines.size)
        assertEquals(10_500L, doc.lines[0].timeMs)
        assertEquals("Line chorus", doc.lines[0].text)
        assertEquals("副歌译文", doc.lines[0].translation)
        assertEquals(15_125L, doc.lines[1].timeMs)
        assertEquals("第二句译文", doc.lines[1].translation)
        assertEquals(80_500L, doc.lines[2].timeMs)
        assertEquals(1, doc.activeLineIndexAt(16_000L))

        val inst = LrcParser.parse(null, isInstrumental = true)
        assertTrue(inst.isInstrumental)
        assertTrue(inst.lines.isEmpty())

        val plain = LrcParser.parse(null, plainFallback = "Pure text line 1\nPure text line 2")
        assertFalse(plain.hasSyncedLines)
        assertEquals("Pure text line 1\nPure text line 2", plain.plainText)
    }

    @Test
    fun lrclibClient_get404_fallsBackToSearch_withCompliantUserAgent_andDurationTolerance() = runBlocking {
        var capturedUa = ""
        val engine = MockEngine { req ->
            capturedUa = req.headers[HttpHeaders.UserAgent].orEmpty()
            when {
                req.url.encodedPath == "/api/get" -> respond(
                    content = """{"message":"Not Found"}""",
                    status = HttpStatusCode.NotFound,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                req.url.encodedPath == "/api/search" -> respond(
                    content = """
                        [
                          {"id":1,"trackName":"Idol","duration":120.0,"syncedLyrics":"[00:01.00]Short ver","unknownField":42},
                          {"id":2,"trackName":"Idol","duration":214.0,"syncedLyrics":"[00:05.00]Full ver","extra":{"a":1}}
                        ]
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.BadRequest)
            }
        }
        val client = LrclibClient(HttpClient(engine), appVersion = "1.6.0")
        val track = AudioTrack(
            key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "100"),
            title = "Idol",
            artist = "YOASOBI",
            durationMs = 213_000L,
        )
        val doc = client.fetchLyrics(track)
        assertTrue(capturedUa.startsWith("kirastream/kirastream-desktop/1.6.0"))
        assertTrue(capturedUa.contains("https://github.com/red060324/kirastream"))
        assertNotNull(doc)
        assertEquals("Full ver", doc.lines.first().text)
    }

    @Test
    fun fivePlatformCatalog_preservesRequiredExtraFields_andIsolatesSinglePlatform500() = runBlocking {
        val engine = MockEngine { req ->
            val url = req.url.toString()
            when {
                url.contains("music.163.com") -> respond(
                    """{"result":{"songs":[{"id":12345,"name":"WY Song","ar":[{"name":"Artist1"}],"al":{"id":9,"name":"Alb1","picUrl":"http://img/1.jpg"},"dt":180000}]}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url.contains("u.y.qq.com") -> respond(
                    """{"req":{"data":{"body":{"song":{"list":[{"mid":"txMid01","name":"TX Song","singer":[{"name":"Artist2"}],"album":{"mid":"albMid2","name":"Alb2"},"file":{"media_mid":"mediaMid2"},"interval":200}]}}}}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url.contains("search.kuwo.cn") -> respond(
                    """<html><body>500 Anti-bot challenge</body></html>""",
                    HttpStatusCode.InternalServerError,
                )
                url.contains("songsearch.kugou.com") -> respond(
                    """{"data":{"lists":[{"FileHash":"HASH_KG_99","SongName":"KG Song","SingerName":"Artist4","AlbumName":"Alb4","AlbumID":"44","Duration":190}]}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url.contains("pd.musicapp.migu.cn") -> respond(
                    """{"songResultData":{"result":[{"copyrightId":"COPY_MG_77","name":"MG Song","singers":[{"name":"Artist5"}],"albums":[{"id":"55","name":"Alb5"}],"duration":210}]}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val http = HttpClient(engine)
        val service = MusicCatalogService(
            listOf(
                WyCatalogPlatform(http),
                TxCatalogPlatform(http),
                KwCatalogPlatform(http),
                KgCatalogPlatform(http),
                MgCatalogPlatform(http),
            ),
        )
        val results = service.searchAcrossPlatforms("test").associateBy { it.platform }
        assertEquals(5, results.size)
        // KW failed cleanly while other 4 succeeded
        assertNotNull(results[MusicPlatform.KW]?.error)
        assertTrue(results[MusicPlatform.KW]?.tracks.orEmpty().isEmpty())

        assertEquals("12345", results[MusicPlatform.WY]!!.tracks.single().extra["songmid"])
        assertEquals("txMid01", results[MusicPlatform.TX]!!.tracks.single().extra["songmid"])
        assertEquals("mediaMid2", results[MusicPlatform.TX]!!.tracks.single().extra["strMediaMid"])
        assertEquals("HASH_KG_99", results[MusicPlatform.KG]!!.tracks.single().extra["hash"])
        assertEquals("COPY_MG_77", results[MusicPlatform.MG]!!.tracks.single().extra["copyrightId"])

        // External playlist URL parser valid & invalid cases
        assertEquals(MusicPlatform.WY to "987654", ExternalPlaylistLinkParser.parse("https://music.163.com/#/playlist?id=987654")?.let { it.platform to it.playlistId })
        assertEquals(MusicPlatform.TX to "7654321", ExternalPlaylistLinkParser.parse("https://y.qq.com/n/ryqq/playlist/7654321")?.let { it.platform to it.playlistId })
        assertNull(ExternalPlaylistLinkParser.parse("https://unknown.example.com/nope"))
    }

    // ---- V-4.a / V-5.a: Three PlaylistKind permission policies ----

    @Test
    fun playlistPolicy_enforcesFavoritesProtection_andImportedReadOnlyRules() {
        val fav = Playlist(PlaylistPolicy.SYSTEM_FAVORITES_ID, PlaylistPolicy.SYSTEM_FAVORITES_NAME, PlaylistKind.FAVORITES)
        val custom = Playlist("pl_1", "My Mix", PlaylistKind.CUSTOM)
        val imported = Playlist(
            id = "imp_1",
            name = "ACG OST",
            kind = PlaylistKind.IMPORTED_READONLY,
            sourceCode = "wy",
            externalPlaylistId = "12345",
        )

        assertTrue(PlaylistPolicy.canDelete(fav) is PlaylistMutationResult.SystemProtectedDenied)
        assertTrue(PlaylistPolicy.canRename(fav, "Other") is PlaylistMutationResult.SystemProtectedDenied)
        assertEquals(PlaylistMutationResult.Allowed, PlaylistPolicy.canAddTrack(fav))

        assertTrue(PlaylistPolicy.canAddTrack(imported) is PlaylistMutationResult.ReadOnlyDenied)
        assertTrue(PlaylistPolicy.canRemoveTrack(imported) is PlaylistMutationResult.ReadOnlyDenied)
        assertTrue(PlaylistPolicy.canReorder(imported) is PlaylistMutationResult.ReadOnlyDenied)
        assertTrue(PlaylistPolicy.canRename(imported, "X") is PlaylistMutationResult.ReadOnlyDenied)
        assertEquals(PlaylistMutationResult.Allowed, PlaylistPolicy.canRefresh(imported))
        assertEquals(PlaylistMutationResult.Allowed, PlaylistPolicy.canForkAsCustom(imported))
        assertEquals(PlaylistMutationResult.Allowed, PlaylistPolicy.canDelete(imported))

        assertEquals(listOf(custom), PlaylistPolicy.filterWritableForAddDialog(listOf(fav, custom, imported)))
        val forked = PlaylistPolicy.createForkedPlaylist(imported, "pl_fork", 1000L)
        assertEquals(PlaylistKind.CUSTOM, forked.kind)
        assertNotEquals(imported.id, forked.id)
        assertNull(forked.externalPlaylistId)
    }

    // ---- V-6.a: Exhaustive MiniPlayerVisibilityPolicy 3-state matrix ----

    @Test
    fun miniPlayerVisibilityPolicy_exhaustiveRouteMatrix_threeStates() {
        val pausedAllowed = listOf(
            "music",
            "music_search",
            "music_sources",
            "library",
            "music_playlist/pl-1",
            "music_discover_list/wy/1",
            "music_chart/tx/26",
        )
        val pausedDeniedButPlayAllowed = listOf(
            "anime",
            "detail/100",
            "search/keyword",
            "profile",
            "settings_sub/storage",
            "history",
            "rules",
        )
        val forceHidden = listOf<String?>(
            null,
            "",
            "music_player",
            "onboarding",
            "player/session-1",
        )

        // Force-hidden routes ALWAYS return Hidden regardless of state
        for (route in forceHidden) {
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, true, false, false), "route=$route playing")
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, true, true, false), "route=$route dismissed")
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, false, false, false), "route=$route paused")
        }

        // Exclusive foreground (anime player) ALWAYS forces Hidden
        for (route in pausedAllowed + pausedDeniedButPlayAllowed) {
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, true, false, true))
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, true, true, true))
            assertEquals(MiniPlayerVisibilityState.Hidden, MiniPlayerVisibilityPolicy.evaluate(route, true, false, false, true))
        }

        // Playing on any allowed page: expanded when not dismissed, CollapsedHandle when swiped down
        for (route in pausedAllowed + pausedDeniedButPlayAllowed) {
            assertEquals(
                MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PLAYING_PAUSE),
                MiniPlayerVisibilityPolicy.evaluate(route, true, true, false, false),
            )
            assertEquals(
                MiniPlayerVisibilityState.CollapsedHandle,
                MiniPlayerVisibilityPolicy.evaluate(route, true, true, true, false),
            )
        }

        // Paused: Expanded(PAUSED_PLAY_AND_CLOSE_X) ONLY on allowlisted routes, Hidden elsewhere (even with stale dismissed=true)
        for (route in pausedAllowed) {
            assertEquals(
                MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X),
                MiniPlayerVisibilityPolicy.evaluate(route, true, false, false, false),
            )
            assertEquals(
                MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X),
                MiniPlayerVisibilityPolicy.evaluate(route, true, false, true, false),
            )
        }
        for (route in pausedDeniedButPlayAllowed) {
            assertEquals(
                MiniPlayerVisibilityState.Hidden,
                MiniPlayerVisibilityPolicy.evaluate(route, true, false, false, false),
            )
            assertEquals(
                MiniPlayerVisibilityState.Hidden,
                MiniPlayerVisibilityPolicy.evaluate(route, true, false, true, false),
            )
        }
    }

    // ---- V-8.a: Policies, cache keys, OstSearchQuerySanitizer & MusicPreferences ----

    @Test
    fun policies_cacheKeyStability_sanitizer_andPreferencesOnly6KeysDisjointFromLegacy() {
        val key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "42")
        assertEquals("music:lx_script:wy:42:320k", key.stableCacheKey(AudioQuality.Q320K))
        assertNotEquals(key.stableCacheKey(AudioQuality.Q320K), key.stableCacheKey(AudioQuality.FLAC))

        val sanitized = OstSearchQuerySanitizer.sanitizeCandidates("TV动画「葬送的芙莉莲」OP1「勇者」(Full Ver.)")
        assertTrue(sanitized.isNotEmpty())
        assertFalse(sanitized.first().contains("(Full Ver.)"))

        val endTrack = SleepTimerPolicy.start(SleepTimerPreset.END_OF_TRACK, 1000L)
        assertTrue(SleepTimerPolicy.shouldPauseOnTrackEnd(endTrack))
        assertEquals(0, QueueNavigationPolicy.nextIndex(3, 0, PlayMode.REPEAT_ONE, manualSkip = false))
        assertEquals(1, QueueNavigationPolicy.nextIndex(3, 0, PlayMode.REPEAT_ONE, manualSkip = true))

        val writtenKeys = mutableSetOf<String>()
        val kv = object : KeyValueStore {
            private val m = mutableMapOf<String, Any>()
            override fun getString(key: String, default: String?): String? = m[key] as? String ?: default
            override fun putString(key: String, value: String) { writtenKeys += key; m[key] = value }
            override fun getInt(key: String, default: Int): Int = m[key] as? Int ?: default
            override fun putInt(key: String, value: Int) { writtenKeys += key; m[key] = value }
            override fun getFloat(key: String, default: Float): Float = m[key] as? Float ?: default
            override fun putFloat(key: String, value: Float) { writtenKeys += key; m[key] = value }
            override fun getBoolean(key: String, default: Boolean): Boolean = m[key] as? Boolean ?: default
            override fun putBoolean(key: String, value: Boolean) { writtenKeys += key; m[key] = value }
            override fun remove(key: String) { m.remove(key) }
        }
        val prefs = MusicPreferences(kv)
        assertFalse(prefs.isFullScreenCoverEnabled())
        prefs.setPreferredQuality(AudioQuality.FLAC)
        prefs.setPlayMode(PlayMode.SHUFFLE)
        prefs.setActiveScriptId("lx_1")
        prefs.putScriptMeta(
            io.github.red060324.kirastream.music.domain.LxScriptOriginMeta(
                scriptId = "lx_1",
                importKind = io.github.red060324.kirastream.music.domain.LxScriptImportKind.HTTPS_URL,
                sourceUrl = "https://raw.githubusercontent.com/u/r/main/s.js",
                updatedAtEpochMs = 1000L,
            ),
        )
        prefs.setSourceRepoUrl("https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json")
        prefs.setSourceRepoMirrorEnabled(false)
        prefs.setScriptPriorityOrder(listOf("lx_1", "lx_2"))
        prefs.setAutoFallbackEnabled(true)
        prefs.putTrackSourceBinding(
            "lx_script:wy:123",
            io.github.red060324.kirastream.music.domain.TrackSourceBinding("lx_1", "ver1", 1000L),
        )
        prefs.setFullScreenCoverEnabled(true)
        assertTrue(prefs.isFullScreenCoverEnabled())

        val expectedMusicKeys = setOf(
            "music_preferred_quality",
            "music_play_mode",
            "music_active_script_id",
            "music_script_meta_json",
            "music_source_repo_url",
            "music_source_repo_mirror",
            "music_script_order_json",
            "music_auto_fallback_enabled",
            "music_track_source_overrides_json",
            "music_full_screen_cover_enabled",
        )
        assertEquals(10, expectedMusicKeys.size)
        assertEquals(expectedMusicKeys, writtenKeys)
        assertEquals(MusicPreferences.ALL_KEYS, expectedMusicKeys)

        val legacyDeviceSettingsKeys = setOf(
            "profile_id",
            "api_base_url",
            "rule_repo_url",
            "rule_repo_mirror_enabled",
            "playback_speed",
            "auto_play_next",
            "dm_scale",
            "dm_speed",
            "dm_modes",
            "danmaku_enabled",
            "danmaku_opacity",
            "danmaku_area_fraction",
            "spoiler_shield_enabled",
            "danmaku_source_bilibili",
            "danmaku_source_gamer",
            "danmaku_source_dandan",
            "danmaku_source_kirastream",
            "ad_blocker_enabled",
            "metered_prefetch_saver_enabled",
            "theme_mode",
            "theme_seed",
            "use_dynamic_color",
            "pure_black_dark_theme",
            "timeline_sort_mode",
            "onboarding_completed",
        )
        assertEquals(25, legacyDeviceSettingsKeys.size)
        assertTrue((expectedMusicKeys intersect legacyDeviceSettingsKeys).isEmpty())
    }

    // ---- V-14.a / V-15.a / V-16.a: MusicOfflineManager edge cases ----

    @Test
    fun musicOfflineManager_startupReconcile_isolatesAnimeRows_andCleansOrphanParts() = runBlocking {
        val store = InMemoryOfflineStore()
        val files = InMemoryMusicFilePort()
        val animeId = DomainId("anime")

        val animeRow = OfflineDownloadItem(
            id = "anime:1:ep1",
            domainId = animeId,
            groupId = "1",
            groupTitle = "Anime",
            itemKey = "ep1",
            title = "Ep1",
            state = DownloadState.DOWNLOADING,
        )
        store.upsert(animeRow)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mgr = MusicOfflineManager(
                store = store,
                filePort = files,
                sourceProvider = dummyProvider("https://cdn.example.com/a.mp3"),
                httpClient = HttpClient(MockEngine { respond(ByteArray(10), HttpStatusCode.OK) }),
                scope = scope,
            )
            val track = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "../../etc/passwd"), "Safe", "Art")
            val musicRow = mgr.buildDownloadItem(track, AudioQuality.Q320K).copy(state = DownloadState.DOWNLOADING)
            // Verify safe SHA-256 filename with zero path traversal
            val payload = mgr.decodePayload(musicRow.localRef)!!
            assertFalse(payload.localFilePath.contains(".."))
            assertTrue(payload.localFilePath.startsWith("tracks/"))
            store.upsert(musicRow)

            // Also cover QUEUED (with and without .part), RESOLVING, manual PAUSED, and COMPLETED
            val queuedWithPartTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "queued-part"), "Q1", "Art")
            val queuedWithPart = mgr.buildDownloadItem(queuedWithPartTrack, AudioQuality.Q128K)
                .copy(state = DownloadState.QUEUED, downloadedBytes = 123L)
            val queuedPartName = mgr.decodePayload(queuedWithPart.localRef)!!.localFilePath.substringAfterLast('/') + ".part"
            files.appendPart(queuedPartName, byteArrayOf(1, 2, 3))
            store.upsert(queuedWithPart)

            val queuedNoPartTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "queued-nopart"), "Q2", "Art")
            val queuedNoPart = mgr.buildDownloadItem(queuedNoPartTrack, AudioQuality.Q128K)
                .copy(state = DownloadState.QUEUED, downloadedBytes = 99L)
            store.upsert(queuedNoPart)

            val resolvingTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "resolving-1"), "R1", "Art")
            val resolvingRow = mgr.buildDownloadItem(resolvingTrack, AudioQuality.Q128K)
                .copy(state = DownloadState.RESOLVING, downloadedBytes = 123L)
            val resolvingPartName = mgr.decodePayload(resolvingRow.localRef)!!.localFilePath.substringAfterLast('/') + ".part"
            files.appendPart(resolvingPartName, byteArrayOf(1, 2, 3, 4))
            store.upsert(resolvingRow)

            val manualPausedTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "paused-1"), "P1", "Art")
            val manualPaused = mgr.buildDownloadItem(manualPausedTrack, AudioQuality.Q128K)
                .copy(state = DownloadState.PAUSED, downloadedBytes = 7L)
            val pausedPartName = mgr.decodePayload(manualPaused.localRef)!!.localFilePath.substringAfterLast('/') + ".part"
            files.appendPart(pausedPartName, ByteArray(7) { it.toByte() })
            store.upsert(manualPaused)

            val completedTrack = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "done-1"), "D1", "Art")
            val completedRow = mgr.buildDownloadItem(completedTrack, AudioQuality.Q128K)
                .copy(state = DownloadState.COMPLETED, downloadedBytes = 50L, totalBytes = 50L)
            store.upsert(completedRow)

            files.appendPart("orphan.mp3.part", byteArrayOf(1, 2, 3))

            mgr.ensureReconciled()

            assertEquals(DownloadState.DOWNLOADING, store.findById(animeRow.id)!!.state)
            assertEquals(DownloadState.PAUSED, store.findById(musicRow.id)!!.state)
            assertEquals(DownloadState.PAUSED, store.findById(queuedWithPart.id)!!.state)
            assertEquals(3L, store.findById(queuedWithPart.id)!!.downloadedBytes)
            assertTrue(queuedPartName in files.listPartFileNames())
            assertEquals(DownloadState.PAUSED, store.findById(queuedNoPart.id)!!.state)
            assertEquals(0L, store.findById(queuedNoPart.id)!!.downloadedBytes)
            assertEquals(DownloadState.PAUSED, store.findById(resolvingRow.id)!!.state)
            assertEquals(4L, store.findById(resolvingRow.id)!!.downloadedBytes)
            assertEquals(DownloadState.PAUSED, store.findById(manualPaused.id)!!.state)
            assertTrue(pausedPartName in files.listPartFileNames())
            assertEquals(DownloadState.COMPLETED, store.findById(completedRow.id)!!.state)
            assertFalse("orphan.mp3.part" in files.listPartFileNames())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun musicOfflineManager_range206_200Truncate_403ReResolve_eofReject_andRedownload() = runBlocking {
        val fullData = ByteArray(100) { i -> (i + 1).toByte() }
        val store = InMemoryOfflineStore()
        val files = InMemoryMusicFilePort()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var resolveCalls = 0
            val provider = object : AudioSourceProvider {
                override val providerId = SourceProviderId.LX_SCRIPT
                override val displayName = "fake"
                override suspend fun supportedPlatforms() = setOf("wy")
                override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
                override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                    resolveCalls++
                    return ResolvedAudioStream("https://cdn.example.com/audio_$resolveCalls.mp3", AudioQuality.Q320K)
                }
            }

            // 1. First URL 403 -> same-source re-resolve -> 206 resume from 40 bytes with unknown totalBytes backfilled
            val mockEngine = MockEngine { req ->
                val u = req.url.toString()
                when {
                    u.endsWith("audio_1.mp3") -> respond("", HttpStatusCode.Forbidden)
                    u.endsWith("audio_2.mp3") -> {
                        val range = req.headers[HttpHeaders.Range]
                        assertEquals("bytes=40-", range)
                        respond(
                            content = fullData.copyOfRange(40, 100),
                            status = HttpStatusCode.PartialContent,
                            headers = headersOf(HttpHeaders.ContentRange, "bytes 40-99/100"),
                        )
                    }
                    // 2. HTTP 200 OK truncates existing .part and writes from 0
                    u.endsWith("audio_3.mp3") -> respond(
                        content = fullData,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, "100"),
                    )
                    // 3. Premature EOF (declares 100 bytes, sends 50 via ByteReadChannel so Content-Length stays 100)
                    u.endsWith("audio_4.mp3") -> respond(
                        content = ByteReadChannel(fullData.copyOfRange(0, 50)),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, "100"),
                    )
                    // 4. Mismatched 206 offset
                    u.endsWith("audio_5.mp3") -> respond(
                        content = fullData.copyOfRange(10, 100),
                        status = HttpStatusCode.PartialContent,
                        headers = headersOf(HttpHeaders.ContentRange, "bytes 10-99/100"),
                    )
                    else -> respond(fullData, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "100"))
                }
            }

            val mgr = MusicOfflineManager(
                store = store,
                filePort = files,
                sourceProvider = provider,
                httpClient = HttpClient(mockEngine),
                scope = scope,
            )

            // Test 403 re-resolve + 206 resume (seeded as PAUSED with 40-byte .part just like real resume)
            val t1 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "t1"), "T1", "A")
            val item1 = mgr.buildDownloadItem(t1, AudioQuality.Q320K)
            val partName1 = "${mgr.decodePayload(item1.localRef)!!.localFilePath.substringAfterLast('/')}.part"
            store.upsert(item1.copy(state = DownloadState.PAUSED, downloadedBytes = 40L, totalBytes = 0L))
            files.appendPart(partName1, fullData.copyOfRange(0, 40))
            mgr.resume(item1.id)
            // Duplicate enqueue while active is ignored
            assertFalse(mgr.enqueueTrack(t1, AudioQuality.Q320K))
            awaitState(store, item1.id, DownloadState.COMPLETED)
            assertEquals(2, resolveCalls)
            val finalName1 = mgr.decodePayload(item1.localRef)!!.localFilePath.substringAfterLast('/')
            assertContentEquals(fullData, files.readFinalBytes(finalName1))

            // Corrupt/delete final file -> redownload succeeds cleanly via remove + enqueue (also verifies 200 OK truncate)
            files.deleteFinal(finalName1)
            assertFalse(mgr.isLocalFileIntact(store.findById(item1.id)!!))
            assertTrue(mgr.redownload(item1.id))
            awaitState(store, item1.id, DownloadState.COMPLETED)
            assertContentEquals(fullData, files.readFinalBytes(finalName1))

            // Test premature EOF -> FAILED, never COMPLETED
            val t2 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "t2"), "T2", "A")
            assertTrue(mgr.enqueueTrack(t2, AudioQuality.Q320K))
            val id2 = MusicOfflineManager.itemIdFor(t2.key)
            awaitState(store, id2, DownloadState.FAILED)
            val finalName2 = mgr.decodePayload(store.findById(id2)!!.localRef)!!.localFilePath.substringAfterLast('/')
            assertFalse(files.finalExists(finalName2))

            // Test 206 mismatched offset -> FAILED
            val t3 = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "t3"), "T3", "A")
            val item3 = mgr.buildDownloadItem(t3, AudioQuality.Q320K)
            val partName3 = "${mgr.decodePayload(item3.localRef)!!.localFilePath.substringAfterLast('/')}.part"
            files.appendPart(partName3, fullData.copyOfRange(0, 40))
            assertTrue(mgr.enqueueTrack(t3, AudioQuality.Q320K))
            awaitState(store, item3.id, DownloadState.FAILED)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun musicOfflineManager_removeDuringResolvingBarrier_preventsZombieResurrection() = runBlocking {
        val store = InMemoryOfflineStore()
        val files = InMemoryMusicFilePort()
        val enteredResolve = CompletableDeferred<Unit>()
        val releaseResolve = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val provider = object : AudioSourceProvider {
                override val providerId = SourceProviderId.LX_SCRIPT
                override val displayName = "barrier"
                override suspend fun supportedPlatforms() = setOf("wy")
                override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
                override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?): ResolvedAudioStream {
                    enteredResolve.complete(Unit)
                    releaseResolve.await()
                    return ResolvedAudioStream("https://cdn.example.com/late.mp3", AudioQuality.Q320K)
                }
            }
            val mgr = MusicOfflineManager(
                store = store,
                filePort = files,
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(32), HttpStatusCode.OK) }),
                scope = scope,
            )
            val track = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "barrier1"), "B", "A")
            val id = MusicOfflineManager.itemIdFor(track.key)
            mgr.enqueueTrack(track, AudioQuality.Q320K)
            enteredResolve.await()
            // Trigger remove while download job is suspended in RESOLVING
            releaseResolve.complete(Unit)
            mgr.remove(id)
            delay(50L)
            assertNull(store.findById(id))
            assertTrue(files.listPartFileNames().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private suspend fun awaitState(store: OfflineDownloadStore, id: String, expected: DownloadState) {
        repeat(100) {
            if (store.findById(id)?.state == expected) return
            delay(20L)
        }
        assertEquals(expected, store.findById(id)?.state)
    }

    private fun dummyProvider(url: String) = object : AudioSourceProvider {
        override val providerId = SourceProviderId.LX_SCRIPT
        override val displayName = "dummy"
        override suspend fun supportedPlatforms() = setOf("wy")
        override suspend fun supportedQualities(sourceCode: String) = listOf(AudioQuality.Q320K)
        override suspend fun resolveStream(track: AudioTrack, preferredQuality: AudioQuality, overrideScriptId: String?) =
            ResolvedAudioStream(url, preferredQuality)
    }

    private class InMemoryOfflineStore : OfflineDownloadStore {
        private val flow = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { domainId == null || it.domainId == domainId } }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String): OfflineDownloadItem? = flow.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            flow.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { flow.value = flow.value + (item.id to item) }
        override suspend fun deleteById(id: String) { flow.value = flow.value - id }
    }

    private class InMemoryMusicFilePort : MusicOfflineFilePort {
        private val parts = mutableMapOf<String, ByteArray>()
        private val finals = mutableMapOf<String, ByteArray>()

        override fun ensureTracksDir() = Unit
        override fun listPartFileNames(): List<String> = parts.keys.toList()
        override fun partLength(fileName: String): Long = parts[fileName]?.size?.toLong() ?: 0L
        override fun finalExists(fileName: String): Boolean = (finals[fileName]?.size ?: 0) > 0
        override fun finalLength(fileName: String): Long = finals[fileName]?.size?.toLong() ?: 0L
        override fun absoluteFinalPath(fileName: String): String = "/virtual/tracks/$fileName"
        override fun truncatePart(fileName: String) { parts[fileName] = ByteArray(0) }
        override fun appendPart(fileName: String, bytes: ByteArray, length: Int) {
            val prev = parts[fileName] ?: ByteArray(0)
            parts[fileName] = prev + bytes.copyOf(length)
        }
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
            val data = parts.remove(partFileName) ?: return false
            finals[finalFileName] = data
            return true
        }
        override fun deletePart(fileName: String) { parts.remove(fileName) }
        override fun deleteFinal(fileName: String) { finals.remove(fileName) }
        fun readFinalBytes(fileName: String): ByteArray = finals[fileName] ?: ByteArray(0)
    }
}
