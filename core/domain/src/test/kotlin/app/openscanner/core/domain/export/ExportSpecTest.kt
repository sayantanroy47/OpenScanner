// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/**
 * The export value types (FR-SND-001, FR-PDF-005).
 *
 * These are the parts of an export that decide what the user gets, so they are tested away from any
 * encoder: the page-range parser is what a user types, and the cache key is what decides whether an
 * export is rebuilt.
 */
class ExportSpecTest {
    @Test
    fun `a page range parses what a user types`() {
        assertThat(PageRange.parse("")).isEqualTo(PageRange.All)
        assertThat(PageRange.parse("all")).isEqualTo(PageRange.All)
        assertThat(PageRange.parse("3")).isEqualTo(PageRange.Single(2))
        assertThat(PageRange.parse("2-5")).isEqualTo(PageRange.Span(2, 5))
        // A reversed range is the same range, not an error.
        assertThat(PageRange.parse("5-2")).isEqualTo(PageRange.Span(5, 2))
        // Unreadable input falls back rather than failing an export.
        assertThat(PageRange.parse("nonsense")).isEqualTo(PageRange.All)
        assertThat(PageRange.parse("0")).isEqualTo(PageRange.All)
        assertThat(PageRange.parse("-")).isEqualTo(PageRange.All)
    }

    @Test
    fun `a page range resolves to indices inside the document`() {
        assertThat(PageRange.All.indices(4)).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(PageRange.Single(0).indices(4)).containsExactly(0)
        assertThat(PageRange.Span(2, 3).indices(4)).containsExactly(1, 2).inOrder()
        // Out-of-range values are clamped to the document, never past it.
        assertThat(PageRange.Span(3, 99).indices(4)).containsExactly(2, 3).inOrder()
        assertThat(PageRange.Single(99).indices(4)).containsExactly(3)
        // An empty document selects nothing rather than throwing.
        assertThat(PageRange.All.indices(0)).isEmpty()
    }

    @Test
    fun `coversAll is true only for the whole document`() {
        assertThat(PageRange.All.coversAll(5)).isTrue()
        assertThat(PageRange.Span(1, 5).coversAll(5)).isTrue()
        assertThat(PageRange.Span(1, 4).coversAll(5)).isFalse()
        assertThat(PageRange.Single(1).coversAll(1)).isTrue()
    }

    @Test
    fun `the cache key changes when the output would change`() {
        val base = ExportSpec(format = ExportFormat.PDF)
        assertThat(base.cacheKey()).isEqualTo(ExportSpec(format = ExportFormat.PDF).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(format = ExportFormat.ZIP).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(pageRange = PageRange.Span(1, 2)).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(quality = 50).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(pageSize = PaperPreset.A4).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(filename = "other").cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(maxBytes = 1_000_000).cacheKey())
        assertThat(base.cacheKey()).isNotEqualTo(base.copy(includeTextLayer = false).cacheKey())
    }

    @Test
    fun `filenames resolve the documented tokens`() {
        val document = document()
        val now = java.time.LocalDateTime.of(2026, 10, 7, 14, 5, 30)

        assertThat(FilenameTemplate.resolve("{title}", document, 12, now = now))
            .isEqualTo("Electricity bill")
        assertThat(FilenameTemplate.resolve("{date}", document, 12, now = now)).isEqualTo("2026-10-07")
        assertThat(FilenameTemplate.resolve("{date:dd-MM}", document, 12, now = now))
            .isEqualTo("07-10")
        assertThat(FilenameTemplate.resolve("{pages}", document, 12, now = now)).isEqualTo("12")
        assertThat(FilenameTemplate.resolve("{counter:3}", document, 12, counter = 7, now = now))
            .isEqualTo("007")
        assertThat(FilenameTemplate.resolve("{type}", document, 12, now = now)).isEqualTo("receipt")
        assertThat(
            FilenameTemplate.resolve("{date}_{title}", document, 12, now = now),
        ).isEqualTo("2026-10-07_Electricity bill")
    }

    @Test
    fun `the barcode and the serial number of a document are tokens and are empty when nothing was read`() {
        val read = document().copy(barcode = "INV-2024-0042", asn = 123L)
        val now = java.time.LocalDateTime.of(2026, 10, 7, 14, 5, 30)

        assertThat(FilenameTemplate.resolve("{barcode}_{title}", read, 3, now = now))
            .isEqualTo("INV-2024-0042_Electricity bill")
        assertThat(FilenameTemplate.resolve("ASN{asn}", read, 3, now = now)).isEqualTo("ASN123")
        // Nothing read: the token is empty, not the word "null", and the name is tidied.
        assertThat(FilenameTemplate.resolve("{barcode} {title}", document(), 3, now = now))
            .isEqualTo("Electricity bill")
        assertThat(FilenameTemplate.resolve("{asn}", document(), 3, now = now)).isEqualTo("Scan")
    }

    @Test
    fun `filenames are made safe for a filesystem`() {
        // Separators, control characters and a trailing dot all disappear.
        assertThat(FilenameTemplate.sanitise("a/b\\c:d*e?f\"g<h>i|j")).isEqualTo("a b c d e f g h i j")
        assertThat(FilenameTemplate.sanitise("trailing.")).isEqualTo("trailing")
        assertThat(FilenameTemplate.sanitise("   ")).isEqualTo("Scan")
        // A reserved Windows device name would make the file unwritable.
        assertThat(FilenameTemplate.sanitise("CON")).isEqualTo("CON_")
        // An over-long name is bounded rather than rejected.
        assertThat(FilenameTemplate.sanitise("x".repeat(400)).length).isAtMost(120)
    }

    @Test
    fun `an extension is appended exactly once`() {
        assertThat(FilenameTemplate.withExtension("report", ExportFormat.PDF)).isEqualTo("report.pdf")
        assertThat(FilenameTemplate.withExtension("report.pdf", ExportFormat.PDF)).isEqualTo("report.pdf")
        assertThat(FilenameTemplate.withExtension("report.PDF", ExportFormat.PDF)).isEqualTo("report.PDF")
        assertThat(FilenameTemplate.withExtension("scan", ExportFormat.ZIP)).isEqualTo("scan.zip")
    }

    @Test
    fun `split parts are named predictably`() {
        assertThat(FilenameTemplate.partName("report.pdf", 0, 3, ExportFormat.PDF))
            .isEqualTo("report (1 of 3).pdf")
        assertThat(FilenameTemplate.partName("report.pdf", 2, 3, ExportFormat.PDF))
            .isEqualTo("report (3 of 3).pdf")
    }

    @Test
    fun `the registry refuses two exporters for one format`() {
        val duplicate = listOf(NullExporter(ExportFormat.PDF), NullExporter(ExportFormat.PDF))
        assertFailsWith<IllegalArgumentException> { ExporterRegistry(duplicate) }
    }

    @Test
    fun `the registry reports which formats it has`() {
        val registry = ExporterRegistry(listOf(NullExporter(ExportFormat.PDF)))
        assertThat(registry.supports(ExportFormat.PDF)).isTrue()
        assertThat(registry.supports(ExportFormat.ZIP)).isFalse()
        assertThat(registry.available).containsExactly(ExportFormat.PDF)
        assertFailsWith<IllegalStateException> { registry.forFormat(ExportFormat.ZIP) }
    }

    private fun document() = Document(
        id = DocumentId("d1"),
        title = "Electricity bill",
        docType = DocumentType.RECEIPT,
        sourceMode = SourceMode.RECEIPT,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )
}

/** A registry entry that produces nothing; the registry's rules are what is under test here. */
private class NullExporter(override val format: ExportFormat) : Exporter {
    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = ExportArtifact(destination, format, format.mimeType, 0, "x")
}
