// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable

/**
 * The colours a PDF is read in (M3 3.2, FR-VWR-006). Remembered per document, like the view mode.
 *
 * - [PAPER]: the page as the file draws it.
 * - [NIGHT]: a dark page. Text and background are inverted; pictures are kept as they are.
 * - [SEPIA]: a warm, paper-coloured page for long reads.
 */
@Serializable
enum class PdfReadingTheme {
    PAPER,
    NIGHT,
    SEPIA,
    ;

    companion object {
        /** The theme a document has until it is changed, and the one an unknown stored name reads as. */
        val DEFAULT: PdfReadingTheme = PAPER

        fun fromName(name: String): PdfReadingTheme = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * Where a reader left off in a PDF (M3 3.2, FR-VWR-006): the page, how far down that page the top of the screen was (0 at the
 * top, 1 at the bottom), and the zoom as a factor of fit-width. Kept as a place in the document rather than as pixels, so it
 * means the same place after a rotation or on a different screen.
 */
@Serializable
data class PdfReadingPosition(
    val page: Int = 0,
    val pageFraction: Float = 0f,
    val zoom: Float = 1f,
) {
    init {
        require(page >= 0) { "A page is counted from zero" }
    }

    companion object {
        /** Where a document that was never read starts: the first page, at its top, fit to width. */
        val START: PdfReadingPosition = PdfReadingPosition()
    }
}

/**
 * A PDF the app was asked to read from outside the library (M3 3.2, FR-VWR-008): its address, the name it shows, and when it was
 * last opened.
 */
@Serializable
data class ExternalPdf(
    val uri: String,
    val displayName: String,
    val lastOpened: Long,
    /** True when the grant to read the address was kept past this visit, so it opens again without the sender sharing it again. */
    val readPersisted: Boolean,
)
