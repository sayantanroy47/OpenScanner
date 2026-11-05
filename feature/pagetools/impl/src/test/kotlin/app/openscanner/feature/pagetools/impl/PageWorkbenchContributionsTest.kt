// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.PdfWorkbenchRoute
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.navigation.destinationFor
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageWorkbenchContributionsTest {
    @Test
    fun `the workbench opens without a document, so the hub does not ask for one first`() {
        val tool = PageWorkbenchTool()

        assertThat(tool.needsDocument).isFalse()
        assertThat(tool.routeFor(documentId = null)).isEqualTo(PdfWorkbenchRoute(documentId = null))
        assertThat(tool.group).isEqualTo(ToolGroup.PAGES)
    }

    @Test
    fun `a document the hub passes in is put in the grid`() {
        assertThat(PageWorkbenchTool().routeFor(documentId = "doc-1")).isEqualTo(PdfWorkbenchRoute(documentId = "doc-1"))
    }

    @Test
    fun `a scan is offered the workbench through its PDF copy, since the grid reads only a PDF file`() {
        val pdf = testDocument("pdf", "Report").copy(kind = DocumentKind.PDF)
        val scan = testDocument("scan", "Scan").copy(kind = DocumentKind.SCAN)

        assertThat(WorkbenchPdfAction.isAvailable(pdf)).isTrue()
        assertThat(WorkbenchPdfAction.isAvailable(scan)).isTrue()
        assertThat(WorkbenchPdfAction.destination(pdf)).isEqualTo(PdfWorkbenchRoute(documentId = "pdf"))
        assertThat(WorkbenchPdfAction.destinationFor(scan)).isEqualTo(PdfCopyRoute(documentId = "scan", actionId = "pdf.workbench"))
    }

    @Test
    fun `a scan chosen for the workbench from All tools goes through the PDF copy step too`() {
        assertThat(PageWorkbenchTool().needsPdf).isTrue()
    }

    @Test
    fun `the workbench's tool and action ids are distinct from the page tools' ids`() {
        val toolIds = pdfToolDescriptors().map { it.id }

        assertThat(toolIds).doesNotContain(PageWorkbenchTool().id)
        assertThat(WorkbenchPdfAction.id).isNotEqualTo("pdf.organize")
    }
}
