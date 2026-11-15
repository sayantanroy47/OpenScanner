// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.table

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.table.DocumentTablesStage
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The table screen's rules: a table from the words, edits kept as a person's own, and reading again (M1 1.22-02). */
@OptIn(ExperimentalCoroutinesApi::class)
class TableViewModelTest {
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

    /** When true the reader throws, as a reader that breaks on a page would. */
    private var readerBroken = false

    private val recogniser = object : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            check(!readerBroken) { "the reader broke" }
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
                OcrLine(listOf(word("Cable", 0.1f, 1), word("3", 0.6f, 1))),
            )
            return OcrOutcome.Recognised(OcrPageResult(request.pageId, lines, "en", engine, engineVersion))
        }
    }

    private val job by lazy {
        OcrJob(RecognizerRegistry(listOf(recogniser)), temp.store, { OsResult.success(Unit) }, dispatchers)
    }

    private object NoPictures : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? = null

        override fun encode(image: PixelImage, quality: Int): ByteArray? = null
    }

    private val tables by lazy { DocumentTablesStage(repository, job, temp.store, NoPictures, dispatchers) }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun viewModel(recorded: List<Table>? = null): Pair<TableViewModel, PageId> {
        val doc = repository.create(title = "Table", docType = DocumentType.TABLE, isDraft = false)
        val id = Ids.page()
        val file = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        repository.addPage(doc.id, file.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        recorded?.let { tables.save(repository.page(id)!!, TableDocument(pageId = id.value, tables = it)) }
        return TableViewModel(doc.id, id, repository, tables) to id
    }

    @Test
    fun it_opens_on_the_table_read_from_the_page_with_the_first_cell_selected() = runTest {
        val (vm, _) = viewModel()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.table!!.grid()).isEqualTo(listOf(listOf("Item", "Qty"), listOf("Cable", "3")))
        assertThat(state.selected).isEqualTo(CellRef(0, 0))
        assertThat(state.userEdited).isFalse()
    }

    @Test
    fun a_page_with_two_tables_shows_either_and_an_edit_to_one_keeps_the_other() = runTest {
        val first = Table.of(listOf(listOf("A", "B"), listOf("1", "2")))
        val second = Table.of(listOf(listOf("C", "D"), listOf("3", "4")))
        val (vm, id) = viewModel(recorded = listOf(first, second))
        assertThat(vm.uiState.value.tables).hasSize(2)
        assertThat(vm.uiState.value.table!!.grid()[0]).containsExactly("A", "B")

        vm.onAction(TableAction.ShowTable(1))
        vm.onAction(TableAction.Select(CellRef(1, 1)))
        vm.onAction(TableAction.Edit)
        vm.onAction(TableAction.SetText("40"))

        val record = tables.tablesOf(repository.page(id)!!)!!
        assertThat(record.tables.map { it.grid() })
            .containsExactly(first.grid(), listOf(listOf("C", "D"), listOf("3", "40")))
            .inOrder()
        vm.onAction(TableAction.ShowTable(5))
        assertThat(vm.uiState.value.tableIndex).isEqualTo(1)
    }

    @Test
    fun a_typed_cell_is_kept_as_a_persons_own_and_survives_a_reopen() = runTest {
        val (vm, id) = viewModel()
        vm.onAction(TableAction.Select(CellRef(1, 1)))
        vm.onAction(TableAction.Edit)
        assertThat(vm.uiState.value.editing).isEqualTo(CellRef(1, 1))

        vm.onAction(TableAction.SetText("30"))

        assertThat(vm.uiState.value.table!!.grid()[1][1]).isEqualTo("30")
        assertThat(vm.uiState.value.userEdited).isTrue()
        assertThat(vm.uiState.value.editing).isNull()
        val record = tables.tablesOf(repository.page(id)!!)!!
        assertThat(record.userEdited).isTrue()
        assertThat(record.tables.single().grid()[1][1]).isEqualTo("30")
    }

    @Test
    fun tapping_another_cell_while_editing_closes_the_editor_and_its_text_stays_out_of_that_cell() = runTest {
        val (vm, _) = viewModel()
        vm.onAction(TableAction.Select(CellRef(1, 1)))
        vm.onAction(TableAction.Edit)
        val before = vm.uiState.value.table!!.grid()

        vm.onAction(TableAction.Select(CellRef(0, 1)))
        assertThat(vm.uiState.value.editing).isNull()
        vm.onAction(TableAction.SetText("typed for the other cell"))

        assertThat(vm.uiState.value.table!!.grid()).isEqualTo(before)
        assertThat(vm.uiState.value.userEdited).isFalse()
    }

    @Test
    fun rows_and_columns_are_added_after_the_selected_cell_and_taken_out_again() = runTest {
        val (vm, _) = viewModel()
        vm.onAction(TableAction.Select(CellRef(0, 0)))

        vm.onAction(TableAction.AddRowBelow)
        assertThat(vm.uiState.value.table!!.rows).isEqualTo(3)
        assertThat(vm.uiState.value.table!!.grid()[1]).isEqualTo(listOf("", ""))

        vm.onAction(TableAction.AddColumnRight)
        assertThat(vm.uiState.value.table!!.columns).isEqualTo(3)

        vm.onAction(TableAction.DeleteColumn)
        vm.onAction(TableAction.DeleteRow)

        // [[Item, Qty], [Cable, 3]] with a row after the first and a column after the first, then the first column and the
        // first row taken out again.
        assertThat(vm.uiState.value.table!!.grid()).isEqualTo(listOf(listOf("", ""), listOf("", "3")))
    }

    @Test
    fun reading_again_throws_the_edits_away_and_starts_from_the_page() = runTest {
        val (vm, id) = viewModel()
        vm.onAction(TableAction.Select(CellRef(0, 0)))
        vm.onAction(TableAction.Edit)
        vm.onAction(TableAction.SetText("Changed"))
        assertThat(vm.uiState.value.userEdited).isTrue()

        vm.onAction(TableAction.ReadAgain)

        assertThat(vm.uiState.value.table!!.grid()[0][0]).isEqualTo("Item")
        assertThat(vm.uiState.value.userEdited).isFalse()
        assertThat(tables.tablesOf(repository.page(id)!!)!!.userEdited).isFalse()
    }

    @Test
    fun a_page_whose_read_throws_says_it_could_not_be_read_and_the_screen_is_not_ended() = runTest {
        readerBroken = true

        val (vm, _) = viewModel()

        assertThat(vm.uiState.value.loading).isFalse()
        assertThat(vm.uiState.value.readFailed).isTrue()
        assertThat(vm.uiState.value.table).isNull()
    }

    @Test
    fun a_page_that_is_gone_shows_the_empty_state() = runTest {
        val doc = repository.create(title = "Gone", docType = DocumentType.TABLE, isDraft = false)

        val vm = TableViewModel(doc.id, Ids.page(), repository, tables)

        assertThat(vm.uiState.value.empty).isTrue()
        assertThat(vm.uiState.value.table).isNull()
    }

    @Test
    fun a_deleted_row_comes_back_with_its_text_when_undone_and_the_page_keeps_it() = runTest {
        val (vm, id) = viewModel()
        vm.onAction(TableAction.Select(CellRef(1, 0)))

        vm.onAction(TableAction.DeleteRow)
        assertThat(vm.uiState.value.table!!.grid()).isEqualTo(listOf(listOf("Item", "Qty")))
        assertThat(vm.uiState.value.undoable).isTrue()

        vm.onAction(TableAction.Undo)

        assertThat(vm.uiState.value.table!!.grid()).isEqualTo(listOf(listOf("Item", "Qty"), listOf("Cable", "3")))
        assertThat(vm.uiState.value.undoable).isFalse()
        assertThat(tables.tablesOf(repository.page(id)!!)!!.tables.single().grid())
            .isEqualTo(listOf(listOf("Item", "Qty"), listOf("Cable", "3")))
    }

    @Test
    fun an_add_or_an_edit_after_a_delete_leaves_nothing_to_undo() = runTest {
        val (vm, _) = viewModel()
        vm.onAction(TableAction.Select(CellRef(0, 0)))
        vm.onAction(TableAction.DeleteColumn)
        assertThat(vm.uiState.value.undoable).isTrue()

        vm.onAction(TableAction.AddRowBelow)

        assertThat(vm.uiState.value.undoable).isFalse()
    }
}
