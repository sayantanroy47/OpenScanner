// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.PdfFillSignRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * Fill and sign (M4 4.1) is reachable from the viewer's overflow menu, through the `DocumentAction` set, and from the Tools hub, through
 * the `ToolDescriptor` set. Both open the viewer for the document in Fill & Sign mode, so the same screen serves both entry points.
 */

/** The Fill and sign entry on the document's "Do more" sheet (R.6): it applies to any document, as its Tools hub entry does. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object FillSignPdfAction : DocumentAction {
    override val id: String = "pdf.fill-sign"
    override val needsPdf: Boolean = true
    override val order: Int = 15
    override val labelRes: Int = R.string.os_feature_viewer_impl_fill_action
    override val icon: ImageVector get() = OsIcons.Signature
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfFillSignRoute(document.id.value)
}

/** The Tools hub entry for Fill and sign: it asks which document first, as the other document tools do. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class FillSignTool : ToolDescriptor {
    override val id: String = "sign.pdf-fill-sign"
    override val needsPdf: Boolean = true
    override val group: ToolGroup = ToolGroup.PROTECT
    override val titleRes: Int = R.string.os_feature_viewer_impl_tool_fill_title
    override val subtitleRes: Int = R.string.os_feature_viewer_impl_tool_fill_subtitle
    override val icon: ImageVector = OsIcons.Signature
    override val order: Int = 10
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfFillSignRoute(documentId = it) }
}
