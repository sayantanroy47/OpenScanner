// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentApplicability
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.PdfStructureRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The three PDF structure tools as document actions (M3 5.2, R.6), contributed the way the page tools are (ADR-0014): the document
 * screen and the viewer collect them through `Set<DocumentAction>`. They apply to any document, as their Tools hub entries do.
 */

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object MakeSearchableDocumentAction : DocumentAction {
    override val id: String = "pdf.searchable"
    override val order: Int = 40
    override val labelRes: Int = R.string.os_feature_pdfstructure_impl_action_searchable
    override val icon: ImageVector get() = OsIcons.Scan
    // A scan has no PDF file until its PDF copy is made, so it goes through the PDF copy step first (needsPdf), not to the screen (R4 fix).
    override val needsPdf: Boolean = true
    // Offered only while the document has no text yet: a document whose text is read already is searchable (R.6 fix).
    override fun isAvailable(document: Document): Boolean = DocumentApplicability.canMakeSearchable(document)
    override fun destination(document: Document): NavKey =
        PdfStructureRoute(documentId = document.id.value, section = PdfStructureSection.SEARCHABLE.name)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object OutlineDocumentAction : DocumentAction {
    override val id: String = "pdf.outline"
    override val order: Int = 50
    override val labelRes: Int = R.string.os_feature_pdfstructure_impl_action_outline
    override val icon: ImageVector get() = OsIcons.Outline
    // Offered for a scan too: a scan has no PDF file, so it goes through the PDF copy step first (R4 fix; was "file is missing").
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey =
        PdfStructureRoute(documentId = document.id.value, section = PdfStructureSection.BOOKMARKS.name)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object PageLabelsDocumentAction : DocumentAction {
    override val id: String = "pdf.page-labels"
    override val order: Int = 60
    override val labelRes: Int = R.string.os_feature_pdfstructure_impl_action_labels
    override val icon: ImageVector get() = OsIcons.ListView
    // Offered for a scan too: it goes through the PDF copy step first, as Bookmarks does (R4 fix; was "file is missing").
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey =
        PdfStructureRoute(documentId = document.id.value, section = PdfStructureSection.LABELS.name)
}
