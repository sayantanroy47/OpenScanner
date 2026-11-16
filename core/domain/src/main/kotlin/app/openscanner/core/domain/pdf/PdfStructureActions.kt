// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.AtomicFile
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
import app.openscanner.engine.pdf.PageRenderer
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
import app.openscanner.engine.pdf.structure.PageLabels
import app.openscanner.engine.pdf.structure.toLayoutPage
import app.openscanner.engine.pdf.text.GarbledTextDetector
import app.openscanner.engine.pdf.text.TextLayerState
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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

/** What an undo of the last structure edit did. */
enum class UndoOutcome {
    /** The file is back as it was before the last edit. */
    RESTORED,

    /** There is no edit to undo. */
    NOTHING_TO_UNDO,

    /** The file was changed after the edit (or the edit has no record), so putting the backup back would lose that change. */
    CHANGED_SINCE_EDIT,

    /** The backup could not be put back; the file is as it was. */
    FAILED,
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
 * The backup is kept so the last edit can be undone with [undoLastEdit]. Writes to one file run one at a time ([lockOf]), since
 * they share the working file and the backup: two quick saves would otherwise write the copy together, and the second would
 * back up the already edited file, losing the undo.
 */
class PdfStructureActions(
    private val dispatchers: AppDispatchers,
    private val pdfEngine: PdfEngine,
    private val editEngine: PdfEditEngine,
    private val rasterizer: DocumentRasterizer,
    private val exporter: PdfExporter,
    private val recognizers: RecognizerRegistry,
) {
    /** What each page's own text looks like. [password] opens a protected file; it is used for the call and not kept. */
    suspend fun textReport(file: File, password: String? = null): PageTextReport = withContext(dispatchers.io) {
        withDocument(file, password) { doc ->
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
        /** Opens a protected file (R10c-011); used for this run only, never kept or logged. */
        password: String? = null,
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): SearchableResult {
        // The result is recorded the moment the file is replaced, so a Stop that lands after the swap is reported as the edit it was.
        val outcome = SearchableOutcome()
        return try {
            withContext(dispatchers.io) {
                lockOf(file).withLock { searchable(file, mode, languageTags, sidecars, password, onPage, outcome) }
            }
        } catch (cancelled: CancellationException) {
            outcome.replaced ?: throw cancelled
        }
    }

    /** Set once the PDF has been replaced, so a cancellation that comes after it is reported with the result, not as unchanged. */
    private class SearchableOutcome {
        var replaced: SearchableResult.Done? = null
    }

    private suspend fun searchable(
        file: File,
        mode: SearchableMode,
        languageTags: List<String>,
        sidecars: Set<SidecarFormat>,
        password: String?,
        onPage: (done: Int, total: Int) -> Unit,
        outcome: SearchableOutcome,
    ): SearchableResult {
        val recognizer = recognizers.active() ?: return SearchableResult.Failed("ocr_unavailable")
        // A file that will not open stays a PdfOpenException, which the screen explains; any other failure reading a damaged
        // page's text is a failed edit, not a crash.
        val report = try {
            textReport(file, password)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (open: PdfOpenException) {
            throw open
        } catch (error: Exception) {
            return SearchableResult.Failed("searchable_failed")
        }
        val plan = SearchablePlanner.plan(mode, report.states)
        if (plan.pages.isEmpty()) return SearchableResult.NothingToDo
        // Drawing every page again writes a new file without the original's encryption, so an encrypted file is refused for it rather
        // than silently left unprotected (R10c-011). The incremental layers keep the encryption, so the other modes still run.
        if (plan.strategy == SearchableStrategy.REWRITE && isEncrypted(file, password)) {
            return SearchableResult.Failed(REASON_ENCRYPTED_REWRITE)
        }
        val work = workingCopy(file) ?: return SearchableResult.Failed("searchable_failed")
        return try {
            val reads = when (plan.strategy) {
                SearchableStrategy.INCREMENTAL -> addLayers(file, work, plan, recognizer, languageTags, password, onPage)
                SearchableStrategy.REWRITE -> drawAgain(file, work, plan, recognizer, languageTags, password, onPage)
            }
            // The sidecars are written before the file is replaced, so one that cannot be written fails the whole edit and the PDF is
            // left as it was, rather than being replaced and reported as failed.
            val written = writeSidecars(file, sidecars, report, reads)
            try {
                // The swap is not stopped half way: once it starts it finishes, so the file and the result always agree.
                withContext(NonCancellable) { replaceFile(file, work) }
            } catch (error: Throwable) {
                // The PDF was not replaced, so the sidecars this run wrote are removed: they would describe a text layer the file lacks.
                written.forEach { it.delete() }
                throw error
            }
            // The file is replaced; the lock of the write is held until here, so a second write waits for the new file.
            val done = SearchableResult.Done(
                pagesRead = reads.filter { !it.failed }.map { it.index },
                pagesKept = report.states.size - plan.pages.size,
                garbledPages = report.garbledPages,
                failedPages = reads.filter { it.failed }.map { it.index },
                sidecars = written,
            )
            outcome.replaced = done
            done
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
    suspend fun autoBookmarks(file: File, password: String? = null): AutoBookmarkProposal = withContext(dispatchers.io) {
        withDocument(file, password) { doc ->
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
    suspend fun outline(file: File, password: String? = null): OutlineSnapshot = withContext(dispatchers.io) {
        withDocument(file, password) { doc ->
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
    suspend fun saveOutline(file: File, entries: List<OutlineEntry>, password: String? = null): StructureResult =
        edit(file, password) { editor -> editor.replaceOutline(Outline.normalise(entries.filter { it.pageIndex < editor.pageCount })) }

    /** Replaces the page labels with [ranges]. */
    suspend fun savePageLabels(file: File, ranges: List<PageLabelRange>, password: String? = null): StructureResult =
        edit(file, password) { editor -> editor.replacePageLabels(ranges) }

    /** The page label ranges the document holds now, so the editor starts from them and a save keeps them. Nothing is written. */
    suspend fun pageLabels(file: File, password: String? = null): List<PageLabelRange> = withContext(dispatchers.io) {
        val editor = editEngine.open(file, password)
        try {
            editor.pageLabelRanges()
        } finally {
            editor.close()
        }
    }

    /** Puts back the file as it was before the last edit. False when there is no such backup, or the file changed since the edit. */
    suspend fun undoLastEdit(file: File): Boolean = undoLastEditOutcome(file) == UndoOutcome.RESTORED

    /**
     * Puts back the file as it was before the last structure edit, but only when the file is still the one that edit left. A page edit or
     * another write since then would be lost by the backup, so it is refused with [UndoOutcome.CHANGED_SINCE_EDIT] instead.
     */
    suspend fun undoLastEditOutcome(file: File): UndoOutcome = withContext(dispatchers.io) {
        lockOf(file).withLock {
            val backup = backupOf(file)
            if (!backup.exists()) return@withLock UndoOutcome.NOTHING_TO_UNDO
            // A backup with no record of the edit it belongs to (one made before records were kept) cannot be checked, so it is not put back.
            val recorded = stampOf(file).takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8).trim() }.getOrNull() }
            if (recorded == null || recorded != fingerprintOf(file)) return@withLock UndoOutcome.CHANGED_SINCE_EDIT
            try {
                Files.move(backup.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                stampOf(file).delete()
                UndoOutcome.RESTORED
            } catch (error: IOException) {
                // The file is as it was: a move that fails has not replaced it, and the backup is still there to try again.
                UndoOutcome.FAILED
            }
        }
    }

    /** The size and time of the file as the last structure edit left it. */
    private fun fingerprintOf(file: File): String = "${file.length()}@${file.lastModified()}"

    /** The record of the last edit's fingerprint, beside the backup it belongs to. */
    private fun stampOf(file: File): File = File(file.parentFile, "${file.name}.before.stamp")

    /** Records what the file is now, so an undo can tell whether anything changed it since. A record that cannot be written is removed, so undo refuses. */
    private fun recordEdit(file: File) {
        try {
            stampOf(file).writeText(fingerprintOf(file), Charsets.UTF_8)
        } catch (error: IOException) {
            stampOf(file).delete()
        }
    }

    /** The number of pages of a PDF, read without any page text. */
    suspend fun pageCount(file: File, password: String? = null): Int = withContext(dispatchers.io) {
        val editor = editEngine.open(file, password)
        try {
            editor.pageCount
        } finally {
            editor.close()
        }
    }

    // ------------------------------------------------------------------ making it searchable

    /** The size of a page's picture in pixels: all a read keeps of the picture, which is written out as soon as it is made. */
    private class PictureSize(val widthPx: Int, val heightPx: Int)

    /** One page as it was read: the size of its picture, its recognised text, and whether reading it failed. */
    private class PageRead(val index: Int, val picture: PictureSize?, val result: OcrPageResult?, val failed: Boolean)

    /** Appends a text layer to each planned page of the working copy and saves it incrementally. */
    private suspend fun addLayers(
        file: File,
        work: File,
        plan: SearchablePlan,
        recognizer: TextRecognizer,
        languageTags: List<String>,
        password: String?,
        onPage: (Int, Int) -> Unit,
    ): List<PageRead> {
        val sizes = withDocument(file, password) { doc -> (0 until doc.pageCount).map { doc.pageSize(it) } }
        val reads = ArrayList<PageRead>(plan.pages.size)
        val editor = editEngine.open(work, password)
        try {
            rasterizer.withPages(file, password) { pages ->
                plan.pages.forEachIndexed { step, index ->
                    onPage(step, plan.pages.size)
                    val read = read(pages, index, recognizer, languageTags)
                    reads += read
                    val words = read.result?.let { PdfTextLayer.of(it) }.orEmpty()
                    if (words.isNotEmpty()) editor.addTextLayer(index, words, sizes[index])
                }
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
        password: String?,
        onPage: (Int, Int) -> Unit,
    ): List<PageRead> {
        val sizes = withDocument(file, password) { doc -> (0 until doc.pageCount).map { doc.pageSize(it) } }
        val folder = File(work.parentFile, "${work.name}.pages").apply { mkdirs() }
        try {
            val reads = ArrayList<PageRead>(plan.pages.size)
            rasterizer.withPages(file, password) { renderer ->
                plan.pages.forEachIndexed { step, index ->
                    onPage(step, plan.pages.size)
                    reads += read(renderer, index, recognizer, languageTags) { picture ->
                        File(folder, "$index.jpg").writeBytes(picture.jpeg)
                    }
                }
            }
            val byIndex = reads.associateBy { it.index }
            val layers = sizes.indices.map { index -> byIndex[index]?.result?.let { PdfTextLayer.of(it) }.orEmpty() }
            // A page with no picture cannot be drawn again. Dropping it would delete the page and shift every later
            // page's text layer, so the whole write fails instead and the original file is left as it was.
            val pictures = sizes.indices.map { index -> byIndex[index]?.picture ?: throw IllegalStateException("page_without_picture") }
            // Each picture is read from its folder as the writer takes it, so a long document does not hold every picture at once.
            val pages = sizes.indices.asSequence().map { index ->
                PdfPageImage.Jpeg(
                    bytes = File(folder, "$index.jpg").readBytes(),
                    widthPx = pictures[index].widthPx,
                    heightPx = pictures[index].heightPx,
                    widthPt = sizes[index].width,
                    heightPt = sizes[index].height,
                )
            }
            val result = exporter.write(
                destination = work.absolutePath,
                title = file.nameWithoutExtension,
                pages = pages,
                textFor = { index -> layers[index] },
            )
            if (result is PdfWriteResult.Failed) throw IllegalStateException(result.reasonKey)
            carryStructure(file, work, password)
            return reads
        } finally {
            folder.deleteRecursively()
        }
    }

    /**
     * Puts the bookmarks and page labels of [original] into [rewritten], the file "Make searchable" drew again (A4a-007). The new file
     * is pictures and text only, so without this a FORCE run would silently drop the document's outline and its "i, ii, 1, 2" labels.
     * A failure here fails the whole run, and the original stays as it was, rather than replacing it with a file that lost them.
     */
    private suspend fun carryStructure(original: File, rewritten: File, password: String?) {
        val entries = withDocument(original, password) { doc ->
            doc.outline().mapNotNull { item ->
                (item.target as? PdfLinkTarget.Page)?.takeIf { it.index >= 0 }
                    ?.let { target -> OutlineEntry(item.title, target.index, item.depth.coerceAtLeast(0)) }
            }
        }
        val labels = editEngine.open(original, password).let { reader ->
            try {
                reader.pageLabelRanges()
            } finally {
                reader.close()
            }
        }
        if (entries.isEmpty() && labels.isEmpty()) return
        val editor = editEngine.open(rewritten)
        try {
            val kept = Outline.normalise(entries.filter { it.pageIndex < editor.pageCount })
            if (kept.isNotEmpty()) editor.replaceOutline(kept)
            if (labels.isNotEmpty()) editor.replacePageLabels(PageLabels.normalise(labels, editor.pageCount))
            editor.saveIncrementally()
        } finally {
            editor.close()
        }
    }

    /**
     * Renders one page and reads it. [keep] is given the picture before it is read, so a caller can write it out and let it go.
     * A page that will not render or read is reported as failed, not as empty.
     */
    private suspend fun read(
        pages: PageRenderer,
        index: Int,
        recognizer: TextRecognizer,
        languageTags: List<String>,
        keep: (RasterizedPage) -> Unit = {},
    ): PageRead {
        val picture = pages.render(index, OCR_DPI, OCR_MAX_EDGE_PX)
            ?: return PageRead(index, picture = null, result = null, failed = true)
        keep(picture)
        val size = PictureSize(picture.widthPx, picture.heightPx)
        val request = OcrRequest(jpeg = picture.jpeg, pageId = index.toString(), languageTags = languageTags)
        return when (val outcome = recognizer.recognize(request)) {
            is OcrOutcome.Recognised -> PageRead(index, size, outcome.result, failed = false)
            OcrOutcome.NoText -> PageRead(index, size, result = null, failed = false)
            is OcrOutcome.Failed -> PageRead(index, size, result = null, failed = true)
        }
    }

    /** Writes the sidecars the person asked for, beside the file: TXT covers every page, hOCR and ALTO the pages that were read. */
    private suspend fun writeSidecars(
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
            // Each sidecar appears whole or not at all, so a write cut short is never read as a finished sidecar.
            val target = File(file.parentFile, "$base.${format.extension}")
            AtomicFile.write(target) { temp -> temp.writeText(content, Charsets.UTF_8) }
            target
        }
    }

    // ------------------------------------------------------------------ edits

    /** Runs [block] on an editor over a working copy, saves it incrementally, and moves it over the original. */
    private suspend fun edit(file: File, password: String?, block: suspend (PdfEditor) -> Unit): StructureResult =
        withContext(dispatchers.io) {
            lockOf(file).withLock { editLocked(file, password, block) }
        }

    private suspend fun editLocked(file: File, password: String?, block: suspend (PdfEditor) -> Unit): StructureResult {
        val work = workingCopy(file) ?: return StructureResult.Failed("pdf_edit_failed")
        try {
            // The edit is saved incrementally into the copy, which keeps the file's own encryption: a protected file stays protected.
            val editor = editEngine.open(work, password)
            try {
                block(editor)
                editor.saveIncrementally()
            } finally {
                editor.close()
            }
            replaceFile(file, work)
            return StructureResult.Saved
        } catch (error: CancellationException) {
            work.delete()
            throw error
        } catch (error: PdfOpenException) {
            // The password was not given or not accepted: said so, not as a failed edit.
            work.delete()
            return StructureResult.Failed(
                if (error.reason == PdfOpenFailure.WRONG_PASSWORD) REASON_WRONG_PASSWORD else REASON_PASSWORD_REQUIRED,
            )
        } catch (error: Exception) {
            work.delete()
            return StructureResult.Failed("pdf_edit_failed")
        }
    }

    /** Whether [file] is encrypted, as its editor reads it. A file the editor cannot open counts as encrypted, so nothing is dropped. */
    private suspend fun isEncrypted(file: File, password: String?): Boolean {
        val editor = try {
            editEngine.open(file, password)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return true
        }
        try {
            return editor.encrypted
        } finally {
            editor.close()
        }
    }

    /** The lock for writes to [file], shared with every other write of a PDF file (see [PdfFileLocks]). */
    private fun lockOf(file: File): Mutex = PdfFileLocks.of(file)

    private suspend fun <T> withDocument(file: File, password: String? = null, block: suspend (PdfDocument) -> T): T {
        val document = pdfEngine.open(PdfSource.FilePath(file), password)
        try {
            return block(document)
        } finally {
            document.close()
        }
    }

    /** The backup of the file before its last edit, beside it. */
    private fun backupOf(file: File): File = File(file.parentFile, "${file.name}.before")

    /** A copy of [file] to edit, or null when it cannot be made; a partial copy is removed, so none is left to be taken for one. */
    private fun workingCopy(file: File): File? {
        val work = File(file.parentFile, "${file.name}.working")
        return try {
            file.copyTo(work, overwrite = true)
            work
        } catch (error: IOException) {
            work.delete()
            null
        }
    }

    /**
     * Keeps the original as the backup, then moves the working copy over it. The backup is copied beside its place and renamed into
     * it, so a copy that is cut short never replaces the last good backup, which is what an undo would restore.
     */
    private fun replaceFile(original: File, work: File) {
        val backup = backupOf(original)
        val staged = File(backup.parentFile, "${backup.name}.tmp")
        try {
            Files.copy(original.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(staged.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
        Files.move(work.toPath(), original.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        recordEdit(original)
    }

    private fun PdfPageText.asString(): String = String(codePoints, 0, codePoints.size)

    companion object {
        /** Make searchable's FORCE mode draws the file anew, which would drop its encryption, so an encrypted file is refused for it. */
        const val REASON_ENCRYPTED_REWRITE = "searchable_encrypted_rewrite"

        /** A protected file was written without its password. */
        const val REASON_PASSWORD_REQUIRED = "pdf_password_required"

        /** The password given does not open the file. */
        const val REASON_WRONG_PASSWORD = "pdf_wrong_password"

        /** The resolution a page is read at: what OCR reads well, and a bitmap a phone can hold for a letter-size page. */
        private const val OCR_DPI = 300

        /** The long edge of a page picture, which caps a poster-sized page as the rasterizer does. */
        private const val OCR_MAX_EDGE_PX = 3400

        /** The form feed that separates pages in a TXT sidecar, as most text tools expect. */
        private const val PAGE_BREAK = "\u000C"
    }
}
