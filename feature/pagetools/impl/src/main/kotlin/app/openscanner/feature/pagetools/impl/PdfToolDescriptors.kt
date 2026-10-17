// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.PdfCompressRoute
import app.openscanner.core.navigation.PdfExpertCompressRoute
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PdfOrganizeRoute
import app.openscanner.core.navigation.PdfProtectRoute
import app.openscanner.core.navigation.PdfSplitRoute
import app.openscanner.core.navigation.PdfUnlockRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * The six PDF tools as Tools hub entries (FR-LIB-009). The hub collects them through its multibinding, asks for a document first
 * when [ToolDescriptor.needsDocument] is set, and then calls [ToolDescriptor.routeFor] with that document's id.
 *
 * Merge does not need a document: its screen picks the documents itself, and a document the hub passes in is pre-selected.
 */

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class OrganizePagesTool : ToolDescriptor {
    override val id: String = "organize.pdf-pages"
    override val group: ToolGroup = ToolGroup.ORGANIZE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_organize_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_organize_subtitle
    override val icon: ImageVector = OsIcons.Pages
    override val order: Int = 40
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfOrganizeRoute(documentId = it) }
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class MergePdfTool : ToolDescriptor {
    override val id: String = "organize.pdf-merge"
    override val group: ToolGroup = ToolGroup.ORGANIZE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_merge_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_merge_subtitle
    override val icon: ImageVector = OsIcons.Add
    override val order: Int = 50

    override fun routeFor(documentId: String?): NavKey = PdfMergeRoute(initialDocumentId = documentId)
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class SplitPdfTool : ToolDescriptor {
    override val id: String = "organize.pdf-split"
    override val group: ToolGroup = ToolGroup.ORGANIZE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_split_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_split_subtitle
    override val icon: ImageVector = OsIcons.Crop
    override val order: Int = 60
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfSplitRoute(documentId = it) }
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class CompressPdfTool : ToolDescriptor {
    override val id: String = "optimize.pdf-compress"
    override val group: ToolGroup = ToolGroup.OPTIMIZE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_compress_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_compress_subtitle
    override val icon: ImageVector = OsIcons.Download
    override val order: Int = 10
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfCompressRoute(documentId = it) }
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ExpertCompressPdfTool : ToolDescriptor {
    override val id: String = "optimize.pdf-expert"
    override val group: ToolGroup = ToolGroup.OPTIMIZE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_expert_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_expert_subtitle
    override val icon: ImageVector = OsIcons.Sliders
    override val order: Int = 20
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfExpertCompressRoute(documentId = it) }
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ProtectPdfTool : ToolDescriptor {
    override val id: String = "secure.pdf-protect"
    override val group: ToolGroup = ToolGroup.SECURE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_protect_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_protect_subtitle
    override val icon: ImageVector = OsIcons.Shield
    override val order: Int = 30
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfProtectRoute(documentId = it) }
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class UnlockPdfTool : ToolDescriptor {
    override val id: String = "secure.pdf-unlock"
    override val group: ToolGroup = ToolGroup.SECURE
    override val titleRes: Int = R.string.os_feature_pagetools_impl_tool_unlock_title
    override val subtitleRes: Int = R.string.os_feature_pagetools_impl_tool_unlock_subtitle
    override val icon: ImageVector = OsIcons.Undo
    override val order: Int = 40
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfUnlockRoute(documentId = it) }
}

/** The seven tool descriptors of this module, in the order their ids are checked. */
internal fun pdfToolDescriptors(): List<ToolDescriptor> = listOf(
    OrganizePagesTool(),
    MergePdfTool(),
    SplitPdfTool(),
    CompressPdfTool(),
    ExpertCompressPdfTool(),
    ProtectPdfTool(),
    UnlockPdfTool(),
)
