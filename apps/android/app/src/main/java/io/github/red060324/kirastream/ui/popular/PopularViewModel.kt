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

data class PopularFeedKey(
    val sort: PopularSortOption,
    val tag: String,
)

data class PopularUiState(
    val activeSort: PopularSortOption = PopularSortOption.RECENT,
    val activeTag: String = "",
    val items: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val errorMessage: String? = null,
) {
    val activeFeedKey: PopularFeedKey
        get() = PopularFeedKey(activeSort, activeTag)
}

class PopularViewModel(
    private val repository: CatalogRepository,
) : ViewModel() {

    private data class TabBucket(
        val items: List<AnimeSummary>,
        val offset: Int,
        val loaded: Long = System.currentTimeMillis(),
        val hasMore: Boolean,
    )

    private val _uiState = MutableStateFlow(PopularUiState())
    val uiState: StateFlow<PopularUiState> = _uiState.asStateFlow()

    private val buckets = mutableMapOf<PopularFeedKey, TabBucket>()
    private var requestToken = 0

    init {
        loadFeed(PopularSortOption.RECENT, "", reset = true, forceRefresh = false)
    }

    fun selectSort(sort: PopularSortOption) {
        val st = _uiState.value
        if (st.activeSort == sort && st.items.isNotEmpty()) return
        switchFeed(sort, st.activeTag)
    }

    fun selectTag(tag: String) {
        val clean = tag.trim()
        val st = _uiState.value
        if (st.activeTag == clean && st.items.isNotEmpty()) return
        switchFeed(st.activeSort, clean)
    }

    fun refresh() {
        val st = _uiState.value
        loadFeed(st.activeSort, st.activeTag, reset = true, forceRefresh = true)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoading || state.isRefreshing || state.isLoadingMore || !state.hasMore) return
        loadFeed(state.activeSort, state.activeTag, reset = false, forceRefresh = false)
    }

    private fun switchFeed(sort: PopularSortOption, tag: String) {
        val key = PopularFeedKey(sort, tag)
        val cached = buckets[key]
        if (cached != null && cached.items.isNotEmpty() && System.currentTimeMillis() - cached.loaded < 900_000) {
            ++requestToken
            _uiState.update {
                it.copy(
                    activeSort = sort,
                    activeTag = tag,
                    items = cached.items,
                    isLoading = false,
                    isRefreshing = false,
                    isLoadingMore = false,
                    hasMore = cached.hasMore,
                    errorMessage = null,
                )
            }
            return
        }
        loadFeed(sort, tag, reset = true, forceRefresh = false)
    }

    private fun loadFeed(
        sort: PopularSortOption,
        tag: String,
        reset: Boolean,
        forceRefresh: Boolean,
    ) {
        val key = PopularFeedKey(sort, tag)
        val token = ++requestToken
        val existingBucket = buckets[key]
        val pageOffset = if (reset) 0 else (existingBucket?.offset ?: _uiState.value.items.size)

        if (reset) {
            val hasExistingInSameTab = forceRefresh && existingBucket != null && existingBucket.items.isNotEmpty()
            _uiState.update {
                it.copy(
                    activeSort = sort,
                    activeTag = tag,
                    items = if (hasExistingInSameTab) existingBucket!!.items else emptyList(),
                    isLoading = !hasExistingInSameTab,
                    isRefreshing = hasExistingInSameTab,
                    isLoadingMore = false,
                    errorMessage = null,
                    hasMore = true,
                )
            }
        } else {
            _uiState.update { it.copy(isLoadingMore = true, errorMessage = null) }
        }

        viewModelScope.launch {
            if (reset && !forceRefresh) {
                repository.previewPopular(sort.key, tag)?.let { old ->
                    if (token == requestToken && old.items.isNotEmpty()) {
                        // Offline-first SWR (matching CalendarViewModel): show cached items silently
                        // without popping the user pull-to-refresh spinner on background revalidation.
                        _uiState.update { it.copy(items = old.items, isLoading = false, isRefreshing = false) }
                    }
                }
            }
            when (
                val res = repository.getPopular(
                    sort = sort.key,
                    tag = tag,
                    limit = PAGE_SIZE,
                    offset = pageOffset,
                    forceRefresh = forceRefresh,
                )
            ) {
                is CatalogResult.Success -> {
                    if (token != requestToken) return@launch
                    val incoming = res.data.items
                    val prevItems = if (reset) emptyList() else (buckets[key]?.items ?: _uiState.value.items)
                    val merged = if (reset) {
                        incoming
                    } else {
                        val seen = prevItems.map { it.bgmId }.toHashSet()
                        prevItems + incoming.filter { seen.add(it.bgmId) }
                    }
                    val nextOffset = pageOffset + incoming.size
                    val nextHasMore = res.data.hasMore && incoming.isNotEmpty()
                    buckets[key] = TabBucket(
                        items = merged,
                        offset = nextOffset,
                        hasMore = nextHasMore,
                    )
                    _uiState.update { prev ->
                        prev.copy(
                            activeSort = sort,
                            activeTag = tag,
                            items = merged,
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            hasMore = nextHasMore,
                            errorMessage = null,
                        )
                    }
                }
                is CatalogResult.Failure -> {
                    if (token != requestToken) return@launch
                    _uiState.update { prev ->
                        prev.copy(
                            isLoading = false,
                            isRefreshing = false,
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
