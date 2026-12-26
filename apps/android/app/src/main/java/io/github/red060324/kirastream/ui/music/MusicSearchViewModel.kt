package io.github.red060324.kirastream.ui.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.diagnostics.Measurement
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
    val selectedSourceCode: String = MusicPlatform.WY.code,
    val isInitialSearching: Boolean = false,
    val measurement: Measurement? = null,
    val sources: Map<String, PlatformSearchState> = emptyMap(),
) {
    val selectedPlatform: MusicPlatform
        get() = MusicPlatform.fromCode(selectedSourceCode) ?: MusicPlatform.WY

    val platforms: Map<MusicPlatform, PlatformSearchState>
        get() = buildMap {
            for ((code, state) in sources) {
                MusicPlatform.fromCode(code)?.let { put(it, state) }
            }
        }
}

/**
 * Coroutine-scope-injected state holder for open multi-source paginated music search.
 * Hosted by [MusicSearchViewModel] (bound to `music_search` NavBackStackEntry lifecycle) in production,
 * or by `rememberCoroutineScope()` in standalone Compose UI tests — guaranteeing zero leaked coroutines.
 */
class MusicSearchStateHolder(
    private val catalogService: MusicCatalogService,
    private val scope: CoroutineScope,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val timings: FeatureTimings? = null,
) {
    private val _uiState = MutableStateFlow(
        MusicSearchUiState(
            selectedSourceCode = catalogService.availableSearchSources().firstOrNull()?.sourceCode
                ?: MusicPlatform.WY.code,
        ),
    )
    val uiState: StateFlow<MusicSearchUiState> = _uiState.asStateFlow()

    private var searchGeneration: Long = 0L
    private var pending: Measurement? = null

    internal fun leaveSearch() {
        pending?.interrupt()
        pending = null
    }

    private var initialSearchJob: Job? = null
    private val loadMoreJobs: MutableMap<String, Job> = mutableMapOf()

    fun onInputQueryChange(value: String) {
        _uiState.update { it.copy(inputQuery = value) }
    }

    fun selectSource(sourceCode: String) {
        _uiState.update { it.copy(selectedSourceCode = sourceCode) }
    }

    fun selectPlatform(platform: MusicPlatform) = selectSource(platform.code)

    fun updateScrollPosition(sourceCode: String, index: Int, offset: Int) {
        _uiState.update { cur ->
            val existing = cur.sources[sourceCode] ?: return@update cur
            if (existing.scrollIndex == index && existing.scrollOffset == offset) return@update cur
            cur.copy(
                sources = cur.sources + (sourceCode to existing.copy(scrollIndex = index, scrollOffset = offset)),
            )
        }
    }

    fun updateScrollPosition(platform: MusicPlatform, index: Int, offset: Int) =
        updateScrollPosition(platform.code, index, offset)

    fun submitSearch(rawKeyword: String = _uiState.value.inputQuery) {
        val clean = rawKeyword.trim()
        if (clean.isEmpty()) return
        leaveSearch()
        val submitted = timings?.begin(Feature.SONG_SEARCH)
        pending = submitted
        val gen = ++searchGeneration
        initialSearchJob?.cancel()
        loadMoreJobs.values.forEach { it.cancel() }
        loadMoreJobs.clear()

        _uiState.update {
            it.copy(
                inputQuery = rawKeyword,
                committedQuery = clean,
                isInitialSearching = true,
                measurement = null,
            )
        }

        initialSearchJob = scope.launch {
            val results = try {
                catalogService.searchAllSources(
                    query = clean,
                    limitPerSource = pageSize,
                )
            } catch (e: CancellationException) {
                throw e
            }
            if (gen != searchGeneration) return@launch
            val nextMap = results.associate { res ->
                val deduped = res.tracks.distinctBy { it.key.serialized }
                res.sourceCode to PlatformSearchState(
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
                else it.copy(isInitialSearching = false, sources = nextMap, measurement = submitted)
            }
        }
    }

    fun loadNextPage(sourceCode: String) {
        val cur = _uiState.value
        val query = cur.committedQuery.trim()
        if (query.isEmpty() || cur.isInitialSearching) return
        val pState = cur.sources[sourceCode] ?: return
        if (!pState.hasMore || pState.isLoadingMore || pState.error != null) return

        val gen = searchGeneration
        val nextPage = pState.page + 1
        _uiState.update { state ->
            val latest = state.sources[sourceCode] ?: return@update state
            state.copy(
                sources = state.sources + (sourceCode to latest.copy(isLoadingMore = true, loadMoreError = null)),
            )
        }

        loadMoreJobs[sourceCode]?.cancel()
        loadMoreJobs[sourceCode] = scope.launch {
            val result = try {
                catalogService.searchSourcePage(
                    sourceCode = sourceCode,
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
                val latest = state.sources[sourceCode] ?: return@update state
                val resultError = result.error
                if (resultError != null) {
                    state.copy(
                        sources = state.sources + (
                            sourceCode to latest.copy(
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
                        sources = state.sources + (
                            sourceCode to latest.copy(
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

    fun loadNextPage(platform: MusicPlatform) = loadNextPage(platform.code)

    fun retryLoadMore(sourceCode: String) {
        _uiState.update { state ->
            val latest = state.sources[sourceCode] ?: return@update state
            state.copy(sources = state.sources + (sourceCode to latest.copy(loadMoreError = null)))
        }
        loadNextPage(sourceCode)
    }

    fun retryLoadMore(platform: MusicPlatform) = retryLoadMore(platform.code)

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 20
    }
}

class MusicSearchViewModel(
    catalogService: MusicCatalogService,
    timings: FeatureTimings? = null,
) : ViewModel() {

    val stateHolder: MusicSearchStateHolder = MusicSearchStateHolder(
        catalogService = catalogService,
        scope = viewModelScope,
        timings = timings,
    )

    override fun onCleared() = stateHolder.leaveSearch()

    val uiState: StateFlow<MusicSearchUiState>
        get() = stateHolder.uiState

    fun onInputQueryChange(value: String) = stateHolder.onInputQueryChange(value)
    fun selectSource(sourceCode: String) = stateHolder.selectSource(sourceCode)
    fun selectPlatform(platform: MusicPlatform) = stateHolder.selectPlatform(platform)
    fun updateScrollPosition(sourceCode: String, index: Int, offset: Int) =
        stateHolder.updateScrollPosition(sourceCode, index, offset)
    fun updateScrollPosition(platform: MusicPlatform, index: Int, offset: Int) =
        stateHolder.updateScrollPosition(platform, index, offset)
    fun submitSearch(rawKeyword: String = uiState.value.inputQuery) = stateHolder.submitSearch(rawKeyword)
    fun loadNextPage(sourceCode: String) = stateHolder.loadNextPage(sourceCode)
    fun loadNextPage(platform: MusicPlatform) = stateHolder.loadNextPage(platform)
    fun retryLoadMore(sourceCode: String) = stateHolder.retryLoadMore(sourceCode)
    fun retryLoadMore(platform: MusicPlatform) = stateHolder.retryLoadMore(platform)

    companion object {
        fun factory(catalogService: MusicCatalogService, timings: FeatureTimings? = null): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MusicSearchViewModel(catalogService, timings) as T
            }
    }
}
