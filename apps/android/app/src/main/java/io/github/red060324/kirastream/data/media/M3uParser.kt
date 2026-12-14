package io.github.red060324.kirastream.data.media

data class MediaPlaylistItem(
    val title: String,
    val url: String,
    val group: String = "默认分组",
)

/**
 * Standards-compliant M3U / M3U8 playlist parser for user-imported legal media subscriptions.
 */
object M3uParser {
    private val groupRegex = Regex("""group-title="([^"]+)"""")

    /**
     * Built-in Creative Commons open-source animation playlist (Blender Foundation)
     * for out-of-the-box multi-episode player & danmaku testing.
     */
    const val DEFAULT_CC_PLAYLIST: String = """#EXTM3U
#EXTINF:-1 group-title="开源动画演示 (CC)",Big Buck Bunny (1080p)
https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4
#EXTINF:-1 group-title="开源动画演示 (CC)",Elephants Dream
https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4
#EXTINF:-1 group-title="开源动画演示 (CC)",Sintel (Blender Open Movie)
https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4
"""

    fun parse(raw: String): List<MediaPlaylistItem> {
        val items = mutableListOf<MediaPlaylistItem>()
        var pendingTitle: String? = null
        var pendingGroup = "默认分组"

        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                when {
                    line.startsWith("#EXTINF", ignoreCase = true) -> {
                        val commaIdx = line.indexOf(',')
                        pendingTitle = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                            line.substring(commaIdx + 1).trim().ifEmpty { null }
                        } else {
                            null
                        }
                        pendingGroup = groupRegex.find(line)?.groupValues?.getOrNull(1)?.trim()
                            ?.ifEmpty { "默认分组" }
                            ?: "默认分组"
                    }
                    line.startsWith("#") -> Unit
                    line.startsWith("http://", ignoreCase = true) ||
                        line.startsWith("https://", ignoreCase = true) -> {
                        val title = pendingTitle ?: line.substringAfterLast('/').ifBlank { "未命名视频" }
                        items.add(MediaPlaylistItem(title = title, url = line, group = pendingGroup))
                        pendingTitle = null
                        pendingGroup = "默认分组"
                    }
                }
            }
        return items
    }
}
