// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind

/**
 * A tool that can be applied to a document (ADR-0014, the `DocumentAction` extension point).
 *
 * A contribution says what it is (id, label, icon), when it applies to a document, and where it goes. The document screen, the
 * tools hub and any other entry point collect every contribution through Metro's `Set<DocumentAction>`, so none of them names a
 * tool, and a new tool is one class in its own module.
 *
 * The contract lives here rather than in `core:ui` because a destination is a [NavKey], and `core:ui` sits below navigation.
 */
interface DocumentAction {
    /** A stable identifier, such as `pdf.compress`. Never shown to the user. */
    val id: String

    /** Where the action sits in a list of actions; lower comes first. */
    val order: Int get() = 0

    /** The label's string resource, owned by the module that contributes the action. */
    val labelRes: Int

    /** The action's icon. */
    val icon: ImageVector

    /** Whether the action applies to [document] as it is now (for example, only to PDF documents). */
    fun isAvailable(document: Document): Boolean

    /**
     * Where the action sits in the "Do more" sheet for [document] (R.6, ranked by document type).
     *
     * An action that does not apply is [Rank.NONE]. One that applies is ranked by [DoMoreRanking], the one table for the sheet, so
     * an action names no rank of its own.
     */
    fun rank(document: Document): Rank =
        if (isAvailable(document)) DoMoreRanking.rankOf(id, document) else Rank.NONE

    /**
     * True when the action works on a PDF file only, but is still offered on a scan. On a scan it opens [PdfCopyRoute] first, which
     * asks to make a PDF copy and then opens the action on the copy, so the action never meets a document with no PDF file.
     */
    val needsPdf: Boolean get() = false

    /** The screen the action opens for [document]. */
    fun destination(document: Document): NavKey
}

/** Where [this] action goes for [document]: its own screen, or, for a [DocumentAction.needsPdf] action on a scan, the PDF copy step. */
fun DocumentAction.destinationFor(document: Document): NavKey =
    if (needsPdf && document.kind != DocumentKind.PDF) {
        PdfCopyRoute(documentId = document.id.value, actionId = id)
    } else {
        destination(document)
    }

/**
 * Where an action sits in the "Do more" sheet for one document (R.6, the ranking table).
 *
 * [TOP] actions are the likely ones: the sheet shows the first two as tiles. [NORMAL] actions follow as rows. [ADVANCED] actions
 * sit under the sheet's Advanced row, last. [NONE] is not offered for the document.
 */
enum class Rank {
    TOP,
    NORMAL,
    ADVANCED,
    NONE,
}
