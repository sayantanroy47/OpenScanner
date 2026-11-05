// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.ConvertFileRoute
import app.openscanner.core.navigation.ImagesToPdfRoute
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.PdfToOfficeRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * "Convert a file" (R.6 gap, R.14b): the one conversion entry. It takes any file and offers the converters for its type, so it is
 * the Tools hub's conversion job, and the converters below it are reached from the file or from All tools.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ConvertFileTool : ToolDescriptor {
    override val id: String = "convert.file"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_file_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_file_tool_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 5

    override fun routeFor(documentId: String?): NavKey = ConvertFileRoute
}

/** Images to PDF, listed under Convert in the Tools hub (FR-CNV-001). It opens its screen directly. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ImagesToPdfTool : ToolDescriptor {
    override val id: String = "convert.images-to-pdf"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_images_to_pdf_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_images_to_pdf_subtitle
    override val icon: ImageVector = OsIcons.Image
    override val order: Int = 10

    override fun routeFor(documentId: String?): NavKey = ImagesToPdfRoute()
}

/**
 * PDF to pictures, folded under "Convert a file" (R.14b): it stays reachable from All tools and from a PDF's Do more sheet.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PdfToImagesTool : ToolDescriptor {
    override val id: String = "convert.pdf-to-images"
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_images_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_images_subtitle
    override val icon: ImageVector = OsIcons.Image
    override val order: Int = 20
    override val folded: Boolean = true

    // Opens on the document it is started from (A12c-404): a PDF as it is, a scan through its searchable PDF, exported the way Share
    // and a drag export it (A5-018), so a scan converts too.
    override val takesOptionalDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey = PdfToImagesRoute(documentId = documentId)
}

/** Archival images, listed under Convert in the Tools hub (FR-CNV-013). It opens its screen directly. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ArchivalImagesTool : ToolDescriptor {
    override val id: String = "convert.archival-images"
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_archival_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_archival_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 30
    override val advancedOf: String? = "convert.pdf-to-images"

    override fun routeFor(documentId: String?): NavKey = ArchivalImagesRoute()
}

/**
 * PDF to document, folded under "Convert a file" (M5 5.3, FR-CNV-006, 008, 009, 010, R.14b). It opens its screen on the document when
 * one is given, as PDF to pictures does.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PdfToOfficeTool : ToolDescriptor {
    override val id: String = "convert.pdf-to-office"
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_office_title
    override val subtitleRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_office_subtitle
    override val icon: ImageVector = OsIcons.Page
    override val order: Int = 40
    override val folded: Boolean = true

    // Opens on the document it is started from (A12c-404): a PDF as it is, a scan through its searchable PDF, exported the way Share
    // and a drag export it (A5-018), so a scan converts too.
    override val takesOptionalDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey = PdfToOfficeRoute(documentId = documentId)
}
