// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import java.util.Locale

/**
 * One page's content stream (M1 1.11-03): the picture, then the invisible text over it.
 *
 * The picture is the image XObject `/Im0` stretched over the whole page. The text is the [InvisibleTextStream] block drawn with
 * the font resource `/F1`. Nothing here depends on the clock or on iteration order that is not fixed, so the same input is the
 * same bytes.
 */
internal object PageContent {
    fun of(page: PdfPageImage, words: List<PdfWord>): ByteArray {
        val out = StringBuilder(256 + words.size * 48)
        out.append("q\n")
        out.append(page.widthPt.fmt()).append(" 0 0 ").append(page.heightPt.fmt()).append(" 0 0 cm\n")
        out.append("/Im0 Do\nQ\n")
        out.append(InvisibleTextStream.of(page.widthPt, page.heightPt, words, "F1"))
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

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
