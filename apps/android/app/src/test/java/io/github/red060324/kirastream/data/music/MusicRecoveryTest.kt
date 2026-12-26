package io.github.red060324.kirastream.data.music

import android.app.Application
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicRecoveryTest {
    private val track = AudioTrack(
        AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "101"),
        "A", "Artist", durationMs = 80_000,
        coverUrl = "https://example.org/image?sig=secret",
        extra = mapOf("songmid" to "id123", "Cookie" to "secret", "hash" to "https://secret"),
    )
    private val state = MusicPlaybackUiState(
        queue = listOf(track, track.copy(title = "B"), track),
        currentIndex = 2, positionMs = 42_000, isPlaying = true,
        playMode = PlayMode.SHUFFLE, activeQuality = AudioQuality.FLAC,
    )

    @Test fun snapshotKeepsOccurrenceAndPositionButNotCredentialsOrPlayIntent() {
        val snapshot = MusicQueueSnapshot.from(state)
        val serialized = Json.encodeToString(snapshot)
        assertFalse(serialized.contains("secret"))
        val restored = Json.decodeFromString<MusicQueueSnapshot>(serialized).restore()!!
        assertEquals(2, restored.currentIndex)
        assertEquals(42000L, restored.positionMs)
        assertEquals(PlayMode.SHUFFLE, restored.playMode)
        assertEquals(AudioQuality.FLAC, restored.activeQuality)
        assertEquals(mapOf("songmid" to "id123"), restored.currentTrack!!.extra)
        assertFalse(restored.isPlaying)
        assertNull(snapshot.copy(index = 5).restore())
        assertNull(snapshot.copy(trackKey = "mismatch").restore())
        assertNull(snapshot.copy(version = 99).restore())
        assertEquals(80000L, snapshot.copy(position = 999000).restore()!!.positionMs)
    }

    @Test fun atomicWritesConvergeToNewestAndClearSurvivesReopening() = runBlocking {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = MusicQueueStore(root, scope)
            repeat(50) { store.save(state.copy(positionMs = it.toLong())) }
            store.save(state)
            withTimeout(3000) { while (store.restore()?.positionMs != 42000L) delay(5) }
            store.save(MusicPlaybackUiState())
            withTimeout(3000) { while (store.restore() != null) delay(5) }
            assertNull(MusicQueueStore(root, scope).restore())
            root.listFiles()!!.single().writeText("{")
            assertNull(store.restore())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun explicitExpiryRequiredAndAccessChangesCannotReuseLinks() {
        var time = 10L
        val links = StreamLinks { time }
        val stream = ResolvedAudioStream("https://media.invalid/a", AudioQuality.Q320K, expiresAtEpochMs = 20)
        links.put("A", stream)
        assertEquals(stream, links.get("A"))
        assertNull(links.get("B"))
        time = 20
        assertNull(links.get("A"))
        time = 10
        links.put("A", stream.copy(expiresAtEpochMs = null))
        assertNull(links.get("A"))
        links.put("A", stream.copy(headers = mapOf("Authorization" to "secret")))
        assertNull(links.get("A"))
        links.put("A", stream)
        links.clear()
        assertNull(links.get("A"))
    }
}
