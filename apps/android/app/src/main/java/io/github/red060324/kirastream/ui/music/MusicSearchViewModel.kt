package io.github.red060324.kirastream.ui.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlatformSearchState(
    val tracks: List<AudioTrack> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: MusicError? = null,
    val loadMoreError: String? = null,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class MusicSearchUiState(
    val inputQuery: String = "",
    val committedQuery: String = "",
    val selectedPlatform: MusicPlatform = MusicPlatform.WY,
    val isInitialSearching: Boolean = false,
    val platforms: Map<MusicPlatform, PlatformSearchState> = emptyMap(),
)

/**
 * Coroutine-scope-injected state holder for multi-platform paginated music search.
 * Hosted by [MusicSearchViewModel] (bound to `music_search` NavBackStackEntry lifecycle) in production,
 * or by `rememberCoroutineScope()` in standalone Compose UI tests — guaranteeing zero leaked coroutines.
 */
class MusicSearchStateHolder(
    private val catalogService: MusicCatalogService,
    private val scope: CoroutineScope,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
) {
    private val _uiState = MutableStateFlow(MusicSearchUiState())
    val uiState: StateFlow<MusicSearchUiState> = _uiState.asStateFlow()

    private var searchGeneration: Long = 0L
    private var initialSearchJob: Job? = null
    private val loadMoreJobs: MutableMap<MusicPlatform, Job> = mutableMapOf()

    fun onInputQueryChange(value: String) {
        _uiState.update { it.copy(inputQuery = value) }
    }

    fun selectPlatform(platform: MusicPlatform) {
        _uiState.update { it.copy(selectedPlatform = platform) }
    }

    fun updateScrollPosition(platform: MusicPlatform, index: Int, offset: Int) {
        _uiState.update { cur ->
            val existing = cur.platforms[platform] ?: return@update cur
            if (existing.scrollIndex == index && existing.scrollOffset == offset) return@update cur
            cur.copy(
                platforms = cur.platforms + (platform to existing.copy(scrollIndex = index, scrollOffset = offset)),
            )
        }
    }

    fun submitSearch(rawKeyword: String = _uiState.value.inputQuery) {
        val clean = rawKeyword.trim()
        if (clean.isEmpty()) return
        val gen = ++searchGeneration
        initialSearchJob?.cancel()
        loadMoreJobs.values.forEach { it.cancel() }
        loadMoreJobs.clear()

        _uiState.update {
            it.copy(
                inputQuery = rawKeyword,
                committedQuery = clean,
                isInitialSearching = true,
            )
        }

        initialSearchJob = scope.launch {
            val results = try {
                catalogService.searchAcrossPlatforms(
                    query = clean,
                    targetPlatforms = MusicPlatform.entries,
                    limitPerPlatform = pageSize,
                )
            } catch (e: CancellationException) {
                throw e
            }
            if (gen != searchGeneration) return@launch
            val nextMap = results.associate { res ->
                val deduped = res.tracks.distinctBy { it.key.serialized }
                res.platform to PlatformSearchState(
                    tracks = deduped,
                    page = if (res.error == null) 1 else 0,
                    hasMore = res.error == null && deduped.size >= pageSize,
                    isLoadingMore = false,
                    error = res.error,
                    loadMoreError = null,
                    scrollIndex = 0,
                    scrollOffset = 0,
                )
            }
            _uiState.update {
                if (gen != searchGeneration) it
                else it.copy(isInitialSearching = false, platforms = nextMap)
            }
        }
    }

    fun loadNextPage(platform: MusicPlatform) {
        val cur = _uiState.value
        val query = cur.committedQuery.trim()
        if (query.isEmpty() || cur.isInitialSearching) return
        val pState = cur.platforms[platform] ?: return
        if (!pState.hasMore || pState.isLoadingMore || pState.error != null) return

        val gen = searchGeneration
        val nextPage = pState.page + 1
        _uiState.update { state ->
            val latest = state.platforms[platform] ?: return@update state
            state.copy(
                platforms = state.platforms + (platform to latest.copy(isLoadingMore = true, loadMoreError = null)),
            )
        }

        loadMoreJobs[platform]?.cancel()
        loadMoreJobs[platform] = scope.launch {
            val result = try {
                catalogService.searchPlatformPage(
                    platform = platform,
                    query = query,
                    page = nextPage,
                    limit = pageSize,
                )
            } catch (e: CancellationException) {
                throw e
            }
            if (gen != searchGeneration) return@launch
            _uiState.update { state ->
                if (gen != searchGeneration) return@update state
                val latest = state.platforms[platform] ?: return@update state
                val resultError = result.error
                if (resultError != null) {
                    state.copy(
                        platforms = state.platforms + (
                            platform to latest.copy(
                                isLoadingMore = false,
                                loadMoreError = resultError.userMessage,
                            )
                        ),
                    )
                } else {
                    val existingKeys = latest.tracks.mapTo(hashSetOf()) { it.key.serialized }
                    val appended = result.tracks.filter { existingKeys.add(it.key.serialized) }
                    val hasMore = appended.isNotEmpty() && result.tracks.size >= pageSize
                    state.copy(
                        platforms = state.platforms + (
                            platform to latest.copy(
                                tracks = latest.tracks + appended,
                                page = if (appended.isNotEmpty()) nextPage else latest.page,
                                hasMore = hasMore,
                                isLoadingMore = false,
                                loadMoreError = null,
                            )
                        ),
                    )
                }
            }
        }
    }

    fun retryLoadMore(platform: MusicPlatform) {
        _uiState.update { state ->
            val latest = state.platforms[platform] ?: return@update state
            state.copy(platforms = state.platforms + (platform to latest.copy(loadMoreError = null)))
        }
        loadNextPage(platform)
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 20
    }
}

class MusicSearchViewModel(
    catalogService: MusicCatalogService,
) : ViewModel() {

    val stateHolder: MusicSearchStateHolder = MusicSearchStateHolder(
        catalogService = catalogService,
        scope = viewModelScope,
    )

    val uiState: StateFlow<MusicSearchUiState>
        get() = stateHolder.uiState

    fun onInputQueryChange(value: String) = stateHolder.onInputQueryChange(value)
    fun selectPlatform(platform: MusicPlatform) = stateHolder.selectPlatform(platform)
    fun updateScrollPosition(platform: MusicPlatform, index: Int, offset: Int) =
        stateHolder.updateScrollPosition(platform, index, offset)
    fun submitSearch(rawKeyword: String = uiState.value.inputQuery) = stateHolder.submitSearch(rawKeyword)
    fun loadNextPage(platform: MusicPlatform) = stateHolder.loadNextPage(platform)
    fun retryLoadMore(platform: MusicPlatform) = stateHolder.retryLoadMore(platform)

    companion object {
        fun factory(catalogService: MusicCatalogService): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MusicSearchViewModel(catalogService) as T
            }
    }
}
