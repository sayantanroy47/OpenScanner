// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfColor

/**
 * The colours and stroke widths the person used last (M3 3.3, FR-ANN-005: recent colours, the last six; widths remembered).
 *
 * The lists are most recent first, with no repeats, and never longer than their limit. The first colours are the palette the
 * viewer starts with, so the row is never empty. Pure: the store that keeps it between launches is the ViewModel's concern.
 */
internal data class RecentStyles(
    val colors: List<PdfColor> = DEFAULT_COLORS,
    val widths: List<Float> = DEFAULT_WIDTHS,
) {
    /** The same styles with [color] used most recently. */
    fun withColor(color: PdfColor): RecentStyles =
        copy(colors = (listOf(color) + colors.filterNot { it == color }).take(MAX_COLORS))

    /** The same styles with [width] used most recently. */
    fun withWidth(width: Float): RecentStyles =
        copy(widths = (listOf(width) + widths.filterNot { it == width }).take(MAX_WIDTHS))

    companion object {
        /** How many colours are remembered: the last six (FR-ANN-005). */
        const val MAX_COLORS: Int = 6

        /** How many widths are remembered. */
        const val MAX_WIDTHS: Int = 3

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
