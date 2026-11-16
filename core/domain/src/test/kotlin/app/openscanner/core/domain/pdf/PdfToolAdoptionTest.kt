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
import app.openscanner.engine.pdf.PdfCompression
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * A6b-030 and A6b-031 at the domain seam: a tool's copy is adopted into the library whole or not at all, a Stop that lands while the
 * copy is adopted leaves no new document behind, and extract and the target-size search report their progress.
 *
 * The editor writes a real (tiny) file, so the repository adopts it as it would a MuPDF output, and it can stop its caller once the
 * file is whole, which is the moment a person pressing Stop could hit.
 */
class PdfToolAdoptionTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val editor = WritingEditor()
    private val scratch: File = createTempDirectory("pdf-adoption-test").toFile()
    private val tools by lazy { PdfToolActions(repository, editor, dispatchers, scratch, repository.documentVersions) }

    private val id = DocumentId("pdf")

    private val info = PdfInfo(
        pageCount = 3,
        pages = List(3) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) },
        bookmarks = emptyList(),
        encrypted = false,
        permissions = PdfPermissions.ALL,
    )

    private suspend fun seedPdf() {
        store.seed(documents = listOf(doc("pdf", pageCount = 3).copy(kind = "PDF")))
        temp.store.pdfOriginal(id).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(64) { 7 })
        }
    }

    private suspend fun liveIds(): List<String> = repository.observeLive().first().map { it.id.value }

    @Test
    fun a_compressed_copy_is_adopted_as_a_new_document() = runTest {
        seedPdf()

        val made = tools.compress(id, password = null, info = info, compression = PdfCompression(maxDpi = 150, jpegQuality = 75))

        val copy = made.getOrNull()
        assertThat(copy).isNotNull()
        assertThat(liveIds()).containsExactly("pdf", copy!!.id.value)
    }

    @Test
    fun a_password_protected_file_is_not_made_smaller_into_an_unprotected_copy() = runTest {
        seedPdf()

        val made = tools.compress(
            id,
            password = "secret",
            info = info.copy(encrypted = true),
            compression = PdfCompression(maxDpi = 150, jpegQuality = 75),
        )

        assertThat(made.errorOrNull()?.messageKey).isEqualTo(PdfToolActions.REASON_ENCRYPTED_REWRITE)
        assertThat(liveIds()).containsExactly("pdf")
    }

    @Test
    fun a_stop_once_the_copy_is_whole_leaves_no_new_document() = runTest {
        seedPdf()
        editor.stopCallerAfterWrite = true
        var result: Document? = null

        val job = launch { result = tools.compress(id, null, info, PdfCompression(maxDpi = 150, jpegQuality = 75)).getOrNull() }
        job.join()

        assertThat(job.isCancelled).isTrue()
        assertThat(result).isNull()
        assertThat(liveIds()).containsExactly("pdf")
        // The scratch output went with the stop: nothing is left to sweep.
        assertThat(scratch.listFiles().orEmpty().filter { it.isFile }).isEmpty()
    }

    @Test
    fun a_stop_while_the_parts_of_a_split_are_adopted_leaves_none_of_them() = runTest {
        seedPdf()
        editor.stopCallerAfterWrite = true

        val job = launch { tools.split(id, null, info, SplitMode.EveryPages(1)) }
        job.join()

        assertThat(job.isCancelled).isTrue()
        assertThat(liveIds()).containsExactly("pdf")
    }

    @Test
    fun a_stopped_extract_leaves_no_new_document() = runTest {
        seedPdf()
        editor.stopCallerAfterWrite = true

        val job = launch { tools.extract(id, null, info, listOf(OutputPage(sourceIndex = 1, rotation = 0))) }
        job.join()

        assertThat(liveIds()).containsExactly("pdf")
    }

    @Test
    fun an_edit_is_checked_against_the_file_as_it_is_under_the_lock() = runTest {
        seedPdf()
        // Another screen removed a page since this one read the file: page 3 of the three it showed no longer exists.
        editor.inspected = info.copy(pageCount = 2, pages = List(2) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) })

        val saved = tools.editPages(
            id,
            null,
            info,
            listOf(OutputPage(sourceIndex = 0, rotation = 0), OutputPage(sourceIndex = 2, rotation = 0)),
        )

        assertThat(saved.errorOrNull()?.messageKey).isEqualTo(PdfToolActions.REASON_EDIT_INVALID)
    }

    @Test
    fun extract_reports_each_page_it_writes() = runTest {
        seedPdf()
        val seen = mutableListOf<Pair<Int, Int>>()

        val made = tools.extract(
            id,
            null,
            info,
            listOf(OutputPage(sourceIndex = 2, rotation = 0), OutputPage(sourceIndex = 0, rotation = 90)),
            onProgress = { done, total -> seen += done to total },
        )

        assertThat(made.getOrNull()).isNotNull()
        assertThat(seen).containsExactly(0 to 2, 1 to 2, 2 to 2).inOrder()
    }

    @Test
    fun the_target_size_search_ends_on_done_of_total() = runTest {
        seedPdf()
        val seen = mutableListOf<Pair<Int, Int>>()

        val fit = tools.fitToTarget(id, null, info, targetBytes = 1_000_000L, onProgress = { done, total -> seen += done to total })

        assertThat(fit.getOrNull()).isNotNull()
        val most = CompressPlanner.LADDER.size
        assertThat(seen.first()).isEqualTo(0 to most)
        assertThat(seen.last()).isEqualTo(most to most)
        // Never done before the search is over.
        assertThat(seen.dropLast(1).all { (done, _) -> done < most }).isTrue()
    }

    /**
     * Writes a small file for each assembly and reports each page, as MuPdfEditor does. With [stopCallerAfterWrite] it cancels its
     * caller once the file is whole, so the adoption that follows runs under a Stop.
     */
    private class WritingEditor : PdfEditor {
        var stopCallerAfterWrite = false

        /** What the file holds when it is read again, for a test that changes it between the screen's read and the save. */
        var inspected: PdfInfo? = null

        override suspend fun inspect(path: String, password: String?): PdfOpenResult =
            inspected?.let { PdfOpenResult.Opened(it) } ?: error("not used by this test")

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            val total = assembly.sources.sumOf { it.pages.size }
            for (done in 1..total) assembly.onPage?.invoke(done, total)
            val target = File(assembly.destination)
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(100 + 10 * total) { 1 })
            if (stopCallerAfterWrite) currentCoroutineContext().job.cancel()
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
