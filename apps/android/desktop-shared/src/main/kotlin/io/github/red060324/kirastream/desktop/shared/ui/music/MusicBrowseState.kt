package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.*
import kotlinx.coroutines.*

/** UI state survives a detour to the player. Only the visible page owns its in-flight requests. */
@Stable
internal class MusicBrowseState(private val catalog: MusicCatalogService) {
    var platform by mutableStateOf(MusicPlatform.WY)
        private set
    var charts by mutableStateOf(false)
        private set
    var discoverItems by mutableStateOf(emptyList<MusicDiscoverPlaylist>())
        private set
    var chartItems by mutableStateOf(emptyList<MusicChartSummary>())
        private set
    var busy by mutableStateOf(false)
        private set
    var exhausted by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var grid by mutableStateOf(LazyGridState())
        private set
    private var discoverPage = 0
    private var listing: Job? = null
    private var listingGeneration = 0L

    fun select(scope: CoroutineScope, platform: MusicPlatform = this.platform, charts: Boolean = this.charts) {
        if (this.platform == platform && this.charts == charts && (listing != null || error || exhausted || discoverPage > 0)) return
        closeListing()
        this.platform = platform
        this.charts = charts
        grid = LazyGridState()
        discoverPage = 0
        discoverItems = emptyList()
        chartItems = emptyList()
        exhausted = false
        loadListing(scope)
    }

    fun closeListing() {
        listingGeneration++
        listing?.cancel()
        listing = null
        busy = false
    }

    fun loadListing(scope: CoroutineScope, newBatch: Boolean = false) {
        if (busy || exhausted && !newBatch) return
        val ticket = ++listingGeneration
        val target = platform
        val page = if (exhausted) 1 else discoverPage + 1
        busy = true
        error = false
        listing = scope.launch {
            try {
                if (charts) {
                    val result = catalog.fetchCharts(target)
                    if (ticket != listingGeneration) return@launch
                    chartItems = result.distinctBy { it.id }
                    exhausted = true
                } else {
                    var next = page
                    var rows = catalog.fetchDiscoverPlaylists(target, page = next)
                    val known = discoverItems.mapTo(hashSetOf()) { it.id }
                    if (next > 1) rows = rows.filter { it.id !in known }
                    if (newBatch && rows.isEmpty() && next > 1) {
                        next = 1
                        rows = catalog.fetchDiscoverPlaylists(target, page = 1)
                    }
                    if (ticket != listingGeneration) return@launch
                    exhausted = rows.isEmpty()
                    if (newBatch) grid = LazyGridState()
                    discoverItems = if (newBatch || next == 1) rows else discoverItems + rows
                    discoverPage = next
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == listingGeneration) error = true
            } finally {
                if (ticket == listingGeneration) {
                    busy = false
                    listing = null
                }
            }
        }
    }

    val sources = catalog.availableSearchSources()
    var query by mutableStateOf("")
    var submitted by mutableStateOf("")
        private set
    var selectedSource by mutableStateOf(sources.first().sourceCode)
    private val pages = mutableStateMapOf<String, SearchPage>()
    private val requests = mutableMapOf<String, Job>()
    private var searchGeneration = 0L
    fun results(source: String) = pages[source]

    fun search(scope: CoroutineScope) {
        closeSearch()
        pages.clear()
        submitted = query.trim()
        if (submitted.isNotEmpty()) resumeSearch(scope)
    }

    fun resumeSearch(scope: CoroutineScope) {
        if (submitted.isBlank()) return
        for (source in sources) {
            val page = pages[source.sourceCode]
            if (page == null || page.loading) fetch(scope, source.sourceCode)
        }
    }

    fun fetch(scope: CoroutineScope, code: String) {
        val previous = pages[code] ?: SearchPage()
        if (submitted.isBlank() || requests[code]?.isActive == true || previous.exhausted) return
        val ticket = searchGeneration
        val keyword = submitted
        val page = previous.number + 1
        pages[code] = previous.copy(loading = true, error = false)
        requests[code] = scope.launch {
            try {
                val result = catalog.searchSourcePage(code, keyword, page)
                if (ticket != searchGeneration) return@launch
                val merged = (previous.tracks + result.tracks).distinctBy { it.key }
                pages[code] = if (result.error == null) {
                    previous.copy(tracks = merged, number = page, exhausted = merged.size == previous.tracks.size,
                        loading = false, error = false)
                } else previous.copy(error = true, loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == searchGeneration) pages[code] = previous.copy(error = true, loading = false)
            } finally {
                if (ticket == searchGeneration) requests.remove(code)
            }
        }
    }

    fun closeSearch() {
        searchGeneration++
        requests.values.forEach { it.cancel() }
        requests.clear()
    }
}

internal data class SearchPage(
    val tracks: List<AudioTrack> = emptyList(),
    val scroll: LazyListState = LazyListState(),
    val number: Int = 0,
    val error: Boolean = false,
    val loading: Boolean = false,
    val exhausted: Boolean = false,
)
