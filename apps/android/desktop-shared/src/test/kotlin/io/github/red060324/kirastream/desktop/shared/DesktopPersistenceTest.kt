package io.github.red060324.kirastream.desktop.shared

import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.storage.DesktopKeyValueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopMusicQueueStore
import io.github.red060324.kirastream.desktop.shared.storage.DesktopQueueSnapshot
import io.github.red060324.kirastream.desktop.shared.storage.writeAtomicText
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.PlayMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

class DesktopPersistenceTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.toPath()
    private val ports get() = tempPorts(root)

    @Test
    fun `blocked independent writers never hold up EDT and close drains last update`() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val caller = Thread.currentThread()
        val wroteOnCaller = AtomicBoolean()
        val settingsFile = root.resolve("settings.json")
        val queueFile = root.resolve("q.json")
        val writer: (Path, String) -> Unit = { path, text ->
            if (SwingUtilities.isEventDispatchThread() || Thread.currentThread() == caller) wroteOnCaller.set(true)
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            writeAtomicText(path, text)
        }
        val kv = DesktopKeyValueStore(settingsFile, writer)
        val queue = DesktopMusicQueueStore(queueFile, writer)
        val item = song("abc").copy(
            extra = mapOf("hash" to "abc", "token" to "SECRET", "songmid" to "https://invalid"),
            coverUrl = "https://example.test/a?token=SECRET",
        )
        val snapshot = DesktopQueueSnapshot(listOf(item), 0, 0, PlayMode.SHUFFLE, AudioQuality.FLAC)
        try {
            kv.putInt("step", 0)
            queue.save(snapshot)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val posted = CountDownLatch(1)
            SwingUtilities.invokeLater {
                for (n in 1..100) {
                    kv.putInt("step", n)
                    queue.save(snapshot.copy(position = n.toLong()))
                }
                posted.countDown()
            }
            assertTrue("disk lock reached EDT", posted.await(2, TimeUnit.SECONDS))
            assertEquals(100, kv.getInt("step", 0))
        } finally {
            release.countDown()
            // Match the app's dedicated shutdown worker. The terminal flush is synchronous.
            withContext(Dispatchers.IO) {
                kv.flush()
                queue.flush()
            }
        }
        assertFalse(wroteOnCaller.get())
        assertEquals(100, DesktopKeyValueStore(settingsFile).use { it.getInt("step", 0) })
        DesktopMusicQueueStore(queueFile).use { fresh ->
            val restored = checkNotNull(fresh.restore())
            assertEquals(100L, restored.position)
            assertEquals(mapOf("hash" to "abc"), restored.queue.first().extra)
            assertFalse(Files.readString(queueFile).contains("SECRET"))
            Files.writeString(queueFile, "{")
            assertNull(fresh.restore())
        }
        assertFalse(Files.list(root).use { files -> files.anyMatch { it.toString().endsWith(".tmp") } })
    }

    @Test
    fun `shutdown captures final native position before stop and retains quotas and appearance on restart`() = runBlocking {
        val tracks = listOf(song("first"), song("second"))
        val firstAudio = ControlledAudio()
        val quota = 128L * 1024 * 1024
        val domains = listOf(AnimeDomainId, MusicDomainId)
        val catalog = noNetworkClient()
        try {
            DesktopAppContainer(
                ports, audioPlayerOverride = firstAudio, jsSandboxOverride = TestScripts("https://93.184.216.34"),
                musicHttpClientOverride = catalog,
            ).use { app ->
                app.install("a", primary = true)
                app.settingsStore.setThemeMode("dark")
                app.settingsStore.setThemeSeed("sakura")
                app.settingsStore.setPureBlackDarkTheme(true)
                val blob = ByteArray(9 * 1024 * 1024) { 1 }
                for (domain in domains) {
                    app.storageManager.updateStreamQuotaBytes(domain, 256L * 1024 * 1024)
                    repeat(15) { app.streamCache.putComplete(domain, "test$it", "audio/mp4", blob) }
                    assertTrue(app.streamCache.usageBytes(domain) > quota)
                    app.storageManager.updateStreamQuotaBytes(domain, quota)
                    assertTrue(app.streamCache.usageBytes(domain) in 1..quota)
                }
                app.musicController.playFromQueue(tracks, 1)
                until { firstAudio.loads.isNotEmpty() && !app.musicController.uiState.value.isResolving }
                app.musicController.setPlayMode(PlayMode.SHUFFLE)
                firstAudio.seekTo(130_000)
            }
            assertEquals(0L, firstAudio.state.value.positionMs)
            val audio = ControlledAudio()
            DesktopAppContainer(
                ports, audioPlayerOverride = audio, jsSandboxOverride = TestScripts("https://93.184.216.34"),
                musicHttpClientOverride = catalog,
            ).use { app ->
                val ctrl = app.musicController
                until { ctrl.uiState.value.queue.isNotEmpty() }
                assertEquals(DesktopPlaybackState.PAUSED, ctrl.uiState.value.player.state)
                assertEquals(PlayMode.SHUFFLE, ctrl.uiState.value.playMode)
                assertEquals(1, ctrl.uiState.value.currentIndex)
                assertTrue(audio.loads.isEmpty())
                ctrl.play()
                until { audio.loads.isNotEmpty() }
                assertEquals(130000L, audio.loads.first().second)
                assertEquals("dark", app.settingsStore.getThemeMode())
                assertEquals("sakura", app.settingsStore.getThemeSeed())
                assertTrue(app.settingsStore.isPureBlackDarkTheme())
                for (domain in domains) assertEquals(quota, app.streamCache.getQuotaBytes(domain, -1L))
                val queueText = Files.readString(app.paths.appDataRoot.resolve("music_queue_v1.json"))
                assertFalse(queueText.contains("token") || queueText.contains("Cookie") || queueText.contains("PRIVATE"))
                ctrl.clearSession()
            }
            DesktopAppContainer(ports).use { app ->
                assertNull(app.queueStore.restore())
                assertFalse(app.sandboxInitialized)
            }
        } finally {
            catalog.close()
        }
    }

    @Test
    fun `cold startup reconciles only music and a cleared lyrics cache accepts new documents`() = runBlocking {
        val first = DesktopAppContainer(ports)
        val music = first.musicOfflineManager.buildDownloadItem(song("a"), AudioQuality.Q320K)
            .copy(state = DownloadState.DOWNLOADING)
        val anime = music.copy(domainId = AnimeDomainId, id = "video")
        val orphan = first.paths.offlineDir(MusicDomainId).resolve("tracks/orphan.part")
        val other = first.paths.offlineDir(AnimeDomainId).resolve("keep.part")
        first.use {
            it.musicOfflineManager.ensureReconciled()
            it.database.offlineDownloadStore.upsert(music)
            it.database.offlineDownloadStore.upsert(anime)
            Files.write(orphan, byteArrayOf(1))
            Files.write(other, byteArrayOf(2))
        }
        assertFalse(first.sandboxInitialized)
        DesktopAppContainer(ports).use { app ->
            val db = app.database.offlineDownloadStore
            withTimeout(5000) { db.observeAll(MusicDomainId).first { it.singleOrNull()?.state == DownloadState.PAUSED } }
            until { !Files.exists(orphan) }
            assertTrue(Files.exists(other))
            assertEquals(DownloadState.DOWNLOADING, db.findById(anime.id)?.state)
            val key = "https://example.test/../../lyrics"
            val doc = LyricsDocument(plainText = "line")
            app.lyricsCache.write(key, doc)
            assertEquals(doc, app.lyricsCache.read(key))
            app.storageManager.clearTemporaryCache(MusicDomainId, StorageTier.META_COVER_CACHE)
            assertNull(app.lyricsCache.read(key))
            app.lyricsCache.write(key, doc)
            assertEquals(doc, app.lyricsCache.read(key))
            assertFalse(app.sandboxInitialized)
        }
    }
}
