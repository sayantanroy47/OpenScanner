// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.PdfWorkbenchRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * The page workbench (phase 5.1) as a Tools hub entry and as a document action. It opens without a document, so the hub does not ask
 * for one first; a document the hub or the document screen passes in is put in the grid.
 */

/** The page workbench as a Tools hub entry (FR-LIB-009). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PageWorkbenchTool : ToolDescriptor {
    override val id: String = "organize.pdf-workbench"
    override val group: ToolGroup = ToolGroup.PAGES
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_workbench_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_workbench_subtitle
    override val icon: ImageVector = OsIcons.Pages
    override val order: Int = 10

    /** Opens in the grid with the document the person is looking at, when All tools is opened from a document (A12c-404). */
    override val takesOptionalDocument: Boolean = true

    /** The grid reads a PDF file: a scan chosen for it goes through the PDF copy step first, not into a "needs a copy" error (A6-017). */
    override val needsPdf: Boolean = true

    override fun routeFor(documentId: String?): NavKey = PdfWorkbenchRoute(documentId = documentId)
}

/** The page workbench on the "Do more" sheet: the document opens in the grid, and Organize pages lives here (R.6). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object WorkbenchPdfAction : DocumentAction {
    override val id: String = "pdf.workbench"
    override val order: Int = 10
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_workbench
    override val icon: ImageVector get() = OsIcons.Pages
    // The grid reads the document's PDF file, which a scan the app made does not have. A scan is offered it and goes through the PDF copy
    // step first (needsPdf), so Organize pages is the top tile for a scan too, as the ranking has it (A6-017).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfWorkbenchRoute(documentId = document.id.value)
}
