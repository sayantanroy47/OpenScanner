// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.edit.PdfEditException
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.OutlineLinks
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.structure.PageLabels
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSize
import kotlinx.coroutines.withContext
import java.io.File

/** The name the editor draws its text font under on each page. Must match `EDIT_FONT_NAME` in mupdf_structure_jni.c. */
private const val EDIT_FONT = "OSF1"

/**
 * The MuPDF editor (M3 5.2, ADR-0002): opens a file for editing and writes its changes back with an incremental save.
 *
 * Opening reads the file's page count, so a file MuPDF cannot read fails here rather than in the middle of an edit. The text
 * font is made in the document the first time text is added to it.
 */
class MuPdfEditEngine(private val dispatchers: AppDispatchers) : PdfEditEngine {
    override suspend fun open(file: File): PdfEditor = open(file, null)

    /**
     * A file that needs a password is refused until [password] opens it (R10c-011): read without the key, its strings and streams would
     * be garbage, and an incremental save would write new objects under the wrong key. The password is used once and not kept.
     */
    override suspend fun open(file: File, password: String?): PdfEditor = withContext(dispatchers.io) {
        val handle = NativePdfStructure.open(file.absolutePath)
        if (handle == 0L) throw PdfEditException("the PDF editor could not start")
        if (NativePdfStructure.needsPassword(handle)) {
            val given = password.orEmpty()
            if (given.isEmpty()) {
                NativePdfStructure.close(handle)
                throw PdfOpenException(PdfOpenFailure.PASSWORD_REQUIRED)
            }
            if (!NativePdfStructure.authenticate(handle, given)) {
                NativePdfStructure.close(handle)
                throw PdfOpenException(PdfOpenFailure.WRONG_PASSWORD)
            }
        }
        val pages = NativePdfStructure.pageCount(handle)
        if (pages < 0) {
            val message = NativePdfStructure.lastError(handle)
            NativePdfStructure.close(handle)
            throw PdfEditException(message)
        }
        MuPdfStructureEditor(dispatchers, handle, pages, NativePdfStructure.encrypted(handle))
    }
}

/**
 * One file open for editing. Used from one place at a time: the calls are serialised by the caller, as the native handle
 * is not shared.
 */
class MuPdfStructureEditor internal constructor(
    private val dispatchers: AppDispatchers,
    private var handle: Long,
    override val pageCount: Int,
    override val encrypted: Boolean = false,
) : PdfEditor {
    private var fontMade = false

    override suspend fun addTextLayer(index: Int, words: List<PdfWord>, size: PdfSize) {
        require(index in 0 until pageCount) { "There is no page $index to add text to" }
        val stream = InvisibleTextStream.of(size.width, size.height, words, EDIT_FONT)
        if (stream.isEmpty()) return
        withContext(dispatchers.io) {
            val open = live()
            if (!fontMade) {
                check0(
                    NativePdfStructure.makeFont(
                        open,
                        GlyphlessFont.program,
                        GlyphlessFont.cidToGid,
                        GlyphlessFont.toUnicode,
                        GlyphlessFont.zeroWidthRanges,
                    ),
                )
                fontMade = true
            }
            check0(NativePdfStructure.addTextLayer(open, index, stream.toByteArray(Charsets.US_ASCII)))
        }
    }

    override suspend fun replaceOutline(entries: List<OutlineEntry>) {
        withContext(dispatchers.io) {
            val open = live()
            val links = OutlineLinks.of(entries)
            val titles = Array(entries.size) { entries[it].title.toByteArray(Charsets.UTF_8) }
            val pages = IntArray(entries.size) { entries[it].pageIndex }
            check0(NativePdfStructure.setOutline(open, titles, pages, nativeOutlineLinks(links, entries.size)))
        }
    }

    override suspend fun replacePageLabels(ranges: List<PageLabelRange>) {
        withContext(dispatchers.io) {
            val open = live()
            val normal = PageLabels.normalise(ranges, pageCount)
            check0(
                NativePdfStructure.setPageLabels(
                    open,
                    IntArray(normal.size) { normal[it].startPage },
                    IntArray(normal.size) { normal[it].style.code },
                    Array(normal.size) { normal[it].prefix.toByteArray(Charsets.UTF_8) },
                    IntArray(normal.size) { normal[it].firstNumber },
                ),
            )
        }
    }

    override suspend fun pageLabelRanges(): List<PageLabelRange> = withContext(dispatchers.io) {
        val raw = NativePdfStructure.readPageLabels(live())
        if (raw.size != 4) return@withContext emptyList()
        val starts = raw[0] as? IntArray ?: return@withContext emptyList()
        val styles = raw[1] as? IntArray ?: return@withContext emptyList()
        val prefixes = raw[2] as? Array<*> ?: return@withContext emptyList()
        val firsts = raw[3] as? IntArray ?: return@withContext emptyList()
        (starts.indices)
            .filter { starts[it] >= 0 && starts[it] < pageCount && firsts[it] >= 1 }
            .map { index ->
                PageLabelRange(
                    startPage = starts[index],
                    style = PageLabelStyle.fromCode(styles[index]),
                    prefix = (prefixes.getOrNull(index) as? String).orEmpty(),
                    firstNumber = firsts[index],
                )
            }
    }

    override suspend fun saveIncrementally() {
        withContext(dispatchers.io) {
            check0(NativePdfStructure.saveIncremental(live()))
        }
    }

    override suspend fun close() {
        withContext(dispatchers.io) {
            if (handle != 0L) {
                NativePdfStructure.close(handle)
                handle = 0L
            }
        }
    }

    private fun live(): Long {
        if (handle == 0L) throw PdfEditException("the editor is closed")
        return handle
    }

    /** Turns a native status into an exception carrying MuPDF's message. */
    private fun check0(status: Int) {
        if (status != 0) throw PdfEditException(NativePdfStructure.lastError(handle))
    }
}

/**
 * The outline's links in the layout the native writer reads: six runs of one value per entry (parent, previous, next, first,
 * last, descendants), then the top level's first, last and count.
 */
internal fun nativeOutlineLinks(links: OutlineLinks, count: Int): IntArray {
    val out = IntArray(6 * count + 3)
    links.parent.copyInto(out, 0)
    links.previous.copyInto(out, count)
    links.next.copyInto(out, 2 * count)
    links.first.copyInto(out, 3 * count)
    links.last.copyInto(out, 4 * count)
    links.descendants.copyInto(out, 5 * count)
    out[6 * count] = links.topFirst
    out[6 * count + 1] = links.topLast
    out[6 * count + 2] = links.topCount
    return out
}
