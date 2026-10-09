// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import java.util.Locale

/**
 * One page's content stream (M1 1.11-03): the picture, then the invisible text over it.
 *
 * The picture is the image XObject `/Im0` stretched over the whole page. The text is drawn in render mode 3, which paints
 * nothing but leaves every glyph selectable and searchable (FR-OCR-004). Each word is one run: placed at its box's
 * bottom-left, sized to the box's height, and squeezed or stretched horizontally (`Tz`) so the run is as wide as the box,
 * which is what the interop measure (IoU of the extracted word box against the recognised one) compares.
 *
 * The strings are `<hex>` UTF-16BE, two bytes per code, to match the font's `Identity-H` encoding ([GlyphlessFont]).
 * Nothing here depends on the clock or on iteration order that is not fixed, so the same input is the same bytes.
 */
internal object PageContent {
    fun of(page: PdfPageImage, words: List<PdfWord>): ByteArray {
        val out = StringBuilder(256 + words.size * 48)
        out.append("q\n")
        out.append(page.widthPt.fmt()).append(" 0 0 ").append(page.heightPt.fmt()).append(" 0 0 cm\n")
        out.append("/Im0 Do\nQ\n")
        val runs = words.filter { word ->
            word.text.any { !it.isWhitespace() && !GlyphlessFont.advancesNothing(it.code) }
        }
        if (runs.isNotEmpty()) {
            out.append("BT\n3 Tr\n")
            runs.forEach { word ->
                val heightPt = (word.bottom - word.top).coerceAtLeast(MIN_FRACTION) * page.heightPt
                val widthPt = (word.right - word.left).coerceAtLeast(MIN_FRACTION) * page.widthPt
                val x = word.left * page.widthPt
                // PDF's origin is the bottom-left; the word boxes are measured from the top-left.
                val y = (1f - word.bottom) * page.heightPt
                val shown = visualOrder(word.text)
                // Marks and the halves of surrogate pairs advance nothing (GlyphlessFont.zeroWidthRanges).
                val codes = shown.count { !GlyphlessFont.advancesNothing(it.code) }
                // Every character advances one em (GlyphlessFont.ADVANCE), so the run is `codes` ems at the font size;
                // Tz scales that to the box's width.
                val scale = widthPt / (heightPt * codes) * 100f
                out.append("1 0 0 1 ").append(x.fmt()).append(' ').append(y.fmt()).append(" Tm\n")
                out.append(scale.coerceIn(MIN_SCALE, MAX_SCALE).fmt()).append(" Tz\n")
                out.append("/F1 ").append(heightPt.fmt()).append(" Tf\n")
                out.append('<')
                shown.forEach { out.append(String.format(Locale.US, "%04X", it.code)) }
                out.append("> Tj\n")
            }
            out.append("ET\n")
        }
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

    private const val MIN_FRACTION = 0.0001f
    private const val MIN_SCALE = 1f
    private const val MAX_SCALE = 10_000f
}
