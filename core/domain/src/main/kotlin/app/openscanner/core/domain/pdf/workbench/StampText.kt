// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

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
        token.replace(template) { match ->
            val name = match.groupValues[1]
            if (name in KNOWN) values[name] ?: match.value else match.value
        }

    /** The tokens of [template] that are not known, in the order they first appear, each once. */
    fun unknownTokens(template: String): List<String> =
        token.findAll(template).map { it.groupValues[1] }.filterNot { it in KNOWN }.distinct().toList()
}

/**
 * Where a line of stamp text sits on a page (FR-PDF-006): one of six anchors, a margin from the page's edge, and the baseline origin
 * that puts the text there.
 */
enum class StampAnchor { TOP_LEFT, TOP_CENTER, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }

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
 * The width of a line of text in Helvetica at a given size, which is the font the stamps are drawn in. The widths are the standard
 * Helvetica metrics for printable ASCII; any other character is measured as a middle-width letter, so a line with accents is placed a
 * few points off its right edge at most.
 */
object TextMetrics {
    /** Helvetica advance widths in thousandths of an em for the codes 32 to 126. */
    private val ASCII_WIDTHS = intArrayOf(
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

    private const val DEFAULT_WIDTH = 556

    /** The width of [text] in points at [fontSize] points. */
    fun width(text: String, fontSize: Float): Float {
        var units = 0L
        for (ch in text) {
            val code = ch.code
            units += if (code in FIRST_CODE..LAST_CODE) ASCII_WIDTHS[code - FIRST_CODE] else DEFAULT_WIDTH
        }
        return units * fontSize / EM
    }

    private const val FIRST_CODE = 32
    private const val LAST_CODE = 126
    private const val EM = 1000f
}
