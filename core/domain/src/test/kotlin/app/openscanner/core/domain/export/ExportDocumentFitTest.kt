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
    fun a_workbook_is_written_again_each_time_so_a_corrected_cell_is_never_served_from_the_cache() = runTest {
        // The cells are saved beside the page, not in its render or its text, so the cache key does not change when one is corrected.
        var cell = "12"
        var writes = 0
        val workbook = object : Exporter {
            override val format = ExportFormat.XLSX

            override suspend fun export(
                document: Document,
                pages: List<ExportPage>,
                spec: ExportSpec,
                destination: String,
            ): ExportArtifact {
                writes++
                File(destination).apply { parentFile?.mkdirs() }.writeText(cell)
                return ExportArtifact(destination, format, format.mimeType, File(destination).length(), "c.xlsx")
            }
        }
        val pipeline = ExportDocument(ExporterRegistry(listOf(workbook)), temp.store, source, dispatchers)

        pipeline.export(document, ExportSpec(ExportFormat.XLSX)).getOrThrow()
        cell = "21"
        val second = pipeline.export(document, ExportSpec(ExportFormat.XLSX)).getOrThrow()

        assertThat(writes).isEqualTo(2)
        assertThat(File(second.path).readText()).isEqualTo("21")
    }

    @Test
    fun a_masked_copy_is_never_written_as_text_which_the_masks_cannot_black_out() = runTest {
        var asked = false
        val text = object : Exporter {
            override val format = ExportFormat.TXT

            override suspend fun export(
                document: Document,
                pages: List<ExportPage>,
                spec: ExportSpec,
                destination: String,
            ): ExportArtifact {
                asked = true
                error("a masked copy must not reach a text writer")
            }
        }
        val pipeline = ExportDocument(ExporterRegistry(listOf(exporter, text)), temp.store, source, dispatchers)
        val masked = ExportSpec(
            ExportFormat.TXT,
            masks = listOf(PageMask(0, listOf(app.openscanner.engine.imaging.RedactRegion(0.1f, 0.1f, 0.5f, 0.2f)))),
        )

        val result = pipeline.export(document, masked)

        assertThat(result.errorOrNull()?.messageKey).isEqualTo("export_masked_format")
        assertThat(asked).isFalse()
    }

    @Test
    fun a_spec_without_a_cap_is_built_once_as_it_is() = runTest {
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF)).getOrNull()!!

        assertThat(exporter.specs).hasSize(1)
        assertThat(result.capBytes).isNull()
        assertThat(result.missedCap).isFalse()
        assertThat(result.effectiveSpec).isEqualTo(ExportSpec(ExportFormat.PDF))
    }

    @Test
    fun the_artifact_records_the_spec_it_was_built_at_when_a_cap_changed_it() = runTest {
        // Under a 5,000-byte cap the search lowers the resolution, so the file is not at the setting the person asked for (A10b-201).
        // The base is quality 90, not the default 85 (A4a-012): at 85 quality alone meets the cap, and the resolution axis is not reached.
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, quality = 90, maxBytes = 5_000)).getOrNull()!!

        val built = result.effectiveSpec!!
        assertThat(built.maxLongEdgePx).isLessThan(ExportSpec.DEFAULT_MAX_LONG_EDGE)
        assertThat(built.maxLongEdgePx).isEqualTo(exporter.specs.last().maxLongEdgePx)
        assertThat(built.maxBytes).isNull()
    }

    @Test
    fun the_first_setting_that_fits_under_the_cap_is_the_one_exported() = runTest {
        // The base is quality 90, not the default 85 (A4a-012): at 85 quality alone fits the cap, so the resolution axis is not reached.
        // Quality 90 is 9,000 bytes; quality alone gets as low as 5,000, which is not under 4,800 (the cap less its margin),
        // so the search spends the resolution axis next and finds it there.
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, quality = 90, maxBytes = 5_000)).getOrNull()!!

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
    fun a_split_search_that_cannot_fit_is_bounded_and_leaves_no_part_files() = runTest {
        // Ten pages, each over the cap on its own even at one bit: no part count can fit. The search used to try every count from 2
        // to 10 at up to eight builds a part (A4c-011); now it tries the estimated count and the next, within one budget.
        val tenPages = document.copy(pageCount = 10)
        var builds = 0
        val perPage = object : Exporter {
            override val format = ExportFormat.PDF

            override suspend fun export(
                document: Document,
                pages: List<ExportPage>,
                spec: ExportSpec,
                destination: String,
            ): ExportArtifact {
                builds++
                val count = spec.pageRange.indices(10).size
                val size = count * if (spec.oneBit) 300 else spec.quality * 100
                File(destination).apply { parentFile?.mkdirs() }.writeBytes(ByteArray(size))
                return ExportArtifact(destination, format, format.mimeType, size.toLong(), "c.pdf")
            }
        }
        val pipeline = ExportDocument(ExporterRegistry(listOf(perPage)), temp.store, source, dispatchers)

        val result = pipeline.export(tenPages, ExportSpec(ExportFormat.PDF, maxBytes = 100)).getOrNull()!!

        assertThat(result.parts).isEqualTo(1)
        assertThat(result.missedCap).isTrue()
        // Eight builds for the whole document, at most eight for the one part tried before the count was given up.
        assertThat(builds).isAtMost(16)
        // The part files of the count that did not fit were removed; the whole-document attempts stay cached.
        val exports = File(result.path).parentFile!!.listFiles()!!.filter { it.isFile && it.length() < 3_000 }
        assertThat(exports).isEmpty()
    }

    @Test
    fun a_cap_the_first_try_already_meets_exports_the_users_own_setting() = runTest {
        val result = exportDocument().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 50_000)).getOrNull()!!

        assertThat(exporter.specs).hasSize(1)
        assertThat(exporter.specs.single().quality).isEqualTo(ExportSpec.DEFAULT_QUALITY)
        assertThat(result.missedCap).isFalse()
    }

    @Test
    fun a_cached_export_is_named_by_its_template_not_by_the_template_text() = runTest {
        // The first export writes the file; the second is answered from the cache, and its name must be the one the template gives.
        val spec = ExportSpec(ExportFormat.PDF, filename = "{title} {pages}p")
        val onePageDocument = document.copy(pageCount = 1)
        exportDocument().export(onePageDocument, spec).getOrNull()!!

        val cached = exportDocument().export(onePageDocument, spec).getOrNull()!!

        assertThat(cached.displayName).isEqualTo("Contract 1p.pdf")
    }
}
