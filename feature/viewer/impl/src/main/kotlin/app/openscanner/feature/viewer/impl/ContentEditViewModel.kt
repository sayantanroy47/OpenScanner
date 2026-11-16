// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfRgb
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the edit screen is in its life: reading the file, asking for its password, ready to edit, or failed. */
enum class ContentEditStatus { LOADING, PASSWORD_REQUIRED, WRONG_PASSWORD, READY, FAILED }

/** What a tap on the page does, and so which part of the page the next change is about (FR-PDF-012). */
enum class ContentEditMode { ADD_TEXT, EDIT_TEXT, ADD_IMAGE, REPLACE_IMAGE, REDACT }

/**
 * A change waiting to be saved. It holds the text, the box or the picture, and no font: the font's bytes come in when the change is
 * saved, so a change that is never saved costs nothing to keep.
 */
sealed interface PendingEdit {
    val pageIndex: Int

    /** New text starting at ([x], [y]) on the baseline. */
    data class AddText(override val pageIndex: Int, val text: String, val sizePt: Float, val x: Float, val y: Float) : PendingEdit

    /** [text] replaces the glyphs of [line]; the new text starts at ([x], [y]). */
    data class ReplaceRun(override val pageIndex: Int, val line: PdfTextLine, val text: String, val x: Float, val y: Float) : PendingEdit

    /** A picture placed in the box ([x], [y], [width], [height]). */
    data class AddImage(
        override val pageIndex: Int,
        val image: PdfImage,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
    ) : PendingEdit

    /** The picture the page draws as [resourceName] is replaced by [image]. */
    data class ReplaceImage(override val pageIndex: Int, val resourceName: String, val image: PdfImage) : PendingEdit

    /**
     * What is under the box ([left], [top]) to ([right], [bottom]), in page points, is removed for good when the change is saved: the text,
     * the pictures and the lines (A4b-014). The box is shown black until then.
     */
    data class Redact(override val pageIndex: Int, val left: Float, val top: Float, val right: Float, val bottom: Float) : PendingEdit
}

/** What the edit screen shows. [page] is the page drawn; [lines] and [images] are its text and pictures, with their boxes. */
data class ContentEditUiState(
    val title: String = "",
    val status: ContentEditStatus = ContentEditStatus.LOADING,
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val pageWidthPt: Float = 0f,
    val pageHeightPt: Float = 0f,
    val page: RenderedTile? = null,
    val lines: List<PdfTextLine> = emptyList(),
    val images: List<PdfImageInfo> = emptyList(),
    val mode: ContentEditMode = ContentEditMode.ADD_TEXT,
    /** True while a page is being read, so the page switcher does not take a second step from a page that is not yet shown. */
    val pageLoading: Boolean = false,
    /** The line of [lines] the edit is about, in edit-text mode. */
    val selectedLine: Int? = null,
    /** The resource name of the picture the replacement is for, in replace-picture mode. */
    val selectedImage: String? = null,
    /** Where the next text or picture goes, in page points, from the last tap. */
    val placeX: Float? = null,
    val placeY: Float? = null,
    val draftText: String = "",
    val draftSizePt: Float = ContentEditViewModel.DEFAULT_TEXT_PT,
    val queued: List<PendingEdit> = emptyList(),
    val busy: Boolean = false,
    /** True once the queued changes were saved; a new change clears it. */
    val applied: Boolean = false,
    /** True when the last save can be undone: its version was kept. */
    val canUndo: Boolean = false,
    val errorKey: String? = null,
    /** The character the font has no glyph for, when a save stopped at it. */
    val missingGlyph: String? = null,
    /** Pictures and redactions that were queued when the editor last closed and could not be kept: they are not in [queued]. 0 when none. */
    val restoredNotKept: Int = 0,
) {
    /**
     * True when typed text waits that is not in [queued] yet: new text with its place chosen, or a selected line whose text was changed.
     * It is a change like a queued one: Save takes it in, and leaving asks first (DT5-A5-03).
     */
    val hasDraft: Boolean
        get() = draftText.isNotBlank() && when (mode) {
            ContentEditMode.ADD_TEXT -> placeX != null && placeY != null
            ContentEditMode.EDIT_TEXT -> selectedLine?.let { lines.getOrNull(it) }?.let { draftText.trim() != it.text.trim() } == true
            ContentEditMode.ADD_IMAGE, ContentEditMode.REPLACE_IMAGE, ContentEditMode.REDACT -> false
        }

    /** The changes leaving would drop: the queued ones and a waiting draft. */
    val unsavedCount: Int get() = queued.size + if (hasDraft) 1 else 0
}

sealed interface ContentEditAction {
    data class Unlock(val password: String) : ContentEditAction

    data class ShowPage(val pageIndex: Int) : ContentEditAction

    /** A tap on the page, in page points from its top-left corner. */
    data class Tap(val x: Float, val y: Float) : ContentEditAction

    data class SetMode(val mode: ContentEditMode) : ContentEditAction

    data class SetDraftText(val text: String) : ContentEditAction

    data class SetDraftSize(val sizePt: Float) : ContentEditAction

    /** Queues the typed text: new text at the tapped point, or the replacement of the selected line. */
    data object QueueText : ContentEditAction

    /** A picture was chosen and decoded; it is placed at the tapped point, or replaces the selected picture. */
    data class PickImage(val image: PdfImage) : ContentEditAction

    /** The chosen file could not be read as a picture. */
    data object PictureUnreadable : ContentEditAction

    data class RemoveQueued(val index: Int) : ContentEditAction

    /** A box dragged over the page in redact mode, in page points from the top-left corner (A4b-014). */
    data class DrawRedaction(val left: Float, val top: Float, val right: Float, val bottom: Float) : ContentEditAction

    /** The page is asked for again at [pixelsPerPoint] when a zoomed page needs more pixels than its picture has (see [sharpen]). */
    data class Sharpen(val pixelsPerPoint: Float) : ContentEditAction

    /** Saves every queued change, with [fontBytes] as the font the new text is drawn in. */
    class Save(val fontBytes: ByteArray) : ContentEditAction

    /** Puts the file back as it was before the last save. */
    data object Undo : ContentEditAction

    data object DismissMessage : ContentEditAction
}

/**
 * The content editor of the viewer (phase 5.5, FR-PDF-012): one page at a time, the person taps a line of text or a picture, or taps
 * where something new goes, and queues the change. Saving applies every queued change to the file in one batch, after a version of the
 * file is kept, so an undo puts it back.
 *
 * It opens its own reading copy of the document through the engine, the same way the viewer's tools do, and reopens it after a save
 * so the page drawn is the one saved. Changes are made only through [PdfToolApi], which keeps the version and checks every edit.
 */
@AssistedInject
class ContentEditViewModel(
    @Assisted private val documentId: DocumentId,
    private val library: ViewerLibrary,
    private val tools: PdfToolApi,
    private val engine: PdfEngine,
    /** Keeps the text edits waiting to be saved, so that a process killed in the editor does not lose them (R07a-011). */
    private val recovery: AnnotationRecovery,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ContentEditViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ContentEditViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("ContentEditViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): ContentEditViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** The scale the page is drawn at, in pixels per point: about 144 dpi, sharp on a phone at fit-to-width. */
        const val PAGE_SCALE: Float = 2f

        /**
         * The longest side of the page's picture, in pixels. A large-format page drawn at [PAGE_SCALE] is a bitmap too big for the heap,
         * and its byte count does not fit an Int; past this edge the page is drawn at a smaller scale, which still reads on a screen.
         */
        const val MAX_PAGE_EDGE_PX: Float = 2048f

        /**
         * The longest side of a page drawn again for a zoom. Larger than [MAX_PAGE_EDGE_PX] so a zoomed page is sharp, and still bounded:
         * a page drawn at 5x without this cap would take far more memory than the phone has to spare.
         */
        const val MAX_ZOOM_EDGE_PX: Float = 3000f

        /** A page is drawn again for a zoom only when the picture has less than this many times the pixels the zoom needs. */
        const val SHARPEN_STEP: Float = 1.2f

        /** The text size a new text starts at, and the range the size control allows, in points. */
        const val DEFAULT_TEXT_PT: Float = 12f
        const val MIN_TEXT_PT: Float = 4f
        const val MAX_TEXT_PT: Float = 144f

        /** The width a new picture starts at, in points; its height follows the picture's shape. */
        const val PICTURE_WIDTH_PT: Float = 200f

        /** Where the baseline of a replaced line sits, as a share of its size, below its top. */
        const val BASELINE_RATIO: Float = 0.8f

        const val REASON_NO_POINT: String = "content_edit_error_no_point"
        /** The smallest side, in points, a redaction box can have: a sliver of a drag is not a box to remove (A4b-014). */
        const val MIN_REDACTION_PT: Float = 2f

        const val REASON_EMPTY_TEXT: String = "content_edit_error_empty_text"
        const val REASON_NO_TARGET: String = "content_edit_error_no_target"
        const val REASON_NO_ROOM: String = "content_edit_error_no_room"
        const val REASON_PICTURE: String = "content_edit_error_picture"

        /** The first line of a kept queue: the number of pictures and redactions in it, which are not kept as text. */
        const val NOT_KEPT_HEADER: String = "notKept\t"

        /** The extras the screen passes to the factory: the document it edits. */
        fun documentIdExtras(documentId: DocumentId): CreationExtras =
            MutableCreationExtras().apply { set(DOCUMENT_ID, documentId) }

        /** A text size as the screen may set it: inside the range the writer draws. */
        fun clampTextSize(sizePt: Float): Float = sizePt.coerceIn(MIN_TEXT_PT, MAX_TEXT_PT)

        /** Whether a line has a box and a size an edit can replace: an empty box cannot be redacted and written in. */
        fun hasRoom(line: PdfTextLine): Boolean = line.right > line.left && line.bottom > line.top && line.sizePt > 0f

        /**
         * The box a picture is placed in on a page of [pageWidth] by [pageHeight] points: [PICTURE_WIDTH_PT] wide, or narrower and
         * shorter when the page is too small for that, keeping the picture's [aspect] (width over height).
         */
        fun pictureBox(aspect: Float, pageWidth: Float, pageHeight: Float): Pair<Float, Float> {
            val safeAspect = if (aspect > 0f && aspect.isFinite()) aspect else 1f
            var width = minOf(PICTURE_WIDTH_PT, max(pageWidth, 1f))
            var height = width / safeAspect
            if (height > pageHeight && pageHeight > 0f) {
                height = pageHeight
                width = height * safeAspect
            }
            return width to max(height, 1f)
        }
    }

    private val screen = MutableStateFlow(ContentEditUiState())
    val state: StateFlow<ContentEditUiState> = screen.asStateFlow()

    private var document: PdfDocument? = null
    private var password: String? = null
    private var pictures: List<PdfImageInfo> = emptyList()

    /** The file the editor works on, read for its version when the queue is kept. Null until the file is found. */
    private var sourceFile: File? = null

    /** The version the last save kept, which an undo restores. */
    private var snapshotId: String? = null

    init {
        open(password = null)
    }

    override fun onCleared() {
        val closing = document
        document = null
        if (closing != null) viewModelScope.launch(NonCancellable) { closing.close() }
        super.onCleared()
    }

    fun onAction(action: ContentEditAction) {
        when (action) {
            is ContentEditAction.Unlock -> {
                open(action.password)
            }

            is ContentEditAction.ShowPage -> {
                screen.update { it.copy(pageLoading = true) }
                viewModelScope.launch {
                    try {
                        loadPage(action.pageIndex)
                    } finally {
                        screen.update { it.copy(pageLoading = false) }
                    }
                }
            }

            is ContentEditAction.Tap -> {
                tap(action.x, action.y)
            }

            is ContentEditAction.SetMode -> {
                setMode(action.mode)
            }

            is ContentEditAction.SetDraftText -> {
                screen.update { it.copy(draftText = action.text) }
            }

            is ContentEditAction.SetDraftSize -> {
                screen.update { it.copy(draftSizePt = clampTextSize(action.sizePt)) }
            }

            ContentEditAction.QueueText -> {
                queueText()
            }

            is ContentEditAction.PickImage -> {
                pickImage(action.image)
            }

            ContentEditAction.PictureUnreadable -> {
                reject(REASON_PICTURE)
            }

            is ContentEditAction.RemoveQueued -> {
                screen.update { s ->
                    s.copy(queued = s.queued.filterIndexed { index, _ -> index != action.index })
                }
                keepQueue(screen.value.queued)
            }

            is ContentEditAction.DrawRedaction -> {
                drawRedaction(action)
            }

            is ContentEditAction.Sharpen -> {
                sharpen(action.pixelsPerPoint)
            }

            is ContentEditAction.Save -> {
                save(action.fontBytes)
            }

            ContentEditAction.Undo -> {
                undo()
            }

            ContentEditAction.DismissMessage -> {
                screen.update { it.copy(errorKey = null, missingGlyph = null, restoredNotKept = 0) }
            }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = ContentEditStatus.LOADING, errorKey = null) }
        viewModelScope.launch {
            val file = library.pdfFile(documentId)
            if (file == null) {
                fail(missingReason())
                return@launch
            }
            sourceFile = file
            when (val inspected = tools.inspect(documentId, password)) {
                PdfOpenResult.PasswordRequired -> {
                    screen.update { it.copy(status = ContentEditStatus.PASSWORD_REQUIRED) }
                }

                PdfOpenResult.WrongPassword -> {
                    screen.update { it.copy(status = ContentEditStatus.WRONG_PASSWORD) }
                }

                is PdfOpenResult.Unreadable -> {
                    fail(inspected.reasonKey)
                }

                is PdfOpenResult.Opened -> {
                    this@ContentEditViewModel.password = password
                    val opened = openReader(file) ?: return@launch fail(PdfToolActions.REASON_UNREADABLE)
                    document = opened
                    pictures = pictureList()
                    screen.update {
                        it.copy(
                            title = library.title(documentId).orEmpty(),
                            status = ContentEditStatus.READY,
                            pageCount = opened.pageCount,
                        )
                    }
                    restoreQueue(file)
                    loadPage(0)
                }
            }
        }
    }

    /**
     * Reopens the reading copy after the file changed, so the page drawn is the saved one. Null when it is open again; otherwise the
     * reason the file cannot be read, which says whether it is missing (a scan that has no PDF copy yet, or a deleted file) or unreadable
     * (R07a-012). The reading copy then stays as it was.
     */
    private suspend fun reopen(): String? {
        val file = library.pdfFile(documentId) ?: return missingReason()
        val fresh = openReader(file) ?: return PdfToolActions.REASON_UNREADABLE
        val old = document
        document = fresh
        old?.close()
        pictures = pictureList()
        screen.update { it.copy(pageCount = fresh.pageCount) }
        return null
    }

    private suspend fun openReader(file: File): PdfDocument? = try {
        engine.open(PdfSource.FilePath(file), password)
    } catch (failure: PdfOpenException) {
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        // The reader stopping while it opens is a file that cannot be read here, not a crash of the editor.
        null
    }

    /** The pictures of every page, read once per open. A file whose pictures cannot be read still edits its text. */
    private suspend fun pictureList(): List<PdfImageInfo> = when (val read = tools.images(documentId, password)) {
        is PdfReadResult.Read -> read.value
        else -> emptyList()
    }

    /**
     * Draws the shown page again at [pixelsPerPoint] when a zoomed page needs more pixels than its picture has, so the zoom is not a blur.
     * The longest side is capped at [MAX_ZOOM_EDGE_PX]. The picture on the screen stays until the sharper one is made, and a picture that
     * fails to draw, or a page that changed in the meantime, leaves the screen as it was.
     */
    private fun sharpen(pixelsPerPoint: Float) {
        val shown = screen.value
        val reader = document ?: return
        val tile = shown.page ?: return
        val index = shown.pageIndex
        val longEdgePt = max(shown.pageWidthPt, shown.pageHeightPt)
        if (shown.pageWidthPt <= 0f || longEdgePt <= 0f) return
        val scale = min(pixelsPerPoint, MAX_ZOOM_EDGE_PX / longEdgePt)
        // A picture only a little smaller than the zoom needs is not drawn again: that costs a render for no visible change.
        if (scale < (tile.width / shown.pageWidthPt) * SHARPEN_STEP) return
        viewModelScope.launch {
            val width = (shown.pageWidthPt * scale).roundToInt().coerceAtLeast(1)
            val height = (shown.pageHeightPt * scale).roundToInt().coerceAtLeast(1)
            val sharper = try {
                reader.renderTile(TileRequest(page = index, scale = scale, left = 0, top = 0, width = width, height = height))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                null
            } ?: return@launch
            screen.update { now -> if (now.pageIndex == index && now.page === tile) now.copy(page = sharper) else now }
        }
    }

    private suspend fun loadPage(index: Int) {
        val reader = document ?: return
        if (index !in 0 until reader.pageCount) return
        // A page whose size cannot be read is reported, not allowed to end the editor (A7a-003).
        val size = try {
            reader.pageSize(index)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            reject(PdfToolActions.REASON_UNREADABLE)
            return
        }
        val scale = min(PAGE_SCALE, MAX_PAGE_EDGE_PX / max(max(size.width, size.height), 1f))
        val width = (size.width * scale).roundToInt().coerceAtLeast(1)
        val height = (size.height * scale).roundToInt().coerceAtLeast(1)
        // A page that cannot be drawn is shown without its picture, and the person is told so: its text can still be edited.
        val tile = try {
            reader.renderTile(TileRequest(page = index, scale = scale, left = 0, top = 0, width = width, height = height))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            null
        }
        val lines = when (val read = tools.textLines(documentId, password, index)) {
            is PdfReadResult.Read -> {
                read.value
            }

            is PdfReadResult.Unreadable -> {
                screen.update { it.copy(errorKey = read.reasonKey) }
                emptyList()
            }

            else -> {
                emptyList()
            }
        }
        screen.update {
            it.copy(
                pageIndex = index,
                pageWidthPt = size.width,
                pageHeightPt = size.height,
                page = tile,
                lines = lines,
                images = pictures.filter { image -> image.pageIndex == index },
                selectedLine = null,
                selectedImage = null,
                placeX = null,
                placeY = null,
                errorKey = if (tile == null) PdfToolActions.REASON_UNREADABLE else it.errorKey,
            )
        }
    }

    private fun tap(x: Float, y: Float) {
        screen.update { s ->
            when (s.mode) {
                ContentEditMode.EDIT_TEXT -> {
                    val index = s.lines.indexOfFirst { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom }
                    if (index < 0) {
                        s.copy(selectedLine = null, draftText = "", errorKey = null)
                    } else {
                        s.copy(selectedLine = index, draftText = s.lines[index].text, errorKey = null)
                    }
                }

                ContentEditMode.REPLACE_IMAGE -> {
                    s.copy(
                        selectedImage = s.images.firstOrNull { it.contains(x, y) }?.resourceName,
                        errorKey = null,
                    )
                }

                ContentEditMode.ADD_TEXT, ContentEditMode.ADD_IMAGE -> {
                    s.copy(placeX = x, placeY = y, errorKey = null)
                }

                // A redaction is a box, dragged; a tap on its own marks nothing.
                ContentEditMode.REDACT -> {
                    s
                }
            }
        }
    }

    private fun setMode(mode: ContentEditMode) {
        screen.update {
            it.copy(mode = mode, selectedLine = null, selectedImage = null, placeX = null, placeY = null, draftText = "", errorKey = null)
        }
    }

    /**
     * Queues the box dragged over the page as a redaction, clamped to the page. A box with no area (a tap, a sliver) is not queued. The
     * change is only made when the queue is saved, and the screen asks the person to confirm it first.
     */
    private fun drawRedaction(action: ContentEditAction.DrawRedaction) {
        val s = screen.value
        if (s.status != ContentEditStatus.READY || s.busy || s.mode != ContentEditMode.REDACT) return
        val left = action.left.coerceIn(0f, s.pageWidthPt)
        val top = action.top.coerceIn(0f, s.pageHeightPt)
        val right = action.right.coerceIn(0f, s.pageWidthPt)
        val bottom = action.bottom.coerceIn(0f, s.pageHeightPt)
        if (right - left < MIN_REDACTION_PT || bottom - top < MIN_REDACTION_PT) return
        queue(PendingEdit.Redact(s.pageIndex, left, top, right, bottom))
    }

    private fun queueText() {
        val s = screen.value
        if (s.status != ContentEditStatus.READY || s.busy) return
        val text = s.draftText.trim()
        if (text.isEmpty()) {
            reject(REASON_EMPTY_TEXT)
            return
        }
        val edit = when (s.mode) {
            ContentEditMode.ADD_TEXT -> {
                val x = s.placeX
                val y = s.placeY
                if (x == null || y == null) {
                    reject(REASON_NO_POINT)
                    return
                }
                PendingEdit.AddText(s.pageIndex, text, s.draftSizePt, x, y)
            }

            ContentEditMode.EDIT_TEXT -> {
                val line = s.selectedLine?.let { s.lines.getOrNull(it) }
                if (line == null) {
                    reject(REASON_NO_TARGET)
                    return
                }
                if (!hasRoom(line)) {
                    reject(REASON_NO_ROOM)
                    return
                }
                PendingEdit.ReplaceRun(s.pageIndex, line, text, line.left, line.top + line.sizePt * BASELINE_RATIO)
            }

            // A redaction is queued by dragging a box (DrawRedaction), never by text.
            ContentEditMode.REDACT -> {
                return
            }

            ContentEditMode.ADD_IMAGE, ContentEditMode.REPLACE_IMAGE -> {
                reject(REASON_NO_TARGET)
                return
            }
        }
        queue(edit)
        screen.update { it.copy(draftText = "", placeX = null, placeY = null, selectedLine = null) }
    }

    private fun pickImage(image: PdfImage) {
        val s = screen.value
        if (s.status != ContentEditStatus.READY || s.busy) return
        when (s.mode) {
            ContentEditMode.ADD_IMAGE -> {
                val (width, height) = pictureBox(image.aspect, s.pageWidthPt, s.pageHeightPt)
                val x = (s.placeX ?: ((s.pageWidthPt - width) / 2f)).coerceIn(0f, max(0f, s.pageWidthPt - width))
                val y = (s.placeY ?: ((s.pageHeightPt - height) / 2f)).coerceIn(0f, max(0f, s.pageHeightPt - height))
                queue(PendingEdit.AddImage(s.pageIndex, image, x, y, width, height))
                screen.update { it.copy(placeX = null, placeY = null) }
            }

            ContentEditMode.REPLACE_IMAGE -> {
                val name = s.selectedImage
                if (name == null) {
                    reject(REASON_NO_TARGET)
                    return
                }
                queue(PendingEdit.ReplaceImage(s.pageIndex, name, image))
                screen.update { it.copy(selectedImage = null) }
            }

            ContentEditMode.ADD_TEXT, ContentEditMode.EDIT_TEXT, ContentEditMode.REDACT -> {
                Unit
            }
        }
    }

    private fun queue(edit: PendingEdit) {
        screen.update { it.copy(queued = it.queued + edit, applied = false, errorKey = null, missingGlyph = null) }
        keepQueue(screen.value.queued)
    }

    private fun save(fontBytes: ByteArray) {
        // Typed text that was not added to the changes yet is saved with them: Save used to stay off with only a draft, and the text
        // the person typed was lost (DT5-A5-03). A draft that cannot be queued says why and nothing is saved.
        if (screen.value.hasDraft && !screen.value.busy && screen.value.status == ContentEditStatus.READY) {
            queueText()
            if (screen.value.hasDraft) return
        }
        val s = screen.value
        if (s.busy || s.status != ContentEditStatus.READY || s.queued.isEmpty()) return
        val edits: List<PdfContentEdit> = s.queued.map { it.toEdit(fontBytes) }
        screen.update { it.copy(busy = true, errorKey = null, missingGlyph = null) }
        viewModelScope.launch {
            val outcome = tools.editContent(documentId, password, edits)
            when (val result = outcome.result) {
                is PdfContentResult.Saved -> {
                    // The version kept before the write is what an undo puts back, so it is remembered here, not only checked.
                    snapshotId = outcome.snapshotId
                    val failure = reopen()
                    screen.update {
                        it.copy(
                            busy = false,
                            applied = true,
                            canUndo = outcome.snapshotId != null,
                            queued = emptyList(),
                            restoredNotKept = 0,
                            errorKey = failure,
                        )
                    }
                    // The saved edits are in the file now, so the kept copy of the queue is no longer needed.
                    keepQueue(emptyList())
                    loadPage(screen.value.pageIndex)
                }

                is PdfContentResult.MissingGlyph -> {
                    screen.update {
                        it.copy(busy = false, missingGlyph = result.character)
                    }
                }

                is PdfContentResult.Failed -> {
                    screen.update {
                        it.copy(busy = false, errorKey = result.reasonKey)
                    }
                }
            }
        }
    }

    private fun undo() {
        val version = snapshotId ?: return
        if (screen.value.busy) return
        screen.update { it.copy(busy = true, errorKey = null) }
        viewModelScope.launch {
            val error = tools.restoreVersion(documentId, version).errorOrNull()
            if (error != null) {
                screen.update { it.copy(busy = false, errorKey = error.messageKey) }
                return@launch
            }
            snapshotId = null
            val failure = reopen()
            screen.update {
                it.copy(busy = false, applied = false, canUndo = false, errorKey = failure)
            }
            loadPage(screen.value.pageIndex)
        }
    }

    /**
     * Why a document has no PDF file to edit. A scan has none until its PDF copy is made, so it is told that it needs the copy
     * (the same reason the PDF tools give, which sends the person to the copy step), not that its file is missing (A4c-013).
     */
    private suspend fun missingReason(): String =
        if (library.document(documentId)?.kind == DocumentKind.SCAN) PdfToolActions.REASON_NEEDS_COPY else PdfToolActions.REASON_MISSING

    /** The key the queue is kept under: its own, so it is not the viewer's kept annotations of the same document. */
    private fun queueKey(): String = "${documentId.value}-content-edit"

    /**
     * Keeps the text edits of [queued] against the file as it is now, so they come back if the process is killed before a save. A
     * picture or a redaction cannot be kept as text: it is counted, and the person is told on return that it is not in the queue. An empty
     * queue keeps nothing and forgets any kept copy.
     */
    private fun keepQueue(queued: List<PendingEdit>) {
        val file = sourceFile ?: return
        var notKept = 0
        val lines = ArrayList<String>()
        for (edit in queued) {
            val line = QueueCopy.textLine(edit)
            if (line == null) notKept++ else lines += line
        }
        if (lines.isEmpty() && notKept == 0) {
            recovery.delete(queueKey())
        } else {
            recovery.write(queueKey(), fileVersionOf(file), (listOf("$NOT_KEPT_HEADER$notKept") + lines).joinToString("\n"))
        }
    }

    /**
     * Puts back the queue kept for the file as it is now, when there is one, and says how many of its pictures and redactions could not
     * come back. A copy made against an earlier version of the file is not put back.
     */
    private fun restoreQueue(file: File) {
        val copy = recovery.read(queueKey(), fileVersionOf(file)) ?: return
        val lines = copy.lines()
        val header = lines.firstOrNull().orEmpty()
        val counted = header.removePrefix(NOT_KEPT_HEADER).toIntOrNull()
        val edits = lines.drop(1).mapNotNull { QueueCopy.parse(it) }
        val notKept = (counted ?: 0) + (lines.size - 1 - edits.size)
        if (edits.isEmpty() && notKept == 0) return
        screen.update { it.copy(queued = edits, restoredNotKept = notKept) }
    }

    private fun fail(reasonKey: String) {
        screen.update { it.copy(status = ContentEditStatus.FAILED, errorKey = reasonKey) }
    }

    private fun reject(reasonKey: String) {
        screen.update { it.copy(errorKey = reasonKey) }
    }
}

/**
 * The text edits of a queue as the recovery store keeps them: one tab-separated line each, the text URL-encoded so no line break or tab
 * can be inside a field. A picture or a redaction has no line; it is counted instead (R07a-011).
 */
internal object QueueCopy {
    /** [edit] as a line, or null for an edit that is not text. */
    fun textLine(edit: PendingEdit): String? = when (edit) {
        is PendingEdit.AddText -> listOf(
            "text",
            edit.pageIndex.toString(),
            edit.sizePt.toString(),
            edit.x.toString(),
            edit.y.toString(),
            encode(edit.text),
        ).joinToString("\t")

        is PendingEdit.ReplaceRun -> listOf(
            "run",
            edit.pageIndex.toString(),
            edit.x.toString(),
            edit.y.toString(),
            encode(edit.line.text),
            edit.line.left.toString(),
            edit.line.top.toString(),
            edit.line.right.toString(),
            edit.line.bottom.toString(),
            edit.line.sizePt.toString(),
            encode(edit.text),
        ).joinToString("\t")

        is PendingEdit.AddImage, is PendingEdit.ReplaceImage, is PendingEdit.Redact -> null
    }

    /** The edit [line] was written from, or null when the line is not one this app wrote. */
    fun parse(line: String): PendingEdit? {
        val f = line.split('\t')
        return try {
            when (f.firstOrNull()) {
                "text" -> PendingEdit.AddText(
                    pageIndex = f[1].toInt(),
                    text = decode(f[5]),
                    sizePt = f[2].toFloat(),
                    x = f[3].toFloat(),
                    y = f[4].toFloat(),
                )

                "run" -> PendingEdit.ReplaceRun(
                    pageIndex = f[1].toInt(),
                    line = PdfTextLine(
                        text = decode(f[4]),
                        left = f[5].toFloat(),
                        top = f[6].toFloat(),
                        right = f[7].toFloat(),
                        bottom = f[8].toFloat(),
                        sizePt = f[9].toFloat(),
                    ),
                    text = decode(f[10]),
                    x = f[2].toFloat(),
                    y = f[3].toFloat(),
                )

                else -> null
            }
        } catch (damaged: RuntimeException) {
            null
        }
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8.name())

    private fun decode(text: String): String = URLDecoder.decode(text, Charsets.UTF_8.name())
}

/** The engine edit a queued change becomes, with the font the new text is drawn in. */
internal fun PendingEdit.toEdit(fontBytes: ByteArray): PdfContentEdit = when (this) {
    is PendingEdit.Redact -> {
        PdfContentEdit.Redact(pageIndex = pageIndex, left = left, top = top, right = right, bottom = bottom)
    }

    is PendingEdit.AddText -> {
        PdfContentEdit.AddText(
            pageIndex = pageIndex,
            text = text,
            fontBytes = fontBytes,
            sizePt = sizePt,
            color = PdfRgb.BLACK,
            x = x,
            y = y,
        )
    }

    is PendingEdit.ReplaceRun -> {
        PdfContentEdit.ReplaceTextRun(
            pageIndex = pageIndex,
            left = line.left,
            top = line.top,
            right = line.right,
            bottom = line.bottom,
            text = text,
            fontBytes = fontBytes,
            sizePt = line.sizePt,
            color = PdfRgb.BLACK,
            x = x,
            y = y,
        )
    }

    is PendingEdit.AddImage -> {
        PdfContentEdit.AddImage(pageIndex = pageIndex, bytes = image.jpeg, x = x, y = y, width = width, height = height)
    }

    is PendingEdit.ReplaceImage -> {
        PdfContentEdit.ReplaceImage(pageIndex = pageIndex, resourceName = resourceName, bytes = image.jpeg)
    }
}
