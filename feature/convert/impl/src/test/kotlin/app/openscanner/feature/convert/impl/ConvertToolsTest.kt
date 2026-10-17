// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.ImagesToPdfRoute
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The two conversion tools as the Tools hub lists them. */
class ConvertToolsTest {
    @Test
    fun `both conversion tools are under Convert and open their own screens`() {
        val images = ImagesToPdfTool()
        val pdf = PdfToImagesTool()

        assertThat(images.group).isEqualTo(ToolGroup.CONVERT)
        assertThat(pdf.group).isEqualTo(ToolGroup.CONVERT)
        assertThat(images.routeFor(null)).isEqualTo(ImagesToPdfRoute)
        assertThat(pdf.routeFor(null)).isEqualTo(PdfToImagesRoute)
    }

    @Test
    fun `neither conversion tool needs a document, because they make or read their own files`() {
        assertThat(ImagesToPdfTool().needsDocument).isFalse()
        assertThat(PdfToImagesTool().needsDocument).isFalse()
    }

    @Test
    fun `both conversion tools are recommended, and images to PDF leads`() {
        assertThat(ImagesToPdfTool().recommended).isTrue()
        assertThat(PdfToImagesTool().recommended).isTrue()
        assertThat(ImagesToPdfTool().order).isLessThan(PdfToImagesTool().order)
    }

    @Test
    fun `the two tools have different ids, because the recent list stores ids`() {
        assertThat(ImagesToPdfTool().id).isNotEqualTo(PdfToImagesTool().id)
    }

    @Test
    fun `the archival images tool is under Convert, opens its screen and needs no document`() {
        val archival = ArchivalImagesTool()

        assertThat(archival.group).isEqualTo(ToolGroup.CONVERT)
        assertThat(archival.routeFor(null)).isEqualTo(ArchivalImagesRoute)
        assertThat(archival.needsDocument).isFalse()
    }

    @Test
    fun `the archival images tool has an id of its own and is not recommended, so the hub keeps its Recommended row short`() {
        val archival = ArchivalImagesTool()

        assertThat(archival.id).isNotEqualTo(PdfToImagesTool().id)
        assertThat(archival.id).isNotEqualTo(ImagesToPdfTool().id)
        assertThat(archival.recommended).isFalse()
        assertThat(archival.order).isGreaterThan(PdfToImagesTool().order)
    }
}
