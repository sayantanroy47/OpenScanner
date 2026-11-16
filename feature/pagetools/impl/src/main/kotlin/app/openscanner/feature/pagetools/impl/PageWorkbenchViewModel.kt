// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.PageRotation
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.workbench.BatesNumbering
import app.openscanner.core.domain.pdf.workbench.BreakPage
import app.openscanner.core.domain.pdf.workbench.CropInsets
import app.openscanner.core.domain.pdf.workbench.ExhibitNumbering
import app.openscanner.core.domain.pdf.workbench.ExhibitStamp
import app.openscanner.core.domain.pdf.workbench.FitMode
import app.openscanner.core.domain.pdf.workbench.ImageMark
import app.openscanner.core.domain.pdf.workbench.Imposition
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
import app.openscanner.core.domain.pdf.workbench.StampTokens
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
import app.openscanner.core.model.DocumentKind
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.OutputStream
import java.time.LocalDate

/** The four tabs of the workbench: order (FR-PDF-009 to 011), stamps (FR-PDF-006, 013, 014), layout (FR-PDF-015) and scan (FR-PDF-016, 017). */
enum class WorkbenchTab { ORDER, STAMPS, LAYOUT, SCAN }

/** Which layout the output takes. */
enum class WorkbenchLayoutMode { PAGES, NUP, BOOKLET }

/** A PDF in the grid: its id, its title, its page count, and whether its password is still needed. */
data class WorkbenchFile(
    val documentId: DocumentId,
    val title: String,
    val pageCount: Int,
    val locked: Boolean,
    /** The document's cover picture, for the desk. */
    val thumbPath: String? = null,
)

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

/**
 * The words the library titles of written documents carry: the untitled default, and the suffixes of a picture document and of a
 * document without its images. The English here is what the tests and a screen without labels use.
 */
data class WorkbenchLabels(
    val untitled: String = "Workbench",
    val pictures: String = "pictures",
    val withoutImages: String = "without images",
)

/** The stamp fields as the person typed them. Numbers stay text until a run reads them, so a half-typed number does not reset the form. */
data class StampForm(
    val headerText: String = "",
    val footerText: String = "",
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
    val watermarkOverContent: Boolean = true,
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
    /** Counts each time a file is read again after a replacement, so the page pictures are asked for again. */
    val revision: Int = 0,
    /** The kind of each page of each file, once a file's pages have been classified (FR-PDF-011). */
    val kinds: Map<DocumentId, Map<Int, PageKind>> = emptyMap(),
    /** Whether the result replaces the one document the grid holds, rather than making a new document. */
    val replaceInPlace: Boolean = false,
    val undoSteps: Int = 0,
    val redoSteps: Int = 0,
    val busy: Boolean = false,
    /** Pages written so far by the run (or the rasterizing), out of [progressTotal]; both zero until the write has counted them. */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    /** True when the run itself failed: the original is unchanged, and the screen offers Try again. */
    val failedWrite: Boolean = false,
    /** The document a run made, which the screen opens. */
    val resultDocumentId: String? = null,
    /** The documents a split made, when it made more than one. */
    val resultDocumentIds: List<String> = emptyList(),
    /** A message that confirms something that finished, such as the images written. */
    val doneCount: Int? = null,
    /** With [doneCount] after Extract images: how many images could not be decoded and are not in the ZIP. */
    val skippedCount: Int = 0,
    /** The document whose password the grid is waiting for, or null. */
    val pendingUnlock: DocumentId? = null,
    val wrongPassword: Boolean = false,
    /**
     * After "Replace this document": the document and the version the replacement kept of its original, which the snackbar's
     * Undo restores (Milestone R D4). Null otherwise, and once the Undo has been offered.
     */
    val replacedVersion: Pair<DocumentId, String>? = null,
) {
    /** The grid tiles the selection names, or every tile when nothing is selected: what the order and split tools act on. */
    val targets: List<WorkbenchCell> get() = if (selected.isEmpty()) pages else pages.filter { it.key in selected }

    /** Whether anything differs from the start: the grid has an edit to take back, or a form or image has been set. */
    val hasChanges: Boolean
        get() = undoSteps > 0 || stamps != StampForm() || layout != LayoutForm() || crop != CropForm() ||
            scan != ScanForm() || watermarkImage != null || replaceInPlace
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

    /** The picture chosen for a watermark could not be read as an image: the watermark is not set, and the screen says so. */
    data object WatermarkImageUnreadable : PageWorkbenchAction

    /** The words the new documents' titles carry, in the person's language. The screen sends them once. */
    data class SetLabels(val labels: WorkbenchLabels) : PageWorkbenchAction

    /** Writes the grid with its layout, stamps, crop and overlay (FR-PDF-006 to 015). */
    data object Run : PageWorkbenchAction

    /** Stops the run or the picture-making that is writing: cancelled, and nothing is kept from it (A6b-020). */
    data object Stop : PageWorkbenchAction

    /** Makes pictures of the targets, straightened and with a text layer if asked (FR-PDF-016). */
    data object Rasterize : PageWorkbenchAction

    /** Writes the images of the targets into a ZIP on [output], untouched (FR-PDF-017). */
    data class ExtractImages(val output: OutputStream) : PageWorkbenchAction

    /** Writes a new document from the targets with their images taken out (FR-PDF-017: remove images). */
    data object RemoveImages : PageWorkbenchAction

    /** The images were asked for while the targets span several files: says that one file is needed, before any file is made. */
    data object NeedOneFile : PageWorkbenchAction

    /** Throws the unsaved edits away: the grid goes back to the pages the files have, and the forms to their starting values. */
    data object Discard : PageWorkbenchAction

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
    /** The page pictures the strip and the desk show. */
    private val thumbnails: PageThumbnails,
    /** The documents the library picker offers; a scan joins the grid through its PDF copy (A6-017). */
    private val pdfLibrary: PdfLibrary,
) : ViewModel() {
    private val screen = MutableStateFlow(PageWorkbenchUiState())
    val state: StateFlow<PageWorkbenchUiState> = screen.asStateFlow()

    private val opened = HashMap<DocumentId, WorkbenchSource>()
    private val history = ArrayDeque<GridSnapshot>()
    private val redo = ArrayDeque<GridSnapshot>()
    private var nextKey = 0L

    /**
     * The files taken out of the grid, and their open sources, kept until the person commits a run or leaves, so Discard can bring them
     * back as they were (A6-013). Discard is the only thing that reads them; an Undo of the removal brings a file back from its history.
     */
    private val removedFiles = LinkedHashMap<DocumentId, WorkbenchFile>()
    private val removedSources = HashMap<DocumentId, WorkbenchSource>()

    /** Every file the session has opened, in the order they were added, so Discard puts the files back in the order they first had. */
    private val fileOrder = ArrayList<DocumentId>()

    /** Whether the screen's first Start has opened the grid; the screen sends Start again after a rotation. */
    private var started = false

    /** The files being opened now, so a second tap on a file adds it once. */
    private val opening = HashSet<DocumentId>()

    /** The run or picture-making that is writing, so Stop can cancel it. */
    private var writing: Job? = null

    /** The words for the titles the written documents get; the screen sets them once. */
    private var labels = WorkbenchLabels()

    /**
     * One step of the grid's history: its tiles, the files they came from and those files' open sources, as they were.
     * Undo brings back a removed file's chip and source with its pages, so the result can still be written from them.
     */
    private class GridSnapshot(
        val pages: List<WorkbenchCell>,
        val files: List<WorkbenchFile>,
        val sources: Map<DocumentId, WorkbenchSource>,
    )

    init {
        viewModelScope.launchSafely("PageWorkbenchViewModel.init") {
            pdfLibrary.pickable().collect { documents -> screen.update { it.copy(library = documents) } }
        }
    }

    fun onAction(action: PageWorkbenchAction) {
        when (action) {
            is PageWorkbenchAction.Start -> start(action)

            is PageWorkbenchAction.AddFile -> addFile(action.documentId, password = null)

            is PageWorkbenchAction.RemoveFile -> removeFile(action.documentId)

            is PageWorkbenchAction.Unlock -> addFile(action.documentId, action.password)

            is PageWorkbenchAction.MovePage -> edit { move(it, action.key, action.delta) }

            is PageWorkbenchAction.RotatePage -> edit { cells -> rotate(cells, scopeOf(action.key), action.quarterTurns) }

            is PageWorkbenchAction.RemovePage -> edit { cells -> cells.filterNot { it.key in scopeOf(action.key) } }

            is PageWorkbenchAction.ToggleSelect -> screen.update {
                // A message about an earlier choice is out of date once the person picks again, so it goes with the pick.
                it.copy(
                    selected = if (action.key in it.selected) it.selected - action.key else it.selected + action.key,
                    errorKey = null,
                )
            }

            is PageWorkbenchAction.SelectRange -> selectRange(action.text)

            PageWorkbenchAction.ClearSelection -> screen.update { it.copy(selected = emptySet(), rangeText = "") }

            PageWorkbenchAction.Undo -> undo()

            PageWorkbenchAction.Redo -> redoLast()

            is PageWorkbenchAction.PickUp -> screen.update { it.copy(picked = action.key) }

            is PageWorkbenchAction.DropBefore -> dropBefore(action.targetKey)

            PageWorkbenchAction.CancelPick -> screen.update { it.copy(picked = null) }

            PageWorkbenchAction.Reverse -> edit { cells -> reorderTargets(cells) { PageOrder.reversed(it) } }

            PageWorkbenchAction.SortByOrigin -> edit { cells -> reorderTargets(cells) { sortByOrigin(it) } }

            is PageWorkbenchAction.Interleave -> edit { cells -> interleave(cells, action.first, action.second, action.reverseSecond) }

            is PageWorkbenchAction.Split -> edit { cells -> split(cells, action.columns, action.rows, action.rightToLeft) }

            is PageWorkbenchAction.Classify -> classify(action.detectSeparators)

            PageWorkbenchAction.RemoveBlankPages -> removeBlankPages()

            is PageWorkbenchAction.SplitAtBreaks -> splitAtBreaks(action.kind, action.keepSeparator)

            // Changing tab writes nothing: the forms are written on every run, whichever tab is showing (A6-012, A6b-021).
            is PageWorkbenchAction.SetTab -> screen.update { it.copy(tab = action.tab) }

            is PageWorkbenchAction.EditStamps -> screen.update { it.copy(stamps = action.form) }

            is PageWorkbenchAction.EditLayout -> screen.update {
                // The overlay is drawn on the one-page-per-sheet layout only, so leaving that layout drops the overlay.
                val form = if (action.form.mode == WorkbenchLayoutMode.PAGES) {
                    action.form
                } else {
                    action.form.copy(overlayDocumentId = null)
                }
                it.copy(layout = form)
            }

            is PageWorkbenchAction.EditCrop -> screen.update { it.copy(crop = action.form) }

            is PageWorkbenchAction.EditScan -> screen.update { it.copy(scan = action.form) }

            is PageWorkbenchAction.SetWatermarkImage -> screen.update { it.copy(watermarkImage = action.image) }

            is PageWorkbenchAction.SetReplaceInPlace -> screen.update { it.copy(replaceInPlace = action.value) }

            PageWorkbenchAction.WatermarkImageUnreadable -> screen.update { it.copy(errorKey = REASON_IMAGE_UNREADABLE) }

            is PageWorkbenchAction.SetLabels -> labels = action.labels

            PageWorkbenchAction.Run -> run()

            PageWorkbenchAction.Stop -> stop()

            PageWorkbenchAction.Rasterize -> rasterize()

            is PageWorkbenchAction.ExtractImages -> extractImages(action.output)

            PageWorkbenchAction.RemoveImages -> removeImages()

            PageWorkbenchAction.NeedOneFile -> screen.update { it.copy(errorKey = REASON_ONE_FILE) }

            PageWorkbenchAction.Discard -> discard()

            PageWorkbenchAction.DismissMessage -> screen.update {
                it.copy(errorKey = null, resultDocumentId = null, resultDocumentIds = emptyList(), doneCount = null)
            }
        }
    }

    // ---------------------------------------------------------------- the files

    private fun start(action: PageWorkbenchAction.Start) {
        // The screen sends Start again on a rotation and on each recomposition; only the first one opens the grid, so a removed
        // file does not come back and a tab the person chose is not reset.
        if (started) return
        started = true
        action.tab?.let { name -> screen.update { it.copy(tab = tabOf(name)) } }
        val initial = action.initialDocumentId ?: return
        if (screen.value.files.none { it.documentId == initial }) addFile(initial, password = null)
    }

    private fun addFile(documentId: DocumentId, password: String?) {
        if (password == null && screen.value.files.any { it.documentId == documentId }) return
        // Marked before the open starts, so a second tap while the file is opening does not add it twice.
        if (!opening.add(documentId)) return
        viewModelScope.launchSafely("PageWorkbenchViewModel.addFile") {
            try {
                val picked = screen.value.library.firstOrNull { it.id == documentId }
                // A scan keeps pages, not a PDF file: its PDF copy is made, or reused, and the grid takes the pages from that (A6-017).
                val copy = if (picked == null || picked.kind == DocumentKind.PDF) {
                    null
                } else {
                    val made = pdfLibrary.pdfFor(picked)
                    made.getOrNull() ?: run {
                        screen.update { it.copy(errorKey = made.errorOrNull()?.messageKey ?: PdfToolActions.REASON_WRITE) }
                        return@launchSafely
                    }
                }
                val fileId = copy?.id ?: documentId
                if (copy != null && password == null && screen.value.files.any { it.documentId == fileId }) return@launchSafely
                val fileDocument = copy ?: picked
                when (val result = tools.open(fileId, password)) {
                    is WorkbenchOpen.Opened -> {
                        val source = result.source
                        opened[fileId] = source
                        if (fileId !in fileOrder) fileOrder += fileId
                        val title = fileDocument?.title.orEmpty()
                        val file =
                            WorkbenchFile(fileId, title, source.info.pageCount, locked = false, thumbPath = fileDocument?.coverThumbPath)
                        val incoming = (0 until source.info.pageCount).map { index ->
                            cell(fileId, title, index, source.info.pages[index].rotation)
                        }
                        screen.update {
                            it.copy(
                                files = it.files.filterNot { existing -> existing.documentId == fileId } + file,
                                // A file's pages are added once: any pages of it already in the grid are replaced, not doubled.
                                pages = it.pages.filterNot { cell -> cell.documentId == fileId } + incoming,
                                pendingUnlock = null,
                                wrongPassword = false,
                                errorKey = null,
                            )
                        }
                    }

                    WorkbenchOpen.PasswordRequired -> {
                        screen.update { it.copy(pendingUnlock = fileId, wrongPassword = false) }
                    }

                    WorkbenchOpen.WrongPassword -> {
                        screen.update { it.copy(pendingUnlock = fileId, wrongPassword = true) }
                    }

                    is WorkbenchOpen.Failed -> {
                        screen.update { it.copy(errorKey = result.reasonKey) }
                    }
                }
            } finally {
                opening.remove(documentId)
            }
        }
    }

    private fun removeFile(documentId: DocumentId) {
        // A write that is running has taken the grid already: the file is kept, source and pages both, as the result needs them.
        if (screen.value.busy) return
        val file = screen.value.files.firstOrNull { it.documentId == documentId } ?: return
        // The file and its open source are kept until the person commits or leaves, so Discard brings the file back (A6-013).
        removedFiles[documentId] = file
        opened[documentId]?.let { removedSources[documentId] = it }
        // The edit is recorded before the source is let go, so Undo can bring the file back with its pages.
        edit(
            change = { cells -> cells.filterNot { it.documentId == documentId } },
            extra = {
                // The overlay page names a file the grid no longer holds, so it goes with the file.
                val overlay = if (it.layout.overlayDocumentId == documentId) {
                    it.layout.copy(overlayDocumentId = null)
                } else {
                    it.layout
                }
                it.copy(files = it.files.filterNot { file -> file.documentId == documentId }, layout = overlay)
            },
        )
        opened.remove(documentId)
    }

    /** Lets go of the files taken out of the grid: a commit or the end of the session. */
    private fun forgetRemoved() {
        removedFiles.clear()
        removedSources.clear()
    }

    override fun onCleared() {
        forgetRemoved()
        // The screen is gone: the document its pictures kept open is let go (R10b-009).
        thumbnails.release()
        super.onCleared()
    }

    private fun cell(documentId: DocumentId?, title: String, index: Int, rotation: Int): WorkbenchCell =
        WorkbenchCell(key = nextKey++, documentId = documentId, title = title, pageIndex = index, rotation = rotation)

    // ---------------------------------------------------------------- the grid

    // [change] is last so a call can pass it as a trailing lambda: `edit { cells -> ... }`.

    /** Applies [change] to the grid and keeps the old grid for undo; a new change clears the redo steps. The selection is cleared. */
    private fun edit(
        extra: (PageWorkbenchUiState) -> PageWorkbenchUiState = { it },
        change: (List<WorkbenchCell>) -> List<WorkbenchCell>,
    ) {
        val current = screen.value
        // A write that is running has taken its grid already; an edit now would leave the grid on screen unlike the result.
        if (current.busy) return
        val next = change(current.pages)
        if (next == current.pages && extra(current) == current) return
        pushHistory(snapshotOf(current))
        redo.clear()
        screen.update {
            extra(it).copy(
                pages = next,
                undoSteps = history.size,
                redoSteps = 0,
                selected = emptySet(),
                rangeText = "",
                resultDocumentId = null,
                // A result or a count from an earlier run is out of date once the grid has changed, so its card goes too.
                doneCount = null,
                resultDocumentIds = emptyList(),
                picked = null,
                // A message or a failed run is about the grid as it was; the change answers it, so both go.
                errorKey = null,
                failedWrite = false,
            )
        }
    }

    private fun snapshotOf(state: PageWorkbenchUiState): GridSnapshot = GridSnapshot(state.pages, state.files, HashMap(opened))

    private fun undo() {
        if (screen.value.busy) return
        val previous = history.removeLastOrNull() ?: return
        redo.addLast(snapshotOf(screen.value))
        restore(previous)
    }

    private fun redoLast() {
        if (screen.value.busy) return
        val next = redo.removeLastOrNull() ?: return
        pushHistory(snapshotOf(screen.value))
        restore(next)
    }

    /** Keeps one more undo step, letting the oldest go once [MAX_UNDO_STEPS] are held: each step keeps a whole grid and its sources. */
    private fun pushHistory(step: GridSnapshot) {
        if (history.size == MAX_UNDO_STEPS) history.removeFirst()
        history.addLast(step)
    }

    /** Puts a history step back: its tiles, its files and the sources they are written from. */
    private fun restore(step: GridSnapshot) {
        opened.clear()
        opened.putAll(step.sources)
        screen.update {
            it.copy(
                pages = step.pages,
                files = step.files,
                undoSteps = history.size,
                redoSteps = redo.size,
                selected = emptySet(),
                picked = null,
                // A result or a message about the grid as it was is out of date once the grid is put back, as an edit makes it.
                resultDocumentId = null,
                resultDocumentIds = emptyList(),
                doneCount = null,
                errorKey = null,
                failedWrite = false,
            )
        }
    }

    /**
     * Reads [documentId] again after "Replace this document" has written it, or after its replacement is undone. The file is then the
     * grid's own output, so the grid becomes that file's pages, and the history (which describes the file before the change) goes. A file
     * that cannot be opened leaves the grid as it is; the next run then says what it cannot read.
     */
    private suspend fun reloadReplaced(documentId: DocumentId) {
        val source = (tools.open(documentId, password = null) as? WorkbenchOpen.Opened)?.source ?: return
        opened[documentId] = source
        history.clear()
        redo.clear()
        val title = screen.value.files.firstOrNull { it.documentId == documentId }?.title ?: return
        val pages = (0 until source.info.pageCount).map { index ->
            cell(documentId, title, index, source.info.pages[index].rotation)
        }
        screen.update {
            it.copy(
                pages = pages,
                files = it.files.map { file ->
                    if (file.documentId == documentId) file.copy(pageCount = source.info.pageCount) else file
                },
                kinds = it.kinds - documentId,
                undoSteps = 0,
                redoSteps = 0,
                selected = emptySet(),
                rangeText = "",
                picked = null,
                revision = it.revision + 1,
            )
        }
    }

    private fun selectRange(text: String) {
        val pages = screen.value.pages
        // A blank field is no choice at all: the selection and any message about it go, rather than an error on an empty field.
        if (text.isBlank()) {
            screen.update { it.copy(selected = emptySet(), rangeText = text, errorKey = null) }
            return
        }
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

    /**
     * Alternates the chosen pages of the two files (all of them when none is chosen). The alternating pages take the places of the
     * pages they replace, so every other tile stays where it was.
     */
    private fun interleave(
        cells: List<WorkbenchCell>,
        first: DocumentId,
        second: DocumentId,
        reverseSecond: Boolean,
    ): List<WorkbenchCell> {
        val selected = screen.value.selected
        fun inScope(cell: WorkbenchCell): Boolean =
            (cell.documentId == first || cell.documentId == second) && (selected.isEmpty() || cell.key in selected)
        val fronts = cells.filter { it.documentId == first && inScope(it) }
        val backs = cells.filter { it.documentId == second && inScope(it) }
        if (fronts.isEmpty() || backs.isEmpty()) return cells
        val combined = PageOrder.interleave(fronts, backs, reverseSecond).iterator()
        val slots = cells.filter(::inScope).map { it.key }.toSet()
        return cells.map { if (it.key in slots) combined.next() else it }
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

    /**
     * The tiles a one-tile action on [key] acts on: the whole selection when that tile is selected, so Rotate and Remove take every
     * selected page at once (one Undo step, A6-014), and the tile alone otherwise.
     */
    private fun scopeOf(key: Long): Set<Long> {
        val selected = screen.value.selected
        return if (key in selected) selected else setOf(key)
    }

    private fun rotate(cells: List<WorkbenchCell>, keys: Set<Long>, quarterTurns: Int): List<WorkbenchCell> =
        cells.map { cell ->
            if (cell.key !in keys) cell else cell.copy(rotation = PageRotation.turn(cell.rotation, quarterTurns))
        }

    /** The picture of [cell] at [widthPx] wide, or null for a blank page or one whose file cannot be drawn. Call it off the main thread. */
    suspend fun pagePicture(cell: WorkbenchCell, widthPx: Int): String? {
        val documentId = cell.documentId ?: return null
        return thumbnails.picture(documentId, opened[documentId]?.password, cell.pageIndex, widthPx)
    }

    /** The quarter turns [cell] shows beyond the way its file shows the page, which is how its picture is turned on the screen. */
    fun quarterTurnsShown(cell: WorkbenchCell): Int {
        val documentId = cell.documentId ?: return 0
        val fileRotation = opened[documentId]?.info?.pages?.getOrNull(cell.pageIndex)?.rotation ?: 0
        return shownQuarterTurns(cell.rotation, fileRotation)
    }

    // ---------------------------------------------------------------- classifying and splitting (FR-PDF-011)

    private fun classify(detectSeparators: Boolean) {
        val current = screen.value
        if (current.busy) return
        val source = sourceOfTargets(current) ?: return
        val targets = current.targets.filter { it.documentId == source.documentId }
        val pages = targets.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null) }
        viewModelScope.launchSafely("PageWorkbenchViewModel.classify") {
            guarded { tools.classifyPages(source, pages, detectSeparators) }
                .onSuccess { kinds ->
                    val byPage = pages.zip(kinds).toMap()
                    // Only the pages classified now change: the kinds the file already had for its other pages are kept.
                    screen.update { state ->
                        val known = state.kinds[source.documentId].orEmpty()
                        state.copy(busy = false, kinds = state.kinds + (source.documentId to (known + byPage)))
                    }
                }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey) } }
        }
    }

    /** Takes out the blank pages of the chosen pages, or of every page when none is chosen, as the order actions do (A6-015). */
    private fun removeBlankPages() {
        val current = screen.value
        val kinds = pageKindsOf(current) ?: return
        val document = current.targetDocument()
        val chosen = current.targets.map { it.key }.toSet()
        edit { cells ->
            cells.filterNot { cell ->
                cell.key in chosen && cell.documentId != null && cell.documentId == document && kinds[cell.pageIndex] == PageKind.BLANK
            }
        }
    }

    private fun splitAtBreaks(kind: PageKind, keepSeparator: Boolean) {
        val current = screen.value
        if (current.busy) return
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
        // Every section's job is built before the run starts, so a form that does not read leaves the screen idle with its error.
        val jobs = sections.map { section ->
            buildJob(current, section.map { WorkbenchPage(it.documentId, it.pageIndex, it.rotation, it.part) }) ?: return
        }
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentIds = emptyList()) }
        viewModelScope.launchSafely("PageWorkbenchViewModel.splitAtBreaks") {
            val made = ArrayList<String>(sections.size)
            for (job in jobs) {
                val result = writeJob(job, WorkbenchDestination.NewDocument)
                val outcome = result.getOrNull()
                if (outcome == null) {
                    screen.update { it.copy(busy = false, errorKey = result.errorOrNull()?.messageKey, resultDocumentIds = made) }
                    return@launchSafely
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
        screen.update {
            it.copy(
                busy = true,
                errorKey = null,
                resultDocumentId = null,
                failedWrite = false,
                progressDone = 0,
                progressTotal = 0,
            )
        }
        writing = viewModelScope.launchSafely("PageWorkbenchViewModel.run") {
            val result = writeJob(job, destination) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            finish(result)
            // A run that wrote the grid is the commit: the files taken out before it are no longer something Discard brings back.
            if (result.isSuccess) forgetRemoved()
            // "Replace this document" overwrote the file after a snapshot: that version is what the Undo restores (Y1, D4).
            val replaced = (destination as? WorkbenchDestination.Replace)?.documentId
            if (replaced != null && result.isSuccess) {
                // The file now holds the grid's output, so the grid is read from it: a second run must not write from the old pages.
                reloadReplaced(replaced)
                val kept = tools.newestVersionId(replaced)
                if (kept != null) screen.update { it.copy(replacedVersion = replaced to kept) }
            }
        }
    }

    /**
     * Stops the run or the picture-making that is writing. The write is cancelled and the screen says nothing was kept; the grid stays
     * as it was, so the person can change it and run again.
     */
    private fun stop() {
        if (!screen.value.busy) return
        val job = writing ?: return
        writing = null
        job.cancel()
        screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED, failedWrite = false) }
    }

    /**
     * The snackbar's Undo after "Replace this document". A plain suspend call, so it works after the screen has gone. The file is
     * the version again, so the grid is read from it, as it is after a replacement.
     */
    suspend fun undoReplace(documentId: DocumentId, versionId: String): Boolean {
        val restored = tools.restoreVersion(documentId, versionId)
        if (restored) reloadReplaced(documentId)
        return restored
    }

    /** The Undo has been offered; it is not offered again. */
    fun replaceUndoOffered() {
        screen.update { it.copy(replacedVersion = null) }
    }

    /**
     * Writes [job]. A job the domain refuses, such as a booklet of the wrong size, is a failed write with the form
     * message, not a crash.
     */
    private suspend fun writeJob(
        job: WorkbenchJob,
        destination: WorkbenchDestination,
        onProgress: PageProgress? = null,
    ): OsResult<WorkbenchOutcome> = guarded { tools.write(job, destination, onProgress) }

    /**
     * Runs one of the tool's calls. A failure the tool did not report as a result, such as a full disk while a page is
     * written, is a failed result with the write's reason: the screen shows it, not the app closing on the main thread.
     */
    private suspend fun <T> guarded(call: suspend () -> OsResult<T>): OsResult<T> = try {
        call()
    } catch (error: CancellationException) {
        throw error
    } catch (error: IllegalArgumentException) {
        // A value the domain refuses, which slipped past the form checks.
        OsResult.failure(OsError.Failed(REASON_FORM))
    } catch (error: Exception) {
        OsResult.failure(OsError.Failed(REASON_WRITE))
    }

    /**
     * Shows what a run made or why it failed. A failed write keeps its card, with Try again. [writeFailure] is false for the
     * other tools: their failures are only a line, since Try again would run the write instead.
     */
    private fun finish(result: OsResult<WorkbenchOutcome>, writeFailure: Boolean = true) {
        result.onSuccess { outcome ->
            screen.update { it.copy(busy = false, resultDocumentId = outcome.document.id.value, failedWrite = false) }
        }.onFailure { error ->
            screen.update { it.copy(busy = false, errorKey = error.messageKey, failedWrite = writeFailure) }
        }
    }

    /**
     * Throws the edits away (R.2's confirm asks first, and only when [PageWorkbenchUiState.hasChanges]): the grid goes back to the
     * pages each file has, in its own order and turns, and the forms and the watermark image go back to their starting values.
     */
    private fun discard() {
        history.clear()
        redo.clear()
        // Every file the session holds, and each file taken out of the grid, comes back in the order the files were added (A6-013).
        val current = screen.value.files
        val restored = (current + removedFiles.values.filter { gone -> current.none { it.documentId == gone.documentId } })
            .sortedBy { file -> fileOrder.indexOf(file.documentId).takeIf { it >= 0 } ?: Int.MAX_VALUE }
        for (file in restored) {
            if (opened[file.documentId] == null) removedSources[file.documentId]?.let { opened[file.documentId] = it }
        }
        forgetRemoved()
        val originals = restored.flatMap { file ->
            val source = opened[file.documentId]
            (0 until file.pageCount).map { index ->
                cell(file.documentId, file.title, index, source?.info?.pages?.getOrNull(index)?.rotation ?: 0)
            }
        }
        screen.update {
            it.copy(
                pages = originals,
                files = restored,
                undoSteps = 0,
                redoSteps = 0,
                selected = emptySet(),
                rangeText = "",
                picked = null,
                kinds = emptyMap(),
                stamps = StampForm(),
                layout = LayoutForm(),
                crop = CropForm(),
                scan = ScanForm(),
                watermarkImage = null,
                replaceInPlace = false,
                errorKey = null,
                failedWrite = false,
                resultDocumentId = null,
                doneCount = null,
            )
        }
    }

    private fun rasterize() {
        val current = screen.value
        if (current.busy) return
        val source = sourceOfTargets(current) ?: return
        val targets = current.targets.filter { it.documentId == source.documentId }
        val dpi = current.scan.dpi.toIntOrNull()
        if (dpi == null) {
            screen.update { it.copy(errorKey = REASON_FORM) }
            return
        }
        // The picture tool makes each page as the file has it: a turned or split page would come out as the file's own page.
        if (targets.any { it.part != null || it.rotation != source.info.pages[it.pageIndex].rotation }) {
            screen.update { it.copy(errorKey = REASON_GRID_CHANGED) }
            return
        }
        val pages = targets.map { it.pageIndex }.distinct()
        screen.update {
            it.copy(
                busy = true,
                errorKey = null,
                resultDocumentId = null,
                failedWrite = false,
                progressDone = 0,
                progressTotal = 0,
            )
        }
        writing = viewModelScope.launchSafely("PageWorkbenchViewModel.rasterize") {
            val result = guarded {
                tools.rasterize(source, pages, dpi, current.scan.deskew, current.scan.ocr, labels.pictures) { done, total ->
                    screen.update { it.copy(progressDone = done, progressTotal = total) }
                }
            }
            finish(result, writeFailure = false)
        }
    }

    private fun removeImages() {
        val current = screen.value
        if (current.busy) return
        val source = sourceOfTargets(current) ?: return
        // The image tool writes the file as it is on disk, so a grid that has changed from the file is refused, not ignored.
        if (!gridIsFile(current, source)) {
            screen.update { it.copy(errorKey = REASON_GRID_CHANGED) }
            return
        }
        val pages = current.targets.filter { it.documentId == source.documentId }.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null, resultDocumentId = null) }
        viewModelScope.launchSafely("PageWorkbenchViewModel.removeImages") {
            finish(guarded { tools.removeImages(source, pages, labels.withoutImages) }, writeFailure = false)
        }
    }

    /** Whether the grid holds [source]'s pages exactly as the file has them: every page, in order, as the file turns it. */
    private fun gridIsFile(current: PageWorkbenchUiState, source: WorkbenchSource): Boolean {
        val own = current.pages.filter { it.documentId == source.documentId }
        val filePages = source.info.pages
        return own.size == filePages.size && own.withIndex().all { (index, cell) ->
            cell.pageIndex == index && cell.part == null && cell.rotation == filePages[index].rotation
        }
    }

    private fun extractImages(output: OutputStream) {
        val current = screen.value
        // The stream the save dialog opened is closed whatever happens; left open, a refusal also left the file it made half-written.
        val source = if (current.busy) null else sourceOfTargets(current)
        if (source == null) {
            runCatching { output.close() }
            return
        }
        val pages = current.targets.filter { it.documentId == source.documentId }.map { it.pageIndex }.distinct()
        screen.update { it.copy(busy = true, errorKey = null, doneCount = null) }
        viewModelScope.launchSafely("PageWorkbenchViewModel.extractImages") {
            guarded { tools.extractImagesZip(source, pages, output) }
                .onSuccess { result ->
                    screen.update { it.copy(busy = false, doneCount = result.saved, skippedCount = result.skipped) }
                }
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
        // A file whose source is not open (after a removal that was not undone, say) is said so, not skipped without a word.
        return opened[document] ?: run {
            screen.update { it.copy(errorKey = REASON_MISSING) }
            null
        }
    }

    /** The job the forms describe for [pages], or null (with an error on the screen) when a form does not read. */
    private fun buildJob(current: PageWorkbenchUiState, pages: List<WorkbenchPage>): WorkbenchJob? {
        // Every run writes what the person has set, on whichever tab is showing: the stamps and the text watermark, and the image watermark
        // the same way (A6-012). The desk shows the same, so the result is what the desk showed.
        val form = current.stampsApplied()
        val image = current.watermarkImage
        // A token the stamp does not know would be printed as written, so the run is refused until the person fixes it.
        val lines = listOf(form.headerText, form.footerText)
        if (lines.any { StampTokens.unknownTokens(it).isNotEmpty() }) return fail(REASON_UNKNOWN_TOKEN)
        val stamps = stampPlan(form, image) ?: return fail(stampFailureReason(form, image))
        val layout = layoutOf(current.layout) ?: return fail(REASON_FORM)
        // An overlay that is named but cannot be read (its file is not open, or its page is not there) is a form error, not no overlay.
        val overlay = if (current.layout.overlayDocumentId == null) null else overlayOf(current.layout) ?: return fail(REASON_FORM)
        val margins = cropValues(current.crop) ?: return fail(REASON_FORM)
        val crop = if (margins.all { it == 0f }) null else CropInsets(margins[0], margins[1], margins[2], margins[3])
        return WorkbenchJob(
            title = current.files.firstOrNull()?.title?.ifEmpty { null } ?: labels.untitled,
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

    /**
     * The message for a stamp form that does not read. A watermark number sits under Advanced, away from the Run button, so it has its
     * own message that says where to look; any other number gets the general one.
     */
    private fun stampFailureReason(form: StampForm, image: WatermarkImageSource?): String = when {
        (image != null || form.watermarkText.isNotBlank()) && watermarkOf(form, image) == null -> REASON_WATERMARK_FORM
        else -> REASON_FORM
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
            // A prefix too long for the stamp does not read: the run is refused with the form message, not a crash.
            runCatching { ExhibitStamp(form.exhibitPrefix, numbering) }.getOrNull() ?: return null
        } else {
            null
        }
        val lines = buildList {
            if (form.headerText.isNotBlank()) add(StampLine(form.headerText, StampAnchor.TOP_CENTER, marginPt = margin, font = form.font))
            if (form.footerText.isNotBlank()) {
                add(StampLine(form.footerText, StampAnchor.BOTTOM_CENTER, marginPt = margin, font = form.font))
            }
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

    /** The overlay the form names, or null when its file is not open or its page number does not read or is not in the file. */
    private fun overlayOf(form: LayoutForm): OverlaySpec? {
        val id = form.overlayDocumentId ?: return null
        val source = opened[id] ?: return null
        val page = form.overlayPage.toIntOrNull()?.minus(1) ?: return null
        if (page !in 0 until source.info.pageCount) return null
        return OverlaySpec(documentId = id, pageIndex = page, underneath = form.overlayUnderneath, fit = FitMode.FIT)
    }

    companion object {
        /** The most changes that can be undone, so a long session does not keep every grid it ever had. */
        private const val MAX_UNDO_STEPS = 50

        /** The message for a form whose number does not read. */
        const val REASON_FORM = "pdf_workbench_form"

        /** The message for a watermark whose opacity, angle or picture width does not read: it sits under Advanced. */
        const val REASON_WATERMARK_FORM = "pdf_workbench_watermark_form"

        /** The message for a scan or image tool that needs the pages of one file. */
        const val REASON_ONE_FILE = "pdf_workbench_one_file"

        /** The message for a blank or split step that needs the file's pages classified first. */
        const val REASON_NOT_CLASSIFIED = "pdf_workbench_not_classified"

        /** The message for a split with no break page in the file. */
        const val REASON_NOTHING_TO_SPLIT = "pdf_workbench_nothing_to_split"

        /** The message for a header or footer that uses a token the stamps do not have. */
        const val REASON_UNKNOWN_TOKEN = "pdf_workbench_unknown_token"

        /** The message for a watermark picture that is not an image this device can read. */
        const val REASON_IMAGE_UNREADABLE = "pdf_watermark_image_unreadable"

        /** The message for an image or picture tool asked for on a grid whose pages no longer match the file. */
        const val REASON_GRID_CHANGED = "pdf_workbench_grid_changed"

        /** The message for a write that failed without a reason from the tool: a full disk, say. */
        const val REASON_WRITE = "pdf_write_failed"

        /** The message for a document whose file is not open in the workbench. */
        const val REASON_MISSING = "pdf_missing"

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

/** The layout the form names, or null when a number on it does not read or is not a layout (a grid of 0, a bad signature). */
internal fun layoutOf(form: LayoutForm): WorkbenchLayout? = when (form.mode) {
    WorkbenchLayoutMode.PAGES -> {
        WorkbenchLayout.Pages
    }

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

/** The footer the Numbers mode offers the first time it is opened. */
internal const val DEFAULT_FOOTER = "Page {page} of {pages}"

/**
 * The stamps the run and the desk apply: what the person set, whichever tab is showing. The form starts empty, and a footer is written
 * only once the person switches page numbers on (A6b-021), so reordering or halving pages never stamps a "Page N of M" nobody asked for.
 */
internal fun PageWorkbenchUiState.stampsApplied(): StampForm = stamps

/**
 * How many pages the result has: one per grid tile in the one-per-page layout, one per sheet of an N-up layout, and two
 * per folded sheet of a booklet (one for each face). A layout the form does not read counts one per tile; the run refuses it.
 */
internal fun PageWorkbenchUiState.outputPageCount(): Int {
    val count = pages.size
    return when (val layout = layoutOf(this.layout)) {
        is WorkbenchLayout.NUp -> Imposition.nUp(count, layout.columns, layout.rows).size
        is WorkbenchLayout.Booklet -> Imposition.booklet(count, layout.pagesPerSignature).size * FACES_PER_SHEET
        WorkbenchLayout.Pages, null -> count
    }
}

/** A booklet sheet is printed on both faces, and each face is a page of the result. */
private const val FACES_PER_SHEET = 2
