package io.github.red060324.kirastream.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DetailViewModel(
    initialBgmId: Long,
    private val repository: CatalogRepository,
) : ViewModel() {

    private var activeBgmId: Long = initialBgmId

    private val _uiState = MutableStateFlow(DetailUiState(bgmId = initialBgmId))
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    private var detailJob: Job? = null
    private var relationsJob: Job? = null
    private var charactersJob: Job? = null

    init {
        load()
    }

    /**
     * Switches the active anime id cleanly, cancelling any in-flight detail, relations,
     * and characters requests so stale responses from the previous anime never overwrite state.
     */
    fun switchAnime(newBgmId: Long) {
        if (newBgmId == activeBgmId) return
        cancelAllRequests()
        activeBgmId = newBgmId
        _uiState.value = DetailUiState(bgmId = newBgmId)
        load()
    }

    fun load() {
        val targetId = activeBgmId
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            _uiState.update { it.copy(bgmId = targetId, isLoading = true, errorMessage = null) }
            repository.previewDetail(targetId)?.let { old ->
                if (activeBgmId == targetId) {
                    _uiState.update { it.copy(detail = old, isLoading = false) }
                }
            }
            when (val res = repository.getAnimeDetail(targetId)) {
                is CatalogResult.Success -> {
                    if (activeBgmId == targetId) {
                        _uiState.update {
                            it.copy(isLoading = false, detail = res.data, errorMessage = null)
                        }
                    }
                }
                is CatalogResult.Failure -> {
                    if (activeBgmId == targetId) {
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = res.error.message)
                        }
                    }
                }
            }
        }
        loadRelations(forceRefresh = false)
    }

    fun onTabSelected(tab: DetailTab) {
        when (tab) {
            DetailTab.RELATIONS -> {
                if (_uiState.value.relationsState is SectionLoadState.Idle) {
                    loadRelations(forceRefresh = false)
                }
            }
            DetailTab.CHARACTERS -> {
                loadCharactersIfNeeded()
            }
            else -> Unit
        }
    }

    fun loadRelations(forceRefresh: Boolean = false) {
        val targetId = activeBgmId
        if (!forceRefresh && _uiState.value.relationsState is SectionLoadState.Loading) return
        relationsJob?.cancel()
        relationsJob = viewModelScope.launch {
            _uiState.update { it.copy(relationsState = SectionLoadState.Loading) }
            when (val res = repository.getAnimeRelations(targetId, forceRefresh = forceRefresh)) {
                is CatalogResult.Success -> {
                    if (activeBgmId == targetId) {
                        _uiState.update { it.copy(relationsState = SectionLoadState.Ready(res.data)) }
                    }
                }
                is CatalogResult.Failure -> {
                    if (activeBgmId == targetId) {
                        _uiState.update { it.copy(relationsState = SectionLoadState.Error(res.error.message)) }
                    }
                }
            }
        }
    }

    fun loadCharactersIfNeeded() {
        val current = _uiState.value.charactersState
        if (current !is SectionLoadState.Idle) return
        loadCharacters(forceRefresh = false)
    }

    fun retryCharacters() {
        loadCharacters(forceRefresh = true)
    }

    private fun loadCharacters(forceRefresh: Boolean) {
        val targetId = activeBgmId
        charactersJob?.cancel()
        charactersJob = viewModelScope.launch {
            _uiState.update { it.copy(charactersState = SectionLoadState.Loading) }
            when (val res = repository.getAnimeCharacters(targetId, forceRefresh = forceRefresh)) {
                is CatalogResult.Success -> {
                    if (activeBgmId == targetId) {
                        _uiState.update { it.copy(charactersState = SectionLoadState.Ready(res.data)) }
                    }
                }
                is CatalogResult.Failure -> {
                    if (activeBgmId == targetId) {
                        _uiState.update { it.copy(charactersState = SectionLoadState.Error(res.error.message)) }
                    }
                }
            }
        }
    }

    private fun cancelAllRequests() {
        detailJob?.cancel()
        relationsJob?.cancel()
        charactersJob?.cancel()
    }

    override fun onCleared() {
        cancelAllRequests()
        super.onCleared()
    }

    companion object {
        fun factory(bgmId: Long, repository: CatalogRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return DetailViewModel(bgmId, repository) as T
                }
            }
    }
}
