// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.common.sha256Hex
import app.openscanner.core.model.NameSortKey
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.time.Instant

/**
 * The repository side of schema 29: a scan's PDF copy is found and known to be current or stale (A14-007), a file imported before is
 * found by its hash, older PDF imports hashed on demand (A9-D01), an export's size is kept until the content changes (A10-104), and a
 * rename writes the sort key with the title (A14b-006).
 */
class Schema29RepositoryTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    @get:Rule
    val staging = org.junit.rules.TemporaryFolder()

    private val store = FakeDocumentStore()
    private var clock = 100L

    private val repository by lazy {
        DocumentRepository(
            store.documents,
            store.pages,
            store.versions,
            temp.store,
            TestDispatchers(eager = true),
            now = { clock },
        )
    }

    private fun source(name: String, bytes: ByteArray): File = File(staging.root, name).apply { writeBytes(bytes) }

    @Test
    fun a_pdf_copy_is_found_by_its_scan_and_is_current_until_the_scan_changes() = runTest {
        val scan = repository.create(title = "Lease")
        assertThat(repository.pdfCopyOf(scan.id)).isNull()

        val made = repository.createToolDocument(
            title = "Lease",
            source = source("lease.pdf", "%PDF-1.7".toByteArray()),
            pageCount = 1,
            pdfCopyOf = PdfCopyLink(scan.id, scan.updatedAt),
        ).getOrThrow()

        val found = repository.pdfCopyOf(scan.id)!!
        assertThat(found.document.id).isEqualTo(made.id)
        assertThat(found.document.pdfCopyOf).isEqualTo(scan.id)
        assertThat(found.isCurrent).isTrue()

        // The scan is renamed later: its time moves past the copy's source time, and the copy is stale.
        clock = 200L
        repository.rename(scan.id, "Lease 2026")
        assertThat(repository.pdfCopyOf(scan.id)!!.isCurrent).isFalse()

        // Built again from the scan as it is now, the same copy is current again.
        val now = repository.document(scan.id)!!.updatedAt
        repository.refreshPdfCopy(made.id, source("lease2.pdf", "%PDF-1.7 again".toByteArray()), 1, PdfCopyLink(scan.id, now))
        assertThat(repository.pdfCopyOf(scan.id)!!.isCurrent).isTrue()
        assertThat(repository.pdfCopyOf(scan.id)!!.document.id).isEqualTo(made.id)
    }

    @Test
    fun a_trashed_or_unlinked_copy_is_not_reused() = runTest {
        val scan = repository.create(title = "Lease")
        val copy = repository.createToolDocument(
            "Lease",
            source("a.pdf", "%PDF".toByteArray()),
            1,
            pdfCopyOf = PdfCopyLink(scan.id, scan.updatedAt),
        ).getOrThrow()

        repository.trash(copy.id)
        assertThat(repository.pdfCopyOf(scan.id)).isNull()
        repository.restore(copy.id)
        repository.unlinkPdfCopy(copy.id)
        assertThat(repository.pdfCopyOf(scan.id)).isNull()
    }

    @Test
    fun deleting_the_scan_for_good_keeps_its_copy_unlinked() = runTest {
        val scan = repository.create(title = "Lease")
        val copy = repository.createToolDocument(
            "Lease",
            source("a.pdf", "%PDF".toByteArray()),
            1,
            pdfCopyOf = PdfCopyLink(scan.id, scan.updatedAt),
        ).getOrThrow()

        repository.purge(scan.id)

        assertThat(repository.document(copy.id)!!.pdfCopyOf).isNull()
    }

    @Test
    fun a_file_imported_before_is_found_by_its_hash() = runTest {
        val bytes = "%PDF-1.7 the contract".toByteArray()
        val first = source("contract.pdf", bytes)
        val hash = first.sha256Hex()
        val imported = repository.createPdfDocument("Contract", first, 3, cover = null, contentSha256 = hash)!!

        val again = source("contract (1).pdf", bytes)
        val found = repository.alreadyImported(listOf(ImportedFile(hash, again)))

        assertThat(found.keys).containsExactly(hash)
        assertThat(found.getValue(hash).id).isEqualTo(imported.id)
        // A different file is not a duplicate.
        val other = source("other.pdf", "%PDF other".toByteArray())
        assertThat(repository.alreadyImported(listOf(ImportedFile(other.sha256Hex(), other)))).isEmpty()
    }

    @Test
    fun a_pdf_imported_before_hashes_were_kept_is_hashed_when_a_file_of_its_size_comes_in() = runTest {
        val bytes = "%PDF-1.7 an older import".toByteArray()
        // An import from before schema 29: no hash recorded.
        val older = repository.createPdfDocument("Older", source("older.pdf", bytes), 1, cover = null)!!
        val again = source("older-again.pdf", bytes)

        val found = repository.alreadyImported(listOf(ImportedFile(again.sha256Hex(), again)))

        assertThat(found.values.single().id).isEqualTo(older.id)
        // The hash is stored now, so the next check reads no file of the library.
        assertThat(store.documents.unhashedPdfImports()).isEmpty()
    }

    @Test
    fun a_pdf_of_another_size_is_not_read() = runTest {
        repository.createPdfDocument("Older", source("older.pdf", "%PDF-1.7 long older import".toByteArray()), 1, cover = null)
        val small = source("small.pdf", "%PDF".toByteArray())

        repository.alreadyImported(listOf(ImportedFile(small.sha256Hex(), small)))

        assertThat(store.documents.unhashedPdfImports()).hasSize(1)
    }

    @Test
    fun a_trashed_document_is_not_reported_as_already_imported() = runTest {
        val bytes = "%PDF trashed".toByteArray()
        val file = source("t.pdf", bytes)
        val hash = file.sha256Hex()
        val document = repository.createPdfDocument("T", file, 1, cover = null, contentSha256 = hash)!!
        repository.trash(document.id)

        assertThat(repository.alreadyImported(listOf(ImportedFile(hash, source("t2.pdf", bytes))))).isEmpty()
    }

    @Test
    fun the_export_size_is_kept_until_the_content_changes() = runTest {
        val document = repository.createPdfDocument("Report", source("r.pdf", "%PDF report".toByteArray()), 2, cover = null)!!

        repository.setExportSize(document.id, 4_096L)
        assertThat(repository.document(document.id)!!.exportSizeBytes).isEqualTo(4_096L)

        clock = 300L
        repository.refreshPdfCounts(document.id, 3)
        assertThat(repository.document(document.id)!!.exportSizeBytes).isNull()
    }

    @Test
    fun a_rename_writes_the_sort_key_with_the_title() = runTest {
        val document = repository.create(title = "Scan")

        repository.rename(document.id, "Éclair 10")

        assertThat(store.documents.byId(document.id.value)!!.sortTitle).isEqualTo(NameSortKey.of("Éclair 10"))
        assertThat(Instant.fromEpochMilliseconds(clock)).isEqualTo(repository.document(document.id)!!.updatedAt)
    }
}
