// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrSelection
import app.openscanner.engine.ocr.OcrText
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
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

/** The page viewer reads each page's text on demand, selects by long press, and keeps a correction (M1 1.8-09..11). */
@OptIn(ExperimentalCoroutinesApi::class)
class PageViewerViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }
    private val saved = mutableListOf<String>()

    private val recogniser = object : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()
        var calls = 0
        var failing = false

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            calls++
            if (failing) return OcrOutcome.Failed("scripted_failure")
            fun word(text: String, x0: Float, x1: Float, line: Int) = OcrWord(
                text,
                listOf(
                    Point(x0, 0.1f + line * 0.05f), Point(x1, 0.1f + line * 0.05f), Point(x1, 0.14f + line * 0.05f),
                    Point(
                        x0,
                        0.14f + line * 0.05f,
                    ),
                ),
                0.9f,
                line,
            )
            val lines = listOf(
                OcrLine(listOf(word("Hello", 0.1f, 0.25f, 0), word("world", 0.3f, 0.45f, 0))),
                OcrLine(listOf(word("second", 0.1f, 0.3f, 1), word("line", 0.35f, 0.45f, 1))),
            )
            return OcrOutcome.Recognised(OcrPageResult(request.pageId, lines, "en", engine, engineVersion))
        }
    }

    private val job by lazy {
        OcrJob(
            RecognizerRegistry(listOf(recogniser)),
            temp.store,
            { record ->
                saved += record.text
                OsResult.success(Unit)
            },
            dispatchers,
        )
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun document(pages: Int): Pair<DocumentId, List<PageId>> {
        val doc = repository.create(title = "Doc", isDraft = false)
        val ids = (0 until pages).map {
            val id = Ids.page()
            val original = temp.store.originalFile(doc.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(it.toByte()))
            }
            repository.addPage(doc.id, original.absolutePath, "h$it", "capture", pageId = id, width = 10, height = 10)
            id
        }
        return doc.id to ids
    }

    private fun viewModel(id: DocumentId, start: PageId?, query: String = "") =
        PageViewerViewModel(id, start, query, repository, job)

    @Test
    fun it_opens_on_the_page_asked_for_and_reads_its_text() = runTest {
        val (id, pages) = document(3)

        val vm = viewModel(id, pages[1])

        assertThat(vm.state.value.index).isEqualTo(1)
        assertThat(vm.state.value.result?.text).isEqualTo("Hello world\nsecond line")
    }

    @Test
    fun the_words_a_search_matched_are_marked_on_the_page() = runTest {
        val (id, pages) = document(1)

        val vm = viewModel(id, pages[0], query = "SECOND wor")

        // Folded like the index: case is ignored, and "wor" is part of "world".
        assertThat(vm.state.value.highlighted).containsExactly(
            OcrSelection.WordRef(0, 1),
            OcrSelection.WordRef(1, 0),
        )
    }

    @Test
    fun a_page_opened_without_a_query_marks_nothing() = runTest {
        val (id, pages) = document(1)

        assertThat(viewModel(id, pages[0]).state.value.highlighted).isEmpty()
    }

    @Test
    fun a_page_is_read_when_it_is_first_shown_and_not_again() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[0])

        vm.onAction(PageViewerAction.Show(1))
        vm.onAction(PageViewerAction.Show(0))
        vm.onAction(PageViewerAction.Show(1))

        assertThat(recogniser.calls).isEqualTo(2)
    }

    @Test
    fun a_long_press_selects_a_word_and_a_second_widens_it() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(PageViewerAction.Press(0.35f, 0.12f))
        assertThat(vm.state.value.selectedText).isEqualTo("world")

        vm.onAction(PageViewerAction.Press(0.35f, 0.12f))
        assertThat(vm.state.value.selection?.level).isEqualTo(OcrSelection.Level.LINE)
        assertThat(vm.state.value.selectedText).isEqualTo("Hello world")
    }

    @Test
    fun select_all_and_clear() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(PageViewerAction.SelectAll)
        assertThat(vm.state.value.selectedText).isEqualTo("Hello world\nsecond line")

        vm.onAction(PageViewerAction.ClearSelection)
        assertThat(vm.state.value.selection).isNull()
    }

    @Test
    fun turning_the_page_drops_the_selection() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[0])
        vm.onAction(PageViewerAction.SelectAll)

        vm.onAction(PageViewerAction.Show(1))

        assertThat(vm.state.value.selection).isNull()
    }

    @Test
    fun a_correction_is_kept_indexed_and_marked_as_the_persons_own() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(PageViewerAction.OpenEditor)
        assertThat(vm.state.value.editing).isEqualTo("Hello world\nsecond line")
        vm.onAction(PageViewerAction.SaveText("Hello there\nsecond line"))

        assertThat(vm.state.value.editing).isNull()
        assertThat(vm.state.value.result?.userEdited).isTrue()
        assertThat(saved.last()).isEqualTo("Hello there\nsecond line")
        assertThat(job.textOf(repository.page(pages[0])!!)).isEqualTo("Hello there\nsecond line")
    }

    @Test
    fun closing_the_editor_changes_nothing() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(PageViewerAction.OpenEditor)

        vm.onAction(PageViewerAction.CloseEditor)

        assertThat(vm.state.value.editing).isNull()
        assertThat(vm.state.value.result?.userEdited).isFalse()
    }

    @Test
    fun a_correction_can_be_taken_back_and_the_recognised_text_comes_back() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        val before = OcrText.of(vm.state.value.result!!)

        vm.onAction(PageViewerAction.OpenEditor)
        vm.onAction(PageViewerAction.SaveText("Changed\nsecond line"))
        assertThat(vm.state.value.undo).isNotNull()
        assertThat(OcrText.of(vm.state.value.result!!)).isNotEqualTo(before)

        vm.onAction(PageViewerAction.UndoEdit)

        assertThat(OcrText.of(vm.state.value.result!!)).isEqualTo(before)
        assertThat(vm.state.value.undo).isNull()
        assertThat(job.textOf(repository.page(pages[0])!!)).isEqualTo(before)
    }

    @Test
    fun a_page_whose_text_could_not_be_read_is_read_again_when_it_is_shown_again() = runTest {
        val (id, pages) = document(2)
        recogniser.failing = true
        val vm = viewModel(id, pages[0])
        assertThat(vm.state.value.results).doesNotContainKey(pages[0])
        assertThat(vm.state.value.reading).isFalse()

        recogniser.failing = false
        vm.onAction(PageViewerAction.Show(1))
        vm.onAction(PageViewerAction.Show(0))

        assertThat(vm.state.value.result).isNotNull()
    }

    @Test
    fun a_document_with_no_pages_is_an_empty_viewer_not_a_crash() = runTest {
        val (id, _) = document(0)

        val vm = viewModel(id, null)

        assertThat(vm.state.value.pages).isEmpty()
        assertThat(vm.state.value.result).isNull()
    }
}
