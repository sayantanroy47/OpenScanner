// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.pdf.PdfPasswordRepository
import app.openscanner.core.model.DocumentId

/**
 * Where the PDF on the viewer comes from (M3 3.2): a document in the library, or a file another app shared with OpenScanner and
 * that is read in place.
 */
sealed interface ViewerSource {
    /** A PDF document in the library. */
    data class Library(val documentId: DocumentId) : ViewerSource

    /** A PDF another app shared, by the address the sender granted. */
    data class External(val uri: String) : ViewerSource

    /** The key its remembered password is kept under, so a library document and an outside file never share one. */
    val passwordKey: String
        get() = when (this) {
            is Library -> PdfPasswordRepository.documentKey(documentId)
            is External -> PdfPasswordRepository.externalKey(uri)
        }
}
