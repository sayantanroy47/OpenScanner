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
        runs.forEachIndexed { index, word ->
            val run = Run.of(word, pageWidthPt, pageHeightPt)
            val shown = PageContent.visualOrder(word.text)
            // Marks and the halves of surrogate pairs advance nothing (GlyphlessFont.zeroWidthRanges).
            val codes = shown.count { !GlyphlessFont.advancesNothing(it.code) }
            // Every character advances one em (GlyphlessFont.ADVANCE), so the run is `codes` ems at the font size;
            // Tz scales that to the box's length along the text.
            val scale = run.lengthPt / (run.sizePt * codes) * 100f
            out.append(run.matrix).append(' ').append(run.startX.fmt()).append(' ').append(run.startY.fmt()).append(" Tm\n")
            out.append(scale.coerceIn(MIN_SCALE, MAX_SCALE).fmt()).append(" Tz\n")
            out.append('/').append(font).append(' ').append(run.sizePt.fmt()).append(" Tf\n")
            out.append('<')
            shown.forEach { out.append(String.format(Locale.US, "%04X", it.code)) }
            out.append("> Tj\n")
            // A space between this word and the next one on the same line (A4a-014). Without it, copy and search in other readers
            // run the words together. The space is its own run at the word's end, so the word's own scale, and the box its
            // IoU is measured on, are unchanged.
            if (index + 1 < runs.size && sameLine(word, runs[index + 1])) {
                out.append(run.matrix).append(' ').append(run.endX.fmt()).append(' ').append(run.endY.fmt()).append(" Tm\n")
                out.append("100 Tz\n/").append(font).append(' ').append(run.sizePt.fmt()).append(" Tf\n")
                out.append("<").append(String.format(Locale.US, "%04X", SPACE_CODE)).append("> Tj\n")
            }
        }
        out.append("ET\n")
        return out.toString()
    }

    /**
     * Whether [next] sits on the same line as [word]: their boxes overlap vertically by more than half the shorter one. Words on
     * one line share a baseline, so this is the test that picks the spaces to draw.
     */
    internal fun sameLine(word: PdfWord, next: PdfWord): Boolean {
        if (turnOf(word) != turnOf(next)) return false
        // A word that runs down or up the page has its line across it: the boxes overlap horizontally.
        if (sideways(word)) {
            val narrower = minOf(word.right - word.left, next.right - next.left)
            val across = minOf(word.right, next.right) - maxOf(word.left, next.left)
            return narrower > 0f && across > narrower * SAME_LINE_OVERLAP
        }
        val shorter = minOf(word.bottom - word.top, next.bottom - next.top)
        val overlap = minOf(word.bottom, next.bottom) - maxOf(word.top, next.top)
        return shorter > 0f && overlap > shorter * SAME_LINE_OVERLAP
    }

    /** [PdfWord.rotation] as one of 0, 90, 180, 270; any other value is drawn as upright text. */
    private fun turnOf(word: PdfWord): Int = ((word.rotation % FULL_TURN) + FULL_TURN) % FULL_TURN

    private fun sideways(word: PdfWord): Boolean = turnOf(word).let { it == QUARTER || it == THREE_QUARTERS }

    /**
     * Where one word's run goes, in PDF points (origin bottom-left): the text matrix's turn ([matrix], its first four numbers),
     * where the baseline starts and ends, the font size (the box's extent across the text) and the run's length (along it).
     *
     * Turned a quarter clockwise on the page the text runs down: its direction is (0, -1) in PDF space and the glyphs' tops face
     * right, so the baseline is the box's left edge and starts at its top. Read upwards (270), the direction is (0, 1), the tops
     * face left, and the baseline is the right edge from the bottom. Upside down, the run goes right to left along the top edge.
     */
    private class Run(
        val matrix: String,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val sizePt: Float,
        val lengthPt: Float,
    ) {
        companion object {
            fun of(word: PdfWord, pageWidthPt: Float, pageHeightPt: Float): Run {
                val left = word.left * pageWidthPt
                val right = word.right * pageWidthPt
                // PDF's origin is the bottom-left; the word boxes are measured from the top-left.
                val top = (1f - word.top) * pageHeightPt
                val bottom = (1f - word.bottom) * pageHeightPt
                val widthPt = (word.right - word.left).coerceAtLeast(MIN_FRACTION) * pageWidthPt
                val heightPt = (word.bottom - word.top).coerceAtLeast(MIN_FRACTION) * pageHeightPt
                return when (turnOf(word)) {
                    QUARTER -> Run("0 -1 1 0", left, top, left, bottom, sizePt = widthPt, lengthPt = heightPt)
                    HALF -> Run("-1 0 0 -1", right, top, left, top, sizePt = heightPt, lengthPt = widthPt)
                    THREE_QUARTERS -> Run("0 1 -1 0", right, bottom, right, top, sizePt = widthPt, lengthPt = heightPt)
                    else -> Run("1 0 0 1", left, bottom, right, bottom, sizePt = heightPt, lengthPt = widthPt)
                }
            }
        }
    }

    /** Three decimal places with a dot: a PDF number never uses a locale's decimal comma. */
    private fun Float.fmt(): String = String.format(Locale.US, "%.3f", this)

    /** The code of a space in the glyphless font, which maps every code to the one empty glyph (see [GlyphlessFont]). */
    private const val SPACE_CODE = 0x20

    /** The share of the shorter box two words on one line must overlap vertically. */
    private const val SAME_LINE_OVERLAP = 0.5f

    private const val MIN_FRACTION = 0.0001f
    private const val MIN_SCALE = 1f
    private const val MAX_SCALE = 10_000f
    private const val FULL_TURN = 360
    private const val QUARTER = 90
    private const val HALF = 180
    private const val THREE_QUARTERS = 270
}
