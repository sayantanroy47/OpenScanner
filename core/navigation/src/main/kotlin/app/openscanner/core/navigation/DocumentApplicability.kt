// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.ProcessingState

/**
 * Whether a document tool applies to a document as it is now (Milestone R, R.6, the "Do more" fix): the rules the tools'
 * `DocumentAction.isAvailable` share, so the sheet offers only what the document can use.
 *
 * Only the document's own fields are read, because `isAvailable` is pure. A [Document] carries no encryption flag, so "Remove
 * password" is offered on imported PDFs, the only files a password can be on, and never on a scan the app made.
 */
object DocumentApplicability {
    /** True when the document already has text: a first line was read, or the read of its pages has finished. */
    fun hasSearchableText(document: Document): Boolean =
        document.firstLine != null || document.processingState == ProcessingState.DONE

    /** "Make searchable" applies while the text is not there yet and no read is running over it. */
    fun canMakeSearchable(document: Document): Boolean =
        !hasSearchableText(document) && !document.processingState.isBusy

    /** "Remove password" applies to an imported PDF, the only kind of document that can be locked with a password. */
    fun canRemovePassword(document: Document): Boolean = document.kind == DocumentKind.PDF
}
