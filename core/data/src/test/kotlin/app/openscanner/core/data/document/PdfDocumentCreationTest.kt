// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

class PdfDocumentCreationTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    @get:Rule
    val staging = org.junit.rules.TemporaryFolder()

    private val store = FakeDocumentStore()

    // Built on first use, not with the class: the rule's store is only valid from `before`, and a field initialiser runs earlier.
    private val repository by lazy {
        DocumentRepository(
            store.documents,
            store.pages,
            store.versions,
            temp.store,
            TestDispatchers(eager = true),
            now = { 100L },
        )
    }

    private fun source(name: String, bytes: ByteArray): File = File(staging.root, name).apply { writeBytes(bytes) }

    @Test
    fun a_pdf_document_keeps_its_file_and_its_count_and_cover() = runTest {
        val bytes = "%PDF-1.7 a document".toByteArray()
        val document = repository.createPdfDocument(
            title = "Contract",
            source = source("contract.pdf", bytes),
            pageCount = 7,
            cover = "cover".toByteArray(),
        )!!

        assertThat(document.kind).isEqualTo(DocumentKind.PDF)
        assertThat(document.sourceMode).isEqualTo(SourceMode.IMPORT)
        assertThat(document.pageCount).isEqualTo(7)
        assertThat(repository.pdfFile(document.id)!!.readBytes()).isEqualTo(bytes)
        assertThat(File(document.coverThumbPath!!).readText()).isEqualTo("cover")
        assertThat(document.sizeBytes).isEqualTo((bytes.size + "cover".length).toLong())
        assertThat(repository.pages(document.id)).isEmpty()
    }

    @Test
    fun a_pdf_document_without_a_cover_has_none_and_still_has_its_file() = runTest {
        val document = repository.createPdfDocument("Plain", source("plain.pdf", byteArrayOf(1, 2)), 1, cover = null)!!

        assertThat(document.coverThumbPath).isNull()
        assertThat(repository.pdfFile(document.id)).isNotNull()
    }

    @Test
    fun a_source_that_cannot_be_read_leaves_no_document_behind() = runTest {
        val missing = File(staging.root, "gone.pdf")

        val document = repository.createPdfDocument("Gone", missing, 2, cover = null)

        assertThat(document).isNull()
        assertThat(store.documents.allIdsIncludingTrashed()).isEmpty()
    }

    @Test
    fun the_file_of_a_scan_or_a_missing_pdf_is_not_found_as_a_pdf() = runTest {
        val scan = repository.create(title = "Scan", isDraft = false)

        assertThat(repository.pdfFile(scan.id)).isNull()
    }

    @Test
    fun a_pdf_row_whose_file_never_arrived_is_removed_once_it_is_old_enough() = runTest {
        val kept = repository.createPdfDocument("Kept", source("kept2.pdf", byteArrayOf(4)), 1, cover = null)!!
        val lost = repository.createPdfDocument("Lost", source("lost.pdf", byteArrayOf(5)), 1, cover = null)!!
        repository.pdfFile(lost.id)!!.delete()

        // Both rows were made at 100 by the fixed clock. A cutoff before that is a row too young to touch (an import still running).
        assertThat(repository.removeUnfinishedPdfs(createdBeforeMillis = 50L)).isEqualTo(0)
        assertThat(repository.removeUnfinishedPdfs(createdBeforeMillis = 200L)).isEqualTo(1)
        assertThat(repository.document(lost.id)).isNull()
        assertThat(repository.document(kept.id)).isNotNull()
    }

    @Test
    fun trashing_a_pdf_document_keeps_the_count_it_was_imported_with() = runTest {
        val document = repository.createPdfDocument("Kept", source("kept.pdf", byteArrayOf(9)), 5, cover = null)!!

        repository.trash(document.id)

        assertThat(repository.document(document.id)!!.pageCount).isEqualTo(5)
    }
}
