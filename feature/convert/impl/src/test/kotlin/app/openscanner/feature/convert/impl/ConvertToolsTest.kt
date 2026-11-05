// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.navigation.FlowToPdfRoute
import app.openscanner.core.navigation.ImagesToPdfRoute
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.PdfToOfficeRoute
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** The two conversion tools as the Tools hub lists them. */
class ConvertToolsTest {
    @Test
    fun `images to PDF starts a PDF and PDF to pictures shares, and both open their own screens`() {
        val images = ImagesToPdfTool()
        val pdf = PdfToImagesTool()

        assertThat(images.group).isEqualTo(ToolGroup.START)
        assertThat(pdf.group).isEqualTo(ToolGroup.SHARE)
        assertThat(images.routeFor(null)).isEqualTo(ImagesToPdfRoute())
        assertThat(pdf.routeFor(null)).isEqualTo(PdfToImagesRoute())
    }

    @Test
    fun `neither conversion tool needs a document, because they make or read their own files`() {
        assertThat(ImagesToPdfTool().needsDocument).isFalse()
        assertThat(PdfToImagesTool().needsDocument).isFalse()
    }

    @Test
    fun `images to PDF leads the start group, ahead of PDF to pictures`() {
        assertThat(ImagesToPdfTool().order).isLessThan(PdfToImagesTool().order)
    }

    @Test
    fun `the two tools have different ids, because the recent list stores ids`() {
        assertThat(ImagesToPdfTool().id).isNotEqualTo(PdfToImagesTool().id)
    }

    @Test
    fun `each flowed text tool opens the flow screen for its own kind`() {
        assertThat(TextToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.PLAIN_TEXT))
        assertThat(MarkdownToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.MARKDOWN))
        assertThat(HtmlToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.HTML))
        assertThat(EpubToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.EPUB))
        assertThat(Fb2ToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.FB2))
        assertThat(WebToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.WEB))
        assertThat(ComicToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.COMIC))
        assertThat(MobiToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.MOBI))
        assertThat(XpsToPdfTool().routeFor(null)).isEqualTo(FlowToPdfRoute(FlowKind.XPS))
    }

    @Test
    fun `the flowed text tools are folded under Start a PDF, need no document and have distinct ids and orders`() {
        val tools = listOf(
            TextToPdfTool(), MarkdownToPdfTool(), HtmlToPdfTool(), EpubToPdfTool(),
            Fb2ToPdfTool(), WebToPdfTool(), ComicToPdfTool(), MobiToPdfTool(), XpsToPdfTool(),
        )

        assertThat(tools.map { it.group }.distinct()).containsExactly(ToolGroup.START)
        assertThat(tools.all { it.folded }).isTrue()
        assertThat(tools.any { it.needsDocument }).isFalse()
        assertThat(tools.map { it.id }.distinct()).hasSize(tools.size)
        assertThat(tools.map { it.order }.distinct()).hasSize(tools.size)
        assertThat(tools.map { it.id }).doesNotContain(ArchivalImagesTool().id)
    }

    @Test
    fun `the archival images tool sits under PDF to pictures, opens its screen and needs no document`() {
        val archival = ArchivalImagesTool()

        assertThat(archival.group).isEqualTo(ToolGroup.SHARE)
        assertThat(archival.advancedOf).isEqualTo("convert.pdf-to-images")
        assertThat(archival.routeFor(null)).isEqualTo(ArchivalImagesRoute())
        assertThat(archival.needsDocument).isFalse()
    }

    @Test
    fun `the archival images tool has an id of its own and is folded into PDF to pictures`() {
        val archival = ArchivalImagesTool()

        assertThat(archival.id).isNotEqualTo(PdfToImagesTool().id)
        assertThat(archival.id).isNotEqualTo(ImagesToPdfTool().id)
        assertThat(archival.order).isGreaterThan(PdfToImagesTool().order)
    }

    @Test
    fun `a scan is offered the PDF conversions, through its searchable PDF, but an empty scan is not`() {
        // A5-018: only PDFs could be converted, so a scan could never become a Word file or pictures.
        val epoch = Instant.fromEpochMilliseconds(0)
        fun document(kind: DocumentKind, pages: Int) =
            Document(DocumentId("d"), kind, title = "Lease", pageCount = pages, createdAt = epoch, updatedAt = epoch)
        val scan = document(DocumentKind.SCAN, pages = 3)
        assertThat(PdfToOfficeDocumentAction.isAvailable(scan)).isTrue()
        assertThat(PdfToImagesDocumentAction.isAvailable(scan)).isTrue()
        assertThat(PdfToOfficeDocumentAction.isAvailable(document(DocumentKind.SCAN, pages = 0))).isFalse()
        assertThat(PdfToOfficeDocumentAction.isAvailable(document(DocumentKind.PDF, pages = 0))).isTrue()
        assertThat(PdfToOfficeTool().pdfOnly).isFalse()
        assertThat(PdfToImagesTool().pdfOnly).isFalse()
        assertThat(PdfToOfficeTool().routeFor("d")).isEqualTo(PdfToOfficeRoute(documentId = "d"))
    }
}
