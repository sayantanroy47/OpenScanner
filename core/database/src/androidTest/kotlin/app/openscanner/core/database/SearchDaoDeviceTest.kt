// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import android.util.Log
import androidx.room3.useReaderConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.system.measureNanoTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The unscoped forms of the search queries: a search over the whole library, which is what these tests measure. */
private suspend fun SearchDao.searchWordsAll(match: String, limit: Int) =
    searchWords(match, limit, filtered = false, docIds = emptyList())

private suspend fun SearchDao.searchSubstringAll(match: String, needle: String, limit: Int) =
    searchSubstring(match, needle, limit, filtered = false, docIds = emptyList())

private suspend fun SearchDao.scanShortAll(query: String, scanned: Int, limit: Int) =
    scanShort(query, scanned, limit, filtered = false, docIds = emptyList())

/**
 * The FTS5 search queries, run against the SQLite the app ships (M1 1.10-02, 1.10-03, 1.10-07).
 *
 * A device test because `sqlite-bundled` has no host-JVM build, and because the queries that name an FTS5 table are
 * exactly the ones Room could not check at build time (`@SkipQueryVerification`): this is where they are checked.
 *
 * The first test is the S5 check - the engine has FTS5 and the trigram tokenizer - and the last is the performance guide
 * on a 10,000-page library. Its numbers are logged under `SearchPerf` and recorded in docs/database.md.
 */
@RunWith(AndroidJUnit4::class)
class SearchDaoDeviceTest {
    private lateinit var database: OpenScannerDatabase
    private lateinit var dao: SearchDao

    @Before
    fun open() {
        database = DatabaseFactory.createInMemory(ApplicationProvider.getApplicationContext<Context>())
        dao = database.searchDao()
    }

    @After
    fun close() {
        database.close()
    }

    private suspend fun add(page: String, document: String, title: String, text: String, at: Long = 1L) =
        dao.addPage(pageId = page, documentId = document, text = text, title = title, updatedAt = at)

    private suspend fun words(query: String): List<SearchHitRow> =
        dao.searchWordsAll(FtsQueryForTest.words(query), 50)

    private suspend fun substring(query: String): List<ScanHitRow> =
        dao.searchSubstringAll(FtsQueryForTest.quote(query), query, 50)

    @Test
    fun theBundledSqliteHasFts5AndTheTrigramTokenizer() = runTest {
        // Creating the database ran SearchSchema, which creates both virtual tables; a SQLite without FTS5 or without the
        // trigram tokenizer would have failed there. These read back what S5 asked to be recorded.
        val driver = androidx.sqlite.driver.bundled.BundledSQLiteDriver()
        driver.open(":memory:").let { connection ->
            connection.prepare("SELECT sqlite_version()").use { row ->
                row.step()
                Log.i("SearchPerf", "sqlite_version=${row.getText(0)}")
            }
            connection.prepare("PRAGMA compile_options").use { row ->
                val options = buildList {
                    while (row.step()) add(row.getText(0))
                }
                Log.i("SearchPerf", "compile_options=${options.joinToString(",")}")
                assertTrue(options.any { it.contains("FTS5") }, "FTS5 is not compiled into sqlite-bundled: $options")
            }
            connection.close()
        }
        add("p1", "d1", "Notes", "alpha")
        assertEquals(1, dao.indexedPageCount())
    }

    @Test
    fun aWordFindsItsPageAndBracketsTheMatch() = runTest {
        add("p1", "d1", "Utility bill", "Total amount due on the invoice is 120 euros")

        val hit = words("invoice").single()

        assertEquals("p1", hit.pageId)
        assertEquals("d1", hit.documentId)
        assertTrue(hit.snippet.contains("[invoice]"), hit.snippet)
        assertFalse(hit.titleMatched)
    }

    @Test
    fun aPrefixFindsTheLongerWord() = runTest {
        add("p1", "d1", "Doc", "The quarterly statement arrived")

        assertEquals("p1", words("stat").single().pageId)
    }

    @Test
    fun stemmingFindsThePluralAndTheSingular() = runTest {
        add("p1", "d1", "Doc", "three invoices were paid")
        add("p2", "d2", "Doc", "one invoice was missing")

        assertEquals(setOf("p1", "p2"), words("invoice").map { it.pageId }.toSet())
        assertEquals(setOf("p1", "p2"), words("invoices").map { it.pageId }.toSet())
    }

    @Test
    fun accentsAndCaseAreIgnoredBothWays() = runTest {
        add("p1", "d1", "CV", "Résumé of Zoë")
        add("p2", "d2", "CV", "plain resume of zoe")

        assertEquals(setOf("p1", "p2"), words("resume").map { it.pageId }.toSet())
        assertEquals(setOf("p1", "p2"), words("RÉSUMÉ").map { it.pageId }.toSet())
        assertEquals(setOf("p1", "p2"), words("zoe").map { it.pageId }.toSet())
    }

    @Test
    fun aTitleMatchOutranksABodyMatch() = runTest {
        add("body", "d1", "Misc", "the invoice is attached to this page")
        add("title", "d2", "Invoice", "attached to this page")

        val hits = words("invoice")

        assertEquals(listOf("title", "body"), hits.map { it.pageId })
        assertTrue(hits[0].titleMatched)
        assertFalse(hits[1].titleMatched)
        assertTrue(hits[0].score < hits[1].score, "bm25 is lower for the better hit: ${hits.map { it.score }}")
    }

    @Test
    fun aBracketInATitleIsNotTakenForATitleMatch() = runTest {
        add("body", "d1", "[Draft] Notes", "the invoice is attached to this page")

        val hit = words("invoice").single()

        assertEquals("body", hit.pageId)
        assertFalse(hit.titleMatched)
    }

    @Test
    fun aNumberIsFoundInsideALongerOneByTheTrigramIndex() = runTest {
        add("p1", "d1", "Statement", "account 55512345678 balance")
        add("p2", "d2", "Statement", "account 99999 balance")

        val hit = substring("1234").single()

        assertEquals("p1", hit.pageId)
        assertTrue(hit.excerpt.contains("1234"), hit.excerpt)
        // The word index cannot do this, which is why there are two.
        assertTrue(words("1234").isEmpty())
    }

    @Test
    fun threeCharactersOfJapaneseAreFoundByTheTrigramIndex() = runTest {
        add("p1", "d1", "請求書", "合計金額は百二十ユーロです。請求書番号 4471")
        add("p2", "d2", "Other", "nothing relevant")

        assertEquals("p1", substring("請求書").first().pageId)
        assertEquals("p1", substring("金額は").single().pageId)
    }

    @Test
    fun oneOrTwoCharactersAreFoundByTheBoundedScan() = runTest {
        add("p1", "d1", "請求書", "合計金額は百二十ユーロです")
        add("p2", "d2", "Other", "nothing relevant")

        val byTwo = dao.scanShortAll("金額", scanned = 5000, limit = 50)
        val byOne = dao.scanShortAll("百", scanned = 5000, limit = 50)

        assertEquals("p1", byTwo.single().pageId)
        assertTrue(byTwo.single().excerpt.contains("金額"))
        assertEquals("p1", byOne.single().pageId)
        assertTrue(dao.scanShortAll("請", scanned = 5000, limit = 50).single().titleMatched)
    }

    @Test
    fun shortScanAndExcerptFoldNonAsciiCase() = runTest {
        add("p1", "d1", "Отчёт", "Жизнь и работа")
        add("p2", "d2", "Other", "nothing relevant")
        add("p3", "d3", "RÉSUMÉ", "plain text")

        // The page holds a capitalised Cyrillic word, and the query is its lower-case two letters: lower() is ASCII-only, so only the
        // spellings in caseSpellings() can match it.
        val byLower = dao.scanShortAll("жи", scanned = 5000, limit = 50).single()
        assertEquals("p1", byLower.pageId)
        assertTrue(byLower.excerpt.contains("Жизнь"))
        assertEquals("p1", dao.scanShortAll("ЖИ", scanned = 5000, limit = 50).single().pageId)
        assertEquals("p1", dao.scanShortAll("Ра", scanned = 5000, limit = 50).single().pageId)
        assertTrue(dao.scanShortAll("ré", scanned = 5000, limit = 50).single().titleMatched)
    }

    @Test
    fun theScanOnlyReadsTheMostRecentPages() = runTest {
        add("old", "d1", "Old", "needle in an old page", at = 1L)
        add("new", "d2", "New", "needle in a new page", at = 2L)

        assertEquals(listOf("new"), dao.scanShortAll("needle", scanned = 1, limit = 50).map { it.pageId })
    }

    @Test
    fun aRenameRetitlesTheIndexedRowsAndTheOldTitleStopsMatching() = runTest {
        add("p1", "d1", "Draft", "body text")
        assertEquals(1, words("draft").size)

        dao.retitle("d1", "Contract")

        assertTrue(words("draft").isEmpty())
        assertTrue(words("contract").single().titleMatched)
        assertEquals("p1", substring("Contract").single().pageId)
    }

    @Test
    fun removingAPageOrADocumentRemovesItFromBothIndexes() = runTest {
        add("p1", "d1", "A", "shared phrase here")
        add("p2", "d1", "A", "shared phrase there")
        add("p3", "d2", "B", "shared phrase elsewhere")

        dao.unindexPage("p1")
        assertEquals(setOf("p2", "p3"), words("shared").map { it.pageId }.toSet())
        assertEquals(setOf("p2", "p3"), substring("phrase").map { it.pageId }.toSet())

        dao.unindexDocument("d1")
        assertEquals(listOf("p3"), words("shared").map { it.pageId })
        assertEquals(listOf("p3"), substring("phrase").map { it.pageId })
        assertEquals(1, dao.indexedPageCount())
        assertEquals(1, dao.indexedDocumentCount())
    }

    @Test
    fun reindexingAPageLeavesOneRowAndTheNewText() = runTest {
        add("p1", "d1", "A", "first version of the text")
        dao.unindexPage("p1")
        add("p1", "d1", "A", "second version of the text")

        assertEquals(1, dao.indexedPageCount())
        assertTrue(words("first").isEmpty())
        assertEquals("p1", words("second").single().pageId)
    }

    @Test
    fun theIndexesCanBeRebuiltFromThePageTable() = runTest {
        add("p1", "d1", "A", "recoverable words")

        dao.rebuildWords()
        dao.rebuildSubstrings()

        assertEquals("p1", words("recoverable").single().pageId)
        assertEquals("p1", substring("coverab").single().pageId)
    }

    @Test
    fun unindexedPagesAreReturnedFromTheCursorAndStopOnceIndexed() = runTest {
        val document = DocumentEntity(
            id = "d1", kind = "SCAN", title = "Doc", docType = "document", typeConfidence = null, pageCount = 2,
            sizeBytes = 0, pinned = false, color = null, sourceMode = "document", processingState = "IDLE",
            createdAt = 1, updatedAt = 1, trashedAt = null, isDraft = false,
        )
        database.documentDao().upsert(document)
        listOf("pa", "pb").forEachIndexed { index, id ->
            database.pageDao().upsert(
                PageEntity(
                    id = id, documentId = "d1", pageIndex = index, originalPath = "/o", recipeJson = "{}",
                    recipeVersion = 1, engineVersion = "t", renderPath = null, thumbPath = null, width = 1, height = 1,
                    originalHash = "h",
                ),
            )
            database.ocrResultDao().upsert(
                OcrResultEntity(id, "e", "1", "en", "/ocr/$id.json", 0.9f, false, 1L),
            )
        }

        assertEquals(listOf("pa", "pb"), dao.unindexed("", 10).map { it.pageId })
        assertEquals(listOf("pb"), dao.unindexed("pa", 10).map { it.pageId })
        assertEquals("Doc", dao.unindexed("", 1).single().title)

        add("pa", "d1", "Doc", "now indexed")
        assertEquals(listOf("pb"), dao.unindexed("", 10).map { it.pageId })
    }

    @Test
    fun anEmptyRowStopsAPageWithNoTextBeingReadAgainButIsNotCountedAsText() = runTest {
        database.documentDao().upsert(
            DocumentEntity(
                id = "d1", kind = "SCAN", title = "Doc", docType = "document", typeConfidence = null, pageCount = 1,
                sizeBytes = 0, pinned = false, color = null, sourceMode = "document", processingState = "IDLE",
                createdAt = 1, updatedAt = 1, trashedAt = null, isDraft = false,
            ),
        )
        database.pageDao().upsert(
            PageEntity(
                id = "pa", documentId = "d1", pageIndex = 0, originalPath = "/o", recipeJson = "{}",
                recipeVersion = 1, engineVersion = "t", renderPath = null, thumbPath = null, width = 1, height = 1,
                originalHash = "h",
            ),
        )
        database.ocrResultDao().upsert(OcrResultEntity("pa", "e", "1", "en", "/ocr/pa.json", 0.9f, false, 1L))
        assertEquals(listOf("pa"), dao.unindexed("", 10).map { it.pageId })

        // The reindexer's empty row for a blank page: the page is not read again, and it is not a page with text.
        add("pa", "d1", "Doc", "")
        assertTrue(dao.unindexed("", 10).isEmpty())
        assertEquals(0, dao.indexedPageCount())
        assertEquals(0, dao.indexedDocumentCount())

        // The text is written again (the writer unindexes the page first): the page is listed for indexing once more.
        dao.unindexPage("pa")
        assertEquals(listOf("pa"), dao.unindexed("", 10).map { it.pageId })
    }

    @Test
    fun aTenThousandPageLibraryAnswersEveryKindOfQueryQuickly() = runBlocking {
        val words = listOf("invoice", "receipt", "statement", "contract", "warranty", "insurance", "tax", "bank")
        for (page in 0 until PAGES) {
            val text = buildString {
                repeat(WORDS_PER_PAGE) { n -> append(words[(page * 7 + n * 13) % words.size]).append(' ') }
                append("ref ${100000 + page} 請求書番号 $page")
            }
            add("p$page", "d${page / 5}", "Document ${page / 5}", text, at = page.toLong())
        }
        assertEquals(PAGES, dao.indexedPageCount())
        logSizes()

        fun timed(label: String, block: suspend () -> Int): Long {
            runBlocking { block() }
            var hits = 0
            val ms = measureNanoTime { hits = runBlocking { block() } } / 1_000_000
            Log.i("SearchPerf", "$label: ${ms}ms, $hits hits, $PAGES pages")
            return ms
        }

        val word = timed("word") { dao.searchWordsAll(FtsQueryForTest.words("insurance"), 60).size }
        val prefix = timed("prefix") { dao.searchWordsAll(FtsQueryForTest.words("warr"), 60).size }
        val trigram = timed("substring") { dao.searchSubstringAll(FtsQueryForTest.quote("100123"), "100123", 60).size }
        val cjk = timed("cjk-trigram") { dao.searchSubstringAll(FtsQueryForTest.quote("請求書"), "請求書", 60).size }
        // A term no page contains is the scan's worst case: it reads every one of the pages it is allowed to.
        val scan = timed("short-scan-miss") { dao.scanShortAll("存在", 5000, 60).size }

        // The plan's guide is 150 ms on an emulator; a failure here is a regression to investigate, not a flaky bound.
        listOf(word, prefix, trigram, cjk).forEach { assertTrue(it < GUIDE_MS, "an indexed query took ${it}ms") }
        assertTrue(scan < SCAN_GUIDE_MS, "the short scan took ${scan}ms")
    }

    /** Logs how big the database is against the text it holds, which is the index overhead (ARD 7.6). */
    private suspend fun logSizes() {
        val (pageCount, pageSize, textBytes) = database.useReaderConnection { connection ->
            suspend fun one(sql: String): Long = connection.usePrepared(sql) {
                it.step()
                it.getLong(0)
            }
            Triple(one("PRAGMA page_count"), one("PRAGMA page_size"), one("SELECT SUM(LENGTH(text)) FROM page_text"))
        }
        Log.i("SearchPerf", "size: db=${pageCount * pageSize} bytes, text=$textBytes bytes, pages=$PAGES")
    }

    /** Builds the MATCH strings the way `FtsQuery` does, without a dependency from this module on `core:domain`. */
    private object FtsQueryForTest {
        fun quote(term: String) = "\"" + term.replace("\"", "\"\"") + "\""

        fun words(input: String): String {
            val terms = input.trim().split(Regex("\\s+"))
            return terms.mapIndexed { i, t ->
                if (i == terms.lastIndex && t.length >= 3 && t.none { it.isDigit() }) quote(t) + "*" else quote(t)
            }.joinToString(" ")
        }
    }

    private companion object {
        const val PAGES = 10_000
        const val WORDS_PER_PAGE = 120
        const val GUIDE_MS = 150L
        const val SCAN_GUIDE_MS = 400L
    }
}
