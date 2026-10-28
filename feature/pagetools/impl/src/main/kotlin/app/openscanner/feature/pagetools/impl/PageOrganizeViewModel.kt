// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.domain.pdf.PageRotation
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    /** The positions the person selected to extract. */
    val selected: Set<Int> = emptySet(),
    /** The new document an extraction made, which the screen confirms. */
    val extractedDocumentId: String? = null,
    /** The cover picture of the document, for the desk. */
    val thumbPath: String? = null,
    /** Pages written so far by a save, out of [progressTotal] (both zero until the save has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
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

    /** Picks up the page at [position] to move it; the next tile tapped is where it goes. */
    data class PickUp(val position: Int) : PageOrganizeAction

    /** Puts the picked page at [position]. Tapping the picked page again puts it back where it was. */
    data class DropAt(val position: Int) : PageOrganizeAction

    data object CancelPick : PageOrganizeAction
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
    private val tools: PdfToolApi,
) : ViewModel() {
    /** The extras factory the app's ViewModel factory calls. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PageOrganizeViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PageOrganizeViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("PageOrganizeViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): PageOrganizeViewModel
    }

    private val screen = MutableStateFlow(PageOrganizeUiState())
    val state: StateFlow<PageOrganizeUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null
    private val history = ArrayDeque<List<OutputPage>>()

    /** The documents whose pages are being read for an insertion, so a second tap inserts them once. */
    private val inserting = HashSet<DocumentId>()

    /** True while an extraction is writing its document, so a second tap does not write a second one. */
    private var extracting = false

    init {
        open(password = null)
        viewModelScope.launch {
            tools.pdfDocuments().collect { documents ->
                screen.update { it.copy(library = documents.filter { document -> document.id != documentId }) }
            }
        }
    }

    fun onAction(action: PageOrganizeAction) {
        when (action) {
            is PageOrganizeAction.Unlock -> open(action.password)
            is PageOrganizeAction.Move -> edit { pages -> moved(pages, action.position, action.delta) }
            is PageOrganizeAction.Rotate -> edit { pages -> rotated(pages, action.position, action.quarterTurns) }
            is PageOrganizeAction.Remove -> remove(action.position)
            PageOrganizeAction.Undo -> undo()
            PageOrganizeAction.Discard -> discard()
            PageOrganizeAction.Save -> save()
            PageOrganizeAction.DismissMessage -> screen.update { it.copy(errorKey = null, justSaved = false, extractedDocumentId = null) }
            is PageOrganizeAction.Duplicate -> edit { pages ->
                if (action.position in pages.indices) insertAt(pages, action.position + 1, listOf(pages[action.position])) else pages
            }

            is PageOrganizeAction.InsertBlank -> edit { pages ->
                insertAt(pages, action.afterPosition + 1, listOf(OutputPage(BLANK_PAGE_INDEX, rotation = 0)))
            }

            is PageOrganizeAction.OpenPicker -> screen.update { it.copy(pickerAfter = action.afterPosition) }
            PageOrganizeAction.ClosePicker -> screen.update { it.copy(pickerAfter = null) }
            is PageOrganizeAction.InsertFrom -> insertFrom(action.documentId)
            is PageOrganizeAction.ToggleSelect -> screen.update {
                it.copy(selected = if (action.position in it.selected) it.selected - action.position else it.selected + action.position)
            }

            PageOrganizeAction.ExtractSelected -> extractSelected()
            is PageOrganizeAction.PickUp -> pickUp(action.position)
            is PageOrganizeAction.DropAt -> dropAt(action.position)
            PageOrganizeAction.CancelPick -> screen.update { it.copy(picked = null) }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launch {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    history.clear()
                    val pages = identityOf(result.opened.info)
                    // The library list comes from its own flow, so a reopen (after a password) keeps the picker's documents.
                    screen.update {
                        PageOrganizeUiState(
                            title = result.opened.title,
                            status = OrganizeStatus.READY,
                            pages = pages,
                            saved = pages,
                            library = it.library,
                            thumbPath = result.opened.thumbPath,
                        )
                    }
                }

                OpenState.PasswordRequired -> screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }
                OpenState.WrongPassword -> screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                is OpenState.Failed -> screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = result.reasonKey) }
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
        if (history.size == MAX_UNDO_STEPS) history.removeFirst()
        history.addLast(current.pages)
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
        viewModelScope.launch {
            try {
                when (val result = tools.inspect(documentId, password = null)) {
                    is PdfOpenResult.Opened -> {
                        val inserted = (0 until result.info.pageCount).map { index ->
                            OutputPage(sourceIndex = index, rotation = result.info.pages[index].rotation, document = documentId)
                        }
                        screen.update { it.copy(pickerAfter = null) }
                        edit(insertion = true) { pages -> insertAt(pages, after + 1, inserted) }
                    }

                    PdfOpenResult.PasswordRequired, PdfOpenResult.WrongPassword ->
                        screen.update { it.copy(errorKey = REASON_LOCKED_INSERT) }

                    is PdfOpenResult.Unreadable -> screen.update { it.copy(errorKey = result.reasonKey) }
                }
            } finally {
                inserting.remove(documentId)
            }
        }
    }

    private fun extractSelected() {
        val current = screen.value
        val document = opened ?: return
        if (current.status != OrganizeStatus.READY || current.selected.isEmpty() || extracting) return
        val pages = current.selected.sorted().mapNotNull { current.pages.getOrNull(it) }
        extracting = true
        viewModelScope.launch {
            try {
                tools.extract(documentId, document.password, document.info, pages)
                    .onSuccess { created ->
                        screen.update { it.copy(extractedDocumentId = created.id.value, selected = emptySet()) }
                    }
                    .onFailure { error -> screen.update { it.copy(errorKey = error.messageKey) } }
            } finally {
                extracting = false
            }
        }
    }

    private fun remove(position: Int) {
        if (screen.value.pages.size <= 1) {
            screen.update { it.copy(errorKey = REASON_LAST_PAGE) }
            return
        }
        edit { pages -> if (position in pages.indices) pages.toMutableList().apply { removeAt(position) } else pages }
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
        viewModelScope.launch {
            val result = tools.editPages(documentId, document.password, document.info, current.pages) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            val failure = result.errorOrNull()
            if (failure != null) {
                screen.update { it.copy(status = OrganizeStatus.READY, errorKey = failure.messageKey, failedSave = true) }
                return@launch
            }
            // The file changed, so what was read before is stale: read it again, and show what the file now holds.
            when (val reopened = tools.openForTool(documentId, document.password)) {
                is OpenState.Ready -> {
                    opened = reopened.opened
                    history.clear()
                    val pages = identityOf(reopened.opened.info)
                    screen.update {
                        it.copy(status = OrganizeStatus.READY, pages = pages, saved = pages, undoSteps = 0, justSaved = true)
                    }
                }

                is OpenState.Failed -> screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = reopened.reasonKey) }
                else -> screen.update { it.copy(status = OrganizeStatus.READY, justSaved = true) }
            }
        }
    }

    companion object {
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
        fun rotated(pages: List<OutputPage>, position: Int, quarterTurns: Int): List<OutputPage> {
            if (position !in pages.indices) return pages
            val page = pages[position]
            return pages.toMutableList().apply {
                set(position, page.copy(rotation = PageRotation.turn(page.rotation, quarterTurns)))
            }
        }
    }
}
