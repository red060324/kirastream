package io.github.red060324.kirastream.music.domain

enum class MiniPlayerControlsMode {
    PLAYING_PAUSE,
    PAUSED_PLAY_AND_CLOSE_X,
}

sealed interface MiniPlayerVisibilityState {
    data object Hidden : MiniPlayerVisibilityState
    data object CollapsedHandle : MiniPlayerVisibilityState
    data class Expanded(val controls: MiniPlayerControlsMode) : MiniPlayerVisibilityState
}

/**
 * Pure functional-core visibility policy for the global floating MiniPlayer.
 *
 * Rules:
 * 1. Always hidden when there is no active track, when exclusive foreground focus (e.g. anime player)
 *    is active, or on forbidden routes (`null`, `music_player`, `onboarding`, `player/<id>`).
 * 2. While playing (`isPlaying == true`):
 *    - `dismissedWhilePlaying == true` -> `CollapsedHandle` (minimal text-free pull-up indicator on any allowed page).
 *    - `dismissedWhilePlaying == false` -> `Expanded(PLAYING_PAUSE)`.
 * 3. While paused (`isPlaying == false`):
 *    - Visible (`Expanded(PAUSED_PLAY_AND_CLOSE_X)`) ONLY on exact allowlisted music/library routes;
 *      strictly `Hidden` everywhere else (and never `CollapsedHandle`).
 */
object MiniPlayerVisibilityPolicy {
    private val PAUSED_EXACT_ROUTES: Set<String> = setOf(
        "music",
        "music_search",
        "music_sources",
        "library",
    )

    private val PAUSED_PREFIX_ROUTES: List<String> = listOf(
        "music_playlist/",
        "music_discover_list/",
        "music_chart/",
    )

    fun evaluate(
        route: String?,
        hasActiveTrack: Boolean,
        isPlaying: Boolean,
        dismissedWhilePlaying: Boolean,
        isExclusiveForegroundActive: Boolean,
    ): MiniPlayerVisibilityState {
        if (!hasActiveTrack || isExclusiveForegroundActive || isForceHiddenRoute(route)) {
            return MiniPlayerVisibilityState.Hidden
        }
        return if (isPlaying) {
            if (dismissedWhilePlaying) {
                MiniPlayerVisibilityState.CollapsedHandle
            } else {
                MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PLAYING_PAUSE)
            }
        } else {
            if (isPausedAllowedRoute(route!!)) {
                MiniPlayerVisibilityState.Expanded(MiniPlayerControlsMode.PAUSED_PLAY_AND_CLOSE_X)
            } else {
                MiniPlayerVisibilityState.Hidden
            }
        }
    }

    fun isForceHiddenRoute(route: String?): Boolean {
        if (route.isNullOrBlank()) return true
        return route == "music_player" ||
            route == "onboarding" ||
            route.startsWith("player/")
    }

    fun isPausedAllowedRoute(route: String): Boolean {
        if (isForceHiddenRoute(route)) return false
        if (route in PAUSED_EXACT_ROUTES) return true
        return PAUSED_PREFIX_ROUTES.any { route.startsWith(it) }
    }
}
