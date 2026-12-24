package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import kotlinx.coroutines.CancellationException

data class OneClickEnableOutcome(
    val installed: List<LxScriptRecord>,
    val failures: List<Pair<String, String>>,
) {
    val installedCount: Int get() = installed.size
    val hasFailures: Boolean get() = failures.isNotEmpty()
}

/**
 * Explicit user-triggered use case that fetches the configured (or default self-hosted)
 * recommended music source repository and installs its validated scripts in one click.
 *
 * Strictly NEVER runs automatically on screen open; enforces SHA-256 verification via
 * [LxScriptProvider.installFromCatalogItem]. When installing into an empty script library,
 * promotes the first successfully installed script as primary and stores the remaining
 * scripts behind it in `music_script_order_json`.
 */
class OneClickRecommendedSourceUseCase(
    private val scriptStore: LxScriptStore,
    private val scriptProvider: LxScriptProvider,
    private val preferences: MusicPreferences,
    private val onConfigChanged: () -> Unit = {},
) {
    suspend fun execute(
        explicitRepoUrl: String? = null,
        explicitUseMirror: Boolean? = null,
    ): OneClickEnableOutcome {
        val repoUrl = (explicitRepoUrl?.takeIf { it.isNotBlank() }
            ?: preferences.getSourceRepoUrl().ifBlank { RecommendedMusicSources.DEFAULT_REPO_URL })
        val useMirror = explicitUseMirror ?: preferences.isSourceRepoMirrorEnabled()

        val items = scriptProvider.fetchSourceCatalog(repoUrl = repoUrl, useMirror = useMirror)
        if (items.isEmpty()) {
            throw MusicDomainException(MusicError.ScriptInvalid("推荐音源仓库暂无可用条目"))
        }

        val wasEmpty = scriptStore.getScripts().isEmpty()
        val installed = mutableListOf<LxScriptRecord>()
        val failures = mutableListOf<Pair<String, String>>()

        for (item in items) {
            try {
                val shouldActivate = wasEmpty && installed.isEmpty()
                val record = scriptProvider.installFromCatalogItem(
                    item = item,
                    repoUrl = repoUrl,
                    useMirror = useMirror,
                    activateForNew = shouldActivate,
                )
                installed += record
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicDomainException) {
                if (e.error is MusicError.SecurityViolation && items.size == 1) {
                    throw e
                }
                failures += item.name to e.error.userMessage
            } catch (e: Throwable) {
                failures += item.name to MusicHttpGuard.redactSecrets(e.message).ifBlank { "安装失败" }
            }
        }

        if (installed.isNotEmpty()) {
            val existingOrder = preferences.getScriptPriorityOrder()
            val mergedOrder = (existingOrder + installed.map { it.id }).distinct()
            preferences.setScriptPriorityOrder(mergedOrder)
            onConfigChanged()
        } else if (failures.isNotEmpty()) {
            val firstErr = failures.first().second
            if (firstErr.contains("sha256", ignoreCase = true) || firstErr.contains("安全", ignoreCase = true)) {
                throw MusicDomainException(MusicError.SecurityViolation(firstErr))
            }
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = firstErr))
        }

        return OneClickEnableOutcome(installed = installed, failures = failures)
    }
}
