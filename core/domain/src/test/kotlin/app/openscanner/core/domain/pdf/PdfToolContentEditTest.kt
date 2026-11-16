// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.seed
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfRgb
import app.openscanner.engine.pdf.PdfTextLine
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Phase 5.5 (FR-PDF-012, FR-PDF-020) at the domain seam: a content edit snapshots the file before the editor runs, an edit that
 * fails says why and keeps the snapshot, restore puts the snapshot back, and the reads and the in-place compression refuse what
 * they must. The editor is a fake that writes nothing; the document store is the fake store with a real temporary file store.
 */
class PdfToolContentEditTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    // Built lazily for the same reason as the repository in UndoContractTest: JUnit builds this class before it
    // runs the rule, and `temp.store` read in a field initialiser hits the rule's uninitialised root.
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val editor = FakePdfEditor()
    private val scratch: File = createTempDirectory("pdf-tools-test").toFile()
    private val tools by lazy { PdfToolActions(repository, editor, dispatchers, scratch, repository.documentVersions) }

    private val id = DocumentId("pdf")

    private val info = PdfInfo(
        pageCount = 1,
        pages = listOf(PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0)),
        bookmarks = emptyList(),
        encrypted = false,
        permissions = PdfPermissions.ALL,
    )

    private suspend fun seedPdf(bytes: ByteArray = ByteArray(64) { 7 }) {
        store.seed(documents = listOf(doc("pdf", pageCount = 1).copy(kind = "PDF")))
        temp.store.pdfOriginal(id).apply {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }
    }

    private fun addText(text: String = "Hi") = PdfContentEdit.AddText(
        pageIndex = 0,
        text = text,
        fontBytes = byteArrayOf(1, 2, 3),
        sizePt = 12f,
        color = PdfRgb.BLACK,
        x = 72f,
        y = 96f,
    )

    @Test
    fun a_content_edit_takes_a_snapshot_and_then_reaches_the_editor() = runTest {
        seedPdf()

        val outcome = tools.editContent(id, password = null, edits = listOf(addText()))

        assertThat(outcome.snapshotId).isNotNull()
        assertThat(editor.contentEdits).hasSize(1)
        assertThat(editor.contentEdits.single().single()).isEqualTo(addText())
        assertThat(outcome.result).isInstanceOf(PdfContentResult.Saved::class.java)
    }

    @Test
    fun a_missing_glyph_is_passed_back_with_the_snapshot_kept_for_undo() = runTest {
        seedPdf()
        editor.contentAnswer = PdfContentResult.MissingGlyph(character = "é")

        val outcome = tools.editContent(id, password = null, edits = listOf(addText("café")))

        assertThat(outcome.result).isEqualTo(PdfContentResult.MissingGlyph(character = "é"))
        assertThat(outcome.snapshotId).isNotNull()
    }

    @Test
    fun an_edit_of_a_file_that_is_not_there_never_reaches_the_editor() = runTest {
        val outcome = tools.editContent(id, password = null, edits = listOf(addText()))

        assertThat(outcome.result).isEqualTo(PdfContentResult.Failed(PdfToolActions.REASON_MISSING))
        assertThat(outcome.snapshotId).isNull()
        assertThat(editor.contentEdits).isEmpty()
    }

    @Test
    fun an_empty_edit_list_is_refused_without_a_snapshot() = runTest {
        seedPdf()

        val outcome = tools.editContent(id, password = null, edits = emptyList())

        assertThat(outcome.result).isEqualTo(PdfContentResult.Failed(PdfToolActions.REASON_EDIT_INVALID))
        assertThat(outcome.snapshotId).isNull()
        assertThat(editor.contentEdits).isEmpty()
    }

    @Test
    fun restoring_the_snapshot_puts_back_the_file_as_it_was_before_the_edit() = runTest {
        val before = ByteArray(64) { 1 }
        seedPdf(before)
        val snapshot = tools.editContent(id, password = null, edits = listOf(addText())).snapshotId!!
        temp.store.pdfOriginal(id).writeBytes(ByteArray(80) { 2 })

        val restored = tools.restoreVersion(id, snapshot)

        assertThat(restored.isSuccess).isTrue()
        assertThat(temp.store.pdfOriginal(id).readBytes().toList()).isEqualTo(before.toList())
    }

    @Test
    fun restoring_an_unknown_version_says_so() = runTest {
        seedPdf()

        val restored = tools.restoreVersion(id, "no-such-version")

        assertThat(restored.isSuccess).isFalse()
    }

    @Test
    fun images_are_read_through_the_editor_from_the_document_file() = runTest {
        seedPdf()
        val image = PdfImageInfo(
            pageIndex = 0,
            resourceName = "Im1",
            objectNumber = 9,
            pixelWidth = 600,
            pixelHeight = 800,
            bitsPerComponent = 8,
            components = 3,
            storedBytes = 40_000L,
            displayWidthPt = 300f,
            displayHeightPt = 400f,
            leftPt = 72f,
            topPt = 90f,
        )
        editor.imagesAnswer = PdfReadResult.Read(listOf(image))

        val result = tools.images(id, password = null)

        assertThat(result).isEqualTo(PdfReadResult.Read(listOf(image)))
    }

    @Test
    fun images_of_a_missing_file_are_unreadable() = runTest {
        val result = tools.images(id, password = null)

        assertThat(result).isEqualTo(PdfReadResult.Unreadable(PdfToolActions.REASON_MISSING))
    }

    @Test
    fun text_lines_are_read_through_the_editor_for_the_requested_page() = runTest {
        seedPdf()
        val line = PdfTextLine(text = "Invoice", left = 72f, top = 80f, right = 160f, bottom = 94f, sizePt = 12f)
        editor.textLinesAnswer = PdfReadResult.Read(listOf(line))

        val result = tools.textLines(id, password = null, pageIndex = 0)

        assertThat(result).isEqualTo(PdfReadResult.Read(listOf(line)))
    }

    @Test
    fun an_encrypted_file_is_never_rewritten_in_place_for_compression() = runTest {
        seedPdf()
        val locked = info.copy(encrypted = true)

        val result = tools.compressInPlace(
            id,
            password = "secret",
            info = locked,
            compression = PdfCompression(maxDpi = 150, jpegQuality = 70),
        )

        assertThat(result.isSuccess).isFalse()
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun compressing_in_place_writes_the_document_with_the_setting_after_a_snapshot() = runTest {
        seedPdf()
        val setting = PdfCompression(maxDpi = 150, jpegQuality = 70, subsetFonts = true)

        tools.compressInPlace(id, password = null, info = info, compression = setting)

        val assembly = editor.assemblies.single()
        assertThat(assembly.compression).isEqualTo(setting)
        assertThat(assembly.destination).endsWith("original.pdf.work")
        assertThat(assembly.sources.single().pages.single().index).isEqualTo(0)
    }

    @Test
    fun compressing_in_place_reports_each_page_as_it_is_written() = runTest {
        seedPdf()
        editor.onAssemble = { assembly -> assembly.onPage?.invoke(1, 1) }
        val seen = mutableListOf<Pair<Int, Int>>()

        tools.compressInPlace(id, null, info, PdfCompression(maxDpi = 150, jpegQuality = 70)) { done, total -> seen += done to total }

        assertThat(seen).containsExactly(0 to 1, 1 to 1).inOrder()
    }

    @Test
    fun a_compression_in_place_stopped_while_the_copy_is_written_leaves_the_file_as_it_was() = runTest {
        seedPdf()
        val original = temp.store.pdfOriginal(id)
        val before = original.readBytes()
        editor.onAssemble = { assembly ->
            // A partial copy is on disk when the Stop arrives.
            File(assembly.destination).writeBytes(ByteArray(10))
            throw CancellationException("stopped")
        }

        try {
            tools.compressInPlace(id, null, info, PdfCompression(maxDpi = 150, jpegQuality = 70))
        } catch (stopped: CancellationException) {
            // The Stop reaches the caller.
        }

        assertThat(original.readBytes()).isEqualTo(before)
        assertThat(File(editor.assemblies.single().destination).exists()).isFalse()
    }
}
