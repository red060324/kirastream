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

data class CalendarUiState(
    val isLoading: Boolean = true,
    val selectedWeekday: Int = LocalDate.now().dayOfWeek.value,
    val days: List<CalendarDay> = emptyList(),
    val errorMessage: String? = null,
) {
    val activeItems: List<AnimeSummary>
        get() = CatalogFormatters.pickDayItems(days, selectedWeekday)
}

class CalendarViewModel(
    private val repository: CatalogRepository,
    initialWeekday: Int = LocalDate.now().dayOfWeek.value,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CalendarUiState(selectedWeekday = initialWeekday))
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    init {
        load(forceRefresh = false)
    }

    fun selectWeekday(weekday: Int) {
        _uiState.update { it.copy(selectedWeekday = weekday.coerceIn(1, 7)) }
    }

    fun refresh() {
        load(forceRefresh = true)
    }

    private fun load(forceRefresh: Boolean) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = it.days.isEmpty(),
                    errorMessage = null,
                )
            }
            when (val res = repository.getCalendar(forceRefresh = forceRefresh)) {
                is CatalogResult.Success -> _uiState.update {
                    it.copy(isLoading = false, days = res.data, errorMessage = null)
                }
                is CatalogResult.Failure -> _uiState.update {
                    if (it.days.isNotEmpty()) {
                        it.copy(isLoading = false)
                    } else {
                        it.copy(isLoading = false, errorMessage = res.error.message)
                    }
                }
            }
        }
    }

    companion object {
        fun factory(repository: CatalogRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CalendarViewModel(repository) as T
                }
            }
    }
}
