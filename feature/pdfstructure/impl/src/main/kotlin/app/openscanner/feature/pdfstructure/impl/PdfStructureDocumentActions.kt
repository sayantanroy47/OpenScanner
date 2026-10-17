// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.NavKey
import app.openscanner.core.navigation.PdfStructureRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The three PDF structure tools as document actions (M3 5.2), contributed the way the page tools are (ADR-0014): the document
 * screen and the viewer collect them through `Set<DocumentAction>`. They apply to PDF documents only, so a scan never offers one.
 */

private fun Document.isPdf(): Boolean = kind == DocumentKind.PDF

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object MakeSearchableDocumentAction : DocumentAction {
    override val id: String = "pdf.searchable"
    override val order: Int = 40
    override val labelRes: Int = R.string.os_feature_pdfstructure_impl_action_searchable
    override val icon: ImageVector get() = OsIcons.Scan
    override fun isAvailable(document: Document): Boolean = document.isPdf()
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
    override fun isAvailable(document: Document): Boolean = document.isPdf()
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
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey =
        PdfStructureRoute(documentId = document.id.value, section = PdfStructureSection.LABELS.name)
}
