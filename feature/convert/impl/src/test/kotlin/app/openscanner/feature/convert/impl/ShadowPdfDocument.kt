// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.createBitmap
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.OutputStream

/**
 * The platform's PDF writer under Robolectric, for the flowed-text conversions. Robolectric 4.17 ships no native PDF library, so the real
 * [PdfDocument] has no place to put a page and throws on the first one. This stands in for it: it keeps the pages a writer starts and
 * finishes, and writes a PDF that names each of them, which is what these tests check (the page count and that the bytes are a PDF).
 *
 * The same shadow is used by the layout tests in `engine:flow` and the conversion tests in `core:domain`; it is copied here because that
 * source set is not shared with this module.
 */
@Implements(PdfDocument::class)
class ShadowPdfDocument {
    private val finished = ArrayList<PdfDocument.PageInfo>()
    private var pending: PdfDocument.Page? = null

    @Implementation
    fun __constructor__() {}

    @Implementation
    fun startPage(pageInfo: PdfDocument.PageInfo): PdfDocument.Page {
        check(pending == null) { "The page before has not been finished" }
        val page = newPage(pageInfo)
        pending = page
        return page
    }

    @Implementation
    fun finishPage(page: PdfDocument.Page) {
        check(page === pending) { "Only the page that was started can be finished" }
        finished += page.info
        pending = null
    }

    @Implementation
    fun writeTo(out: OutputStream) {
        check(pending == null) { "A page has not been finished" }
        val objects = finished.indices.joinToString("") { "${it + 1} 0 obj << /Type /Page >> endobj\n" }
        out.write("%PDF-1.4\n$objects%%EOF\n".toByteArray(Charsets.US_ASCII))
    }

    @Implementation
    fun close() {}

    /** A page over a one-pixel canvas: drawing is clipped to the page's own lines, so the canvas needs no more than that. */
    private fun newPage(pageInfo: PdfDocument.PageInfo): PdfDocument.Page {
        val constructor = PdfDocument.Page::class.java.getDeclaredConstructor(Canvas::class.java, PdfDocument.PageInfo::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(Canvas(createBitmap(1, 1, Bitmap.Config.ARGB_8888)), pageInfo)
    }
}
