// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfColor

/**
 * A favourite pen or preset (M3 3.3, FR-ANN-005): a tool with the colour, width, opacity and fill it was saved with. Choosing it
 * sets all of them at once. Two presets with the same content are the same favourite.
 */
internal data class PenPreset(
    val tool: AnnotateTool,
    val color: PdfColor,
    val width: Float,
    val opacity: Float,
    val fill: PdfColor?,
)

/**
 * The colours and stroke widths the person used last (M3 3.3, FR-ANN-005: recent colours, the last six; widths remembered).
 *
 * The lists are most recent first, with no repeats, and never longer than their limit. The first colours are the palette the
 * viewer starts with, so the row is never empty. Pure: the store that keeps it between launches is the ViewModel's concern.
 */
internal data class RecentStyles(
    val colors: List<PdfColor> = DEFAULT_COLORS,
    val widths: List<Float> = DEFAULT_WIDTHS,
    /** The favourite pens and presets the person saved, most recently saved first. */
    val favourites: List<PenPreset> = emptyList(),
    /** The reviewer's name, written as the author of the comments and stamps the person makes (FR-ANN-009). Empty when none is set. */
    val reviewer: String = "",
) {
    /** The same styles with the reviewer's name set to [name], trimmed and kept to [MAX_REVIEWER_LENGTH] characters. */
    fun withReviewer(name: String): RecentStyles = copy(reviewer = name.trim().take(MAX_REVIEWER_LENGTH))

    /** The same styles with [color] used most recently. */
    fun withColor(color: PdfColor): RecentStyles =
        copy(colors = (listOf(color) + colors.filterNot { it == color }).take(MAX_COLORS))

    /** The same styles with [width] used most recently. */
    fun withWidth(width: Float): RecentStyles =
        copy(widths = (listOf(width) + widths.filterNot { it == width }).take(MAX_WIDTHS))

    /** The same styles with [preset] saved as a favourite. A favourite already saved moves to the front rather than repeating. */
    fun withFavourite(preset: PenPreset): RecentStyles =
        copy(favourites = (listOf(preset) + favourites.filterNot { it == preset }).take(MAX_FAVOURITES))

    /** The same styles without the favourite at [index]; an index that is not there changes nothing. */
    fun withoutFavourite(index: Int): RecentStyles =
        if (index !in favourites.indices) this else copy(favourites = favourites.filterIndexed { i, _ -> i != index })

    companion object {
        /** How many colours are remembered: the last six (FR-ANN-005). */
        const val MAX_COLORS: Int = 6

        /** How many widths are remembered. */
        const val MAX_WIDTHS: Int = 3

        /** How many favourite pens and presets are kept. */
        const val MAX_FAVOURITES: Int = 8

        /** The longest reviewer name kept. A longer one is cut, so it fits the comment list. */
        const val MAX_REVIEWER_LENGTH: Int = 60

        /** The widths a pen starts at, in points: a fine line, a regular one and a bold one. */
        val DEFAULT_WIDTHS: List<Float> = listOf(1.5f, 3f, 6f)

        /** The palette the viewer starts with: ink, a highlighter yellow, red, blue, green and a grey. */
        val DEFAULT_COLORS: List<PdfColor> = listOf(
            PdfColor(0.11f, 0.10f, 0.09f),
            PdfColor(1.00f, 0.84f, 0.20f),
            PdfColor(0.85f, 0.19f, 0.16f),
            PdfColor(0.13f, 0.41f, 0.83f),
            PdfColor(0.18f, 0.60f, 0.31f),
            PdfColor(0.55f, 0.55f, 0.55f),
        )
    }
}
