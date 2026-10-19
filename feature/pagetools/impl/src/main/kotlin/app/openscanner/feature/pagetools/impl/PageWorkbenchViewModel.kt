// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.PageRotation
import app.openscanner.core.domain.pdf.workbench.BatesNumbering
import app.openscanner.core.domain.pdf.workbench.BreakPage
import app.openscanner.core.domain.pdf.workbench.CropInsets
import app.openscanner.core.domain.pdf.workbench.ExhibitNumbering
import app.openscanner.core.domain.pdf.workbench.ExhibitStamp
import app.openscanner.core.domain.pdf.workbench.FitMode
import app.openscanner.core.domain.pdf.workbench.ImageMark
import app.openscanner.core.domain.pdf.workbench.OverlaySpec
import app.openscanner.core.domain.pdf.workbench.PageCell
import app.openscanner.core.domain.pdf.workbench.PageKind
import app.openscanner.core.domain.pdf.workbench.PageOrder
import app.openscanner.core.domain.pdf.workbench.PageSplits
import app.openscanner.core.domain.pdf.workbench.PdfWorkbenchApi
import app.openscanner.core.domain.pdf.workbench.StampAnchor
import app.openscanner.core.domain.pdf.workbench.StampFont
import app.openscanner.core.domain.pdf.workbench.StampLine
import app.openscanner.core.domain.pdf.workbench.StampPlan
import app.openscanner.core.domain.pdf.workbench.WatermarkMark
import app.openscanner.core.domain.pdf.workbench.WorkbenchDestination
import app.openscanner.core.domain.pdf.workbench.WorkbenchJob
import app.openscanner.core.domain.pdf.workbench.WorkbenchLayout
import app.openscanner.core.domain.pdf.workbench.WorkbenchOpen
import app.openscanner.core.domain.pdf.workbench.WorkbenchOutcome
import app.openscanner.core.domain.pdf.workbench.WorkbenchPage
import app.openscanner.core.domain.pdf.workbench.WorkbenchRange
import app.openscanner.core.domain.pdf.workbench.WorkbenchSource
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.WORKBENCH_TAB_LAYOUT
import app.openscanner.core.navigation.WORKBENCH_TAB_ORDER
import app.openscanner.core.navigation.WORKBENCH_TAB_SCAN
import app.openscanner.core.navigation.WORKBENCH_TAB_STAMPS
import app.openscanner.engine.pdf.PdfPiece
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.time.LocalDate

/** The four tabs of the workbench: order (FR-PDF-009 to 011), stamps (FR-PDF-006, 013, 014), layout (FR-PDF-015) and scan (FR-PDF-016, 017). */
enum class WorkbenchTab { ORDER, STAMPS, LAYOUT, SCAN }

/** Which layout the output takes. */
enum class WorkbenchLayoutMode { PAGES, NUP, BOOKLET }

/** A PDF in the grid: its id, its title, its page count, and whether its password is still needed. */
data class WorkbenchFile(val documentId: DocumentId, val title: String, val pageCount: Int, val locked: Boolean)

/**
 * One tile of the grid: a page of a file, or a blank page (a null [documentId]). [key] identifies the tile across reorders, so a
 * selection survives a move.
 */
data class WorkbenchCell(
    val key: Long,
    val documentId: DocumentId?,
    val title: String,
    val pageIndex: Int,
    val rotation: Int,
    val part: PageCell? = null,
)

/** A JPEG chosen for an image watermark, with its pixel size. */
class WatermarkImageSource(val jpeg: ByteArray, val widthPx: Int, val heightPx: Int)

/** The stamp fields as the person typed them. Numbers stay text until a run reads them, so a half-typed number does not reset the form. */
data class StampForm(
    val headerText: String = "",
    val footerText: String = "Page {page} of {pages}",
    val batesOn: Boolean = false,
    val batesPrefix: String = "",
    val batesStart: String = "1",
    val batesDigits: String = "6",
    val exhibitOn: Boolean = false,
    val exhibitPrefix: String = "Exhibit ",
    /** False for letters (A, B, C), true for numbers (1, 2, 3): the annexure numbering (FR-PDF-014). */
    val exhibitNumbers: Boolean = false,
    /** The distance of the stamps from the page's edges, in points. */
    val marginText: String = "36",
    val font: StampFont = StampFont.HELVETICA,
    val watermarkText: String = "",
    val watermarkOpacity: String = "25",
    val watermarkAngle: String = "45",
    val watermarkOverContent: Boolean = false,
    val watermarkTiled: Boolean = false,
    /** The width of an image watermark on the page, in points. */
    val watermarkImageWidth: String = "200",
)

/** The layout fields: the mode, its grid or signature size, and the overlay page. */
data class LayoutForm(
    val mode: WorkbenchLayoutMode = WorkbenchLayoutMode.PAGES,
    val columns: String = "2",
    val rows: String = "1",
    val pagesPerSignature: String = "",
    val overlayDocumentId: DocumentId? = null,
    val overlayPage: String = "1",
    val overlayUnderneath: Boolean = false,
)

/** The free crop margins, in points from each edge of every page (FR-PDF-015). Blank means no margin. */
data class CropForm(val left: String = "", val bottom: String = "", val right: String = "", val top: String = "")

/** The scan fields: the resolution pictures are made at, whether they are straightened, and whether they get a text layer. */
data class ScanForm(val dpi: String = "200", val deskew: Boolean = true, val ocr: Boolean = false)

data class PageWorkbenchUiState(
    val library: List<Document> = emptyList(),
    val files: List<WorkbenchFile> = emptyList(),
    val pages: List<WorkbenchCell> = emptyList(),
    val selected: Set<Long> = emptySet(),
    val rangeText: String = "",
    val tab: WorkbenchTab = WorkbenchTab.ORDER,
    val stamps: StampForm = StampForm(),
    val layout: LayoutForm = LayoutForm(),
    val crop: CropForm = CropForm(),
    val scan: ScanForm = ScanForm(),
    val watermarkImage: WatermarkImageSource? = null,
    /** The tile picked up to be moved, or null. Its drop target is the tile tapped next. */
    val picked: Long? = null,
    /** The kind of each page of each file, once a file's pages have been classified (FR-PDF-011). */
    val kinds: Map<DocumentId, Map<Int, PageKind>> = emptyMap(),
    /** Whether the result replaces the one document the grid holds, rather than making a new document. */
    val replaceInPlace: Boolean = false,
    val undoSteps: Int = 0,
    val redoSteps: Int = 0,
    val busy: Boolean = false,
    val errorKey: String? = null,
    /** The document a run made, which the screen opens. */
    val resultDocumentId: String? = null,
    /** The documents a split made, when it made more than one. */
    val resultDocumentIds: List<String> = emptyList(),
    /** A message that confirms something that finished, such as the images written. */
    val doneCount: Int? = null,
    /** The document whose password the grid is waiting for, or null. */
    val pendingUnlock: DocumentId? = null,
    val wrongPassword: Boolean = false,
) {
    /** The grid tiles the selection names, or every tile when nothing is selected: what the order and split tools act on. */
    val targets: List<WorkbenchCell> get() = if (selected.isEmpty()) pages else pages.filter { it.key in selected }
}

sealed interface PageWorkbenchAction {
    /** Opens the workbench with [initialDocumentId] in the grid when the route named one, and on [tab]. */
    data class Start(val initialDocumentId: DocumentId?, val tab: String?) : PageWorkbenchAction

    data class AddFile(val documentId: DocumentId) : PageWorkbenchAction

    data class RemoveFile(val documentId: DocumentId) : PageWorkbenchAction

    data class Unlock(val documentId: DocumentId, val password: String) : PageWorkbenchAction

    data class MovePage(val key: Long, val delta: Int) : PageWorkbenchAction

    data class RotatePage(val key: Long, val quarterTurns: Int) : PageWorkbenchAction

    data class RemovePage(val key: Long) : PageWorkbenchAction

    data class ToggleSelect(val key: Long) : PageWorkbenchAction

    /** Selects the grid positions a range names (FR-PDF-009: "1-3,7,odd,even,last"). */
    data class SelectRange(val text: String) : PageWorkbenchAction

    data object ClearSelection : PageWorkbenchAction

    data object Undo : PageWorkbenchAction

    data object Redo : PageWorkbenchAction

    /** Picks up the tile [key] to move it; the next tile tapped is where it goes (FR-PDF-009: move a page between files). */
    data class PickUp(val key: Long) : PageWorkbenchAction

    /** Puts the picked tile in front of the tile [targetKey]. */
    data class DropBefore(val targetKey: Long) : PageWorkbenchAction

    data object CancelPick : PageWorkbenchAction

    /** Reverses the order of the targets. */
    data object Reverse : PageWorkbenchAction

    /** Sorts the grid back to each file's own page order (FR-PDF-010). */
    data object SortByOrigin : PageWorkbenchAction

    /** Alternates the pages of [first] with those of [second] (FR-PDF-010), with [second] read in reverse for a duplex scan. */
    data class Interleave(val first: DocumentId, val second: DocumentId, val reverseSecond: Boolean) : PageWorkbenchAction

    /** Cuts the targets into [columns] by [rows] parts (FR-PDF-011): 2 by 1 is a book spread in halves. */
    data class Split(val columns: Int, val rows: Int, val rightToLeft: Boolean) : PageWorkbenchAction

    /** Classifies the targets' pages: blank, and separator sheets when [detectSeparators] is set (FR-PDF-011). */
    data class Classify(val detectSeparators: Boolean) : PageWorkbenchAction

    /** Takes the blank pages out of the grid (FR-PDF-011: remove blank pages). Needs a classification first. */
    data object RemoveBlankPages : PageWorkbenchAction

    /** Writes each section between [kind] pages as its own document (FR-PDF-011). A separator is kept with its section when [keepSeparator] is set. */
    data class SplitAtBreaks(val kind: PageKind, val keepSeparator: Boolean) : PageWorkbenchAction

    data class SetTab(val tab: WorkbenchTab) : PageWorkbenchAction

    data class EditStamps(val form: StampForm) : PageWorkbenchAction

    data class EditLayout(val form: LayoutForm) : PageWorkbenchAction

    data class EditCrop(val form: CropForm) : PageWorkbenchAction

    data class EditScan(val form: ScanForm) : PageWorkbenchAction

    /** Sets the image watermark (FR-PDF-013), or clears it with null. */
    data class SetWatermarkImage(val image: WatermarkImageSource?) : PageWorkbenchAction

    data class SetReplaceInPlace(val value: Boolean) : PageWorkbenchAction

    /** Writes the grid with its layout, stamps, crop and overlay (FR-PDF-006 to 015). */
    data object Run : PageWorkbenchAction

    /** Makes pictures of the targets, straightened and with a text layer if asked (FR-PDF-016). */
    data object Rasterize : PageWorkbenchAction

    /** Writes the images of the targets into a ZIP on [output], untouched (FR-PDF-017). */
    data class ExtractImages(val output: OutputStream) : PageWorkbenchAction

    /** Writes a new document from the targets with their images taken out (FR-PDF-017: remove images). */
    data object RemoveImages : PageWorkbenchAction

    /** The images were asked for while the targets span several files: says that one file is needed, before any file is made. */
    data object NeedOneFile : PageWorkbenchAction

    data object DismissMessage : PageWorkbenchAction
}

/**
 * The page workbench (phase 5.1, FR-PDF-006 to 017): one grid of pages from several PDFs, arranged, classified, stamped, cropped and laid
 * out, then written as a new document or as a replacement that takes a version snapshot first.
 *
 * The files stay open only as the workbench reads them: a password is held here for this session and passed to each call.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PageWorkbenchViewModel(
    private val tools: PdfWorkbenchApi,
) : ViewModel() {
    private val screen = MutableStateFlow(PageWorkbenchUiState())
    val state: StateFlow<PageWorkbenchUiState> = screen.asStateFlow()

    private val opened = HashMap<DocumentId, WorkbenchSource>()
    private val history = ArrayDeque<List<WorkbenchCell>>()
    private val redo = ArrayDeque<List<WorkbenchCell>>()
    private var nextKey = 0L

    init {
        viewModelScope.launch {
            tools.pdfDocuments().collect { documents -> screen.update { it.copy(library = documents) } }
        }
    }

    fun onAction(action: PageWorkbenchAction) {
        when (action) {
            is PageWorkbenchAction.Start -> start(action)
            is PageWorkbenchAction.AddFile -> addFile(action.documentId, password = null)
            is PageWorkbenchAction.RemoveFile -> removeFile(action.documentId)
            is PageWorkbenchAction.Unlock -> addFile(action.documentId, action.password)
            is PageWorkbenchAction.MovePage -> edit { move(it, action.key, action.delta) }
            is PageWorkbenchAction.RotatePage -> edit { rotate(it, action.key, action.quarterTurns) }
            is PageWorkbenchAction.RemovePage -> edit { cells -> cells.filterNot { it.key == action.key } }
            is PageWorkbenchAction.ToggleSelect -> screen.update {
                it.copy(selected = if (action.key in it.selected) it.selected - action.key else it.selected + action.key)
            }
            is PageWorkbenchAction.SelectRange -> selectRange(action.text)
            PageWorkbenchAction.ClearSelection -> screen.update { it.copy(selected = emptySet(), rangeText = "") }
            PageWorkbenchAction.Undo -> undo()
            PageWorkbenchAction.Redo -> redoLast()
            is PageWorkbenchAction.PickUp -> screen.update { it.copy(picked = action.key) }
            is PageWorkbenchAction.DropBefore -> dropBefore(action.targetKey)
            PageWorkbenchAction.CancelPick -> screen.update { it.copy(picked = null) }
            PageWorkbenchAction.Reverse -> edit { cells -> reorderTargets(cells) { PageOrder.reversed(it) } }
            PageWorkbenchAction.SortByOrigin -> edit { cells -> sortByOrigin(cells) }
            is PageWorkbenchAction.Interleave -> edit { cells -> interleave(cells, action.first, action.second, action.reverseSecond) }
            is PageWorkbenchAction.Split -> edit { cells -> split(cells, action.columns, action.rows, action.rightToLeft) }
            is PageWorkbenchAction.Classify -> classify(action.detectSeparators)
            PageWorkbenchAction.RemoveBlankPages -> removeBlankPages()
            is PageWorkbenchAction.SplitAtBreaks -> splitAtBreaks(action.kind, action.keepSeparator)
            is PageWorkbenchAction.SetTab -> screen.update { it.copy(tab = action.tab) }
            is PageWorkbenchAction.EditStamps -> screen.update { it.copy(stamps = action.form) }
            is PageWorkbenchAction.EditLayout -> screen.update { it.copy(layout = action.form) }
            is PageWorkbenchAction.EditCrop -> screen.update { it.copy(crop = action.form) }
            is PageWorkbenchAction.EditScan -> screen.update { it.copy(scan = action.form) }
            is PageWorkbenchAction.SetWatermarkImage -> screen.update { it.copy(watermarkImage = action.image) }
            is PageWorkbenchAction.SetReplaceInPlace -> screen.update { it.copy(replaceInPlace = action.value) }
            PageWorkbenchAction.Run -> run()
            PageWorkbenchAction.Rasterize -> rasterize()
            is PageWorkbenchAction.ExtractImages -> extractImages(action.output)
            PageWorkbenchAction.RemoveImages -> removeImages()
            PageWorkbenchAction.NeedOneFile -> screen.update { it.copy(errorKey = REASON_ONE_FILE) }
            PageWorkbenchAction.DismissMessage -> screen.update {
                it.copy(errorKey = null, resultDocumentId = null, resultDocumentIds = emptyList(), doneCount = null)
            }
        }
    }

    // ---------------------------------------------------------------- the files

    private fun start(action: PageWorkbenchAction.Start) {
        action.tab?.let { name -> screen.update { it.copy(tab = tabOf(name)) } }
        val initial = action.initialDocumentId ?: return
        if (screen.value.files.none { it.documentId == initial }) addFile(initial, password = null)
    }

    private fun addFile(documentId: DocumentId, password: String?) {
        if (password == null && screen.value.files.any { it.documentId == documentId }) return
        viewModelScope.launch {
            when (val result = tools.open(documentId, password)) {
                is WorkbenchOpen.Opened -> {
                    val source = result.source
                    opened[documentId] = source
                    val title = screen.value.library.firstOrNull { it.id == documentId }?.title.orEmpty()
                    val file = WorkbenchFile(documentId, title, source.info.pageCount, locked = false)
                    val incoming = (0 until source.info.pageCount).map { index ->
                        cell(documentId, title, index, source.info.pages[index].rotation)
                    }
                    screen.update {
                        it.copy(
                            files = it.files.filterNot { existing -> existing.documentId == documentId } + file,
                            pages = it.pages + incoming,
                            pendingUnlock = null,
                            wrongPassword = false,
                            errorKey = null,
                        )
                    }
                }

                WorkbenchOpen.PasswordRequired -> screen.update { it.copy(pendingUnlock = documentId, wrongPassword = false) }
                WorkbenchOpen.WrongPassword -> screen.update { it.copy(pendingUnlock = documentId, wrongPassword = true) }
                is WorkbenchOpen.Failed -> screen.update { it.copy(errorKey = result.reasonKey) }
            }
        }
    }

    private fun removeFile(documentId: DocumentId) {
        opened.remove(documentId)
        edit(
            change = { cells -> cells.filterNot { it.documentId == documentId } },
            extra = { it.copy(files = it.files.filterNot { file -> file.documentId == documentId }) },
        )
    }

    private fun cell(documentId: DocumentId?, title: String, index: Int, rotation: Int): WorkbenchCell =
        WorkbenchCell(key = nextKey++, documentId = documentId, title = title, pageIndex = index, rotation = rotation)

    // ---------------------------------------------------------------- the grid

    /** Applies [change] to the grid and keeps the old grid for undo; a new change clears the redo steps. The selection is cleared. */
    // [change] is last so a call can pass it as a trailing lambda: `edit { cells -> ... }`.
    private fun edit(
        extra: (PageWorkbenchUiState) -> PageWorkbenchUiState = { it },
        change: (List<WorkbenchCell>) -> List<WorkbenchCell>,
    ) {
        val current = screen.value
        val next = change(current.pages)
        if (next == current.pages && extra(current) == current) return
        history.addLast(current.pages)
        redo.clear()
        screen.update {
            extra(it).copy(
                pages = next,
                undoSteps = history.size,
                redoSteps = 0,
                selected = emptySet(),
                rangeText = "",
                resultDocumentId = null,
                picked = null,
            )
        }
    }

    private fun undo() {
        val previous = history.removeLastOrNull() ?: return
        redo.addLast(screen.value.pages)
        screen.update { it.copy(pages = previous, undoSteps = history.size, redoSteps = redo.size, selected = emptySet(), picked = null) }
    }

    private fun redoLast() {
        val next = redo.removeLastOrNull() ?: return
        history.addLast(screen.value.pages)
        screen.update { it.copy(pages = next, undoSteps = history.size, redoSteps = redo.size, selected = emptySet(), picked = null) }
    }

    private fun selectRange(text: String) {
        val pages = screen.value.pages
        when (val result = WorkbenchRange.parse(text, pages.size)) {
            is WorkbenchRange.Result.Pages -> screen.update {
                it.copy(selected = result.indices.map { position -> pages[position].key }.toSet(), rangeText = text, errorKey = null)
            }

            is WorkbenchRange.Result.Invalid -> screen.update { it.copy(rangeText = text, errorKey = result.reasonKey) }
        }
    }

    /** The targets of an order operation, moved within the grid: the other tiles keep their places. */
    private fun reorderTargets(cells: List<WorkbenchCell>, reorder: (List<WorkbenchCell>) -> List<WorkbenchCell>): List<WorkbenchCell> {
        val selected = screen.value.selected
        if (selected.isEmpty()) return reorder(cells)
        val targets = cells.filter { it.key in selected }
        val reordered = reorder(targets).iterator()
        return cells.map { if (it.key in selected) reordered.next() else it }
    }

    /** The grid in the order of its files as they were added, then each file's own page order. Blank pages go last. */
    private fun sortByOrigin(cells: List<WorkbenchCell>): List<WorkbenchCell> {
        val fileOrder = screen.value.files.withIndex().associate { (index, file) -> file.documentId to index }
        return PageOrder.sortedByOrigin(
            cells,
            documentRank = { cell -> cell.documentId?.let { fileOrder[it] } ?: Int.MAX_VALUE },
            pageNumber = { it.pageIndex },
        )
    }

    private fun interleave(cells: List<WorkbenchCell>, first: DocumentId, second: DocumentId, reverseSecond: Boolean): List<WorkbenchCell> {
        val fronts = cells.filter { it.documentId == first }
        val backs = cells.filter { it.documentId == second }
        if (fronts.isEmpty() || backs.isEmpty()) return cells
        val combined = PageOrder.interleave(fronts, backs, reverseSecond)
        val rest = cells.filterNot { it.documentId == first || it.documentId == second }
        return combined + rest
    }

    private fun split(cells: List<WorkbenchCell>, columns: Int, rows: Int, rightToLeft: Boolean): List<WorkbenchCell> {
        if (columns * rows <= 1 || columns !in 1..PageSplits.MAX_PARTS || rows !in 1..PageSplits.MAX_PARTS) return cells
        val selected = screen.value.selected
        val parts = PageSplits.grid(columns, rows, rightToLeft)
        return cells.flatMap { cell ->
            // A part is not cut again: a page already split keeps its part, and an unselected page keeps its place.
            if (cell.part != null || (selected.isNotEmpty() && cell.key !in selected)) {
                listOf(cell)
            } else {
                parts.map { part -> cell.copy(key = nextKey++, part = part) }
            }
        }
    }

    private fun move(cells: List<WorkbenchCell>, key: Long, delta: Int): List<WorkbenchCell> {
        val position = cells.indexOfFirst { it.key == key }
        if (position < 0) return cells
        val target = (position + delta).coerceIn(0, cells.lastIndex)
        if (target == position) return cells
        return cells.toMutableList().apply { add(target, removeAt(position)) }
    }

    /** Puts the picked tile in front of [targetKey]. The tile may come from another file: the grid has one order for all of them. */
    private fun dropBefore(targetKey: Long) {
        val picked = screen.value.picked ?: return
        if (picked == targetKey) {
            screen.update { it.copy(picked = null) }
            return
        }
        edit { cells ->
            val from = cells.indexOfFirst { it.key == picked }
            if (from < 0 || cells.none { it.key == targetKey }) return@edit cells
            val moving = cells[from]
            val rest = cells.toMutableList().apply { removeAt(from) }
            rest.add(rest.indexOfFirst { it.key == targetKey }, moving)
            rest
        }
    }

    private fun rotate(cells: List<WorkbenchCell>, key: Long, quarterTurns: Int): List<WorkbenchCell> =
        cells.map { cell ->
            if (cell.key != key) cell else cell.copy(rotation = PageRotation.turn(cell.rotation, quarterTurns))
        }

    // ---------------------------------------------------------------- classifying and splitting (FR-PDF-011)

    private fun classify(detectSeparators: Boolean) {
        val current = screen.value
        val source = sourceOfTargets(current) ?: return
        val targets = current.targets.filter { it.documentId == source.documentId }
        val pages = targets.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null) }
        viewModelScope.launch {
            tools.classifyPages(source, pages, detectSeparators)
                .onSuccess { kinds ->
                    val byPage = pages.zip(kinds).toMap()
                    screen.update { state ->
                        state.copy(busy = false, kinds = state.kinds + (source.documentId to byPage))
                    }
                }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey) } }
        }
    }

    private fun removeBlankPages() {
        val current = screen.value
        val kinds = pageKindsOf(current) ?: return
        edit { cells -> cells.filterNot { it.documentId != null && kinds[it.pageIndex] == PageKind.BLANK && it.documentId == current.targetDocument() } }
    }

    private fun splitAtBreaks(kind: PageKind, keepSeparator: Boolean) {
        val current = screen.value
        val kinds = pageKindsOf(current) ?: return
        val document = current.targetDocument() ?: return
        val cells = current.targets.filter { it.documentId == document }
        val breakPage = if (kind == PageKind.SEPARATOR && keepSeparator) BreakPage.KEEP_WITH_NEXT else BreakPage.DROP
        val sections = if (cells.any { kinds[it.pageIndex] == kind }) {
            PageSplits.atBreaks(cells, breakPage) { cell -> kinds[cell.pageIndex] == kind }
        } else {
            emptyList()
        }
        if (sections.isEmpty()) {
            screen.update { it.copy(errorKey = REASON_NOTHING_TO_SPLIT) }
            return
        }
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentIds = emptyList()) }
        viewModelScope.launch {
            val made = ArrayList<String>(sections.size)
            for (section in sections) {
                val job = buildJob(current, section.map { WorkbenchPage(it.documentId, it.pageIndex, it.rotation, it.part) })
                    ?: return@launch
                val result = tools.write(job, WorkbenchDestination.NewDocument)
                val outcome = result.getOrNull()
                if (outcome == null) {
                    screen.update { it.copy(busy = false, errorKey = result.errorOrNull()?.messageKey, resultDocumentIds = made) }
                    return@launch
                }
                made += outcome.document.id.value
            }
            screen.update { it.copy(busy = false, resultDocumentIds = made) }
        }
    }

    /** The kind of each page of the one file the targets come from, when they are classified; otherwise an error on the screen. */
    private fun pageKindsOf(current: PageWorkbenchUiState): Map<Int, PageKind>? {
        val document = current.targetDocument()
        if (document == null) {
            screen.update { it.copy(errorKey = REASON_ONE_FILE) }
            return null
        }
        val kinds = current.kinds[document]
        if (kinds == null) {
            screen.update { it.copy(errorKey = REASON_NOT_CLASSIFIED) }
            return null
        }
        return kinds
    }

    // ---------------------------------------------------------------- writing

    private fun run() {
        val current = screen.value
        if (current.busy || current.pages.isEmpty()) return
        val job = buildJob(current, current.pages.map { WorkbenchPage(it.documentId, it.pageIndex, it.rotation, it.part) }) ?: return
        val destination = if (current.replaceInPlace && current.files.size == 1) {
            WorkbenchDestination.Replace(current.files.single().documentId)
        } else {
            WorkbenchDestination.NewDocument
        }
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentId = null) }
        viewModelScope.launch {
            val result = tools.write(job, destination)
            finish(result)
        }
    }

    private fun finish(result: OsResult<WorkbenchOutcome>) {
        result.onSuccess { outcome ->
            screen.update { it.copy(busy = false, resultDocumentId = outcome.document.id.value) }
        }.onFailure { error ->
            screen.update { it.copy(busy = false, errorKey = error.messageKey) }
        }
    }

    private fun rasterize() {
        val current = screen.value
        val source = sourceOfTargets(current) ?: return
        val pages = current.targets.filter { it.documentId == source.documentId }.map { it.pageIndex }.distinct()
        val dpi = current.scan.dpi.toIntOrNull()
        if (dpi == null) {
            screen.update { it.copy(errorKey = REASON_FORM) }
            return
        }
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentId = null) }
        viewModelScope.launch { finish(tools.rasterize(source, pages, dpi, current.scan.deskew, current.scan.ocr)) }
    }

    private fun removeImages() {
        val current = screen.value
        val source = sourceOfTargets(current) ?: return
        val pages = current.targets.filter { it.documentId == source.documentId }.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentId = null) }
        viewModelScope.launch { finish(tools.removeImages(source, pages)) }
    }

    private fun extractImages(output: OutputStream) {
        val current = screen.value
        // The stream the save dialog opened is closed whatever happens; left open, a refusal also left the file it made half-written.
        val source = sourceOfTargets(current)
        if (source == null) {
            runCatching { output.close() }
            return
        }
        val pages = current.targets.filter { it.documentId == source.documentId }.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null, doneCount = null) }
        viewModelScope.launch {
            tools.extractImagesZip(source, pages, output)
                .onSuccess { count -> screen.update { it.copy(busy = false, doneCount = count) } }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey) } }
        }
    }

    /** The one file the targets come from, when they come from exactly one; the scan and image tools need that. */
    private fun sourceOfTargets(current: PageWorkbenchUiState): WorkbenchSource? {
        val document = current.targetDocument()
        if (document == null) {
            screen.update { it.copy(errorKey = REASON_ONE_FILE) }
            return null
        }
        return opened[document]
    }

    /** The job the forms describe for [pages], or null (with an error on the screen) when a form does not read. */
    private fun buildJob(current: PageWorkbenchUiState, pages: List<WorkbenchPage>): WorkbenchJob? {
        val stamps = stampPlan(current.stamps, current.watermarkImage) ?: return fail(REASON_FORM)
        val layout = layoutOf(current.layout) ?: return fail(REASON_FORM)
        // An overlay that is named but cannot be read (its file is not open, or its page is not there) is a form error, not no overlay.
        val overlay = if (current.layout.overlayDocumentId == null) null else overlayOf(current.layout) ?: return fail(REASON_FORM)
        val margins = cropValues(current.crop) ?: return fail(REASON_FORM)
        val crop = if (margins.all { it == 0f }) null else CropInsets(margins[0], margins[1], margins[2], margins[3])
        return WorkbenchJob(
            title = current.files.firstOrNull()?.title?.ifEmpty { null } ?: DEFAULT_TITLE,
            date = LocalDate.now().toString(),
            sources = opened.values.toList(),
            pages = pages,
            layout = layout,
            stamps = stamps,
            overlay = overlay,
            cropInsets = crop,
        )
    }

    /** The four crop margins the form names, left, bottom, right, top; a blank margin is 0. Null when one does not read or is negative. */
    private fun cropValues(form: CropForm): List<Float>? =
        listOf(form.left, form.bottom, form.right, form.top).map { text ->
            if (text.isBlank()) 0f else text.toFloatOrNull()?.takeIf { it >= 0f } ?: return null
        }

    private fun fail(reasonKey: String): WorkbenchJob? {
        screen.update { it.copy(errorKey = reasonKey) }
        return null
    }

    private fun stampPlan(form: StampForm, image: WatermarkImageSource?): StampPlan? {
        val margin = form.marginText.ifBlank { DEFAULT_MARGIN }.toFloatOrNull()?.takeIf { it >= 0f } ?: return null
        val bates = if (form.batesOn) {
            val start = form.batesStart.toLongOrNull() ?: return null
            val digits = form.batesDigits.toIntOrNull() ?: return null
            runCatching { BatesNumbering(form.batesPrefix, start, digits) }.getOrNull() ?: return null
        } else {
            null
        }
        val exhibit = if (form.exhibitOn) {
            val numbering = if (form.exhibitNumbers) ExhibitNumbering.NUMBERS else ExhibitNumbering.LETTERS
            ExhibitStamp(form.exhibitPrefix, numbering)
        } else {
            null
        }
        val lines = buildList {
            if (form.headerText.isNotBlank()) add(StampLine(form.headerText, StampAnchor.TOP_CENTER, marginPt = margin, font = form.font))
            if (form.footerText.isNotBlank()) add(StampLine(form.footerText, StampAnchor.BOTTOM_CENTER, marginPt = margin, font = form.font))
            // A Bates number and an exhibit label are drawn where the tokens name them: bottom right and top right.
            if (bates != null) add(StampLine(BATES_TOKEN, StampAnchor.BOTTOM_RIGHT, marginPt = margin, font = form.font))
            if (exhibit != null) add(StampLine(EXHIBIT_TOKEN, StampAnchor.TOP_RIGHT, marginPt = margin, font = form.font))
        }
        // No watermark named is a plan without one; a watermark named with a number that does not read is a form error.
        val noWatermark = image == null && form.watermarkText.isBlank()
        val watermark = if (noWatermark) null else (watermarkOf(form, image) ?: return null)
        return StampPlan(lines = lines, bates = bates, exhibit = exhibit, watermark = watermark)
    }

    /** The watermark the form names: an image when one is chosen, else the text; null when a number on it does not read. */
    private fun watermarkOf(form: StampForm, image: WatermarkImageSource?): WatermarkMark? {
        if (image != null) {
            val width = form.watermarkImageWidth.toFloatOrNull()?.takeIf { it > 0f } ?: return null
            val opacity = form.watermarkOpacity.toFloatOrNull()?.div(100f)?.coerceIn(0f, 1f) ?: return null
            val angle = form.watermarkAngle.toFloatOrNull() ?: return null
            val piece = PdfPiece.Jpeg(bytes = image.jpeg, widthPx = image.widthPx, heightPx = image.heightPx, components = 3)
            return runCatching {
                WatermarkMark(
                    text = null,
                    image = ImageMark(piece, widthPt = width),
                    rotationDegrees = angle,
                    opacity = opacity,
                    overContent = form.watermarkOverContent,
                    tiled = form.watermarkTiled,
                )
            }.getOrNull()
        }
        val opacity = form.watermarkOpacity.toFloatOrNull()?.div(100f) ?: return null
        val angle = form.watermarkAngle.toFloatOrNull() ?: return null
        return runCatching {
            WatermarkMark(
                text = form.watermarkText,
                image = null,
                rotationDegrees = angle,
                opacity = opacity.coerceIn(0f, 1f),
                overContent = form.watermarkOverContent,
                tiled = form.watermarkTiled,
                font = form.font,
            )
        }.getOrNull()
    }

    /** The layout the form names, or null when a number on it does not read. */
    private fun layoutOf(form: LayoutForm): WorkbenchLayout? = when (form.mode) {
        WorkbenchLayoutMode.PAGES -> WorkbenchLayout.Pages
        WorkbenchLayoutMode.NUP -> {
            val columns = form.columns.toIntOrNull()
            val rows = form.rows.toIntOrNull()
            if (columns == null || rows == null) {
                null
            } else {
                runCatching { WorkbenchLayout.NUp(columns, rows) }.getOrNull()
            }
        }

        WorkbenchLayoutMode.BOOKLET -> {
            val size = if (form.pagesPerSignature.isBlank()) null else form.pagesPerSignature.toIntOrNull()
            if (form.pagesPerSignature.isNotBlank() && size == null) {
                null
            } else {
                runCatching { WorkbenchLayout.Booklet(size) }.getOrNull()
            }
        }
    }

    /** The overlay the form names, or null when its file is not open or its page number does not read or is not in the file. */
    private fun overlayOf(form: LayoutForm): OverlaySpec? {
        val id = form.overlayDocumentId ?: return null
        val source = opened[id] ?: return null
        val page = form.overlayPage.toIntOrNull()?.minus(1) ?: return null
        if (page !in 0 until source.info.pageCount) return null
        return OverlaySpec(documentId = id, pageIndex = page, underneath = form.overlayUnderneath, fit = FitMode.FIT)
    }

    companion object {
        /** The message for a form whose number does not read. */
        const val REASON_FORM = "pdf_workbench_form"

        /** The message for a scan or image tool that needs the pages of one file. */
        const val REASON_ONE_FILE = "pdf_workbench_one_file"

        /** The message for a blank or split step that needs the file's pages classified first. */
        const val REASON_NOT_CLASSIFIED = "pdf_workbench_not_classified"

        /** The message for a split with no break page in the file. */
        const val REASON_NOTHING_TO_SPLIT = "pdf_workbench_nothing_to_split"

        private const val DEFAULT_TITLE = "Workbench"
        private const val DEFAULT_MARGIN = "36"
        private const val BATES_TOKEN = "{bates}"
        private const val EXHIBIT_TOKEN = "{exhibit}"

        /** Reads a tab name from a route, falling back to the order tab for an unknown or missing name. */
        fun tabOf(name: String?): WorkbenchTab = when (name) {
            WORKBENCH_TAB_STAMPS -> WorkbenchTab.STAMPS
            WORKBENCH_TAB_LAYOUT -> WorkbenchTab.LAYOUT
            WORKBENCH_TAB_SCAN -> WorkbenchTab.SCAN
            WORKBENCH_TAB_ORDER -> WorkbenchTab.ORDER
            else -> WorkbenchTab.ORDER
        }
    }
}

/** The one file the targets come from, or null when they come from none or from several. The screen asks it before a save dialog. */
internal fun PageWorkbenchUiState.targetDocument(): DocumentId? {
    val ids = targets.mapNotNull { it.documentId }.distinct()
    return ids.singleOrNull()
}
