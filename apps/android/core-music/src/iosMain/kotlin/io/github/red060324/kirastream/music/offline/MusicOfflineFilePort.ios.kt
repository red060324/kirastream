package io.github.red060324.kirastream.music.offline

import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.posix.rename

@OptIn(ExperimentalForeignApi::class)
private class IosMusicOfflineFilePort(
    rootDirPath: String,
) : MusicOfflineFilePort {
    private val fs: FileSystem = FileSystem.SYSTEM
    private val rootDir: Path = rootDirPath.toPath()
    private val tracksDir: Path = rootDir / "tracks"

    private fun safeTrackPath(fileName: String): Path {
        require(
            fileName.isNotBlank() &&
                !fileName.contains('/') &&
                !fileName.contains('\\') &&
                !fileName.contains(".."),
        ) {
            "Unsafe offline track filename: $fileName"
        }
        return tracksDir / fileName
    }

    private fun markExcludedFromBackup(path: Path) {
        runCatching {
            val url = NSURL.fileURLWithPath(path.toString())
            url.setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        }
    }

    override fun ensureTracksDir() {
        fs.createDirectories(tracksDir)
        markExcludedFromBackup(rootDir)
        markExcludedFromBackup(tracksDir)
    }

    override fun listPartFileNames(): List<String> {
        val entries = fs.listOrNull(tracksDir) ?: return emptyList()
        return entries.mapNotNull { entry ->
            val meta = fs.metadataOrNull(entry)
            if (meta?.isRegularFile == true && entry.name.endsWith(".part")) entry.name else null
        }
    }

    override fun partLength(fileName: String): Long {
        val path = safeTrackPath(fileName)
        val meta = fs.metadataOrNull(path) ?: return 0L
        return if (meta.isRegularFile) (meta.size ?: 0L).coerceAtLeast(0L) else 0L
    }

    override fun finalExists(fileName: String): Boolean {
        val path = safeTrackPath(fileName)
        val meta = fs.metadataOrNull(path) ?: return false
        return meta.isRegularFile && (meta.size ?: 0L) > 0L
    }

    override fun finalLength(fileName: String): Long {
        val path = safeTrackPath(fileName)
        val meta = fs.metadataOrNull(path) ?: return 0L
        return if (meta.isRegularFile) (meta.size ?: 0L).coerceAtLeast(0L) else 0L
    }

    override fun absoluteFinalPath(fileName: String): String =
        safeTrackPath(fileName).toString()

    override fun truncatePart(fileName: String) {
        ensureTracksDir()
        val path = safeTrackPath(fileName)
        fs.write(path) { /* truncate to 0 bytes */ }
    }

    override fun appendPart(fileName: String, bytes: ByteArray, length: Int) {
        if (length <= 0 || bytes.isEmpty()) return
        val count = minOf(length, bytes.size)
        ensureTracksDir()
        val path = safeTrackPath(fileName)
        fs.appendingSink(path).buffer().use { sink ->
            sink.write(bytes, 0, count)
            sink.flush()
        }
    }

    override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
        ensureTracksDir()
        val src = safeTrackPath(partFileName)
        val dst = safeTrackPath(finalFileName)
        if (fs.metadataOrNull(src)?.isRegularFile != true) return false
        if (rename(src.toString(), dst.toString()) == 0) {
            return true
        }
        return runCatching {
            fs.atomicMove(src, dst)
            true
        }.getOrDefault(false)
    }

    override fun deletePart(fileName: String) {
        runCatching { fs.delete(safeTrackPath(fileName), mustExist = false) }
    }

    override fun deleteFinal(fileName: String) {
        runCatching { fs.delete(safeTrackPath(fileName), mustExist = false) }
    }
}

actual fun createPlatformMusicOfflineFilePort(musicOfflineRootDir: String): MusicOfflineFilePort =
    IosMusicOfflineFilePort(musicOfflineRootDir)
