// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentAction
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.PdfCompressRoute
import app.openscanner.core.navigation.PdfExpertCompressRoute
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PdfOrganizeRoute
import app.openscanner.core.navigation.PdfProtectRoute
import app.openscanner.core.navigation.PdfSplitRoute
import app.openscanner.core.navigation.PdfUnlockRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The six PDF tools, each one a `DocumentAction` contribution (ADR-0014). The document screen, the tools hub and any other entry
 * point collect them through `Set<DocumentAction>`, so none of them names a tool; a seventh tool is one more object here or in
 * its own module. Every tool applies to PDF documents only, so a scan document never offers one.
 */

/** Whether a document is a PDF, which is the only kind the tools act on. */
private fun Document.isPdf(): Boolean = kind == DocumentKind.PDF

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object OrganizePdfAction : DocumentAction {
    override val id: String = "pdf.organize"
    override val order: Int = 10
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_organize
    override val icon: ImageVector get() = OsIcons.Pages
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfOrganizeRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object MergePdfAction : DocumentAction {
    override val id: String = "pdf.merge"
    override val order: Int = 20
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_merge
    override val icon: ImageVector get() = OsIcons.Add
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfMergeRoute(initialDocumentId = document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object SplitPdfAction : DocumentAction {
    override val id: String = "pdf.split"
    override val order: Int = 30
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_split
    override val icon: ImageVector get() = OsIcons.Crop
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfSplitRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object CompressPdfAction : DocumentAction {
    override val id: String = "pdf.compress"
    override val order: Int = 40
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_compress
    override val icon: ImageVector get() = OsIcons.Download
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfCompressRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ExpertCompressPdfAction : DocumentAction {
    override val id: String = "pdf.expert-compress"
    override val order: Int = 45
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_expert
    override val icon: ImageVector get() = OsIcons.Sliders
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfExpertCompressRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ProtectPdfAction : DocumentAction {
    override val id: String = "pdf.protect"
    override val order: Int = 50
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_protect
    override val icon: ImageVector get() = OsIcons.Shield
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfProtectRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object UnlockPdfAction : DocumentAction {
    override val id: String = "pdf.unlock"
    override val order: Int = 60
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_unlock
    override val icon: ImageVector get() = OsIcons.Undo
    override fun isAvailable(document: Document): Boolean = document.isPdf()
    override fun destination(document: Document): NavKey = PdfUnlockRoute(document.id.value)
}
