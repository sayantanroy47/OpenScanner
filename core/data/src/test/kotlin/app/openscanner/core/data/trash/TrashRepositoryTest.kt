// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.trash

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.QualityFlag
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The one Trash (Milestone R D3): both stores in one list, newest first; the filters and their counts; days left; and the order of
 * the steps, the kind's handler first and the row second, so a handler that fails leaves the thing in Trash.
 */
class TrashRepositoryTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /** One scheduler for the test and the repository's dispatchers: the Trash list combines flows that hop onto them. */
    private val scheduler = TestCoroutineScheduler()
    private val dispatchers = TestDispatchers(eager = true, scheduler = scheduler)
    private val db = FakeDocumentStore()
    private val items = FakeTrashItemDao()
    private var clock = DAY_ZERO

    private val documents by lazy {
        DocumentRepository(db.documents, db.pages, db.versions, temp.store, dispatchers, now = { clock })
    }

    /** A handler that records what it was asked, and can be told to fail. */
    private class RecordingHandler(override val kind: String, override val filter: TrashFilter = TrashFilter.OTHER) :
        TrashKindHandler {
        override val labelRes: Int = 7
        val putBack = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        var fails = false

        override suspend fun putBack(item: TrashItem): Boolean {
            if (fails) error("cannot")
            putBack += item.ownerRef
            return true
        }

        override suspend fun deleteForever(item: TrashItem) {
            if (fails) error("cannot")
            deleted += item.ownerRef
        }
    }

    private val rules = RecordingHandler(TrashKinds.RULE)
    private val trash by lazy { TrashRepository(items, documents, setOf(rules), dispatchers, now = { clock }) }

    private suspend fun documentWithPages(title: String, pages: Int, draft: Boolean = false): Pair<DocumentId, List<PageId>> {
        val document = documents.create(title = title, sourceMode = SourceMode.DOCUMENT, isDraft = draft)
        val ids = (0 until pages).map { index ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeText("page $index of $title")
            }
            documents.addPage(document.id, original.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10)
            id
        }
        return document.id to ids
    }

    // --- days left ----------------------------------------------------------------------------

    @Test
    fun `a thing deleted a moment ago has 30 days left, one with three hours to go has 1, one past its window 0`() {
        val deleted = Instant.fromEpochMilliseconds(DAY_ZERO)
        assertThat(TrashRepository.daysLeft(deleted, deleted + 1.hours)).isEqualTo(30)
        assertThat(TrashRepository.daysLeft(deleted, deleted + 30.days - 3.hours)).isEqualTo(1)
        assertThat(TrashRepository.daysLeft(deleted, deleted + 7.days)).isEqualTo(23)
        assertThat(TrashRepository.daysLeft(deleted, deleted + 31.days)).isEqualTo(0)
    }

    // --- one list -----------------------------------------------------------------------------

    @Test
    fun `both stores make one list, newest first, and each filter shows its own kind with its count`() = runTest(scheduler) {
        val (letter, _) = documentWithPages("Tenancy letter", 2)
        documents.trash(letter)
        clock += 1_000
        trash.add(TrashKinds.PAGE, ownerRef = "p1", title = "Invoice, page 3", payload = "{}")
        clock += 1_000
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")

        val handlers = mapOf(TrashKinds.RULE to rules, TrashKinds.PAGE to RecordingHandler(TrashKinds.PAGE, TrashFilter.PAGES))
        val merged = TrashRepository.merge(
            documents = documents.observeTrash().first(),
            draftIds = emptySet(),
            items = trash.itemsOf(TrashKinds.PAGE) + trash.itemsOf(TrashKinds.RULE),
            handlers = handlers,
        )

        assertThat(merged.map { it.title }).containsExactly("Receipts to Money", "Invoice, page 3", "Tenancy letter").inOrder()
        val counts = TrashRepository.counts(merged)
        assertThat(counts[TrashFilter.ALL]).isEqualTo(3)
        assertThat(counts[TrashFilter.DOCUMENTS]).isEqualTo(1)
        assertThat(counts[TrashFilter.PAGES]).isEqualTo(1)
        assertThat(counts[TrashFilter.OTHER]).isEqualTo(1)
        assertThat(TrashRepository.filter(merged, TrashFilter.PAGES).single().title).isEqualTo("Invoice, page 3")
    }

    @Test
    fun `a discarded camera scan is listed under Other, and a kind no handler claims cannot be put back`() = runTest(scheduler) {
        val (scan, _) = documentWithPages("Scan 12 Oct", 4, draft = true)
        documents.trash(scan)
        trash.add("gone_kind", ownerRef = "x", title = "From a removed feature", payload = "{}")

        val entries = trash.observeEntries().first()

        val scanEntry = entries.filterIsInstance<TrashEntry.DocumentEntry>().single()
        assertThat(scanEntry.discardedScan).isTrue()
        assertThat(scanEntry.filter).isEqualTo(TrashFilter.OTHER)
        val orphan = entries.filterIsInstance<TrashEntry.ItemEntry>().single()
        assertThat(orphan.canPutBack).isFalse()
        assertThat(orphan.filter).isEqualTo(TrashFilter.OTHER)
        assertThat(trash.putBack(orphan.item.id)).isFalse()
        assertThat(items.snapshot).hasSize(1)
    }

    @Test
    fun `a discarded scan is not offered to continue until it is put back`() = runTest(scheduler) {
        val (scan, _) = documentWithPages("Scan 12 Oct", 2, draft = true)
        documents.trash(scan)
        assertThat(documents.observeDrafts().first()).isEmpty()

        val entry = trash.observeEntries().first().single()
        assertThat(trash.putBack(entry)).isTrue()

        assertThat(documents.observeDrafts().first().map { it.id }).containsExactly(scan)
    }

    // --- put back and delete forever -----------------------------------------------------------

    @Test
    fun `put back runs the kind's handler, then the row goes`() = runTest(scheduler) {
        val item = trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")

        assertThat(trash.putBack(item.id)).isTrue()

        assertThat(rules.putBack).containsExactly("r1")
        assertThat(items.snapshot).isEmpty()
    }

    @Test
    fun `a handler that fails leaves the thing in Trash`() = runTest(scheduler) {
        val item = trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        rules.fails = true

        assertThat(trash.putBack(item.id)).isFalse()
        assertThat(trash.deleteForever(item.id)).isFalse()

        assertThat(items.snapshot.map { it.id }).containsExactly(item.id.value)
    }

    @Test
    fun `delete forever runs the handler and removes the row, and a second time finds nothing`() = runTest(scheduler) {
        val item = trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")

        assertThat(trash.deleteForever(item.id)).isTrue()
        assertThat(trash.deleteForever(item.id)).isFalse()

        assertThat(rules.deleted).containsExactly("r1")
        assertThat(items.snapshot).isEmpty()
    }

    @Test
    fun `deleting a document forever drops the Trash rows of its pages, whose files went with it`() = runTest(scheduler) {
        val (letter, pages) = documentWithPages("Tenancy letter", 2)
        trash.add(TrashKinds.PAGE, ownerRef = pages[1].value, title = "Tenancy letter, page 2", payload = "{}", origin = letter.value)
        trash.add(TrashKinds.PAGE, ownerRef = "other", title = "Receipt, page 1", payload = "{}", origin = "another-document")
        documents.trash(letter)
        val entry = trash.observeEntries().first().filterIsInstance<TrashEntry.DocumentEntry>().single()

        assertThat(trash.deleteForever(entry)).isTrue()

        assertThat(items.snapshot.map { it.ownerRef }).containsExactly("other")
    }

    @Test
    fun `empty Trash purges every document and deletes every item`() = runTest(scheduler) {
        val (letter, _) = documentWithPages("Tenancy letter", 1)
        documents.trash(letter)
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")

        assertThat(trash.emptyTrash()).isEqualTo(2)

        assertThat(documents.document(letter)).isNull()
        assertThat(items.snapshot).isEmpty()
        assertThat(trash.observeEntries().first()).isEmpty()
    }

    // --- the 30-day purge and Storage ----------------------------------------------------------

    @Test
    fun `the purge takes the items whose 30 days have passed, through their handler, and leaves the rest`() = runTest(scheduler) {
        val old = trash.add(TrashKinds.RULE, ownerRef = "old", title = "Old rule", payload = "{}")
        clock += 20.days.inWholeMilliseconds
        trash.add(TrashKinds.RULE, ownerRef = "new", title = "New rule", payload = "{}")
        clock += 11.days.inWholeMilliseconds

        val purged = trash.purgeExpiredItems()

        assertThat(purged).isEqualTo(1)
        assertThat(rules.deleted).containsExactly("old")
        assertThat(items.snapshot.map { it.ownerRef }).containsExactly("new")
        assertThat(trash.item(old.id)).isNull()
    }

    @Test
    fun `Storage counts what Trash holds, documents and items together`() = runTest(scheduler) {
        val (letter, _) = documentWithPages("Tenancy letter", 1)
        documents.trash(letter)
        trash.add(TrashKinds.PAGE, ownerRef = "p1", title = "A page", payload = "{}", sizeBytes = 500)
        val documentBytes = documents.document(letter)!!.sizeBytes

        assertThat(trash.observeBytes().first()).isEqualTo(documentBytes + 500)
    }

    @Test
    fun `an owning screen counts its own kind`() = runTest(scheduler) {
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "One", payload = "{}")
        trash.add(TrashKinds.RULE, ownerRef = "r2", title = "Two", payload = "{}")
        trash.add(TrashKinds.PAGE, ownerRef = "p1", title = "Page", payload = "{}")

        assertThat(trash.observeCount(TrashKinds.RULE).first()).isEqualTo(2)
    }

    @Test
    fun `the Library's count is everything in Trash, documents and items, and matches the list`() = runTest(scheduler) {
        val (letter, _) = documentWithPages("Tenancy letter", 1)
        documents.trash(letter)
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts", payload = "{}")
        trash.add(TrashKinds.PAGE, ownerRef = "p1", title = "A page", payload = "{}")

        assertThat(trash.observeTotalCount().first()).isEqualTo(3)
        assertThat(trash.observeTotalCount().first()).isEqualTo(trash.observeEntries().first().size)
    }

    // --- pages ----------------------------------------------------------------------------------

    @Test
    fun `a deleted page is put back at its old place, and its files were never touched`() = runTest(scheduler) {
        val (invoice, pages) = documentWithPages("Invoice", 3)
        val handler = PageTrash(documents)
        val middle = documents.pages(invoice).single { it.id == pages[1] }

        val item = trash.addPages(listOf(middle)) { "Invoice, page ${it.index + 1}" }.single()
        documents.deletePages(listOf(pages[1]))
        assertThat(documents.pages(invoice).map { it.id }).containsExactly(pages[0], pages[2]).inOrder()
        assertThat(item.title).isEqualTo("Invoice, page 2")
        assertThat(item.origin).isEqualTo(invoice.value)

        assertThat(handler.putBack(item)).isTrue()

        assertThat(documents.pages(invoice).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
        assertThat(java.io.File(middle.originalPath).isFile).isTrue()
        // A second put back (a death between the handler and the row) finds the page there and changes nothing.
        assertThat(handler.putBack(item)).isTrue()
        assertThat(documents.pages(invoice)).hasSize(3)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `a deleted page leaves Find, and putting it back brings its text, its correction and its quality check back`() = runTest(scheduler) {
        // A repository wired to the search index and the recognition rows, as the app wires it.
        val indexed = DocumentRepository(
            db.documents, db.pages, db.versions, temp.store, dispatchers, now = { clock },
            search = db.search, ocrResults = db.ocrResults,
        )
        val ocr = OcrStore(db.ocrResults, db.search, db.pages, db.documents, dispatchers)
        val document = indexed.create(title = "Invoice", sourceMode = SourceMode.DOCUMENT)
        val pageId = Ids.page()
        val original = temp.store.originalFile(document.id, pageId).apply {
            parentFile?.mkdirs()
            writeText("page")
        }
        indexed.addPage(document.id, original.absolutePath, "h0", "capture", pageId = pageId, width = 10, height = 10)
        // The recogniser writes the file first, then the row and the index: the order the OCR job uses.
        val result = OcrPageResult(
            pageId = pageId.value,
            lines = listOf(OcrLine(words = listOf(OcrWord(text = "invoice", corners = emptyList(), confidence = 0.9f)))),
            languageTag = "en",
            engine = "test",
            engineVersion = "1",
            userEdited = true,
        )
        val ocrFile = temp.store.ocrFile(document.id, pageId).apply {
            parentFile?.mkdirs()
            writeText(OcrDocumentCodec.encode(result))
        }
        ocr.save(pageId.value, "test", "1", "en", ocrFile.absolutePath, 0.9f, true, "invoice")
        indexed.setQuality(pageId, QualityFlag.BLURRY)

        val removed = indexed.deletePages(listOf(pageId)).getOrThrow()
        assertThat(db.search.indexedTextOf(pageId.value)).isNull()

        assertThat(indexed.reinsertPage(removed.single()).isSuccess).isTrue()
        assertThat(db.search.indexedTextOf(pageId.value)).isEqualTo("invoice")
        assertThat(db.ocrResults.forPage(pageId.value)?.userEdited).isTrue()
        assertThat(indexed.page(pageId)?.qualityFlags).isEqualTo(QualityFlag.BLURRY)
    }

    @Test
    fun `delete forever removes a page's files, and a page whose document is gone cannot go back`() = runTest(scheduler) {
        val (invoice, pages) = documentWithPages("Invoice", 2)
        val handler = PageTrash(documents)
        val last = documents.pages(invoice).single { it.id == pages[1] }
        val item = trash.addPages(listOf(last)) { "Invoice, page 2" }.single()
        documents.deletePages(listOf(pages[1]))

        handler.deleteForever(item)
        assertThat(java.io.File(last.originalPath).exists()).isFalse()

        documents.purge(invoice)
        assertThat(handler.putBack(item)).isFalse()
    }

    @Test
    fun `a page put back into a document in Trash brings the document out with it`() = runTest(scheduler) {
        val (invoice, pages) = documentWithPages("Invoice", 2)
        val first = documents.pages(invoice).first()
        val item = trash.addPages(listOf(first)) { "Invoice, page 1" }.single()
        documents.deletePages(listOf(pages[0]))
        documents.trash(invoice)

        assertThat(PageTrash(documents).putBack(item)).isTrue()

        assertThat(documents.document(invoice)!!.isTrashed).isFalse()
    }

    @Test
    fun `the page id in an item is its owner reference`() = runTest(scheduler) {
        val (invoice, pages) = documentWithPages("Invoice", 1)
        val page = documents.pages(invoice).single()
        val item = trash.addPages(listOf(page)) { "Invoice, page 1" }.single()

        assertThat(item.ownerRef).isEqualTo(pages[0].value)
        assertThat(item.kind).isEqualTo(TrashKinds.PAGE)
        assertThat(PageTrash.pageOf(item)?.id).isEqualTo(pages[0])
        assertThat(trash.item(TrashItemId("missing"))).isNull()
    }

    private companion object {
        /** A fixed start, so the days are counted from a known instant. */
        const val DAY_ZERO: Long = 1_760_000_000_000L
    }
}
