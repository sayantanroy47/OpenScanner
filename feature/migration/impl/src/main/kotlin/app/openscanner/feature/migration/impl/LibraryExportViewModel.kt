// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Where a library export is (FR-LIB-019). */
enum class LibraryExportPhase {
    /** No folder chosen yet. */
    CHOOSE,

    /** A folder is chosen: the summary is shown and the person starts the export. */
    SUMMARY,

    /** Queued or running in the background. */
    RUNNING,

    /** Finished; [LibraryExportUiState.outcome] says what was written. */
    DONE,

    /** The export stopped without a result. */
    FAILED,

    /** The person stopped the export; what it had written into the folder was removed (R12b-014). */
    STOPPED,
}

data class LibraryExportUiState(
    val phase: LibraryExportPhase = LibraryExportPhase.CHOOSE,
    val folder: Uri? = null,
    val documents: Int = 0,
    val done: Int = 0,
    val total: Int = 0,
    val outcome: LibraryExportOutcome? = null,
    /** Stop was pressed and the export has not ended yet. */
    val stopping: Boolean = false,
)

sealed interface LibraryExportAction {
    /** A folder was chosen with the system folder picker. */
    data class PickedFolder(val uri: Uri) : LibraryExportAction

    /** Starts the export into the chosen folder. */
    data object Start : LibraryExportAction

    /** Starts again from the choice of folder. */
    data object Reset : LibraryExportAction

    /** Stops the running export; what it wrote into the folder is removed (R12b-014). */
    data object Stop : LibraryExportAction
}

/** The library export screen's state (FR-LIB-019). The export is queued in the background, so it outlives the screen. */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class LibraryExportViewModel(
    private val scheduler: MigrationScheduler,
    private val repository: DocumentRepository,
) : ViewModel() {
    private val mutable = MutableStateFlow(LibraryExportUiState())
    val state: StateFlow<LibraryExportUiState> = mutable.asStateFlow()

    /** The coroutine that follows the copy on the screen. */
    private var following: Job? = null

    init {
        viewModelScope.launchSafely("LibraryExportViewModel.init") {
            val count = repository.observeLive().first().size
            mutable.update { it.copy(documents = count) }
        }
        // A copy still queued or running when the screen opens is shown, not offered again: the screen was left during it.
        viewModelScope.launchSafely("LibraryExportViewModel.init") {
            val current = scheduler.watchExport().first()
            if (current == WorkProgress.Queued || current is WorkProgress.Running) {
                mutable.update { it.copy(phase = LibraryExportPhase.RUNNING) }
                follow()
            }
        }
    }

    fun onAction(action: LibraryExportAction) {
        when (action) {
            is LibraryExportAction.PickedFolder -> {
                if (mutable.value.phase == LibraryExportPhase.CHOOSE) {
                    mutable.update { it.copy(phase = LibraryExportPhase.SUMMARY, folder = action.uri) }
                }
            }

            LibraryExportAction.Start -> {
                start()
            }

            LibraryExportAction.Reset -> {
                following?.cancel()
                mutable.update {
                    it.copy(phase = LibraryExportPhase.CHOOSE, folder = null, outcome = null, done = 0, total = 0, stopping = false)
                }
            }

            LibraryExportAction.Stop -> {
                stop()
            }
        }
    }

    /** Cancels the export's work. The watch then reports it as cancelled, which the screen shows as stopped. */
    private fun stop() {
        if (mutable.value.phase != LibraryExportPhase.RUNNING || mutable.value.stopping) return
        mutable.update { it.copy(stopping = true) }
        scheduler.cancelExport()
    }

    private fun start() {
        val folder = mutable.value.folder ?: return
        if (mutable.value.phase != LibraryExportPhase.SUMMARY) return
        mutable.update { it.copy(phase = LibraryExportPhase.RUNNING) }
        scheduler.startExport(folder)
        follow()
    }

    /** Follows the export's unique work until the screen leaves or the copy ends; a second follow replaces the first. */
    private fun follow() {
        following?.cancel()
        following = viewModelScope.launchSafely("LibraryExportViewModel.follow") {
            scheduler.watchExport().collect { progress ->
                if (progress != null) mutable.update { current -> current.withExport(progress) }
            }
        }
    }

    private fun LibraryExportUiState.withExport(progress: WorkProgress<LibraryExportOutcome>): LibraryExportUiState =
        when (progress) {
            WorkProgress.Queued -> copy(phase = LibraryExportPhase.RUNNING)

            is WorkProgress.Running -> copy(phase = LibraryExportPhase.RUNNING, done = progress.done, total = progress.total)

            is WorkProgress.Finished -> copy(phase = LibraryExportPhase.DONE, outcome = progress.outcome, stopping = false)

            WorkProgress.Failed -> copy(phase = LibraryExportPhase.FAILED, stopping = false)

            WorkProgress.Cancelled -> copy(phase = LibraryExportPhase.STOPPED, stopping = false)

            // An export never stops for a reason it resumes from; if it reports one, it is a failure on the screen.
            is WorkProgress.Stopped -> copy(phase = LibraryExportPhase.FAILED)
        }
}
