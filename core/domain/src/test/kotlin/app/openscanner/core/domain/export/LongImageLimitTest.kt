// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.time.Instant

/** A long image that cannot be built says why, before anything is decoded (M1 1.11-12). */
class LongImageLimitTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val document = Document(
        id = DocumentId("d1"),
        title = "Contract",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private suspend fun reasonFor(pages: List<ExportPage>): String? = try {
        LongImageExporter(TestDispatchers(eager = true))
            .export(document, pages, ExportSpec(ExportFormat.LONG_IMAGE), temp.newFolder().resolve("x.jpg").path)
        null
    } catch (refused: ExportException) {
        refused.reasonKey
    }

    private fun page(index: Int, width: Int, height: Int) = ExportPage(index, ByteArray(1), width, height)

    @Test
    fun more_than_twenty_five_pages_is_refused_by_name() = runTest {
        assertThat(reasonFor((0 until 26).map { page(it, 100, 100) })).isEqualTo("export_too_many_pages")
    }

    @Test
    fun a_picture_too_large_to_allocate_is_refused_by_name() = runTest {
        // Twenty pages of A4 at 300 dpi: 2480 x 3508 each, about 174 megapixels stitched.
        assertThat(reasonFor((0 until 20).map { page(it, 2480, 3508) })).isEqualTo("export_too_large")
    }

    @Test
    fun no_pages_is_its_own_reason() = runTest {
        assertThat(reasonFor(emptyList())).isEqualTo("export_no_pages")
    }
}
