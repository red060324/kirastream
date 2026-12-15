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

data class PopularCategory(
    val id: String,
    val label: String,
    val sort: String,
    val tag: String,
)

val POPULAR_CATEGORIES: List<PopularCategory> = listOf(
    PopularCategory("heat", "热门趋势", sort = "heat", tag = ""),
    PopularCategory("recent", "近期热播", sort = "recent", tag = ""),
    PopularCategory("rank", "高分神作", sort = "rank", tag = ""),
    PopularCategory("tag_daily", "日常", sort = "heat", tag = "日常"),
    PopularCategory("tag_fantasy", "奇幻", sort = "heat", tag = "奇幻"),
    PopularCategory("tag_school", "校园", sort = "heat", tag = "校园"),
    PopularCategory("tag_comedy", "搞笑", sort = "heat", tag = "搞笑"),
    PopularCategory("tag_romance", "恋爱", sort = "heat", tag = "恋爱"),
    PopularCategory("tag_mystery", "悬疑", sort = "heat", tag = "悬疑"),
    PopularCategory("tag_action", "热血", sort = "heat", tag = "热血"),
    PopularCategory("tag_original", "原创", sort = "heat", tag = "原创"),
    PopularCategory("tag_healing", "治愈", sort = "heat", tag = "治愈"),
    PopularCategory("tag_isekai", "异世界", sort = "heat", tag = "异世界"),
    PopularCategory("tag_scifi", "科幻", sort = "heat", tag = "科幻"),
    PopularCategory("tag_yuri", "百合", sort = "heat", tag = "百合"),
    PopularCategory("tag_ln", "轻改", sort = "heat", tag = "轻改"),
    PopularCategory("tag_mecha", "机战", sort = "heat", tag = "机战"),
    PopularCategory("tag_idol", "偶像", sort = "heat", tag = "偶像"),
)

data class PopularUiState(
    val activeCategory: PopularCategory = POPULAR_CATEGORIES.first(),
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
        loadCategory(POPULAR_CATEGORIES.first(), reset = true)
    }

    fun selectCategory(category: PopularCategory) {
        if (_uiState.value.activeCategory.id == category.id && _uiState.value.items.isNotEmpty()) {
            return
        }
        loadCategory(category, reset = true)
    }

    fun refresh() {
        loadCategory(_uiState.value.activeCategory, reset = true)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoading || state.isLoadingMore || !state.hasMore) return
        loadCategory(state.activeCategory, reset = false)
    }

    private fun loadCategory(category: PopularCategory, reset: Boolean) {
        val token = ++requestToken
        if (reset) {
            currentOffset = 0
            _uiState.update {
                it.copy(
                    activeCategory = category,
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
                    sort = category.sort,
                    tag = category.tag,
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
        private const val PAGE_SIZE = 24

        fun factory(repository: CatalogRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PopularViewModel(repository) as T
                }
            }
    }
}
