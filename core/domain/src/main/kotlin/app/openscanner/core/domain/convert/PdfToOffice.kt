// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.office.OfficeExport
import app.openscanner.engine.office.OfficeFile
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.office.OfficeLanguage
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.structure.toLayoutPage
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Turns the pages of a PDF into an office document (M5 5.3, FR-CNV-006, 008, 009, 010): DOCX, PPTX, HTML, Markdown, JSON or EPUB.
 *
 * The text comes from the PDF's own text layer, read through the document engine, so a born-digital PDF keeps its words, its bold
 * lines and its positions. A figure is cut from the page's picture, which the document rasterizer draws.
 *
 * A page with no text layer (a scan) is read with the active recogniser while the document is made, one page at a time, so a scanned
 * PDF converts in one step (A5-009). The text can also be read first with [recognise], so the person checks it before the document is
 * written (G-005); [export] then writes that reading and reads nothing again.
 *
 * The file is written to [output] as one document and the stream is closed when it is finished, which is what tells a document
 * provider the file is complete.
 */
class PdfToOffice(
    private val rasterizer: DocumentRasterizer,
    private val pdfEngine: PdfEngine,
    private val builder: OfficeDocumentBuilder,
    private val recognizers: RecognizerRegistry,
    private val dispatchers: AppDispatchers,
    /** The device's language as a BCP 47 tag: the last resort for the language of a document. */
    private val deviceLanguage: () -> String = { Locale.getDefault().toLanguageTag() },
) {
    /** How many pages [file] has, or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int = withContext(dispatchers.io) { rasterizer.pageCount(file) }

    /** Why a file with no pages could not be read: a password it needs, damage, or no pages. Asked once [pageCount] is 0 (A5-019). */
    suspend fun failureOf(file: File): ConversionFailure = withContext(dispatchers.io) { rasterizer.unopenableFailure(file) }

    /** Whether this build has a recogniser that can read the text of scanned pages. */
    fun canRecognise(): Boolean = recognizers.active() != null

    /**
     * Reads the text of the scanned pages among [pages] with the active recogniser, and returns it for review before anything is written
     * (G-005). A page with a text layer of its own is not read. [onProgress] is told `(pages read, pages to read)`.
     */
    suspend fun recognise(
        file: File,
        pages: PageRange,
        languageTags: List<String> = defaultLanguageTags(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ScanReading = withContext(dispatchers.io) {
        val indices = selectedPages(file, pages)
        rasterizer.withPages(file) { renderer ->
            val read = readPages(file, indices, renderer, reuse = null, languageTags = languageTags, onProgress = onProgress)
            ScanReading(read.scanned, languageTags.firstOrNull() ?: defaultLanguageTags().first())
        }
    }

    /**
     * Writes the selected [pages] of [file] as [format] to [output], named from [baseName], and returns the file it wrote. [created] is
     * the ISO-8601 instant the document is stamped with, given by the caller so the writers never read the clock. [onProgress] is told
     * `(pages read, pages to read)` as the text of each page is read, a scanned page's recognition included.
     *
     * [scan] is the text of the scanned pages as [recognise] read it and the person reviewed it: those pages are written from it and are not
     * read again. A scanned page that [scan] does not hold is read now.
     *
     * [output] is closed on every path, a refusal included, so the destination the document provider opened is always finished.
     */
    suspend fun export(
        file: File,
        baseName: String,
        format: OfficeFormat,
        pages: PageRange,
        created: String,
        output: OutputStream,
        scan: ScanReading? = null,
        languageTags: List<String> = defaultLanguageTags(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OfficeFile = withContext(dispatchers.io) {
        output.use { sink ->
            // A count of 0 is a file that could not be opened (a password, or damage), not a document with nothing in it.
            val count = rasterizer.pageCount(file)
            if (count <= 0) throw ConversionException(rasterizer.unopenableFailure(file))
            val indices = pages.indices(count)
            if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)

            // The pictures are drawn while the document is built, so the rasterizer holds the file open across the build: one parse
            // for all the figures rather than one a page.
            val document = rasterizer.withPages(file) { renderer ->
                val read = readPages(file, indices, renderer, reuse = scan, languageTags = languageTags, onProgress = onProgress)
                if (read.sources.none { it.lines.lines.isNotEmpty() }) {
                    // A scan the recogniser could not read is a failure to report, not a document that has no text in it.
                    throw ConversionException(if (read.failed > 0) ConversionFailure.RECOGNITION_FAILED else ConversionFailure.NO_TEXT)
                }
                // The language is the recogniser's when any text came from it, else the script of the text, else the device's.
                val ocrLanguage = if (read.recognised) scan?.languageTag ?: languageTags.firstOrNull() else null
                builder.build(
                    title = baseName,
                    created = created,
                    language = OfficeLanguage.detect(textOf(read.sources), ocrLanguage, deviceLanguage()),
                    tags = emptyList(),
                    pages = read.sources,
                )
            }
            val written = OfficeExport.deliverable(format, document, baseName)
            sink.write(written.bytes)
            written
        }
    }

    /** The indices of the pages [pages] selects in [file]; throws when the file cannot be opened or nothing is selected. */
    private suspend fun selectedPages(file: File, pages: PageRange): List<Int> {
        val count = rasterizer.pageCount(file)
        if (count <= 0) throw ConversionException(rasterizer.unopenableFailure(file))
        val indices = pages.indices(count)
        if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)
        return indices
    }

    /**
     * The text, size and picture of each page in [indices]. A page is read from the PDF's own layer when it has one. A page without one
     * is taken from [reuse] when that holds it, and otherwise read with the recogniser. [onProgress] is told after each page.
     *
     * A page the recogniser cannot read is an empty page and is counted in [PagesRead.failed], so a document of such pages is reported
     * as a failure rather than written with nothing in it.
     */
    private suspend fun readPages(
        file: File,
        indices: List<Int>,
        pictures: PageRenderer,
        reuse: ScanReading?,
        languageTags: List<String>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): PagesRead {
        val document = pdfEngine.open(PdfSource.FilePath(file))
        try {
            val sources = ArrayList<OfficeSourcePage>(indices.size)
            val scanned = ArrayList<ScannedPage>()
            var failed = 0
            var recognised = false
            indices.forEachIndexed { position, index ->
                currentCoroutineContext().ensureActive()
                val size = document.pageSize(index)
                val text = document.pageText(index)
                val own = text.toLayoutPage(size)
                val stamped = own.lines.isNotEmpty() && isStampedScan(text, size)
                if (own.lines.isNotEmpty() && !stamped) {
                    sources += OfficeSourcePage(
                        lines = own,
                        widthPt = size.width,
                        heightPt = size.height,
                        picture = { pictures.render(index, FIGURE_DPI, MAX_LONG_EDGE_PX)?.jpeg },
                    )
                } else {
                    val reviewed = reuse?.page(index)
                    val page = if (reviewed != null) {
                        recognised = true
                        reviewed
                    } else {
                        when (val outcome = recognisePage(pictures, index, size, languageTags)) {
                            is PageOutcome.Read -> {
                                scanned += outcome.page
                                recognised = true
                                outcome.page
                            }

                            PageOutcome.Blank -> {
                                null
                            }

                            PageOutcome.Failed -> {
                                failed++
                                null
                            }
                        }
                    }
                    // A scanned page has no figures of its own, so its picture is never drawn. A stamped scan keeps the lines of its own
                    // layer (a Bates number, a page number) and adds the words the recogniser read that are not on them (A5-021).
                    sources += OfficeSourcePage(
                        lines = if (stamped)
                            LayoutPage(mergeStamped(own.lines, page?.layout?.lines.orEmpty()))
                        else
                            page?.layout
                                ?: LayoutPage(emptyList()),
                        widthPt = size.width,
                        heightPt = size.height,
                        picture = { null },
                    )
                }
                onProgress(position + 1, indices.size)
            }
            return PagesRead(sources, scanned, failed, recognised)
        } finally {
            document.close()
        }
    }

    /**
     * One scanned page read with the recogniser, drawn at the recogniser's resolution. A page with no text is [PageOutcome.Blank]; a page
     * that cannot be drawn or read is [PageOutcome.Failed]. A device with no recogniser reads every page as blank.
     */
    private suspend fun recognisePage(
        pictures: PageRenderer,
        index: Int,
        size: PdfSize,
        languageTags: List<String>,
    ): PageOutcome {
        val recogniser = recognizers.active() ?: return PageOutcome.Blank
        return try {
            val picture = pictures.render(index, OCR_DPI, OCR_MAX_EDGE_PX) ?: return PageOutcome.Failed
            val request = OcrRequest(jpeg = picture.jpeg, pageId = index.toString(), languageTags = languageTags)
            when (val outcome = recogniser.recognize(request)) {
                is OcrOutcome.Recognised -> {
                    val page = scannedPageOf(index, size.width, size.height, outcome.result)
                    if (page.layout.lines.isEmpty()) PageOutcome.Blank else PageOutcome.Read(page)
                }

                OcrOutcome.NoText -> {
                    PageOutcome.Blank
                }

                is OcrOutcome.Failed -> {
                    PageOutcome.Failed
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PageOutcome.Failed
        }
    }

    /** The text of every source page with its lines joined: what the document's language is read from. */
    private fun textOf(sources: List<OfficeSourcePage>): String =
        sources.joinToString("\n") { source -> source.lines.lines.joinToString(" ") { it.text } }

    /**
     * What reading the pages gave: a source for each page, the scanned pages the recogniser read this time, how many failed, and whether
     * any page's text came from the recogniser (this time or in [ScanReading]).
     */
    private class PagesRead(
        val sources: List<OfficeSourcePage>,
        val scanned: List<ScannedPage>,
        val failed: Int,
        val recognised: Boolean,
    )

    /** What the recogniser made of one scanned page. */
    private sealed interface PageOutcome {
        class Read(val page: ScannedPage) : PageOutcome

        data object Blank : PageOutcome

        data object Failed : PageOutcome
    }

    private companion object {
        /** The resolution a figure is cut from: sharp enough to read a chart, small enough to hold in memory on a phone. */
        const val FIGURE_DPI = 150

        /** The long edge a page picture is drawn to, which caps a poster-sized page as the rasterizer does. */
        const val MAX_LONG_EDGE_PX = 2480

        /** The resolution a scanned page is read at: 300 DPI, capped on the long edge, as the other recognition paths read a page. */
        const val OCR_DPI = 300
        const val OCR_MAX_EDGE_PX = 3400
    }
}

/**
 * Whether a page is a scan with a stamp or a page number of its own (A5-021): a picture covers at least [PAGE_PICTURE_SHARE] of the page
 * and the text layer covers less than [STAMP_TEXT_SHARE] of it. Such a page is read with the recogniser as a scan is, because its picture is
 * the page, and its own text is only the stamp. A born-digital page has text across the page, so it is not one.
 */
internal fun isStampedScan(text: PdfPageText, size: PdfSize): Boolean {
    val pageArea = size.width * size.height
    if (pageArea <= 0f) return false
    if (text.images.none { it.width * it.height >= PAGE_PICTURE_SHARE * pageArea }) return false
    var covered = 0f
    for (index in 0 until text.size) {
        val box = text.box(index)
        if (!box.isEmpty) covered += box.width * box.height
    }
    return covered < STAMP_TEXT_SHARE * pageArea
}

/**
 * The lines of a stamped page: the lines of its own text layer, and each recognised line that does not sit on one of them (more than half of
 * the smaller of the two boxes is shared). The recognised words of the stamp itself are therefore not written twice.
 */
internal fun mergeStamped(own: List<LayoutLine>, recognised: List<LayoutLine>): List<LayoutLine> =
    own + recognised.filterNot { line -> own.any { shares(it, line) } }

private fun shares(a: LayoutLine, b: LayoutLine): Boolean {
    val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
    val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    if (width <= 0f || height <= 0f) return false
    val smaller = minOf(a.width * a.height, b.width * b.height)
    return smaller > 0f && width * height > SHARED_BOX_SHARE * smaller
}

/** The share of a page a picture must cover to be the page of a scan (A5-021). Tuned on the fixtures; see the note on the stamp fixtures. */
private const val PAGE_PICTURE_SHARE = 0.8f

/** The share of a page the text layer may cover and still be only a stamp (A5-021). */
private const val STAMP_TEXT_SHARE = 0.02f

/** The share of the smaller of two boxes that must be common for the two lines to be the same words. */
private const val SHARED_BOX_SHARE = 0.5f

/** The device's language, as the one tag the recogniser is asked for by default. */
internal fun defaultLanguageTags(): List<String> = listOf(Locale.getDefault().toLanguageTag())
