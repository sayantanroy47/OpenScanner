// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentApplicability
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.PdfCompressRoute
import app.openscanner.core.navigation.PdfExpertCompressRoute
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PdfProtectRoute
import app.openscanner.core.navigation.PdfSplitRoute
import app.openscanner.core.navigation.PdfUnlockRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The PDF tools as `DocumentAction` contributions (ADR-0014, R.6). The document screen's "Do more" sheet collects them through
 * `Set<DocumentAction>`, so none of them names a tool. They read a PDF file, which a scan the app made does not have: for a scan the
 * sheet offers them through the PDF copy step (needsPdf), which makes the copy first and then opens the tool on it (A6-017).
 * Organize pages is not here: it folded into the Page
 * workbench (R.6), which is the one action for the page grid.
 */

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object MergePdfAction : DocumentAction {
    override val id: String = "pdf.merge"
    override val order: Int = 20
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_merge
    override val icon: ImageVector get() = OsIcons.Merge
    // A scan goes through the PDF copy step first (needsPdf), as in every PDF tool here, so the copy is made and kept (A6-010).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfMergeRoute(initialDocumentId = document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object SplitPdfAction : DocumentAction {
    override val id: String = "pdf.split"
    override val order: Int = 30
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_split
    override val icon: ImageVector get() = OsIcons.Crop
    // A scan goes through the PDF copy step first (needsPdf), as in every PDF tool here (A6-010, A6-017).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfSplitRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object CompressPdfAction : DocumentAction {
    override val id: String = "pdf.compress"
    override val order: Int = 40
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_compress
    override val icon: ImageVector get() = OsIcons.Download
    // A scan goes through the PDF copy step first (needsPdf), as in every PDF tool here (A6-010, A6-017).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfCompressRoute(document.id.value)
}

/** Expert compression. It is never a row of its own: the ranking folds it under the sheet's Advanced row (D12). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ExpertCompressPdfAction : DocumentAction {
    override val id: String = "pdf.expert-compress"
    override val order: Int = 45
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_expert
    override val icon: ImageVector get() = OsIcons.Sliders
    // A scan goes through the PDF copy step first (needsPdf), as in every PDF tool here (A6-017).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfExpertCompressRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ProtectPdfAction : DocumentAction {
    override val id: String = "pdf.protect"
    override val order: Int = 50
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_protect
    override val icon: ImageVector get() = OsIcons.Shield
    // A scan is offered it too: it goes through the PDF copy step first (needsPdf).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfProtectRoute(document.id.value)
}

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object UnlockPdfAction : DocumentAction {
    override val id: String = "pdf.unlock"
    override val order: Int = 60
    override val labelRes: Int = R.string.os_feature_pagetools_impl_action_unlock
    override val icon: ImageVector get() = OsIcons.Undo
    // Only an imported PDF can carry a password; a scan the app made is never locked (R.6 fix).
    override fun isAvailable(document: Document): Boolean = DocumentApplicability.canRemovePassword(document)
    override fun destination(document: Document): NavKey = PdfUnlockRoute(document.id.value)
}
