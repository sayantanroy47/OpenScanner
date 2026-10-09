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
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.OcrRequest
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

/** Checking a page's text a word at a time: the doubtful words, their alternatives, reading one again, and a correction (M1 1.21-02). */
@OptIn(ExperimentalCoroutinesApi::class)
class PageViewerProofreadingTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }
    private val saved = mutableListOf<String>()

    private fun box(x0: Float, x1: Float, line: Int) = listOf(
        Point(x0, 0.1f + line * 0.05f),
        Point(x1, 0.1f + line * 0.05f),
        Point(x1, 0.14f + line * 0.05f),
        Point(x0, 0.14f + line * 0.05f),
    )

    /** "Inv0ice" and "t0tal" are doubtful and have alternatives; "Amount" is sure. A request with a region reads "total". */
    private val recogniser = object : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()
        var regions = mutableListOf<OcrRegion>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            val region = request.region
            if (region != null) {
                regions += region
                val word = OcrWord("total", box(region.left, region.right, 1), 0.97f)
                return OcrOutcome.Recognised(
                    OcrPageResult(request.pageId, listOf(OcrLine(listOf(word), 0)), "en", engine, engineVersion),
                )
            }
            val lines = listOf(
                OcrLine(
                    listOf(
                        OcrWord("Inv0ice", box(0.1f, 0.3f, 0), 0.55f, alternatives = listOf("Invoice", "Inv0lce")),
                        OcrWord("Amount", box(0.35f, 0.55f, 0), 0.98f),
                    ),
                ),
                OcrLine(listOf(OcrWord("t0tal", box(0.1f, 0.25f, 1), 0.6f, alternatives = listOf("total")))),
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

    private suspend fun viewer(): Pair<PageViewerViewModel, Pair<DocumentId, PageId>> {
        val doc = repository.create(title = "Doc", isDraft = false)
        val id = Ids.page()
        val original = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        return PageViewerViewModel(doc.id, id, "", repository, job) to (doc.id to id)
    }

    @Test
    fun checking_the_text_lists_the_doubtful_words_and_leaves_out_the_sure_ones() = runTest {
        val (vm, _) = viewer()

        assertThat(vm.state.value.proofreading).isFalse()
        vm.onAction(PageViewerAction.ToggleProofreading)

        assertThat(vm.state.value.proofreading).isTrue()
        assertThat(vm.state.value.doubtful).hasSize(2)
        val words = vm.state.value.doubtful.map { vm.state.value.result!!.lines[it.line].words[it.word].text }
        assertThat(words).containsExactly("Inv0ice", "t0tal").inOrder()
    }

    @Test
    fun a_tap_opens_the_word_under_it_with_its_alternatives_but_only_while_checking() = runTest {
        val (vm, _) = viewer()

        vm.onAction(PageViewerAction.Tap(0.2f, 0.12f))
        assertThat(vm.state.value.checking).isNull()

        vm.onAction(PageViewerAction.ToggleProofreading)
        vm.onAction(PageViewerAction.Tap(0.2f, 0.12f))

        assertThat(vm.state.value.checkingWord!!.text).isEqualTo("Inv0ice")
        assertThat(vm.state.value.candidates).containsExactly("Invoice", "Inv0lce").inOrder()
    }

    @Test
    fun using_a_reading_replaces_that_word_only_keeps_the_page_a_persons_own_and_reindexes_nothing_else() = runTest {
        val (vm, ids) = viewer()
        vm.onAction(PageViewerAction.ToggleProofreading)
        vm.onAction(PageViewerAction.Tap(0.2f, 0.12f))

        vm.onAction(PageViewerAction.ApplyWord("Invoice"))

        val result = vm.state.value.result!!
        assertThat(result.text).isEqualTo("Invoice Amount\nt0tal")
        assertThat(result.userEdited).isTrue()
        assertThat(vm.state.value.checking).isNull()
        // The corrected word is no longer doubtful; the other still is. And it was kept, so a later open shows the same.
        assertThat(vm.state.value.doubtful).hasSize(0)
        assertThat(job.textOf(repository.page(ids.second)!!)).isEqualTo("Invoice Amount\nt0tal")
        assertThat(saved.last()).isEqualTo("Invoice Amount\nt0tal")
    }

    @Test
    fun reading_a_word_again_asks_for_that_part_of_the_page_and_offers_what_it_finds() = runTest {
        val (vm, _) = viewer()
        vm.onAction(PageViewerAction.ToggleProofreading)
        vm.onAction(PageViewerAction.Tap(0.15f, 0.17f))
        assertThat(vm.state.value.checkingWord!!.text).isEqualTo("t0tal")

        vm.onAction(PageViewerAction.ReReadWord)

        val region = recogniser.regions.single()
        // The region is the word's box with a little to spare, as fractions of the page.
        assertThat(region.left).isWithin(0.01f).of(0.1f)
        assertThat(region.right).isWithin(0.01f).of(0.25f)
        assertThat(vm.state.value.rereading).isFalse()
        assertThat(vm.state.value.candidates).containsExactly("total")
    }

    @Test
    fun next_walks_the_doubtful_words_round_and_close_leaves_the_page_as_it_was() = runTest {
        val (vm, _) = viewer()
        vm.onAction(PageViewerAction.ToggleProofreading)

        vm.onAction(PageViewerAction.NextDoubtful)
        assertThat(vm.state.value.checkingWord!!.text).isEqualTo("Inv0ice")
        vm.onAction(PageViewerAction.NextDoubtful)
        assertThat(vm.state.value.checkingWord!!.text).isEqualTo("t0tal")
        vm.onAction(PageViewerAction.NextDoubtful)
        assertThat(vm.state.value.checkingWord!!.text).isEqualTo("Inv0ice")
        vm.onAction(PageViewerAction.CloseWord)

        assertThat(vm.state.value.checking).isNull()
        assertThat(vm.state.value.result!!.userEdited).isFalse()
    }

    @Test
    fun an_empty_or_unchanged_word_changes_nothing() = runTest {
        val (vm, _) = viewer()
        vm.onAction(PageViewerAction.ToggleProofreading)
        vm.onAction(PageViewerAction.Tap(0.2f, 0.12f))

        vm.onAction(PageViewerAction.ApplyWord("   "))

        assertThat(vm.state.value.result!!.userEdited).isFalse()
        assertThat(vm.state.value.result!!.text).isEqualTo("Inv0ice Amount\nt0tal")
    }
}
