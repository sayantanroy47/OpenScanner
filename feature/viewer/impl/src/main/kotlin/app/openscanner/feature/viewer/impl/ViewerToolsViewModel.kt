// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfInspection
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfTrim
import app.openscanner.engine.pdf.viewer.RegexQuery
import app.openscanner.engine.pdf.viewer.SearchHit
import app.openscanner.engine.pdf.viewer.TileRequest
import app.openscanner.engine.pdf.viewer.reflow.PdfReflow
import app.openscanner.engine.pdf.viewer.reflow.ReflowBlock
import app.openscanner.engine.pdf.viewer.reflow.ReflowHeading
import app.openscanner.engine.pdf.viewer.reflow.headings
import app.openscanner.engine.pdf.viewer.searchRegex
import app.openscanner.engine.pdf.viewer.tables.PdfTable
import app.openscanner.engine.pdf.viewer.tables.PdfTables
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.ceil

/** The regular-expression search panel: what was typed, its options, the hits so far and why a pattern is refused, if it is. */
data class RegexUi(
    val pattern: String = "",
    val caseSensitive: Boolean = false,
    val ignoreDiacritics: Boolean = false,
    val hits: List<SearchHit> = emptyList(),
    val running: Boolean = false,
    val error: String? = null,
)

/** What the tools screens show of a document: the inspector's facts, its embedded files, its reflow and the tools' results. */
data class ViewerToolsUi(
    val loading: Boolean = true,
    val failure: ViewerFailure? = null,
    val inspection: PdfInspection? = null,
    val attachments: List<PdfAttachment> = emptyList(),
    val reflow: List<ReflowBlock> = emptyList(),
    val reflowHeadings: List<ReflowHeading> = emptyList(),
    val reflowReady: Boolean = false,
    /** Reflow text size, as a factor of the body size (1 is the default, the slider runs from 0.8 to 1.8). */
    val reflowTextScale: Float = 1f,
    /** Reflow line spacing, as a factor of the text size (1 is the default, the slider runs from 1 to 2). */
    val reflowLineSpacing: Float = 1.4f,
    val regex: RegexUi = RegexUi(),
    val table: PdfTable? = null,
    val tablePage: Int = -1,
    val tableRect: PdfRect? = null,
    val tableReading: Boolean = false,
)

/**
 * The tools of the viewer pro phase (M4 4.4), for one PDF document: its inspector facts, embedded files, reflow text, regular
 * expression search, table selection and trimmed pages.
 *
 * It opens its own copy of the document through the engine, because every tool here only reads. The viewer's copy is the one that
 * is drawn, and its layers and safe mode are the viewer's to change (see [PdfViewerViewModel]). Each read runs on the document's
 * own actor, so the two copies never share a native call.
 */
@AssistedInject
class ViewerToolsViewModel(
    @Assisted private val documentId: DocumentId,
    private val library: ViewerLibrary,
    private val engine: PdfEngine,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ViewerToolsViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ViewerToolsViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("ViewerToolsViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): ViewerToolsViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** Reflow text is shown as it is read, a few pages at a time, so a long document does not wait for every page. */
        const val REFLOW_BATCH: Int = 8

        /** The text size and line spacing the sliders allow (FR-VWR-009). */
        const val MIN_TEXT_SCALE: Float = 0.8f
        const val MAX_TEXT_SCALE: Float = 1.8f
        const val MIN_LINE_SPACING: Float = 1f
        const val MAX_LINE_SPACING: Float = 2f

        /** The scale a page is drawn at for the trim view: a trimmed page is shown at this many pixels a point, at most. */
        private const val TRIM_VIEW_SCALE: Float = 1.5f
    }

    private val mutable = MutableStateFlow(ViewerToolsUi())
    val state: StateFlow<ViewerToolsUi> = mutable.asStateFlow()

    private var document: PdfDocument? = null
    private var searchJob: Job? = null
    private var tableJob: Job? = null
    private val trimBoxes = HashMap<Int, PdfRect?>()

    init {
        viewModelScope.launch { open() }
    }

    public override fun onCleared() {
        searchJob?.cancel()
        tableJob?.cancel()
        val closing = document
        document = null
        if (closing != null) viewModelScope.launch(NonCancellable) { closing.close() }
        super.onCleared()
    }

    private suspend fun open() {
        val file = library.pdfFile(documentId)
        if (file == null) {
            mutable.update { it.copy(loading = false, failure = ViewerFailure.NOT_FOUND) }
            return
        }
        val opened = try {
            engine.open(file)
        } catch (refused: PdfOpenException) {
            val failure = when (refused.reason) {
                PdfOpenFailure.PASSWORD_REQUIRED -> ViewerFailure.PASSWORD
                PdfOpenFailure.UNREADABLE -> ViewerFailure.UNREADABLE
                PdfOpenFailure.NO_PAGES -> ViewerFailure.NO_PAGES
            }
            mutable.update { it.copy(loading = false, failure = failure) }
            return
        }
        document = opened
        mutable.update { it.copy(loading = false) }
        val advanced = opened as? PdfAdvancedDocument
        if (advanced != null) {
            viewModelScope.launch {
                val inspection = runCatching { advanced.inspection() }.getOrNull()
                mutable.update { it.copy(inspection = inspection) }
            }
            viewModelScope.launch {
                val files = runCatching { advanced.attachments() }.getOrDefault(emptyList())
                mutable.update { it.copy(attachments = files) }
            }
        }
        readReflow(opened)
    }

    /** Reads every page's text into reflow blocks, a batch at a time, then the outline the blocks make. */
    private suspend fun readReflow(opened: PdfDocument) {
        val blocks = ArrayList<ReflowBlock>()
        for (page in 0 until opened.pageCount) {
            val text = runCatching { opened.pageText(page) }.getOrDefault(PdfPageText.EMPTY)
            blocks += PdfReflow.build(page, text)
            val last = page == opened.pageCount - 1
            if ((page + 1) % REFLOW_BATCH == 0 || last) {
                val snapshot = blocks.toList()
                mutable.update { it.copy(reflow = snapshot) }
            }
        }
        val all = blocks.toList()
        mutable.update { it.copy(reflow = all, reflowHeadings = all.headings(), reflowReady = true) }
    }

    fun setReflowTextScale(scale: Float) {
        mutable.update { it.copy(reflowTextScale = scale.coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)) }
    }

    fun setReflowLineSpacing(spacing: Float) {
        mutable.update { it.copy(reflowLineSpacing = spacing.coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING)) }
    }

    /**
     * Searches the pages for a regular expression (FR-VWR-016). A pattern that does not compile says why and finds nothing; a new
     * search cancels the one running, so a pattern still being typed never finishes after the one that replaced it.
     */
    fun search(pattern: String, caseSensitive: Boolean, ignoreDiacritics: Boolean) {
        searchJob?.cancel()
        val query = RegexQuery(pattern, caseSensitive, ignoreDiacritics)
        val error = if (pattern.isBlank()) null else query.compile().exceptionOrNull()?.message
        mutable.update {
            it.copy(
                regex = RegexUi(
                    pattern = pattern,
                    caseSensitive = caseSensitive,
                    ignoreDiacritics = ignoreDiacritics,
                    running = pattern.isNotBlank() && error == null,
                    error = error,
                ),
            )
        }
        val doc = document ?: return
        if (pattern.isBlank() || error != null) return
        searchJob = viewModelScope.launch {
            doc.searchRegex(query).collect { hit ->
                mutable.update { it.copy(regex = it.regex.copy(hits = it.regex.hits + hit)) }
            }
            mutable.update { it.copy(regex = it.regex.copy(running = false)) }
        }
    }

    /** Reads the table in [selection] of [page] (FR-VWR-015). The selection is what the person drew; the table is read from it. */
    fun selectTable(page: Int, selection: PdfRect) {
        val doc = document ?: return
        tableJob?.cancel()
        mutable.update { it.copy(tableReading = true, tablePage = page, tableRect = selection) }
        tableJob = viewModelScope.launch {
            val text = runCatching { doc.pageText(page) }.getOrDefault(PdfPageText.EMPTY)
            val table = PdfTables.detect(text, selection)
            mutable.update { it.copy(table = table, tableReading = false) }
        }
    }

    fun clearTable() {
        tableJob?.cancel()
        mutable.update { it.copy(table = null, tablePage = -1, tableRect = null, tableReading = false) }
    }

    /** The bytes of embedded file [index], for saving it (FR-VWR-014). Null when they cannot be read. */
    suspend fun attachmentBytes(index: Int): ByteArray? {
        val advanced = document as? PdfAdvancedDocument ?: return null
        return runCatching { advanced.attachmentBytes(index) }.getOrNull()
    }

    /** The content box of [page] (FR-VWR-012), found once and kept. Null when the page is blank. */
    suspend fun trimBox(page: Int): PdfRect? {
        if (trimBoxes.containsKey(page)) return trimBoxes[page]
        val doc = document ?: return null
        val size = runCatching { doc.pageSize(page) }.getOrNull() ?: return null
        val scale = PdfTrim.DETECT_SCALE
        val width = ceil(size.width * scale).toInt().coerceAtLeast(1)
        val height = ceil(size.height * scale).toInt().coerceAtLeast(1)
        val tile = runCatching {
            doc.renderTile(TileRequest(page = page, scale = scale, left = 0, top = 0, width = width, height = height))
        }.getOrNull()
        val box = tile?.let { PdfTrim.contentBox(size, it.rgba, it.width, it.height, scale) }
        trimBoxes[page] = box
        return box
    }

    /** [page] drawn inside [box] at the trim view's scale: the margins are not in the bitmap. Null when it cannot be drawn. */
    suspend fun trimmedBitmap(page: Int, box: PdfRect): Bitmap? {
        val doc = document ?: return null
        val scale = TRIM_VIEW_SCALE
        val left = (box.left * scale).toInt()
        val top = (box.top * scale).toInt()
        val width = ceil(box.width * scale).toInt().coerceAtLeast(1)
        val height = ceil(box.height * scale).toInt().coerceAtLeast(1)
        val tile = runCatching {
            doc.renderTile(TileRequest(page = page, scale = scale, left = left, top = top, width = width, height = height))
        }.getOrNull() ?: return null
        return withContext(Dispatchers.Default) {
            Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
            }
        }
    }

}
