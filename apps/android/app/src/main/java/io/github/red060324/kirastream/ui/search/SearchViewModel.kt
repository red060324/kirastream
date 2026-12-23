package io.github.red060324.kirastream.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.policy.AnimeSearchQuery
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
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
)

class SearchViewModel(
    private val catalogRepository: CatalogRepository,
    private val aiRepository: AiRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    fun setMode(mode: SearchMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun onQueryChange(newQuery: String) {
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
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "请输入搜索关键词或自然语言找番描述") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, hasSearched = true) }
            when (current.mode) {
                SearchMode.KEYWORD -> {
                    val parsed = AnimeSearchQuery.parse(trimmed)
                    if (parsed.isEmpty) {
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = "请输入有效的番名或 tag:<标签>")
                        }
                        return@launch
                    }
                    when (val res = catalogRepository.searchAnimes(query = parsed.keyword, tag = parsed.tag)) {
                        is CatalogResult.Success -> _uiState.update {
                            it.copy(isLoading = false, items = res.data, aiHits = emptyList(), errorMessage = null)
                        }
                        is CatalogResult.Failure -> _uiState.update {
                            it.copy(isLoading = false, errorMessage = res.error.message)
                        }
                    }
                }
                SearchMode.AI_SEMANTIC -> when (val res = aiRepository.recommend(trimmed, topK = 6)) {
                    is CatalogResult.Success -> _uiState.update {
                        it.copy(isLoading = false, aiHits = res.data, items = emptyList(), errorMessage = null)
                    }
                    is CatalogResult.Failure -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = res.error.message)
                    }
                }
            }
        }
    }

    companion object {
        fun factory(
            catalogRepository: CatalogRepository,
            aiRepository: AiRepository,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SearchViewModel(catalogRepository, aiRepository) as T
                }
            }
    }
}
