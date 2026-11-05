// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult

/**
 * The `CreationExtras` key a page tool's document id travels under.
 *
 * The id is a navigation argument, which no graph can supply, so the tool ViewModels are assisted (as `DocumentViewModel` is):
 * the id comes in through these extras, and each factory reads it back under this one key. Built per call, so two documents
 * cannot share an entry.
 */
internal val PDF_DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

internal fun DocumentId.asPdfExtras(): CreationExtras =
    MutableCreationExtras().apply { set(PDF_DOCUMENT_ID, this@asPdfExtras) }

/**
 * A PDF document opened for a tool: its title, what its file holds, the password that opened it (kept only in memory), and the cover
 * picture the desk shows ([thumbPath], null until the library has made one).
 */
internal data class OpenedPdf(val title: String, val info: PdfInfo, val password: String?, val thumbPath: String? = null)

/**
 * The message for a write the person stopped. A stop lands before the new file is adopted, so nothing was changed (A6b-020; the adoption
 * is made non-cancellable by A6b-030 in core/domain/pdf, which is a precondition for that promise).
 */
internal const val REASON_STOPPED = "pdf_stopped"

/** How opening a document for a tool went. */
internal sealed interface OpenState {
    data class Ready(val opened: OpenedPdf) : OpenState

    /** The file is encrypted and needs its password before any tool can read it. */
    data object PasswordRequired : OpenState

    data object WrongPassword : OpenState

    /** The file cannot be opened; [reasonKey] names why. */
    data class Failed(val reasonKey: String) : OpenState
}

/**
 * Opens [documentId] for a tool. [password] is the one the user typed for this file, or null before they were asked.
 * Nothing here stores it: the caller holds it for as long as the screen needs it.
 */
internal suspend fun PdfToolApi.openForTool(documentId: DocumentId, password: String?): OpenState {
    val document = document(documentId) ?: return OpenState.Failed(PdfToolActions.REASON_MISSING)
    // A scan has no PDF file until its PDF copy is made: the tool asks for the copy, rather than saying the file is missing (A4c-013).
    if (document.kind == DocumentKind.SCAN) return OpenState.Failed(PdfToolActions.REASON_NEEDS_COPY)
    return when (val result = inspect(documentId, password)) {
        is PdfOpenResult.Opened -> OpenState.Ready(OpenedPdf(document.title, result.info, password, document.coverThumbPath))
        PdfOpenResult.PasswordRequired -> OpenState.PasswordRequired
        PdfOpenResult.WrongPassword -> OpenState.WrongPassword
        is PdfOpenResult.Unreadable -> OpenState.Failed(result.reasonKey)
    }
}
