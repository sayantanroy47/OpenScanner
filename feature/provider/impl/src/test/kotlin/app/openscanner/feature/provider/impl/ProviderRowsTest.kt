// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

class ProviderRowsTest {
    private val created = Instant.fromEpochMilliseconds(1_000L)
    private val updated = Instant.fromEpochMilliseconds(2_000L)

    private fun document(
        id: String = "d1",
        title: String = "Tax 2025",
        thumbPath: String? = null,
    ) = Document(
        id = DocumentId(id),
        title = title,
        createdAt = created,
        updatedAt = updated,
        coverThumbPath = thumbPath,
    )

    @Test
    fun a_document_row_carries_the_size_of_the_pdf_it_is_opened_as_once_that_is_known() {
        // A10-104: the export's length when one was built, an imported PDF's own size before that, and nothing for a scan not yet built.
        assertThat(ProviderRows.document(document().copy(exportSizeBytes = 182_044L)).sizeBytes).isEqualTo(182_044L)
        assertThat(ProviderRows.document(document().copy(sizeBytes = 9_000_000L)).sizeBytes).isNull()
        assertThat(ProviderRows.document(document().copy(kind = DocumentKind.PDF, sizeBytes = 51_200L)).sizeBytes).isEqualTo(51_200L)
        assertThat(
            ProviderRows.document(document().copy(kind = DocumentKind.PDF, sizeBytes = 51_200L, exportSizeBytes = 50_990L)).sizeBytes,
        ).isEqualTo(50_990L)
        assertThat(ProviderRows.folder(Folder(id = FolderId("f1"), name = "Tax", createdAt = created, updatedAt = updated)).sizeBytes)
            .isNull()
    }

    @Test
    fun parse_reads_the_root_folders_and_documents_and_refuses_anything_else() {
        assertThat(ProviderIds.parse("root")).isEqualTo(ProviderId.Root)
        assertThat(ProviderIds.parse("folder:f01ABC")).isEqualTo(ProviderId.Folder(FolderId("f01ABC")))
        assertThat(ProviderIds.parse("doc:d01XYZ")).isEqualTo(ProviderId.Doc(DocumentId("d01XYZ")))
        assertThat(ProviderIds.parse("folder:")).isNull()
        assertThat(ProviderIds.parse("doc:")).isNull()
        assertThat(ProviderIds.parse("something-else")).isNull()
    }

    @Test
    fun the_ids_the_provider_hands_out_parse_back_to_themselves() {
        assertThat(ProviderIds.parse(ProviderIds.doc(DocumentId("d9")))).isEqualTo(ProviderId.Doc(DocumentId("d9")))
        assertThat(ProviderIds.parse(ProviderIds.folder(FolderId("f9")))).isEqualTo(ProviderId.Folder(FolderId("f9")))
    }

    @Test
    fun a_file_name_drops_what_a_file_system_refuses_and_keeps_the_pdf_extension() {
        assertThat(ProviderIds.pdfName("Invoice/2025: March")).isEqualTo("Invoice_2025_ March.pdf")
        assertThat(ProviderIds.pdfName("  spaced   out  ")).isEqualTo("spaced out.pdf")
    }

    @Test
    fun a_title_that_is_empty_after_cleaning_is_named_document() {
        assertThat(ProviderIds.pdfName("")).isEqualTo("Document.pdf")
        assertThat(ProviderIds.pdfName("...")).isEqualTo("Document.pdf")
        assertThat(ProviderIds.pdfName("   ")).isEqualTo("Document.pdf")
    }

    @Test
    fun a_title_that_already_ends_in_pdf_is_not_given_a_second_extension() {
        assertThat(ProviderIds.pdfName("Lease.pdf")).isEqualTo("Lease.pdf")
        assertThat(ProviderIds.pdfName("Lease.PDF")).isEqualTo("Lease.PDF")
        assertThat(ProviderIds.pdfName("Lease.pdf.")).isEqualTo("Lease.pdf")
    }

    @Test
    fun a_long_title_is_cut_to_120_characters_before_the_extension() {
        val name = ProviderIds.pdfName("a".repeat(300))
        assertThat(name).isEqualTo("a".repeat(120) + ".pdf")
    }

    @Test
    fun a_document_is_a_pdf_row_with_a_thumbnail_when_it_has_one() {
        val withThumb = ProviderRows.document(document(thumbPath = "/cache/thumb.jpg"))
        assertThat(withThumb.documentId).isEqualTo("doc:d1")
        assertThat(withThumb.displayName).isEqualTo("Tax 2025.pdf")
        assertThat(withThumb.mimeType).isEqualTo(ProviderIds.MIME_PDF)
        assertThat(withThumb.lastModified).isEqualTo(2_000L)
        assertThat(withThumb.thumbnail).isTrue()
        assertThat(withThumb.isDirectory).isFalse()

        assertThat(ProviderRows.document(document()).thumbnail).isFalse()
    }

    @Test
    fun a_folder_is_a_directory_row_named_as_the_folder() {
        val folder = Folder(id = FolderId("f1"), name = "Receipts", createdAt = created, updatedAt = updated)
        val row = ProviderRows.folder(folder)
        assertThat(row.documentId).isEqualTo("folder:f1")
        assertThat(row.displayName).isEqualTo("Receipts")
        assertThat(row.isDirectory).isTrue()
        assertThat(row.thumbnail).isFalse()
    }

    @Test
    fun while_locked_the_library_is_not_read_at_all() {
        var reads = 0
        val listing = ProviderRows.listing(locked = true) {
            reads++
            listOf(ProviderRows.document(document()))
        }
        assertThat(reads).isEqualTo(0)
        assertThat(listing.rows).isEmpty()
        assertThat(listing.locked).isTrue()
    }

    @Test
    fun while_open_the_rows_are_listed() {
        val listing = ProviderRows.listing(locked = false) { listOf(ProviderRows.document(document())) }
        assertThat(listing.locked).isFalse()
        assertThat(listing.rows.map { it.documentId }).containsExactly("doc:d1")
    }
}
