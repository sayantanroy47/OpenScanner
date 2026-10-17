// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.SourceMode
import app.openscanner.core.navigation.BarcodeHistoryRoute
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * A capture mode the Tools hub opens the camera in. Every mode the camera offers has one of these, so the hub lists the
 * whole camera without the camera module knowing the hub exists.
 *
 * [modeId] is the camera's own id for the mode (`CaptureMode.id`), which [CameraRoute] carries into the camera.
 */
abstract class CaptureTool(
    override val id: String,
    override val group: ToolGroup,
    override val titleRes: Int,
    override val subtitleRes: Int,
    override val icon: ImageVector,
    override val order: Int,
    override val recommended: Boolean,
    private val modeId: String,
) : ToolDescriptor {
    override fun routeFor(documentId: String?): NavKey = CameraRoute(modeId = modeId)
}

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class DocumentScanTool : CaptureTool(
    id = "scan.document",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_document_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_document_subtitle,
    icon = OsIcons.Scan,
    order = 0,
    recommended = true,
    modeId = "document",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ReceiptScanTool : CaptureTool(
    id = "scan.receipt",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_receipt_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_receipt_subtitle,
    icon = OsIcons.Receipt,
    order = 10,
    recommended = false,
    modeId = "receipt",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class IdCardScanTool : CaptureTool(
    id = "scan.idcard",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_idcard_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_idcard_subtitle,
    icon = OsIcons.IdCard,
    order = 20,
    recommended = false,
    modeId = SourceMode.ID_CARD.id,
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class BookScanTool : CaptureTool(
    id = "scan.book",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_book_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_book_subtitle,
    icon = OsIcons.Book,
    order = 30,
    recommended = false,
    modeId = "book",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class WhiteboardScanTool : CaptureTool(
    id = "scan.whiteboard",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_whiteboard_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_whiteboard_subtitle,
    icon = OsIcons.Page,
    order = 40,
    recommended = false,
    modeId = "whiteboard",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class BusinessCardScanTool : CaptureTool(
    id = "scan.businesscard",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_businesscard_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_businesscard_subtitle,
    icon = OsIcons.IdCard,
    order = 50,
    recommended = false,
    modeId = "businesscard",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PassportScanTool : CaptureTool(
    id = "scan.passport",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_passport_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_passport_subtitle,
    icon = OsIcons.IdCard,
    order = 60,
    recommended = false,
    modeId = "passport",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class TableScanTool : CaptureTool(
    id = "scan.table",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_table_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_table_subtitle,
    icon = OsIcons.Pages,
    order = 70,
    recommended = false,
    modeId = "table",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PhotoScanTool : CaptureTool(
    id = "scan.photo",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_photo_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_photo_subtitle,
    icon = OsIcons.Camera,
    order = 80,
    recommended = false,
    modeId = "photo",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class IdPhotoScanTool : CaptureTool(
    id = "scan.idphoto",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_idphoto_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_idphoto_subtitle,
    icon = OsIcons.Camera,
    order = 90,
    recommended = false,
    modeId = "idphoto",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class TextGrabScanTool : CaptureTool(
    id = "scan.textgrab",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_textgrab_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_textgrab_subtitle,
    icon = OsIcons.Text,
    order = 100,
    recommended = false,
    modeId = "textgrab",
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class BarcodeScanTool : CaptureTool(
    id = "scan.barcode",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_barcode_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_barcode_subtitle,
    icon = OsIcons.Qr,
    order = 110,
    recommended = false,
    modeId = SourceMode.BARCODE.id,
)

@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class LongScanTool : CaptureTool(
    id = "scan.long",
    group = ToolGroup.SCAN,
    titleRes = R.string.os_feature_tools_impl_tool_scan_long_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_scan_long_subtitle,
    icon = OsIcons.Pages,
    order = 120,
    recommended = false,
    modeId = "long",
)

/** The evidence mode, which keeps a signed record with the pages (FR-SEC-005). It lives under Secure. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class EvidenceCaptureTool : CaptureTool(
    id = "secure.evidence",
    group = ToolGroup.SECURE,
    titleRes = R.string.os_feature_tools_impl_tool_secure_evidence_title,
    subtitleRes = R.string.os_feature_tools_impl_tool_secure_evidence_subtitle,
    icon = OsIcons.Shield,
    order = 10,
    recommended = false,
    modeId = "evidence",
)

/** Bringing pictures and PDFs in as pages (FR-LIB-001). The import screen chooses between photos and files. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ImportTool : ToolDescriptor {
    override val id: String = "scan.import"
    override val group: ToolGroup = ToolGroup.SCAN
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_import_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_import_subtitle
    override val icon: ImageVector = OsIcons.Download
    override val order: Int = 130

    override fun routeFor(documentId: String?): NavKey = ImportRoute()
}

/** What the barcode mode has read, with clear (FR-CAP barcode history). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class BarcodeHistoryTool : ToolDescriptor {
    override val id: String = "scan.barcode-history"
    override val group: ToolGroup = ToolGroup.SCAN
    override val titleRes: Int = R.string.os_feature_tools_impl_tool_barcode_history_title
    override val subtitleRes: Int = R.string.os_feature_tools_impl_tool_barcode_history_subtitle
    override val icon: ImageVector = OsIcons.Qr
    override val order: Int = 140

    override fun routeFor(documentId: String?): NavKey = BarcodeHistoryRoute
}
