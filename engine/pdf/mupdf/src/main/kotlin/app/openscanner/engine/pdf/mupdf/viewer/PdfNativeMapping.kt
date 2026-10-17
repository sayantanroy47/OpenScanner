// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * Turns the flat arrays the JNI returns into the engine's types (M3 3.1: outline, link and text mapping).
 *
 * Pure Kotlin with no native call, so every shape the native side can produce is covered by a host test. A malformed array is
 * read as far as it is whole and no further: a damaged entry is dropped, never a crash, because a PDF that MuPDF can open but
 * whose outline is odd must still open.
 */
internal object PdfNativeMapping {
    /** Four objects per entry: title, depth, page (-1 when none), external address (or null). */
    fun outline(raw: Array<Any?>): List<PdfOutlineItem> {
        val items = ArrayList<PdfOutlineItem>(raw.size / OUTLINE_STRIDE)
        var at = 0
        while (at + OUTLINE_STRIDE <= raw.size) {
            val title = raw[at] as? String
            val depth = raw[at + 1] as? Int
            val page = raw[at + 2] as? Int
            val uri = raw[at + 3] as? String
            if (title != null && depth != null && page != null) {
                items += PdfOutlineItem(
                    title = title.trim(),
                    depth = depth.coerceAtLeast(0),
                    target = target(page, uri),
                )
            }
            at += OUTLINE_STRIDE
        }
        return items
    }

    /** Three objects per link: the box (float[4]), the address, and the page it leads to (-1 when outside the document). */
    fun links(raw: Array<Any?>): List<PdfLink> {
        val links = ArrayList<PdfLink>(raw.size / LINK_STRIDE)
        var at = 0
        while (at + LINK_STRIDE <= raw.size) {
            val box = raw[at] as? FloatArray
            val uri = raw[at + 1] as? String
            val page = raw[at + 2] as? Int
            if (box != null && box.size == 4 && page != null) {
                val target = target(page, uri)
                if (target != null) {
                    links += PdfLink(
                        bounds = PdfRect(box[0], box[1], box[2], box[3]),
                        target = target,
                    )
                }
            }
            at += LINK_STRIDE
        }
        return links
    }

    /**
     * The characters of a page: the code points and the boxes, then (from M3 3.2) the boxes of the pictures on the page. A page
     * with no pictures may come back with only the first two. Anything else, including the empty array the JNI returns when a page
     * cannot be read, is an empty page.
     */
    fun pageText(raw: Array<Any?>): PdfPageText {
        if (raw.size !in 2..4) return PdfPageText.EMPTY
        val codes = raw[0] as? IntArray ?: return PdfPageText.EMPTY
        val boxes = raw[1] as? FloatArray ?: return PdfPageText.EMPTY
        if (boxes.size != codes.size * 4) return PdfPageText.EMPTY
        val images = if (raw.size >= 3) images(raw[2] as? FloatArray) else emptyList()
        // The bold flags come one byte a character, 1 for bold; a damaged array gives none, so no character is bold.
        val bold = (raw.getOrNull(3) as? ByteArray)?.takeIf { it.size == codes.size }
            ?.let { flags -> BooleanArray(flags.size) { flags[it].toInt() != 0 } }
            ?: BooleanArray(0)
        return PdfPageText(codes, boxes, images, bold)
    }

    /** The pictures of a page: four floats each. A damaged or empty array gives none; an empty box is dropped. */
    fun images(raw: FloatArray?): List<PdfRect> {
        if (raw == null) return emptyList()
        val images = ArrayList<PdfRect>(raw.size / IMAGE_STRIDE)
        var at = 0
        while (at + IMAGE_STRIDE <= raw.size) {
            val rect = PdfRect(raw[at], raw[at + 1], raw[at + 2], raw[at + 3])
            if (!rect.isEmpty) images += rect
            at += IMAGE_STRIDE
        }
        return images
    }

    /**
     * Where an entry leads: a page of this document when [page] is one, else the outside address when there is one, else
     * nowhere.
     */
    fun target(page: Int, uri: String?): PdfLinkTarget? = when {
        page >= 0 -> PdfLinkTarget.Page(page)
        !uri.isNullOrBlank() -> PdfLinkTarget.External(uri.trim())
        else -> null
    }

    private const val OUTLINE_STRIDE = 4
    private const val LINK_STRIDE = 3
    private const val IMAGE_STRIDE = 4
}
