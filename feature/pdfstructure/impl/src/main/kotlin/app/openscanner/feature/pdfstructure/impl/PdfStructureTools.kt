// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.PdfStructureRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Make an imported PDF searchable (FR-OCR-015). The person chooses the document first; the screen does the rest.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class MakeSearchableTool : ToolDescriptor {
    override val id: String = "scan.searchable"
    override val pdfOnly: Boolean = true
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_pdfstructure_impl_tool_searchable_title
    override val subtitleRes: Int = R.string.os_feature_pdfstructure_impl_tool_searchable_subtitle
    override val icon: ImageVector = OsIcons.Scan
    override val order: Int = 50
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? =
        documentId?.let { PdfStructureRoute(documentId = it, section = PdfStructureSection.SEARCHABLE.name) }
}

/**
 * A PDF's bookmarks: edit them, or generate them from its headings (FR-PDF-022, FR-AI-017).
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class BookmarksTool : ToolDescriptor {
    override val id: String = "edit.bookmarks"
    override val needsPdf: Boolean = true
    override val group: ToolGroup = ToolGroup.PAGES
    override val titleRes: Int = R.string.os_feature_pdfstructure_impl_tool_bookmarks_title
    override val subtitleRes: Int = R.string.os_feature_pdfstructure_impl_tool_bookmarks_subtitle
    override val icon: ImageVector = OsIcons.Outline
    override val order: Int = 60
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? =
        documentId?.let { PdfStructureRoute(documentId = it, section = PdfStructureSection.BOOKMARKS.name) }
}

/**
 * A PDF's page labels: the numbers printed on its pages, roman, letters or decimal, with prefixes (FR-PDF-022).
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PageLabelsTool : ToolDescriptor {
    override val id: String = "edit.page-labels"
    override val needsPdf: Boolean = true
    override val group: ToolGroup = ToolGroup.PAGES
    override val titleRes: Int = R.string.os_feature_pdfstructure_impl_tool_labels_title
    override val subtitleRes: Int = R.string.os_feature_pdfstructure_impl_tool_labels_subtitle
    override val icon: ImageVector = OsIcons.Pages
    override val order: Int = 70
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? =
        documentId?.let { PdfStructureRoute(documentId = it, section = PdfStructureSection.LABELS.name) }
}
