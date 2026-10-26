// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.navigation.FlowToPdfRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** Plain text to PDF, listed under Convert in the Tools hub (FR-CNV-011). It opens the flowed-text screen for its kind. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class TextToPdfTool : ToolDescriptor {
    override val id: String = "convert.text-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_text_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_text_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 40
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.PLAIN_TEXT)
}

/** Markdown to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class MarkdownToPdfTool : ToolDescriptor {
    override val id: String = "convert.markdown-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_markdown_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_markdown_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 50
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.MARKDOWN)
}

/** HTML to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class HtmlToPdfTool : ToolDescriptor {
    override val id: String = "convert.html-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_html_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_html_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 60
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.HTML)
}

/** EPUB to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class EpubToPdfTool : ToolDescriptor {
    override val id: String = "convert.epub-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_epub_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_epub_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 70
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.EPUB)
}

/** FB2 to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class Fb2ToPdfTool : ToolDescriptor {
    override val id: String = "convert.fb2-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_fb2_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_fb2_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 80
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.FB2)
}

/** A web page to PDF, listed under Convert in the Tools hub (FR-CNV-011). The page is fetched only when the person asks for it. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class WebToPdfTool : ToolDescriptor {
    override val id: String = "convert.web-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_web_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_web_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 90
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.WEB)
}

/** A DRM-free MOBI, AZW or PRC book to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class MobiToPdfTool : ToolDescriptor {
    override val id: String = "convert.mobi-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_mobi_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_mobi_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 75
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.MOBI)
}

/** An XPS document to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class XpsToPdfTool : ToolDescriptor {
    override val id: String = "convert.xps-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_xps_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_xps_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 105
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.XPS)
}

/** A comic archive (.cbz) to PDF, listed under Convert in the Tools hub (FR-CNV-011). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ComicToPdfTool : ToolDescriptor {
    override val id: String = "convert.comic-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_comic_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_comic_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 100
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = FlowToPdfRoute(FlowKind.COMIC)
}
