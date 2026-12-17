package io.github.red060324.kirastream.ui.popular

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PopularSortOption(val key: String, val label: String) {
    RECENT("recent", "近期热播"),
    RANK("rank", "高分榜"),
    HEAT("heat", "热度总榜"),
}

val POPULAR_GENRE_TAGS: List<String> = listOf(
    "日常",
    "奇幻",
    "校园",
    "搞笑",
    "恋爱",
    "悬疑",
    "热血",
    "原创",
    "治愈",
    "异世界",
    "科幻",
    "百合",
    "轻改",
    "机战",
    "偶像",
)

data class PopularUiState(
    val activeSort: PopularSortOption = PopularSortOption.RECENT,
    val activeTag: String = "",
    val items: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val errorMessage: String? = null,
)

class PopularViewModel(
    private val repository: CatalogRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PopularUiState())
    val uiState: StateFlow<PopularUiState> = _uiState.asStateFlow()

    private var currentOffset = 0
    private var requestToken = 0

    init {
        loadFeed(PopularSortOption.RECENT, "", reset = true)
    }

    fun selectSort(sort: PopularSortOption) {
        val st = _uiState.value
        if (st.activeSort == sort && st.items.isNotEmpty()) return
        loadFeed(sort, st.activeTag, reset = true)
    }

    fun selectTag(tag: String) {
        val clean = tag.trim()
        val st = _uiState.value
        if (st.activeTag == clean && st.items.isNotEmpty()) return
        loadFeed(st.activeSort, clean, reset = true)
    }

    fun refresh() {
        val st = _uiState.value
        loadFeed(st.activeSort, st.activeTag, reset = true)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoading || state.isLoadingMore || !state.hasMore) return
        loadFeed(state.activeSort, state.activeTag, reset = false)
    }

    private fun loadFeed(sort: PopularSortOption, tag: String, reset: Boolean) {
        val token = ++requestToken
        if (reset) {
            currentOffset = 0
            _uiState.update {
                it.copy(
                    activeSort = sort,
                    activeTag = tag,
                    isLoading = true,
                    isLoadingMore = false,
                    errorMessage = null,
                    hasMore = true,
                )
            }
        } else {
            _uiState.update { it.copy(isLoadingMore = true, errorMessage = null) }
        }

        val pageOffset = currentOffset
        viewModelScope.launch {
            when (
                val res = repository.getPopular(
                    sort = sort.key,
                    tag = tag,
                    limit = PAGE_SIZE,
                    offset = pageOffset,
                )
            ) {
                is CatalogResult.Success -> {
                    if (token != requestToken) return@launch
                    val incoming = res.data.items
                    currentOffset = pageOffset + incoming.size
                    _uiState.update { prev ->
                        val merged = if (reset) {
                            incoming
                        } else {
                            val seen = prev.items.map { it.bgmId }.toHashSet()
                            prev.items + incoming.filter { seen.add(it.bgmId) }
                        }
                        prev.copy(
                            items = merged,
                            isLoading = false,
                            isLoadingMore = false,
                            hasMore = res.data.hasMore && incoming.isNotEmpty(),
                            errorMessage = null,
                        )
                    }
                }
                is CatalogResult.Failure -> {
                    if (token != requestToken) return@launch
                    _uiState.update { prev ->
                        prev.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            errorMessage = if (prev.items.isEmpty()) res.error.message else null,
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val PAGE_SIZE = 20

        fun factory(repository: CatalogRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PopularViewModel(repository) as T
                }
            }
    }
}
