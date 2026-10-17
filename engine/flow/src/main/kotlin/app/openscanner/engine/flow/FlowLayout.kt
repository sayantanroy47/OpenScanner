// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Typeface

/** A page's size in PDF points (1/72 inch), portrait. */
enum class FlowPaper(val widthPt: Int, val heightPt: Int) {
    A4(595, 842),
    LETTER(612, 792),
}

/** The white space round the text on every page, in points. */
enum class FlowMargin(val points: Int) {
    NARROW(36),
    NORMAL(54),
    WIDE(72),
}

/**
 * How flowed text is set: the page, its margins and the size of the body text. A chosen font size is the text's size on the page,
 * so a larger size means fewer words to a line and fewer lines to a page.
 */
data class FlowLayout(
    val paper: FlowPaper = FlowPaper.A4,
    val margin: FlowMargin = FlowMargin.NORMAL,
    val fontSizePt: Float = DEFAULT_FONT_SIZE_PT,
) {
    init {
        require(fontSizePt in MIN_FONT_SIZE_PT..MAX_FONT_SIZE_PT) { "the font size must be $MIN_FONT_SIZE_PT to $MAX_FONT_SIZE_PT pt" }
    }

    /** The width the text can use on a page. */
    val contentWidthPt: Int get() = paper.widthPt - 2 * margin.points

    /** The height the text can use on a page. */
    val contentHeightPt: Int get() = paper.heightPt - 2 * margin.points

    companion object {
        const val DEFAULT_FONT_SIZE_PT = 11f
        const val MIN_FONT_SIZE_PT = 8f
        const val MAX_FONT_SIZE_PT = 24f

        /** The sizes the screen offers. */
        val FONT_SIZE_CHOICES: List<Float> = listOf(9f, DEFAULT_FONT_SIZE_PT, 13f, 15f)
    }
}

/**
 * The faces the text is set in. The app's bundled face is Mona Sans; the caller loads it, so this module never reads a resource of
 * the design system. Italic and bold are the same family at those styles, and the monospace face is the platform's.
 */
data class FlowTypefaces(
    val regular: Typeface,
    val monospace: Typeface = Typeface.MONOSPACE,
) {
    val bold: Typeface get() = Typeface.create(regular, Typeface.BOLD)
    val italic: Typeface get() = Typeface.create(regular, Typeface.ITALIC)
}
