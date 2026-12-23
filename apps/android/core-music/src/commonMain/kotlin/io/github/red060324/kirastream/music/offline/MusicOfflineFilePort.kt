package io.github.red060324.kirastream.music.offline

interface MusicOfflineFilePort {
    fun ensureTracksDir()
    fun listPartFileNames(): List<String>
    fun partLength(fileName: String): Long
    fun finalExists(fileName: String): Boolean
    fun finalLength(fileName: String): Long
    fun absoluteFinalPath(fileName: String): String
    fun truncatePart(fileName: String)
    fun appendPart(fileName: String, bytes: ByteArray, length: Int = bytes.size)
    fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean
    fun deletePart(fileName: String)
    fun deleteFinal(fileName: String)
}

expect fun createPlatformMusicOfflineFilePort(musicOfflineRootDir: String): MusicOfflineFilePort
