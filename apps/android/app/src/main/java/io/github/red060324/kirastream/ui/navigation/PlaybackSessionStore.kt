package io.github.red060324.kirastream.ui.navigation

import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PlaybackLaunchPayload(
    val bgmId: Long = 0L,
    val episodeId: Long = 1L,
    val title: String = "KiraStream 播放",
    val coverUrl: String = "",
    val detailUrl: String = "",
    val streamUrl: String = "",
    val referer: String? = null,
    val userAgent: String? = null,
    val cookie: String? = null,
    val isHls: Boolean = false,
    val rule: KazumiRule? = null,
    val roads: List<RuleChapterRoad> = emptyList(),
    val catalogEpisodes: List<io.github.red060324.kirastream.domain.model.EpisodeItem> = emptyList(),
    val initialRoadIndex: Int = 0,
    val initialEpisodeIndex: Int = 0,
    val initialPositionMs: Long = 0L,
    val watchRoomCode: String? = null,
    val diagnosticOperation: io.github.red060324.kirastream.data.rule.DiagnosticOperation? = null,
    val isOfflinePlayback: Boolean = false,
    val offlineDownloadId: String? = null,
    val offlineCacheKey: String = "",
    val offlineEpisodeId: String = "",
    val offlineEpisodeIndex: Int? = null,
    val offlineEpisodeTitle: String? = null,
)

/**
 * In-memory handoff store for playback launch parameters (including Kazumi-style rule + roads
 * episode lists) so signed CDN stream URLs and HTTP headers are never mangled by Navigation Compose.
 */
object PlaybackSessionStore {
    private val sessions = ConcurrentHashMap<String, PlaybackLaunchPayload>()

    fun put(payload: PlaybackLaunchPayload): String {
        if (sessions.size > 32) {
            sessions.clear()
        }
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        sessions[id] = payload
        return id
    }

    fun get(sessionId: String): PlaybackLaunchPayload? = sessions[sessionId]
}
