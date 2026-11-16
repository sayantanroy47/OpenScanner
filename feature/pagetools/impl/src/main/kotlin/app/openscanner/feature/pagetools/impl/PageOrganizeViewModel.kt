// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.domain.pdf.PageRotation
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * A stable key for each tile of the page strip: the page's own identity (its document and its source page) and which copy of it
 * this is, so two copies of one page (a duplicate) have different keys. A turn does not change a key, and a move keeps it.
 */
internal fun tileKeysOf(pages: List<OutputPage>): List<String> {
    val copies = HashMap<String, Int>()
    return pages.map { page ->
        val identity = "${page.document?.value.orEmpty()}#${page.sourceIndex}"
        val copy = (copies[identity] ?: 0) + 1
        copies[identity] = copy
        "$identity/$copy"
    }
}

/** Where the page organizer is. */
enum class OrganizeStatus { LOADING, PASSWORD_REQUIRED, WRONG_PASSWORD, READY, SAVING, FAILED }

/**
 * What the page organizer shows.
 *
 * [pages] is the working order, and [saved] is the order the file has. Nothing is written until the person saves, so the
 * difference between the two is what "unsaved changes" means, and a discard is just a copy of [saved] back into [pages].
 */
data class PageOrganizeUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val pages: List<OutputPage> = emptyList(),
    val saved: List<OutputPage> = emptyList(),
    /** How many edits can still be taken back before the next save. */
    val undoSteps: Int = 0,
    val errorKey: String? = null,
    /** Set for one state after a save went through, so the screen can confirm it once. */
    val justSaved: Boolean = false,
    /** The PDF documents in the library, offered when pages are inserted from one. */
    val library: List<Document> = emptyList(),
    /** The position an insertion from a document goes after, while its picker is open. Null when the picker is closed. */
    val pickerAfter: Int? = null,
    /** The positions the person selected: the pages that Extract takes, and that Rotate and Remove act on when the page in front is one of them. */
    val selected: Set<Int> = emptySet(),
    /** The new document an extraction made, which the screen confirms. */
    val extractedDocumentId: String? = null,
    /** The cover picture of the document, for the desk. */
    val thumbPath: String? = null,
    /** Counts each time the file is read again (opened, or reopened after a save), so the page pictures are asked for again. */
    val revision: Int = 0,
    /** Pages written so far by a save, out of [progressTotal] (both zero until the save has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    /** Signatures on pages the person turned, taken off by the last save, so the saved line can say so (X7-006). */
    val placementsTaken: Int = 0,
    /** True while an extraction is writing its document; [extractDone] of [extractTotal] pages are written (A6b-031). */
    val extracting: Boolean = false,
    val extractDone: Int = 0,
    val extractTotal: Int = 0,
    /** True when a save failed: nothing was written, and the screen offers Try again. */
    val failedSave: Boolean = false,
    /** The position of the page picked up to be moved, or null. The next tile tapped is where it goes. */
    val picked: Int? = null,
) {
    /** Whether the working order differs from the file's. */
    val dirty: Boolean get() = pages != saved
}

/** What the person can do on the page organizer. */
sealed interface PageOrganizeAction {
    /** Opens an encrypted document with the password the person typed. */
    data class Unlock(val password: String) : PageOrganizeAction

    /** Moves the page at [position] by [delta] places. */
    data class Move(val position: Int, val delta: Int) : PageOrganizeAction

    /** Turns the page at [position] by [quarterTurns] clockwise quarter turns. */
    data class Rotate(val position: Int, val quarterTurns: Int) : PageOrganizeAction

    /** Takes the page at [position] out of the document. A document keeps at least one page. */
    data class Remove(val position: Int) : PageOrganizeAction

    data object Undo : PageOrganizeAction

    /** Throws the unsaved edits away. */
    data object Discard : PageOrganizeAction

    /** Writes the working order to the file (FR-PDF-001). */
    data object Save : PageOrganizeAction

    data object DismissMessage : PageOrganizeAction

    /** Puts a copy of the page at [position] straight after it. */
    data class Duplicate(val position: Int) : PageOrganizeAction

    /** Puts a blank page straight after the page at [afterPosition]. */
    data class InsertBlank(val afterPosition: Int) : PageOrganizeAction

    /** Opens the library picker for pages to insert after the page at [afterPosition]. */
    data class OpenPicker(val afterPosition: Int) : PageOrganizeAction

    data object ClosePicker : PageOrganizeAction

    /** Inserts every page of another library PDF at the open picker's place. */
    data class InsertFrom(val documentId: DocumentId) : PageOrganizeAction

    /** Selects or deselects the page at [position] for extraction. */
    data class ToggleSelect(val position: Int) : PageOrganizeAction

    /** Writes the selected pages, in their order, as a new document (FR-PDF-001: extract). */
    data object ExtractSelected : PageOrganizeAction

    /** Stops the extraction that is writing: cancelled, and nothing is kept from it (A6b-020). */
    data object StopExtract : PageOrganizeAction

    /** Picks up the page at [position] to move it; the next tile tapped is where it goes. */
    data class PickUp(val position: Int) : PageOrganizeAction

    /** Puts the picked page at [position]. Tapping the picked page again puts it back where it was. */
    data class DropAt(val position: Int) : PageOrganizeAction

    data object CancelPick : PageOrganizeAction

    /** A long-press drag along the strip starts. Its moves, until [EndDrag], are one undo step, not one step a place. */
    data object BeginDrag : PageOrganizeAction

    /** The drag along the strip ends. */
    data object EndDrag : PageOrganizeAction
}

/**
 * The page organizer for one PDF document (FR-PDF-001): reorder, rotate and delete pages, undoable until saved, then saved as
 * an incremental update where the file allows it.
 *
 * It is an assisted ViewModel, because the document is a navigation argument (see [PDF_DOCUMENT_ID]).
 */
@AssistedInject
class PageOrganizeViewModel(
    @Assisted private val documentId: DocumentId,
    /** The working order kept across a process death (R10b-014): the pages' places, turns and documents, never the file's bytes. */
    @Assisted private val handle: SavedStateHandle,
    private val tools: PdfToolApi,
    /** The signatures placed on this document's pages, which follow the pages when the order changes (X7-006). */
    private val placements: SignaturePlacements,
    /** The page pictures the strip and the desk show. */
    private val thumbnails: PageThumbnails,
    /** The documents the insert picker offers; a scan is inserted through its PDF copy (A6-017). */
    private val pdfLibrary: PdfLibrary,
) : ViewModel() {
    /** The extras factory the app's ViewModel factory calls. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PageOrganizeViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PageOrganizeViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("PageOrganizeViewModel needs a document id"), extras.createSavedStateHandle())

        fun create(@Assisted documentId: DocumentId, @Assisted handle: SavedStateHandle): PageOrganizeViewModel
    }

    private val screen = MutableStateFlow(PageOrganizeUiState())
    val state: StateFlow<PageOrganizeUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null
    private val history = ArrayDeque<List<OutputPage>>()

    /**
     * The rotation each page of an inserted document has in its own file, by document and page. A page's picture is drawn as its file
     * shows it, so this is the turn it has been given since (see [quarterTurnsShown]).
     */
    private val insertedRotation = HashMap<Pair<DocumentId, Int>, Int>()

    /** The documents whose pages are being read for an insertion, so a second tap inserts them once. */
    private val inserting = HashSet<DocumentId>()

    /**
     * The extraction that is writing its document, so Stop can cancel it. A second tap is refused by [PageOrganizeUiState.extracting], which
     * the write clears itself: the job is not checked, because a write that ends at once would clear a reference set after it began.
     */
    private var extractJob: Job? = null

    /** Whether a drag along the strip is under way, and whether that drag has already taken its one undo step. */
    private var dragging = false
    private var dragStepTaken = false

    /** True until the first open has read the working order kept before a process death, if any. */
    private var restoreKept = true

    init {
        open(password = null)
        // Every working order the file is open with is kept, so a screen made again after a process death starts from it (R10b-014).
        viewModelScope.launchSafely("PageOrganizeViewModel.keep") {
            // Only unsaved changes are kept: an order that is the file's own is read from the file again, so it is cleared, and a reopen
            // after a save or a password never brings back an order made for an earlier version of the file.
            screen.filter { it.status == OrganizeStatus.READY }
                .map { if (it.pages == it.saved) null else encodeWorking(it.pages) }
                .distinctUntilChanged()
                .collect { working -> if (working == null) handle.remove<Any>(WORKING_KEY) else handle[WORKING_KEY] = ArrayList(working) }
        }
        viewModelScope.launchSafely("PageOrganizeViewModel.init") {
            // The scan this document is the PDF copy of is not offered either: its pages are already here.
            val copyOfScan = tools.document(documentId)?.pdfCopyOf
            pdfLibrary.pickable().collect { documents ->
                screen.update { it.copy(library = documents.filter { document -> document.id != documentId && document.id != copyOfScan }) }
            }
        }
    }

    fun onAction(action: PageOrganizeAction) {
        when (action) {
            is PageOrganizeAction.Unlock -> {
                open(action.password)
            }

            is PageOrganizeAction.Move -> {
                edit { pages -> moved(pages, action.position, action.delta) }
            }

            is PageOrganizeAction.Rotate -> {
                edit { pages -> rotated(pages, scopeOf(action.position), action.quarterTurns) }
            }

            is PageOrganizeAction.Remove -> {
                remove(action.position)
            }

            PageOrganizeAction.Undo -> {
                undo()
            }

            PageOrganizeAction.Discard -> {
                discard()
            }

            PageOrganizeAction.Save -> {
                save()
            }

            PageOrganizeAction.DismissMessage -> {
                screen.update {
                    it.copy(errorKey = null, justSaved = false, extractedDocumentId = null, placementsTaken = 0)
                }
            }

            is PageOrganizeAction.Duplicate -> {
                edit { pages ->
                    if (action.position in pages.indices) insertAt(pages, action.position + 1, listOf(pages[action.position])) else pages
                }
            }

            is PageOrganizeAction.InsertBlank -> {
                edit { pages ->
                    insertAt(pages, action.afterPosition + 1, listOf(OutputPage(BLANK_PAGE_INDEX, rotation = 0)))
                }
            }

            is PageOrganizeAction.OpenPicker -> {
                screen.update { it.copy(pickerAfter = action.afterPosition) }
            }

            PageOrganizeAction.ClosePicker -> {
                screen.update { it.copy(pickerAfter = null) }
            }

            is PageOrganizeAction.InsertFrom -> {
                insertFrom(action.documentId)
            }

            is PageOrganizeAction.ToggleSelect -> {
                screen.update {
                    it.copy(selected = if (action.position in it.selected) it.selected - action.position else it.selected + action.position)
                }
            }

            PageOrganizeAction.ExtractSelected -> {
                extractSelected()
            }

            PageOrganizeAction.StopExtract -> {
                stopExtract()
            }

            is PageOrganizeAction.PickUp -> {
                pickUp(action.position)
            }

            is PageOrganizeAction.DropAt -> {
                dropAt(action.position)
            }

            PageOrganizeAction.CancelPick -> {
                screen.update { it.copy(picked = null) }
            }

            PageOrganizeAction.BeginDrag -> {
                dragging = true
                dragStepTaken = false
            }

            PageOrganizeAction.EndDrag -> {
                dragging = false
                dragStepTaken = false
            }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("PageOrganizeViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    history.clear()
                    insertedRotation.clear()
                    val pages = identityOf(result.opened.info)
                    // A working order kept before the process was killed is what the person left: it is unsaved, so it shows as changes.
                    // It is read once, at the first open; a later open (a password, a reload) starts from the file.
                    val working = (if (restoreKept) restoreWorking(result.opened.info) else null) ?: pages
                    restoreKept = false
                    // The library list comes from its own flow, so a reopen (after a password) keeps the picker's documents.
                    screen.update {
                        PageOrganizeUiState(
                            title = result.opened.title,
                            status = OrganizeStatus.READY,
                            pages = working,
                            saved = pages,
                            library = it.library,
                            thumbPath = result.opened.thumbPath,
                            revision = it.revision + 1,
                        )
                    }
                }

                OpenState.PasswordRequired -> {
                    screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }
                }

                OpenState.WrongPassword -> {
                    screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                }

                is OpenState.Failed -> {
                    screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = result.reasonKey) }
                }
            }
        }
    }

    private fun edit(insertion: Boolean = false, change: (List<OutputPage>) -> List<OutputPage>) {
        val current = screen.value
        // A page read for an insertion is placed at a position that the pages must still have when it lands, so no edit waits in between.
        // The insertion's own landing is let through: it is still marked as reading when it lands, and refusing it made every insertion
        // from another document do nothing.
        if (current.status != OrganizeStatus.READY || (inserting.isNotEmpty() && !insertion)) return
        val next = change(current.pages)
        if (next == current.pages) return
        // The moves of one drag along the strip are one step: Undo takes the whole drag back, not one place at a time.
        if (!(dragging && dragStepTaken)) {
            if (history.size == MAX_UNDO_STEPS) history.removeFirst()
            history.addLast(current.pages)
        }
        if (dragging) dragStepTaken = true
        // A position names a page only until the list changes, so a change clears the selection.
        screen.update { it.copy(pages = next, undoSteps = history.size, justSaved = false, selected = emptySet(), picked = null) }
    }

    /** Picks up the page at [position]; the page is only picked when the document is open and the position names a page. */
    private fun pickUp(position: Int) {
        val current = screen.value
        if (current.status != OrganizeStatus.READY || position !in current.pages.indices) return
        screen.update { it.copy(picked = position) }
    }

    /** Puts the picked page at [position]. Dropping it on its own tile puts it back, which changes nothing. */
    private fun dropAt(position: Int) {
        val from = screen.value.picked ?: return
        if (position == from) {
            screen.update { it.copy(picked = null) }
            return
        }
        edit { pages -> moved(pages, from, position - from) }
    }

    private fun insertFrom(documentId: DocumentId) {
        if (screen.value.status != OrganizeStatus.READY) return
        val after = screen.value.pickerAfter ?: screen.value.pages.lastIndex
        // Marked before the read starts, so a second tap on the document does not insert its pages twice.
        if (!inserting.add(documentId)) return
        viewModelScope.launchSafely("PageOrganizeViewModel.insertFrom") {
            try {
                // A scan keeps pages, not a PDF file: its PDF copy is made, or reused, and the pages are read from that (A6-017).
                val picked = screen.value.library.firstOrNull { it.id == documentId }
                val source = if (picked == null || picked.kind == DocumentKind.PDF) {
                    documentId
                } else {
                    val copy = pdfLibrary.pdfFor(picked)
                    copy.getOrNull()?.id ?: run {
                        screen.update { it.copy(errorKey = copy.errorOrNull()?.messageKey ?: PdfToolActions.REASON_WRITE) }
                        return@launchSafely
                    }
                }
                when (val result = tools.inspect(source, password = null)) {
                    is PdfOpenResult.Opened -> {
                        val inserted = (0 until result.info.pageCount).map { index ->
                            insertedRotation[source to index] = result.info.pages[index].rotation
                            OutputPage(sourceIndex = index, rotation = result.info.pages[index].rotation, document = source)
                        }
                        screen.update { it.copy(pickerAfter = null) }
                        edit(insertion = true) { pages -> insertAt(pages, after + 1, inserted) }
                    }

                    PdfOpenResult.PasswordRequired, PdfOpenResult.WrongPassword -> {
                        screen.update { it.copy(errorKey = REASON_LOCKED_INSERT) }
                    }

                    is PdfOpenResult.Unreadable -> {
                        screen.update { it.copy(errorKey = result.reasonKey) }
                    }
                }
            } finally {
                inserting.remove(documentId)
            }
        }
    }

    private fun extractSelected() {
        val current = screen.value
        val document = opened ?: return
        if (current.status != OrganizeStatus.READY || current.selected.isEmpty() || current.extracting) return
        val pages = current.selected.sorted().mapNotNull { current.pages.getOrNull(it) }
        screen.update { it.copy(extracting = true, extractDone = 0, extractTotal = 0, errorKey = null) }
        extractJob = viewModelScope.launchSafely("PageOrganizeViewModel.extractSelected") {
            tools.extract(documentId, document.password, document.info, pages) { done, total ->
                screen.update { it.copy(extractDone = done, extractTotal = total) }
            }
                .onSuccess { created ->
                    screen.update {
                        it.copy(
                            extracting = false,
                            extractDone = 0,
                            extractTotal = 0,
                            extractedDocumentId = created.id.value,
                            selected = emptySet(),
                        )
                    }
                }
                .onFailure { error ->
                    screen.update { it.copy(extracting = false, extractDone = 0, extractTotal = 0, errorKey = error.messageKey) }
                }
        }
    }

    /** Stops the extraction that is writing. A document it had made is purged by the adoption, so the screen can say nothing changed. */
    private fun stopExtract() {
        if (!screen.value.extracting) return
        extractJob?.cancel()
        extractJob = null
        screen.update { it.copy(extracting = false, extractDone = 0, extractTotal = 0, errorKey = REASON_STOPPED) }
    }

    /**
     * The positions an action on the page at [position] acts on: the whole selection when that page is one of the selected, so Rotate and
     * Remove take every selected page at once (one Undo step), and the page alone otherwise.
     */
    private fun scopeOf(position: Int): Set<Int> {
        val selected = screen.value.selected
        return if (position in selected) selected else setOf(position)
    }

    private fun remove(position: Int) {
        val scope = scopeOf(position)
        // A document keeps at least one page, so a removal that would take every page is refused.
        if (screen.value.pages.indices.all { it in scope }) {
            screen.update { it.copy(errorKey = REASON_LAST_PAGE) }
            return
        }
        edit { pages -> removed(pages, scope) }
    }

    /**
     * The picture of [page] at [widthPx] wide, drawn off the main thread, or null when the page has none: a blank page, or one whose file
     * cannot be drawn. A page of this document is drawn from its file; a page inserted from another document from that file.
     */
    suspend fun pagePicture(page: OutputPage, widthPx: Int): String? {
        if (page.isBlank) return null
        val document = page.document
        val picture = if (document == null) {
            thumbnails.picture(documentId, opened?.password, page.sourceIndex, widthPx)
        } else {
            thumbnails.picture(document, password = null, pageIndex = page.sourceIndex, widthPx = widthPx)
        }
        return picture
    }

    /** The quarter turns [page] shows beyond the way its file shows it, which is how its picture is turned on the screen. */
    fun quarterTurnsShown(page: OutputPage): Int {
        val fileRotation = if (page.document == null) {
            opened?.info?.pages?.getOrNull(page.sourceIndex)?.rotation ?: 0
        } else {
            insertedRotation[page.document to page.sourceIndex] ?: 0
        }
        return shownQuarterTurns(page.rotation, fileRotation)
    }

    private fun undo() {
        if (inserting.isNotEmpty()) return
        val previous = history.removeLastOrNull() ?: return
        // The positions of the selection and a pick name pages of the state before the undo, so both go with it.
        screen.update { it.copy(pages = previous, undoSteps = history.size, justSaved = false, selected = emptySet(), picked = null) }
    }

    private fun discard() {
        history.clear()
        screen.update {
            it.copy(pages = it.saved, undoSteps = 0, errorKey = null, justSaved = false, selected = emptySet(), picked = null)
        }
    }

    private fun save() {
        val current = screen.value
        val document = opened ?: return
        if (current.status != OrganizeStatus.READY || !current.dirty) return
        screen.update { it.copy(status = OrganizeStatus.SAVING, errorKey = null, failedSave = false, progressDone = 0, progressTotal = 0) }
        viewModelScope.launchSafely("PageOrganizeViewModel.save") {
            val result = tools.editPages(documentId, document.password, document.info, current.pages) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            val failure = result.errorOrNull()
            if (failure != null) {
                screen.update { it.copy(status = OrganizeStatus.READY, errorKey = failure.messageKey, failedSave = true) }
                return@launchSafely
            }
            // The signatures follow the pages they were placed on, before the file is read again (X7-006).
            val taken = followPlacements(current.pages, document.info)
            // The file changed, so what was read before is stale: read it again, and show what the file now holds.
            when (val reopened = tools.openForTool(documentId, document.password)) {
                is OpenState.Ready -> {
                    opened = reopened.opened
                    history.clear()
                    insertedRotation.clear()
                    val pages = identityOf(reopened.opened.info)
                    screen.update {
                        it.copy(
                            status = OrganizeStatus.READY,
                            pages = pages,
                            saved = pages,
                            undoSteps = 0,
                            justSaved = true,
                            placementsTaken = taken,
                            revision = it.revision + 1,
                        )
                    }
                }

                is OpenState.Failed -> {
                    screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = reopened.reasonKey) }
                }

                else -> {
                    screen.update { it.copy(status = OrganizeStatus.READY, justSaved = true, placementsTaken = taken) }
                }
            }
        }
    }

    /** The working order as the saved state holds it, one record per page: document, source page, turn, and the turn of an inserted page's file. */
    private fun encodeWorking(pages: List<OutputPage>): List<String> = pages.map { page ->
        val document = page.document
        listOf(
            document?.value.orEmpty(),
            page.sourceIndex.toString(),
            page.rotation.toString(),
            (if (document == null) 0 else (insertedRotation[document to page.sourceIndex] ?: 0)).toString(),
        ).joinToString(FIELD_SEPARATOR)
    }

    /**
     * The working order the saved state kept, when every record reads and fits the file (its own pages are in it, and the turns are whole
     * quarter turns). Null when there is none, or when it does not fit: the file's own order is shown then.
     */
    private fun restoreWorking(info: PdfInfo): List<OutputPage>? {
        val stored = handle.get<List<String>>(WORKING_KEY) ?: return null
        val restored = ArrayList<OutputPage>(stored.size)
        val rotations = HashMap<Pair<DocumentId, Int>, Int>()
        for (text in stored) {
            val fields = text.split(FIELD_SEPARATOR)
            if (fields.size != WORKING_FIELDS) return null
            val source = fields[1].toIntOrNull() ?: return null
            val rotation = fields[2].toIntOrNull()?.takeIf { it in PageRotation.VALUES } ?: return null
            val document = fields[0].ifEmpty { null }?.let { DocumentId(it) }
            if (document == null) {
                if (source != BLANK_PAGE_INDEX && source !in info.pages.indices) return null
                restored += OutputPage(sourceIndex = source, rotation = rotation)
            } else {
                if (source < 0) return null
                rotations[document to source] = fields[3].toIntOrNull() ?: 0
                restored += OutputPage(sourceIndex = source, rotation = rotation, document = document)
            }
        }
        insertedRotation.putAll(rotations)
        return restored
    }

    /** The screen is gone: the document its pictures kept open is let go, so it is not held for a screen that is not there (R10b-009). */
    override fun onCleared() {
        thumbnails.release()
        super.onCleared()
    }

    /**
     * Moves the signatures placed on this document to the pages they now sit on, drops those on removed pages, and takes off those on
     * turned pages. Returns how many were taken off a turned page, for the saved line (X7-006).
     */
    private suspend fun followPlacements(saved: List<OutputPage>, info: PdfInfo): Int {
        val stored = placements.placements(documentId)
        if (stored.isEmpty()) return 0
        val result = SignaturePlacementRemap.remap(stored, saved) { source -> info.pages.getOrNull(source)?.rotation ?: 0 }
        result.removedIds.forEach { placements.remove(it) }
        result.moved.forEach { placements.move(it) }
        return result.turnedOff
    }

    companion object {
        /** The saved-state key of the working order (R10b-014). */
        const val WORKING_KEY = "pdf-organize.working"

        /** The separator of the fields of one saved page record; it is never part of an id, a number or a turn. */
        private const val FIELD_SEPARATOR = "\u001F"

        /** The fields of one saved page record: document, source page, turn, and the file turn of an inserted page. */
        private const val WORKING_FIELDS = 4

        /** The message for removing the last page of a document. */
        const val REASON_LAST_PAGE = "pdf_edit_last_page"

        /** The message for inserting from a document that is locked, which cannot be read without its password. */
        const val REASON_LOCKED_INSERT = "pdf_insert_locked"

        /**
         * How many changes can be undone. Each step keeps a whole page list, so an unbounded history grows with every move of a long
         * document; the oldest step is the one let go.
         */
        private const val MAX_UNDO_STEPS = 50

        /** [pages] with [added] put in at [index], clamped to the list. */
        fun insertAt(pages: List<OutputPage>, index: Int, added: List<OutputPage>): List<OutputPage> =
            pages.toMutableList().apply { addAll(index.coerceIn(0, size), added) }

        /** The pages of [info] in the order the file has them, each at the rotation it already shows. */
        fun identityOf(info: PdfInfo): List<OutputPage> =
            info.pages.mapIndexed { index, page -> OutputPage(sourceIndex = index, rotation = page.rotation) }

        /** [pages] with the page at [position] moved by [delta]; stays where it is when the move is off either end. */
        fun moved(pages: List<OutputPage>, position: Int, delta: Int): List<OutputPage> {
            if (position !in pages.indices || pages.isEmpty()) return pages
            val target = (position + delta).coerceIn(0, pages.lastIndex)
            if (target == position) return pages
            return pages.toMutableList().apply { add(target, removeAt(position)) }
        }

        /** [pages] with the page at [position] turned by [quarterTurns]. */
        fun rotated(pages: List<OutputPage>, position: Int, quarterTurns: Int): List<OutputPage> =
            rotated(pages, setOf(position), quarterTurns)

        /** [pages] with every page at [positions] turned by [quarterTurns]; the other pages keep their turn. */
        fun rotated(pages: List<OutputPage>, positions: Set<Int>, quarterTurns: Int): List<OutputPage> =
            pages.mapIndexed { index, page ->
                if (index in positions) page.copy(rotation = PageRotation.turn(page.rotation, quarterTurns)) else page
            }

        /** [pages] without the pages at [positions], in their order. */
        fun removed(pages: List<OutputPage>, positions: Set<Int>): List<OutputPage> =
            pages.filterIndexed { index, _ -> index !in positions }
    }
}
