package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.flags.Flags
import app.openscanner.core.flags.FlagStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The library's state (ARD §6: UDF per screen).
 *
 * It exposes one immutable [StateFlow] and takes actions; it never does long work itself. Phase 2
 * fills [documents] from the repository; today the screen only needs the flag-driven sample card,
 * which keeps the whole path (flag store → ViewModel → UI) exercised and testable.
 */
data class LibraryUiState(
    val loading: Boolean = true,
    val sampleCardVisible: Boolean = false,
) {
    val isEmpty: Boolean get() = !loading && !sampleCardVisible
}

@Inject
@ContributesIntoSet(AppScope::class)
@ViewModelKey(LibraryViewModel::class)
class LibraryViewModel(
    private val flagStore: FlagStore,
) : ViewModel() {

    val state: StateFlow<LibraryUiState> = flagStore
        .observe(Flags.SAMPLE.key)
        .map { sample -> LibraryUiState(loading = false, sampleCardVisible = sample) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LibraryUiState(),
        )
}
