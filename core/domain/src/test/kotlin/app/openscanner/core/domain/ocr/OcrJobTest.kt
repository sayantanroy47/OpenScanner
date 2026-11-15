// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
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
import app.openscanner.engine.ocr.UnreadScript
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The OCR job's rules: read once, keep what was read, never overwrite a person's correction, and never let one bad
 * page stop the others (M1 1.8-05).
 *
 * The recogniser is a scripted one - the engine itself is measured against real pages in `engine:ocr:paddle` - so each
 * test states exactly what the job was told and what it did about it.
 */
class OcrJobTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }

    private class Scripted : TextRecognizer {
        override val engine = "scripted"
        override var engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()
        var calls = 0
        var failFor = emptySet<String>()
        var text = "Hello world"

        /** Set: the page is in a script this recogniser does not read, and it says so without lines (round 4, O2). */
        var unread: UnreadScript? = null

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            calls++
            if (request.pageId in failFor) return OcrOutcome.Failed("ocr_failed")
            unread?.let { script ->
                return OcrOutcome.Recognised(
                    OcrPageResult(
                        request.pageId, emptyList(), "en", engine, engineVersion,
                        unreadScript = script.copy(languages = request.languageTags),
                    ),
                )
            }
            val box = listOf(Point(0.1f, 0.1f), Point(0.5f, 0.1f), Point(0.5f, 0.15f), Point(0.1f, 0.15f))
            val words = text.split(' ').map { OcrWord(it, box, 0.9f) }
            return OcrOutcome.Recognised(
                OcrPageResult(request.pageId, listOf(OcrLine(words)), "en", engine, engineVersion),
            )
        }
    }

    private val recogniser = Scripted()
    private val saved = mutableListOf<OcrRecord>()
    private var switchedOn = true
    private var languages = emptyList<String>()
    private val job by lazy {
        OcrJob(
            RecognizerRegistry(listOf(recogniser)),
            temp.store,
            { record ->
                saved += record
                OsResult.success(Unit)
            },
            dispatchers,
            languageTags = { languages },
            enabled = { switchedOn },
        )
    }

    private suspend fun page(): Page {
        val doc = repository.create(title = "Doc", isDraft = false)
        val id = Ids.page()
        val original = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        return repository.page(id)!!
    }

    @Test
    fun a_page_is_read_and_its_text_recorded_with_the_text_for_the_index() = runTest {
        val page = page()

        val result = job.recognize(page).getOrNull()!!

        assertThat(result.text).isEqualTo("Hello world")
        assertThat(saved.single().text).isEqualTo("Hello world")
        assertThat(saved.single().pageId).isEqualTo(page.id.value)
        assertThat(job.textOf(page)).isEqualTo("Hello world")
        assertThat(temp.store.ocrFile(page.documentId, page.id).isFile).isTrue()
    }

    @Test
    fun a_page_already_read_is_not_read_again() = runTest {
        val page = page()
        job.recognize(page)
        job.recognize(page)

        assertThat(recogniser.calls).isEqualTo(1)
    }

    @Test
    fun switched_off_no_page_is_read_and_the_text_already_recorded_stays() = runTest {
        val read = page()
        job.recognize(read)
        val unread = page()
        switchedOn = false

        // Even a forced read is refused while recognition is off, and the recorded text is what the page still has.
        val kept = job.recognize(read, force = true).getOrNull()!!

        assertThat(kept.text).isEqualTo("Hello world")
        assertThat(job.recognize(unread).errorOrNull()).isNotNull()
        assertThat(job.textOf(read)).isEqualTo("Hello world")
        assertThat(recogniser.calls).isEqualTo(1)
    }

    @Test
    fun a_newer_render_means_the_text_is_stale_and_the_page_is_read_again() = runTest {
        val page = page()
        job.recognize(page)
        val ocr = temp.store.ocrFile(page.documentId, page.id)
        File(page.originalPath).setLastModified(ocr.lastModified() + 5_000)

        job.recognize(page)

        assertThat(recogniser.calls).isEqualTo(2)
    }

    @Test
    fun a_new_engine_version_reads_the_page_again() = runTest {
        val page = page()
        job.recognize(page)
        recogniser.engineVersion = "2"

        job.recognize(page)

        assertThat(recogniser.calls).isEqualTo(2)
    }

    @Test
    fun a_persons_correction_is_never_overwritten_by_a_new_pass() = runTest {
        val page = page()
        val first = job.recognize(page).getOrNull()!!
        job.markEdited(page, OcrEdit.apply(first, "Hello there"))
        File(page.originalPath).setLastModified(System.currentTimeMillis() + 10_000)

        val again = job.recognize(page).getOrNull()!!

        assertThat(again.text).isEqualTo("Hello there")
        assertThat(again.userEdited).isTrue()
        assertThat(recogniser.calls).isEqualTo(1)
    }

    /** A correction saved on the whole frame, then the render changed to [recipe], which is how the page looks after an edit. */
    private suspend fun correctedThenEdited(recipe: Recipe): OcrPageResult {
        val page = page()
        val first = job.recognize(page).getOrNull()!!
        job.markEdited(page, OcrEdit.apply(first, "Hello there"))
        File(page.originalPath).setLastModified(System.currentTimeMillis() + 10_000)
        return job.readRecorded(page.copy(recipe = recipe))!!
    }

    @Test
    fun a_correction_older_than_a_straightening_keeps_its_words_but_not_their_boxes() = runTest {
        // A straightening moves pixels in a way the boxes cannot be carried through, so the words keep their text and lose their places.
        val recorded = correctedThenEdited(Recipe(straighten = 2f))

        assertThat(recorded.text).isEqualTo("Hello there")
        assertThat(recorded.words.none { it.hasUsableBox }).isTrue()
    }

    @Test
    fun a_correction_carried_across_a_crop_keeps_its_boxes_on_the_cropped_picture() = runTest {
        // The original box runs from x 0.1 to 0.5 and y 0.1 to 0.15. The new picture is the top-left 60 by 50 per cent.
        val crop = Quad(Point(0f, 0f), Point(0.6f, 0f), Point(0.6f, 0.5f), Point(0f, 0.5f))
        val recorded = correctedThenEdited(Recipe(quad = crop))

        assertThat(recorded.words.all { it.hasUsableBox }).isTrue()
        recorded.words.forEach { word ->
            val box = word.bounds
            assertThat(box[0]).isAtLeast(0.1f / 0.6f - 1e-4f)
            assertThat(box[2]).isAtMost(0.5f / 0.6f + 1e-4f)
            assertThat(box[1]).isWithin(1e-4f).of(0.1f / 0.5f)
            assertThat(box[3]).isWithin(1e-4f).of(0.15f / 0.5f)
        }
    }

    @Test
    fun a_correction_carried_across_a_turn_keeps_its_boxes_on_the_turned_picture() = runTest {
        // A quarter turn clockwise maps (x, y) to (1 - y, x): the box's left edge becomes its top edge, so it sits on the right.
        val recorded = correctedThenEdited(Recipe(rotation = 90))

        assertThat(recorded.words.all { it.hasUsableBox }).isTrue()
        recorded.words.forEach { word ->
            val box = word.bounds
            assertThat(box[0]).isAtLeast(0.85f - 1e-4f)
            assertThat(box[2]).isAtMost(0.9f + 1e-4f)
            assertThat(box[1]).isAtLeast(0.1f - 1e-4f)
            assertThat(box[3]).isAtMost(0.5f + 1e-4f)
        }
    }

    @Test
    fun a_crop_that_leaves_a_box_off_the_picture_takes_its_words_place_and_keeps_the_text() = runTest {
        // A crop from 0.2 down: the box's centre (y 0.125) is above the picture, so the word has no place there.
        val crop = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        val recorded = correctedThenEdited(Recipe(quad = crop))

        assertThat(recorded.text).isEqualTo("Hello there")
        assertThat(recorded.words.none { it.hasUsableBox }).isTrue()
    }

    @Test
    fun a_forced_pass_does_replace_a_correction() = runTest {
        val page = page()
        val first = job.recognize(page).getOrNull()!!
        job.markEdited(page, OcrEdit.apply(first, "Hello there"))

        val forced = job.recognize(page, force = true).getOrNull()!!

        assertThat(forced.text).isEqualTo("Hello world")
    }

    @Test
    fun one_page_failing_does_not_stop_the_others_and_is_reported() = runTest {
        val first = page()
        val second = page()
        val third = page()
        recogniser.failFor = setOf(second.id.value)

        val outcome = job.recognizeAll(listOf(first, second, third))

        assertThat(outcome.errorOrNull()).isNotNull()
        assertThat(saved.map { it.pageId }).containsExactly(first.id.value, third.id.value)
    }

    @Test
    fun with_no_recogniser_the_job_says_so() = runTest {
        val empty = OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers)

        assertThat(empty.isAvailable).isFalse()
        assertThat(empty.recognize(page()).errorOrNull()?.messageKey).isEqualTo("ocr_unavailable")
    }

    @Test
    fun a_missing_render_is_not_found_and_not_a_crash() = runTest {
        val page = page()
        File(page.originalPath).delete()

        assertThat(job.recognize(page).isSuccess).isFalse()
    }

    @Test
    fun a_page_in_an_unread_script_is_recorded_without_text_and_says_so() = runTest {
        languages = listOf("en")
        recogniser.unread = UnreadScript(UnreadScript.CJK)
        val page = page()

        val result = job.recognize(page).getOrNull()!!

        assertThat(result.isEmpty).isTrue()
        assertThat(saved.single().text).isEmpty()
        assertThat(job.textOf(page)).isEmpty()
        assertThat(job.unreadScriptOf(page)).isEqualTo(UnreadScript(UnreadScript.CJK, listOf("en")))
        assertThat(job.unreadScriptPages(listOf(page)).keys).containsExactly(page.id)
        // Recorded for the languages it was tried in, so it is not read again while they stay the same.
        job.recognize(page)
        assertThat(recogniser.calls).isEqualTo(1)
    }

    @Test
    fun a_page_in_an_unread_script_is_read_again_once_a_language_is_added() = runTest {
        languages = listOf("en")
        recogniser.unread = UnreadScript(UnreadScript.CYRILLIC)
        val page = page()
        job.recognize(page)
        languages = listOf("en", "ru")
        recogniser.unread = null
        recogniser.text = "Privet mir"

        val still = job.unreadScriptPages(listOf(page))

        assertThat(still).isEmpty()
        assertThat(recogniser.calls).isEqualTo(2)
        assertThat(job.textOf(page)).isEqualTo("Privet mir")
        assertThat(job.unreadScriptOf(page)).isNull()
    }

    @Test
    fun a_page_with_text_is_never_an_unread_script() = runTest {
        val page = page()
        job.recognize(page)

        assertThat(job.unreadScriptOf(page)).isNull()
        assertThat(job.unreadScriptPages(listOf(page))).isEmpty()
    }

    @Test
    fun a_correction_typed_on_an_unread_page_makes_it_a_page_with_text() = runTest {
        recogniser.unread = UnreadScript()
        val page = page()
        val first = job.recognize(page).getOrNull()!!

        job.markEdited(page, OcrEdit.apply(first, "Typed by hand"))

        assertThat(job.unreadScriptOf(page)).isNull()
        assertThat(job.textOf(page)).isEqualTo("Typed by hand")
    }
}
