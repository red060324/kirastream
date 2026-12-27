package io.github.red060324.kirastream.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.policy.AnimeSearchQuery
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SearchMode { KEYWORD, AI_SEMANTIC }

data class SearchUiState(
    val mode: SearchMode = SearchMode.AI_SEMANTIC,
    val query: String = "",
    val isLoading: Boolean = false,
    val items: List<AnimeSummary> = emptyList(),
    val aiHits: List<AiRecommendHit> = emptyList(),
    val errorMessage: String? = null,
    val hasSearched: Boolean = false,
    val measurement: Measurement? = null,
)

class SearchViewModel(
    private val catalogRepository: CatalogRepository,
    private val aiRepository: AiRepository,
    private val timings: FeatureTimings? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    @Volatile
    private var requestGeneration: Long = 0L
    private var activeJob: Job? = null
    private var pending: Measurement? = null

    /**
     * Interrupts only the M4.0 first-draw timing measurement (invoked on ON_PAUSE/ON_STOP/exit
     * via InterruptOnExit). Never cancels an active user search so returning from background
     * or notification shade still delivers the in-flight result.
     */
    internal fun leaveSearch() {
        pending?.interrupt()
        pending = null
    }

    private fun invalidateInFlight(): Long {
        val nextGen = ++requestGeneration
        activeJob?.cancel()
        activeJob = null
        leaveSearch()
        return nextGen
    }

    override fun onCleared() {
        invalidateInFlight()
    }

    fun setMode(mode: SearchMode) {
        val prev = _uiState.value
        if (mode != prev.mode) {
            invalidateInFlight()
            _uiState.update {
                it.copy(
                    mode = mode,
                    isLoading = false,
                    errorMessage = null,
                    measurement = null,
                )
            }
        } else if (prev.errorMessage != null) {
            leaveSearch()
            _uiState.update { it.copy(errorMessage = null, measurement = null) }
        }
    }

    fun onQueryChange(newQuery: String) {
        if (_uiState.value.errorMessage != null) leaveSearch()
        _uiState.update { it.copy(query = newQuery, errorMessage = null) }
    }

    fun runAiPrompt(prompt: String) {
        _uiState.update {
            it.copy(
                mode = SearchMode.AI_SEMANTIC,
                query = prompt,
                errorMessage = null,
            )
        }
        submitSearch()
    }

    fun runKeywordQuery(rawQuery: String) {
        _uiState.update {
            it.copy(
                mode = SearchMode.KEYWORD,
                query = rawQuery,
                errorMessage = null,
            )
        }
        submitSearch()
    }

    fun submitSearch() {
        val current = _uiState.value
        val trimmed = current.query.trim()
        val gen = invalidateInFlight()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "请输入搜索关键词或自然语言找番描述",
                    measurement = null,
                )
            }
            return
        }
        val parsed = if (current.mode == SearchMode.KEYWORD) AnimeSearchQuery.parse(trimmed) else null
        if (parsed != null && parsed.isEmpty) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "请输入有效的番名或 tag:<标签>",
                    measurement = null,
                )
            }
            return
        }
        val submitted = timings?.begin(if (parsed == null) Feature.AI else Feature.KEYWORD)
        pending = submitted
        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                hasSearched = true,
                measurement = null,
            )
        }
        activeJob = viewModelScope.launch {
            try {
                if (parsed != null) {
                    val res = catalogRepository.searchAnimes(query = parsed.keyword, tag = parsed.tag)
                    if (gen != requestGeneration) return@launch
                    when (res) {
                        is CatalogResult.Success -> _uiState.update { state ->
                            if (gen != requestGeneration) state
                            else state.copy(
                                isLoading = false,
                                measurement = submitted,
                                items = res.data,
                                aiHits = emptyList(),
                                errorMessage = null,
                            )
                        }
                        is CatalogResult.Failure -> _uiState.update { state ->
                            if (gen != requestGeneration) state
                            else state.copy(
                                isLoading = false,
                                measurement = submitted,
                                errorMessage = res.error.message,
                            )
                        }
                    }
                } else {
                    val res = aiRepository.recommend(trimmed, topK = 6)
                    if (gen != requestGeneration) return@launch
                    when (res) {
                        is CatalogResult.Success -> _uiState.update { state ->
                            if (gen != requestGeneration) state
                            else state.copy(
                                isLoading = false,
                                measurement = submitted,
                                aiHits = res.data,
                                items = emptyList(),
                                errorMessage = null,
                            )
                        }
                        is CatalogResult.Failure -> _uiState.update { state ->
                            if (gen != requestGeneration) state
                            else state.copy(
                                isLoading = false,
                                measurement = submitted,
                                errorMessage = res.error.message,
                            )
                        }
                    }
                }
            } finally {
                if (gen == requestGeneration) {
                    activeJob = null
                }
            }
        }
    }

    companion object {
        fun factory(
            catalogRepository: CatalogRepository,
            aiRepository: AiRepository,
            timings: FeatureTimings? = null,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SearchViewModel(catalogRepository, aiRepository, timings) as T
                }
            }
    }
}
