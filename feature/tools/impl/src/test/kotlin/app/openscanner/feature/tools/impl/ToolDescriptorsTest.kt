// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import app.openscanner.core.model.SourceMode
import app.openscanner.core.navigation.BarcodeHistoryRoute
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.navigation.VerifyRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The tools this module contributes: each one's id, group and route, and the rules the lists rely on (every id unique, a document
 * tool opens nothing until given a document, scan modes stay in the scan group).
 *
 * [allTools] is the list the graph's multibinding would collect from this module; the registration test in the app module
 * checks that every descriptor class really is contributed.
 */
class ToolDescriptorsTest {
    private val allTools: List<ToolDescriptor> = listOf(
        DocumentScanTool(),
        ReceiptScanTool(),
        IdCardScanTool(),
        BookScanTool(),
        WhiteboardScanTool(),
        BusinessCardScanTool(),
        PassportScanTool(),
        TableScanTool(),
        PhotoScanTool(),
        IdPhotoScanTool(),
        TextGrabScanTool(),
        BarcodeScanTool(),
        LongScanTool(),
        EvidenceCaptureTool(),
        ImportTool(),
        BarcodeHistoryTool(),
        ExportTool(),
        TextTool(),
        VerifyTool(),
    )

    @Test
    fun `every tool id is unique, because the recent list stores ids`() {
        val ids = allTools.map { it.id }

        assertThat(ids.toSet()).hasSize(ids.size)
    }

    @Test
    fun `every tool has real string resources for its name and line`() {
        allTools.forEach { tool ->
            assertThat(tool.titleRes).isNotEqualTo(0)
            assertThat(tool.subtitleRes).isNotEqualTo(0)
            assertThat(tool.titleRes).isNotEqualTo(tool.subtitleRes)
        }
    }

    @Test
    fun `the capture modes route to the camera in their own mode`() {
        val expected = mapOf(
            DocumentScanTool() to "document",
            ReceiptScanTool() to "receipt",
            IdCardScanTool() to SourceMode.ID_CARD.id,
            BookScanTool() to "book",
            WhiteboardScanTool() to "whiteboard",
            BusinessCardScanTool() to "businesscard",
            PassportScanTool() to "passport",
            TableScanTool() to "table",
            PhotoScanTool() to "photo",
            IdPhotoScanTool() to "idphoto",
            TextGrabScanTool() to "textgrab",
            BarcodeScanTool() to SourceMode.BARCODE.id,
            LongScanTool() to "long",
            EvidenceCaptureTool() to "evidence",
        )

        expected.forEach { (tool, mode) ->
            assertThat(tool.routeFor(null)).isEqualTo(CameraRoute(modeId = mode))
        }
    }

    @Test
    fun `the capture modes sit in the scan group, except the evidence mode, which is under sign and protect`() {
        val captures = allTools.filterIsInstance<CaptureTool>()

        assertThat(captures.filter { it.group == ToolGroup.PROTECT }.map { it.id }).containsExactly("secure.evidence")
        assertThat(captures.filter { it.group == ToolGroup.SCAN }).hasSize(captures.size - 1)
    }

    @Test
    fun `import starts a PDF, and barcode history is folded under money and records`() {
        assertThat(ImportTool().group).isEqualTo(ToolGroup.START)
        assertThat(ImportTool().routeFor(null)).isEqualTo(ImportRoute())
        assertThat(BarcodeHistoryTool().group).isEqualTo(ToolGroup.RECORDS)
        assertThat(BarcodeHistoryTool().folded).isTrue()
        assertThat(BarcodeHistoryTool().routeFor(null)).isEqualTo(BarcodeHistoryRoute)
    }

    @Test
    fun `share, text and check evidence sit in their groups, with text folded`() {
        assertThat(ExportTool().group).isEqualTo(ToolGroup.SHARE)
        assertThat(TextTool().group).isEqualTo(ToolGroup.SHARE)
        assertThat(TextTool().folded).isTrue()
        assertThat(VerifyTool().group).isEqualTo(ToolGroup.PROTECT)
    }

    @Test
    fun `the document tools need a document, and open nothing without one`() {
        val documentTools = listOf(ExportTool(), TextTool(), VerifyTool())

        documentTools.forEach { tool ->
            assertThat(tool.needsDocument).isTrue()
            assertThat(tool.routeFor(null)).isNull()
        }
    }

    @Test
    fun `each document tool opens its own screen on the chosen document`() {
        assertThat(ExportTool().routeFor("d1")).isEqualTo(ShareRoute(documentId = "d1"))
        assertThat(TextTool().routeFor("d1")).isEqualTo(DocumentRoute(documentId = "d1"))
        assertThat(VerifyTool().routeFor("d1")).isEqualTo(VerifyRoute(documentId = "d1"))
    }

    @Test
    fun `the tools that need no document do not ask for one`() {
        allTools.filterNot { it is ExportTool || it is TextTool || it is VerifyTool }.forEach { tool ->
            assertThat(tool.needsDocument).isFalse()
        }
    }
}
