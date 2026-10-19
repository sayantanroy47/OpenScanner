// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.ocr.export.AltoWriter
import app.openscanner.engine.ocr.export.HocrWriter
import app.openscanner.engine.ocr.export.OcrExportPage
import app.openscanner.engine.ocr.layout.HeuristicLayoutEngine
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfTextLayer
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.searchable.SearchablePlan
import app.openscanner.engine.pdf.searchable.SearchablePlanner
import app.openscanner.engine.pdf.searchable.SearchableStrategy
import app.openscanner.engine.pdf.structure.AutoBookmarks
import app.openscanner.engine.pdf.structure.Outline
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.toLayoutPage
import app.openscanner.engine.pdf.text.GarbledTextDetector
import app.openscanner.engine.pdf.text.TextLayerState
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What each page's own text looks like, and that text page by page (the TXT export reads the texts). */
data class PageTextReport(val states: List<TextLayerState>, val texts: List<String>) {
    val garbledPages: List<Int> get() = states.indices.filter { states[it] == TextLayerState.GARBLED }
}

/** The sidecar files a searchable PDF can be written with, beside it (FR-OCR-015). */
enum class SidecarFormat(val extension: String) {
    TXT("txt"),
    HOCR("hocr"),
    ALTO("alto.xml"),
}

/** The outcome of "Make searchable". */
sealed interface SearchableResult {
    /**
     * The document was made searchable. [pagesRead] are the pages that were read and given a layer; [pagesKept] kept their
     * own text. [garbledPages] are the pages whose own text was unusable, so the person can be told; [failedPages] could not
     * be read at all.
     */
    data class Done(
        val pagesRead: List<Int>,
        val pagesKept: Int,
        val garbledPages: List<Int>,
        val failedPages: List<Int>,
        val sidecars: List<File>,
    ) : SearchableResult

    /** Every page already had the text the mode keeps, so nothing was read. */
    data object NothingToDo : SearchableResult

    /** The document could not be made searchable. [reasonKey] is a string key, never shown raw. */
    data class Failed(val reasonKey: String) : SearchableResult
}

/** The outcome of a structure edit (bookmarks, page labels). */
sealed interface StructureResult {
    data object Saved : StructureResult

    data class Failed(val reasonKey: String) : StructureResult
}

/** The bookmarks a document has now. [unmapped] counts the ones that lead outside the document, which an edit does not keep. */
data class OutlineSnapshot(val entries: List<OutlineEntry>, val unmapped: Int)

/** Bookmarks generated from headings, for the person to preview. Nothing is written by making the proposal. */
data class AutoBookmarkProposal(val eligible: Boolean, val entries: List<OutlineEntry>, val pageCount: Int)

/**
 * The PDF structure use cases (M3 5.2): "Make searchable" for imported PDFs, auto bookmarks, and the outline and page-label
 * editors (FR-OCR-015, FR-AI-017, FR-PDF-022).
 *
 * Every write follows one path, so no edit can leave a half-written file: the document is copied to a working file, the edit
 * is made and saved incrementally into that copy, the original is copied to a backup, and the copy is moved over the original.
 * The backup is kept so the last edit can be undone with [undoLastEdit].
 */
class PdfStructureActions(
    private val dispatchers: AppDispatchers,
    private val pdfEngine: PdfEngine,
    private val editEngine: PdfEditEngine,
    private val rasterizer: DocumentRasterizer,
    private val exporter: PdfExporter,
    private val recognizers: RecognizerRegistry,
) {
    /** What each page's own text looks like. */
    suspend fun textReport(file: File): PageTextReport = withContext(dispatchers.io) {
        withDocument(file) { doc ->
            val states = ArrayList<TextLayerState>(doc.pageCount)
            val texts = ArrayList<String>(doc.pageCount)
            for (index in 0 until doc.pageCount) {
                val text = doc.pageText(index)
                states += GarbledTextDetector.stateOf(text)
                texts += text.asString()
            }
            PageTextReport(states, texts)
        }
    }

    /**
     * Makes the PDF searchable (FR-OCR-015). The pages the [mode] chooses are rendered, read by the active recogniser, and given
     * an invisible text layer. [onPage] is told each page as it starts (done so far, total).
     *
     * [SearchableStrategy.INCREMENTAL] appends the layers to a copy of the file. [SearchableStrategy.REWRITE] (the FORCE mode)
     * draws every page again as a picture with its layer, so an old text layer cannot survive underneath the new one.
     */
    suspend fun makeSearchable(
        file: File,
        mode: SearchableMode,
        languageTags: List<String>,
        sidecars: Set<SidecarFormat> = emptySet(),
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): SearchableResult = withContext(dispatchers.io) {
        val recognizer = recognizers.active() ?: return@withContext SearchableResult.Failed("ocr_unavailable")
        val report = textReport(file)
        val plan = SearchablePlanner.plan(mode, report.states)
        if (plan.pages.isEmpty()) return@withContext SearchableResult.NothingToDo
        val work = workingCopy(file)
        try {
            val reads = when (plan.strategy) {
                SearchableStrategy.INCREMENTAL -> addLayers(file, work, plan, recognizer, languageTags, onPage)
                SearchableStrategy.REWRITE -> drawAgain(file, work, plan, recognizer, languageTags, onPage)
            }
            replaceFile(file, work)
            val written = writeSidecars(file, sidecars, report, reads)
            SearchableResult.Done(
                pagesRead = reads.filter { !it.failed }.map { it.index },
                pagesKept = report.states.size - plan.pages.size,
                garbledPages = report.garbledPages,
                failedPages = reads.filter { it.failed }.map { it.index },
                sidecars = written,
            )
        } catch (error: CancellationException) {
            work.delete()
            throw error
        } catch (error: Exception) {
            work.delete()
            SearchableResult.Failed("searchable_failed")
        }
    }

    /**
     * The bookmarks the document's headings suggest (FR-AI-017). Only documents of [AutoBookmarks.MIN_PAGES] pages or more get
     * them. Nothing is written here; the person previews the list and saves it with [saveOutline].
     */
    suspend fun autoBookmarks(file: File): AutoBookmarkProposal = withContext(dispatchers.io) {
        withDocument(file) { doc ->
            val pageCount = doc.pageCount
            if (!AutoBookmarks.eligible(pageCount)) {
                return@withDocument AutoBookmarkProposal(eligible = false, entries = emptyList(), pageCount = pageCount)
            }
            val pages = (0 until pageCount).map { index -> doc.pageText(index).toLayoutPage(doc.pageSize(index)) }
            val headings = HeuristicLayoutEngine.analyze(pages).headings().map { (page, block) ->
                AutoBookmarks.Heading(page, block.level, block.text)
            }
            AutoBookmarkProposal(eligible = true, entries = AutoBookmarks.fromHeadings(headings, pageCount), pageCount = pageCount)
        }
    }

    /** The document's bookmarks as the editor shows them. */
    suspend fun outline(file: File): OutlineSnapshot = withContext(dispatchers.io) {
        withDocument(file) { doc ->
            var unmapped = 0
            val entries = doc.outline().mapNotNull { item ->
                val target = item.target
                if (target is PdfLinkTarget.Page) {
                    OutlineEntry(item.title, target.index, item.depth)
                } else {
                    unmapped++
                    null
                }
            }
            OutlineSnapshot(Outline.normalise(entries), unmapped)
        }
    }

    /** Replaces the document's bookmarks with [entries]. Entries that point past the last page are dropped. */
    suspend fun saveOutline(file: File, entries: List<OutlineEntry>): StructureResult =
        edit(file) { editor -> editor.replaceOutline(Outline.normalise(entries.filter { it.pageIndex < editor.pageCount })) }

    /** Replaces the page labels with [ranges]. */
    suspend fun savePageLabels(file: File, ranges: List<PageLabelRange>): StructureResult =
        edit(file) { editor -> editor.replacePageLabels(ranges) }

    /** The page label ranges the document holds now, so the editor starts from them and a save keeps them. Nothing is written. */
    suspend fun pageLabels(file: File): List<PageLabelRange> = withContext(dispatchers.io) {
        val editor = editEngine.open(file)
        try {
            editor.pageLabelRanges()
        } finally {
            editor.close()
        }
    }

    /** Puts back the file as it was before the last edit. False when there is no such backup. */
    suspend fun undoLastEdit(file: File): Boolean = withContext(dispatchers.io) {
        val backup = backupOf(file)
        if (!backup.exists()) return@withContext false
        Files.move(backup.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    }

    // ------------------------------------------------------------------ making it searchable

    /** One page as it was read: its picture, its recognised text, and whether reading it failed. */
    private class PageRead(val index: Int, val picture: RasterizedPage?, val result: OcrPageResult?, val failed: Boolean)

    /** Appends a text layer to each planned page of the working copy and saves it incrementally. */
    private suspend fun addLayers(
        file: File,
        work: File,
        plan: SearchablePlan,
        recognizer: TextRecognizer,
        languageTags: List<String>,
        onPage: (Int, Int) -> Unit,
    ): List<PageRead> {
        val sizes = withDocument(file) { doc -> (0 until doc.pageCount).map { doc.pageSize(it) } }
        val reads = ArrayList<PageRead>(plan.pages.size)
        val editor = editEngine.open(work)
        try {
            plan.pages.forEachIndexed { step, index ->
                onPage(step, plan.pages.size)
                val read = read(file, index, recognizer, languageTags)
                reads += read
                val words = read.result?.let { PdfTextLayer.of(it) }.orEmpty()
                if (words.isNotEmpty()) editor.addTextLayer(index, words, sizes[index])
            }
            editor.saveIncrementally()
        } finally {
            editor.close()
        }
        return reads
    }

    /**
     * Draws every page again with its text layer and writes a new file. Each page is rendered and read once, and its picture is
     * kept in a folder beside the working copy until the writer has taken it.
     */
    private suspend fun drawAgain(
        file: File,
        work: File,
        plan: SearchablePlan,
        recognizer: TextRecognizer,
        languageTags: List<String>,
        onPage: (Int, Int) -> Unit,
    ): List<PageRead> {
        val sizes = withDocument(file) { doc -> (0 until doc.pageCount).map { doc.pageSize(it) } }
        val folder = File(work.parentFile, "${work.name}.pages").apply { mkdirs() }
        try {
            val reads = ArrayList<PageRead>(plan.pages.size)
            plan.pages.forEachIndexed { step, index ->
                onPage(step, plan.pages.size)
                val read = read(file, index, recognizer, languageTags)
                read.picture?.let { File(folder, "$index.jpg").writeBytes(it.jpeg) }
                reads += read
            }
            val byIndex = reads.associateBy { it.index }
            val layers = sizes.indices.map { index -> byIndex[index]?.result?.let { PdfTextLayer.of(it) }.orEmpty() }
            val pages = sizes.indices.mapNotNull { index ->
                val picture = byIndex[index]?.picture ?: return@mapNotNull null
                PdfPageImage.Jpeg(
                    bytes = File(folder, "$index.jpg").readBytes(),
                    widthPx = picture.widthPx,
                    heightPx = picture.heightPx,
                    widthPt = sizes[index].width,
                    heightPt = sizes[index].height,
                )
            }
            val result = exporter.write(
                destination = work.absolutePath,
                title = file.nameWithoutExtension,
                pages = pages.asSequence(),
                textFor = { index -> layers[index] },
            )
            if (result is PdfWriteResult.Failed) throw IllegalStateException(result.reasonKey)
            return reads
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Renders one page and reads it. A page that will not render or read is reported as failed, not as empty. */
    private suspend fun read(file: File, index: Int, recognizer: TextRecognizer, languageTags: List<String>): PageRead {
        val picture = rasterizer.render(file, index, OCR_DPI, OCR_MAX_EDGE_PX)
            ?: return PageRead(index, picture = null, result = null, failed = true)
        return when (val outcome = recognizer.recognize(OcrRequest(jpeg = picture.jpeg, pageId = index.toString(), languageTags = languageTags))) {
            is OcrOutcome.Recognised -> PageRead(index, picture, outcome.result, failed = false)
            OcrOutcome.NoText -> PageRead(index, picture, result = null, failed = false)
            is OcrOutcome.Failed -> PageRead(index, picture, result = null, failed = true)
        }
    }

    /** Writes the sidecars the person asked for, beside the file: TXT covers every page, hOCR and ALTO the pages that were read. */
    private fun writeSidecars(
        file: File,
        formats: Set<SidecarFormat>,
        report: PageTextReport,
        reads: List<PageRead>,
    ): List<File> {
        if (formats.isEmpty()) return emptyList()
        val base = file.nameWithoutExtension
        val byIndex = reads.associateBy { it.index }
        val exportPages = reads.sortedBy { it.index }.mapNotNull { read ->
            val picture = read.picture ?: return@mapNotNull null
            read.result?.let { OcrExportPage(it, picture.widthPx, picture.heightPx) }
        }
        return formats.map { format ->
            val content = when (format) {
                SidecarFormat.TXT -> report.texts.indices.joinToString(PAGE_BREAK) { index ->
                    byIndex[index]?.result?.text ?: report.texts[index]
                }
                SidecarFormat.HOCR -> HocrWriter.write(exportPages, title = file.name)
                SidecarFormat.ALTO -> AltoWriter.write(exportPages)
            }
            File(file.parentFile, "$base.${format.extension}").also { it.writeText(content, Charsets.UTF_8) }
        }
    }

    // ------------------------------------------------------------------ edits

    /** Runs [block] on an editor over a working copy, saves it incrementally, and moves it over the original. */
    private suspend fun edit(file: File, block: suspend (PdfEditor) -> Unit): StructureResult = withContext(dispatchers.io) {
        val work = workingCopy(file)
        try {
            val editor = editEngine.open(work)
            try {
                block(editor)
                editor.saveIncrementally()
            } finally {
                editor.close()
            }
            replaceFile(file, work)
            StructureResult.Saved
        } catch (error: CancellationException) {
            work.delete()
            throw error
        } catch (error: Exception) {
            work.delete()
            StructureResult.Failed("pdf_edit_failed")
        }
    }

    private suspend fun <T> withDocument(file: File, block: suspend (PdfDocument) -> T): T {
        val document = pdfEngine.open(PdfSource.FilePath(file))
        try {
            return block(document)
        } finally {
            document.close()
        }
    }

    /** The backup of the file before its last edit, beside it. */
    private fun backupOf(file: File): File = File(file.parentFile, "${file.name}.before")

    private fun workingCopy(file: File): File {
        val work = File(file.parentFile, "${file.name}.working")
        file.copyTo(work, overwrite = true)
        return work
    }

    /** Keeps the original as the backup, then moves the working copy over it. */
    private fun replaceFile(original: File, work: File) {
        Files.copy(original.toPath(), backupOf(original).toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(work.toPath(), original.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun PdfPageText.asString(): String = String(codePoints, 0, codePoints.size)

    private companion object {
        /** The resolution a page is read at: what OCR reads well, and a bitmap a phone can hold for a letter-size page. */
        const val OCR_DPI = 300

        /** The long edge of a page picture, which caps a poster-sized page as the rasterizer does. */
        const val OCR_MAX_EDGE_PX = 3400

        /** The form feed that separates pages in a TXT sidecar, as most text tools expect. */
        const val PAGE_BREAK = "\u000C"
    }
}
