// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfWord
import java.util.Locale

/**
 * The invisible text of a page as a content stream (FR-OCR-004): each word is one run, drawn in render mode 3, which paints
 * nothing but leaves every glyph selectable and searchable.
 *
 * A run is placed at its box's bottom-left, sized to the box's height, and squeezed or stretched horizontally (`Tz`) so the run
 * is as wide as the box, which is what the interop measure (IoU of the extracted word box against the recognised one) compares.
 * The strings are `<hex>` UTF-16BE, two bytes per code, to match the font's `Identity-H` encoding ([GlyphlessFont]).
 *
 * Shared by the writer, which draws the text into a new page, and the editor, which adds it to an existing one, so both produce
 * the same runs for the same words. The runs are in display space (the page as rendered, origin at the bottom-left of what is
 * shown); the editor's native side prefixes the inverse of the page's display transform, so a page with /Rotate or a box that
 * does not start at 0,0 still gets its text over the picture.
 */
internal object InvisibleTextStream {
    /**
     * The `BT ... ET` block for [words] on a page of [widthPt] by [heightPt] points, drawn with the font resource [font]. Empty
     * when no word has a character that draws anything.
     */
    fun of(pageWidthPt: Float, pageHeightPt: Float, words: List<PdfWord>, font: String): String {
        val runs = words.filter { word ->
            word.text.any { !it.isWhitespace() && !GlyphlessFont.advancesNothing(it.code) }
        }
        if (runs.isEmpty()) return ""
        val out = StringBuilder(64 + runs.size * 48)
        out.append("BT\n3 Tr\n")
        runs.forEach { word ->
            val runHeightPt = (word.bottom - word.top).coerceAtLeast(MIN_FRACTION) * pageHeightPt
            val runWidthPt = (word.right - word.left).coerceAtLeast(MIN_FRACTION) * pageWidthPt
            val x = word.left * pageWidthPt
            // PDF's origin is the bottom-left; the word boxes are measured from the top-left.
            val y = (1f - word.bottom) * pageHeightPt
            val shown = PageContent.visualOrder(word.text)
            // Marks and the halves of surrogate pairs advance nothing (GlyphlessFont.zeroWidthRanges).
            val codes = shown.count { !GlyphlessFont.advancesNothing(it.code) }
            // Every character advances one em (GlyphlessFont.ADVANCE), so the run is `codes` ems at the font size;
            // Tz scales that to the box's width.
            val scale = runWidthPt / (runHeightPt * codes) * 100f
            out.append("1 0 0 1 ").append(x.fmt()).append(' ').append(y.fmt()).append(" Tm\n")
            out.append(scale.coerceIn(MIN_SCALE, MAX_SCALE).fmt()).append(" Tz\n")
            out.append('/').append(font).append(' ').append(runHeightPt.fmt()).append(" Tf\n")
            out.append('<')
            shown.forEach { out.append(String.format(Locale.US, "%04X", it.code)) }
            out.append("> Tj\n")
        }
        out.append("ET\n")
        return out.toString()
    }

    /** Three decimal places with a dot: a PDF number never uses a locale's decimal comma. */
    private fun Float.fmt(): String = String.format(Locale.US, "%.3f", this)

    private const val MIN_FRACTION = 0.0001f
    private const val MIN_SCALE = 1f
    private const val MAX_SCALE = 10_000f
}
