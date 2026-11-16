// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl.importing

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.ImportedFile
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.domain.importing.ImportOutcome
import app.openscanner.core.domain.importing.ImportProgress
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import app.openscanner.core.domain.importing.PdfImportMode
import app.openscanner.core.domain.importing.StagedBatch
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.Quad
import app.openscanner.core.model.RotationSource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Where an import is (M1 1.12-01). */
enum class ImportPhase {
    /** Nothing chosen yet: photographs or files. */
    CHOOSE,

    /** The chosen files are being copied into the app. */
    STAGING,

    /**
     * Some of the chosen files are already in the library (A9-D01): [ImportUiState.duplicates] names them, and the person chooses to
     * import them anyway or to skip them. Nothing is queued until they choose.
     */
    DUPLICATES,

    /** Queued or running in the background. */
    RUNNING,

    /** Finished; [ImportUiState.outcome] says how it went. */
    DONE,

    /** Nothing could be brought in. */
    FAILED,

    /** Every chosen file was already in the library and the person skipped them: nothing new was imported. */
    ALREADY_THERE,

    /**
     * The import has finished and the person checks the crop of each picture, one at a time ([ImportUiState.check]), as the
     * camera asks after each shot: the same setting ("Check the crop") turns it on, and an outline the detector doubted is
     * always shown. Then [DONE].
     */
    CHECK,
}

/**
 * The pictures the crop check shows after an import: every one when "Check the crop" is on ([asked]), otherwise only those whose
 * outline the import doubted. A picture taken with confidence, or a scan kept whole, is not asked about on its own account.
 */
internal fun pagesToCheck(pages: List<Page>, asked: Boolean): List<Page> = if (asked) pages else pages.filter { it.cropDoubtful }

/**
 * One step of the crop check after an import: the picture [page] (its original, with [quad] over it), which of [count] it is,
 * and the outline the detector found ([found], the snap target and what "Found page" puts back; null when none was found).
 */
data class ImportCheck(
    val page: Page,
    val position: Int,
    val count: Int,
    val quad: Quad,
    val found: Quad?,
    /** True when the outline check doubted the outline, so the screen says why it is asking. */
    val doubtful: Boolean,
    /** True when the last crop could not be written; the page stays on screen. */
    val failed: Boolean = false,
) {
    val isLast: Boolean get() = position == count - 1
}

/** A chosen file that is already in the library (A9-D01): its name, and the document it was imported as before. */
data class ImportDuplicate(val fileName: String, val existing: DocumentId, val existingTitle: String)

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
    /** The chosen files that are already in the library, while the person decides ([ImportPhase.DUPLICATES]) and after a skip. */
    val duplicates: List<ImportDuplicate> = emptyList(),
    /** The crop check's current picture while [phase] is [ImportPhase.CHECK]; null otherwise. */
    val check: ImportCheck? = null,
) {
    /**
     * The one document to open when the import made exactly one; with several, the library is the place to look. When every file
     * was already there and skipped, the one document they already are.
     */
    val openable: DocumentId?
        get() = if (phase == ImportPhase.ALREADY_THERE) {
            duplicates.map { it.existing }.distinct().singleOrNull()
        } else {
            outcome?.documents?.singleOrNull() ?: target.takeIf { outcome != null }
        }
}

sealed interface ImportAction {
    /** Files were chosen, from either picker. */
    data class Picked(val uris: List<Uri>) : ImportAction

    /**
     * The share target's kept batch [id] (X7-012): staged already, and some of it in the library. Taken as if those files had just
     * been picked here, so the screen asks about the repeats; a batch that is gone leaves the screen choosing.
     */
    data class Held(val id: String) : ImportAction

    /** The person chose what PDFs become: kept as PDF documents, or made into scans. Ignored once files are picked. */
    data class PdfModeChosen(val mode: PdfImportMode) : ImportAction

    /** Import the files that are already in the library as well (A9-D01). */
    data object ImportAnyway : ImportAction

    /** Leave out the files that are already in the library and import the rest (A9-D01). */
    data object SkipDuplicates : ImportAction

    /** The crop check's corners moved. */
    data class CheckQuad(val quad: Quad) : ImportAction

    /** Switches the crop check between the whole picture and the outline that was found. */
    data object CheckToggleWhole : ImportAction

    /** Keeps the crop on screen and shows the next picture, or finishes the check after the last one. */
    data object CheckKeep : ImportAction

    /** Keeps the crop on screen and the found crops of every picture after it, and finishes the check. */
    data object CheckKeepRest : ImportAction

    /** Back in the crop check: the picture before, or, on the first, the crop is kept and the check ends (nothing is lost). */
    data object CheckBack : ImportAction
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
    /** The library, asked whether a chosen file is already in it (A9-D01), and where the imported pages are read for the crop check. */
    private val documents: DocumentRepository,
    /** Writes a crop the person changed in the crop check, under the shared recipe lock, and asks for the page to be drawn again. */
    private val pageOperations: PageOperations,
    /** Where the "Check the crop" setting lives; the camera's own setting, so one switch governs both. */
    private val settings: SettingsStoreFactory,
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

        /** The camera's scanning settings store, which holds "Check the crop" ([ScanningSettings.checkCropAfterShot]). */
        private const val SCANNING_STORE = "scanning"
    }

    private val mutable = MutableStateFlow(ImportUiState(target = target?.let(::DocumentId)))
    val state: StateFlow<ImportUiState> = mutable.asStateFlow()

    /** The names of the chosen files that could not be copied in, listed with what the import itself failed to bring in. */
    private var skipped: List<String> = emptyList()

    /** The staged files waiting for the person's answer about duplicates; null when nothing is waiting. */
    private var pending: List<StagedFile>? = null

    /** The hashes of the pending files that are already in the library: what Skip leaves out. */
    private var repeatedHashes: Set<String> = emptySet()

    /** The share target's kept batch this screen took (X7-012), released once the person answers; null for files chosen here. */
    private var heldId: String? = null

    /** The app that shared the files in, for a kept batch (Milestone R, R.5); null for files chosen here. */
    private var sourceApp: String? = null

    /** The pictures the crop check steps through, in import order; empty when there is no check. */
    private var checkPages: List<Page> = emptyList()

    /** True once the finished import has been looked at for a crop check, so a repeated "finished" does not open it again. */
    private var checkDecided = false

    private val scanning by lazy {
        settings.create(SCANNING_STORE, ScanningSettings.serializer(), ScanningSettings.Default)
    }

    init {
        val running = workId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (running != null) watch(running)
    }

    fun onAction(action: ImportAction) {
        when (action) {
            is ImportAction.PdfModeChosen -> {
                if (mutable.value.phase == ImportPhase.CHOOSE) mutable.update { it.copy(pdfs = action.mode) }
            }

            is ImportAction.Held -> {
                if (mutable.value.phase != ImportPhase.CHOOSE || heldId != null) return
                mutable.update { it.copy(phase = ImportPhase.STAGING) }
                viewModelScope.launchSafely("ImportViewModel.onAction") {
                    val held = stager.held(action.id)
                    if (held == null) {
                        mutable.update { it.copy(phase = ImportPhase.CHOOSE) }
                        return@launchSafely
                    }
                    heldId = action.id
                    sourceApp = held.sourceApp
                    decide(held.batch)
                }
            }

            is ImportAction.Picked -> {
                if (action.uris.isEmpty() || mutable.value.phase != ImportPhase.CHOOSE) return
                mutable.update { it.copy(phase = ImportPhase.STAGING) }
                viewModelScope.launchSafely("ImportViewModel.onAction") {
                    decide(stager.stageAll(action.uris))
                }
            }

            ImportAction.ImportAnyway -> {
                val files = pending ?: return
                if (mutable.value.phase != ImportPhase.DUPLICATES) return
                pending = null
                mutable.update { it.copy(duplicates = emptyList()) }
                start(files)
            }

            ImportAction.SkipDuplicates -> {
                val files = pending ?: return
                if (mutable.value.phase != ImportPhase.DUPLICATES) return
                pending = null
                val (repeated, fresh) = files.partition { it.sha256 != null && it.sha256 in repeatedHashes }
                // The copies of the skipped files are not imported, so nothing else would delete them.
                releaseHeld()
                ImportStager.discard(repeated)
                if (fresh.isEmpty()) {
                    mutable.update { it.copy(phase = ImportPhase.ALREADY_THERE) }
                } else {
                    mutable.update { it.copy(duplicates = emptyList()) }
                    start(fresh)
                }
            }

            is ImportAction.CheckQuad -> {
                mutable.update { state -> state.copy(check = state.check?.copy(quad = action.quad, failed = false)) }
            }

            ImportAction.CheckToggleWhole -> {
                mutable.update { state ->
                    val check = state.check ?: return@update state
                    val whole = check.quad == Quad.FULL
                    val next = if (whole) check.found ?: Quad.FULL else Quad.FULL
                    state.copy(check = check.copy(quad = next, failed = false))
                }
            }

            ImportAction.CheckKeep -> {
                val check = mutable.value.check ?: return
                viewModelScope.launchSafely("ImportViewModel.onAction") {
                    if (keep(check)) showCheck(check.position + 1)
                }
            }

            ImportAction.CheckKeepRest -> {
                val check = mutable.value.check ?: return
                viewModelScope.launchSafely("ImportViewModel.onAction") {
                    // The pictures after this one keep the crops the import found; this one keeps what is on screen.
                    if (keep(check)) finishCheck()
                }
            }

            ImportAction.CheckBack -> {
                val check = mutable.value.check ?: return
                viewModelScope.launchSafely("ImportViewModel.onAction") {
                    // A back gesture never throws a crop away (as in the camera's check): what is on screen is kept first.
                    if (!keep(check)) return@launchSafely
                    if (check.position == 0) finishCheck() else showCheck(check.position - 1)
                }
            }
        }
    }

    /**
     * Opens the crop check on the pictures of a finished import when the person asked for it (the "Check the crop" setting, on by
     * default) or when the detector doubted an outline, which is always shown, as in the camera. Returns true when it opened.
     */
    private suspend fun openCheck(outcome: ImportOutcome): Boolean {
        if (checkDecided) return false
        checkDecided = true
        if (outcome.checkPages.isEmpty()) return false
        val pages = try {
            outcome.checkPages.mapNotNull { documents.page(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The pages cannot be read: the import still finished, and the Review's "Check the edges" notice remains.
            emptyList()
        }
        if (pages.isEmpty()) return false
        val asked = try {
            scanning.get().checkCropAfterShot
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScanningSettings.Default.checkCropAfterShot
        }
        // With "Check the crop" off only the outlines the import doubted are shown: a picture taken with confidence is not asked
        // about, and a scan kept whole must not be shown under "No page edge was found" (DT5-A1-02).
        val shown = pagesToCheck(pages, asked)
        if (shown.isEmpty()) return false
        checkPages = shown
        showCheck(0)
        return true
    }

    /** Shows the picture at [position] of the check, read again so a crop kept a moment ago is the one drawn; past the last, ends it. */
    private suspend fun showCheck(position: Int) {
        val listed = checkPages.getOrNull(position) ?: return finishCheck()
        val page = documents.page(listed.id) ?: listed
        val found = page.recipe.capturedQuad?.takeUnless { it == Quad.FULL }
        mutable.update {
            it.copy(
                phase = ImportPhase.CHECK,
                check = ImportCheck(
                    page = page,
                    position = position,
                    count = checkPages.size,
                    quad = page.recipe.quad ?: Quad.FULL,
                    found = found,
                    doubtful = page.cropDoubtful,
                ),
            )
        }
    }

    private fun finishCheck() {
        checkPages = emptyList()
        mutable.update { it.copy(phase = ImportPhase.DONE, check = null) }
    }

    /**
     * Writes [check]'s crop when it differs from the page's, and marks a doubted outline as looked at either way. A crop that moved
     * also lets the orientation be judged again on the new crop, unless the person turned the page themselves: the model's verdict
     * was made on the outline the import found, which may have been the wrong object. Returns false when the write failed; the
     * picture then stays on screen with a message.
     */
    private suspend fun keep(check: ImportCheck): Boolean {
        val page = check.page
        val stored = page.recipe.quad ?: Quad.FULL
        if (check.quad != stored) {
            val written = pageOperations.updateRecipe(page.id, UndoToken.Operation.CROP) { recipe ->
                if (recipe.rotationSource == RotationSource.AUTO) {
                    recipe.copy(quad = check.quad, rotation = 0, orientationChecked = false)
                } else {
                    recipe.copy(quad = check.quad)
                }
            }
            if (!written.isSuccess) {
                mutable.update { state -> state.copy(check = state.check?.copy(failed = true)) }
                return false
            }
        }
        if (page.cropDoubtful) {
            try {
                documents.dismissQuality(page.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The notice stays on the page in the Review; the crop itself was kept.
            }
        }
        return true
    }

    /** Imports a staged [batch] at once, or asks first when some of it is already in the library (A9-D01). */
    private suspend fun decide(batch: StagedBatch) {
        // The files that could not be copied are named in the outcome, so the person knows which were left out. A full phone is not
        // an unreadable file: those are not named as unreadable, and the screen says the phone is full.
        skipped = if (batch.noSpace) emptyList() else batch.unreadable
        mutable.update { it.copy(phoneFull = batch.noSpace) }
        val duplicates = duplicatesIn(batch)
        if (duplicates.isEmpty()) {
            start(batch.files)
        } else {
            pending = batch.files
            mutable.update { it.copy(phase = ImportPhase.DUPLICATES, duplicates = duplicates) }
        }
    }

    /** Lets the share target's kept batch go (X7-012): its copies are now imported or discarded, and their folder goes with them. */
    private fun releaseHeld() {
        heldId?.let(stager::release)
    }

    /**
     * The staged files of [batch] that are already in the library, by the hash staging took (A9-D01). Only for new documents: pages
     * inserted into a scan are the person's choice of pages, not a second copy of a document. A failed check never stops the import.
     */
    private suspend fun duplicatesIn(batch: StagedBatch): List<ImportDuplicate> {
        if (mutable.value.target != null) return emptyList()
        val hashed = batch.files.mapNotNull { staged -> staged.sha256?.let { staged to it } }
        if (hashed.isEmpty()) return emptyList()
        val found = try {
            documents.alreadyImported(hashed.map { (staged, hash) -> ImportedFile(hash, staged.file) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        }
        repeatedHashes = hashed.mapNotNullTo(HashSet()) { (_, hash) -> hash.takeIf { it in found } }
        return hashed.mapNotNull { (staged, hash) ->
            found[hash]?.let { ImportDuplicate(fileName = staged.displayName, existing = it.id, existingTitle = it.title) }
        }
    }

    /** Queues [files] and watches the work; when it cannot be queued, the import has failed and says which files it left out. */
    private fun start(files: List<StagedFile>) {
        releaseHeld()
        val request = ImportRequest(
            files,
            mutable.value.target,
            pdfs = mutable.value.pdfs,
            // The files that could not be copied are added to the outcome by this screen as it watches, so they are not sent here too.
            sourceApp = sourceApp,
        )
        val id = if (files.isEmpty()) null else scheduler.enqueue(request)
        if (id == null) {
            val names = skipped + files.map { it.displayName }
            mutable.update {
                it.copy(phase = ImportPhase.FAILED, outcome = ImportOutcome(emptyList(), pagesImported = 0, failed = names))
            }
        } else {
            watch(id)
        }
    }

    override fun onCleared() {
        // Files staged for an import the person never answered for are not imported by anything: they are deleted here.
        pending?.let {
            releaseHeld()
            ImportStager.discard(it)
        }
        pending = null
    }

    private fun watch(id: UUID) {
        mutable.update { it.copy(phase = ImportPhase.RUNNING) }
        viewModelScope.launchSafely("ImportViewModel.watch") {
            scheduler.watch(id).collect { progress ->
                // The crop check owns the screen once it is open; the work's later reports do not take it away.
                if (mutable.value.phase == ImportPhase.CHECK) return@collect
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
                // Pictures came in: their crops are looked at now, as a shot's is in the camera, not left to be found later.
                if (progress is ImportProgress.Finished && !progress.outcome.isTotalFailure) openCheck(progress.outcome)
            }
        }
    }
}
