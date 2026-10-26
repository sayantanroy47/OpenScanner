// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl.importing

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.importing.ImportOutcome
import app.openscanner.core.domain.importing.ImportProgress
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import app.openscanner.core.domain.importing.PdfImportMode
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Where an import is (M1 1.12-01). */
enum class ImportPhase {
    /** Nothing chosen yet: photographs or files. */
    CHOOSE,

    /** The chosen files are being copied into the app. */
    STAGING,

    /** Queued or running in the background. */
    RUNNING,

    /** Finished; [ImportUiState.outcome] says how it went. */
    DONE,

    /** Nothing could be brought in. */
    FAILED,
}

data class ImportUiState(
    val phase: ImportPhase = ImportPhase.CHOOSE,
    val done: Int = 0,
    val total: Int = 0,
    val outcome: ImportOutcome? = null,
    /** The document pages are being added to, or null when new documents are made. */
    val target: DocumentId? = null,
    /** What a PDF the person chooses becomes (FR-CAP-012). Only the choice screen changes it, before anything is picked. */
    val pdfs: PdfImportMode = PdfImportMode.DEFAULT,
    /** True when copying stopped because the phone is full: the files left out were not unreadable, so they are not named. */
    val phoneFull: Boolean = false,
) {
    /** The one document to open when the import made exactly one; with several, the library is the place to look. */
    val openable: DocumentId? get() = outcome?.documents?.singleOrNull() ?: target.takeIf { outcome != null }
}

sealed interface ImportAction {
    /** Files were chosen, from either picker. */
    data class Picked(val uris: List<Uri>) : ImportAction

    /** The person chose what PDFs become: kept as PDF documents, or made into scans. Ignored once files are picked. */
    data class PdfModeChosen(val mode: PdfImportMode) : ImportAction
}

/**
 * The import screen's state (M1 1.12-01, 1.12-02, 1.12-06).
 *
 * It does three things in order: copies what was chosen into the app (a picker's grant lasts as long as the screen, the work
 * lasts longer), queues the import, and watches it. The watching is of the *work*, not of anything this screen started, so
 * arriving with a work id - the share target begins one and opens this screen on it - is the same as having started it here.
 */
@AssistedInject
class ImportViewModel(
    @Assisted private val target: String?,
    @Assisted private val workId: String?,
    private val stager: ImportStager,
    private val scheduler: ImportScheduler,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ImportViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ImportViewModel =
            create(extras.get(TARGET), extras.get(WORK_ID))

        fun create(@Assisted target: String?, @Assisted workId: String?): ImportViewModel
    }

    companion object {
        val TARGET: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}
        val WORK_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}
    }

    private val mutable = MutableStateFlow(ImportUiState(target = target?.let(::DocumentId)))
    val state: StateFlow<ImportUiState> = mutable.asStateFlow()

    /** The names of the chosen files that could not be copied in, listed with what the import itself failed to bring in. */
    private var skipped: List<String> = emptyList()

    init {
        val running = workId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (running != null) watch(running)
    }

    fun onAction(action: ImportAction) {
        when (action) {
            is ImportAction.PdfModeChosen -> {
                if (mutable.value.phase == ImportPhase.CHOOSE) mutable.update { it.copy(pdfs = action.mode) }
            }
            is ImportAction.Picked -> {
                if (action.uris.isEmpty() || mutable.value.phase != ImportPhase.CHOOSE) return
                mutable.update { it.copy(phase = ImportPhase.STAGING) }
                viewModelScope.launch {
                    val batch = stager.stageAll(action.uris)
                    // The files that could not be copied are named in the outcome, so the person knows which were left out. A full
                    // phone is not an unreadable file: those are not named as unreadable, and the screen says the phone is full.
                    skipped = if (batch.noSpace) emptyList() else batch.unreadable
                    mutable.update { it.copy(phoneFull = batch.noSpace) }
                    val request = ImportRequest(batch.files, mutable.value.target, pdfs = mutable.value.pdfs)
                    val id = if (batch.files.isEmpty()) null else scheduler.enqueue(request)
                    if (id == null) {
                        val names = skipped + batch.files.map { it.displayName }
                        mutable.update {
                            it.copy(phase = ImportPhase.FAILED, outcome = ImportOutcome(emptyList(), pagesImported = 0, failed = names))
                        }
                    } else {
                        watch(id)
                    }
                }
            }
        }
    }

    private fun watch(id: UUID) {
        mutable.update { it.copy(phase = ImportPhase.RUNNING) }
        viewModelScope.launch {
            scheduler.watch(id).collect { progress ->
                mutable.update { current ->
                    when (progress) {
                        ImportProgress.Queued -> current.copy(phase = ImportPhase.RUNNING)

                        is ImportProgress.Running -> current.copy(
                            phase = ImportPhase.RUNNING,
                            done = progress.done,
                            total = progress.total,
                        )

                        is ImportProgress.Finished -> current.copy(
                            phase = if (progress.outcome.isTotalFailure) ImportPhase.FAILED else ImportPhase.DONE,
                            outcome = progress.outcome.copy(failed = skipped + progress.outcome.failed),
                            // A shared import staged its files before this screen opened, so a full phone is learned from the outcome.
                            phoneFull = current.phoneFull || progress.outcome.noSpace,
                        )

                        ImportProgress.Lost -> current.copy(phase = ImportPhase.FAILED)
                    }
                }
            }
        }
    }
}
