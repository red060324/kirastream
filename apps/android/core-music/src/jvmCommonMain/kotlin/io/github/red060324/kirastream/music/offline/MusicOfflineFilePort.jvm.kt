package io.github.red060324.kirastream.music.offline

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private class JvmMusicOfflineFilePort(
    rootDirPath: String,
) : MusicOfflineFilePort {
    private val rootDir: File = File(rootDirPath)
    private val tracksDir: File = File(rootDir, "tracks")

    private fun safeTrackFile(fileName: String): File {
        require(!fileName.contains('/') && !fileName.contains('\\') && !fileName.contains("..")) {
            "Unsafe offline track filename: $fileName"
        }
        return File(tracksDir, fileName)
    }

    override fun ensureTracksDir() {
        tracksDir.mkdirs()
    }

    override fun listPartFileNames(): List<String> {
        if (!tracksDir.exists()) return emptyList()
        return tracksDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".part") }
            ?.map { it.name }
            .orEmpty()
    }

    override fun partLength(fileName: String): Long {
        val f = safeTrackFile(fileName)
        return if (f.exists() && f.isFile) f.length().coerceAtLeast(0L) else 0L
    }

    override fun finalExists(fileName: String): Boolean {
        val f = safeTrackFile(fileName)
        return f.exists() && f.isFile && f.length() > 0L
    }

    override fun finalLength(fileName: String): Long {
        val f = safeTrackFile(fileName)
        return if (f.exists() && f.isFile) f.length().coerceAtLeast(0L) else 0L
    }

    override fun absoluteFinalPath(fileName: String): String =
        safeTrackFile(fileName).absolutePath

    override fun truncatePart(fileName: String) {
        ensureTracksDir()
        val f = safeTrackFile(fileName)
        FileOutputStream(f, false).use { /* truncate to 0 */ }
    }

    override fun appendPart(fileName: String, bytes: ByteArray, length: Int) {
        if (length <= 0) return
        ensureTracksDir()
        val f = safeTrackFile(fileName)
        FileOutputStream(f, true).use { out ->
            out.write(bytes, 0, length)
            out.flush()
        }
    }

    override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
        ensureTracksDir()
        val src = safeTrackFile(partFileName)
        val dst = safeTrackFile(finalFileName)
        if (!src.exists()) return false
        return try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (_: Throwable) {
            runCatching {
                Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }.getOrElse {
                if (dst.exists()) dst.delete()
                src.renameTo(dst)
            }
        }
    }

    override fun deletePart(fileName: String) {
        runCatching { safeTrackFile(fileName).delete() }
    }

    override fun deleteFinal(fileName: String) {
        runCatching { safeTrackFile(fileName).delete() }
    }
}

actual fun createPlatformMusicOfflineFilePort(musicOfflineRootDir: String): MusicOfflineFilePort =
    JvmMusicOfflineFilePort(musicOfflineRootDir)
