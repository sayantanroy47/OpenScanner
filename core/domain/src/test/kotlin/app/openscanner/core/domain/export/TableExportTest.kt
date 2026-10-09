// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.ocr.table.Table
import app.openscanner.engine.ocr.table.TableDocument
import app.openscanner.engine.office.CsvReader
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Tables out as XLSX and CSV, and the stage that makes them (M1 1.22-01..03), over the real repository and fake tables. */
class TableExportTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(
            store.documents, store.pages, store.versions, temp.store, dispatchers,
            search = store.search, ocrResults = store.ocrResults,
        )
    }

    /** Reads every page as a two-row, two-column table of words. */
    private val recogniser = object : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            fun word(text: String, x0: Float, row: Int) = OcrWord(
                text,
                listOf(
                    Point(x0, 0.1f + row * 0.06f), Point(x0 + 0.1f, 0.1f + row * 0.06f),
                    Point(x0 + 0.1f, 0.14f + row * 0.06f), Point(x0, 0.14f + row * 0.06f),
                ),
                0.95f,
            )
            val lines = listOf(
                OcrLine(listOf(word("Item", 0.1f, 0), word("Qty", 0.6f, 0))),
                OcrLine(listOf(word("Cable", 0.1f, 1), word("007", 0.6f, 1))),
                OcrLine(listOf(word("Widget", 0.1f, 2), word("12", 0.6f, 2))),
            )
            return OcrOutcome.Recognised(OcrPageResult(request.pageId, lines, "en", engine, engineVersion))
        }
    }

    private val job by lazy {
        OcrJob(
            RecognizerRegistry(listOf(recogniser)),
            temp.store,
            { app.openscanner.core.common.OsResult.success(Unit) },
            dispatchers,
        )
    }

    /** A codec that cannot read a picture, so the stage works from the words alone. */
    private object NoPictures : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? = null

        override fun encode(image: PixelImage, quality: Int): ByteArray? = null
    }

    private val stage by lazy { DocumentTablesStage(repository, job, temp.store, NoPictures, dispatchers) }

    private suspend fun document(type: DocumentType, pages: Int): Pair<Document, List<PageId>> {
        val doc = repository.create(title = "Receipt", docType = type, isDraft = false)
        val ids = (0 until pages).map {
            val id = Ids.page()
            val file = temp.store.originalFile(doc.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(it.toByte()))
            }
            repository.addPage(doc.id, file.absolutePath, "h$it", "capture", pageId = id, width = 10, height = 10)
            id
        }
        return doc to ids
    }

    private fun exporter(format: ExportFormat) = TableExporter(format, dispatchers) { doc, index ->
        repository.pages(doc.id).getOrNull(index)?.let { stage.tablesOf(it)?.tables }.orEmpty()
    }

    private suspend fun pagesOf(doc: Document) =
        repository.pages(doc.id).map { ExportPage(it.index, ByteArray(0), 10, 10) }

    @Test
    fun the_stage_builds_a_table_from_the_words_of_a_table_document_and_leaves_other_documents_alone() = runTest {
        val (table, tablePages) = document(DocumentType.TABLE, 1)
        val (plain, plainPages) = document(DocumentType.DOCUMENT, 1)

        assertThat(stage.run(table.id)).isTrue()
        assertThat(stage.run(plain.id)).isFalse()

        val record = stage.tablesOf(repository.page(tablePages[0])!!)!!
        assertThat(record.tables.single().grid()).isEqualTo(
            listOf(listOf("Item", "Qty"), listOf("Cable", "007"), listOf("Widget", "12")),
        )
        assertThat(record.userEdited).isFalse()
        assertThat(stage.tablesOf(repository.page(plainPages[0])!!)).isNull()
    }

    @Test
    fun a_persons_edit_is_not_replaced_when_the_pipeline_runs_again() = runTest {
        val (doc, ids) = document(DocumentType.TABLE, 1)
        stage.run(doc.id)
        val page = repository.page(ids[0])!!
        val edited = TableDocument(
            pageId = page.id.value,
            tables = listOf(Table.of(listOf(listOf("Fixed", "Cell")))),
            userEdited = true,
        )
        stage.save(page, edited)

        assertThat(stage.run(doc.id)).isFalse()

        assertThat(stage.tablesOf(page)).isEqualTo(edited)
        // Asking to read it again replaces it, because the person asked.
        val again = stage.recognize(page, force = true)!!
        assertThat(again.userEdited).isFalse()
        assertThat(again.tables.single().rows).isEqualTo(3)
    }

    @Test
    fun a_workbook_has_a_sheet_for_each_table_and_plain_numbers_are_numbers_but_007_is_text() = runTest {
        val (doc, _) = document(DocumentType.TABLE, 1)
        stage.run(doc.id)
        val destination = File(temp.filesDir, "out/receipt.xlsx").absolutePath

        val artifact = exporter(ExportFormat.XLSX).export(doc, pagesOf(doc), ExportSpec(ExportFormat.XLSX), destination)

        assertThat(artifact.format).isEqualTo(ExportFormat.XLSX)
        assertThat(artifact.displayName).endsWith(".xlsx")
        ZipFile(artifact.path).use { zip ->
            val entry = zip.getEntry("xl/worksheets/sheet1.xml")
            val sheet = zip.getInputStream(entry).readBytes().toString(Charsets.UTF_8)
            // 12 is a number (B3); 007 is kept as text (a shared string, B2), so it never becomes the number 7.
            assertThat(sheet).contains("<c r=\"B3\"><v>12</v></c>")
            assertThat(sheet).doesNotContain("<c r=\"B2\"><v>7</v></c>")
            assertThat(zip.getEntry("xl/sharedStrings.xml")).isNotNull()
        }
        val first = File(artifact.path).readBytes()
        val again = exporter(ExportFormat.XLSX).export(doc, pagesOf(doc), ExportSpec(ExportFormat.XLSX), destination)
        assertThat(File(again.path).readBytes()).isEqualTo(first)
    }

    @Test
    fun csv_is_one_file_for_one_table_and_reads_back_as_the_cells() = runTest {
        val (doc, _) = document(DocumentType.TABLE, 1)
        stage.run(doc.id)
        val destination = File(temp.filesDir, "out/receipt.csv").absolutePath

        val artifact = exporter(ExportFormat.CSV).export(doc, pagesOf(doc), ExportSpec(ExportFormat.CSV), destination)

        assertThat(artifact.mimeType).isEqualTo("text/csv")
        assertThat(CsvReader.parse(File(artifact.path).readText()))
            .isEqualTo(listOf(listOf("Item", "Qty"), listOf("Cable", "007"), listOf("Widget", "12")))
    }

    @Test
    fun several_tables_make_several_csv_files_in_a_folder() = runTest {
        val (doc, ids) = document(DocumentType.TABLE, 2)
        stage.run(doc.id)
        val destination = File(temp.filesDir, "out/receipt-folder").absolutePath

        val artifact = exporter(ExportFormat.CSV).export(doc, pagesOf(doc), ExportSpec(ExportFormat.CSV), destination)

        val files = File(artifact.path).listFiles().orEmpty().map { it.name }.sorted()
        assertThat(files).hasSize(2)
        assertThat(files.first()).endsWith("_001.csv")
        assertThat(ids).hasSize(2)
    }

    @Test
    fun a_document_with_no_table_is_not_exported_as_an_empty_file() = runTest {
        val (doc, _) = document(DocumentType.DOCUMENT, 1)
        val destination = File(temp.filesDir, "out/none.xlsx").absolutePath

        val spec = ExportSpec(ExportFormat.XLSX)
        val failure = runCatching { exporter(ExportFormat.XLSX).export(doc, pagesOf(doc), spec, destination) }
            .exceptionOrNull()

        assertThat((failure as ExportException).reasonKey).isEqualTo("export_no_tables")
        assertThat(File(destination).exists()).isFalse()
    }
}
