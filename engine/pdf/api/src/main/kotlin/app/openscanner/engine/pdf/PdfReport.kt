// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/** One piece of text on a report page, in points from the top-left of an A4 page. [x] is the right edge when [alignRight] is set. */
data class PlacedText(
    val text: String,
    val x: Float,
    val baseline: Float,
    val size: Float,
    val bold: Boolean,
    val alignRight: Boolean = false,
)

/**
 * One page of a report (M2 6.2-04): either text and horizontal rules laid out by the caller, or a [picture] that fills the page at its own
 * proportions. [picture] is JPEG bytes; a picture page has no text. The engine draws the page; the caller only says what is on it.
 */
class ReportPage(
    val texts: List<PlacedText> = emptyList(),
    /** The y positions of the horizontal rules, each the width of the text area. */
    val rules: List<Float> = emptyList(),
    val picture: ByteArray? = null,
)

/** Writes report pages as one PDF through the PDF engine (M2 6.2-04). The only code that draws a report page is the engine's. */
interface PdfReportWriter {
    /** Writes [pages] to [destination] with [title] as the document's title. */
    suspend fun write(destination: String, title: String, pages: List<ReportPage>): PdfWriteResult
}
