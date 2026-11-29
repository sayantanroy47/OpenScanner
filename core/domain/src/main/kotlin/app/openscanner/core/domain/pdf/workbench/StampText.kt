// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.model.findAllIn
import app.openscanner.core.model.replaceEach

/**
 * The text of a header, footer or stamp (FR-PDF-006). A template holds tokens in braces: `{page}` (the page's number in the result),
 * `{pages}` (how many pages the result has), `{date}`, `{title}` and `{bates}` / `{exhibit}` where those stamps are on. For example
 * `Page {page} of {pages}` or `{title} - {date}`.
 *
 * A token the template does not know is left as written, and [unknownTokens] names it, so the screen can warn before the file is
 * made rather than print a brace into a court exhibit.
 */
object StampTokens {
    /** The tokens every stamp can use. */
    val KNOWN: Set<String> = setOf("page", "pages", "date", "title", "bates", "exhibit")

    private val token = Regex("\\{([a-z]+)\\}")

    /** [template] with each known token replaced by its value in [values]; a known token with no value is left as written. */
    fun expand(template: String, values: Map<String, String>): String =
        token.replaceEach(template) { match ->
            val name = match.groupValues[1]
            if (name in KNOWN) values[name] ?: match.value else match.value
        }

    /** The tokens of [template] that are not known, in the order they first appear, each once. */
    fun unknownTokens(template: String): List<String> =
        token.findAllIn(template).map { it.groupValues[1] }.filterNot { it in KNOWN }.distinct().toList()
}

/**
 * Where a line of stamp text sits on a page (FR-PDF-006): one of six anchors, a margin from the page's edge, and the baseline origin
 * that puts the text there.
 */
enum class StampAnchor { TOP_LEFT, TOP_CENTER, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }

/**
 * The standard base-14 font a stamp is drawn in (FR-PDF-006: font choice). Every one is in the PDF's standard set, so no font file is
 * embedded. [resourceName] is the name the page's font resource carries (see `ContentStream.FONT_NAME`s), and [pdfBaseFont] the
 * font's `BaseFont` name.
 */
enum class StampFont(val resourceName: String, val pdfBaseFont: String) {
    HELVETICA("OsF1", "Helvetica"),
    TIMES("OsF2", "Times-Roman"),
    COURIER("OsF3", "Courier"),
}

/** Where a line of text goes on a page: the lower-left point of its baseline. */
object StampLayout {
    /** Share of the font size from the baseline to the top of a capital letter, used to keep a top-anchored line inside its margin. */
    private const val CAP_HEIGHT = 0.72f

    /**
     * The baseline origin of a line [textWidth] points wide at [fontSize] points, on a page [pageWidth] by [pageHeight] points, with
     * [margin] points from the chosen edges. Left, centre and right alignment follow the anchor; a top anchor keeps the capitals of the
     * line inside the margin.
     */
    fun origin(
        anchor: StampAnchor,
        pageWidth: Float,
        pageHeight: Float,
        margin: Float,
        textWidth: Float,
        fontSize: Float,
    ): Pair<Float, Float> {
        val x = when (anchor) {
            StampAnchor.TOP_LEFT, StampAnchor.BOTTOM_LEFT -> margin
            StampAnchor.TOP_CENTER, StampAnchor.BOTTOM_CENTER -> (pageWidth - textWidth) / 2f
            StampAnchor.TOP_RIGHT, StampAnchor.BOTTOM_RIGHT -> pageWidth - margin - textWidth
        }
        val y = when (anchor) {
            StampAnchor.BOTTOM_LEFT, StampAnchor.BOTTOM_CENTER, StampAnchor.BOTTOM_RIGHT -> margin
            StampAnchor.TOP_LEFT, StampAnchor.TOP_CENTER, StampAnchor.TOP_RIGHT -> pageHeight - margin - CAP_HEIGHT * fontSize
        }
        return Pair(x, y)
    }
}

/**
 * The width of a line of text in one of the standard fonts at a given size. Helvetica and Times-Roman use the standard AFM advance widths
 * for printable ASCII; Courier is monospaced at 600 units. Any other character is measured as the font's average letter, so a line with
 * accents is placed a few points off its right edge at most.
 */
object TextMetrics {
    /** Helvetica advance widths in thousandths of an em for the codes 32 to 126. */
    private val HELVETICA_WIDTHS = intArrayOf(
        278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278, // space to slash
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, // digits
        278, 278, 584, 584, 584, 556, 1015, // colon to at
        667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, // A to M
        722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, // N to Z
        278, 278, 278, 469, 556, 333, // bracket left to grave
        556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, // a to m
        556, 556, 556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, // n to z
        334, 260, 334, 584, // braces, bar, tilde
    )

    /** Times-Roman advance widths in thousandths of an em for the codes 32 to 126. */
    private val TIMES_WIDTHS = intArrayOf(
        250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, // space to slash
        500, 500, 500, 500, 500, 500, 500, 500, 500, 500, // digits
        278, 278, 564, 564, 564, 444, 921, // colon to at
        722, 667, 667, 722, 611, 556, 722, 722, 333, 389, 722, 611, 889, // A to M
        722, 722, 556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, // N to Z
        333, 278, 333, 469, 500, 333, // bracket left to grave
        444, 500, 444, 500, 444, 333, 500, 500, 278, 278, 500, 278, 778, // a to m
        500, 500, 500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, // n to z
        480, 200, 480, 541, // braces, bar, tilde
    )

    private const val HELVETICA_DEFAULT = 556
    private const val TIMES_DEFAULT = 500
    private const val COURIER_WIDTH = 600
    private const val FIRST_CODE = 32
    private const val LAST_CODE = 126
    private const val EM = 1000f

    /** The width of [text] in points at [fontSize] points in [font]. */
    fun width(text: String, fontSize: Float, font: StampFont = StampFont.HELVETICA): Float {
        var units = 0L
        for (ch in text) {
            val code = ch.code
            val inTable = code in FIRST_CODE..LAST_CODE
            units += when (font) {
                StampFont.HELVETICA -> if (inTable) HELVETICA_WIDTHS[code - FIRST_CODE] else HELVETICA_DEFAULT
                StampFont.TIMES -> if (inTable) TIMES_WIDTHS[code - FIRST_CODE] else TIMES_DEFAULT
                StampFont.COURIER -> COURIER_WIDTH
            }
        }
        return units * fontSize / EM
    }
}
