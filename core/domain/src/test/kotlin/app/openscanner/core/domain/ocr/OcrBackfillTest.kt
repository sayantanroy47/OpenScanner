// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrEdit
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.concurrent.thread

/** Reading the pages that need it, and carrying on from where a run stopped (M1 1.21-03). */
class OcrBackfillTest {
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
    private val ocrStore by lazy { OcrStore(store.ocrResults, store.search, store.pages, store.documents, dispatchers) }

    private class Scripted : TextRecognizer {
        override val engine = "scripted"
        override var engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()
        val reads = mutableListOf<String>()
        var failFor = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            if (request.pageId in failFor) return OcrOutcome.Failed("ocr_failed")
            reads += request.pageId
            val box = listOf(Point(0.1f, 0.1f), Point(0.5f, 0.1f), Point(0.5f, 0.15f), Point(0.1f, 0.15f))
            val tag = request.languageTags.firstOrNull() ?: "en"
            val line = OcrLine(listOf(OcrWord("text", box, 0.9f)))
            return OcrOutcome.Recognised(OcrPageResult(request.pageId, listOf(line), tag, engine, engineVersion))
        }
    }

    private val recogniser = Scripted()
    private var languages = emptyList<String>()
    private var switchedOn = true
    private val job by lazy {
        OcrJob(
            RecognizerRegistry(listOf(recogniser)),
            temp.store,
            { record ->
                ocrStore.save(
                    record.pageId, record.engine, record.engineVersion, record.languageTag,
                    record.resultPath, record.meanConfidence, record.userEdited, record.text,
                )
            },
            dispatchers,
            languageTags = { languages },
            enabled = { switchedOn },
        )
    }
    private val backfill by lazy { OcrBackfill(repository, job, dispatchers) }

    private suspend fun pages(count: Int, draft: Boolean = false): List<PageId> {
        val doc = repository.create(title = "Doc", isDraft = draft)
        return (0 until count).map { index ->
            val id = Ids.page()
            val original = temp.store.originalFile(doc.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte(), 2, 3))
            }
            repository.addPage(
                doc.id, original.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
            id
        }
    }

    @Test
    fun pages_with_no_text_are_read_and_a_second_run_finds_nothing_left() = runTest {
        val ids = pages(4)
        assertThat(backfill.pending()).isEqualTo(4)

        val done = backfill.run()

        assertThat(done).isEqualTo(4)
        assertThat(recogniser.reads).containsExactlyElementsIn(ids.map { it.value })
        assertThat(backfill.pending()).isEqualTo(0)
        assertThat(backfill.run()).isEqualTo(0)
        assertThat(recogniser.reads).hasSize(4)
    }

    @Test
    fun switched_off_the_backfill_reads_nothing_and_the_pages_wait_for_the_switch() = runTest {
        pages(3)
        switchedOn = false

        assertThat(backfill.pending()).isEqualTo(0)
        assertThat(backfill.run()).isEqualTo(0)
        assertThat(recogniser.reads).isEmpty()

        switchedOn = true
        assertThat(backfill.pending()).isEqualTo(3)
        assertThat(backfill.run()).isEqualTo(3)
    }

    @Test
    fun a_run_that_stops_part_way_is_continued_by_the_next_without_repeating_a_page() = runTest {
        pages(6)
        var asked = 0

        // Stop after the second page: shouldContinue is asked before each.
        val first = backfill.run(shouldContinue = { asked++ < 3 + 2 })
        val readSoFar = recogniser.reads.toList()
        assertThat(first).isEqualTo(readSoFar.size)
        assertThat(readSoFar.size).isLessThan(6)
        assertThat(backfill.pending()).isEqualTo(6 - readSoFar.size)

        val second = backfill.run()

        assertThat(first + second).isEqualTo(6)
        assertThat(recogniser.reads.toSet()).hasSize(6)
        assertThat(recogniser.reads).hasSize(6)
        assertThat(backfill.pending()).isEqualTo(0)
    }

    @Test
    fun text_from_an_older_engine_is_read_again_and_text_a_person_corrected_is_not() = runTest {
        val ids = pages(2)
        backfill.run()
        // The second page's text is corrected by hand.
        val corrected = repository.page(ids[1])!!
        job.markEdited(corrected, OcrEdit.apply(job.readRecorded(corrected)!!, "typed by a person"))
        recogniser.reads.clear()

        recogniser.engineVersion = "2"
        val done = backfill.run()

        assertThat(done).isEqualTo(1)
        assertThat(recogniser.reads).containsExactly(ids[0].value)
        assertThat(job.textOf(corrected)).isEqualTo("typed by a person")
    }

    @Test
    fun a_page_read_in_a_language_that_is_no_longer_wanted_is_read_again() = runTest {
        pages(2)
        languages = listOf("en")
        backfill.run()
        recogniser.reads.clear()

        languages = listOf("de", "fr")
        assertThat(backfill.pending()).isEqualTo(2)
        backfill.run()

        assertThat(recogniser.reads).hasSize(2)
        assertThat(backfill.pending()).isEqualTo(0)
        // The pages were read in German (the first wanted); a list that still has German in it leaves them current.
        languages = listOf("en", "de")
        assertThat(backfill.pending()).isEqualTo(0)
    }

    @Test
    fun drafts_and_trashed_documents_are_left_alone() = runTest {
        pages(2, draft = true)
        val trashed = repository.create(title = "Gone", isDraft = false)
        val id = Ids.page()
        val file = temp.store.originalFile(trashed.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9))
        }
        repository.addPage(trashed.id, file.absolutePath, "t", "capture", pageId = id, width = 10, height = 10)
        repository.trash(trashed.id)

        assertThat(backfill.pending()).isEqualTo(0)
        assertThat(backfill.run()).isEqualTo(0)
    }

    @Test
    fun a_page_that_cannot_be_read_does_not_stop_the_others_and_is_tried_again_next_time() = runTest {
        val ids = pages(3)
        recogniser.failFor = setOf(ids[1].value)

        val done = backfill.run()

        assertThat(done).isEqualTo(2)
        assertThat(backfill.pending()).isEqualTo(1)
        recogniser.failFor = emptySet()
        assertThat(backfill.run()).isEqualTo(1)
        assertThat(backfill.pending()).isEqualTo(0)
    }

    @Test
    fun progress_is_reported_after_each_page() = runTest {
        pages(3)
        val seen = mutableListOf<Pair<Int, Int>>()

        backfill.run(onProgress = { done, total -> seen += done to total })

        assertThat(seen).containsExactly(1 to 3, 2 to 3, 3 to 3).inOrder()
    }

    @Test
    fun the_reading_gives_way_while_a_page_on_screen_waits_and_then_reads_every_page_in_order() = runTest {
        val ids = pages(3)
        val foreground = ForegroundRenders()
        val giving = OcrBackfill(repository, job, dispatchers, foreground = foreground, giveWayMillis = 5_000)
        val claim = foreground.claim()
        val viewer = thread {
            Thread.sleep(300)
            claim.release()
        }

        val started = System.nanoTime()
        val done = giving.run()
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        viewer.join()

        // Nothing was read until the viewer had drawn; then every page (R4 FR1).
        assertThat(tookMillis).isAtLeast(250L)
        assertThat(done).isEqualTo(3)
        assertThat(recogniser.reads).containsExactlyElementsIn(ids.map { it.value })
    }

    @Test
    fun a_viewer_that_never_finishes_drawing_slows_the_reading_but_never_stops_it() = runTest {
        pages(2)
        val foreground = ForegroundRenders()
        foreground.claim()
        val giving = OcrBackfill(repository, job, dispatchers, foreground = foreground, giveWayMillis = 50)

        assertThat(giving.run()).isEqualTo(2)
        assertThat(giving.pending()).isEqualTo(0)
    }

    @Test
    fun a_stop_while_giving_way_reads_nothing_more() = runTest {
        pages(2)
        val foreground = ForegroundRenders()
        foreground.claim()
        val giving = OcrBackfill(repository, job, dispatchers, foreground = foreground, giveWayMillis = 10_000)
        var asked = 0

        // The first ask says go on, and the reading then waits for the viewer; the next ask, made during the wait, says stop.
        val done = giving.run(shouldContinue = { asked++ == 0 })

        assertThat(done).isEqualTo(0)
        assertThat(recogniser.reads).isEmpty()
    }

    @Test
    fun the_prompt_reading_of_imported_files_leaves_old_scan_pages_to_the_catching_up() = runTest {
        // Without imported PDFs to read, the prompt run reads nothing: old scan pages wait for the catching up and its charger rule
        // (D3-015); only a file just imported is read at once.
        pages(2)
        assertThat(backfill.runFresh()).isEqualTo(0)
        assertThat(recogniser.reads).isEmpty()
        assertThat(backfill.pending()).isEqualTo(2)
    }
}
