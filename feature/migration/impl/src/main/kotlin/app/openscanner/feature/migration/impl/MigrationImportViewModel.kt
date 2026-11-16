// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.UUID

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

    /**
     * The import stopped on something the person can fix: folder access or free storage. [MigrationImportUiState.stop] says which,
     * and Resume continues from the last batch saved (A11b-023).
     */
    STOPPED,
}

data class MigrationImportUiState(
    val phase: MigrationPhase = MigrationPhase.CHOOSE,
    val job: ScanJob? = null,
    val problem: ScanProblem? = null,
    val keepInNewFolder: Boolean = true,
    val done: Int = 0,
    val total: Int = 0,
    val outcome: MigrationOutcome? = null,
    /** Why the import stopped, in [MigrationPhase.STOPPED]. */
    val stop: MigrationStoppedException.Reason? = null,
    /** The import that stopped, so Resume and Discard act on it. */
    val stopJobId: String? = null,
    /** Stop was pressed; the import ends at its next batch (A11a-011). */
    val stopping: Boolean = false,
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

    /**
     * Puts back the files an earlier import already brought in, so they are imported again: for documents deleted since, or a
     * library restored from an older backup (R12b-013).
     */
    data object IncludeImported : MigrationImportAction

    /** Starts again from the choice of source. */
    data object Reset : MigrationImportAction

    /** Continues an import that stopped, from the last batch it saved. */
    data object Resume : MigrationImportAction

    /** Removes an import that stopped: its copies and its record. The documents it made stay in the library. */
    data object Discard : MigrationImportAction

    /** Stops the running import at its next batch. Its copies and record are kept, so Resume can continue it (A11a-011). */
    data object Stop : MigrationImportAction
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
        viewModelScope.launchSafely("MigrationImportViewModel.init") { scanner.sweepAbandoned() }
        // An import this process started is still running, or has just finished: the screen shows where it is, rather than
        // the choice of source that would let the same files be imported twice.
        val started = scheduler.lastImport()
        if (started != null) {
            mutable.update { it.copy(phase = MigrationPhase.RUNNING) }
            watch(started)
        } else {
            // An import that stopped (folder access, free storage) before this process started is offered for Resume, not
            // forgotten with its copies on the phone (A11b-023).
            viewModelScope.launchSafely("MigrationImportViewModel.init") {
                val stopped = withContext(dispatchers.io) { scheduler.stoppedImport() } ?: return@launchSafely
                mutable.update { current ->
                    if (current.phase == MigrationPhase.CHOOSE) {
                        current.copy(phase = MigrationPhase.STOPPED, stop = stopped.reason, stopJobId = stopped.jobId)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun onAction(action: MigrationImportAction) {
        when (action) {
            is MigrationImportAction.PickedFolder -> {
                scan { scanner.scanTree(action.uri) }
            }

            is MigrationImportAction.PickedZip -> {
                scan { scanner.scanZip(action.uri) }
            }

            is MigrationImportAction.KeepInNewFolder -> {
                mutable.update { it.copy(keepInNewFolder = action.keep) }
            }

            MigrationImportAction.Start -> {
                start()
            }

            MigrationImportAction.IncludeImported -> {
                mutable.update { current ->
                    val job = current.job
                    if (current.phase == MigrationPhase.SUMMARY && job != null) current.copy(job = job.includingImported()) else current
                }
            }

            MigrationImportAction.Reset -> {
                watching?.cancel()
                scheduler.forgetImport()
                mutable.update { MigrationImportUiState() }
            }

            MigrationImportAction.Resume -> {
                resume()
            }

            MigrationImportAction.Discard -> {
                discard()
            }

            MigrationImportAction.Stop -> {
                stop()
            }
        }
    }

    /**
     * Asks the running import to stop. It ends at the next batch, which the watch reports as a stop, so the card then offers Resume and
     * Discard. The copies and record stay (A11a-011).
     */
    private fun stop() {
        if (mutable.value.phase != MigrationPhase.RUNNING || mutable.value.stopping) return
        mutable.update { it.copy(stopping = true) }
        viewModelScope.launchSafely("MigrationImportViewModel.stop") {
            withContext(dispatchers.io) { scheduler.requestStopOfLastImport() }
        }
    }

    /** Queues the stopped import again. Its manifest says where it got to, so nothing is imported twice. */
    private fun resume() {
        val jobId = mutable.value.stopJobId ?: return
        if (mutable.value.phase != MigrationPhase.STOPPED) return
        mutable.update { it.copy(phase = MigrationPhase.RUNNING, stop = null) }
        viewModelScope.launchSafely("MigrationImportViewModel.resume") {
            val id = try {
                withContext(dispatchers.io) { scheduler.resumeImport(jobId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w("Migration", "import could not be resumed: ${failure::class.simpleName}")
                mutable.update { it.copy(phase = MigrationPhase.FAILED, problem = null) }
                return@launchSafely
            }
            watch(id)
        }
    }

    /** Removes the stopped import's copies and record, in the background, and starts again from the choice of source. */
    private fun discard() {
        val jobId = mutable.value.stopJobId ?: return
        watching?.cancel()
        scheduler.forgetImport()
        scheduler.discardImport(jobId)
        mutable.update { MigrationImportUiState() }
    }

    private fun scan(look: suspend () -> ScanResult) {
        if (mutable.value.phase != MigrationPhase.CHOOSE) return
        mutable.update { it.copy(phase = MigrationPhase.SCANNING) }
        viewModelScope.launchSafely("MigrationImportViewModel.scan") {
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
        // Every file was imported before: there is nothing to start until the person puts them back.
        if (job.plan.items.isEmpty()) return
        val keep = mutable.value.keepInNewFolder
        mutable.update { it.copy(phase = MigrationPhase.RUNNING) }
        viewModelScope.launchSafely("MigrationImportViewModel.start") {
            // A manifest that cannot be written (a full phone, a lost file) is a failure the screen shows. Left uncaught it would end
            // the app, and the screen would stay on "In progress" with nothing running.
            val id = try {
                withContext(dispatchers.io) { scheduler.startImport(job, keep) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w("Migration", "import could not be queued: ${failure::class.simpleName}")
                mutable.update { it.copy(phase = MigrationPhase.FAILED, problem = null) }
                return@launchSafely
            }
            watch(id)
        }
    }

    private fun watch(id: UUID) {
        watching?.cancel()
        watching = viewModelScope.launchSafely("MigrationImportViewModel.watch") {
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

            // An import is stopped through its stop request, not by cancelling its work; a cancelled one ended without a result.
            WorkProgress.Failed, WorkProgress.Cancelled -> copy(phase = MigrationPhase.FAILED)

            is WorkProgress.Stopped -> copy(
                phase = MigrationPhase.STOPPED,
                stop = progress.reason,
                stopJobId = progress.jobId,
                stopping = false,
            )
        }
}
