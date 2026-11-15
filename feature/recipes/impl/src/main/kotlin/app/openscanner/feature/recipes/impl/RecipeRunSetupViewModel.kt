// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeRunHost
import app.openscanner.core.domain.rules.AutomationRunIds
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationStepTypes
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A recent document the run can be chosen for, when "Run on…" was opened with none chosen. */
/** A document the setup screen offers: [copyable] when a copy run can take it, a PDF with its file or a scan that the run exports (A14-008). */
data class PickableDocument(val id: String, val title: String, val copyable: Boolean)

/** What the run setup shows: the automation, the documents it will take, and the password a Protect step needs. */
data class RecipeRunSetupUiState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val recipeName: String = "",
    val stepCount: Int = 0,
    /** True when the automation makes copies (a file step): it then runs on PDFs only and leaves the originals as they are. */
    val makesCopies: Boolean = true,
    val needsPassword: Boolean = false,
    val password: String = "",
    val chosen: Int = 0,
    val runnable: Int = 0,
    val skipped: Int = 0,
    val passwordMissing: Boolean = false,
    val noDocuments: Boolean = false,
    /** True when the run was opened with no documents: the recent ones are listed to choose from. */
    val choosing: Boolean = false,
    val recent: List<PickableDocument> = emptyList(),
    val picked: Set<String> = emptySet(),
    val startedRunId: String? = null,
    /** Set once an in-place run has acted: how many documents it changed. The screen then opens the log. */
    val ranInPlace: Int? = null,
    /** True while a start is being made, so a second tap on Start does not start the run again. */
    val starting: Boolean = false,
    /** True when a start failed on a database or engine error; the run was not started and the person can try again. */
    val startFailed: Boolean = false,
)

/** What the person can do on the run setup. */
sealed interface RecipeRunSetupAction {
    data class SetPassword(val password: String) : RecipeRunSetupAction

    /** Chooses or unchooses a recent document. */
    data class Toggle(val documentId: String) : RecipeRunSetupAction

    data object Start : RecipeRunSetupAction

    /** The screen has opened the run that was started, so the start is not repeated when the screen comes back. */
    data object StartConsumed : RecipeRunSetupAction
}

/**
 * "I tap Run" (Milestone R, R.7; FR-WFL-003): an automation and the chosen documents, and the password when a step needs one.
 *
 * An automation that makes copies is recorded as a run before it starts: with no password it is queued to the background worker and
 * runs unattended; with one it runs in the app's own scope, because the password is never stored. An automation that changes
 * documents in place runs at once through the automation engine, on any document, and every change it makes is in the log with
 * Undo. With no documents chosen, the recent ones are offered.
 */
@AssistedInject
class RecipeRunSetupViewModel(
    @Assisted private val recipeId: String,
    @Assisted private val documentIds: List<String>,
    private val library: RecipeLibrary,
    private val documents: RecipeDocuments,
    private val host: RecipeRunHost,
    private val inPlace: InPlaceRuns,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(RecipeRunSetupViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): RecipeRunSetupViewModel = create(
            extras.get(RECIPE_ID) ?: error("RecipeRunSetupViewModel needs $RECIPE_ID"),
            extras.get(DOCUMENT_IDS) ?: error("RecipeRunSetupViewModel needs $DOCUMENT_IDS"),
        )

        fun create(@Assisted recipeId: String, @Assisted documentIds: List<String>): RecipeRunSetupViewModel
    }

    companion object {
        val RECIPE_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}
        val DOCUMENT_IDS: CreationExtras.Key<List<String>> = object : CreationExtras.Key<List<String>> {}

        /** How many recent documents "Run on…" offers when none were chosen. */
        const val RECENT_LIMIT: Int = 40
    }

    private val _state = MutableStateFlow(RecipeRunSetupUiState(chosen = documentIds.distinct().size))
    val state: StateFlow<RecipeRunSetupUiState> = _state.asStateFlow()

    private var automation: Automation? = null

    /** The count in flight, if any; see [recount]. */
    private var counting: Job? = null

    init {
        viewModelScope.launchSafely("RecipeRunSetupViewModel.init") {
            val found = library.automation(recipeId)
            if (found == null) {
                _state.update { it.copy(loading = false, missing = true) }
                return@launchSafely
            }
            automation = found
            val recent = if (documentIds.isEmpty()) {
                documents.recent(RECENT_LIMIT).filterNot { it.isTrashed }.map { document ->
                    PickableDocument(
                        document.id.value,
                        document.title,
                        copyable = document.kind != DocumentKind.PDF || documents.pdfFile(document.id) != null,
                    )
                }
            } else {
                emptyList()
            }
            _state.update {
                it.copy(
                    loading = false,
                    recipeName = found.name,
                    stepCount = found.steps.size,
                    makesCopies = found.makesCopies,
                    needsPassword = found.steps.any { step ->
                        step is AutomationStep.FileStep && step.type == AutomationStepTypes.PROTECT
                    },
                    choosing = documentIds.isEmpty(),
                    recent = recent,
                )
            }
            recount(chosenIds())
        }
    }

    fun onAction(action: RecipeRunSetupAction) {
        when (action) {
            is RecipeRunSetupAction.SetPassword -> _state.update { it.copy(password = action.password, passwordMissing = false) }
            is RecipeRunSetupAction.Toggle -> toggle(action.documentId)
            RecipeRunSetupAction.Start -> start()
            RecipeRunSetupAction.StartConsumed -> _state.update { it.copy(startedRunId = null, ranInPlace = null) }
        }
    }

    private fun toggle(documentId: String) {
        val picked = _state.value.picked.let { if (documentId in it) it - documentId else it + documentId }
        _state.update { it.copy(picked = picked, chosen = picked.size, noDocuments = false) }
        recount(picked.toList())
    }

    /** Counts [ids] in place of any count still running: a newer selection cancels an older count, so a staler result never lands last. */
    private fun recount(ids: List<String>) {
        counting?.cancel()
        counting = viewModelScope.launchSafely("RecipeRunSetupViewModel.recount") { count(ids) }
    }

    /** The documents the run would take: those it was opened with, or those picked from the recent ones. */
    private fun chosenIds(): List<String> =
        if (_state.value.choosing) _state.value.recent.map { it.id }.filter { it in _state.value.picked } else documentIds.distinct()

    /** Counts what the run would take: PDFs only for a copy, any document in place. */
    private suspend fun count(ids: List<String>) {
        val makesCopies = automation?.makesCopies ?: return
        if (makesCopies) {
            // Counted without exporting: choosing a scan must not make its PDF (A14-008). The start makes them.
            val count = documents.countCopyable(ids)
            _state.update { it.copy(runnable = count.runnable, skipped = count.skipped) }
        } else {
            val present = ids.count { documents.document(DocumentId(it)) != null }
            _state.update { it.copy(runnable = present, skipped = ids.size - present) }
        }
    }

    private fun start() {
        val chosenAutomation = automation ?: return
        val current = _state.value
        val ids = chosenIds()
        if (current.needsPassword && current.password.isBlank()) {
            _state.update { it.copy(passwordMissing = true) }
            return
        }
        // A start already in flight owns the run: a second one would copy every chosen PDF again under a new run id.
        if (current.starting) return
        _state.update { it.copy(starting = true, startFailed = false) }
        viewModelScope.launchSafely("RecipeRunSetupViewModel.start") {
            // The run's id once it is allocated, and whether the run was handed to the host: copies made for a run that never reached the
            // host are given back here, while a run the host holds keeps them until it ends.
            var copiesRunId: String? = null
            var handedToHost = false
            try {
                if (!chosenAutomation.makesCopies) {
                    val present = ids.filter { documents.document(DocumentId(it)) != null }
                    if (present.isEmpty()) {
                        _state.update { it.copy(noDocuments = true) }
                        return@launchSafely
                    }
                    val acted = inPlace.run(chosenAutomation, present.map(::DocumentId))
                    _state.update { it.copy(noDocuments = false, ranInPlace = acted) }
                    return@launchSafely
                }
                // The run's id comes first: each scan's copy is made for this run, and given back when the run ends (X7-011).
                val runId = AutomationRunIds.next(chosenAutomation.id)
                copiesRunId = runId
                val batch = documents.batchOf(ids, runId)
                if (batch.documents.isEmpty()) {
                    documents.release(runId)
                    _state.update { it.copy(noDocuments = true) }
                    return@launchSafely
                }
                val password = current.password
                handedToHost = true
                host.create(runId, RecipeLibrary.recipeOf(chosenAutomation), batch.documents)
                if (current.needsPassword) host.runWithSecret(runId, password) else host.queue(runId)
                _state.update { it.copy(password = "", noDocuments = false, passwordMissing = false, startedRunId = runId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // An error from the database or the engine must not end the app: the run is not started, and the screen says so.
                OsLog.e("Recipes", "run could not be started", failure)
                if (!handedToHost) copiesRunId?.let { runCatching { documents.release(it) } }
                _state.update { it.copy(startFailed = true) }
            } finally {
                _state.update { it.copy(starting = false) }
            }
        }
    }
}
