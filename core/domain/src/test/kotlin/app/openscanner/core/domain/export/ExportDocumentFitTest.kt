// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.time.Instant

/** "Fit under X" through the export pipeline (M1 1.11-07, FR-PDF-005). */
class ExportDocumentFitTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)

    private val document = Document(
        id = DocumentId("d1"),
        title = "Contract",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private val source = object : PageSource {
        override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean) =
            listOf(ExportPage(0, ByteArray(8), 100, 100))
    }

    /** An exporter whose file is as big as the settings say: a quality point costs 100 bytes, a bilevel page is 300. */
    private class SizedExporter : Exporter {
        override val format = ExportFormat.PDF
        val specs = mutableListOf<ExportSpec>()

        override suspend fun export(
            document: Document,
            pages: List<ExportPage>,
            spec: ExportSpec,
            destination: String,
        ): ExportArtifact {
            specs += spec
            val size = if (spec.oneBit)
                300
            else
                spec.quality * 100 * spec.maxLongEdgePx /
                    ExportSpec.DEFAULT_MAX_LONG_EDGE
            File(destination).apply { parentFile?.mkdirs() }.writeBytes(ByteArray(size))
            return ExportArtifact(destination, format, format.mimeType, size.toLong(), "c.pdf")
        }
    }

    private val exporter = SizedExporter()
    private fun exportDocument() = ExportDocument(ExporterRegistry(listOf(exporter)), temp.store, source, dispatchers)

    @Test
    fun a_spec_without_a_cap_is_built_once_as_it_is() = runTest {
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF)).getOrNull()!!

        assertThat(exporter.specs).hasSize(1)
        assertThat(result.capBytes).isNull()
        assertThat(result.missedCap).isFalse()
    }

    @Test
    fun the_first_setting_that_fits_under_the_cap_is_the_one_exported() = runTest {
        // Quality 90 is 9,000 bytes; quality alone gets as low as 5,000, which is not under 4,800 (the cap less its margin),
        // so the search spends the resolution axis next and finds it there.
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 5_000)).getOrNull()!!

        assertThat(result.sizeBytes).isAtMost(5_000)
        assertThat(result.capBytes).isEqualTo(5_000)
        assertThat(result.missedCap).isFalse()
        assertThat(exporter.specs.last().maxLongEdgePx).isLessThan(ExportSpec.DEFAULT_MAX_LONG_EDGE)
        // Every attempt was a real export with the cap taken off, none was repeated, and the winner was not built twice.
        assertThat(exporter.specs.all { it.maxBytes == null }).isTrue()
        assertThat(exporter.specs.distinct()).isEqualTo(exporter.specs)
        assertThat(exporter.specs.map { it.quality }).isInOrder(Comparator.reverseOrder<Int>())
    }

    @Test
    fun a_cap_that_only_one_bit_can_meet_falls_through_to_one_bit() = runTest {
        // 3,000 bytes: below what quality 40 gives (4,000) and below what the smallest resolution gives, but above 300.
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 1_000)).getOrNull()!!

        assertThat(exporter.specs.last().oneBit).isTrue()
        assertThat(result.sizeBytes).isEqualTo(300)
        assertThat(result.missedCap).isFalse()
    }

    @Test
    fun a_cap_nothing_can_meet_returns_the_smallest_attempt_marked_as_missed() = runTest {
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 100)).getOrNull()!!

        assertThat(result.sizeBytes).isEqualTo(300)
        assertThat(result.missedCap).isTrue()
        assertThat(result.capBytes).isEqualTo(100)
    }

    @Test
    fun a_pdf_no_setting_can_fit_is_cut_into_the_fewest_parts_that_each_fit() = runTest {
        // Four pages, a one-bit page is 300 bytes: the whole is 1,200, never under 700, but two pages (600) are.
        val fourPages = document.copy(pageCount = 4)
        val perPage = object : Exporter {
            override val format = ExportFormat.PDF

            override suspend fun export(
                document: Document,
                pages: List<ExportPage>,
                spec: ExportSpec,
                destination: String,
            ): ExportArtifact {
                val count = spec.pageRange.indices(4).size
                val size = count * if (spec.oneBit) 300 else spec.quality * 100
                File(destination).apply { parentFile?.mkdirs() }.writeBytes(ByteArray(size))
                return ExportArtifact(destination, format, format.mimeType, size.toLong(), "c.pdf")
            }
        }
        val pipeline = ExportDocument(ExporterRegistry(listOf(perPage)), temp.store, source, dispatchers)

        val result = pipeline.export(fourPages, ExportSpec(ExportFormat.PDF, maxBytes = 700)).getOrNull()!!

        assertThat(result.parts).isEqualTo(2)
        assertThat(result.missedCap).isFalse()
        val files = File(result.path).listFiles()!!.sortedBy { it.name }
        assertThat(files.map { it.name }).containsExactly("Contract (1 of 2).pdf", "Contract (2 of 2).pdf").inOrder()
        assertThat(files.all { it.length() <= 700 }).isTrue()
    }

    @Test
    fun a_cap_the_first_try_already_meets_exports_the_users_own_setting() = runTest {
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 50_000)).getOrNull()!!

        assertThat(exporter.specs).hasSize(1)
        assertThat(exporter.specs.single().quality).isEqualTo(ExportSpec.DEFAULT_QUALITY)
        assertThat(result.missedCap).isFalse()
    }
}
