package io.github.red060324.kirastream.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

enum class TimelineSortMode(val key: String, val label: String) {
    POPULARITY("popularity", "热度"),
    RATING("rating", "评分"),
    AIR_DATE("air_date", "最新");

    companion object {
        fun fromKey(key: String?): TimelineSortMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: POPULARITY
    }
}

data class SeasonSelection(
    val year: Int,
    val season: Int, // 1=冬(1月), 2=春(4月), 3=夏(7月), 4=秋(10月)
) {
    val seasonName: String
        get() = when (season) {
            1 -> "冬季"
            2 -> "春季"
            3 -> "夏季"
            else -> "秋季"
        }

    val monthRangeLabel: String
        get() = when (season) {
            1 -> "1-3月"
            2 -> "4-6月"
            3 -> "7-9月"
            else -> "10-12月"
        }

    val displayTitle: String
        get() = "${year}年 $seasonName"

    companion object {
        fun current(today: LocalDate = LocalDate.now()): SeasonSelection {
            val s = ((today.monthValue - 1) / 3) + 1
            return SeasonSelection(year = today.year, season = s)
        }
    }
}

data class CalendarUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val selectedWeekday: Int = LocalDate.now().dayOfWeek.value,
    val selectedSeason: SeasonSelection = SeasonSelection.current(),
    val isCurrentSeason: Boolean = true,
    val sortMode: TimelineSortMode = TimelineSortMode.POPULARITY,
    val days: List<CalendarDay> = emptyList(),
    val errorMessage: String? = null,
) {
    fun sortedItemsFor(weekday: Int): List<AnimeSummary> {
        val raw = CatalogFormatters.pickDayItems(days, weekday)
        return when (sortMode) {
            TimelineSortMode.POPULARITY -> raw.sortedWith(
                compareByDescending<AnimeSummary> { it.ratingCount }
                    .thenByDescending { it.rating },
            )
            TimelineSortMode.RATING -> raw.sortedWith(
                compareByDescending<AnimeSummary> { it.rating }
                    .thenByDescending { it.ratingCount },
            )
            TimelineSortMode.AIR_DATE -> raw.sortedWith(
                compareByDescending<AnimeSummary> { it.airDate }
                    .thenByDescending { it.ratingCount },
            )
        }
    }

    val activeItems: List<AnimeSummary>
        get() = sortedItemsFor(selectedWeekday)
}

class CalendarViewModel(
    private val repository: CatalogRepository,
    initialWeekday: Int = LocalDate.now().dayOfWeek.value,
    initialSortMode: TimelineSortMode = TimelineSortMode.POPULARITY,
    private val onPersistSortMode: (TimelineSortMode) -> Unit = {},
) : ViewModel() {

    private val currentSeason = SeasonSelection.current()

    private val _uiState = MutableStateFlow(
        CalendarUiState(
            selectedWeekday = initialWeekday,
            selectedSeason = currentSeason,
            isCurrentSeason = true,
            sortMode = initialSortMode,
        ),
    )
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    init {
        load(forceRefresh = false)
    }

    fun selectWeekday(weekday: Int) {
        _uiState.update { it.copy(selectedWeekday = weekday.coerceIn(1, 7)) }
    }

    fun selectSortMode(mode: TimelineSortMode) {
        if (_uiState.value.sortMode == mode) return
        _uiState.update { it.copy(sortMode = mode) }
        onPersistSortMode(mode)
    }

    fun selectSeason(selection: SeasonSelection) {
        val isCurr = selection == currentSeason
        if (_uiState.value.selectedSeason == selection && _uiState.value.days.isNotEmpty()) {
            return
        }
        _uiState.update {
            it.copy(
                selectedSeason = selection,
                isCurrentSeason = isCurr,
                days = emptyList(),
                isLoading = true,
                errorMessage = null,
            )
        }
        load(forceRefresh = false)
    }

    fun resetToCurrentSeason() {
        selectSeason(currentSeason)
    }

    fun refresh() {
        load(forceRefresh = true)
    }

    private var requestToken = 0L

    private fun load(forceRefresh: Boolean) {
        val token = ++requestToken
        val targetSeason = _uiState.value.selectedSeason
        val isCurr = targetSeason == currentSeason
        viewModelScope.launch {
            _uiState.update {
                val hasData = it.days.isNotEmpty()
                it.copy(
                    isLoading = !hasData,
                    isRefreshing = forceRefresh && hasData,
                    errorMessage = null,
                )
            }
            if (!forceRefresh) {
                repository.previewCalendar(if (isCurr) null else targetSeason.year, if (isCurr) null else targetSeason.season)?.let { old ->
                    _uiState.update { if (token == requestToken && it.selectedSeason == targetSeason) it.copy(days = old, isLoading = false) else it }
                }
            }
            val res = if (isCurr) {
                repository.getCalendar(forceRefresh = forceRefresh)
            } else {
                repository.getSeasonCalendar(
                    year = targetSeason.year,
                    season = targetSeason.season,
                    forceRefresh = forceRefresh,
                )
            }
            if (token != requestToken) return@launch
            when (res) {
                is CatalogResult.Success -> _uiState.update {
                    if (it.selectedSeason != targetSeason) return@update it
                    it.copy(isLoading = false, isRefreshing = false, days = res.data, errorMessage = null)
                }
                is CatalogResult.Failure -> _uiState.update {
                    if (it.selectedSeason != targetSeason) return@update it
                    if (it.days.isNotEmpty()) {
                        it.copy(isLoading = false, isRefreshing = false)
                    } else {
                        it.copy(isLoading = false, isRefreshing = false, errorMessage = res.error.message)
                    }
                }
            }
        }
    }

    companion object {
        fun factory(
            repository: CatalogRepository,
            initialSortMode: TimelineSortMode = TimelineSortMode.POPULARITY,
            onPersistSortMode: (TimelineSortMode) -> Unit = {},
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CalendarViewModel(
                        repository = repository,
                        initialSortMode = initialSortMode,
                        onPersistSortMode = onPersistSortMode,
                    ) as T
                }
            }
    }
}
