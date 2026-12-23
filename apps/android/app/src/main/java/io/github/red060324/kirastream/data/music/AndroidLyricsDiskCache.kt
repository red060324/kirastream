package io.github.red060324.kirastream.data.music

import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.port.LyricsDiskCache
import io.github.red060324.kirastream.music.provider.Sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class AndroidLyricsDiskCache(
    private val lyricsDirProvider: () -> File,
) : LyricsDiskCache {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(cacheKey: String): LyricsDocument? = withContext(Dispatchers.IO) {
        val dir = lyricsDirProvider()
        val file = File(dir, "${Sha256.hex(cacheKey)}.json")
        if (!file.exists() || !file.isFile) return@withContext null
        runCatching { json.decodeFromString<LyricsDocument>(file.readText()) }.getOrNull()
    }

    override suspend fun write(cacheKey: String, document: LyricsDocument) = withContext(Dispatchers.IO) {
        val dir = lyricsDirProvider().apply { mkdirs() }
        val file = File(dir, "${Sha256.hex(cacheKey)}.json")
        runCatching {
            file.writeText(json.encodeToString(document))
        }
        Unit
    }
}
