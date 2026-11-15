// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.domain.search.Timeline
import app.openscanner.core.domain.search.TimelineMonth
import app.openscanner.core.model.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext

/**
 * What the timeline shows: the months with documents, newest first. [loaded] is false until the library has been read once,
 * so an empty list is not shown as "nothing scanned" while the first read is still on its way.
 */
data class TimelineUiState(
    val months: List<TimelineMonth> = emptyList(),
    val loaded: Boolean = false,
    /**
     * True when the library could not be read. The screen offers Try again ([TimelineViewModel.retry]) when there is no list to keep
     * showing; a list read before the failure stays on screen (R09c-011).
     */
    val failed: Boolean = false,
)

/**
 * The timeline (FR-LIB-011): the library placed by month of scan.
 *
 * It follows the library as it changes, so a document scanned while the screen is open appears under its month at once.
 */
class TimelineViewModel(
    private val documents: Flow<List<Document>>,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Where the grouping runs; a test runs it inline, so the state it reads is already grouped. */
    private val work: CoroutineContext = Dispatchers.Default,
) : ViewModel() {
    private val state = MutableStateFlow(TimelineUiState())
    val uiState: StateFlow<TimelineUiState> = state.asStateFlow()

    private var loadJob: Job? = null

    init {
        load()
    }

    /** Reads the library again, after a read that failed: the Try again button (R09c-011). */
    fun retry() {
        state.value = state.value.copy(failed = false)
        load()
    }

    private fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            // Grouping every document by month is CPU work over the whole library, so it runs on the default dispatcher, not on Main
            // (library-organise #16).
            documents
                // A failed read of the library must not end the app from viewModelScope: the list already on screen stays, and the screen
                // says the read failed with a way to try again (R09c-011). The catch sits before flowOn: a failure that passes through
                // flowOn cancels the collector, and a document read just before it would never reach the screen.
                .catch { state.value = state.value.copy(failed = true) }
                .map { live -> Timeline.byMonth(live, zone) }
                .flowOn(work)
                .collect { months -> state.value = TimelineUiState(months = months, loaded = true, failed = false) }
        }
    }
}
