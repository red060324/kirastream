package io.github.red060324.kirastream.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.domain.model.resolveEpisode
import io.github.red060324.kirastream.domain.policy.RoadMatch
import io.github.red060324.kirastream.domain.policy.matchRoadEpisode
import io.github.red060324.kirastream.domain.policy.nextPlayableRoad
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Distinct even for retries and for A -> B -> A within a single composition frame. */
internal class PlaybackRequest(
    payload: PlaybackLaunchPayload,
    val road: Int,
    val row: Int,
    val serial: Long,
) {
    val episode = payload.roads.getOrNull(road)?.episodes?.getOrNull(row)
    val key = if (payload.bgmId > 0 && episode != null) {
        resolveEpisode(payload.bgmId, episode.title, row, payload.catalogEpisodes).key
    } else payload.episodeId
}

internal class RoadChoice(
    val origin: PlaybackRequest,
    val target: Int,
    val reason: RoadMatch.Choose? = null,
    val ownerTag: Any? = null,
)

/** Main-thread owner of the committed selection and the separate, cancellable road preview. */
internal class PlayerSelection(
    private val payload: PlaybackLaunchPayload,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val startMeasurement: Measurement? = null,
    private val captureSameEpisodeCarryOver: (() -> RoadPlaybackCoordinator.SoloCarryOverSnapshot?)? = null,
    private val onCommit: ((request: PlaybackRequest, carryOver: RoadPlaybackCoordinator.SoloCarryOverSnapshot?, isRetry: Boolean) -> Unit)? = null,
) {
    private val roads = payload.roads
    private val sizes = roads.map { it.episodes.size }
    val canSwitch = payload.rule != null && !payload.isOfflinePlayback && roads.size > 1
    var request by mutableStateOf(PlaybackRequest(
        payload, payload.initialRoadIndex.coerceIn(0, roads.lastIndex.coerceAtLeast(0)),
        payload.initialEpisodeIndex.coerceAtLeast(0), 0,
    ))
        private set
    val progress = PlaybackProgress(
        request.key,
        if (request.row == payload.initialEpisodeIndex && payload.watchRoomCode.isNullOrBlank()) {
            payload.initialPositionMs
        } else 0L,
        startMeasurement,
    )
    var choice by mutableStateOf<RoadChoice?>(null)
        private set
    val nextRoad: Int? get() = if (canSwitch) nextPlayableRoad(request.road, sizes) else null
    private var matching: Job? = null
    private var closed = false

    fun current(origin: PlaybackRequest) = !closed && request === origin

    fun switch(origin: PlaybackRequest, target: Int, ownerTag: Any? = null) {
        if (!canSwitch || !current(origin)) return
        cancelChoice()
        if (origin.road == target) return
        val from = roads.getOrNull(origin.road)?.episodes.orEmpty()
        val to = roads.getOrNull(target)?.episodes.orEmpty()
        if (to.isEmpty()) return
        val intent = RoadChoice(origin, target, ownerTag = ownerTag)
        choice = intent
        matching = scope.launch {
            val result = withContext(dispatcher) {
                matchRoadEpisode(
                    payload.bgmId, payload.catalogEpisodes, from.map { it.title }, origin.row,
                    to.map { it.title },
                ) { ensureActive() }
            }
            if (choice !== intent || !current(origin)) return@launch
            matching = null
            when (result) {
                RoadMatch.Unavailable -> choice = null
                is RoadMatch.Same -> commit(
                    origin = origin,
                    road = target,
                    row = result.index,
                    keepResume = true,
                    sameEpisodeSwitch = true,
                    isRetry = false,
                )
                is RoadMatch.Choose -> choice = RoadChoice(origin, target, result, ownerTag = ownerTag)
            }
        }
    }

    fun choose(intent: RoadChoice, row: Int) {
        if (choice !== intent || intent.reason == null || row !in roads[intent.target].episodes.indices) return
        commit(intent.origin, intent.target, row, keepResume = false, sameEpisodeSwitch = false, isRetry = false)
    }

    fun selectRow(origin: PlaybackRequest, row: Int) {
        if (roads.getOrNull(origin.road)?.episodes?.getOrNull(row) == null) return
        val sameRow = origin.row == row
        commit(origin, origin.road, row, keepResume = sameRow, sameEpisodeSwitch = false, isRetry = sameRow)
    }

    fun retry(origin: PlaybackRequest) =
        commit(origin, origin.road, origin.row, keepResume = true, sameEpisodeSwitch = false, isRetry = true)

    private fun commit(
        origin: PlaybackRequest,
        road: Int,
        row: Int,
        keepResume: Boolean,
        sameEpisodeSwitch: Boolean,
        isRetry: Boolean,
    ) {
        if (!current(origin)) return
        // Capture solo carry-over on the main thread right BEFORE invalidating old state.
        val carryOver = if (sameEpisodeSwitch) captureSameEpisodeCarryOver?.invoke() else null
        cancelChoice()
        val next = PlaybackRequest(payload, road, row, origin.serial + 1)
        if (road != origin.road || row != origin.row) startMeasurement?.interrupt()
        if (sameEpisodeSwitch && carryOver != null) {
            progress.carryOver(next.key, carryOver.targetPositionMs)
        } else {
            progress.invalidate(next.key, keepResume)
        }
        onCommit?.invoke(next, carryOver, isRetry)
        request = next
    }

    fun cancelChoice(intent: RoadChoice? = choice) {
        if (intent !== choice) return
        choice = null
        matching?.cancel()
        matching = null
    }

    fun cancelChoicesForOwner(ownerTag: Any) {
        val currentChoice = choice ?: return
        if (currentChoice.ownerTag == ownerTag) {
            cancelChoice(currentChoice)
        }
    }

    fun close() {
        closed = true
        cancelChoice()
        progress.invalidate()
    }
}
