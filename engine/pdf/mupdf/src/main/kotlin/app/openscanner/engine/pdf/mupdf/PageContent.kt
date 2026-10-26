// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import java.util.Locale

/**
 * One page's content stream (M1 1.11-03): the picture, then the invisible text over it.
 *
 * The picture is the image XObject `/Im0`, contained in the page at its own shape (see [pictureBox]). The text is the
 * [InvisibleTextStream] block drawn with the font resource `/F1`, over the picture's box. Nothing here depends on the clock or
 * on iteration order that is not fixed, so the same input is the same bytes.
 */
internal object PageContent {
    fun of(page: PdfPageImage, words: List<PdfWord>): ByteArray {
        val box = pictureBox(page)
        val out = StringBuilder(256 + words.size * 48)
        out.append("q\n")
        out.append(box.width.fmt()).append(" 0 0 ").append(box.height.fmt())
        if (box.left == 0f && box.bottom == 0f) {
            out.append(" 0 0 cm\n")
        } else {
            out.append(' ').append(box.left.fmt()).append(' ').append(box.bottom.fmt()).append(" cm\n")
        }
        out.append("/Im0 Do\nQ\n")
        // The words are fractions of the picture, so they are laid over the picture's box rather than the paper's.
        val text = InvisibleTextStream.of(box.width, box.height, words, "F1")
        if (box.left == 0f && box.bottom == 0f) {
            out.append(text)
        } else if (text.isNotEmpty()) {
            out.append("q\n1 0 0 1 ").append(box.left.fmt()).append(' ').append(box.bottom.fmt()).append(" cm\n")
            out.append(text).append("Q\n")
        }
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

    /** Where the picture sits on the page, in points from the bottom-left corner. */
    internal class Box(val left: Float, val bottom: Float, val width: Float, val height: Float)

    /**
     * The picture contained in the page, centred, at its own shape. A page whose paper is the picture's own shape (the usual
     * case) is filled exactly; a page on a named paper of another shape (an A4 export of a receipt) is letterboxed, where it
     * used to be stretched to the paper.
     */
    internal fun pictureBox(page: PdfPageImage): Box {
        val pageW = page.widthPt
        val pageH = page.heightPt
        if (page.widthPx <= 0 || page.heightPx <= 0 || pageW <= 0f || pageH <= 0f) return Box(0f, 0f, pageW, pageH)
        val pictureAspect = page.widthPx.toFloat() / page.heightPx
        val pageAspect = pageW / pageH
        // Within half a percent the shapes are the same: rounding in a size, not a different shape.
        if (kotlin.math.abs(pictureAspect / pageAspect - 1f) < SAME_SHAPE) return Box(0f, 0f, pageW, pageH)
        return if (pictureAspect > pageAspect) {
            val height = pageW / pictureAspect
            Box(0f, (pageH - height) / 2f, pageW, height)
        } else {
            val width = pageH * pictureAspect
            Box((pageW - width) / 2f, 0f, width, pageH)
        }
    }

    private const val SAME_SHAPE = 0.005f

    /**
     * The word as a viewer expects to find it in a content stream: in the order it is drawn, left to right.
     *
     * A right-to-left word (Arabic, Hebrew) is read in logical order but drawn in the opposite one, and a PDF stores the
     * drawn order; the viewer's own bidirectional pass turns it back into logical order when text is selected or searched.
     * Written in logical order it would come back reversed. Combining marks stay after the letter they belong to.
     */
    fun visualOrder(text: String): String {
        var rtl = 0
        var ltr = 0
        text.codePoints().forEach { cp ->
            when (Character.getDirectionality(cp)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
                else -> Unit
            }
        }
        if (rtl <= ltr) return text
        val clusters = ArrayList<StringBuilder>()
        text.codePoints().forEach { cp ->
            val mark = Character.getType(cp) == Character.NON_SPACING_MARK.toInt()
            if (mark && clusters.isNotEmpty()) {
                clusters.last().appendCodePoint(cp)
            } else {
                clusters.add(StringBuilder().appendCodePoint(cp))
            }
        }
        return clusters.asReversed().joinToString("")
    }

    /** Three decimal places with a dot: a PDF number never uses a locale's decimal comma. */
    private fun Float.fmt(): String = String.format(Locale.US, "%.3f", this)
}
