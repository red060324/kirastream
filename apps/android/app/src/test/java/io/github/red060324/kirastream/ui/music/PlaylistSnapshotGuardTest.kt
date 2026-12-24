package io.github.red060324.kirastream.ui.music

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.data.music.RoomMusicPlaylistStore
import io.github.red060324.kirastream.data.offline.KiraLocalDatabase
import io.github.red060324.kirastream.music.catalog.ExternalPlaylistDetail
import io.github.red060324.kirastream.music.catalog.PlaylistCompleteness
import io.github.red060324.kirastream.music.catalog.syncExternalPlaylist
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.catalog.WyCatalogPlatform
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class PlaylistSnapshotGuardTest {
    @Test
    fun incompleteImportAndRefreshLeaveRoomUntouched() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "playlist-${System.nanoTime()}.db"
        val db = KiraLocalDatabase.build(context, name)
        try {
            val store = RoomMusicPlaylistStore(db.musicPlaylistDao())
            val tracks = (1..237).map {
                AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "$it"), "Song $it", "Artist")
            }
            val detail = ExternalPlaylistDetail("wy", "123", "Original", "", tracks)
            val partial = detail.copy(name = "Partial", tracks = tracks.take(10), completeness = PlaylistCompleteness.INCOMPLETE)
            assertTrue(runCatching { store.syncExternalPlaylist(partial, 10L) }.exceptionOrNull() is IllegalStateException)
            assertTrue(store.observePlaylists().first().none { it.externalPlaylistId == "123" })
            val imported = store.syncExternalPlaylist(detail, 20L)
            assertTrue(imported.isReadOnly)
            val client = HttpClient(MockEngine {
                respond("""{"playlist":{"trackCount":1,"tracks":[{"id":1,"name":"Partial"}],"more":true}}""")
            })
            val conflicting = try {
                WyCatalogPlatform(client).fetchPlaylistDetail("123")
            } finally {
                client.close()
            }
            assertEquals(1, conflicting.tracks.size)
            for (candidate in listOf(conflicting, partial, partial.copy(completeness = PlaylistCompleteness.RESTRICTED))) {
                val failed = runCatching {
                    store.syncExternalPlaylist(candidate, 30L, existingPlaylistId = imported.id)
                }
                assertTrue(failed.exceptionOrNull() is IllegalStateException)
                val preserved = store.getPlaylist(imported.id)!!
                assertEquals("Original", preserved.name)
                assertEquals(20L, preserved.lastSyncedAtEpochMs)
                assertEquals(tracks, preserved.tracks)
            }
            store.syncExternalPlaylist(detail.copy(tracks = tracks.reversed()), 40L, existingPlaylistId = imported.id)
            assertEquals(tracks.reversed(), store.getPlaylist(imported.id)!!.tracks)
            assertEquals(PlaylistKind.CUSTOM, store.forkImportedAsCustom(imported.id).kind)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
