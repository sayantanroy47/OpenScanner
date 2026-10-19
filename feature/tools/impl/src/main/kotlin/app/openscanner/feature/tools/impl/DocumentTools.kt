// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.navigation.VerifyRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Find words across the library (FR-LIB-007). It needs no document, so it opens straight away.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class SearchTool : ToolDescriptor {
    override val id: String = "organize.search"
    override val group: ToolGroup = ToolGroup.ORGANIZE
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_search_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_search_subtitle
    override val icon: ImageVector = OsIcons.Search
    override val order: Int = 10

    override fun routeFor(documentId: String?): NavKey = SearchRoute
}

/**
 * Save or share a document as a PDF, JPG, ZIP or any other format the share sheet offers (FR-SND-001). The person chooses
 * the document first; the share screen does the rest.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ExportTool : ToolDescriptor {
    override val id: String = "convert.export"
    override val group: ToolGroup = ToolGroup.CONVERT
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_export_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_export_subtitle
    override val icon: ImageVector = OsIcons.Share
    override val order: Int = 30
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { ShareRoute(documentId = it) }
}

/**
 * A document's recognized text, to copy or correct page by page (FR-CNV-004, FR-OCR-005). The document screen has the
 * text panel and the copy action.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class TextTool : ToolDescriptor {
    override val id: String = "convert.text"
    override val group: ToolGroup = ToolGroup.CONVERT
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_text_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_text_subtitle
    override val icon: ImageVector = OsIcons.Text
    override val order: Int = 40
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { DocumentRoute(documentId = it) }
}

/**
 * Checks a document's evidence record against its pages (FR-SEC-005). It needs a document that has a record.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class VerifyTool : ToolDescriptor {
    override val id: String = "secure.verify"
    override val group: ToolGroup = ToolGroup.SECURE
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_verify_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_verify_subtitle
    override val icon: ImageVector = OsIcons.Shield
    override val order: Int = 20
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { VerifyRoute(documentId = it) }
}
