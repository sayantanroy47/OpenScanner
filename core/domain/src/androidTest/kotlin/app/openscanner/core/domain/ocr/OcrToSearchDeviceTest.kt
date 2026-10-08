// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.database.DatabaseFactory
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.Point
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
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A page's text reaches the search index, and a corrected word is findable within two seconds (M1 1.8-08, 1.8-11).
 *
 * Everything between the recogniser and the search box is real here: the Room database with its FTS index, the file
 * store, [OcrJob], [OcrStore] and [SearchProvider]. Only the recogniser is scripted, because what it reads is the
 * engine's own test and this one is about what happens to the text. The two-second bound is the plan's; the test
 * measures the whole edit-to-hit round trip rather than assuming it.
 */
@RunWith(AndroidJUnit4::class)
class OcrToSearchDeviceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private lateinit var database: OpenScannerDatabase
    private lateinit var repository: DocumentRepository
    private lateinit var job: OcrJob
    private lateinit var search: SearchProvider

    private val recogniser = object : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            val box = listOf(Point(0.1f, 0.1f), Point(0.6f, 0.1f), Point(0.6f, 0.15f), Point(0.1f, 0.15f))
            val words = "Invoice number 4711 total due".split(' ').map { OcrWord(it, box, 0.95f) }
            return OcrOutcome.Recognised(
                OcrPageResult(request.pageId, listOf(OcrLine(words)), "en", engine, engineVersion),
            )
        }
    }

    @Before
    fun open() {
        database = DatabaseFactory.createInMemory(ApplicationProvider.getApplicationContext())
        repository = DocumentRepository(
            documents = database.documentDao(),
            pages = database.pageDao(),
            versions = database.versionDao(),
            fileStore = temp.store,
            dispatchers = dispatchers,
            search = database.searchDao(),
        )
        val store = OcrStore(
            results = database.ocrResultDao(),
            search = database.searchDao(),
            pages = database.pageDao(),
            documents = database.documentDao(),
            dispatchers = dispatchers,
        )
        job = OcrJob(
            RecognizerRegistry(listOf(recogniser)),
            temp.store,
            { r ->
                store.save(
                    pageId = r.pageId,
                    engine = r.engine,
                    engineVersion = r.engineVersion,
                    languageTag = r.languageTag,
                    resultPath = r.resultPath,
                    meanConfidence = r.meanConfidence,
                    userEdited = r.userEdited,
                    text = r.text,
                )
            },
            dispatchers,
        )
        search = SearchProvider(database.searchDao(), dispatchers)
    }

    @After
    fun close() = database.close()

    private suspend fun page(title: String): Page {
        val doc = repository.create(title = title, isDraft = false)
        val id = Ids.page()
        val original = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        return repository.page(id)!!
    }

    private suspend fun hits(query: String) = search.search(query).getOrNull().orEmpty().map { it.pageId }

    @Test
    fun a_page_that_has_been_read_is_found_by_a_word_on_it() = runTest {
        val page = page("Utilities")
        job.recognize(page)

        assertEquals(listOf(page.id.value), hits("invoice"))
        assertEquals(listOf(page.id.value), hits("4711"))
    }

    @Test
    fun a_corrected_word_is_found_within_two_seconds_and_the_old_word_is_not() = runTest {
        val page = page("Utilities")
        val first = job.recognize(page).getOrNull()!!
        assertEquals(emptyList(), hits("zebra"))

        val started = System.nanoTime()
        job.markEdited(page, OcrEdit.apply(first, "Invoice number 4711 total zebra"))
        val found = hits("zebra")
        val millis = (System.nanoTime() - started) / 1_000_000

        assertEquals(listOf(page.id.value), found)
        assertTrue(millis < 2_000, "edit to hit took $millis ms")
        assertEquals(emptyList(), hits("due"))
    }

    @Test
    fun renaming_a_document_keeps_its_pages_findable_under_the_new_title() = runTest {
        val page = page("Utilities")
        job.recognize(page)

        repository.rename(page.documentId, "Electricity 2026")

        val hit = search.search("invoice").getOrNull().orEmpty().single()
        assertEquals("Electricity 2026", hit.title)
    }

    @Test
    fun a_deleted_page_is_no_longer_found() = runTest {
        val page = page("Utilities")
        job.recognize(page)

        repository.deletePage(page.id)

        assertEquals(emptyList(), hits("invoice"))
    }

    @Test
    fun two_pages_both_stay_in_the_index() = runTest {
        val first = page("One")
        val second = page("Two")
        job.recognize(first)
        job.recognize(second)

        assertEquals(setOf(first.id.value, second.id.value), hits("invoice").toSet())
    }
}
