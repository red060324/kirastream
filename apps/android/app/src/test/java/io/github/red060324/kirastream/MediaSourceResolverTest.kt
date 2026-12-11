package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.media.MediaSourceResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceResolverTest {
    @Test
    fun resolve_buildsBasicAuthHeaderForWebDav() {
        val resolved = MediaSourceResolver.resolve(
            rawUri = "https://nas.local/dav/anime/ep01.mkv",
            username = "red",
            password = "secret",
        )
        assertNotNull(resolved)
        assertEquals("https://nas.local/dav/anime/ep01.mkv", resolved?.uri)
        // Base64("red:secret") == "cmVkOnNlY3JldA=="
        assertEquals("Basic cmVkOnNlY3JldA==", resolved?.headers?.get("Authorization"))
    }

    @Test
    fun resolve_acceptsLocalContentUriWithoutAuthAndRejectsInvalidScheme() {
        val local = MediaSourceResolver.resolve("content://com.android.providers.media/video/42", "ignored", "pw")
        assertNotNull(local)
        assertTrue(local!!.headers.isEmpty())

        assertNull(MediaSourceResolver.resolve("javascript:alert(1)"))
        assertNull(MediaSourceResolver.resolve("   "))
    }
}
