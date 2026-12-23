package io.github.red060324.kirastream.ui.detail

import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.RelatedSubject

enum class DetailTab(val label: String) {
    OVERVIEW("概览"),
    EPISODES("选集"),
    RELATIONS("关联"),
    CHARACTERS("角色"),
}

sealed interface SectionLoadState<out T> {
    data object Idle : SectionLoadState<Nothing>
    data object Loading : SectionLoadState<Nothing>
    data class Ready<T>(val items: List<T>) : SectionLoadState<T>
    data class Error(val message: String) : SectionLoadState<Nothing>
}

data class SelectedSourceEpisodes(
    val rule: KazumiRule,
    val detailUrl: String,
    val roads: List<RuleChapterRoad> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

data class DetailUiState(
    val bgmId: Long = 0L,
    val isLoading: Boolean = true,
    val detail: AnimeDetail? = null,
    val errorMessage: String? = null,
    val relationsState: SectionLoadState<RelatedSubject> = SectionLoadState.Idle,
    val charactersState: SectionLoadState<AnimeCharacter> = SectionLoadState.Idle,
) {
    val showRankBadge: Boolean
        get() = (detail?.anime?.rank ?: 0) > 0
}

sealed interface DetailFabAction {
    val label: String

    data class ResumeWatch(
        val record: LocalWatchRecord,
        val rule: KazumiRule?,
        val completedOffline: OfflineDownloadItem?,
    ) : DetailFabAction {
        override val label: String = "继续看 ${record.episodeTitle}"
    }

    data class PlaySelectedSource(
        val rule: KazumiRule,
        val detailUrl: String,
    ) : DetailFabAction {
        override val label: String = "开始观看"
    }

    data class PlayOfflineOnly(
        val offlineItem: OfflineDownloadItem,
    ) : DetailFabAction {
        override val label: String = "离线观看"
    }

    data object GoToRuleManager : DetailFabAction {
        override val label: String = "配置规则"
    }

    data object OpenSourcePicker : DetailFabAction {
        override val label: String = "开始观看"
    }
}

/**
 * Pure 5-state FAB resolver matching AC-4:
 * 1. Existing watch record (with valid installed rule OR matching completed offline episode) -> ResumeWatch
 * 2. Source already selected with loaded roads in Episodes tab -> PlaySelectedSource
 * 3. No installed rules, but has completed offline episode(s) -> PlayOfflineOnly
 * 4. No installed rules and no offline episodes -> GoToRuleManager
 * 5. Has installed rules and no selected source yet -> OpenSourcePicker
 */
object DetailFabPolicy {
    fun resolve(
        installedRules: List<KazumiRule>,
        savedWatchRecord: LocalWatchRecord?,
        selectedSource: SelectedSourceEpisodes?,
        offlineItems: List<OfflineDownloadItem>,
    ): DetailFabAction {
        val completedOffline = offlineItems.filter { it.state == DownloadState.COMPLETED }
        if (savedWatchRecord != null) {
            val rememberedRule = installedRules.firstOrNull { it.name == savedWatchRecord.ruleName }
                ?.takeIf { savedWatchRecord.detailUrl.isNotBlank() }
            val matchingOffline = completedOffline.firstOrNull { item ->
                item.title == savedWatchRecord.episodeTitle
            } ?: completedOffline.firstOrNull()
            if (rememberedRule != null || matchingOffline != null) {
                return DetailFabAction.ResumeWatch(
                    record = savedWatchRecord,
                    rule = rememberedRule,
                    completedOffline = matchingOffline,
                )
            }
        }
        if (selectedSource != null && selectedSource.roads.isNotEmpty() && selectedSource.roads.any { it.episodes.isNotEmpty() }) {
            return DetailFabAction.PlaySelectedSource(
                rule = selectedSource.rule,
                detailUrl = selectedSource.detailUrl,
            )
        }
        if (installedRules.isEmpty()) {
            val firstOffline = completedOffline.firstOrNull()
            return if (firstOffline != null) {
                DetailFabAction.PlayOfflineOnly(firstOffline)
            } else {
                DetailFabAction.GoToRuleManager
            }
        }
        return DetailFabAction.OpenSourcePicker
    }
}
