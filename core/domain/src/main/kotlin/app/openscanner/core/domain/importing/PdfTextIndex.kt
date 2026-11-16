// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.pdfPageIndexId
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrText
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.text.GarbledTextDetector
import app.openscanner.engine.pdf.text.TextLayerState
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Makes the words inside a PDF document searchable, and names it from them (A9-D02, X7-013).
 *
 * A PDF the person imports is kept as the file it is, so until now only its title was in the search index. Here its own text layer is
 * read, page by page, and each page is indexed as a scan's recognised text is: Find then finds a word on page 40 of an imported
 * contract, and opens that page. The first pages' text, with the size each line is set in, is given to automatic naming, which also
 * keeps the date, issuer and title it reads.
 *
 * A page with no text layer (a scanned PDF) or a garbled one is recorded as needing OCR, and [readPending] reads those pages later, in
 * the background reading the person already allows (Settings, Read text in the background; on charge by default), the way Google
 * Drive makes a scanned PDF searchable. Nothing is written into the person's PDF: the text goes to the index only.
 *
 * **Streaming and safe to stop.** One page is read at a time and indexed at once, so a 500-page PDF never holds more than a page's
 * text, and a stopped run keeps what it indexed. What was done is recorded only at the end, against the file's size and time
 * ([PdfTextMark]), so a run cut short is simply run again by [catchUp], and a file a PDF tool rewrote is read again on its own.
 */
class PdfTextIndex(
    private val repository: DocumentRepository,
    /** Reads the PDF's text. The app passes the isolated parser for an import, which is a file from outside. */
    private val engine: PdfEngine,
    private val dispatchers: AppDispatchers,
    /**
     * Names [DocumentId] from the text of its first pages, keeping the values it reads; [Boolean] says whether the title may change
     * (it may not when it is a name the person chose). Null where naming is not wired, as in a test that is not about it.
     */
    private val naming: (suspend (DocumentId, List<ExtractionPage>, Boolean) -> Unit)? = null,
    /** Told when a document has pages to read with OCR, so the background reading is asked for. */
    private val onOcrNeeded: () -> Unit = {},
    /** Draws a page for OCR; null where there is no OCR, and then pages without text stay title-only. */
    private val rasterizer: DocumentRasterizer? = null,
    private val recognizers: RecognizerRegistry? = null,
    private val languages: () -> List<String> = { emptyList() },
) {
    /**
     * Reads PDF document [id]'s text into the search index and names it from the first pages. [onPage] is told `(pages done, pages)`
     * after each page. A failure is reported in the result, never thrown, except a cancellation, which stops the read where it is.
     */
    suspend fun index(id: DocumentId, onPage: (done: Int, total: Int) -> Unit = { _, _ -> }): PdfTextResult =
        withContext(dispatchers.io) {
            val document = repository.document(id)?.takeIf { it.kind == DocumentKind.PDF && !it.isTrashed }
                ?: return@withContext PdfTextResult.NOT_A_PDF
            val file = repository.pdfFile(id) ?: return@withContext PdfTextResult.NOT_A_PDF
            val before = PdfTextMark.decode(repository.pdfTextMark(id))
            val opened = try {
                engine.open(PdfSource.FilePath(file))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: PdfOpenException) {
                val locked = refused.reason == PdfOpenFailure.PASSWORD_REQUIRED || refused.reason == PdfOpenFailure.WRONG_PASSWORD
                val state = if (locked) PdfTextState.LOCKED else PdfTextState.UNREADABLE
                record(id, PdfTextMark.of(file, pages = before?.pages ?: 0, state = state))
                return@withContext if (locked) PdfTextResult.LOCKED else PdfTextResult.UNREADABLE
            } catch (failure: Exception) {
                OsLog.w(TAG, "a PDF's text could not be read: ${failure.javaClass.simpleName}")
                return@withContext PdfTextResult.UNREADABLE
            }
            try {
                readPages(document, file, opened, before, onPage)
            } finally {
                withContext(NonCancellable) { runCatching { opened.close() } }
            }
        }

    private suspend fun readPages(
        document: Document,
        file: File,
        pdf: PdfDocument,
        before: PdfTextMark?,
        onPage: (Int, Int) -> Unit,
    ): PdfTextResult {
        val id = document.id
        val pages = pdf.pageCount
        val needsOcr = ArrayList<Int>()
        val forNaming = ArrayList<ExtractionPage>()
        for (index in 0 until pages) {
            currentCoroutineContext().ensureActive()
            val text = try {
                pdf.pageText(index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                PdfPageText.EMPTY
            }
            if (GarbledTextDetector.stateOf(text) == TextLayerState.USABLE) {
                repository.indexPdfPage(id, index, PdfPageWords.plainText(text))
                if (forNaming.size < NAMING_PAGES) {
                    val size = runCatching { pdf.pageSize(index) }.getOrNull()
                    if (size !=
                        null
                    )
                        forNaming += ExtractionPage(pdfPageIndexId(id, index), index, PdfPageWords.toOcrPage(text, size, id, index))
                }
            } else {
                // No text, or text that is not words: indexed as empty for now (page 1 keeps the title), and read with OCR later.
                repository.indexPdfPage(id, index, "")
                needsOcr += index
            }
            onPage(index + 1, pages)
        }
        // A file that lost pages since it was last read loses their rows too.
        repository.unindexPdfPages(id, from = pages, until = before?.pages ?: 0)
        val ocrPending = if (rasterizer != null && recognizers != null) needsOcr else emptyList()
        record(id, PdfTextMark.of(file, pages = pages, state = PdfTextState.READ, ocrPending = ocrPending))
        nameFrom(document, forNaming)
        if (ocrPending.isNotEmpty()) onOcrNeeded()
        return if (needsOcr.size == pages) PdfTextResult.NO_TEXT else PdfTextResult.INDEXED
    }

    /**
     * Reads every live PDF document whose text was never read, or whose file changed since (a PDF tool rewrote it). Run in the
     * background at start: each document costs one look at its record until something changed. [shouldContinue] is asked before
     * each document. Returns how many were read.
     */
    suspend fun catchUp(shouldContinue: () -> Boolean = { true }): Int = withContext(dispatchers.io) {
        var read = 0
        for (document in repository.livePdfDocuments()) {
            if (!shouldContinue()) break
            val file = repository.pdfFile(document.id) ?: continue
            val mark = PdfTextMark.decode(repository.pdfTextMark(document.id))
            if (mark != null && mark.isFor(file) && repository.isPdfIndexed(document.id)) continue
            index(document.id)
            read++
        }
        read
    }

    /** How many pages of PDF documents wait to be read with OCR; 0 where there is no OCR. */
    suspend fun pendingOcrPages(): Int = withContext(dispatchers.io) {
        if (rasterizer == null || recognizers?.active() == null) return@withContext 0
        repository.livePdfDocuments().sumOf { document ->
            val file = repository.pdfFile(document.id) ?: return@sumOf 0
            PdfTextMark.decode(repository.pdfTextMark(document.id))?.takeIf { it.isFor(file) }?.ocrPending?.size ?: 0
        }
    }

    /**
     * Reads with OCR the pages [index] found without text, one page at a time, until none are left or [shouldContinue] says to stop.
     * Each page read is indexed and taken off the document's record at once, so a stop loses nothing and the next run goes on from
     * there. A document all of whose pages needed OCR is named from the first pages read. Returns how many pages were read.
     */
    suspend fun readPending(
        shouldContinue: () -> Boolean = { true },
        onPage: () -> Unit = {},
    ): Int = withContext(dispatchers.io) {
        val draw = rasterizer ?: return@withContext 0
        val recognizer = recognizers?.active() ?: return@withContext 0
        var read = 0
        for (document in repository.livePdfDocuments()) {
            if (!shouldContinue()) break
            val file = repository.pdfFile(document.id) ?: continue
            var mark = PdfTextMark.decode(repository.pdfTextMark(document.id))?.takeIf { it.isFor(file) } ?: continue
            if (mark.ocrPending.isEmpty()) continue
            val namedBefore = mark.ocrPending.size < mark.pages
            val forNaming = ArrayList<ExtractionPage>()
            draw.withPages(file) { pages ->
                for (index in mark.ocrPending.toList()) {
                    if (!shouldContinue()) break
                    currentCoroutineContext().ensureActive()
                    val picture = pages.render(index, OCR_DPI, OCR_MAX_EDGE_PX)
                    val pageId = pdfPageIndexId(document.id, index)
                    val outcome = picture?.let {
                        recognizer.recognize(OcrRequest(jpeg = it.jpeg, pageId = pageId, languageTags = languages()))
                    }
                    when (outcome) {
                        is OcrOutcome.Recognised -> {
                            repository.indexPdfPage(document.id, index, OcrText.of(outcome.result))
                            if (!namedBefore && forNaming.size < NAMING_PAGES) forNaming += ExtractionPage(pageId, index, outcome.result)
                        }

                        // A page with no words, or one that cannot be drawn or read, is not tried again: it is taken off the list.
                        else -> {
                            Unit
                        }
                    }
                    mark = mark.copy(ocrPending = mark.ocrPending - index)
                    record(document.id, mark)
                    read++
                    onPage()
                }
            }
            if (forNaming.isNotEmpty()) nameFrom(document, forNaming)
        }
        read
    }

    /** Names [document] from [pages], letting the title change only when it reads as a machine's name, not a person's (A9-D02). */
    private suspend fun nameFrom(document: Document, pages: List<ExtractionPage>) {
        val name = naming ?: return
        if (pages.isEmpty()) return
        try {
            name(document.id, pages, GeneratedNames.looksGenerated(document.title))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A name that could not be read is not a failed index: the text is in, and the title stays.
            OsLog.w(TAG, "naming a PDF from its text failed: ${failure.javaClass.simpleName}")
        }
    }

    private suspend fun record(id: DocumentId, mark: PdfTextMark) {
        withContext(NonCancellable) { repository.setPdfTextMark(id, mark.encode()) }
    }

    private companion object {
        const val TAG = "PdfTextIndex"

        /** How many pages naming reads: the title, the date and the sender are on the first pages. */
        const val NAMING_PAGES = 3

        /** The resolution a page is read at, as the other OCR of PDFs reads it. */
        const val OCR_DPI = 300
        const val OCR_MAX_EDGE_PX = 3400
    }
}

/** How reading a PDF's text went. */
enum class PdfTextResult {
    /** Some pages had text, and it is indexed. */
    INDEXED,

    /** No page had text: a scanned PDF, whose pages wait for OCR. */
    NO_TEXT,

    /** The PDF needs a password, so its text cannot be read; its title stays searchable. */
    LOCKED,

    /** The file could not be read as a PDF. */
    UNREADABLE,

    /** The document is not a live PDF document, or its file is missing. */
    NOT_A_PDF,
}

/** What the text index holds for a PDF file (see [PdfTextMark]). */
enum class PdfTextState { READ, LOCKED, UNREADABLE }

/**
 * What the text index last did with a PDF document's file: which file it was (its length and time), how many pages it had, and the
 * pages still waiting for OCR. A record for another file (the PDF was edited) is out of date, and the text is read again.
 */
data class PdfTextMark(
    val fileLength: Long,
    val fileModified: Long,
    val pages: Int,
    val state: PdfTextState,
    val ocrPending: List<Int> = emptyList(),
) {
    /** True when this record is about [file] as it is now. */
    fun isFor(file: File): Boolean = file.length() == fileLength && file.lastModified() == fileModified

    fun encode(): String = listOf(VERSION, fileLength, fileModified, pages, state.name, ocrPending.joinToString(",")).joinToString("|")

    companion object {
        private const val VERSION = "1"

        fun of(file: File, pages: Int, state: PdfTextState, ocrPending: List<Int> = emptyList()): PdfTextMark =
            PdfTextMark(file.length(), file.lastModified(), pages, state, ocrPending)

        /** The record [text] holds, or null when there is none or it is not one this build wrote. */
        fun decode(text: String?): PdfTextMark? {
            val parts = text?.trim()?.split('|') ?: return null
            if (parts.size != 6 || parts[0] != VERSION) return null
            return PdfTextMark(
                fileLength = parts[1].toLongOrNull() ?: return null,
                fileModified = parts[2].toLongOrNull() ?: return null,
                pages = parts[3].toIntOrNull() ?: return null,
                state = PdfTextState.entries.firstOrNull { it.name == parts[4] } ?: return null,
                ocrPending = if (parts[5].isEmpty()) emptyList() else parts[5].split(',').mapNotNull { it.toIntOrNull() },
            )
        }
    }
}

/** A PDF page's characters as the search index and automatic naming want them (A9-D02). */
object PdfPageWords {
    /** The page's text in reading order, a line to a line, with the spaces inside a line kept to one. */
    fun plainText(text: PdfPageText): String {
        val raw = String(text.codePoints, 0, text.codePoints.size)
        return raw.lineSequence()
            .map { line -> line.trim().replace(SPACES, " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /**
     * The page as a recogniser would have read it: lines of words, each word with its box as fractions of the page. The box is what
     * naming reads a heading by (a line set larger than the rest is the title), so the words keep the place the PDF draws them in.
     * The text is the PDF's own, so every word is certain.
     */
    fun toOcrPage(text: PdfPageText, size: PdfSize, documentId: DocumentId, index: Int): OcrPageResult {
        val lines = ArrayList<OcrLine>()
        var words = ArrayList<OcrWord>()
        val word = StringBuilder()
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        val width = size.width.takeIf { it > 0f } ?: 1f
        val height = size.height.takeIf { it > 0f } ?: 1f

        fun endWord() {
            if (word.isNotEmpty() && right > left && bottom > top) {
                val l = (left / width).coerceIn(0f, 1f)
                val t = (top / height).coerceIn(0f, 1f)
                val r = (right / width).coerceIn(0f, 1f)
                val b = (bottom / height).coerceIn(0f, 1f)
                words += OcrWord(
                    text = word.toString(),
                    corners = listOf(Point(l, t), Point(r, t), Point(r, b), Point(l, b)),
                    confidence = 1f,
                    lineIndex = lines.size,
                )
            }
            word.clear()
            left = Float.MAX_VALUE
            top = Float.MAX_VALUE
            right = -Float.MAX_VALUE
            bottom = -Float.MAX_VALUE
        }

        fun endLine() {
            endWord()
            if (words.isNotEmpty()) lines += OcrLine(words)
            words = ArrayList()
        }

        for (i in 0 until text.size) {
            val code = text.codePoints[i]
            when {
                code == PdfPageText.NEWLINE -> {
                    endLine()
                }

                Character.isWhitespace(code) || Character.isSpaceChar(code) -> {
                    endWord()
                }

                else -> {
                    word.appendCodePoint(code)
                    val box = text.box(i)
                    if (!box.isEmpty) {
                        left = minOf(left, box.left)
                        top = minOf(top, box.top)
                        right = maxOf(right, box.right)
                        bottom = maxOf(bottom, box.bottom)
                    }
                }
            }
        }
        endLine()
        return OcrPageResult(
            pageId = pdfPageIndexId(documentId, index),
            lines = lines,
            languageTag = "und",
            engine = ENGINE,
            engineVersion = ENGINE_VERSION,
        )
    }

    /** The "engine" a PDF's own text is recorded as having come from, so it is never mistaken for a recogniser's reading. */
    const val ENGINE = "pdf-text-layer"
    const val ENGINE_VERSION = "1"

    private val SPACES = Regex("[ \t ]+")
}

/**
 * Whether a document's title is a name a machine gave the file rather than one a person chose (A9-D02): `scan_0012`, `IMG_20261029`,
 * `Document (3)`, `untitled`, a date stamp or a long hex id. Such a title may be replaced by a name read from the document's text; any
 * other title is the person's and is kept.
 */
object GeneratedNames {
    private val GENERATED = listOf(
        // Camera, scanner and app defaults, with or without a number or date after them.
        Regex(
            """(?i)^(scan|scanned|scansione|escaneo|img|image|photo|pxl|dsc|dscn|doc|document|documento|dokument|file|download|""" +
                """untitled|unnamed|new document|print|printout|output|outfile|camscanner|cs|adobe scan|genius scan|microsoft lens|""" +
                """office lens|attachment|pdf)(?!\p{L})[\s_\-.:()\d]*$""",
        ),
        // Only digits, dates, times and separators.
        Regex("""^[\s_\-.:()\d]+$"""),
        // A long hex or UUID-like id.
        Regex("""(?i)^[0-9a-f\-_]{16,}$"""),
    )

    fun looksGenerated(title: String): Boolean {
        val stem = title.trim()
        if (stem.isEmpty()) return true
        return GENERATED.any { it.matches(stem) }
    }
}
