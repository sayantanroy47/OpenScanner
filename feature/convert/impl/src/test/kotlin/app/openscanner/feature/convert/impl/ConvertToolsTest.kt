// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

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
}
