package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.port.LyricsDiskCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class DesktopLyricsDiskCache(private val directory: Path) : LyricsDiskCache {
    private fun file(key: String): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray())
        return directory.resolve(hash.joinToString("") { "%02x".format(it) } + ".json")
    }

    override suspend fun read(cacheKey: String): LyricsDocument? = withContext(Dispatchers.IO) {
        runCatching { Json.decodeFromString<LyricsDocument>(Files.readString(file(cacheKey))) }.getOrNull()
    }

    override suspend fun write(cacheKey: String, document: LyricsDocument) = withContext(Dispatchers.IO) {
        try {
            writeAtomicText(file(cacheKey), Json.encodeToString(document))
        } catch (_: IOException) {
            // Cache clearing can race this write. A miss must not hide freshly fetched lyrics.
        }
    }
}
