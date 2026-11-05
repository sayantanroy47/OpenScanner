// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.seed
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * A6-011 and A4a-013 at the domain seam: a merge names the bookmark of each file after the PDF it was given, and the outputs of a
 * protected source keep its protection.
 */
class ScanSourceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val editor = RecordingEditor()
    private val scratch: File = createTempDirectory("scan-source-test").toFile()

    private val tools by lazy {
        PdfToolActions(repository, editor, dispatchers, scratch, repository.documentVersions)
    }

    private val info = PdfInfo(
        pageCount = 2,
        pages = List(2) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) },
        bookmarks = emptyList(),
        encrypted = false,
        permissions = PdfPermissions.ALL,
    )

    private suspend fun liveDocuments(): List<Document> = repository.observeLive().first()

    private suspend fun seedPdf(id: String, title: String) {
        store.seed(documents = listOf(doc(id, title = title, pageCount = 2).copy(kind = "PDF")))
        temp.store.pdfOriginal(DocumentId(id)).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(64) { 7 })
        }
    }

    @Test
    fun a_merged_bookmark_is_named_after_the_document_the_merge_was_given() = runTest {
        // A scan joins a merge as its PDF copy (A6-010), so its bookmark carries the copy's title (A6-011).
        seedPdf("copy1", "Invoice (PDF)")
        seedPdf("copy2", "Receipt (PDF)")
        val requests = listOf(
            MergeRequest(DocumentId("copy1"), password = null, pages = listOf(0), keepBookmarks = true),
            MergeRequest(DocumentId("copy2"), password = null, pages = listOf(0), keepBookmarks = true),
        )

        tools.merge(requests, title = "Both", bookmarkEachFile = true)

        val titles = editor.assemblies.last().bookmarks.filter { it.depth == 0 }.map { it.title }
        assertThat(titles).containsExactly("Invoice (PDF)", "Receipt (PDF)").inOrder()
    }

    @Test
    fun a_split_of_a_protected_pdf_keeps_its_password_and_its_permissions_on_every_part() = runTest {
        seedPdf("secret", "Contract")
        val locked = info.copy(encrypted = true, permissions = PdfPermissions.ALL.copy(copy = false))

        val outcome = tools.split(DocumentId("secret"), password = "open-me", info = locked, mode = SplitMode.EveryPages(1))

        assertThat(outcome.getOrNull()).isNotNull()
        val protections = editor.assemblies.takeLast(2).map { it.protection }
        protections.forEach { protection ->
            assertThat(protection).isNotNull()
            assertThat(protection!!.userPassword).isEqualTo("open-me")
            assertThat(protection.permissions.copy).isFalse()
            assertThat(protection.ownerPassword).isNotEqualTo("open-me")
            assertThat(protection.ownerPassword).isNotEmpty()
        }
    }

    @Test
    fun an_extract_of_a_source_whose_owner_denies_assembly_is_refused_and_writes_nothing() = runTest {
        seedPdf("contract", "Contract")
        val denied = info.copy(encrypted = true, permissions = PdfPermissions.ALL.copy(assemble = false))

        val made = tools.extract(
            DocumentId("contract"),
            password = "open-me",
            info = denied,
            pages = listOf(OutputPage(sourceIndex = 0, rotation = 0)),
        )

        assertThat(made.errorOrNull()?.messageKey).isEqualTo(PdfToolActions.REASON_SOURCE_DENIES_ASSEMBLY)
        assertThat(editor.assemblies).isEmpty()
        assertThat(liveDocuments().map { it.id.value }).containsExactly("contract")
    }

    @Test
    fun merging_protected_files_with_different_passwords_is_refused() = runTest {
        seedPdf("a", "A")
        seedPdf("b", "B")
        editor.inspectInfo = info.copy(encrypted = true)
        val requests = listOf(
            MergeRequest(DocumentId("a"), password = "one", pages = listOf(0), keepBookmarks = true),
            MergeRequest(DocumentId("b"), password = "two", pages = listOf(0), keepBookmarks = true),
        )

        val merged = tools.merge(requests, title = "Both", bookmarkEachFile = false)

        assertThat(merged.errorOrNull()?.messageKey).isEqualTo(PdfToolActions.REASON_MERGE_PROTECTED)
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun a_plain_pdf_is_split_without_any_protection() = runTest {
        seedPdf("plain", "Plain")

        tools.split(DocumentId("plain"), password = null, info = info, mode = SplitMode.EveryPages(1))

        assertThat(editor.assemblies.takeLast(2).map { it.protection }).containsExactly(null, null).inOrder()
    }

    /** Opens every file as [inspectInfo] and records each assembly it is asked to write. */
    private class RecordingEditor : PdfEditor {
        val assemblies = ArrayList<PdfAssembly>()
        var inspectInfo: PdfInfo? = null

        override suspend fun inspect(path: String, password: String?): PdfOpenResult =
            PdfOpenResult.Opened(
                inspectInfo ?: PdfInfo(
                    pageCount = 1,
                    pages = listOf(PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0)),
                    bookmarks = emptyList(),
                    encrypted = false,
                    permissions = PdfPermissions.ALL,
                ),
            )

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            assemblies += assembly
            val target = File(assembly.destination)
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(100) { 1 })
            return PdfWriteResult.Written(target.absolutePath, target.length())
        }

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by this test")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by this test")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by this test")

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
            error("not used by this test")
    }
}
