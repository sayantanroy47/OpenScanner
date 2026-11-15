// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The PDF structure use cases (M3 5.2), with fakes for the engines: what is read, what is skipped, and how an edit is kept
 * and undone. The engines themselves are checked where they are built; these fakes stand in for them in the domain tests.
 */
class PdfStructureActionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** A page whose own text is [text], drawn as a line of characters. */
    private fun pageText(text: String): PdfPageText {
        val codes = text.codePoints().toArray()
        val boxes = FloatArray(codes.size * 4) { i ->
            when (i % 4) {
                0 -> 10f + (i / 4) * 5f
                1 -> 100f
                2 -> 15f + (i / 4) * 5f
                else -> 112f
            }
        }
        return PdfPageText(codes, boxes)
    }

    private class FakeDocument(
        private val pages: List<PdfPageText>,
        private val bookmarks: List<PdfOutlineItem> = emptyList(),
    ) : PdfDocument {
        override val pageCount: Int get() = pages.size
        override suspend fun pageSize(index: Int) = PdfSize(600f, 800f)
        override suspend fun pageLabel(index: Int) = (index + 1).toString()
        override suspend fun outline(): List<PdfOutlineItem> = bookmarks
        override suspend fun links(index: Int): List<PdfLink> = emptyList()
        override suspend fun renderTile(request: TileRequest): RenderedTile? = null
        override suspend fun pageText(index: Int): PdfPageText = pages[index]
        override suspend fun close() = Unit
    }

    private class FakePdfEngine(
        private val pages: List<PdfPageText>,
        private val bookmarks: List<PdfOutlineItem> = emptyList(),
    ) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = FakeDocument(pages, bookmarks)
    }

    private class FakeRecognizer(override val isAvailable: Boolean) : TextRecognizer {
        override val engine: String = "fake"
        override val engineVersion: String = "1"
        override val supportedLanguages: Set<String> = setOf("en")
        override suspend fun recognize(request: OcrRequest): OcrOutcome = OcrOutcome.NoText
    }

    private class FakeRasterizer : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 1
        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage =
            RasterizedPage(jpeg = ByteArray(4), widthPx = 100, heightPx = 100)
    }

    private val unusedEditor = object : PdfEditEngine {
        override suspend fun open(file: File): PdfEditor = error("the editor is not used here")
    }

    private val unusedExporter = object : PdfExporter {
        override val engineVersion: String = "test"
        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<app.openscanner.engine.pdf.PdfPageImage>,
            textFor: ((index: Int) -> List<app.openscanner.engine.pdf.PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): app.openscanner.engine.pdf.PdfWriteResult = error("the exporter is not used here")
    }

    private fun actions(
        pages: List<PdfPageText>,
        recognizers: List<TextRecognizer> = listOf(FakeRecognizer(isAvailable = true)),
    ) = PdfStructureActions(
        dispatchers = TestDispatchers(eager = true),
        pdfEngine = FakePdfEngine(pages),
        editEngine = unusedEditor,
        rasterizer = FakeRasterizer(),
        exporter = unusedExporter,
        recognizers = RecognizerRegistry(recognizers),
    )

    @Test
    fun the_text_report_says_which_pages_have_usable_text_and_keeps_each_page_text() = runTest {
        val report = actions(
            listOf(pageText("A readable line of text."), pageText("������������")),
        ).textReport(folder.newFile("doc.pdf"))

        assertThat(report.states.map { it.name }).containsExactly("USABLE", "GARBLED").inOrder()
        assertThat(report.garbledPages).containsExactly(1)
        assertThat(report.texts.first()).isEqualTo("A readable line of text.")
    }

    @Test
    fun make_searchable_needs_a_recogniser_and_says_so_when_there_is_none() = runTest {
        val file = folder.newFile("scan.pdf")

        val result = actions(listOf(pageText("")), recognizers = emptyList())
            .makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en"))

        assertThat(result).isEqualTo(SearchableResult.Failed("ocr_unavailable"))
    }

    @Test
    fun a_document_whose_pages_all_have_the_text_the_mode_keeps_has_nothing_to_do() = runTest {
        val file = folder.newFile("text.pdf")

        val result = actions(listOf(pageText("Plenty of readable text on this page."), pageText("And on this one too.")))
            .makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en"))

        assertThat(result).isEqualTo(SearchableResult.NothingToDo)
    }

    @Test
    fun an_auto_bookmark_proposal_is_not_offered_for_a_short_document() = runTest {
        val file = folder.newFile("short.pdf")

        val proposal = actions(listOf(pageText("One short page."))).autoBookmarks(file)

        assertThat(proposal.eligible).isFalse()
        assertThat(proposal.entries).isEmpty()
        assertThat(proposal.pageCount).isEqualTo(1)
    }

    @Test
    fun the_outline_counts_bookmarks_that_lead_outside_the_document_and_does_not_keep_them() = runTest {
        val file = folder.newFile("outline.pdf")

        val snapshot = actions(listOf(pageText("x"))).outline(file)

        assertThat(snapshot.entries).isEmpty()
        assertThat(snapshot.unmapped).isEqualTo(0)
    }

    private fun structureActions(
        edits: PdfEditEngine = RecordingEditEngine(emptyList()),
        pdfEngine: PdfEngine = FakePdfEngine(listOf(pageText("x"))),
        recognizers: List<TextRecognizer> = listOf(FakeRecognizer(isAvailable = true)),
    ) = PdfStructureActions(
        dispatchers = TestDispatchers(eager = true),
        pdfEngine = pdfEngine,
        editEngine = edits,
        rasterizer = FakeRasterizer(),
        exporter = unusedExporter,
        recognizers = RecognizerRegistry(recognizers),
    )

    @Test
    fun undo_puts_back_what_the_last_save_replaced_while_the_file_is_as_that_save_left_it() = runTest {
        val file = folder.newFile("bookmarked.pdf").apply { writeText("first") }
        val subject = structureActions()
        assertThat(subject.saveOutline(file, emptyList())).isEqualTo(StructureResult.Saved)

        assertThat(subject.undoLastEditOutcome(file)).isEqualTo(UndoOutcome.RESTORED)
        assertThat(File(file.parentFile, "bookmarked.pdf.before").exists()).isFalse()
        assertThat(subject.undoLastEditOutcome(file)).isEqualTo(UndoOutcome.NOTHING_TO_UNDO)
    }

    @Test
    fun undo_is_refused_when_the_file_was_changed_after_the_save_so_that_change_is_not_lost() = runTest {
        val file = folder.newFile("changed.pdf").apply { writeText("first") }
        val subject = structureActions()
        assertThat(subject.saveOutline(file, emptyList())).isEqualTo(StructureResult.Saved)
        // A later write (say a page edit) changes the file: the backup would put back the state before the save and drop it.
        file.writeText("second, longer")

        assertThat(subject.undoLastEditOutcome(file)).isEqualTo(UndoOutcome.CHANGED_SINCE_EDIT)
        assertThat(file.readText()).isEqualTo("second, longer")
        assertThat(File(file.parentFile, "changed.pdf.before").readText()).isEqualTo("first")
    }

    @Test
    fun a_backup_with_no_record_of_its_edit_is_not_put_back() = runTest {
        val file = folder.newFile("unrecorded.pdf").apply { writeText("edited") }
        File(file.parentFile, "unrecorded.pdf.before").writeText("original")

        assertThat(structureActions().undoLastEdit(file)).isFalse()
        assertThat(file.readText()).isEqualTo("edited")
    }

    @Test
    fun the_page_count_is_read_without_the_text_of_any_page() = runTest {
        val file = folder.newFile("counted.pdf")
        val textless = object : PdfEngine {
            override suspend fun open(source: PdfSource, password: String?): PdfDocument = error("no page text is read to count pages")
        }

        assertThat(structureActions(pdfEngine = textless).pageCount(file)).isEqualTo(2)
    }

    /** An edit engine whose save writes [text] into the file it edits, then runs [afterSave], which may stop the caller. */
    private class SavingEditEngine(private val text: String, private val afterSave: () -> Unit) : PdfEditEngine {
        override suspend fun open(file: File): PdfEditor = object : PdfEditor {
            override val pageCount: Int = 2

            override suspend fun addTextLayer(index: Int, words: List<PdfWord>, size: PdfSize) = Unit

            override suspend fun replaceOutline(entries: List<OutlineEntry>) = Unit

            override suspend fun replacePageLabels(ranges: List<PageLabelRange>) = Unit

            override suspend fun pageLabelRanges(): List<PageLabelRange> = emptyList()

            override suspend fun saveIncrementally() {
                file.writeText(text)
                afterSave()
            }

            override suspend fun close() = Unit
        }
    }

    /** A recogniser that stops the caller while it reads a page, the way a Stop reaches a read that is in progress. */
    private class StoppingRecognizer(private val stop: () -> Unit) : TextRecognizer {
        override val isAvailable: Boolean = true
        override val engine: String = "fake"
        override val engineVersion: String = "1"
        override val supportedLanguages: Set<String> = setOf("en")
        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            stop()
            awaitCancellation()
        }
    }

    @Test
    fun a_stop_after_the_file_is_replaced_still_reports_the_edit_as_done() = runTest {
        val file = folder.newFile("scan-ocr.pdf").apply { writeText("original") }
        lateinit var caller: Job
        val subject = structureActions(
            edits = SavingEditEngine(text = "with a text layer") { caller.cancel() },
            pdfEngine = FakePdfEngine(listOf(pageText(""))),
        )
        var result: SearchableResult? = null

        caller = launch { result = subject.makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en")) }
        caller.join()

        // The file was replaced, so the result says so, rather than reporting a stop with nothing changed.
        assertThat(file.readText()).isEqualTo("with a text layer")
        assertThat(result).isInstanceOf(SearchableResult.Done::class.java)
    }

    @Test
    fun a_stop_before_the_file_is_replaced_leaves_the_file_as_it_was() = runTest {
        val file = folder.newFile("scan-stopped.pdf").apply { writeText("original") }
        lateinit var caller: Job
        val subject = structureActions(
            recognizers = listOf(StoppingRecognizer { caller.cancel() }),
            pdfEngine = FakePdfEngine(listOf(pageText(""))),
        )
        var result: SearchableResult? = null
        var stopped = false

        caller = launch {
            try {
                result = subject.makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en"))
            } catch (cancelled: CancellationException) {
                stopped = true
                throw cancelled
            }
        }
        caller.join()

        assertThat(stopped).isTrue()
        assertThat(result).isNull()
        assertThat(file.readText()).isEqualTo("original")
        assertThat(File(file.parentFile, "scan-stopped.pdf.before").exists()).isFalse()
    }

    /** An edit engine whose files have [labels] and that records what is written into each file. */
    private class RecordingEditEngine(private val labels: List<PageLabelRange>) : PdfEditEngine {
        val outlines = mutableMapOf<String, List<OutlineEntry>>()
        val labelsWritten = mutableMapOf<String, List<PageLabelRange>>()
        val saved = mutableListOf<String>()

        /** The passwords each open was given, in order (R10c-011). */
        val passwords = mutableListOf<String?>()

        /** Whether the files it opens are encrypted. */
        var encryptedFiles = false

        override suspend fun open(file: File, password: String?): PdfEditor {
            passwords += password
            return open(file)
        }

        override suspend fun open(file: File): PdfEditor = object : PdfEditor {
            override val pageCount: Int = 2
            override val encrypted: Boolean = encryptedFiles

            override suspend fun addTextLayer(index: Int, words: List<PdfWord>, size: PdfSize) = Unit

            override suspend fun replaceOutline(entries: List<OutlineEntry>) {
                outlines[file.name] = entries
            }

            override suspend fun replacePageLabels(ranges: List<PageLabelRange>) {
                labelsWritten[file.name] = ranges
            }

            override suspend fun pageLabelRanges(): List<PageLabelRange> = labels

            override suspend fun saveIncrementally() {
                saved += file.name
            }

            override suspend fun close() = Unit
        }
    }

    @Test
    fun a_protected_file_is_edited_with_its_password() = runTest {
        val file = folder.newFile("locked.pdf").apply { writeText("first") }
        val edits = RecordingEditEngine(emptyList())

        assertThat(structureActions(edits = edits).saveOutline(file, emptyList(), password = "secret")).isEqualTo(StructureResult.Saved)

        assertThat(edits.passwords).containsExactly("secret")
        assertThat(edits.saved).contains("locked.pdf.working")
    }

    @Test
    fun drawing_an_encrypted_file_again_is_refused_rather_than_dropping_its_protection() = runTest {
        val file = folder.newFile("secret.pdf").apply { writeText("original") }
        val edits = RecordingEditEngine(emptyList()).apply { encryptedFiles = true }
        val subject = structureActions(edits = edits, pdfEngine = FakePdfEngine(listOf(pageText("Preface"))))

        val result = subject.makeSearchable(file, SearchableMode.FORCE, listOf("en"), password = "secret")

        assertThat(result).isEqualTo(SearchableResult.Failed(PdfStructureActions.REASON_ENCRYPTED_REWRITE))
        assertThat(file.readText()).isEqualTo("original")
    }

    @Test
    fun drawing_every_page_again_keeps_the_bookmarks_and_page_labels() = runTest {
        val file = folder.newFile("book.pdf").apply { writeText("original") }
        val labels = listOf(PageLabelRange(0, PageLabelStyle.ROMAN_LOWER), PageLabelRange(1, PageLabelStyle.DECIMAL))
        val edits = RecordingEditEngine(labels)
        val writer = object : PdfExporter {
            override val engineVersion: String = "test"
            override suspend fun write(
                destination: String,
                title: String,
                pages: Sequence<app.openscanner.engine.pdf.PdfPageImage>,
                textFor: ((index: Int) -> List<PdfWord>)?,
                attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
            ): PdfWriteResult {
                pages.toList()
                File(destination).writeText("drawn again")
                return PdfWriteResult.Written(destination, 11)
            }
        }
        val subject = PdfStructureActions(
            dispatchers = TestDispatchers(eager = true),
            pdfEngine = FakePdfEngine(
                listOf(pageText("Preface"), pageText("Chapter")),
                bookmarks = listOf(PdfOutlineItem("Chapter 1", 0, PdfLinkTarget.Page(1))),
            ),
            editEngine = edits,
            rasterizer = FakeRasterizer(),
            exporter = writer,
            recognizers = RecognizerRegistry(listOf(FakeRecognizer(isAvailable = true))),
        )

        val result = subject.makeSearchable(file, SearchableMode.FORCE, listOf("en"))

        assertThat(result).isInstanceOf(SearchableResult.Done::class.java)
        assertThat(file.readText()).isEqualTo("drawn again")
        assertThat(edits.outlines["book.pdf.working"]).containsExactly(OutlineEntry("Chapter 1", 1, 0))
        assertThat(edits.labelsWritten["book.pdf.working"]).isEqualTo(labels)
        assertThat(edits.saved).contains("book.pdf.working")
    }
}
