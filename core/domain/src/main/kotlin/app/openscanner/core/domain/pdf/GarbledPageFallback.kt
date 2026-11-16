// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.cache.BudgetCache
import app.openscanner.engine.pdf.structure.toPdfPageText
import app.openscanner.engine.pdf.text.GarbledTextDetector
import app.openscanner.engine.pdf.text.TextLayerState
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The OCR text of a page whose own text is unusable, for the viewer (M3 5.2, FR-OCR-008).
 *
 * [replacement] answers only for a page the [GarbledTextDetector] calls garbled. It renders the page, reads it with the active
 * recogniser, and keeps the result in a cache, so search and selection on the same page read it once. The cache is bounded by the
 * characters it holds rather than by pages, so a search over a long scanned document keeps every page's reading instead of
 * reading each page again on every query; a page the recogniser found no text on is remembered too. A page that cannot be
 * rendered or read, or a device with no recogniser, gets no replacement: the page keeps its own text, and nothing is invented.
 */
class GarbledPageFallback(
    private val dispatchers: AppDispatchers,
    private val rasterizer: DocumentRasterizer,
    private val recognizers: RecognizerRegistry,
) {
    private val mutex = Mutex()
    /** Guarded by [mutex]: each page's reading, or [Reading.NoText] for a page the recogniser read and found nothing on. */
    private val cache = BudgetCache<String, Reading>(budget = CACHE_CHARACTERS, sizeOf = { it.weight })

    /** The replacement text of page [index] of [file], or null when the page's own text is usable or cannot be replaced. */
    suspend fun replacement(file: File, index: Int, original: PdfPageText, pageSize: PdfSize): PdfPageText? {
        if (GarbledTextDetector.stateOf(original) != TextLayerState.GARBLED) return null
        // The file's length and time are part of the key: an in-place save that keeps the page count and size still changes the page
        // at this index, and its old reading must not be served for the new page.
        val key = "${file.absolutePath}#$index#${file.length()}@${file.lastModified()}#${pageSize.width}x${pageSize.height}"
        when (val known = mutex.withLock { cache[key] }) {
            is Reading.Text -> return known.text
            Reading.NoText -> return null
            null -> Unit
        }
        val recognizer = recognizers.active() ?: return null
        val read = withContext(dispatchers.io) { read(file, index, recognizer) }
        val reading = when (read) {
            is ReadOutcome.Read -> Reading.Text(read.result.toPdfPageText(pageSize))

            ReadOutcome.NoText -> Reading.NoText

            // A render or read that failed may work next time (a worker restarted, memory freed), so it is not remembered.
            ReadOutcome.Failed -> return null
        }
        mutex.withLock { cache.put(key, reading) }
        return (reading as? Reading.Text)?.text
    }

    private suspend fun read(file: File, index: Int, recognizer: TextRecognizer): ReadOutcome {
        return try {
            val picture = rasterizer.render(file, index, OCR_DPI, OCR_MAX_EDGE_PX) ?: return ReadOutcome.Failed
            val request = OcrRequest(
                jpeg = picture.jpeg,
                pageId = index.toString(),
                languageTags = listOf(Locale.getDefault().toLanguageTag()),
            )
            when (val outcome = recognizer.recognize(request)) {
                is OcrOutcome.Recognised -> ReadOutcome.Read(outcome.result)
                OcrOutcome.NoText -> ReadOutcome.NoText
                is OcrOutcome.Failed -> ReadOutcome.Failed
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ReadOutcome.Failed
        }
    }

    /** What reading a page gave: its text, no text at all, or a failure. */
    private sealed interface ReadOutcome {
        class Read(val result: app.openscanner.engine.ocr.OcrPageResult) : ReadOutcome

        data object NoText : ReadOutcome

        data object Failed : ReadOutcome
    }

    /** A page's cached reading, weighed by its characters (one for a page with none, so it still counts). */
    private sealed interface Reading {
        val weight: Long

        class Text(val text: PdfPageText) : Reading {
            override val weight: Long get() = text.size.toLong() + 1
        }

        data object NoText : Reading {
            override val weight: Long get() = 1
        }
    }

    private companion object {
        /**
         * The characters the cache holds across pages. A character costs about 20 bytes (its code and box), so this is about
         * 10 MB, enough for a few hundred scanned pages of ordinary text.
         */
        const val CACHE_CHARACTERS = 500_000L
        const val OCR_DPI = 300
        const val OCR_MAX_EDGE_PX = 3400
    }
}

/**
 * A document whose garbled pages read their OCR text instead (M3 5.2, FR-OCR-008). Everything else is the wrapped document: the
 * pages, outline, links and tiles are its own. [onReplaced] is told each page whose text was replaced, so the viewer can say so.
 */
class FallbackPdfDocument(
    private val delegate: PdfDocument,
    private val file: File,
    private val fallback: GarbledPageFallback,
    private val onReplaced: (Int) -> Unit = {},
) : PdfDocument {
    override val pageCount: Int get() = delegate.pageCount

    override suspend fun pageSize(index: Int): PdfSize = delegate.pageSize(index)

    override suspend fun pageLabel(index: Int): String = delegate.pageLabel(index)

    override suspend fun outline(): List<PdfOutlineItem> = delegate.outline()

    override suspend fun links(index: Int): List<PdfLink> = delegate.links(index)

    override suspend fun renderTile(request: TileRequest): RenderedTile? = delegate.renderTile(request)

    override suspend fun pageText(index: Int): PdfPageText {
        val original = delegate.pageText(index)
        val replacement = fallback.replacement(file, index, original, delegate.pageSize(index)) ?: return original
        onReplaced(index)
        // The pictures stay where they were: the reading themes still need them after the text is replaced.
        return PdfPageText(replacement.codePoints, replacement.boxes, original.images)
    }

    override suspend fun close() = delegate.close()
}
