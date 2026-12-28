package io.github.red060324.kirastream.ui.player

import android.content.Context
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.rule.CandidateResult
import io.github.red060324.kirastream.data.rule.DiagnosticOperation
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.data.rule.WebViewStreamSniffer
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** External work belonging to one launch. The caller owns cancellation and media delivery. */
internal interface PlayerSource {
    suspend fun completed(key: Long): OfflineDownloadItem?
    suspend fun resolve(row: RuleEpisode, operation: DiagnosticOperation?): CandidateResult
}

internal class AndroidPlayerSource(
    private val context: Context,
    private val app: KiraStreamApp,
    private val payload: PlaybackLaunchPayload,
    private val adBlockerEnabled: Boolean,
    private val ruleEngine: KazumiRuleEngine?,
) : PlayerSource {
    override suspend fun completed(key: Long): OfflineDownloadItem? {
        if (payload.bgmId <= 0L) return null
        val lookup = payload.offlineEpisodeId.ifBlank { key.toString() }
        return app.animeOfflineManager.findCompletedEpisode(payload.bgmId, lookup)
            ?: payload.offlineDownloadId?.let { id ->
                app.offlineDownloadStore.findById(id)?.takeIf { it.state == DownloadState.COMPLETED }
            }
    }

    override suspend fun resolve(row: RuleEpisode, operation: DiagnosticOperation?): CandidateResult =
        app.sniffPriorityCoordinator.runForeground {
            WebViewStreamSniffer.sniff(
                context = context, episodePageUrl = row.url, rule = requireNotNull(payload.rule),
                adBlockerEnabled = adBlockerEnabled, ruleEngine = ruleEngine, operation = operation,
            )
        }
}

/** No side effects from either I/O completion until the originating request is checked. */
internal suspend fun resolvePlayback(
    source: PlayerSource,
    payload: PlaybackLaunchPayload,
    request: PlaybackRequest,
    operation: DiagnosticOperation?,
    current: () -> Boolean,
    onRoute: (PlaybackExecutionRoute) -> Unit,
    onCandidate: (CandidateResult) -> Unit,
) {
    val context = currentCoroutineContext()
    fun active(): Boolean {
        context.ensureActive()
        return current()
    }
    if (!active()) return
    val completed = try {
        source.completed(request.key)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A failed lookup is not proof that the episode is absent.
        if (active()) onRoute(PlaybackExecutionRoute.Unavailable)
        return
    }
    if (!active()) return
    val row = request.episode
    val route = OfflinePlaybackPolicy.resolveRoute(payload, payload.rule != null && row != null, completed)
    onRoute(route)
    if (route != PlaybackExecutionRoute.OnlineRuleSniff || row == null || !active()) return
    val candidate = try {
        source.resolve(row, operation)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        CandidateResult.PageFailure
    }
    if (active()) onCandidate(candidate)
}

internal fun PlaybackExecutionRoute?.isOnline(): Boolean =
    this == PlaybackExecutionRoute.OnlineRuleSniff || this == PlaybackExecutionRoute.OnlineDirectStream
