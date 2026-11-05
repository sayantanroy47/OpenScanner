// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.seed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * A scan has one PDF copy (A14-007): made and linked the first time, reused while the scan is unchanged, built again in place, with
 * its old file kept as a version, once the scan has changed.
 */
class MakePdfCopyTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    /** What the scan's pages are now: the export cache is keyed on it, and the exporter writes it into the file. */
    private var content = "first"

    private val source = object : PageSource {
        override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean) =
            listOf(ExportPage(0, content.toByteArray(), 10, 10))

        override suspend fun contentKey(document: Document, spec: ExportSpec): String = content
    }

    private val exporter = object : Exporter {
        override val format = ExportFormat.PDF

        override suspend fun export(document: Document, pages: List<ExportPage>, spec: ExportSpec, destination: String): ExportArtifact {
            val bytes = pages.single().jpeg
            File(destination).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            return ExportArtifact(destination, format, format.mimeType, bytes.size.toLong(), "scan.pdf")
        }
    }

    private val copies by lazy {
        MakePdfCopy(ExportDocument(ExporterRegistry(listOf(exporter)), temp.store, source, dispatchers), repository, dispatchers)
    }

    private val scan = DocumentId("scan")

    private suspend fun pdfDocuments(): List<Document> = repository.observeLive().first().filter { it.kind == DocumentKind.PDF }

    @Test
    fun the_copy_is_made_once_and_reused_while_the_scan_is_unchanged() = runTest {
        store.seed(documents = listOf(doc("scan", pageCount = 1, updatedAt = 5L)))

        val first = copies.copyOf(scan, "Scan (PDF)").getOrThrow()
        val second = copies.copyOf(scan, "Scan (PDF)").getOrThrow()

        assertThat(second.id).isEqualTo(first.id)
        assertThat(pdfDocuments()).hasSize(1)
        assertThat(repository.pdfCopyOf(scan)!!.document.id).isEqualTo(first.id)
    }

    @Test
    fun a_changed_scan_rebuilds_the_same_copy_and_keeps_the_old_build_as_a_version() = runTest {
        store.seed(documents = listOf(doc("scan", pageCount = 1, updatedAt = 5L)))
        val first = copies.copyOf(scan, "Scan (PDF)").getOrThrow()

        // The scan is edited after the copy was built.
        store.seedDocument(doc("scan", pageCount = 1, updatedAt = 9_000L))
        content = "second"
        val again = copies.copyOf(scan, "Scan (PDF)").getOrThrow()

        assertThat(again.id).isEqualTo(first.id)
        assertThat(pdfDocuments()).hasSize(1)
        assertThat(temp.store.pdfOriginal(first.id).readText()).isEqualTo("second")
        assertThat(repository.documentVersions.list(first.id.value)).isNotEmpty()
        assertThat(repository.pdfCopyOf(scan)!!.isCurrent).isTrue()
    }
}
