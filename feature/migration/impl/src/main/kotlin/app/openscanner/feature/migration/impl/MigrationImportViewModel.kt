// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a migration import is (FR-LIB-018). */
enum class MigrationPhase {
    /** Nothing chosen yet: a folder or a ZIP. */
    CHOOSE,

    /** The folder or ZIP is being looked through. */
    SCANNING,

    /** Looked through: the summary is shown and the person says where it goes. */
    SUMMARY,

    /** Queued or running in the background. */
    RUNNING,

    /** Finished; [MigrationImportUiState.outcome] says what was made. */
    DONE,

    /** The source could not be scanned; [MigrationImportUiState.problem] says why. */
    FAILED,
}

data class MigrationImportUiState(
    val phase: MigrationPhase = MigrationPhase.CHOOSE,
    val job: ScanJob? = null,
    val problem: ScanProblem? = null,
    val keepInNewFolder: Boolean = true,
    val done: Int = 0,
    val total: Int = 0,
    val outcome: MigrationOutcome? = null,
)

sealed interface MigrationImportAction {
    /** A folder was chosen with the system folder picker. */
    data class PickedFolder(val uri: Uri) : MigrationImportAction

    /** A ZIP was chosen with the system file picker. */
    data class PickedZip(val uri: Uri) : MigrationImportAction

    /** Whether the documents go into a new "<App> import" folder, or to the top level. */
    data class KeepInNewFolder(val keep: Boolean) : MigrationImportAction

    /** Starts the import the summary describes. */
    data object Start : MigrationImportAction

    /** Starts again from the choice of source. */
    data object Reset : MigrationImportAction
}

/**
 * The migration import screen's state (FR-LIB-018): choose a source, look through it, say where it goes, then watch the import.
 *
 * The scan and the import both run off the main thread. The import is the background work the scheduler queues, so leaving the
 * screen does not stop it, and watching it again later shows where it is.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class MigrationImportViewModel(
    private val scanner: MigrationScanner,
    private val scheduler: MigrationScheduler,
    private val dispatchers: AppDispatchers,
) : ViewModel() {
    private val mutable = MutableStateFlow(MigrationImportUiState())
    val state: StateFlow<MigrationImportUiState> = mutable.asStateFlow()

    /** The coroutine that follows the import on the screen, so starting again stops following the old one. */
    private var watching: Job? = null

    init {
        // A source that was looked through and left is removed when the screen opens, not only at the next look.
        viewModelScope.launch { scanner.sweepAbandoned() }
        // An import this process started is still running, or has just finished: the screen shows where it is, rather than
        // the choice of source that would let the same files be imported twice.
        scheduler.lastImport()?.let { id ->
            mutable.update { it.copy(phase = MigrationPhase.RUNNING) }
            watch(id)
        }
    }

    fun onAction(action: MigrationImportAction) {
        when (action) {
            is MigrationImportAction.PickedFolder -> scan { scanner.scanTree(action.uri) }
            is MigrationImportAction.PickedZip -> scan { scanner.scanZip(action.uri) }
            is MigrationImportAction.KeepInNewFolder -> mutable.update { it.copy(keepInNewFolder = action.keep) }
            MigrationImportAction.Start -> start()
            MigrationImportAction.Reset -> {
                watching?.cancel()
                scheduler.forgetImport()
                mutable.update { MigrationImportUiState() }
            }
        }
    }

    private fun scan(look: suspend () -> ScanResult) {
        if (mutable.value.phase != MigrationPhase.CHOOSE) return
        mutable.update { it.copy(phase = MigrationPhase.SCANNING) }
        viewModelScope.launch {
            // A source that cannot be read (a damaged ZIP, a full disk, a lost grant) is reported, not left on "Looking
            // through" for
            // the process to die on. Cancellation is still passed on.
            val result = try {
                look()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ScanResult.Refused(ScanProblem.UNREADABLE)
            }
            when (result) {
                is ScanResult.Found -> mutable.update {
                    it.copy(phase = MigrationPhase.SUMMARY, job = result.job, problem = null)
                }

                is ScanResult.Refused -> mutable.update {
                    it.copy(phase = MigrationPhase.FAILED, problem = result.problem)
                }
            }
        }
    }

    private fun start() {
        val job = mutable.value.job ?: return
        if (mutable.value.phase != MigrationPhase.SUMMARY) return
        val keep = mutable.value.keepInNewFolder
        mutable.update { it.copy(phase = MigrationPhase.RUNNING) }
        viewModelScope.launch {
            val id = withContext(dispatchers.io) { scheduler.startImport(job, keep) }
            watch(id)
        }
    }

    private fun watch(id: UUID) {
        watching?.cancel()
        watching = viewModelScope.launch {
            scheduler.watchImport(id).collect { progress ->
                mutable.update { current -> current.withProgress(progress) }
            }
        }
    }

    private fun MigrationImportUiState.withProgress(progress: WorkProgress<MigrationOutcome>): MigrationImportUiState =
        when (progress) {
            WorkProgress.Queued -> copy(phase = MigrationPhase.RUNNING)
            is WorkProgress.Running -> copy(phase = MigrationPhase.RUNNING, done = progress.done, total = progress.total)
            is WorkProgress.Finished -> copy(phase = MigrationPhase.DONE, outcome = progress.outcome)
            WorkProgress.Failed -> copy(phase = MigrationPhase.FAILED)
        }
}
