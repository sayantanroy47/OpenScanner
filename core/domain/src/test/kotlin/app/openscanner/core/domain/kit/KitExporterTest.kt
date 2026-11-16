// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.kit

import app.openscanner.core.common.OsError
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.KitEntity
import app.openscanner.core.database.KitItemEntity
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPage
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.Exporter
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.model.Document
import app.openscanner.core.model.KitId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeKitStore
import app.openscanner.core.testing.FakeMarkerPdfEditor
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfBookmark
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.zip.ZipFile

/** The kit export in both of its modes (FR-LIB-017): one ordered PDF with a bookmark per line, or a ZIP of one PDF per line. */
class KitExporterTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val kitStore = FakeKitStore()
    private val editor = FakeMarkerPdfEditor()
    private val exporter = RecordingExporter()

    private val pageSource = object : PageSource {
        override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> =
            spec.pageRange.indices(document.pageCount).map { ExportPage(it, { ByteArray(8) }, 100, 100) }
    }

    private val kitExporter by lazy {
        KitExporter(
            kits = KitRepository(kitStore.kits, db.documents, dispatchers),
            documents = DocumentRepository(
                db.documents,
                db.pages,
                db.versions,
                temp.store,
                dispatchers,
                search = db.search,
                ocrResults = db.ocrResults,
            ),
            exports = ExportDocument(ExporterRegistry(listOf(exporter)), temp.store, pageSource, dispatchers),
            fileStore = temp.store,
            editor = editor,
            dispatchers = dispatchers,
        )
    }

    @Before
    fun seedKit() {
        kitStore.seedKit(
            KitEntity(id = KIT, name = "Visa for Japan", template = null, sizeCapBytes = null, createdAt = CREATED, updatedAt = CREATED),
        )
    }

    @Test
    fun the_lines_are_joined_in_checklist_order_into_one_pdf() = runTest {
        document("doc-bank", "Bank", pages = 3)
        document("doc-passport", "Passport", pages = 2)
        document("doc-visa", "Visa", pages = 1)
        line(position = 2, label = "Bank statement", documentId = "doc-bank")
        line(position = 0, label = "Passport photo", documentId = "doc-passport")
        line(position = 1, label = "Visa form", documentId = "doc-visa")

        val result = merged().getOrThrow()

        val assembly = editor.assemblies.single()
        assertThat(assembly.sources.map { it.path }).containsExactly(
            exporter.destinations.getValue("Passport"),
            exporter.destinations.getValue("Visa"),
            exporter.destinations.getValue("Bank"),
        ).inOrder()
        assertThat(assembly.sources.map { it.pages.size }).containsExactly(2, 1, 3).inOrder()
        assertThat(assembly.sources.all { it.password == null }).isTrue()
        assertThat(result.included).isEqualTo(3)
        assertThat(result.mode).isEqualTo(KitExportMode.MERGED_PDF)
        assertThat(result.path).endsWith("kit_$KIT.pdf")
        assertThat(result.displayName).endsWith(".pdf")
        assertThat(assembly.destination).isEqualTo(result.path)
        assertThat(result.sizeBytes).isEqualTo(File(result.path).length())
    }

    @Test
    fun each_line_gets_one_bookmark_at_its_first_page_labelled_with_the_line_label() = runTest {
        document("doc-passport", "Passport", pages = 2)
        document("doc-visa", "Visa", pages = 1)
        document("doc-bank", "Bank", pages = 3)
        line(position = 0, label = "Passport photo", documentId = "doc-passport")
        line(position = 1, label = "Visa form", documentId = "doc-visa")
        line(position = 2, label = "Bank statement", documentId = "doc-bank")

        merged().getOrThrow()

        assertThat(editor.assemblies.single().bookmarks).containsExactly(
            PdfBookmark("Passport photo", 0, 0),
            PdfBookmark("Visa form", 2, 0),
            PdfBookmark("Bank statement", 3, 0),
        ).inOrder()
    }

    @Test
    fun a_line_cut_into_parts_contributes_every_part_under_one_bookmark() = runTest {
        exporter.bytesPerPage = 600
        document("doc-lease", "Lease", pages = 3)
        document("doc-visa", "Visa", pages = 1)
        line(position = 0, label = "Lease", documentId = "doc-lease", cap = 1_000)
        line(position = 1, label = "Visa", documentId = "doc-visa")

        merged().getOrThrow()

        val assembly = editor.assemblies.single()
        assertThat(assembly.sources.sumOf { it.pages.size }).isEqualTo(4)
        assertThat(assembly.bookmarks).containsExactly(PdfBookmark("Lease", 0, 0), PdfBookmark("Visa", 3, 0)).inOrder()
    }

    @Test
    fun a_line_without_a_live_document_is_skipped_and_named() = runTest {
        document("doc-passport", "Passport", pages = 2)
        document("doc-old", "Old passport", pages = 1, trashed = true)
        line(position = 0, label = "Passport photo", documentId = "doc-passport")
        line(position = 1, label = "Old passport", documentId = null)
        line(position = 2, label = "Old passport scan", documentId = "doc-old")
        line(position = 3, label = "Visa", documentId = "doc-never-seeded")

        val result = merged().getOrThrow()

        assertThat(result.skipped).containsExactly("Old passport", "Old passport scan", "Visa").inOrder()
        assertThat(result.included).isEqualTo(1)
        assertThat(editor.assemblies.single().sources).hasSize(1)
        assertThat(editor.assemblies.single().bookmarks).containsExactly(PdfBookmark("Passport photo", 0, 0))
    }

    @Test
    fun a_kit_whose_every_line_is_empty_fails_to_export_as_a_pdf() = runTest {
        line(position = 0, label = "Passport photo", documentId = null)

        val result = merged()

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_kit_nothing_to_export"))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun a_kit_with_no_lines_fails_as_empty() = runTest {
        val result = merged()

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_kit_empty"))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun a_line_whose_document_stays_over_its_own_cap_is_named_as_over_cap() = runTest {
        exporter.bytesPerPage = 5_000
        document("doc-visa", "Visa", pages = 1)
        document("doc-photo", "Photo", pages = 1)
        line(position = 0, label = "Visa form", documentId = "doc-visa", cap = 1_000)
        line(position = 1, label = "Photo", documentId = "doc-photo")

        val result = merged().getOrThrow()

        assertThat(result.overCap).containsExactly("Visa form")
        assertThat(result.included).isEqualTo(2)
    }

    @Test
    fun the_kit_cap_applies_to_a_line_without_its_own_and_a_line_cap_overrides_it() = runTest {
        exporter.bytesPerPage = 5_000
        document("doc-passport", "Passport", pages = 1)
        document("doc-visa", "Visa", pages = 1)
        line(position = 0, label = "Passport photo", documentId = "doc-passport")
        line(position = 1, label = "Visa form", documentId = "doc-visa", cap = 10_000)

        val result = kitExporter.export(KitId(KIT), "Visa for Japan", defaultCap = 1_000, mode = KitExportMode.MERGED_PDF).getOrThrow()

        assertThat(result.overCap).containsExactly("Passport photo")
    }

    @Test
    fun a_line_without_a_cap_is_not_over_one_when_the_kit_has_none() = runTest {
        exporter.bytesPerPage = 5_000
        document("doc-passport", "Passport", pages = 1)
        line(position = 0, label = "Passport photo", documentId = "doc-passport")

        val result = merged().getOrThrow()

        assertThat(result.overCap).isEmpty()
    }

    @Test
    fun zip_mode_keeps_one_pdf_per_line_in_checklist_order_and_merges_nothing() = runTest {
        document("doc-passport", "Passport scan", pages = 2)
        document("doc-visa", "Visa scan", pages = 1)
        line(position = 1, label = "Visa form", documentId = "doc-visa")
        line(position = 0, label = "Passport photo", documentId = "doc-passport")

        val result = kitExporter.export(KitId(KIT), "Visa for Japan", defaultCap = null, mode = KitExportMode.ZIP).getOrThrow()

        assertThat(result.mode).isEqualTo(KitExportMode.ZIP)
        assertThat(result.path).endsWith("kit_$KIT.zip")
        assertThat(result.included).isEqualTo(2)
        assertThat(editor.assemblies).isEmpty()
        ZipFile(result.path).use { zip ->
            assertThat(Collections.list(zip.entries()).map { it.name })
                .containsExactly("01 Passport scan.pdf", "02 Visa scan.pdf").inOrder()
        }
    }

    private suspend fun merged() = kitExporter.export(KitId(KIT), "Visa for Japan", defaultCap = null, mode = KitExportMode.MERGED_PDF)

    private fun document(id: String, title: String, pages: Int, trashed: Boolean = false) {
        db.seedDocument(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = title,
                docType = "document",
                typeConfidence = null,
                pageCount = pages,
                sizeBytes = 0,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = CREATED,
                updatedAt = CREATED,
                trashedAt = if (trashed) CREATED else null,
                isDraft = false,
            ),
        )
    }

    private fun line(position: Int, label: String, documentId: String?, cap: Long? = null) {
        kitStore.seedItem(
            KitItemEntity(
                id = "item-$position-$label",
                kitId = KIT,
                label = label,
                templateKey = null,
                documentId = documentId,
                position = position,
                capBytes = cap,
            ),
        )
    }

    /**
     * A PDF exporter whose files say how many pages they hold, and whose size is [bytesPerPage] for each one. The file on disk is
     * padded to that size, as a real export's is: the export search reads a cached file's length back, so a file that was smaller
     * than the size reported would look as though it fitted its cap when it did not. The padding is spaces, which the marker reader trims.
     */
    private inner class RecordingExporter : Exporter {
        override val format = ExportFormat.PDF
        var bytesPerPage: Long = 100
        val destinations = mutableMapOf<String, String>()

        override suspend fun export(
            document: Document,
            pages: List<ExportPage>,
            spec: ExportSpec,
            destination: String,
        ): ExportArtifact {
            destinations[document.title] = destination
            val size = bytesPerPage * pages.size
            val file = File(destination).apply { parentFile?.mkdirs() }
            file.writeText(FakeMarkerPdfEditor.markerOf(pages.size).padEnd(size.toInt(), ' '))
            return ExportArtifact(destination, format, format.mimeType, size, "${document.title}.pdf")
        }
    }

    private companion object {
        const val KIT = "kit-1"
        const val CREATED = 1_700_000_000_000L
    }
}
