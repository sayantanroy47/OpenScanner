// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile
import kotlin.time.Instant

/**
 * A page saved as a picture says the resolution it prints at, so an A4 scan prints as A4 rather than at the viewer's guess of 72 or
 * 96 DPI, which makes it three or four times too large (A JPG folder, a ZIP of JPGs).
 */
class PrintResolutionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val document = Document(
        id = DocumentId("d1"),
        title = "Lease",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    /** The JFIF header the platform's encoder writes (no unit, a density of 1 by 1), then the end of the image. */
    private fun jfif(): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
        0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0xFF.toByte(), 0xD9.toByte(),
    )

    private fun density(jpeg: ByteArray): Pair<Int, Int> =
        (jpeg[13].toInt()) to (((jpeg[14].toInt() and 0xFF) shl 8) or (jpeg[15].toInt() and 0xFF))

    @Test
    fun an_a4_page_at_300_dpi_is_300_dpi_and_a_smaller_render_says_its_own() {
        val a4 = ExportPage(0, jfif(), 2480, 3508)
        val half = ExportPage(0, jfif(), 1240, 1754, sheetWidthPx = 2480, sheetHeightPx = 3508)

        assertThat(printDpi(a4, ExportSpec(ExportFormat.JPG), PaperPreset.A4)).isEqualTo(300)
        assertThat(printDpi(half, ExportSpec(ExportFormat.JPG), PaperPreset.A4)).isEqualTo(150)
    }

    @Test
    fun a_page_on_a_named_paper_of_another_shape_prints_inside_it() {
        // A receipt 1000 x 4000 px on Letter: it fits by its height, 11 inches, so it is about 364 DPI.
        val receipt = ExportPage(0, jfif(), 1000, 4000)

        assertThat(printDpi(receipt, ExportSpec(ExportFormat.JPG, pageSize = PaperPreset.LETTER), PaperPreset.A4)).isEqualTo(364)
    }

    @Test
    fun a_jpg_folder_and_a_zip_carry_the_resolution_in_each_picture() = runTest {
        val pages = listOf(ExportPage(0, jfif(), 2480, 3508), ExportPage(1, jfif(), 2480, 3508))
        val dispatchers = TestDispatchers(eager = true)

        val jpg = JpegExporter(dispatchers, regionPaper = { PaperPreset.A4 })
            .export(document, pages, ExportSpec(ExportFormat.JPG), File(folder.root, "jpg").absolutePath)
        val zip = ZipExporter(dispatchers, regionPaper = { PaperPreset.A4 })
            .export(document, pages, ExportSpec(ExportFormat.ZIP), File(folder.root, "out.zip").absolutePath)

        File(jpg.path).listFiles()!!.forEach { assertThat(density(it.readBytes())).isEqualTo(1 to 300) }
        ZipFile(zip.path).use { archive ->
            archive.entries().toList().forEach { entry ->
                assertThat(density(archive.getInputStream(entry).readBytes())).isEqualTo(1 to 300)
                // A JPEG does not compress: it is stored as it is, not deflated at level 0.
                assertThat(entry.method).isEqualTo(java.util.zip.ZipEntry.STORED)
            }
        }
    }
}
